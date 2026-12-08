package com.majstr.backend.service;

import com.majstr.backend.config.LocalizationConfig;
import com.majstr.backend.dto.ProjectReceiptRequest;
import com.majstr.backend.dto.ProjectReceiptResponse;
import com.majstr.backend.dto.ProjectReceiptsResponse;
import com.majstr.backend.dto.ReceiptRecognizeResponse;
import com.majstr.backend.entity.ExpenseCategory;
import com.majstr.backend.entity.ExpenseSource;
import com.majstr.backend.entity.ObjectExpense;
import com.majstr.backend.entity.PhotoVisibility;
import com.majstr.backend.entity.ProjectReceipt;
import com.majstr.backend.exception.AiExtractionException;
import com.majstr.backend.exception.ProjectReceiptBilledException;
import com.majstr.backend.exception.ProjectReceiptValidationException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.repository.ObjectExpenseRepository;
import com.majstr.backend.repository.ProjectReceiptRepository;
import com.majstr.backend.service.ImageContentTypeDetector.ImageKind;
import com.majstr.backend.service.fiscal.FiscalQrReceiptReader;
import com.majstr.backend.service.importer.ActReceiptExtractor;
import com.majstr.backend.storage.StorageService;
import com.majstr.backend.storage.StoredObject;
import com.majstr.backend.storage.UnsupportedMediaTypeException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * «Чеки обʼєкта» (V129) — the receipt the master photographs at the builders' merchant, filed
 * against the OBJECT rather than against any document.
 *
 * <p><b>The design goal is that the till involves no economics.</b> Camera, the sum fills itself,
 * save. Two taps, and nothing has been decided about whose money it was: a receipt is
 * {@code reimbursable} by default — «клієнт відшкодовує» — because in this trade material is mostly
 * bought with the client's money (master's ruling). Only an explicit tap («це моя витрата») turns
 * it into a cost, and that is the one place an {@link ObjectExpense} is created here. Flipping back
 * removes it again. The V126 rule that «the list never writes an expense» is therefore intact:
 * money still enters the economy only through a receipt, and now only through a deliberate one.</p>
 *
 * <p>Everything else is the shape {@link WorkActReceiptService} already proved on live paper:</p>
 * <ul>
 *   <li>the photo is <b>mandatory</b> — a receipt row with no paper behind it is a number anyone
 *       could type;</li>
 *   <li>the photo is <b>saved first and priced afterwards</b>, so amount 0 is a legal intermediate
 *       state (the whole answer to «на слабкому інтернеті чек додаватись не хоче»). Nothing here
 *       gates on it: unlike an act, an object receipt is not part of a document anyone signs, so a
 *       priceless one costs nobody anything — the screen just says how many still need a number;</li>
 *   <li>the create is <b>idempotent</b> on a client-supplied {@code X-Entity-Uuid}, or a retried
 *       upload bills the same material twice;</li>
 *   <li>recognition — QR first, vision second — <b>persists nothing</b> and never fails hard.</li>
 * </ul>
 *
 * <p><b>Positions are never read into anything.</b> The money on a receipt is its total; the lines
 * on the paper are the client's to read off the photo. That decision was made for act receipts on
 * 2026-08-28 and nothing here revisits it.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProjectReceiptService {

    private static final String RECEIPT_PREFIX = "object-receipts";
    private static final int HEADER_PEEK_BYTES = 16;
    private static final long MAX_PHOTO_BYTES = 8L * 1024 * 1024;
    private static final int MONEY_SCALE = 2;
    /** Higher than an act's 50: an act covers one stage, an object covers the whole renovation. */
    static final int MAX_RECEIPTS = 100;
    private static final int MAX_LABEL = 160;
    private static final BigDecimal MIN_AMOUNT = BigDecimal.ZERO;
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("99999999.99");

    private final ProjectReceiptRepository receiptRepository;
    private final ObjectExpenseRepository expenseRepository;
    private final ProjectService projectService;
    private final StorageService storage;
    private final ActReceiptExtractor recognizer;
    private final FiscalQrReceiptReader qrReader;
    private final ProjectReceiptCreator creator;
    private final ReceiptIdentityIndex identityIndex;
    private final StorageCleanup cleanup;
    /** Settles a paper that turns out to be one an act already billed (B-04/B-53). */
    private final ActReceiptReconciler reconciler;

    @Transactional(readOnly = true)
    public ProjectReceiptsResponse list(UUID projectId, UUID ownerId) {
        projectService.loadOwned(projectId, ownerId);
        return render(projectId, receiptRepository.findByProjectIdNewestFirst(projectId));
    }

    /**
     * Attach a receipt to the object. Only the photo is required; label, amount and date may all
     * still be unknown — the batch is saved before any of it is read.
     */
    public ProjectReceiptResponse add(UUID projectId, UUID ownerId, UUID requestedId,
                                      MultipartFile file, String label, BigDecimal amount,
                                      LocalDate issuedAt) throws IOException {
        // Deliberately NOT @Transactional — see the recovery below: reading the winner's row back
        // needs a transaction the failed insert has not poisoned.
        Optional<ProjectReceiptResponse> landed = creator.prepare(projectId, ownerId, requestedId);
        if (landed.isPresent()) {
            return landed.get(); // idempotent replay
        }
        if (file == null || file.isEmpty()) {
            throw new ProjectReceiptValidationException(
                    "error.project-receipt.photo-required", "PROJECT_RECEIPT_PHOTO_REQUIRED");
        }
        BigDecimal resolvedAmount = amount == null ? BigDecimal.ZERO : amount;
        requireValidFields(label, resolvedAmount);
        if (receiptRepository.countByProjectId(projectId) >= MAX_RECEIPTS) {
            throw new ProjectReceiptValidationException(
                    "error.project-receipt.limit", "PROJECT_RECEIPT_LIMIT");
        }
        byte[] content = file.getBytes();
        ImageKind kind = requireImage(content);
        String typedLabel = (label == null || label.isBlank()) ? null : label.trim();
        String storageKey = storeBytes(content, kind);
        try {
            return creator.attempt(projectId, requestedId, typedLabel,
                    resolvedAmount.setScale(MONEY_SCALE, RoundingMode.HALF_UP), issuedAt,
                    storageKey);
        } catch (DataIntegrityViolationException e) {
            // Two uploads of one queued receipt in flight at once: the loser's insert violates the
            // primary key, and the row the winner wrote IS the answer — so the photo this attempt
            // stored is an orphan. Nothing else can collide here, so a miss is a real failure.
            ProjectReceiptResponse winner = creator.replay(requestedId, projectId)
                    .orElseThrow(() -> e);
            tryDelete(storageKey);
            return winner;
        } catch (RuntimeException e) {
            // ANY other failure after the store leaves a blob nothing points at (review B-48): the
            // row never landed, so no retention job and no project delete can ever find the key.
            // The won-race branch above is the one case where the file is redundant rather than
            // orphaned, and it already drops it.
            tryDelete(storageKey);
            throw e;
        }
    }

    /**
     * Edit a receipt — and the ONE door «whose money is this» goes through.
     *
     * <p>{@code reimbursable} is three-valued: {@code null} leaves it alone, so the ordinary «I read
     * the sum off the paper» save carries no opinion. When it flips to {@code false} the receipt
     * posts a MATERIALS/RECEIPT {@link ObjectExpense} and remembers its id; flipping back deletes
     * that row. While it stays {@code false}, an edited amount, label or date is mirrored onto the
     * expense — the two are the same fact and must never drift.</p>
     *
     * <p>Once an act has billed the paper, that question is answered for good — see
     * {@link #requireBillingUntouched}.</p>
     */
    @Transactional
    public ProjectReceiptResponse update(UUID projectId, UUID receiptId, UUID ownerId,
                                         ProjectReceiptRequest req) {
        projectService.loadOwned(projectId, ownerId);
        ProjectReceipt receipt = load(projectId, receiptId);
        BigDecimal amount = req.amount().setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        requireValidFields(req.label(), amount);
        requireBillingUntouched(receipt, amount, req.reimbursable());
        receipt.setLabel(req.label().trim());
        receipt.setAmount(amount);
        receipt.setIssuedAt(req.issuedAt());
        boolean identified = req.normalizedFiscalFn() != null && req.normalizedFiscalId() != null;
        if (identified) {
            // Written once, when a QR read finally identifies the paper. Never cleared by an
            // ordinary edit: the identity belongs to the photo, not to the numbers beside it.
            // NORMALIZED, so a client sending "" does not store a blank that reads as an identity
            // and makes this receipt the twin of every other blank one (B-21).
            receipt.setFiscalFn(req.normalizedFiscalFn());
            receipt.setFiscalId(req.normalizedFiscalId());
        }
        applyReimbursable(receipt, req.reimbursable());
        if (identified) {
            // …and the paper may ALREADY have been billed on a signed act (review B-53). The
            // identity arrives on this side last — the act is signed on site, the till receipts are
            // read later — so the sign-time reconciler had nothing to match and the money sat in
            // the receivable and in «За договором» at once. It runs LAST (B-91): settled first, its
            // dropped expense was posted straight back by the `reimbursable:false` of the same save.
            reconciler.settleAgainstSignedActs(receipt);
        }
        // The identity arrives HERE and nowhere else — the photo is saved before anything is read
        // off it — so this is the one answer that can tell the master «цей чек уже є» at the moment
        // he is looking at the paper. Answering `null` would hide the warning until a later refetch.
        ReceiptIdentityIndex.Twins twins = identityIndex.forProject(receipt.getProjectId(), List.of(receipt));
        return respond(receipt, twins);
    }

    /**
     * Show / hide one paper on the object's photos link (V231) — the same switch a project photo has.
     * Touches no money: a receipt the client may look at is still exactly the receivable it was.
     * Open on a view-only object too, like every other sharing step.
     */
    @Transactional
    public ProjectReceiptResponse setVisibility(UUID projectId, UUID receiptId, UUID ownerId,
                                                PhotoVisibility visibility) {
        projectService.loadOwned(projectId, ownerId);
        ProjectReceipt receipt = load(projectId, receiptId);
        receipt.setVisibility(visibility);
        ReceiptIdentityIndex.Twins twins = identityIndex.forProject(receipt.getProjectId(), List.of(receipt));
        return respond(receipt, twins);
    }

    /**
     * Remove a receipt — unless an act has already billed it (review B-32b): that delete would take
     * the object's own cost record with it while the client's signature still counts the money.
     */
    @Transactional
    public void delete(UUID projectId, UUID receiptId, UUID ownerId) {
        projectService.loadOwned(projectId, ownerId);
        ProjectReceipt receipt = load(projectId, receiptId);
        if (receipt.getBilledOnActId() != null) {
            throw new ProjectReceiptBilledException();
        }
        dropExpense(receipt);
        receiptRepository.delete(receipt);
        // The paper goes AFTER the row, never before it (B-25).
        cleanup.afterCommit(receipt.getStorageKey());
    }

    /**
     * Read a receipt from its printed fiscal QR — the free first rung, and the only one that can
     * identify the paper. No model runs and, with {@code withPositions=false}, no network call
     * either, so this can fire automatically on every photo of a batch.
     *
     * <p>Not {@code @Transactional}: same reason as {@link #recognize} — nothing is written and the
     * ownership check runs in its own short transaction.</p>
     */
    public ReceiptRecognizeResponse readQr(UUID projectId, UUID ownerId, String payload) {
        projectService.loadOwned(projectId, ownerId);
        return qrReader.read(payload);
    }

    /**
     * Read an already-stored receipt photo: label + date + total off the footer, nothing else.
     * Persists nothing, and a model that cannot read the photo is a SOFT outcome — the master types
     * the sum. Reads the STORED bytes, so a slow read can be abandoned and retried without spending
     * his uplink again (the receipts-batch lesson).
     *
     * <p>Deliberately not {@code @Transactional}: a vision call runs for seconds and holding a
     * pooled connection across it starves the pool.</p>
     */
    public ReceiptRecognizeResponse recognize(UUID projectId, UUID receiptId, UUID ownerId) throws IOException {
        byte[] photo = readOwnedFile(projectId, receiptId, ownerId).readAll();
        ImageKind kind = ImageContentTypeDetector.detect(Arrays.copyOf(
                photo, Math.min(HEADER_PEEK_BYTES, photo.length)));
        try {
            var read = recognizer.extractMeta(kind.contentType, photo);
            return ReceiptRecognizeResponse.read(read.label(), read.total(), read.issuedAt());
        } catch (AiExtractionException e) {
            log.info("Object receipt recognition fell back to manual entry: {}", e.getMessage());
            return ReceiptRecognizeResponse.failed();
        }
    }

    /** Owner download of a receipt photo — authenticated, never through {@code /api/files}. */
    public ProjectPhotoService.PhotoFile readOwnedFile(UUID projectId, UUID receiptId, UUID ownerId)
            throws IOException {
        projectService.loadOwned(projectId, ownerId);
        ProjectReceipt receipt = load(projectId, receiptId);
        if (receipt.getStorageKey() == null) {
            throw new ResourceNotFoundException("Receipt has no photo");
        }
        return ProjectPhotoService.open(storage, receipt.getStorageKey(), "Receipt file not found");
    }

    /** The papers the master marked for the client, newest first — only those with a photo to show. */
    @Transactional(readOnly = true)
    public List<ProjectReceipt> sharedReceipts(UUID projectId) {
        return receiptRepository.findByProjectIdNewestFirst(projectId).stream()
                .filter(r -> r.getVisibility() == PhotoVisibility.SHARED && r.getStorageKey() != null)
                .toList();
    }

    /**
     * A receipt photo for the photos link. The caller has already resolved the token to this object;
     * here only a SHARED paper of that object is served — private, foreign or photo-less is a 404.
     */
    public ProjectPhotoService.PhotoFile readSharedFile(UUID projectId, UUID receiptId) throws IOException {
        ProjectReceipt receipt = load(projectId, receiptId);
        if (receipt.getVisibility() != PhotoVisibility.SHARED || receipt.getStorageKey() == null) {
            throw new ResourceNotFoundException("Receipt not found: " + receiptId);
        }
        return ProjectPhotoService.open(storage, receipt.getStorageKey(), "Receipt file not found");
    }

    /** Sum of the receipts the client is expected to pay back — the FREE-visible receivable. */
    @Transactional(readOnly = true)
    public BigDecimal reimbursableTotal(UUID projectId) {
        return receiptRepository.sumReimbursable(projectId);
    }

    // ---- helpers ----------------------------------------------------------

    /**
     * Point every receipt at its twin — the same printed fiscal identity filed EARLIER, on this
     * object or on one of its acts (B-04). A warning, never a block: a shop can legitimately
     * reprint a slip, and only the master is holding the paper. Covers fiscal receipts alone — a
     * hand-written товарний чек has no identity to compare, and that gap is real.
     *
     * <p>The lookup moved out to {@link ReceiptIdentityIndex} when it gained the second table, and
     * that is not a tidy-up: the pair the master can actually be charged for twice is one slip
     * photographed at the till AND attached to an act, and a scan of this list alone could never
     * see it.</p>
     *
     * <p><b>Σ «клієнт відшкодовує» here must agree with {@code sumReimbursable}</b>, which the
     * economy's materials axis reads — they sit on two screens describing one number. So a receipt
     * already billed on a signed act is excluded from the total for the same reason the query
     * excludes it, while the ROW stays in the list saying where its money went.</p>
     */
    private static ProjectReceiptResponse respond(ProjectReceipt r, ReceiptIdentityIndex.Twins twins) {
        ReceiptIdentityIndex.ActLink open = twins.openActOf(r.getId());
        return ProjectReceiptResponse.from(r, twins.forObject(r), twins.actNumber(r.getBilledOnActId()),
                open == null ? null : open.actId(), open == null ? null : open.actNumber());
    }

    private ProjectReceiptsResponse render(UUID projectId, List<ProjectReceipt> receipts) {
        ReceiptIdentityIndex.Twins twins = identityIndex.forProject(projectId, receipts);
        BigDecimal reimbursable = BigDecimal.ZERO;
        BigDecimal own = BigDecimal.ZERO;
        long unpriced = 0;
        List<ProjectReceiptResponse> items = new ArrayList<>(receipts.size());
        for (ProjectReceipt r : receipts) {
            if (!r.isReimbursable()) {
                own = own.add(r.getAmount());
            } else if (r.getBilledOnActId() == null) {
                reimbursable = reimbursable.add(r.getAmount());
            }
            if (r.getAmount().signum() <= 0) {
                unpriced++;
            }
            items.add(respond(r, twins));
        }
        return new ProjectReceiptsResponse(items, reimbursable, own, unpriced);
    }

    /**
     * Refuse a money-bearing edit to a receipt a SIGNED act has already billed (review B-32).
     *
     * <p>The stamp means the paper's money now lives in the act: its ADDENDUM put it into «За
     * договором», and with {@code receipts_to_expenses} off the object receipt's own expense is the
     * only cost record there is. So a flip in EITHER direction rewrites history — one way it
     * deletes that cost and overstates profit by the whole receipt (B-32a), the other way it posts
     * a second cost beside the act's own — and a re-priced receipt moves a figure already signed
     * for (B-32c).</p>
     *
     * <p>Label, date, photo and a QR identity arriving late are NOT money and stay editable: the
     * master must still be able to write down what the paper actually says.</p>
     */
    private static void requireBillingUntouched(ProjectReceipt receipt, BigDecimal amount,
                                                Boolean reimbursable) {
        if (receipt.getBilledOnActId() == null) {
            return;
        }
        // `reimbursable` is three-valued, so re-sending the value it already holds is not a flip —
        // that is what an ordinary «I corrected the label» save from a screen that knows the answer
        // looks like, and refusing it would make the receipt uneditable for no gain.
        boolean flips = reimbursable != null && reimbursable != receipt.isReimbursable();
        if (flips || receipt.getAmount().compareTo(amount) != 0) {
            throw new ProjectReceiptBilledException();
        }
    }

    private void applyReimbursable(ProjectReceipt receipt, Boolean requested) {
        boolean target = requested == null ? receipt.isReimbursable() : requested;
        if (target) {
            dropExpense(receipt);
            receipt.setReimbursable(true);
            return;
        }
        receipt.setReimbursable(false);
        ObjectExpense expense = receipt.getExpenseId() == null
                ? null
                : expenseRepository.findByIdAndObjectId(receipt.getExpenseId(), receipt.getProjectId())
                        .orElse(null);
        if (expense == null && receipt.getBilledOnActId() != null) {
            // Billed on a signed act: the reconciler decided the paper's cost then, and a missing
            // expense means it was dropped because the act posts the cost itself. Re-sending
            // `reimbursable:false` — an ordinary save from a screen that knows the answer — used to
            // post it a second time beside the act's own (B-91).
            receipt.setExpenseId(null);
            return;
        }
        if (expense == null && requested == null) {
            // An ordinary edit carries no opinion about whose money this is, so it must not create
            // an expense — least of all resurrect one the master removed from the journal himself
            // (an older row: the journal now refuses to delete a linked expense). Saving a corrected
            // label would otherwise silently put a cost back into his profit.
            receipt.setExpenseId(null);
            return;
        }
        if (expense == null) {
            expense = ObjectExpense.builder()
                    .objectId(receipt.getProjectId())
                    .category(ExpenseCategory.MATERIALS)
                    .source(ExpenseSource.RECEIPT)
                    .build();
        }
        expense.setAmount(receipt.getAmount());
        expense.setNote(receipt.getLabel());
        expense.setSpentAt(receipt.getIssuedAt() == null ? LocalDate.now(LocalizationConfig.ZONE) : receipt.getIssuedAt());
        receipt.setExpenseId(expenseRepository.save(expense).getId());
    }

    /** Remove the expense this receipt created, if it still exists. Deleting it by hand from the
     *  journal is allowed — the FK is ON DELETE SET NULL — so a missing row is not an error. */
    private void dropExpense(ProjectReceipt receipt) {
        UUID expenseId = receipt.getExpenseId();
        receipt.setExpenseId(null);
        if (expenseId != null) {
            expenseRepository.findByIdAndObjectId(expenseId, receipt.getProjectId())
                    .ifPresent(expenseRepository::delete);
        }
    }

    private static void requireValidFields(String label, BigDecimal amount) {
        // A blank label is not an error — the server names the receipt «Чек №N». Only an over-long
        // one is, since the column would truncate it.
        if (label != null && label.trim().length() > MAX_LABEL) {
            throw new ProjectReceiptValidationException(
                    "error.project-receipt.invalid", "PROJECT_RECEIPT_INVALID");
        }
        if (amount == null || amount.compareTo(MIN_AMOUNT) < 0 || amount.compareTo(MAX_AMOUNT) > 0) {
            throw new ProjectReceiptValidationException(
                    "error.project-receipt.invalid", "PROJECT_RECEIPT_INVALID");
        }
    }

    static ImageKind requireImage(byte[] content) {
        if (content.length < 4) {
            throw new UnsupportedMediaTypeException("error.upload.empty");
        }
        if (content.length > MAX_PHOTO_BYTES) {
            throw new UnsupportedMediaTypeException("error.upload.too-large");
        }
        ImageKind kind = ImageContentTypeDetector.detect(
                Arrays.copyOf(content, Math.min(HEADER_PEEK_BYTES, content.length)));
        ImageBounds.require(content);
        return kind;
    }

    private String storeBytes(byte[] content, ImageKind kind) throws IOException {
        StoredObject stored = storage.store(new ByteArrayInputStream(content), content.length,
                RECEIPT_PREFIX, kind.extension, kind.contentType);
        return stored.key();
    }

    private ProjectReceipt load(UUID projectId, UUID receiptId) {
        return receiptRepository.findByIdAndProjectId(receiptId, projectId)
                .orElseThrow(() -> new ResourceNotFoundException("Receipt not found: " + receiptId));
    }

    private void tryDelete(String key) {
        try {
            storage.delete(key);
        } catch (IOException e) {
            log.warn("Could not delete stored object receipt {}: {}", key, e.getMessage());
        }
    }
}
