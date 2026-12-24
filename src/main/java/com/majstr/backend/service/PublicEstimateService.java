package com.majstr.backend.service;

import com.lowagie.text.DocumentException;
import com.majstr.backend.dto.PublicEstimateItemView;
import com.majstr.backend.dto.PublicEstimateView;
import com.majstr.backend.dto.PublicPortalView;
import com.majstr.backend.dto.QuestionRequest;
import com.majstr.backend.dto.QuestionResponse;
import com.majstr.backend.dto.SignRequest;
import com.majstr.backend.entity.Client;
import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateKind;
import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.ProjectMessage;
import com.majstr.backend.entity.EstimateShareLink;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.PercentBaseKind;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ProjectPhoto;
import com.majstr.backend.entity.ShareLinkKind;
import com.majstr.backend.entity.ProjectShareLink;
import com.majstr.backend.entity.ProjectStatus;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.config.LocalizationConfig;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.DocumentChangedException;
import com.majstr.backend.exception.EstimateSignedException;
import com.majstr.backend.exception.InvalidEstimateStatusException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.exception.WorkActConflictException;
import com.majstr.backend.feature.Feature;
import com.majstr.backend.feature.FeatureGuard;
import com.majstr.backend.entity.PaymentReceipt;
import com.majstr.backend.repository.EstimateItemRepository;
import com.majstr.backend.repository.ProjectMessageRepository;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.EstimateShareLinkRepository;
import com.majstr.backend.repository.PaymentReceiptRepository;
import com.majstr.backend.repository.ProjectRepository;
import com.majstr.backend.repository.ProjectShareLinkRepository;
import com.majstr.backend.repository.WorkActItemRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Everything a client can reach without authentication. Three token families
 * resolve here: the legacy per-estimate {@code ?t=} links (kept alive for URLs
 * already sent out), the SIGNATURE portal {@code ?p=} links ({@link ShareLinkKind#PORTAL},
 * any-status estimates, for signing, never payments), and the ECONOMY portal {@code ?e=} links
 * ({@link ShareLinkKind#ECONOMY}, SIGNED acts only, optional payments card). Sign / question / PDF
 * share one core; only the token resolution — and which kind it must resolve against — differs.
 */
@Service
@RequiredArgsConstructor
public class PublicEstimateService {

    private static final int MONEY_SCALE = 2;
    private static final RoundingMode MONEY_ROUNDING = RoundingMode.HALF_UP;

    private final EstimateShareLinkRepository shareLinkRepository;
    private final ProjectShareLinkRepository projectShareLinkRepository;
    private final PaymentReceiptRepository paymentReceiptRepository;
    private final EstimateRepository estimateRepository;
    private final EstimateItemRepository itemRepository;
    private final ProjectMessageRepository messageRepository;
    private final EstimateService estimateService;
    private final ProjectPhotoService projectPhotoService;
    private final FeatureGuard featureGuard;
    private final MasterNotifier masterNotifier;
    private final WorkActItemRepository workActItemRepository;
    private final MaterialRefundCalculator refundCalculator;
    private final MessageSource messages;
    private final SignedDocumentService signedDocuments;
    private final PlatformTransactionManager transactionManager;
    private final PortalPreviewTokens previewTokens;
    private final ProjectRepository projectRepository;
    private final ClientViews clientViews;

    /**
     * The SIGNED estimate this one replaces, or {@code null} when nothing is superseded — and a 409
     * when superseding it would break the object's money (B-64).
     *
     * <p>Acts that have already closed work against the parent are the case nothing here can
     * resolve: uncounting it takes that accepted work out of «За договором» while the acts go on
     * counting it, and the copy's positions are new ids with {@code done = 0}, so the same metre of
     * wall can be acted a second time. The client is told to call the master rather than handed a
     * signature that quietly breaks the figures — which is why this runs BEFORE the document is
     * stamped.</p>
     */
    private Estimate supersededParent(Estimate estimate) {
        if (estimate.getDuplicatedFromId() == null) {
            return null;
        }
        Estimate parent = estimateRepository.findById(estimate.getDuplicatedFromId()).orElse(null);
        if (parent == null || parent.getStatus() != EstimateStatus.SIGNED) {
            return null;
        }
        requireSupersedable(parent);
        return parent;
    }

    /**
     * Sibling copies of the same parent that this signature replaces (review B-73).
     *
     * <p>A master can price three variants off one sheet and send them all. {@code doSign} only
     * ever looked at the PARENT, so two siblings could both be SIGNED ∧ counted and «За договором»
     * read the sum of two quotes for one job — the exact double the parent supersede exists to
     * prevent, one level sideways.</p>
     *
     * <p>The answer is the one the parent already gets, for the same reason: the signature is a
     * historical fact, so the earlier sibling keeps it and is merely UNCOUNTED, with
     * {@code superseded_by_estimate_id} recording which variant won. Refusing the client's tap
     * instead would hand him an error only the master can fix (B-28) over a decision the master
     * made when he sent two links. A sibling that signed acts cannot be uncounted at all (B-64),
     * and then the refusal is unavoidable.</p>
     */
    private List<Estimate> supersededSiblings(Estimate estimate) {
        if (estimate.getDuplicatedFromId() == null) {
            return List.of();
        }
        List<Estimate> siblings = estimateRepository.findByDuplicatedFromId(estimate.getDuplicatedFromId())
                .stream()
                .filter(e -> !e.getId().equals(estimate.getId()))
                .filter(e -> e.getStatus() == EstimateStatus.SIGNED && e.isCountInEconomy())
                .toList();
        siblings.forEach(this::requireSupersedable);
        return siblings;
    }

    /**
     * Uncounting an estimate that acts close erases accepted work (B-64) — 409 instead. Any act that
     * is still alive counts, as on the master's own doors ({@code EstimateService#requireNoActs}): a
     * SENT act on the parent can never be signed once the copy's signature uncounts it (B-90). The
     * doors' second half — an ADDENDUM a signed act created — cannot be a parent: it has no ⋮, so it
     * is never duplicated.
     */
    private void requireSupersedable(Estimate signed) {
        if (workActItemRepository.existsLiveActLineForEstimate(signed.getId())) {
            throw new WorkActConflictException("error.estimate.parent-has-acts",
                    "ESTIMATE_HAS_SIGNED_ACTS");
        }
    }

    // ---- legacy per-estimate token (?t=) ----------------------------------

    @Transactional(readOnly = true)
    public PublicEstimateView view(String token) {
        Estimate estimate = resolveEstimate(token);
        clientViews.opened(List.of(estimate.getId()));
        return buildView(estimate);
    }

    @Transactional
    public PublicEstimateView sign(String token, SignRequest req, String clientIp) {
        Estimate estimate = resolveEstimate(token);
        doSign(estimate, req, clientIp);
        return buildView(estimate);
    }

    @Transactional
    public QuestionResponse askQuestion(String token, QuestionRequest req, String clientIp) {
        return doAsk(resolveEstimate(token), req, clientIp);
    }

    /** The database part closes before the render: these are anonymous, and a pool has ten connections. */
    public byte[] renderPdf(String token) throws IOException, DocumentException {
        return estimateService.renderForClient(() -> resolveEstimate(token));
    }

    /**
     * Streams a photo the master shared with the client. The token resolves to the object;
     * only a SHARED photo of that same object is served (a private / receipt photo, or a
     * photo of another object, is a 404) — the client never reaches private assets.
     */
    public ProjectPhotoService.PhotoFile readSharedPhoto(String token, UUID photoId) throws IOException {
        UUID projectId = Transactions.read(transactionManager,
                () -> resolveEstimate(token).getProject().getId());
        return projectPhotoService.readSharedFile(projectId, photoId);
    }

    // ---- the master's own preview (?v=) -----------------------------------

    /**
     * The client's page for one estimate, read through a preview pass ({@link PortalPreviewTokens}):
     * the same view the {@code ?t=} link builds, with no door to write through — no signature, no
     * question, no PDF exists under it. A pass that is forged, expired, or names an estimate that is
     * gone (or an ADDENDUM) is the same neutral 404 as a dead link.
     */
    @Transactional(readOnly = true)
    public PublicEstimateView viewPreview(String token) {
        return buildView(resolvePreview(token));
    }

    public ProjectPhotoService.PhotoFile readPreviewPhoto(String token, UUID photoId) throws IOException {
        UUID projectId = Transactions.read(transactionManager,
                () -> resolvePreview(token).getProject().getId());
        return projectPhotoService.readSharedFile(projectId, photoId);
    }

    /**
     * The object's SIGNATURE portal through a portal preview pass: the estimates the master ticked,
     * NOT the published set, in the portal's own order (oldest first). Only estimates of the pass's
     * object that are still not SIGNED are shown — what the publish itself would show. A dead pass,
     * or an object that is gone, is the neutral 404.
     */
    @Transactional(readOnly = true)
    public PublicPortalView viewPortalPreview(String token) {
        PortalPreviewTokens.PortalPass pass = resolvePortalPreview(token);
        Project project = projectRepository.findById(pass.projectId())
                .orElseThrow(() -> new ResourceNotFoundException("Preview not found"));
        List<Estimate> visible = estimateRepository.findAllById(pass.estimateIds()).stream()
                .filter(e -> e.getProject().getId().equals(project.getId()))
                .filter(e -> e.getStatus() != EstimateStatus.SIGNED && e.getKind() != EstimateKind.ADDENDUM)
                .sorted(Comparator.comparing(Estimate::getCreatedAt))
                .toList();
        return signaturePortal(project, visible);
    }

    public ProjectPhotoService.PhotoFile readPortalPreviewPhoto(String token, UUID photoId) throws IOException {
        return projectPhotoService.readSharedFile(resolvePortalPreview(token).projectId(), photoId);
    }

    private PortalPreviewTokens.PortalPass resolvePortalPreview(String token) {
        return previewTokens.portalOf(token)
                .orElseThrow(() -> new ResourceNotFoundException("Preview not found"));
    }

    private Estimate resolvePreview(String token) {
        return previewTokens.estimateOf(token)
                .flatMap(estimateRepository::findById)
                .filter(e -> e.getKind() != EstimateKind.ADDENDUM)
                .orElseThrow(() -> new ResourceNotFoundException("Preview not found"));
    }

    // ---- SIGNATURE portal token (?p=) --------------------------------------

    /**
     * The SIGNATURE portal never has a payments card — it exists to get an estimate signed, not
     * to show money. {@code payments_visible} on the link is an ECONOMY-only concept now.
     *
     * <p>Deliberately does NOT filter out a SIGNED estimate here: {@code signPortal} returns this
     * same view immediately after signing, and the client needs to see the estimate they just
     * signed render with its «✓ Підписано» confirmation banner (existing behavior, {@code
     * renderSection}'s {@code signedBanner}) — a status-based filter here would make it vanish
     * from its own confirmation response instead. A SIGNED estimate whose {@code portalVisible}
     * flag is genuinely stale (from before this session, unrelated to any signing that just
     * happened) is instead kept out of what {@link ProjectPortalService#state} reports as visible,
     * so the master's own share-sheet ticked-set — and therefore every future re-publish — drops
     * it for real; see that class for the actual fix.</p>
     */
    @Transactional(readOnly = true)
    public PublicPortalView viewPortal(String token) {
        Project project = resolveLink(token, ShareLinkKind.PORTAL).getProject();
        List<Estimate> visible = estimateRepository.findByProjectIdAndPortalVisibleTrueOrderByCreatedAtAsc(project.getId());
        clientViews.opened(visible.stream().map(Estimate::getId).toList());
        return signaturePortal(project, visible);
    }

    /** The SIGNATURE portal page for one object and the estimates it shows — the link and the preview alike. */
    private PublicPortalView signaturePortal(Project project, List<Estimate> visible) {
        Map<UUID, List<PublicEstimateView.SharedPhoto>> receipts = receiptsByEstimate(project.getId());
        List<PublicPortalView.Section> sections = visible.stream().map(e -> sectionOf(e, receipts)).toList();
        Client client = project.getClient();
        User contractor = project.getOwner();
        List<PublicEstimateView.SharedPhoto> sharedPhotos = sharedPhotoViews(projectPhotoService.sharedPhotos(project.getId()));
        return new PublicPortalView(
                PublicPortalView.Mode.SIGNATURE,
                contractorOf(contractor),
                new PublicEstimateView.ProjectSummary(
                        project.getName(),
                        project.getAddress(),
                        client == null ? null : client.getFullName(),
                        project.isSample(),
                        project.isPortalSummaryAtBottom()),
                sections,
                sharedPhotos,
                null,
                PayoutDetails.of(contractor, project));
    }

    @Transactional
    public PublicPortalView signPortal(String token, UUID estimateId, SignRequest req, String clientIp) {
        Estimate estimate = resolvePortalEstimate(token, estimateId);
        doSign(estimate, req, clientIp);
        // The page as it now stands, WITHOUT the «відкрив» stamp (deep review A1): the client is signing, not
        // opening, and a stamp here would wait on the very row this signature holds.
        Project project = resolveLink(token, ShareLinkKind.PORTAL).getProject();
        return signaturePortal(project,
                estimateRepository.findByProjectIdAndPortalVisibleTrueOrderByCreatedAtAsc(project.getId()));
    }

    @Transactional
    public QuestionResponse askPortalQuestion(String token, UUID estimateId, QuestionRequest req, String clientIp) {
        return doAsk(resolvePortalEstimate(token, estimateId), req, clientIp);
    }

    public byte[] renderPortalPdf(String token, UUID estimateId) throws IOException, DocumentException {
        return estimateService.renderForClient(() -> resolvePortalEstimate(token, estimateId));
    }

    public ProjectPhotoService.PhotoFile readPortalSharedPhoto(String token, UUID photoId) throws IOException {
        UUID projectId = Transactions.read(transactionManager,
                () -> resolveProject(token, ShareLinkKind.PORTAL).getId());
        return projectPhotoService.readSharedFile(projectId, photoId);
    }

    // ---- ECONOMY portal token (?e=) ----------------------------------------

    /** Acts are already SIGNED and immutable — no sign endpoint exists for this mode, only
     *  view / question / PDF / photo, same core as the SIGNATURE portal. */
    @Transactional(readOnly = true)
    public PublicPortalView viewEconomyPortal(String token) {
        ProjectShareLink link = resolveLink(token, ShareLinkKind.ECONOMY);
        Project project = link.getProject();
        List<PublicPortalView.Section> sections = economySections(project.getId());
        Client client = project.getClient();
        User contractor = project.getOwner();
        List<PublicEstimateView.SharedPhoto> sharedPhotos = sharedPhotoViews(projectPhotoService.sharedPhotos(project.getId()));
        PublicPortalView.PaymentsCard paymentsCard = link.isPaymentsVisible()
                ? buildPaymentsCard(project.getId(), sections)
                : null;
        return new PublicPortalView(
                PublicPortalView.Mode.ECONOMY,
                contractorOf(contractor),
                new PublicEstimateView.ProjectSummary(
                        project.getName(),
                        project.getAddress(),
                        client == null ? null : client.getFullName(),
                        project.isSample(),
                        project.isPortalSummaryAtBottom()),
                sections,
                sharedPhotos,
                paymentsCard,
                PayoutDetails.of(contractor, project));
    }

    /**
     * What the ECONOMY portal shows, and therefore what its «За договором» adds up to (review B-66,
     * B-103).
     *
     * <p>Every SIGNED and <b>counted</b> estimate of the object — the same set the master's own
     * «За договором» sums, with no picker in between (owner decision 2026-10-09). A signed estimate
     * is one the client already read, online or on the paper the master handed him; a forgotten
     * tick only ever showed him «Залишок 0» while part of the deal was unpaid. Counted, because a
     * SUPERSEDED parent stays SIGNED forever: the pair showed 97 500 ₴ for one 47 500 ₴ job.</p>
     *
     * <p>The addition is the ADDENDUM. It is SIGNED and counted, and by design never shared — so
     * extras the client accepted ON AN ACT were in «Отримано» but not in «За договором», and a
     * client still owing 3 000 ₴ of extras read «Залишок 0». Nothing is disclosed by showing it: an
     * ADDENDUM is the record of lines and receipts that were printed on the act he signed, and it
     * already names itself for him («Додаткові роботи до акта № 3»). It rides along only when the
     * object has a contract — extras alone would be a bill out of nowhere.</p>
     */
    private List<PublicPortalView.Section> economySections(UUID projectId) {
        List<Estimate> deal = estimateRepository.findByProjectIdOrderByCreatedAtDesc(projectId).stream()
                .filter(PublicEstimateService::isTheDeal)
                .sorted(Comparator.comparing(Estimate::getCreatedAt))
                .toList();
        if (deal.stream().allMatch(e -> e.getKind() == EstimateKind.ADDENDUM)) {
            return List.of();
        }
        List<Estimate> all = new ArrayList<>(deal.stream().filter(e -> e.getKind() != EstimateKind.ADDENDUM).toList());
        deal.stream().filter(e -> e.getKind() == EstimateKind.ADDENDUM).forEach(all::add);
        Map<UUID, List<PublicEstimateView.SharedPhoto>> receipts = receiptsByEstimate(projectId);
        return all.stream().map(e -> sectionOf(e, receipts)).toList();
    }

    /** SIGNED ∧ counted — what the ECONOMY portal shows, and the one rule both its page and the
     *  estimate PDF/question doors behind it ask (B-103). */
    static boolean isTheDeal(Estimate e) {
        return e.getStatus() == EstimateStatus.SIGNED && e.isCountInEconomy();
    }

    @Transactional
    public QuestionResponse askEconomyQuestion(String token, UUID estimateId, QuestionRequest req, String clientIp) {
        return doAsk(resolveEconomyEstimate(token, estimateId), req, clientIp);
    }

    public byte[] renderEconomyPdf(String token, UUID estimateId) throws IOException, DocumentException {
        return estimateService.renderForClient(() -> resolveEconomyEstimate(token, estimateId));
    }

    public ProjectPhotoService.PhotoFile readEconomySharedPhoto(String token, UUID photoId) throws IOException {
        UUID projectId = Transactions.read(transactionManager,
                () -> resolveProject(token, ShareLinkKind.ECONOMY).getId());
        return projectPhotoService.readSharedFile(projectId, photoId);
    }

    /**
     * {@code contractedTotal} sums the sections passed in — every SIGNED ∧ counted estimate plus the
     * ADDENDUM, the same figure as the master's own «За договором» (B-103; the old «shared sections
     * only» rule showed «Залишок 0» to a client still owing for a sheet nobody ticked).
     * {@code received}/{@code receipts} are object-level: payments were never tied to one estimate.
     * Plan stages are NOT shown (review 2026-11-04): the PWA no longer has a payment plan, so a
     * stage left from before could still read «прострочено» to the client with no way for the
     * master to remove it. A receipt recorded against a stage keeps the stage's name as its label.
     */
    private PublicPortalView.PaymentsCard buildPaymentsCard(UUID objectId, List<PublicPortalView.Section> sections) {
        BigDecimal contracted = sections.stream()
                .map(PublicPortalView.Section::total)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        List<PaymentReceipt> allReceipts =
                paymentReceiptRepository.findByProjectIdOrderByReceivedAtAscCreatedAtAsc(objectId);

        List<PublicPortalView.ReceiptRow> receiptRows = new ArrayList<>();
        BigDecimal received = BigDecimal.ZERO;
        for (PaymentReceipt r : allReceipts) {
            received = received.add(r.getAmount());
            receiptRows.add(new PublicPortalView.ReceiptRow(receiptLabel(r), r.getAmount(), r.getReceivedAt()));
        }

        // The client was shown the same wrong remaining the master was (B-65): a payment ticked
        // «повернення за матеріал» paid off work it never bought, so the portal said the object was
        // settled while part of the contract was still unpaid. Material money is material in full,
        // exactly as on the master's side.
        MaterialRefundSplit split = refundCalculator.forObject(objectId);
        BigDecimal remaining = contracted.subtract(split.workPaid(received)).max(BigDecimal.ZERO);
        return new PublicPortalView.PaymentsCard(contracted, received, remaining, split.applied(), split.toActs(),
                receiptRows);
    }

    private static String receiptLabel(PaymentReceipt r) {
        if (r.getLabel() != null && !r.getLabel().isBlank()) return r.getLabel();
        if (r.getPlanPayment() != null && r.getPlanPayment().getPurpose() != null) return r.getPlanPayment().getPurpose();
        return "Оплата";
    }

    // ---- shared core ------------------------------------------------------

    private void doSign(Estimate estimate, SignRequest req, String clientIp) {
        User contractor = estimate.getProject().getOwner();
        featureGuard.requireFeature(contractor, Feature.ONLINE_SIGNATURE);
        if (estimate.getStatus() == EstimateStatus.SIGNED) {
            // 409 + code ESTIMATE_SIGNED via the advice — same contract as the
            // contractor-side guard, localized for the portal client.
            throw new EstimateSignedException();
        }
        // No position, nothing to agree to (deep review C4).
        if (estimateRepository.hasNoLines(estimate.getId())) {
            throw EstimateService.emptyEstimate();
        }
        // …and this must still be the estimate he was reading (B-61). An unsigned estimate stays
        // fully editable, so the master can retype a price, add a position or apply a discount
        // between the page load and the tap — and the signature would land on figures the client
        // never saw, under his own name and phone. The @Version the page rendered is what says
        // «this document»; a mismatch is not an error he caused, so the message is «перегляньте
        // ще раз», not a refusal.
        if (req.version() == null || estimate.getVersion() != req.version()) {
            throw new DocumentChangedException("error.estimate.changed", "ESTIMATE_CHANGED");
        }
        applySignature(estimate, req.clientName().trim(), req.phoneOrNull(), clientIp, false);
        Project project = estimate.getProject();
        // Notify the contractor in real time (fail-soft — never breaks signing).
        // Contractor notifications always use the product language (uk base bundle).
        Totals totals = totalsOf(estimate);
        String title = messages.getMessage("push.estimate-signed",
                new Object[]{req.clientName().trim(), formatHryvnia(totals.total())},
                LocalizationConfig.UKRAINIAN);
        String body = pushBody(estimate);
        // After the commit (review B-96): sent from inside the transaction, a signature that then
        // rolled back still told the master «підписано» — the act sign learned this in B-81. MasterNotifier
        // waits for the commit itself. The bot's line names no client and no sum: the push carries those.
        masterNotifier.notify(contractor, new MasterNotifier.Notice(title, body, "/estimates/" + estimate.getId(),
                "✍️ Клієнт підписав " + estimateLabel(estimate, "кошторис") + "\nОбʼєкт: " + project.getName()));
    }

    /**
     * «Погоджено усно» (iteration-assistant-4, owner 2026-12-23): the master marks that the client agreed to this
     * price by word — the estimate becomes SIGNED exactly as by a signature (the snapshot, the superseded duplicate,
     * the economy, the acts, ReopenGuard), with {@code agreed_offline} so the client's page and the PDF say «Погоджено
     * усно (позначив майстер)» and the admin counts it apart. Nobody is notified: he did it himself. A signed or a
     * rejected estimate is refused. The caller has checked the estimate is his.
     */
    @Transactional(rollbackFor = Exception.class)
    public void agreeOffline(UUID estimateId) {
        Estimate estimate = estimateRepository.findById(estimateId)
                .orElseThrow(() -> new ResourceNotFoundException("Estimate not found"));
        if (estimate.getStatus() == EstimateStatus.SIGNED) throw new EstimateSignedException();
        if (estimate.getStatus() == EstimateStatus.REJECTED) {
            throw new InvalidEstimateStatusException("A rejected estimate cannot be agreed");
        }
        // No position, nothing agreed (deep review C4).
        if (estimateRepository.hasNoLines(estimate.getId())) {
            throw EstimateService.emptyEstimate();
        }
        Client client = estimate.getProject().getClient();
        String name = client != null && client.getFullName() != null && !client.getFullName().isBlank()
                ? client.getFullName().trim() : "Погоджено усно";
        applySignature(estimate, name, null, null, true);
    }

    /**
     * What a signature does to the estimate and its object, whoever gave it (the client online, or the master's
     * «Погоджено усно»). Runs inside the signing transaction.
     */
    private void applySignature(Estimate estimate, String signerName, String signerPhone, String signerIp,
                                boolean offline) {
        // The supersede below can refuse this signature (B-64), and it has to refuse it BEFORE the
        // document is stamped: the client is being told to go and talk to the master, so nothing
        // he did may leave a mark.
        Estimate supersededParent = supersededParent(estimate);
        List<Estimate> supersededSiblings = supersededSiblings(estimate);

        estimate.setStatus(EstimateStatus.SIGNED);
        estimate.setSignedAt(Instant.now());
        estimate.setSignerName(signerName);
        estimate.setSignerPhone(signerPhone);
        estimate.setSignerIp(signerIp);
        estimate.setAgreedOffline(offline);
        // Economy counting is default-on and owner-curated (a signed consolidated
        // must stay excluded), so signing no longer force-sets the flag.
        // A duplicate signed while its parent is STILL signed is a real deal replacing an old one,
        // not a second live deal. It used to auto-reopen the parent to DRAFT (applyReopen) — but
        // that rewrote a signature the client really gave and, once work acts exist, could pull a
        // SIGNED estimate out from under an act already sent to the client. The signature is a
        // historical fact, not a state. The ONLY thing that ever needed to happen is that the
        // object's economy stops counting the same deal twice; countInEconomy says exactly that,
        // and the master can flip it back if we guessed wrong. The parent keeps its signature, its
        // signed date, its signer, its place in the Економіка tab — just uncounted in the summary.
        // supersededByEstimateId still records which duplicate replaced it (drives the banner).
        if (supersededParent != null) {
            supersededParent.setCountInEconomy(false);
            supersededParent.setSupersededByEstimateId(estimate.getId());
        }
        // Same rule one level sideways: a variant the client signed earlier is history, not a
        // second live deal (B-73).
        for (Estimate sibling : supersededSiblings) {
            sibling.setCountInEconomy(false);
            sibling.setSupersededByEstimateId(estimate.getId());
        }
        countSignedConsolidation(estimate);
        // A signed estimate means work begins. object-status-unification made the DISPLAYED stage
        // fully derived (a SIGNED estimate alone now drives IN_PROGRESS — see ObjectStage.derive),
        // so this write is no longer load-bearing for anything the UI shows. Left in place anyway:
        // harmless (CANCELLED/COMPLETED still win priority regardless of the raw status column),
        // and cheap insurance against some other future reader of the raw ProjectStatus column.
        Project project = estimate.getProject();
        if (project.getStatus() != ProjectStatus.IN_PROGRESS && project.getStatus() != ProjectStatus.COMPLETED) {
            project.setStatus(ProjectStatus.IN_PROGRESS);
        }
        // What the client just signed is frozen (B-76): the portal, the PDF and every later read
        // show it as it stood at this moment, whatever the master edits in his requisites after.
        signedDocuments.freezeEstimate(estimate,
                itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId()));
    }

    /**
     * A consolidated rollup the client actually SIGNED becomes the contract (review B-68).
     *
     * <p>{@code consolidate()} creates the rollup {@code countInEconomy = false} on purpose — its
     * sources keep counting, and counting both would bill the same work twice. That is right up to
     * the moment the client signs the ROLLUP: «За договором» counts SIGNED ∧ counted, and now
     * nothing on the object is both. A 50 000 ₴ deal the client signed read «За договором 0 ₴», no
     * act could be made against it (the progress picker is SIGNED ∧ counted too), and the payments
     * card asked for nothing.</p>
     *
     * <p>Deliberately narrow: if ANY source is already SIGNED ∧ counted, nothing moves. Those
     * sources ARE the contract, and counting the rollup beside them would double exactly what the
     * original {@code false} was protecting. That leaves the MIXED case (a signed source rolled up
     * together with unsigned ones) under-counted by the unsigned part — recorded as an open
     * question rather than answered by guesswork here.</p>
     *
     * <p>No {@code requireNoActs} on the sources: an act can only close a SIGNED ∧ counted
     * estimate, and we are here precisely because none of them is.</p>
     */
    private void countSignedConsolidation(Estimate rollup) {
        Set<UUID> sourceIds = rollup.getConsolidationSourceIds();
        if (sourceIds == null || sourceIds.isEmpty()) {
            return;
        }
        List<Estimate> sources = estimateRepository.findAllById(sourceIds);
        boolean anyIsTheContract = sources.stream().anyMatch(
                e -> e.getStatus() == EstimateStatus.SIGNED && e.isCountInEconomy());
        if (anyIsTheContract) {
            return;
        }
        rollup.setCountInEconomy(true);
        sources.forEach(e -> e.setCountInEconomy(false));
    }

    private QuestionResponse doAsk(Estimate estimate, QuestionRequest req, String clientIp) {
        ProjectMessage question = ProjectMessage.builder()
                // The object is what a message belongs to now; the estimate rides along as context.
                // Builders let a missing field compile, so this one is only caught by the NOT NULL —
                // i.e. on a real client asking a real question. Covered by a test below.
                .project(estimate.getProject())
                .estimate(estimate)
                .authorName(blankToNull(req.authorName()))
                .authorPhone(blankToNull(req.authorPhone()))
                .message(req.message().trim())
                .authorIp(clientIp)
                .build();
        QuestionResponse saved = QuestionResponse.from(messageRepository.save(question));
        // Notify the contractor in real time (fail-soft — never breaks the question).
        // The body carries the estimate name so the master knows which variant it's about.
        User contractor = estimate.getProject().getOwner();
        String body = estimate.getName() == null || estimate.getName().isBlank()
                ? question.getMessage()
                : "«" + estimate.getName() + "»: " + question.getMessage();
        masterNotifier.notify(contractor, new MasterNotifier.Notice(
                messages.getMessage("push.question.title", null, LocalizationConfig.UKRAINIAN),
                body,
                "/projects/" + estimate.getProject().getId(),
                // The client's words stay in the app: the bot only says there is something to read.
                "💬 Клієнт поставив питання до " + estimateLabel(estimate, "кошторису")
                        + "\nОбʼєкт: " + estimate.getProject().getName()));
        return saved;
    }

    // ---- token resolution -------------------------------------------------

    /**
     * Looks up the legacy share link by raw token. Every failure mode — unknown
     * token, revoked, expired — collapses to the same 404 so attackers
     * cannot probe whether a token exists.
     */
    private Estimate resolveEstimate(String token) {
        if (token == null || token.isBlank()) {
            throw new ResourceNotFoundException("Share link not found");
        }
        EstimateShareLink link = shareLinkRepository.findByToken(token).orElse(null);
        if (link == null || !link.isUsable(Instant.now())) {
            throw new ResourceNotFoundException("Share link not found");
        }
        return link.getEstimate();
    }

    /** Portal token → project, same neutral 404 on every failure mode. */
    private Project resolveProject(String token, ShareLinkKind kind) {
        return resolveLink(token, kind).getProject();
    }

    /** Portal token → the link itself (needed by {@link #viewPortal}/{@link #viewEconomyPortal}
     *  for {@code isPaymentsVisible()}, not just the project it points at). */
    private ProjectShareLink resolveLink(String token, ShareLinkKind kind) {
        if (token == null || token.isBlank()) {
            throw new ResourceNotFoundException("Share link not found");
        }
        // Kind matters here, not just the token: a MESSAGE link must never open a portal, and a
        // SIGNATURE link must never open the ECONOMY one (or vice versa) — a supplier sent the
        // MESSAGE form URL, or a client sent the signing link, must never see prices/money that
        // belong to the other context.
        ProjectShareLink link = projectShareLinkRepository
                .findByTokenAndKind(token, kind).orElse(null);
        if (link == null || !link.isUsable(Instant.now())) {
            throw new ResourceNotFoundException("Share link not found");
        }
        return link;
    }

    /** An estimate is reachable through the SIGNATURE portal only while the master shows it there.
     *  Deliberately allows an already-SIGNED one through — the client still needs to ask a
     *  question about, or download the PDF of, an estimate they (or the master) already signed
     *  while it's shown with its confirmation banner; {@code doSign} itself is what rejects a
     *  double sign (409 {@code ESTIMATE_SIGNED}), not this resolver. */
    private Estimate resolvePortalEstimate(String token, UUID estimateId) {
        Project project = resolveProject(token, ShareLinkKind.PORTAL);
        Estimate estimate = estimateRepository.findById(estimateId).orElse(null);
        if (estimate == null
                || !estimate.getProject().getId().equals(project.getId())
                || !estimate.isPortalVisible()) {
            throw new ResourceNotFoundException("Estimate not found");
        }
        return estimate;
    }

    /** An estimate is reachable through the ECONOMY portal only while the portal shows it —
     *  SIGNED and counted ({@link #isTheDeal}). */
    private Estimate resolveEconomyEstimate(String token, UUID estimateId) {
        Project project = resolveProject(token, ShareLinkKind.ECONOMY);
        Estimate estimate = estimateRepository.findById(estimateId).orElse(null);
        if (estimate == null
                || !estimate.getProject().getId().equals(project.getId())
                || !isTheDeal(estimate)) {
            throw new ResourceNotFoundException("Estimate not found");
        }
        return estimate;
    }

    // ---- view building ----------------------------------------------------

    private record Totals(List<PublicEstimateItemView> items, BigDecimal works, BigDecimal materials,
                          BigDecimal total, BigDecimal deposit, BigDecimal balance,
                          BigDecimal markup, BigDecimal discount,
                          BigDecimal markupPercent, BigDecimal discountPercent) {}

    private Totals totalsOf(Estimate estimate) {
        return totalsOf(estimate, itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimate.getId()));
    }

    private Totals totalsOf(Estimate estimate, List<EstimateItem> items) {
        BigDecimal works = BigDecimal.ZERO.setScale(MONEY_SCALE, MONEY_ROUNDING);
        BigDecimal materials = BigDecimal.ZERO.setScale(MONEY_SCALE, MONEY_ROUNDING);
        List<PublicEstimateItemView> itemViews = items.stream()
                .map(this::toItemView)
                .toList();
        for (PublicEstimateItemView v : itemViews) {
            if (v.type() == ItemType.WORK) {
                works = works.add(v.lineTotal());
            } else {
                materials = materials.add(v.lineTotal());
            }
        }
        BigDecimal total = works.add(materials);
        BigDecimal deposit = estimate.getDepositAmount();
        BigDecimal balance = deposit == null
                ? total
                : total.subtract(deposit).max(BigDecimal.ZERO).setScale(MONEY_SCALE, MONEY_ROUNDING);

        // Same recap the app's black summary panel shows (AdjustNote / adjustTotals) — mirrored
        // here rather than re-derived on the page, so the portal never disagrees with the app.
        BigDecimal markup = BigDecimal.ZERO.setScale(MONEY_SCALE, MONEY_ROUNDING);
        BigDecimal discount = BigDecimal.ZERO.setScale(MONEY_SCALE, MONEY_ROUNDING);
        // Percent (portal-pdf-polish iteration): mirrors TypeBreakdown's own rule — a % is shown
        // ONLY when exactly one live (non-frozen) TOTAL-kind line explains the whole figure. A
        // frozen carried-over line never had a "live" quantity worth showing (TypeBreakdown itself
        // shows it as an amount-only "Перенесені…" row, never a percent), and more than one
        // contributing line has no single percent to report — either way this falls back to
        // sum-only rather than deriving/guessing a blended number nobody's estimate actually has.
        int markupTotalLines = 0;
        int discountTotalLines = 0;
        boolean markupHasFrozen = false;
        boolean discountHasFrozen = false;
        BigDecimal markupQuantity = null;
        BigDecimal discountQuantity = null;
        for (EstimateItem item : items) {
            if (item.getUnit() != Unit.PERCENT || item.getLineTotal() == null) {
                continue;
            }
            boolean isTotalPercent = item.getPercentBaseKind() == PercentBaseKind.TOTAL;
            boolean isFrozenPercent = item.getBaseOriginLabel() != null;
            if (!isTotalPercent && !isFrozenPercent) {
                continue;
            }
            if (item.getLineTotal().signum() > 0) {
                markup = markup.add(item.getLineTotal());
                if (isFrozenPercent) {
                    markupHasFrozen = true;
                } else {
                    markupTotalLines++;
                    markupQuantity = item.getQuantity();
                }
            } else if (item.getLineTotal().signum() < 0) {
                discount = discount.add(item.getLineTotal());
                if (isFrozenPercent) {
                    discountHasFrozen = true;
                } else {
                    discountTotalLines++;
                    discountQuantity = item.getQuantity();
                }
            }
        }
        BigDecimal markupPercent = (markupTotalLines == 1 && !markupHasFrozen && markupQuantity != null)
                ? markupQuantity.abs() : null;
        BigDecimal discountPercent = (discountTotalLines == 1 && !discountHasFrozen && discountQuantity != null)
                ? discountQuantity.abs() : null;
        return new Totals(itemViews, works, materials, total, deposit, balance,
                markup, discount, markupPercent, discountPercent);
    }

    /** The object's estimate-linked shared photos, grouped by estimate — read once per page. */
    private Map<UUID, List<PublicEstimateView.SharedPhoto>> receiptsByEstimate(UUID projectId) {
        Map<UUID, List<PublicEstimateView.SharedPhoto>> out = new HashMap<>();
        List<ProjectPhoto> photos = projectPhotoService.sharedEstimatePhotos(projectId);
        Map<UUID, Long> stamps = projectPhotoService.markupStamps(photos);
        for (ProjectPhoto p : photos) {
            out.computeIfAbsent(p.getEstimateId(), k -> new ArrayList<>())
                    .add(new PublicEstimateView.SharedPhoto(p.getId(), p.getCaption(), stamps.get(p.getId())));
        }
        return out;
    }

    /** Shared photos as the client page lists them, each with its markup's cache-bust stamp. */
    private List<PublicEstimateView.SharedPhoto> sharedPhotoViews(List<ProjectPhoto> photos) {
        Map<UUID, Long> stamps = projectPhotoService.markupStamps(photos);
        return photos.stream()
                .map(p -> new PublicEstimateView.SharedPhoto(p.getId(), p.getCaption(), stamps.get(p.getId())))
                .toList();
    }

    /** This estimate's receipts — a consolidated one also shows its sources', as the app does. */
    private static List<PublicEstimateView.SharedPhoto> receiptsOf(
            Estimate live, Map<UUID, List<PublicEstimateView.SharedPhoto>> byEstimate) {
        List<PublicEstimateView.SharedPhoto> out = new ArrayList<>(byEstimate.getOrDefault(live.getId(), List.of()));
        for (UUID source : live.getConsolidationSourceIds()) {
            out.addAll(byEstimate.getOrDefault(source, List.of()));
        }
        return out;
    }

    private PublicPortalView.Section sectionOf(Estimate live, Map<UUID, List<PublicEstimateView.SharedPhoto>> receipts) {
        // A signed estimate's section reads as it was signed (B-76).
        Optional<SignedDocumentService.FrozenEstimate> frozen = signedDocuments.estimate(live);
        Estimate estimate = frozen.map(SignedDocumentService.FrozenEstimate::estimate).orElse(live);
        Totals t = frozen.map(f -> totalsOf(f.estimate(), f.items())).orElseGet(() -> totalsOf(live));
        return new PublicPortalView.Section(
                estimate.getId(),
                // The heading the client reads. A markup copy used to be named «… +20%» by default,
                // which hands him the crew's prices for a division — review B-74.
                ClientSafeName.of(estimate.getName()),
                estimate.getStatus(),
                estimate.getValidUntil(),
                estimate.getNotes(),
                estimate.getCreatedAt(),
                t.items(),
                t.works(),
                t.materials(),
                t.total(),
                t.markup(),
                t.discount(),
                t.markupPercent(),
                t.discountPercent(),
                signatureOf(estimate),
                estimate.getVersion(),
                receiptsOf(live, receipts));
    }

    private PublicEstimateView buildView(Estimate live) {
        // The single-estimate link shows ONE document, so a signed one is read whole from its
        // snapshot — the master's name and logo, the object, the client (B-76).
        Optional<SignedDocumentService.FrozenEstimate> frozen = signedDocuments.estimate(live);
        Estimate estimate = frozen.map(SignedDocumentService.FrozenEstimate::estimate).orElse(live);
        Project project = estimate.getProject();
        Client client = project.getClient();
        Totals t = frozen.map(f -> totalsOf(f.estimate(), f.items())).orElseGet(() -> totalsOf(live));

        List<PublicEstimateView.SharedPhoto> sharedPhotos = sharedPhotoViews(projectPhotoService.sharedPhotos(project.getId()));

        return new PublicEstimateView(
                contractorOf(project.getOwner()),
                new PublicEstimateView.ProjectSummary(
                        project.getName(),
                        project.getAddress(),
                        client == null ? null : client.getFullName(),
                        project.isSample(),
                        // A layout choice, not a printed value: the LIVE object's, even for a signed page.
                        live.getProject().isPortalSummaryAtBottom()),
                estimate.getStatus(),
                estimate.getValidUntil(),
                estimate.getNotes(),
                estimate.getCreatedAt(),
                t.items(),
                t.works(),
                t.materials(),
                t.total(),
                t.deposit(),
                t.balance(),
                t.markup(),
                t.discount(),
                t.markupPercent(),
                t.discountPercent(),
                signatureOf(estimate),
                sharedPhotos,
                estimate.getVersion(),
                PayoutDetails.of(live.getProject().getOwner(), live.getProject()),
                receiptsOf(live, receiptsByEstimate(project.getId()))
        );
    }

    private PublicEstimateView.Contractor contractorOf(User contractor) {
        // `companyName` is what the portal's header prints, so it carries the display rule: the company,
        // else the name (V190 made the company optional).
        return new PublicEstimateView.Contractor(
                ContractorName.display(contractor),
                contractor.getFullName(),
                ContractorName.phone(contractor),
                contractor.getLogoUrl() == null ? null : "/api/files/" + contractor.getLogoUrl()
        );
    }

    private static PublicEstimateView.Signature signatureOf(Estimate estimate) {
        return estimate.getSignedAt() == null
                ? null
                : new PublicEstimateView.Signature(estimate.getSignedAt(), estimate.getSignerName(),
                        estimate.isAgreedOffline());
    }

    private PublicEstimateItemView toItemView(EstimateItem item) {
        // The STORED amount (V88). The portal is what the client signs: re-deriving the arithmetic
        // in a seventh place is how the page a client agrees to ends up disagreeing with the PDF
        // beside it, and a percentage of the estimate's own subtotal cannot be derived per row.
        BigDecimal line = item.getLineTotal() == null
                ? BigDecimal.ZERO.setScale(MONEY_SCALE, MONEY_ROUNDING)
                : item.getLineTotal();
        return new PublicEstimateItemView(
                item.getType(),
                item.getName(),
                item.getUnit(),
                item.getQuantity(),
                item.getUnitPrice(),
                line,
                item.getSortOrder(),
                item.getCategory(),
                item.getUnit() == Unit.PERCENT ? item.getPercentBaseKind() : null,
                item.getBaseOriginLabel(),
                EstimateLineNote.forClient(item),
                ClientSafeName.of(item.getRoom())
        );
    }

    /** «Питання по кошторису» push body / project name pairing for the sign push. */
    /** «кошторис «Ванна»» in the case the sentence needs — the client-safe name (no «+20%»), or the noun alone. */
    private static String estimateLabel(Estimate estimate, String noun) {
        String name = ClientSafeName.of(estimate.getName());
        return name == null || name.isBlank() ? noun : noun + " «" + name + "»";
    }

    private static String pushBody(Estimate estimate) {
        String projectName = estimate.getProject().getName();
        return estimate.getName() == null || estimate.getName().isBlank()
                ? projectName
                : projectName + " · «" + estimate.getName() + "»";
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    /** Formats an amount as "61 070 ₴" — space-grouped, no decimals. */
    private static String formatHryvnia(BigDecimal amount) {
        DecimalFormatSymbols symbols = new DecimalFormatSymbols();
        symbols.setGroupingSeparator(' '); // non-breaking space
        DecimalFormat df = new DecimalFormat("#,##0", symbols);
        return df.format(amount.setScale(0, RoundingMode.HALF_UP)) + " ₴";
    }
}
