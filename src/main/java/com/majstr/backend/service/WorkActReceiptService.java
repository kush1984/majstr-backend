package com.majstr.backend.service;
import com.majstr.backend.dto.FiscalIdentity;
import com.majstr.backend.dto.ReceiptRecognizeResponse;
import com.majstr.backend.dto.WorkActReceiptPossibleTwin;
import com.majstr.backend.dto.WorkActReceiptRequest;
import com.majstr.backend.dto.WorkActReceiptResponse;
import com.majstr.backend.dto.WorkActReceiptTwinRequest;
import com.majstr.backend.entity.ProjectReceipt;
import com.majstr.backend.entity.WorkAct;
import com.majstr.backend.entity.WorkActReceipt;
import com.majstr.backend.entity.WorkActStatus;
import com.majstr.backend.exception.AiExtractionException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.exception.WorkActConflictException;
import com.majstr.backend.exception.WorkActSignedException;
import com.majstr.backend.exception.WorkActValidationException;
import com.majstr.backend.repository.WorkActReceiptRepository;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Receipts and invoices attached to a work act («Чеки та рахунки», act-receipts iteration) — a
 * label, an amount and (round 2) a MANDATORY photo of the paper. Recognition ({@link #recognize})
 * only prefills label / date / amount — the positions on the paper are never read into the act.
 *
 * <p>Since V115 a receipt also carries {@code returnedAmount}: the master bought nails for 2000,
 * used part of them and took the rest back to the shop for 500, so the client owes 1500. It is one
 * field on the purchase, capped at its amount — deliberately not a second «return receipt» row
 * (there is no such paper) and not a negative one (the cap is what keeps every downstream figure
 * non-negative).</p>
 *
 * <p>Carrying a receipt's line items into the act was removed (master decision, 2026-08-28: «для
 * чого ми зробили щоб позиції переносились? може цього взагалі не потрібно?»). It billed one
 * receipt two different ways, needed the {@code itemized} flag to stop it being billed twice, filed
 * hardware-store goods under «Додаткові роботи» — a section about agreed WORK — and left the master
 * looking at a greyed-out sum he could not explain. The flag and the queries that honour it STAY:
 * receipts created that way may already be frozen into a SIGNED act, and those must keep reading
 * exactly as they were signed. No new receipt can be {@code itemized} any more.</p>
 *
 * <p>The photo is stored under an act-owned key, so an act keeps reading identically after the
 * object's photo gallery is cleaned up (frozen-copy rule). Every write goes through the act's
 * immutability guard — a SIGNED act cannot gain, lose or re-price a receipt, because the receipts
 * block is part of the {@code doc_hash}ed document.</p>
 *
 * <p>How the money lands is deliberate and lives elsewhere: {@link ActAddendumCreator} rolls the
 * receipts into the act's SIGNED ADDENDUM estimate at sign time (so «За договором» absorbs them) and
 * {@link com.majstr.backend.repository.WorkActReceiptRepository#sumSignedActReceipts} adds them to
 * «Прийнято актами». Both halves or neither — see that query's javadoc.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkActReceiptService {

    private static final String RECEIPT_PREFIX = "act-receipts";
    private static final int HEADER_PEEK_BYTES = 16;
    private static final long MAX_PHOTO_BYTES = 8L * 1024 * 1024;
    private static final int MONEY_SCALE = 2;
    static final int MAX_RECEIPTS = 50;
    private static final int MAX_LABEL = 160;
    /** Mirrors {@link com.majstr.backend.dto.WorkActReceiptRequest}'s bounds — the multipart add
     *  path has no bean validation, so the same rules are enforced here by hand (round 2: a
     *  negative amount used to die on the DB CHECK as a 500).
     *
     *  <p>Zero, not 0.01, since the receipts-batch iteration: a photographed receipt is SAVED FIRST
     *  and priced afterwards (that is the whole answer to «з недостатньою швидкістю інтернету довго
     *  думає і додавати чек не хоче» — the paper is safe before any recognition runs). An unpriced
     *  receipt is therefore a normal intermediate state, and what protects the document is
     *  {@link ActReceiptCompleteness}: an act holding one can be neither published nor signed.</p> */
    private static final BigDecimal MIN_AMOUNT = BigDecimal.ZERO;
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("99999999.99");

    private final WorkActReceiptRepository receiptRepository;
    private final WorkActService actService;
    private final StorageService storage;
    private final ActReceiptExtractor recognizer;
    private final ProjectPhotoService photoService;
    private final FiscalQrReceiptReader qrReader;
    private final ReceiptIdentityIndex identityIndex;
    private final WorkActReceiptCreator creator;
    private final StorageCleanup cleanup;
    private final ActAdvanceGuard advanceGuard;
    private final PossibleTwins possibleTwins;
    private final PlatformTransactionManager transactionManager;

    @Transactional(readOnly = true)
    public List<WorkActReceiptResponse> list(UUID actId, UUID ownerId) {
        WorkAct act = actService.loadOwned(actId, ownerId);
        // Scoped by the OBJECT, not by the act (B-04): the twin of a paper on this act can sit on
        // the object's own «Чеки» list or on a sibling act, and both cost the same money twice.
        ReceiptIdentityIndex.Twins twins = identityIndex.forProject(act.getProject().getId(), List.of());
        List<WorkActReceipt> receipts = receiptRepository.findByWorkActIdNewestFirst(actId);
        Map<UUID, List<WorkActReceiptPossibleTwin>> possible = possibleTwins.forAct(act, receipts, twins);
        return receipts.stream()
                .map(r -> WorkActReceiptResponse.from(r, twins.forAct(r), possible.get(r.getId())))
                .toList();
    }

    /**
     * Attach a receipt. The photo is mandatory; everything else may still be unknown — a batch of
     * photos is saved first and enriched afterwards (receipts-batch iteration), so a zero amount is
     * accepted here and blocked later, at publish and sign, by {@link ActReceiptCompleteness}.
     *
     * <p>{@code requestedId} makes the create idempotent, the same shape as every other
     * offline-capable create in this codebase ({@code ClientService.create}): the client-generated
     * UUID becomes the row's id, so a retried upload — and a batch over a weak connection retries
     * for exactly the reason a queue replays — returns the receipt that already landed instead of
     * billing the material twice (in the act AND in its ADDENDUM rollup).</p>
     */
    public WorkActReceiptResponse add(UUID actId, UUID ownerId, UUID requestedId, MultipartFile file,
                                      String label, BigDecimal amount, LocalDate issuedAt,
                                      boolean saveToPhotos, String fiscalFn, String fiscalId)
            throws IOException {
        // Deliberately NOT @Transactional: the duplicate-key recovery below reads the winner's row
        // back after a failed insert, which the poisoned transaction could not do. Only one row is
        // written here, so nothing is lost by letting each step commit on its own — the shape
        // WorkActService.create already uses for the same reason.
        WorkActReceiptCreator.Prepared prepared = creator.prepare(actId, ownerId, requestedId);
        if (prepared.replay() != null) {
            return prepared.replay(); // idempotent replay
        }
        // The photo is the receipt's proof — mandatory (round 2, master decision; a receipt row
        // with no paper behind it is just a number anyone could type).
        if (file == null || file.isEmpty()) {
            throw new WorkActValidationException(
                    "error.work-act.receipt-photo-required", "WORK_ACT_RECEIPT_PHOTO_REQUIRED");
        }
        requireValidFields(label, amount);
        if (receiptRepository.countByWorkActId(actId) >= MAX_RECEIPTS) {
            throw new WorkActValidationException("error.work-act.receipts-limit", "WORK_ACT_RECEIPTS_LIMIT");
        }
        byte[] content = file.getBytes();
        ImageKind kind = requireImage(content);
        String typedLabel = (label == null || label.isBlank()) ? null : label.trim();
        String storageKey = storeBytes(content, kind);
        WorkActReceiptResponse saved;
        // A replay loser must not copy the photo into the gallery a second time (review B-43): the
        // winner's own attempt already did, and the master would find «Чек №3» twice in «Чеки».
        boolean wonTheInsert = true;
        try {
            saved = creator.attempt(actId, requestedId, typedLabel,
                    amount.setScale(MONEY_SCALE, RoundingMode.HALF_UP), issuedAt, storageKey,
                    FiscalIdentity.normalize(fiscalFn), FiscalIdentity.normalize(fiscalId));
        } catch (WorkActSignedException e) {
            // The act was signed while this photo was uploading (B-60) — the re-check inside the
            // locked transaction is what caught it. Nothing was written, so the stored photo is an
            // orphan: drop it rather than leave a blob no row will ever point at.
            tryDelete(storageKey);
            throw e;
        } catch (DataIntegrityViolationException e) {
            // Two uploads of one queued receipt in flight at once: the loser's insert violates the
            // primary key, and the row the winner wrote IS the answer — so the photo this attempt
            // stored is an orphan. Nothing else can collide here, so a miss is a real failure.
            saved = creator.replay(requestedId, actId).orElseThrow(() -> e);
            tryDelete(storageKey);
            wonTheInsert = false;
        } catch (RuntimeException e) {
            // ANY other failure after the store leaves a blob nothing points at (review B-48) —
            // the row never landed, so nothing can find the key to clean it up later.
            tryDelete(storageKey);
            throw e;
        }
        if (saveToPhotos && wonTheInsert) {
            // A SECOND copy into the object's Фото tab («Чеки» folder, photo-folders) — the act
            // keeps its own frozen copy, so the gallery one can be deleted or re-filed freely.
            // Fail-soft, and swallowed HERE: the copy runs in its own transaction (REQUIRES_NEW),
            // so the photo cap or a storage hiccup can never cost the master the receipt itself.
            try {
                photoService.saveReceiptCopy(prepared.projectId(), ownerId, content, kind, saved.label());
            } catch (IOException | RuntimeException e) {
                log.info("Receipt photo copy skipped for act {}: {}", actId, e.getMessage());
            }
        }
        return saved;
    }

    /**
     * Read a receipt photo for the dialog: date + total (+ label) prefilled by the model. Persists
     * NOTHING. A model that cannot read the photo is a SOFT outcome ({@code recognized=false} →
     * «введіть вручну»), not an error — the receipt is still addable by hand.
     *
     * <p><b>Free, and gated by nothing.</b> Reading a footer is what turns a photographed slip into
     * a receipt row, and a FREE master can already file the photo; the item pass that used to sit
     * behind {@code Feature.RECEIPT_IMPORT} is gone with the transfer itself (see the class
     * javadoc). Reading a receipt INTO AN ESTIMATE is a different feature and keeps its gate. What
     * bounds this endpoint is {@link com.majstr.backend.service.ReceiptScanRateLimiter}, per
     * account, because it stays the first model call a FREE plan can reach at all.</p>
     *
     * <p>Deliberately NOT @Transactional: a vision call runs for seconds, and holding a pooled
     * connection open across it starves the pool. Ownership and the not-signed guard each run in
     * their own short transaction up front, so a foreign or frozen act never spends a model call —
     * the same shape as {@code ReceiptImportService.parse}.</p>
     */
    public ReceiptRecognizeResponse recognize(
            UUID actId, UUID ownerId, MultipartFile file) throws IOException {
        if (actService.get(actId, ownerId).status() == WorkActStatus.SIGNED) {
            throw new WorkActSignedException();
        }
        if (file == null || file.isEmpty()) {
            throw new WorkActValidationException(
                    "error.work-act.receipt-photo-required", "WORK_ACT_RECEIPT_PHOTO_REQUIRED");
        }
        byte[] content = file.getBytes();
        if (content.length < 4 || content.length > MAX_PHOTO_BYTES) {
            throw new UnsupportedMediaTypeException(
                    content.length < 4 ? "error.upload.empty" : "error.upload.too-large");
        }
        return runRecognition(content);
    }

    private ReceiptRecognizeResponse runRecognition(byte[] content) {
        ImageKind kind = ImageContentTypeDetector.detect(
                Arrays.copyOf(content, Math.min(HEADER_PEEK_BYTES, content.length)));
        try {
            var read = recognizer.extractMeta(kind.contentType, content);
            return ReceiptRecognizeResponse.read(read.label(), read.total(), read.issuedAt());
        } catch (AiExtractionException e) {
            log.info("Act receipt recognition fell back to manual entry: {}", e.getMessage());
            return ReceiptRecognizeResponse.failed();
        }
    }

    /**
     * Read a receipt from its printed fiscal QR code — the exact alternative to reading the photo.
     *
     * <p>Free, and deliberately gated by nothing (master decision, 2026-08-23): no model runs here,
     * so nothing on this path is a paid capability.
     *
     * <p>The ДПС lookup is skipped outright: it only adds the seller name and the positions, and the
     * act no longer carries positions at all, so a purely local read is instant and independent of a
     * third party's latency — which is what makes it safe to fire automatically on every photo of a
     * batch. That decision lives in {@link FiscalQrReceiptReader} now, with the object's copy.
     *
     * <p><b>It answers the printed identity too, and that is the B-04 fix.</b> This path used to
     * drop {@code fn}/{@code id} on the floor while the object's identical path returned them, so an
     * act receipt could never be identified — and the pair that actually costs a master money, one
     * slip filed at the till AND on an act, was the one pair nothing could see.
     *
     * <p>Not {@code @Transactional}: same reason as {@link #recognize}.
     */
    public ReceiptRecognizeResponse readQr(UUID actId, UUID ownerId, String payload) {
        if (actService.get(actId, ownerId).status() == WorkActStatus.SIGNED) {
            throw new WorkActSignedException();
        }
        return qrReader.read(payload);
    }

    /**
     * Recognize a receipt that is ALREADY stored — what the «✨ Розпізнати» button on a saved
     * receipt card calls (receipts-batch iteration).
     *
     * <p>Same contract as {@link #recognize}: persists nothing, the client applies the prefill and
     * PATCHes. The difference is which bytes are read. The master's complaint was that recognition
     * over a weak connection takes long enough that adding the receipt fails altogether; the answer
     * is that the photo is uploaded ONCE, when the receipt is created, and every later read runs
     * against the stored copy — so a slow read can be abandoned, retried, or resumed after a page
     * reload without spending the master's uplink again.</p>
     */
    public ReceiptRecognizeResponse recognizeStored(
            UUID actId, UUID receiptId, UUID ownerId) throws IOException {
        if (actService.get(actId, ownerId).status() == WorkActStatus.SIGNED) {
            throw new WorkActSignedException();
        }
        ProjectPhotoService.PhotoFile photo = readOwnedFile(actId, receiptId, ownerId);
        return runRecognition(photo.readAll());
    }

    private static void requireValidFields(String label, BigDecimal amount) {
        requireValidFields(label, amount, BigDecimal.ZERO);
    }

    private static void requireValidFields(String label, BigDecimal amount, BigDecimal returned) {
        // A blank label is not an error — the server names the receipt «Чек №N». Only an over-long
        // one is, since the column would truncate it.
        if (label != null && label.trim().length() > MAX_LABEL) {
            throw new WorkActValidationException(
                    "error.work-act.receipt-invalid", "WORK_ACT_RECEIPT_INVALID");
        }
        if (amount == null || amount.compareTo(MIN_AMOUNT) < 0 || amount.compareTo(MAX_AMOUNT) > 0) {
            throw new WorkActValidationException(
                    "error.work-act.receipt-invalid", "WORK_ACT_RECEIPT_INVALID");
        }
        if (returned.signum() < 0) {
            throw new WorkActValidationException(
                    "error.work-act.receipt-invalid", "WORK_ACT_RECEIPT_INVALID");
        }
        // The cap is what keeps every downstream figure non-negative — the ADDENDUM line, the
        // MATERIALS expense and «Прийнято актами» all bill (amount - returned), so none of them
        // ever needs a signed value. Its own code, because it is reachable by lowering the AMOUNT
        // under an existing return, and «сума неправильна» would say nothing about which one.
        if (returned.compareTo(amount) > 0) {
            throw new WorkActValidationException(
                    "error.work-act.receipt-return-too-big", "WORK_ACT_RECEIPT_RETURN_TOO_BIG");
        }
    }

    /**
     * Edit a saved receipt. This is also the ONE door a return comes in through (V115): the master
     * takes leftover material back to the shop days after photographing the slip, so a return is
     * typed on the receipt he already has, never added as a second document — there is no paper for
     * it worth photographing. {@code amount} keeps saying what the receipt says, so it still matches
     * the photo the client can open; {@code returnedAmount} is subtracted from what is billed.
     */
    @Transactional
    public WorkActReceiptResponse update(UUID actId, UUID receiptId, UUID ownerId, WorkActReceiptRequest req) {
        // FOR UPDATE (B-60): re-pricing a receipt while the client signs would change «До сплати»
        // under a document already frozen into the doc_hash and the ADDENDUM.
        WorkAct act = actService.loadOwnedForUpdate(actId, ownerId);
        WorkActService.requireNotSigned(act);
        WorkActService.touch(act);
        WorkActReceipt receipt = load(actId, receiptId);
        BigDecimal amount = req.amount().setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        requirePricedWhileSent(act, amount);
        BigDecimal returned = req.returnedOrZero().setScale(MONEY_SCALE, RoundingMode.HALF_UP);
        requireValidFields(req.label(), amount, returned);
        receipt.setLabel(req.label().trim());
        receipt.setAmount(amount);
        receipt.setReturnedAmount(returned);
        receipt.setIssuedAt(req.issuedAt());
        if (req.normalizedFiscalFn() != null && req.normalizedFiscalId() != null) {
            // Written once, when a QR read finally identifies the paper — the same rule and the
            // same wording as the object receipt (B-04). Never cleared by an ordinary edit: the
            // identity belongs to the photo, not to the numbers beside it. NORMALIZED for the same
            // reason as there: a blank is not an identity (B-21).
            receipt.setFiscalFn(req.normalizedFiscalFn());
            receipt.setFiscalId(req.normalizedFiscalId());
        }
        // The identity arrives on THIS call, so this is the answer that can say «цей чек уже є в
        // обʼєкті» while the master is still holding the paper.
        requireAdvanceStillCoveredIfSent(act);
        ReceiptIdentityIndex.Twins twins = identityIndex
                .forProject(receipt.getWorkAct().getProject().getId(), List.of());
        return WorkActReceiptResponse.from(receipt, twins.forAct(receipt),
                possibleTwins.forAct(act, List.of(receipt), twins).get(receipt.getId()));
    }

    /**
     * «Взяти з чеків обʼєкта» (iteration-receipt-link): the act gets a copy BY VALUE of one of the
     * object's receipts — label, sum, date, fiscal code — and its own copy of the photo under a NEW key
     * (one key under two rows would let either row's delete take the other's photo). The two rows are
     * then linked by id, which is what makes a paper without a QR one paper at the signature.
     *
     * <p>Not {@code @Transactional}, the same shape as {@link #add}: the photo is copied with no
     * connection held, the row is written under the act's lock (where the object receipt's freedom is
     * asked again), and a copy whose row never landed is deleted. An unpriced object receipt is taken
     * as it is and priced in the act ({@link ActReceiptCompleteness} still guards the signature). After
     * the copy the act's row is the billing truth: later edits on either side do not sync.</p>
     */
    public WorkActReceiptResponse addFromObject(UUID actId, UUID ownerId, UUID requestedId, UUID projectReceiptId)
            throws IOException {
        WorkActReceiptCreator.Prepared prepared = creator.prepare(actId, ownerId, requestedId);
        if (prepared.replay() != null) {
            return prepared.replay();
        }
        ProjectReceipt source = Transactions.read(transactionManager,
                () -> creator.requireFree(prepared.projectId(), projectReceiptId));
        String copy = copyPhoto(source.getStorageKey());
        try {
            return creator.attempt(actId, requestedId, source.getLabel(),
                    source.getAmount().setScale(MONEY_SCALE, RoundingMode.HALF_UP), source.getIssuedAt(), copy,
                    FiscalIdentity.normalize(source.getFiscalFn()), FiscalIdentity.normalize(source.getFiscalId()),
                    source.getId());
        } catch (DataIntegrityViolationException e) {
            WorkActReceiptResponse winner = creator.replay(requestedId, actId).orElseThrow(() -> e);
            tryDeleteQuietly(copy);
            return winner;
        } catch (RuntimeException e) {
            tryDeleteQuietly(copy);
            throw e;
        }
    }

    /**
     * The answer to «Схоже, цей чек уже є в чеках обʼєкта — це він?». «Так» links this act receipt to
     * that object receipt (the same checks as taking it; the act keeps its own photo); «Ні» marks the
     * question answered for good. Only while the act is not signed.
     */
    @Transactional
    public WorkActReceiptResponse answerTwin(UUID actId, UUID receiptId, UUID ownerId, WorkActReceiptTwinRequest req) {
        WorkAct act = actService.loadOwnedForUpdate(actId, ownerId);
        WorkActService.requireNotSigned(act);
        WorkActReceipt receipt = load(actId, receiptId);
        if (req.projectReceiptId() == null) {
            receipt.setTwinDismissed(true);
        } else if (!req.projectReceiptId().equals(receipt.getSourceProjectReceiptId())) {
            if (receipt.getSourceProjectReceiptId() != null) {
                throw new WorkActConflictException("error.work-act.receipt-already-taken",
                        "WORK_ACT_RECEIPT_ALREADY_TAKEN");
            }
            creator.requireFree(act.getProject().getId(), req.projectReceiptId());
            receipt.setSourceProjectReceiptId(req.projectReceiptId());
        }
        receiptRepository.flush();
        ReceiptIdentityIndex.Twins twins = identityIndex.forProject(act.getProject().getId(), List.of());
        return WorkActReceiptResponse.from(receipt, twins.forAct(receipt),
                possibleTwins.forAct(act, List.of(receipt), twins).get(receipt.getId()));
    }

    /** The act's own copy of an object receipt's photo — a NEW key; null when the paper has none. */
    private String copyPhoto(String key) throws IOException {
        if (key == null || key.isBlank()) {
            return null;
        }
        byte[] content;
        try (InputStream in = storage.open(key).orElse(null)) {
            if (in == null) {
                return null; // the object's photo is gone: the row is still the paper's numbers
            }
            content = in.readAllBytes();
        }
        return storeBytes(content, requireImage(content));
    }

    private void tryDeleteQuietly(String key) {
        if (key != null) {
            tryDelete(key);
        }
    }

    /**
     * A SENT act is on the client's phone, and the portal signature deliberately skips the advance
     * guard (an error only the master can fix must not land on the client's tap). So the doors that
     * can still shrink a SENT act must refuse here instead: re-priced or removed receipts left a
     * 15 000 advance on a 10 000 act, and the client signed «До сплати 0» (review B-93).
     */
    private void requireAdvanceStillCoveredIfSent(WorkAct act) {
        if (act.getStatus() == WorkActStatus.SENT) {
            receiptRepository.flush();
            advanceGuard.requireAdvanceWithinAct(act);
        }
    }

    @Transactional
    public void delete(UUID actId, UUID receiptId, UUID ownerId) {
        WorkAct act = actService.loadOwnedForUpdate(actId, ownerId);
        WorkActService.requireNotSigned(act);
        WorkActService.touch(act);
        WorkActReceipt receipt = load(actId, receiptId);
        receiptRepository.delete(receipt);
        requireAdvanceStillCoveredIfSent(act);
        // The paper goes AFTER the row, never before it (B-25): a rollback here used to leave the
        // receipt pointing at a photo we had already destroyed.
        cleanup.afterCommit(receipt.getStorageKey());
    }

    /** Owner download of a receipt photo — authenticated, never through {@code /api/files}. */
    public ProjectPhotoService.PhotoFile readOwnedFile(UUID actId, UUID receiptId, UUID ownerId) throws IOException {
        actService.loadOwned(actId, ownerId);
        return readFile(load(actId, receiptId));
    }

    /** Read a receipt photo for the public act portal. The caller has already validated the {@code ?a=}
     *  token AND that the act is client-visible — here we only bind the receipt to that act. */
    public ProjectPhotoService.PhotoFile readPublicFile(UUID actId, UUID receiptId) throws IOException {
        return readFile(load(actId, receiptId));
    }

    // ---- helpers ----------------------------------------------------------

    private ProjectPhotoService.PhotoFile readFile(WorkActReceipt receipt) throws IOException {
        if (receipt.getStorageKey() == null) {
            throw new ResourceNotFoundException("Receipt has no photo");
        }
        return ProjectPhotoService.open(storage, receipt.getStorageKey(), "Receipt file not found");
    }

    private static ImageKind requireImage(byte[] content) {
        if (content.length < 4) {
            throw new UnsupportedMediaTypeException("error.upload.empty");
        }
        if (content.length > MAX_PHOTO_BYTES) {
            throw new UnsupportedMediaTypeException("error.upload.too-large");
        }
        byte[] header = Arrays.copyOf(content, Math.min(HEADER_PEEK_BYTES, content.length));
        ImageKind kind = ImageContentTypeDetector.detect(header);
        ImageBounds.require(content);
        return kind;
    }

    private String storeBytes(byte[] content, ImageKind kind) throws IOException {
        StoredObject stored = storage.store(new ByteArrayInputStream(content), content.length,
                RECEIPT_PREFIX, kind.extension, kind.contentType);
        return stored.key();
    }

    /**
     * While an act is SENT the client can sign it at any second, and {@link ActReceiptCompleteness}
     * refuses a signature over an unpriced receipt — so pricing one DOWN to zero on a SENT act
     * hands the client an error that is the master's to fix and that nothing on the client's screen
     * explains (review B-28).
     *
     * <p>Only on {@code update}, deliberately. A zero on {@code add} is the receipts-batch state
     * («save the photo first, price it later»), and it is also what an offline queue replays hours
     * after the act went out; refusing it there would trade an awkward window for a lost photo. An
     * explicit edit to zero has neither excuse — and the master always has the door V108 gave him:
     * move the act back to DRAFT, fix the receipts, send it again.</p>
     */
    private void requirePricedWhileSent(WorkAct act, BigDecimal amount) {
        if (act.getStatus() == WorkActStatus.SENT && amount.signum() <= 0) {
            throw new WorkActValidationException(
                    "error.work-act.receipt-unpriced-sent", "WORK_ACT_RECEIPT_UNPRICED");
        }
    }

    private WorkActReceipt load(UUID actId, UUID receiptId) {
        return receiptRepository.findByIdAndWorkActId(receiptId, actId)
                .orElseThrow(() -> new ResourceNotFoundException("Receipt not found: " + receiptId));
    }

    private void tryDelete(String key) {
        try {
            storage.delete(key);
        } catch (IOException e) {
            log.warn("Could not delete stored act receipt {}: {}", key, e.getMessage());
        }
    }
}
