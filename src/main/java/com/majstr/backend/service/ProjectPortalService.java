package com.majstr.backend.service;

import com.majstr.backend.config.PortalProperties;
import com.majstr.backend.dto.ActShareStateResponse;
import com.majstr.backend.dto.ClientPreviewResponse;
import com.majstr.backend.dto.PortalStateResponse;
import com.majstr.backend.dto.ProjectResponse;
import com.majstr.backend.email.EmailService;
import com.majstr.backend.entity.Client;
import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.ShareLinkKind;
import com.majstr.backend.entity.ProjectShareLink;
import com.majstr.backend.entity.User;
import com.majstr.backend.entity.WorkAct;
import com.majstr.backend.entity.WorkActStatus;
import com.majstr.backend.exception.ClientEmailMissingException;
import com.majstr.backend.exception.InvalidEstimateStatusException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.exception.WorkActValidationException;
import com.majstr.backend.feature.Feature;
import com.majstr.backend.feature.FeatureGuard;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.repository.ProjectShareLinkRepository;
import com.majstr.backend.repository.WorkActItemRepository;
import com.majstr.backend.repository.WorkActReceiptRepository;
import com.majstr.backend.repository.WorkActRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/**
 * Owner side of the object-level client portal — TWO separate links, one per intent:
 * {@link ShareLinkKind#PORTAL} (Кошторис tab, any-status estimates, for signature, never
 * payments) and {@link ShareLinkKind#ECONOMY} (Економіка tab, plus an optional payments card).
 * The SIGNATURE portal shows the set the master ticks ({@link Estimate#isPortalVisible()}); the
 * ECONOMY portal has no picker — it shows every SIGNED and counted estimate, the same deal the
 * master's own figures sum (B-103). The public read side is in {@link PublicEstimateService}.
 */
@Service
@RequiredArgsConstructor
public class ProjectPortalService {

    private static final int TOKEN_BYTES = 32;
    private static final SecureRandom RNG = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    /** Distinct query params per kind — legacy {@code ?t=}, signature {@code ?p=}, economy {@code ?e=},
     *  act {@code ?a=}. */
    private static final String PORTAL_PATH = "/portal/index.html?p=";
    private static final String ECONOMY_PATH = "/portal/index.html?e=";
    private static final String ACT_PATH = "/portal/index.html?a=";
    private static final String PREVIEW_PATH = "/portal/index.html?vp=";

    private final ProjectShareLinkRepository linkRepository;
    private final EstimateRepository estimateRepository;
    private final WorkActRepository workActRepository;
    private final WorkActItemRepository workActItemRepository;
    private final WorkActReceiptRepository workActReceiptRepository;
    private final ActReceiptCompleteness receiptCompleteness;
    private final ActLineBinder lineBinder;
    private final ActRepricer repricer;
    private final ActFinalGuard finalGuard;
    private final ActAdvanceGuard advanceGuard;
    private final ActReceiptDuplicateGuard receiptDuplicateGuard;
    private final ProjectService projectService;
    private final FeatureGuard featureGuard;
    private final PortalProperties portalProperties;
    private final EmailService emailService;
    private final PortalPreviewTokens previewTokens;

    // ---- SIGNATURE portal (PORTAL) — Кошторис tab -----------------------------------------

    @Transactional(readOnly = true)
    public PortalStateResponse state(UUID projectId, UUID ownerId) {
        Project project = projectService.loadOwned(projectId, ownerId);
        return stateOf(project, usableLink(projectId, ShareLinkKind.PORTAL),
                ShareLinkKind.PORTAL, ProjectPortalService::isSignaturePortalVisible);
    }

    /**
     * Publishes the SIGNATURE portal: the given estimates become visible for signing, every
     * other estimate of the object is hidden from it. Mints the link on first use and reuses it
     * afterwards (idempotent — one live URL per object per kind). Publishing changes NO status:
     * a DRAFT becomes SENT only when the link leaves the app ({@link #markSent}, review P1-9).
     * Never touches payments — the SIGNATURE portal does not
     * have a payments card, so there is nothing here to toggle. A SIGNED id is coerced to hidden
     * regardless of what was requested — it has "moved" to ECONOMY, the SIGNATURE portal is not a
     * second place to show it (defense-in-depth; the picker never offers one to tick in the first
     * place, since {@link #state} already masks it out of what looks tickable).
     */
    @Transactional
    public PortalStateResponse update(UUID projectId, List<UUID> estimateIds, UUID ownerId) {
        Project project = projectService.loadOwned(projectId, ownerId);
        requireSharable(project.getOwner(), false);
        // An estimate with no position is not put before the client (deep review C4).
        for (UUID id : estimateIds == null ? List.<UUID>of() : estimateIds) {
            if (estimateRepository.hasNoLines(id)) {
                throw EstimateService.emptyEstimate();
            }
        }

        // Publishing no longer flips DRAFT to SENT (review P1-13): the sheet publishes as it OPENS.
        // markSent / sendEmail do, once the link really left.
        applyVisibility(projectId, estimateIds, (estimate, visible) ->
                estimate.setPortalVisible(visible && estimate.getStatus() != EstimateStatus.SIGNED));

        ProjectShareLink link = mintOrReuse(project, ShareLinkKind.PORTAL);
        return stateOf(project, Optional.of(link), ShareLinkKind.PORTAL, ProjectPortalService::isSignaturePortalVisible);
    }

    /**
     * «Подивитися, як побачить клієнт» for the object's SIGNATURE portal (iteration-first-experience):
     * the estimates ticked in the sheet right now, through a ten-minute preview pass — nothing is
     * published, minted or marked, so neither the client's live page nor the funnel moves. The set is
     * checked like a publish (an id from another object is a 404); a SIGNED one is dropped, as the
     * publish drops it. No name required: he may look before giving one.
     */
    /**
     * Where the client's page shows «Зведення» (V202). The object's choice, so every link of it — the
     * portal, the economy page, each estimate's own ?t= — reads the same answer, the ones already sent
     * included. No feature gate: it moves a block, it opens nothing.
     */
    @Transactional
    public ProjectResponse setSummaryAtBottom(UUID projectId, boolean atBottom, UUID ownerId) {
        Project project = projectService.loadOwned(projectId, ownerId);
        project.setPortalSummaryAtBottom(atBottom);
        return projectService.get(projectId, ownerId);
    }

    @Transactional(readOnly = true)
    public ClientPreviewResponse preview(UUID projectId, List<UUID> estimateIds, UUID ownerId) {
        Project project = projectService.loadOwned(projectId, ownerId);
        featureGuard.requireFeature(project.getOwner(), Feature.CLIENT_PORTAL);
        List<UUID> shown = new ArrayList<>();
        applyVisibility(projectId, estimateIds, (estimate, ticked) -> {
            if (ticked && estimate.getStatus() != EstimateStatus.SIGNED) {
                shown.add(estimate.getId());
            }
        });
        return new ClientPreviewResponse(
                portalProperties.publicBaseUrl() + PREVIEW_PATH + previewTokens.issuePortal(projectId, shown),
                previewTokens.expiresAt());
    }

    /**
     * The SIGNATURE portal's link really left (shared or copied): every estimate visible on it that
     * is still a DRAFT becomes SENT. Idempotent — a repeat finds nothing left to flip.
     */
    @Transactional
    public void markSent(UUID projectId, UUID ownerId) {
        Project project = projectService.loadOwned(projectId, ownerId);
        requireSharable(project.getOwner(), false);
        flipVisibleDraftsToSent(projectId);
    }

    private void flipVisibleDraftsToSent(UUID projectId) {
        for (Estimate estimate : estimateRepository.findByProjectIdOrderByCreatedAtDesc(projectId)) {
            if (estimate.isPortalVisible() && estimate.getStatus() == EstimateStatus.DRAFT) {
                estimate.setStatus(EstimateStatus.SENT);
                estimate.setSentAt(java.time.Instant.now());
            }
        }
    }

    /** Emails the SIGNATURE portal link. Requires a published link — the PWA always PUTs first. */
    @Transactional
    public PortalStateResponse sendEmail(UUID projectId, UUID ownerId) {
        Project project = projectService.loadOwned(projectId, ownerId);
        requireSharable(project.getOwner(), true);
        ProjectShareLink link = requireUsableLink(projectId, ShareLinkKind.PORTAL);
        flipVisibleDraftsToSent(projectId);
        emailLink(project, buildUrl(link.getToken(), ShareLinkKind.PORTAL));
        return stateOf(project, Optional.of(link), ShareLinkKind.PORTAL, ProjectPortalService::isSignaturePortalVisible);
    }

    /** A SIGNED estimate reads as never portal-visible, regardless of the stored flag — it has
     *  "moved" to ECONOMY. Masking the READ side (rather than only refusing the WRITE side in
     *  {@link #update}) is what makes a stale pre-existing flag self-heal: the picker seeds its
     *  ticked set from this, so a SIGNED id drops out of what gets re-published on the very next
     *  publish, without needing a data migration. */
    private static boolean isSignaturePortalVisible(Estimate estimate) {
        return estimate.isPortalVisible() && estimate.getStatus() != EstimateStatus.SIGNED;
    }

    // ---- ECONOMY portal — Економіка tab ----------------------------------------------------

    @Transactional(readOnly = true)
    public PortalStateResponse economyState(UUID projectId, UUID ownerId) {
        Project project = projectService.loadOwned(projectId, ownerId);
        return stateOf(project, usableLink(projectId, ShareLinkKind.ECONOMY),
                ShareLinkKind.ECONOMY, PublicEstimateService::isTheDeal);
    }

    /**
     * Publishes the ECONOMY portal: mints/reuses the link and sets the payments toggle. WHICH
     * estimates it shows is not the master's pick (B-103) — every SIGNED and counted one, read at
     * view time, so a sheet signed tomorrow is on the page without anyone reopening this sheet.
     */
    @Transactional
    public PortalStateResponse updateEconomy(UUID projectId, boolean paymentsVisible, UUID ownerId) {
        Project project = projectService.loadOwned(projectId, ownerId);
        requireSharable(project.getOwner(), false);
        ProjectShareLink link = mintOrReuse(project, ShareLinkKind.ECONOMY);
        link.setPaymentsVisible(paymentsVisible);
        return stateOf(project, Optional.of(link), ShareLinkKind.ECONOMY, PublicEstimateService::isTheDeal);
    }

    /**
     * Closes the ECONOMY link (B-103): with no picker, «hide everything» has nothing to untick, so
     * the way to stop a client reading the object's money is to kill his URL. The next publish
     * mints a NEW token — the old one stays dead. Idempotent: no live link is not an error.
     */
    @Transactional
    public PortalStateResponse revokeEconomy(UUID projectId, UUID ownerId) {
        Project project = projectService.loadOwned(projectId, ownerId);
        usableLink(projectId, ShareLinkKind.ECONOMY).ifPresent(link -> link.setRevoked(true));
        return stateOf(project, Optional.empty(), ShareLinkKind.ECONOMY, PublicEstimateService::isTheDeal);
    }

    /** Emails the ECONOMY portal link. Requires a published link — the PWA always PUTs first. */
    @Transactional(readOnly = true)
    public PortalStateResponse sendEconomyEmail(UUID projectId, UUID ownerId) {
        Project project = projectService.loadOwned(projectId, ownerId);
        requireSharable(project.getOwner(), true);
        ProjectShareLink link = requireUsableLink(projectId, ShareLinkKind.ECONOMY);
        emailLink(project, buildUrl(link.getToken(), ShareLinkKind.ECONOMY));
        return stateOf(project, Optional.of(link), ShareLinkKind.ECONOMY, PublicEstimateService::isTheDeal);
    }

    // ---- ACT portal — one link per act (Акти tab) ------------------------------------------

    @Transactional(readOnly = true)
    public ActShareStateResponse actState(UUID actId, UUID ownerId) {
        WorkAct act = loadOwnedAct(actId, ownerId);
        return actStateOf(act, actLink(actId));
    }

    /**
     * Publishes ONE act to its client link: flips a DRAFT act to SENT (a document the client can now
     * see and sign) and mints/reuses the act's own link. A REJECTED act cannot be shared. Idempotent
     * — re-publishing a SENT/SIGNED act just returns the existing link.
     */
    @Transactional
    public ActShareStateResponse updateAct(UUID actId, UUID ownerId) {
        // FOR UPDATE (B-60): DRAFT→SENT is the moment the act becomes signable, and the guards
        // below read the lines and receipts it is being published with.
        WorkAct act = loadOwnedActForUpdate(actId, ownerId);
        requireSharable(act.getProject().getOwner(), false);
        if (act.getStatus() == WorkActStatus.REJECTED) {
            throw new InvalidEstimateStatusException("error.work-act.not-shareable");
        }
        if (act.getStatus() == WorkActStatus.DRAFT) {
            // An empty act must never leave DRAFT (review fix): once SENT the client could sign it,
            // and a SIGNED act is immutable and undeletable.
            if (!workActItemRepository.existsByWorkActId(actId)
                    && !workActReceiptRepository.existsByWorkActId(actId)) {
                throw new WorkActValidationException("error.work-act.empty", "WORK_ACT_EMPTY");
            }
            // A receipt still worth 0 ₴ must not reach the client: once SENT the act is signable,
            // and signing freezes the receipts block into the doc_hash and the ADDENDUM estimate
            // (receipts-batch — a photo is now saved before it is priced).
            receiptCompleteness.requireAllPriced(actId);
            // What the client is about to read is re-derived now (B-87): the last unit's exact
            // remainder and the cumulative adjustments — a draft saved before V141 had none.
            repricer.reprice(act);
            // The estimate behind a linked line must still be closeable, and the act must not be
            // closing more than remains (B-56). Publishing is the door the MASTER controls, so it
            // is the one place he can still be told about it and act on it.
            lineBinder.requireStillValid(act);
            // And the object must not already be closed by a signed підсумковий акт (B-62).
            finalGuard.requireObjectNotClosed(act);
            // …and a FINAL act must leave nothing open behind it (iteration-final-act).
            finalGuard.requireNothingLeftOpen(act);
            // …and the advance may not exceed what the act bills (B-78): the PDF clamps «До сплати»
            // at zero, so a bigger offset tells the client he owes nothing at all.
            advanceGuard.requireAdvanceWithinAct(act);
            // …and no receipt a SIGNED act already billed (B-79): the same slip on two acts bills
            // the client twice, and only the master can decide which act should keep it.
            receiptDuplicateGuard.requireNoReceiptBilledElsewhere(act);
            act.setStatus(WorkActStatus.SENT);
            act.setSentAt(Instant.now());
        }
        return actStateOf(act, Optional.of(mintOrReuseActLink(act)));
    }

    /** Emails the act link to the client. Requires a published link — the PWA always PUTs first. */
    @Transactional(readOnly = true)
    public ActShareStateResponse sendActEmail(UUID actId, UUID ownerId) {
        WorkAct act = loadOwnedAct(actId, ownerId);
        requireSharable(act.getProject().getOwner(), true);
        ProjectShareLink link = actLink(actId)
                .orElseThrow(() -> new ResourceNotFoundException("ACT link not found for act " + actId));
        emailLink(act.getProject(), portalProperties.publicBaseUrl() + ACT_PATH + link.getToken());
        return actStateOf(act, Optional.of(link));
    }

    private WorkAct loadOwnedAct(UUID actId, UUID ownerId) {
        return workActRepository.findByIdAndUserId(actId, ownerId)
                .orElseThrow(() -> new ResourceNotFoundException("Work act not found: " + actId));
    }

    /** As above with the act row locked — the ownership check is by hand because the lock query is
     *  by id alone; a foreign act stays a 404, exactly as the unlocked load answers. */
    private WorkAct loadOwnedActForUpdate(UUID actId, UUID ownerId) {
        WorkAct act = workActRepository.findByIdForUpdate(actId)
                .orElseThrow(() -> new ResourceNotFoundException("Work act not found: " + actId));
        if (!act.getUserId().equals(ownerId)) {
            throw new ResourceNotFoundException("Work act not found: " + actId);
        }
        return act;
    }

    private Optional<ProjectShareLink> actLink(UUID actId) {
        return linkRepository.findFirstByWorkActIdAndRevokedFalseOrderByCreatedAtDesc(actId)
                .filter(l -> l.isUsable(Instant.now()));
    }

    private ProjectShareLink mintOrReuseActLink(WorkAct act) {
        return actLink(act.getId())
                .orElseGet(() -> linkRepository.save(ProjectShareLink.builder()
                        .project(act.getProject())
                        .token(generateToken())
                        .kind(ShareLinkKind.ACT)
                        .workAct(act)
                        .revoked(false)
                        .build()));
    }

    private ActShareStateResponse actStateOf(WorkAct act, Optional<ProjectShareLink> link) {
        boolean shareable = act.getStatus() == WorkActStatus.SENT || act.getStatus() == WorkActStatus.SIGNED;
        String url = link.map(l -> portalProperties.publicBaseUrl() + ACT_PATH + l.getToken()).orElse(null);
        return new ActShareStateResponse(url, url != null && shareable);
    }

    // ---- shared helpers ---------------------------------------------------------------------

    /**
     * Takes the link as an already-resolved {@code Optional} rather than looking it up itself —
     * a caller that just minted/reused/mutated a link (e.g. {@code updateEconomy} setting
     * {@code paymentsVisible}) must pass THAT instance, not trigger a second repository query that
     * would read back the stale pre-mutation row (real bug, caught by
     * {@code updateEconomy_setsExactVisibleSetAndPaymentsVisible_mintsOneLink}).
     */
    private PortalStateResponse stateOf(Project project, Optional<ProjectShareLink> link,
                                         ShareLinkKind kind, Predicate<Estimate> visibleFlag) {
        String url = link.map(l -> buildUrl(l.getToken(), kind)).orElse(null);
        boolean paymentsVisible = link.map(ProjectShareLink::isPaymentsVisible).orElse(false);
        return new PortalStateResponse(url, estimateFlags(project.getId(), visibleFlag), paymentsVisible);
    }

    private Optional<ProjectShareLink> usableLink(UUID projectId, ShareLinkKind kind) {
        return linkRepository.findFirstByProjectIdAndKindAndRevokedFalseOrderByCreatedAtDesc(projectId, kind)
                .filter(l -> l.isUsable(Instant.now()));
    }

    private ProjectShareLink requireUsableLink(UUID projectId, ShareLinkKind kind) {
        return usableLink(projectId, kind)
                .orElseThrow(() -> new ResourceNotFoundException(kind + " link not found for project " + projectId));
    }

    private ProjectShareLink mintOrReuse(Project project, ShareLinkKind kind) {
        return usableLink(project.getId(), kind)
                .orElseGet(() -> linkRepository.save(ProjectShareLink.builder()
                        .project(project)
                        .token(generateToken())
                        .kind(kind)
                        .revoked(false)
                        .build()));
    }

    /** Applies a "these ids, and only these, are visible" set — rejecting rather than
     *  half-applying if an id belongs to no estimate of this object. */
    private void applyVisibility(UUID projectId, List<UUID> estimateIds, BiConsumer<Estimate, Boolean> apply) {
        List<Estimate> estimates = estimateRepository.findByProjectIdOrderByCreatedAtDesc(projectId);
        Set<UUID> wanted = new HashSet<>(estimateIds);
        for (Estimate estimate : estimates) {
            apply.accept(estimate, wanted.remove(estimate.getId()));
        }
        if (!wanted.isEmpty()) {
            throw new ResourceNotFoundException("Estimate not found in project " + projectId + ": " + wanted.iterator().next());
        }
    }

    private List<PortalStateResponse.PortalEstimate> estimateFlags(UUID projectId, Predicate<Estimate> visibleFlag) {
        return estimateRepository.findByProjectIdOrderByCreatedAtDesc(projectId).stream()
                .map(e -> new PortalStateResponse.PortalEstimate(
                        e.getId(), e.getName(), e.getStatus(), e.getCreatedAt(), visibleFlag.test(e)))
                .toList();
    }

    private void emailLink(Project project, String url) {
        Client client = project.getClient();
        if (client == null || client.getEmail() == null || client.getEmail().isBlank()) {
            throw new ClientEmailMissingException("error.client-email-missing");
        }
        User owner = project.getOwner();
        String contractorName = ContractorName.display(owner);
        emailService.sendEstimateShareEmail(
                client.getEmail(), client.getFullName(), contractorName, project.getName(), url);
    }

    /** Same plan + {@link SendReadiness} gate as the per-estimate share, for every link kind: publishing
     *  and marking sent are the master's own send (a name), a {@code send-email} is ours (+ email). */
    private void requireSharable(User owner, boolean ourLetter) {
        featureGuard.requireFeature(owner, Feature.CLIENT_PORTAL);
        if (ourLetter) {
            SendReadiness.weSendTheLetter(owner);
        } else {
            SendReadiness.masterSendsItself(owner);
        }
    }

    private String generateToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RNG.nextBytes(bytes);
        return ENCODER.encodeToString(bytes);
    }

    private String buildUrl(String token, ShareLinkKind kind) {
        String path = kind == ShareLinkKind.ECONOMY ? ECONOMY_PATH : PORTAL_PATH;
        return portalProperties.publicBaseUrl() + path + token;
    }
}
