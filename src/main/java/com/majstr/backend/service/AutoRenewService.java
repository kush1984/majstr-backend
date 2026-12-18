package com.majstr.backend.service;

import com.majstr.backend.config.BackgroundErrors;
import com.majstr.backend.config.BillingProperties;
import com.majstr.backend.entity.BillingPeriod;
import com.majstr.backend.entity.Payment;
import com.majstr.backend.entity.User;

import java.math.BigDecimal;
import com.majstr.backend.repository.PaymentRepository;
import com.majstr.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Scheduled subscription auto-renewal — runs daily BEFORE the downgrade job
 * ({@link BillingExpiryService}, cron {@code 0 30 3}). Two passes:
 *
 * <ol>
 *   <li><b>Reminders (T-N):</b> one warning per cycle — letter, push and Telegram — for opted-in,
 *       tokenized subscriptions expiring soon (dedup via {@code renewReminderSentAt}).</li>
 *   <li><b>Charge:</b> a day AHEAD of {@code planExpiresAt}, so PRO never lapses on the way. At most
 *       {@link #MAX_ATTEMPTS} attempts per cycle, spaced by {@link #RETRY_GAPS} (day 0, 1, 3); never
 *       while an attempt awaits its webhook. Failures are told to the master by the webhook path
 *       ({@code BillingService.fail}); when grace runs out the downgrade job takes over and clears
 *       auto-renew — a dead card is never hammered.</li>
 * </ol>
 *
 * <p>No class-level transaction: {@code BillingService.chargeAutoRenew} locks the master's row, re-checks
 * the cycle and commits its row before it calls the gateway, so one user's failure never rolls back the
 * others, two runs at once charge once, and a charge whose outcome is unknown stays PENDING.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AutoRenewService {

    // The three timings below are printed in the PWA's public offer (src/features/legal/OfferPage.tsx, §6) —
    // change the page with them.
    /** Attempts per cycle: the first and two retries (owner, 2026-12-15). */
    static final int MAX_ATTEMPTS = 3;
    /** Wait after the 1st failed attempt, after the 2nd: day 0 → day 1 → day 3. */
    static final List<Duration> RETRY_GAPS = List.of(Duration.ofDays(1), Duration.ofDays(2));
    /** How far ahead of the end the charge goes out — one daily run always lands inside it. */
    static final Duration CHARGE_AHEAD = Duration.ofDays(1);
    /** Cron start times drift by minutes; a gap of «one day» must not miss the next run because of it. */
    private static final Duration SLACK = Duration.ofHours(1);

    private final BillingProperties props;
    private final BillingService billingService;
    private final AutoRenewNotices notices;
    private final UserRepository userRepository;
    private final PaymentRepository paymentRepository;

    @Scheduled(cron = "${app.billing.auto-renew-cron:0 0 3 * * *}")
    public void runAutoRenew() {
        sendReminders();
        chargeDue();
    }

    /** Pass 1 — one T-N warning per cycle. */
    void sendReminders() {
        Instant now = Instant.now();
        Instant cutoff = now.plus(props.renewReminderDays(), ChronoUnit.DAYS);
        List<User> due = userRepository.findAutoRenewReminderDue(now, cutoff);
        for (User user : due) {
            notices.reminder(user, chargeDate(user.getPlanExpiresAt()), renewPrice(user));
            user.setRenewReminderSentAt(now);
            userRepository.save(user);
        }
        if (!due.isEmpty()) {
            log.info("Auto-renew: sent {} T-{} reminder(s)", due.size(), props.renewReminderDays());
        }
    }

    /** Pass 2 — charge due subscriptions, on the retry schedule. */
    void chargeDue() {
        Instant now = Instant.now();
        Instant graceStart = now.minus(props.graceDays(), ChronoUnit.DAYS);
        for (User user : userRepository.findAutoRenewChargeDue(now.plus(CHARGE_AHEAD), graceStart)) {
            List<Payment> attempts = paymentRepository.findAutoRenewForCycle(user.getId(), user.getPlanExpiresAt());
            if (!mayCharge(attempts, now)) {
                continue;
            }
            try {
                billingService.chargeAutoRenew(user.getId());
            } catch (DataIntegrityViolationException e) {
                // Another run claimed this cycle between our read and our insert — the index held.
                log.info("Auto-renew for user {}: this cycle is already being charged", user.getId());
            } catch (Exception e) {
                log.error("Auto-renew charge failed to start for user {}: {}", user.getId(), e.getMessage());
                BackgroundErrors.capture("auto-renew", e);
            }
        }
    }

    /**
     * Whether this cycle may be charged now: nothing in flight or paid, fewer than {@link #MAX_ATTEMPTS}
     * failures, and the gap after the latest failure has passed.
     */
    static boolean mayCharge(List<Payment> cycleAttempts, Instant now) {
        boolean openOrPaid = cycleAttempts.stream().anyMatch(p -> !BillingService.isFailed(p.getStatus()));
        if (openOrPaid) {
            return false; // awaiting a webhook (don't double-charge), or already renewed
        }
        int failures = cycleAttempts.size();
        if (failures >= MAX_ATTEMPTS) {
            return false; // we stopped; the downgrade job ends it after grace
        }
        if (failures == 0) {
            return true;
        }
        Instant last = cycleAttempts.stream().map(Payment::getCreatedAt).max(Instant::compareTo).orElseThrow();
        return !now.isBefore(last.plus(RETRY_GAPS.get(failures - 1)).minus(SLACK));
    }

    /** The day the charge goes out — what the reminder names. */
    static Instant chargeDate(Instant planExpiresAt) {
        return planExpiresAt.minus(CHARGE_AHEAD);
    }

    /** The amount auto-renew will charge this user — their stored period's price
     *  (MONTH for legacy subscriptions tokenized before periods existed). */
    private BigDecimal renewPrice(User user) {
        BillingPeriod period = user.getRenewPeriod() != null ? user.getRenewPeriod() : BillingPeriod.MONTH;
        return props.priceFor(period);
    }
}
