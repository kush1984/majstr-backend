package com.majstr.backend.service;

import com.majstr.backend.dto.AdminUserDetail;
import com.majstr.backend.dto.AdminUserSummary;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.repository.CatalogItemRepository;
import com.majstr.backend.repository.ClientRepository;
import com.majstr.backend.repository.EstimateRepository;
import com.majstr.backend.entity.Payment;
import com.majstr.backend.entity.PaymentKind;
import com.majstr.backend.repository.OwnerCount;
import com.majstr.backend.repository.PaymentRepository;
import com.majstr.backend.repository.PdfRenderRepository;
import com.majstr.backend.repository.ProjectRepository;
import com.majstr.backend.repository.ReferralRewardRepository;
import com.majstr.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Admin activity read-models: the user list with per-user activity counts
 * (folded in with one grouped query per entity over the page — no N+1) and the
 * full per-master detail funnel. ADMIN-only via the controller / security config.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminUserService {

    // «Активний зараз» for the admin user list — same window the admin panel's own client-side
    // badge uses (admin/index.html's ACTIVE_WINDOW_MS), wider than LastActiveTracker's 5-minute
    // touch throttle so a still-active master doesn't flicker in and out of the bucket.
    private static final Duration ACTIVE_WINDOW = Duration.ofMinutes(15);

    // «Був онлайн за останню добу» — the second bucket, shown right under the active-now one and
    // tinted brand amber by the admin panel. A plain rolling 24h, not "since midnight": the admin
    // opens this at any hour, and a calendar day would empty the bucket every morning.
    private static final Duration RECENT_WINDOW = Duration.ofHours(24);

    private final UserRepository userRepository;
    private final ClientRepository clientRepository;
    private final ProjectRepository projectRepository;
    private final EstimateRepository estimateRepository;
    private final CatalogItemRepository catalogRepository;
    private final PaymentRepository paymentRepository;
    private final ReferralRewardRepository referralRewardRepository;
    private final UpgradeEventService upgradeEventService;
    private final PdfRenderRepository pdfRenderRepository;

    @Transactional(readOnly = true)
    public Page<AdminUserSummary> search(Plan plan, String source, String search, Pageable pageable) {
        return search(plan, source, search, false, pageable);
    }

    /**
     * @param registrationAscending oldest-registered-first for everyone NOT active right now (the
     *                              admin panel's clickable «Реєстрація» header) — the active bucket
     *                              itself always stays pinned first, sorted by most-recently-active.
     */
    @Transactional(readOnly = true)
    public Page<AdminUserSummary> search(Plan plan, String source, String search,
                                          boolean registrationAscending, Pageable pageable) {
        // One clock read for both cutoffs — two Instant.now() calls could straddle a tick and put a
        // user in neither bucket.
        Instant now = Instant.now();
        Page<User> page = userRepository.searchAdmin(
                plan, source, search, now.minus(ACTIVE_WINDOW), now.minus(RECENT_WINDOW),
                registrationAscending, pageable);
        List<UUID> ids = page.getContent().stream().map(User::getId).toList();
        if (ids.isEmpty()) {
            return page.map(AdminUserSummary::from);
        }
        // One grouped query per entity for the whole page (not per user).
        Map<UUID, Long> clients = toMap(clientRepository.countByOwnerIdIn(ids));
        Map<UUID, Long> projects = toMap(projectRepository.countByOwnerIdIn(ids));
        Map<UUID, Long> estimates = toMap(estimateRepository.countByProjectOwnerIdIn(ids));
        Map<UUID, Long> signed = toMap(
                estimateRepository.countByProjectOwnerIdInAndStatus(ids, EstimateStatus.SIGNED));
        Map<UUID, Long> sent = toMap(
                estimateRepository.countByProjectOwnerIdInAndStatus(ids, EstimateStatus.SENT));
        Set<UUID> madePdf = new HashSet<>(pdfRenderRepository.findMasterPdfOwnersIn(ids));
        return page.map(u -> AdminUserSummary.of(
                u,
                clients.getOrDefault(u.getId(), 0L),
                projects.getOrDefault(u.getId(), 0L),
                estimates.getOrDefault(u.getId(), 0L),
                signed.getOrDefault(u.getId(), 0L),
                // «Поділився» here is the funnel's rule (SENT or SIGNED), as on the user card.
                madePdf.contains(u.getId())
                        && sent.getOrDefault(u.getId(), 0L) + signed.getOrDefault(u.getId(), 0L) == 0
        ));
    }

    @Transactional(readOnly = true)
    public AdminUserDetail detail(UUID userId) {
        // Eager-fetch trades (open-in-view off) — same guard as the rest of the app.
        User user = userRepository.findWithTradesById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));

        Map<EstimateStatus, Long> byStatus = new EnumMap<>(EstimateStatus.class);
        for (Object[] row : estimateRepository.countByStatusForOwner(userId)) {
            byStatus.put((EstimateStatus) row[0], (Long) row[1]);
        }
        long draft = byStatus.getOrDefault(EstimateStatus.DRAFT, 0L);
        long sent = byStatus.getOrDefault(EstimateStatus.SENT, 0L);
        long signed = byStatus.getOrDefault(EstimateStatus.SIGNED, 0L);
        long rejected = byStatus.getOrDefault(EstimateStatus.REJECTED, 0L);
        AdminUserDetail.EstimateBreakdown breakdown = new AdminUserDetail.EstimateBreakdown(
                draft + sent + signed + rejected, draft, sent, signed, rejected);

        boolean hasLogo = user.getLogoUrl() != null && !user.getLogoUrl().isBlank();

        List<AdminUserDetail.ObjectEstimateChurn> churn =
                projectRepository.findEstimateStatsByOwner(userId).stream()
                        .map(s -> new AdminUserDetail.ObjectEstimateChurn(s.getName(), s.getCreated(), s.getDeleted()))
                        .toList();

        Payment lastAuto = paymentRepository
                .findFirstByUserIdAndKindOrderByCreatedAtDesc(userId, PaymentKind.AUTO_RENEW)
                .orElse(null);

        String referredByEmail = user.getReferredByUserId() == null ? null
                : userRepository.findById(user.getReferredByUserId()).map(User::getEmail).orElse(null);
        long invitedCount = userRepository.countByReferredByUserId(userId);
        long invitedPaidCount = referralRewardRepository.countByReferrerId(userId);

        return new AdminUserDetail(
                user.getId(),
                user.getEmail(),
                user.getFullName(),
                user.getPhone(),
                user.getCompanyName(),
                user.isEmailVerified(),
                new LinkedHashSet<>(user.getTrades()),
                user.getPlan(),
                user.getRole(),
                user.getReferralSource(),
                user.getCreatedAt(),
                user.getLastActiveAt(),
                user.getLastDeviceType(),
                user.getLastOs(),
                clientRepository.countByOwnerId(userId),
                projectRepository.countByOwnerIdAndSampleFalse(userId),
                breakdown,
                // The per-master twin of the funnel's `shared` (2026-11-09): an estimate that reached
                // SENT or SIGNED — the same rule, or the two numbers on one admin page disagree.
                sent + signed > 0,
                signed > 0,
                catalogRepository.countByOwnerId(userId),
                hasLogo,
                estimateRepository.findLastEstimateCreatedAt(userId),
                upgradeEventService.userActivity(userId),
                churn,
                user.getPlanExpiresAt(),
                user.isAutoRenew(),
                user.getCardMask(),
                lastAuto == null ? null : lastAuto.getStatus().name(),
                lastAuto == null ? null : lastAuto.getCreatedAt(),
                user.getTrialStartedAt(),
                referredByEmail,
                invitedCount,
                invitedPaidCount,
                user.getContactPhone(),
                user.getContactPhoneAt(),
                user.isBetaPhotoMarkup()
        );
    }


    /**
     * Manual admin override of a master's referral source (conflicts, or survey
     * leads onboarded as LIGA). This is the ONLY way the source changes after
     * registration — the automatic first-touch stamp is never overwritten by the
     * app. Logged as a sensitive action.
     */
    @Transactional
    public void updateReferralSource(UUID userId, String source, String actor) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
        String value = (source == null || source.isBlank()) ? "DIRECT" : source.trim().toUpperCase();
        log.info("admin {} changed referral source of {} from {} to {}",
                actor, user.getEmail(), user.getReferralSource(), value);
        user.setReferralSource(value);
    }

    /**
     * Switch a beta on or off for one master (V233). Off hides the feature again; what he made in it
     * stays — a markup already shown to a client keeps showing. Logged as a sensitive action.
     */
    @Transactional
    public void updateBeta(UUID userId, boolean photoMarkup, String actor) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
        log.info("admin {} set the photo-markup beta of {} to {}", actor, user.getEmail(), photoMarkup);
        user.setBetaPhotoMarkup(photoMarkup);
    }

    private static Map<UUID, Long> toMap(List<OwnerCount> rows) {
        Map<UUID, Long> map = new HashMap<>();
        for (OwnerCount r : rows) {
            map.put(r.getOwnerId(), r.getCnt());
        }
        return map;
    }
}
