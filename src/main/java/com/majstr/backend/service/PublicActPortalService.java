package com.majstr.backend.service;

import com.lowagie.text.DocumentException;
import com.majstr.backend.config.LocalizationConfig;
import com.majstr.backend.dto.PublicActView;
import com.majstr.backend.dto.QuestionRequest;
import com.majstr.backend.dto.QuestionResponse;
import com.majstr.backend.dto.SignRequest;
import com.majstr.backend.entity.Client;
import com.majstr.backend.entity.PdfRender;
import com.majstr.backend.entity.ProjectMessage;
import com.majstr.backend.entity.ProjectShareLink;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ShareLinkKind;
import com.majstr.backend.entity.User;
import com.majstr.backend.entity.WorkAct;
import com.majstr.backend.entity.WorkActItem;
import com.majstr.backend.entity.WorkActReceipt;
import com.majstr.backend.entity.WorkActStatus;
import com.majstr.backend.exception.DocumentChangedException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.exception.WorkActSignedException;
import com.majstr.backend.exception.WorkActValidationException;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.ProjectMessageRepository;
import com.majstr.backend.repository.ProjectShareLinkRepository;
import com.majstr.backend.repository.WorkActItemRepository;
import com.majstr.backend.repository.WorkActReceiptRepository;
import com.majstr.backend.repository.WorkActRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The public work-act portal ({@code ?a=} token): view / sign / question / pdf for ONE act. A
 * document the client reviews and personally SIGNS — that is why acts get their own link kind and
 * are NOT folded into the read-only ECONOMY portal (a deliberate 1.16.0 boundary). Defense-in-depth
 * on read: an act is served only in status SENT or SIGNED — never a DRAFT, regardless of the token.
 */
@Service
@RequiredArgsConstructor
public class PublicActPortalService {

    private static final int MONEY_SCALE = 2;
    private static final RoundingMode ROUNDING = RoundingMode.HALF_UP;

    private final ProjectShareLinkRepository linkRepository;
    private final WorkActRepository actRepository;
    private final WorkActItemRepository itemRepository;
    private final WorkActReceiptRepository receiptRepository;
    private final EstimateRepository estimateRepository;
    private final ProjectMessageRepository messageRepository;
    private final ActCumulativeCalculator cumulativeCalculator;
    private final ActAddendumCreator addendumCreator;
    private final ActReceiptReconciler receiptReconciler;
    private final ActSignedCopyService signedCopy;
    private final FinalActCompletion finalCompletion;
    private final SignedDocumentService signedDocuments;
    private final ActReceiptCompleteness receiptCompleteness;
    private final ActReceiptDuplicateGuard receiptDuplicateGuard;
    private final ActLineBinder lineBinder;
    private final WorkActReceiptService receiptService;
    private final ActPhotos actPhotos;
    private final MasterNotifier masterNotifier;
    private final MessageSource messages;
    private final PlatformTransactionManager transactionManager;
    private final PdfRenderLog pdfRenderLog;

    @Transactional(readOnly = true)
    public PublicActView view(String token) {
        return toView(resolveShareableAct(token));
    }

    /**
     * The client confirms acceptance of the works — a simple electronic signature (NOT a qualified
     * one): honest wording is enforced in the UI, never «юридично рівнозначно власноручному». Records
     * signer name/phone/ip/user-agent, stamps the act SIGNED, computes a {@code doc_hash} (SHA-256 of
     * the signed snapshot, V150) as tamper evidence, notifies the master (push, fail-soft) and emails the
     * client a PDF copy (independent external trace, fail-soft).
     */
    // rollbackFor = Exception (review B-81): Spring rolls back on a RuntimeException and COMMITS on
    // a checked one, and the two steps that can throw a checked exception here are the PDF render
    // behind `doc_hash` and the client copy. The default rules would commit a SIGNED, immutable,
    // undeletable act with no tamper stamp at all.
    @Transactional(rollbackFor = Exception.class)
    public PublicActView sign(String token, SignRequest req, String clientIp, String userAgent)
            throws IOException, DocumentException {
        // FOR UPDATE, before every guard below (B-60): a receipt or a line landing between this
        // read and the commit would be counted by «Прийнято актами» while sitting outside the
        // doc_hash and the ADDENDUM. Every act writer takes the same lock, so one of the two waits.
        WorkAct act = actRepository.findByIdForUpdate(actIdByToken(token))
                .orElseThrow(() -> new ResourceNotFoundException("Act not found"));
        if (act.getStatus() == WorkActStatus.SIGNED) {
            throw new WorkActSignedException(); // 409 — already accepted, cannot sign twice
        }
        if (act.getStatus() != WorkActStatus.SENT) {
            throw new ResourceNotFoundException("Act not available");
        }
        // …and it must still be the act he was reading (B-61). A SENT act stays editable: the
        // master can add a line or a 1 800 ₴ receipt while the client is on the page, and the tap
        // would sign a «До сплати» the client never saw — with his name, phone, IP and a doc_hash
        // over it. The @Version the page rendered is what identifies the document; B-60's touch()
        // is what makes a line or receipt move it. Checked under the same lock as everything
        // below, so nothing can slip in between the check and the freeze.
        if (req.version() == null || act.getVersion() != req.version()) {
            throw new DocumentChangedException("error.work-act.changed", "WORK_ACT_CHANGED");
        }
        // Belt-and-braces (review fix): share and offline-sign already refuse an empty act, but the
        // owner can still empty a SENT act via PUT /items — never let that emptiness become SIGNED
        // (immutable, undeletable).
        List<WorkActItem> items = itemRepository.findByWorkActIdOrderBySortOrderAscIdAsc(act.getId());
        if (items.isEmpty() && !receiptRepository.existsByWorkActId(act.getId())) {
            throw new WorkActValidationException("error.work-act.empty", "WORK_ACT_EMPTY");
        }
        // An unpriced receipt cannot be signed away either (receipts-batch). The publish guard
        // already refused one, but a SENT act can still gain receipts — the not-signed rule, not the
        // not-sent rule, is what governs receipt writes.
        receiptCompleteness.requireAllPriced(act.getId());
        // Nor a slip a SIGNED act of this object already billed (B-79). This is the one guard that
        // is worth showing the CLIENT: being billed twice for one purchase is worse than an error.
        receiptDuplicateGuard.requireNoReceiptBilledElsewhere(act);
        // Nor one whose estimate moved under it after it was sent (B-56) — reopened, uncounted, or
        // closed to the last unit by another act. Structure only: the prices the client is looking
        // at are the frozen copy and must stay exactly what he agreed to.
        lineBinder.requireStillValid(act, items);
        // Roll any additional (off-estimate) works into a SIGNED ADDENDUM estimate FIRST — so «За
        // договором» absorbs them and «Прийнято актами» can never exceed it (acts-fix; the portal
        // path used to skip this, unlike the offline path).
        addendumCreator.createIfNeeded(act);
        // …and settle the object receipts that are THE SAME PAPER as one of this act's (B-04). The
        // client signing from his own phone is the ordinary way an act gets signed, so this must be
        // here and not only on the offline path — receipts double-count identically either way.
        receiptReconciler.reconcile(act);
        act.setStatus(WorkActStatus.SIGNED);
        act.setSignedAt(Instant.now());
        act.setSignerName(req.clientName().trim());
        act.setSignerPhone(req.phoneOrNull());
        act.setSignerIp(clientIp);
        act.setSignerUserAgent(truncate(userAgent, 512));
        act.setSignedOffline(false);

        // Tamper stamp + client copy — the SAME artifacts the offline path produces (review fix:
        // extracted into ActSignedCopyService so neither path can drift from the other).
        List<WorkActReceipt> receipts = receiptRepository.findByWorkActIdNewestFirst(act.getId());
        signedCopy.freezeAndSend(act, items, receipts);
        finalCompletion.onSigned(act);
        notifyContractor(act, items);
        return toView(act, items, receipts, estimateNames(items), actPhotos.of(act));
    }

    @Transactional
    public QuestionResponse question(String token, QuestionRequest req, String clientIp) {
        WorkAct act = resolveShareableAct(token);
        Project project = act.getProject();
        ProjectMessage saved = messageRepository.save(ProjectMessage.builder()
                .project(project)
                .authorName(blankToNull(req.authorName()))
                .authorPhone(blankToNull(req.authorPhone()))
                .message(req.message().trim())
                .authorIp(clientIp)
                .build());
        User contractor = project.getOwner();
        masterNotifier.notify(contractor, new MasterNotifier.Notice(
                messages.getMessage("push.question.title", null, LocalizationConfig.UKRAINIAN),
                "«Акт № " + act.getNumber() + "»: " + saved.getMessage(),
                "/projects/" + project.getId(),
                "💬 Клієнт поставив питання до акта № " + act.getNumber() + "\nОбʼєкт: " + project.getName()));
        return QuestionResponse.from(saved);
    }

    /** The database part closes before the print: this is anonymous, and a pool has ten connections. */
    public byte[] pdf(String token) throws IOException, DocumentException {
        PdfRenderLog.Traced<WorkActPdfService.PdfJob> traced = Transactions.read(transactionManager, () -> {
            WorkAct act = resolveShareableAct(token);
            return new PdfRenderLog.Traced<>(pdfJob(act), PdfRenderLog.Origin.of(act.getProject()));
        });
        byte[] pdf = signedDocuments.print(traced.job());
        pdfRenderLog.record(traced.origin(), PdfRender.Document.ACT, PdfRender.Reader.CLIENT);
        return pdf;
    }

    private WorkActPdfService.PdfJob pdfJob(WorkAct act) {
        Optional<SignedDocumentService.FrozenAct> frozen = signedDocuments.act(act);
        if (frozen.isPresent()) {
            return new WorkActPdfService.PdfJob(frozen.get().pdfModel(), frozen.get().pdfKey());
        }
        List<WorkActItem> items = itemRepository.findByWorkActIdOrderBySortOrderAscIdAsc(act.getId());
        List<WorkActPdfService.ReceiptRow> receipts = receiptRepository
                .findByWorkActIdNewestFirst(act.getId()).stream()
                .map(WorkActPdfService.ReceiptRow::from).toList();
        return new WorkActPdfService.PdfJob(model(act, items, receipts, act.getDocHash(),
                cumulativeCalculator.forDownload(act, items, receiptRepository.sumByWorkActId(act.getId())))
                .withPhotos(actPhotos.rows(act.getId())).loaded(), null);
    }

    /** The photo of one receipt, for the portal's «Чеки та рахунки» block. Same defense-in-depth as
     *  every other public read: the act must be SENT/SIGNED, and the receipt must belong to it. */
    public ProjectPhotoService.PhotoFile receiptFile(String token, UUID receiptId) throws IOException {
        UUID actId = Transactions.read(transactionManager, () -> resolveShareableAct(token).getId());
        return receiptService.readPublicFile(actId, receiptId);
    }

    /** A photo the master put with the act (V234) — the signed copy, or the live picture of an unsigned
     *  act. Only a photo of THIS act's list is served; the act must be SENT/SIGNED like every read. */
    public ProjectPhotoService.PhotoFile photoFile(String token, UUID photoId) throws IOException {
        ActPhotos.Photo photo = Transactions.read(transactionManager, () -> actPhotos.of(resolveShareableAct(token))
                .stream()
                .filter(p -> p.photoId().equals(photoId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Photo not found")));
        return actPhotos.open(photo);
    }

    // ---- token resolution -------------------------------------------------

    /** ACT token → the act's id, or a neutral 404 on every failure (unknown/revoked/expired). */
    private UUID actIdByToken(String token) {
        if (token == null || token.isBlank()) {
            throw new ResourceNotFoundException("Share link not found");
        }
        ProjectShareLink link = linkRepository.findByTokenAndKind(token, ShareLinkKind.ACT).orElse(null);
        if (link == null || !link.isUsable(Instant.now()) || link.getWorkAct() == null) {
            throw new ResourceNotFoundException("Share link not found");
        }
        return link.getWorkAct().getId();
    }

    /** ACT token → the act itself, for the read paths. */
    private WorkAct resolveActByToken(String token) {
        return actRepository.findById(actIdByToken(token))
                .orElseThrow(() -> new ResourceNotFoundException("Act not found"));
    }

    /** As above, but also requires the act be in a client-visible status (SENT/SIGNED) — a DRAFT is
     *  a 404 even with a valid token (the token existing is never sufficient). */
    private WorkAct resolveShareableAct(String token) {
        WorkAct act = resolveActByToken(token);
        if (act.getStatus() != WorkActStatus.SENT && act.getStatus() != WorkActStatus.SIGNED) {
            throw new ResourceNotFoundException("Act not available");
        }
        return act;
    }

    // ---- view building ----------------------------------------------------

    private PublicActView toView(WorkAct act) {
        // A signed act reads as it was signed (B-76): the object's name, the master's, the client's.
        Optional<SignedDocumentService.FrozenAct> frozen = signedDocuments.act(act);
        if (frozen.isPresent()) {
            SignedDocumentService.FrozenAct f = frozen.get();
            return toView(f.act(), f.items(), f.receipts(), f.estimateNames(), ActPhotos.frozen(f));
        }
        List<WorkActItem> items = itemRepository.findByWorkActIdOrderBySortOrderAscIdAsc(act.getId());
        return toView(act, items, receiptRepository.findByWorkActIdNewestFirst(act.getId()), estimateNames(items),
                actPhotos.live(act.getId()));
    }

    private PublicActView toView(WorkAct act, List<WorkActItem> items, List<WorkActReceipt> receipts,
                                 Map<UUID, String> names, List<ActPhotos.Photo> photos) {
        BigDecimal total = BigDecimal.ZERO.setScale(MONEY_SCALE, ROUNDING);
        List<PublicActView.Item> itemViews = new ArrayList<>(items.size());
        for (WorkActItem it : items) {
            total = total.add(it.getLineTotal());
            itemViews.add(new PublicActView.Item(
                    it.getName(), it.getCategory(),
                    it.getEstimateId() == null ? null : names.get(it.getEstimateId()),
                    UnitLabel.ua(it.getUnit()), it.getQuantity(), it.getUnitPrice(), it.getLineTotal()));
        }
        BigDecimal receiptsTotal = BigDecimal.ZERO.setScale(MONEY_SCALE, ROUNDING);
        List<PublicActView.Receipt> receiptViews = new ArrayList<>(receipts.size());
        for (WorkActReceipt r : receipts) {
            if (!r.isItemized()) {
                // Paid less returned (V115); itemized = billed by act lines instead.
                receiptsTotal = receiptsTotal.add(r.billedAmount());
            }
            receiptViews.add(new PublicActView.Receipt(r.getId(), r.getLabel(), r.getIssuedAt(),
                    r.getAmount(), r.getReturnedAmount(), r.getStorageKey() != null, r.isItemized()));
        }
        BigDecimal advance = act.getAdvanceOffset() == null
                ? BigDecimal.ZERO.setScale(MONEY_SCALE, ROUNDING) : act.getAdvanceOffset();
        // The client owes the works plus the re-billed receipts, less any advance already paid.
        BigDecimal payable = total.add(receiptsTotal).subtract(advance)
                .max(BigDecimal.ZERO).setScale(MONEY_SCALE, ROUNDING);
        Project project = act.getProject();
        User owner = project.getOwner();
        Client client = project.getClient();
        return new PublicActView(
                act.getNumber(), act.getTitle(), act.getKind().name(), act.getStatus().name(),
                act.getIssuedAt(), act.getPeriodFrom(), act.getPeriodTo(), act.getContractRef(),
                project.getName(), project.getAddress(),
                contractorName(owner), clientName(client),
                itemViews, receiptViews, total, receiptsTotal, act.getAdvanceOffset(), payable,
                HryvniaInWords.format(payable),
                act.getSignedAt(), act.getSignerName(), act.getVersion(), project.isSample(),
                PayoutDetails.of(owner, project),
                photos.stream().map(p -> new PublicActView.Photo(p.photoId(), p.caption(), p.hiddenWorks(), p.stamp()))
                        .toList());
    }

    private Map<UUID, String> estimateNames(List<WorkActItem> items) {
        Map<UUID, String> names = new HashMap<>();
        items.stream().map(WorkActItem::getEstimateId).filter(Objects::nonNull).distinct().forEach(id ->
                estimateRepository.findById(id).ifPresent(e ->
                        // The client reads these: a copy's stored «Санвузол +20%» told him the markup (B-98).
                        names.put(id, e.getName() == null || e.getName().isBlank()
                                ? "Кошторис" : ClientSafeName.of(e.getName().trim()))));
        return names;
    }

    private WorkActPdfService.PdfModel model(WorkAct act, List<WorkActItem> items,
                                             List<WorkActPdfService.ReceiptRow> receipts, String docHash,
                                             WorkActPdfService.CumulativeReference cumulative) {
        Project project = act.getProject();
        return new WorkActPdfService.PdfModel(
                project.getOwner(), project, project.getClient(), act, items, receipts,
                estimateNames(items), docHash, cumulative);
    }

    // ---- side effects -----------------------------------------------------

    /**
     * «Клієнт підписав акт» — pushed AFTER the commit (review B-81). {@code @Async} alone was not
     * enough: it made the send concurrent with the commit rather than dependent on it, so a sign
     * that lost its optimistic lock still told the master the act was signed.
     */
    private void notifyContractor(WorkAct act, List<WorkActItem> items) {
        // «До сплати», not the works subtotal (review B-85). The push is the first and often only
        // figure the master reads about a signature, and the act's own «До сплати» adds the
        // re-billed receipts and nets off the advance — on an act carrying 8 000 ₴ of material the
        // two differ by that much, and the smaller number is the one he was told.
        BigDecimal works = items.stream().map(WorkActItem::getLineTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal advance = act.getAdvanceOffset() == null ? BigDecimal.ZERO : act.getAdvanceOffset();
        BigDecimal receipts = receiptRepository.sumByWorkActId(act.getId());
        BigDecimal payable = works
                .add(receipts == null ? BigDecimal.ZERO : receipts)
                .subtract(advance)
                .max(BigDecimal.ZERO);
        String title = messages.getMessage("push.act-signed",
                new Object[]{act.getSignerName(), money(payable)}, LocalizationConfig.UKRAINIAN);
        User owner = act.getProject().getOwner();
        String body = "Акт № " + act.getNumber();
        String url = "/projects/" + act.getProject().getId();
        // After the commit (B-81) — MasterNotifier waits for it on both channels.
        masterNotifier.notify(owner, new MasterNotifier.Notice(title, body, url,
                "✅ Клієнт підписав акт № " + act.getNumber() + "\nОбʼєкт: " + act.getProject().getName()));
    }

    // ---- helpers ----------------------------------------------------------

    private static String contractorName(User owner) {
        return ContractorName.actDisplay(owner);
    }

    private static String clientName(Client client) {
        if (client == null) return "";
        if (notBlank(client.getLegalName())) return client.getLegalName().trim();
        return client.getFullName();
    }

    private static String money(BigDecimal amount) {
        return amount.setScale(MONEY_SCALE, ROUNDING).toPlainString() + " грн";
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
