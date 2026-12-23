package com.majstr.backend.service;

import com.majstr.backend.config.BillingProperties;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.User;
import com.majstr.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/**
 * Daily downgrade of lapsed PRO subscriptions to FREE.
 *
 * <p>A RENEWABLE subscription — auto-renew on, card on file — is downgraded only once its
 * {@code planExpiresAt} plus a grace window has passed, so a late charge keeps PRO uninterrupted.
 * Anything else expires on time: a trial has no card, so waiting for a charge that cannot arrive
 * just handed out three extra days. Downgrade is <b>soft</b>
 * (matches the product's downgrade principle): the plan flips to FREE — everything
 * the master created stays visible/downloadable, only creating <i>new</i> over the
 * FREE limits is blocked (enforced on create, as today). Single-node like the token
 * cleanup; needs a shared lock (ShedLock) if scaled out.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BillingExpiryService {

    private final UserRepository userRepository;
    private final org.springframework.transaction.PlatformTransactionManager transactionManager;
    private final BillingProperties props;

    /**
     * Each master in a transaction of his own (deep review, 2026-12-23): one transaction holding every expired
     * master's row could deadlock with a payment that locks a payer and his referrer in the other order — and one
     * failure would roll the whole night back.
     */
    @Scheduled(cron = "${app.billing.expiry-cron:0 30 3 * * *}")
    public void downgradeExpired() {
        Instant now = Instant.now();
        // Grace only where a charge could still land; a trial has no card and nothing pending.
        Instant graceCutoff = now.minus(props.graceDays(), ChronoUnit.DAYS);
        // Ids only: an entity loaded here would be the copy findByIdForUpdate hands back, stale.
        List<UUID> expired = userRepository.findExpiredSubscriptionIds(now, graceCutoff);
        int downgraded = 0;
        for (UUID id : expired) {
            if (Boolean.TRUE.equals(Transactions.write(transactionManager, () -> downgrade(id, now, graceCutoff)))) {
                downgraded++;
            }
        }
        if (downgraded > 0) {
            log.info("Downgraded {} expired PRO subscription(s) to FREE", downgraded);
        }
    }

    /**
     * Locked and read again (deep review B3): a payment that landed after the list was read has already extended
     * him, and must not be undone by the stale copy.
     */
    private boolean downgrade(UUID id, Instant now, Instant graceCutoff) {
        User user = userRepository.findByIdForUpdate(id).orElse(null);
        if (user == null || !stillExpired(user, now, graceCutoff)) {
            return false;
        }
        user.setPlan(Plan.FREE);
        user.setPlanExpiresAt(null);
        // Grace exhausted — stop retrying a card that never charged.
        user.setAutoRenew(false);
        return true;
    }

    /** {@code UserRepository#findExpiredSubscriptionIds}'s condition, for one row read under its lock. */
    private static boolean stillExpired(User user, Instant now, Instant graceCutoff) {
        Instant until = user.getPlanExpiresAt();
        if (until == null) {
            return false;
        }
        boolean renewable = user.isAutoRenew() && user.getCardToken() != null;
        return renewable ? until.isBefore(graceCutoff) : until.isBefore(now);
    }
}
