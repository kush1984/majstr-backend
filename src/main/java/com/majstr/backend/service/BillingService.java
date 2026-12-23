package com.majstr.backend.service;

import com.majstr.backend.billing.MonobankClient;
import com.majstr.backend.billing.MonobankSignatureVerifier;
import com.majstr.backend.config.BillingProperties;
import com.majstr.backend.dto.CheckoutResponse;
import com.majstr.backend.dto.PaymentStatusResponse;
import com.majstr.backend.config.BackgroundErrors;
import com.majstr.backend.entity.BillingPeriod;
import com.majstr.backend.entity.CardSave;
import com.majstr.backend.entity.Payment;
import com.majstr.backend.entity.PaymentKind;
import com.majstr.backend.entity.PaymentProvider;
import com.majstr.backend.entity.PaymentStatus;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.ReferralReward;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.EmailNotVerifiedException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.exception.TrialNotAvailableException;
import com.majstr.backend.repository.PaymentRepository;
import com.majstr.backend.repository.ReferralRewardRepository;
import com.majstr.backend.repository.UserRepository;
import io.sentry.SentryLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Subscription billing via monobank acquiring. Phase 1: a PRO purchase is a
 * one-time payment that grants PRO for {@code proDays} (renew by a fresh checkout).
 *
 * <p><b>Trust model:</b> {@link #checkout} only creates an invoice + a PENDING
 * payment; PRO is granted <b>only</b> by {@link #handleWebhook} after the monobank
 * webhook signature is verified and the amount matches. The webhook is idempotent
 * on the invoice id, so a repeated success never double-extends PRO.</p>
 *
 * <p><b>The row commits before the gateway hears about it.</b> {@link #checkout} and
 * {@link #chargeAutoRenew} are deliberately not {@code @Transactional}: the call that moves money
 * must not sit inside a transaction that can still roll back. A row committed first means the money
 * always has a record, the webhook can find it by {@code reference} even when it beats the response
 * carrying the invoice id, and a timeout leaves evidence that a charge may have happened instead of
 * erasing it and charging again the next day.</p>
 *
 * <p><b>Dev mode:</b> with no {@code MONOBANK_TOKEN} ({@link BillingProperties#isConfigured()}),
 * checkout simulates a paid invoice and grants PRO immediately — so the flow is
 * buildable/testable without a merchant account (mirrors the email/push env-gating).</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BillingService {

    private static final int UAH = 980;

    /** How long a paid checkout waits for monobank's card token before it counts as not saved. */
    static final Duration CARD_SAVE_WINDOW = Duration.ofHours(24);
    /** {@code paymentInfo.paymentMethod} of a payment made in the monobank app — it saves no card. */
    private static final String PAID_IN_APP = "monobank";

    private final BillingProperties props;
    private final MonobankClient monobankClient;
    private final MonobankSignatureVerifier signatureVerifier;
    private final PaymentRepository paymentRepository;
    private final UserRepository userRepository;
    private final ReferralRewardRepository referralRewardRepository;
    private final ObjectMapper objectMapper;
    private final AutoRenewNotices notices;
    private final PlatformTransactionManager transactionManager;

    /**
     * A committed PENDING row, ready to be sent to the gateway — or, {@code simulated}, a row dev simulation
     * already settled (no gateway; the payer goes straight back to the return page).
     */
    private record PendingCharge(UUID paymentId, BigDecimal amount, int days, String walletId, String cardToken,
                                 boolean simulated) {
        PendingCharge(UUID paymentId, BigDecimal amount, int days, String walletId, String cardToken) {
            this(paymentId, amount, days, walletId, cardToken, false);
        }
    }

    private <T> T inTransaction(Supplier<T> work) {
        return new TransactionTemplate(transactionManager).execute(status -> work.get());
    }

    public CheckoutResponse checkout(UUID userId, boolean autoRenew, BillingPeriod period) {
        PendingCharge charge = inTransaction(() -> prepareCheckout(userId, autoRenew, period));
        String returnUrl = withPayment(props.returnUrl(), charge.paymentId());
        if (charge.simulated()) {
            return new CheckoutResponse(returnUrl); // dev simulation: already granted
        }
        MonobankClient.InvoiceCreated invoice;
        try {
            invoice = monobankClient.createInvoice(
                    toKopiykas(charge.amount()), UAH, charge.paymentId().toString(),
                    "Підписка Majstr PRO — " + charge.days() + " днів", charge.walletId(), returnUrl);
        } catch (RuntimeException e) {
            // Whatever happened over there, the payment page never reached anyone: nothing to pay.
            settleAsFailed(charge.paymentId());
            throw e;
        }
        attachInvoice(charge.paymentId(), invoice.invoiceId());
        log.info("Created monobank invoice {} for user {} (payment {}, period {}, saveCard={})",
                invoice.invoiceId(), userId, charge.paymentId(), period, charge.walletId() != null);
        return new CheckoutResponse(invoice.pageUrl());
    }

    /** The checkout's first transaction; {@code simulated} when dev simulation already granted PRO. */
    private PendingCharge prepareCheckout(UUID userId, boolean autoRenew, BillingPeriod period) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));

        // No PRO without a verified email — same rule as the trial. Keeps every PRO
        // account reachable (receipts, renewal reminders, recovery) and the policy
        // consistent: a throwaway inbox can't buy its way past verification either.
        if (!user.isEmailVerified()) {
            throw new EmailNotVerifiedException("error.email-not-verified");
        }

        // Amount + day count are derived server-side from the period — the client
        // sends only the period, never a price it could tamper with.
        BigDecimal price = props.priceFor(period);
        int days = props.daysFor(period);
        // «Продовжувати автоматично» asks monobank to save the card — only where the merchant has
        // tokenization at all; otherwise the box is not even shown, and a stale client's tick is a no-op.
        boolean saveCard = autoRenew && props.tokenizationEnabled();
        Payment payment = paymentRepository.save(Payment.builder()
                .userId(userId)
                .provider(PaymentProvider.MONOBANK)
                .amount(price)
                .ccy(UAH)
                .status(PaymentStatus.PENDING)
                .plan(Plan.PRO)
                .days(days)
                .period(period)
                .kind(PaymentKind.CHECKOUT)
                .cardSave(saveCard ? CardSave.PENDING : null)
                .build());

        // The opt-in lives on the PAYMENT (card_save), so a later checkout cannot overwrite it. The wallet
        // id we send is monobank's canonical one when we already have it — it says to reuse that — else a
        // fresh one; the token and the final wallet id come back in the webhook's walletData.
        String walletId = null;
        if (saveCard) {
            walletId = user.getWalletId() != null ? user.getWalletId() : UUID.randomUUID().toString();
        }

        if (!props.isConfigured()) {
            if (!props.allowDevSimulation()) {
                // Prod safety: no token + simulation disabled must NOT grant free PRO.
                throw new IllegalStateException(
                        "Billing is not configured (MONOBANK_TOKEN missing) and dev-simulation is disabled");
            }
            // Dev: simulate a paid invoice (and, if opted in, a tokenized card) so
            // the whole auto-renew flow is testable without a merchant account.
            payment.setStatus(PaymentStatus.SUCCESS);
            payment.setPaidAt(Instant.now());
            if (saveCard) {
                saveCard(user, payment, "DEV-TOKEN-" + walletId, "424242****4242", walletId);
            }
            extendPro(user, days);
            grantReferralReward(user, payment);
            log.warn("[DEV] MONOBANK_TOKEN not set — simulated PRO purchase for {} (period={}, saveCard={})",
                    user.getEmail(), period, saveCard);
            return new PendingCharge(payment.getId(), price, days, walletId, null, true);
        }
        return new PendingCharge(payment.getId(), price, days, walletId, null);
    }

    /**
     * Starts the purchase of ONE object without a subscription (V214). Same trust model as a PRO
     * checkout: the row commits PENDING, and only the verified webhook adds the credit. The payer comes
     * back to the return page with {@code ?for=object}, which waits for the credit, not for PRO.
     */
    public CheckoutResponse checkoutObject(UUID userId) {
        return checkoutObject(userId, null);
    }

    /**
     * {@link #checkoutObject(UUID)} that brings the payer back with {@code &unlock=<id>}: the PWA spends
     * the credit on that existing view-only object (iteration-read-only-objects). The caller has checked
     * the object is his and locked; if the return page never runs, the credit waits like any other.
     */
    public CheckoutResponse checkoutObject(UUID userId, UUID unlockProjectId) {
        PendingCharge charge = inTransaction(() -> prepareObjectCheckout(userId));
        String returnUrl = withPayment(objectReturnUrl(props.returnUrl())
                + (unlockProjectId == null ? "" : "&unlock=" + unlockProjectId), charge.paymentId());
        if (charge.simulated()) {
            return new CheckoutResponse(returnUrl); // dev simulation: already credited
        }
        MonobankClient.InvoiceCreated invoice;
        try {
            invoice = monobankClient.createInvoice(
                    toKopiykas(charge.amount()), UAH, charge.paymentId().toString(),
                    "Majstr — один обʼєкт без підписки", null, returnUrl);
        } catch (RuntimeException e) {
            settleAsFailed(charge.paymentId());
            throw e;
        }
        attachInvoice(charge.paymentId(), invoice.invoiceId());
        log.info("Created monobank invoice {} for one object, user {} (payment {})",
                invoice.invoiceId(), userId, charge.paymentId());
        return new CheckoutResponse(invoice.pageUrl());
    }

    /** The object checkout's first transaction; {@code simulated} when dev simulation already added the credit. */
    private PendingCharge prepareObjectCheckout(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
        // Same rule as PRO: whoever pays must be reachable (receipts, recovery).
        if (!user.isEmailVerified()) {
            throw new EmailNotVerifiedException("error.email-not-verified");
        }
        BigDecimal price = props.objectPrice();
        Payment payment = paymentRepository.save(Payment.builder()
                .userId(userId)
                .provider(PaymentProvider.MONOBANK)
                .amount(price)
                .ccy(UAH)
                .status(PaymentStatus.PENDING)
                // The plan column means «what this payment grants»: an object grants no plan.
                .plan(Plan.FREE)
                .days(0)
                .kind(PaymentKind.OBJECT)
                .build());

        if (!props.isConfigured()) {
            if (!props.allowDevSimulation()) {
                throw new IllegalStateException(
                        "Billing is not configured (MONOBANK_TOKEN missing) and dev-simulation is disabled");
            }
            payment.setStatus(PaymentStatus.SUCCESS);
            payment.setPaidAt(Instant.now());
            addObjectCredit(user);
            log.warn("[DEV] MONOBANK_TOKEN not set — simulated one-object purchase for {}", user.getEmail());
            return new PendingCharge(payment.getId(), price, 0, null, null, true);
        }
        return new PendingCharge(payment.getId(), price, 0, null, null);
    }

    static String objectReturnUrl(String returnUrl) {
        return returnUrl + (returnUrl.contains("?") ? "&" : "?") + "for=object";
    }

    /**
     * The payer comes back with {@code p=<payment id>}: the return page reads that payment
     * ({@link #paymentOf}) to report the purchase once it is PAID (iteration-gtm-events). Not a secret —
     * the read answers its owner only.
     */
    static String withPayment(String returnUrl, UUID paymentId) {
        if (paymentId == null) {
            return returnUrl;
        }
        return returnUrl + (returnUrl.contains("?") ? "&" : "?") + "p=" + paymentId;
    }

    /**
     * One of HIS payments, for the return page: status, the amount charged and what it bought. Someone
     * else's id reads as not found, same as a missing one.
     */
    @Transactional(readOnly = true)
    public PaymentStatusResponse paymentOf(UUID paymentId, UUID userId) {
        return paymentRepository.findById(paymentId)
                .filter(p -> p.getUserId().equals(userId))
                .map(PaymentStatusResponse::from)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found: " + paymentId));
    }

    private void addObjectCredit(User user) {
        userRepository.addObjectCredit(user.getId());
    }

    /**
     * Activates the one-time self-serve PRO trial: grants {@code trialDays} of PRO
     * with no payment and no card. Allowed only for a master currently on FREE who
     * has never taken the trial ({@code trialStartedAt == null}); otherwise 409
     * {@code TRIAL_UNAVAILABLE}. The daily {@link BillingExpiryService} downgrades it
     * back to FREE after it lapses (the master keeps everything they created), and
     * {@code trialStartedAt} stays set so it can't be claimed twice.
     */
    @Transactional
    public User startTrial(UUID userId) {
        // Fetch trades in-session — the controller maps UserResponse after the tx
        // commits (open-in-view off), so the LAZY collection must be initialized here.
        User user = userRepository.findWithTradesById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
        // A trial grants PRO (incl. paid AI features that cost real API money) — so
        // require a verified email, else a throwaway address can farm free trials.
        if (!user.isEmailVerified()) {
            throw new EmailNotVerifiedException("error.email-not-verified");
        }
        // trial-days 0 is the off switch (2026-11-11): a zero-day trial would be PRO that lapses at once.
        if (props.trialDays() <= 0) {
            throw new TrialNotAvailableException("Trial is switched off");
        }
        if (user.getTrialStartedAt() != null) {
            throw new TrialNotAvailableException("Trial already used by " + user.getEmail());
        }
        if (user.getPlan() != Plan.FREE) {
            throw new TrialNotAvailableException("Trial available only on FREE (current: " + user.getPlan() + ")");
        }
        Instant now = Instant.now();
        user.setTrialStartedAt(now);
        user.setPlan(Plan.PRO);
        user.setPlanExpiresAt(now.plus(props.trialDays(), ChronoUnit.DAYS));
        log.info("PRO trial started for {} ({} days, until {})", user.getEmail(), props.trialDays(), user.getPlanExpiresAt());
        return user;
    }

    /**
     * Merchant-initiated auto-renew charge of the user's saved token — called by the
     * scheduled {@code AutoRenewService} for a due subscription. Creates an
     * AUTO_RENEW payment; the result arrives via the same webhook (which extends PRO
     * + emails a receipt). Caller guarantees the user has a token and is due.
     *
     * <p>A refusal the gateway answered (4xx) moved no money, so the row is closed and tomorrow's run
     * may try again. A timeout or a 5xx is unknown: the row stays PENDING, which is what stops
     * {@code AutoRenewService} charging again, and {@code BillingReconcileJob} takes it from there.</p>
     */
    public void chargeAutoRenew(UUID userId) {
        PendingCharge charge = inTransaction(() -> prepareAutoRenew(userId));
        if (charge == null) {
            return; // simulated, or billing is not configured
        }
        String invoiceId;
        try {
            invoiceId = monobankClient.tokenPayment(
                    charge.cardToken(), toKopiykas(charge.amount()), UAH,
                    charge.paymentId().toString(), "Автопродовження Majstr PRO — " + charge.days() + " днів");
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().is4xxClientError()) {
                settleAsFailed(charge.paymentId());
            }
            throw e;
        }
        attachInvoice(charge.paymentId(), invoiceId);
        log.info("Auto-renew charge started for user {} (invoice {}, payment {})", userId, invoiceId, charge.paymentId());
    }

    /** The charge's first transaction. Null when there is nothing to send to the gateway. */
    private PendingCharge prepareAutoRenew(UUID userId) {
        // The master's row is LOCKED for the rest of this transaction: two runs of the job (or a job and
        // a «Вимкнути» tap) serialise here, and the second one sees what the first committed.
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
        if (!user.isAutoRenew() || user.getCardToken() == null || user.getPlanExpiresAt() == null) {
            return null; // switched off (or the card dropped) after the job picked him
        }
        // One charge per cycle: nothing in flight or paid for THIS planExpiresAt. The unique index
        // ux_payments_auto_renew_cycle is the backstop if anything ever skips this check.
        Instant renewsUntil = user.getPlanExpiresAt();
        boolean taken = paymentRepository.findAutoRenewForCycle(userId, renewsUntil).stream()
                .anyMatch(p -> !isFailed(p.getStatus()));
        if (taken) {
            return null;
        }

        // Recharge the SAME period the master bought (default MONTH for legacy
        // subscriptions tokenized before periods existed).
        BillingPeriod period = user.getRenewPeriod() != null ? user.getRenewPeriod() : BillingPeriod.MONTH;
        BigDecimal price = props.priceFor(period);
        int days = props.daysFor(period);
        Payment payment = paymentRepository.save(Payment.builder()
                .userId(userId)
                .provider(PaymentProvider.MONOBANK)
                .amount(price)
                .ccy(UAH)
                .status(PaymentStatus.PENDING)
                .plan(Plan.PRO)
                .days(days)
                .period(period)
                .kind(PaymentKind.AUTO_RENEW)
                .renewsUntil(renewsUntil)
                .build());

        if (!props.isConfigured()) {
            if (!props.allowDevSimulation()) {
                log.warn("Auto-renew charge skipped for {} — billing not configured", user.getEmail());
                payment.setStatus(PaymentStatus.FAILURE);
                return null;
            }
            payment.setStatus(PaymentStatus.SUCCESS);
            payment.setPaidAt(Instant.now());
            extendPro(user, days);
            notices.renewed(user, price);
            log.warn("[DEV] simulated auto-renew charge for {} (period {}, until {})",
                    user.getEmail(), period, user.getPlanExpiresAt());
            return null;
        }
        return new PendingCharge(payment.getId(), price, days, null, user.getCardToken());
    }

    private void attachInvoice(UUID paymentId, String invoiceId) {
        inTransaction(() -> paymentRepository.attachInvoice(paymentId, invoiceId));
    }

    private void settleAsFailed(UUID paymentId) {
        inTransaction(() -> {
            paymentRepository.findById(paymentId).ifPresent(payment -> fail(payment, PaymentStatus.FAILURE));
            return null;
        });
    }

    /**
     * Handles a monobank invoice-status webhook. Verifies the signature (prod),
     * finds the payment, and on {@code success} — with a matching amount — flips it to
     * SUCCESS and extends PRO. Idempotent and fail-safe: anything unverified, unknown or
     * mismatched is logged and ignored, never granted.
     *
     * <p>Returning normally tells monobank to stop delivering. A failure while applying a genuine
     * webhook therefore has to ESCAPE: the controller turns it into a 5xx, and that is what makes
     * monobank try again. The signature is checked before any transaction opens, so a forged POST
     * costs no pooled connection.</p>
     */
    public void handleWebhook(byte[] body, String xSign) {
        if (!props.isConfigured()) {
            log.warn("Received billing webhook but MONOBANK_TOKEN not set — ignoring");
            return;
        }
        if (!signatureVerifier.verify(body, xSign, monobankClient.publicKey())) {
            log.warn("Rejected billing webhook with invalid signature");
            return;
        }
        Map<String, Object> payload = parse(body);
        if (payload == null) {
            return;
        }
        applyInTransaction(payload);
    }

    /**
     * Asks monobank where an unsettled invoice stands and applies the answer the way a webhook is
     * applied. For the webhook that never arrived: monobank gives up after three tries, and sends none
     * at all for an expired invoice. The caller has checked {@code invoiceId} is present.
     */
    public void reconcile(Payment payment) {
        Map<String, Object> status = new HashMap<>(monobankClient.invoiceStatus(payment.getInvoiceId()));
        status.putIfAbsent("invoiceId", payment.getInvoiceId());
        applyInTransaction(status);
    }

    private void applyInTransaction(Map<String, Object> payload) {
        inTransaction(() -> {
            applyStatus(payload);
            return null;
        });
    }

    private void applyStatus(Map<String, Object> payload) {
        String invoiceId = str(payload.get("invoiceId"));
        String status = str(payload.get("status"));
        if (invoiceId == null || status == null) {
            log.warn("Billing webhook missing invoiceId/status");
            return;
        }

        Payment payment = findPayment(invoiceId, str(payload.get("reference"))).orElse(null);
        if (payment == null) {
            log.warn("Billing webhook for unknown invoice {}", invoiceId);
            return;
        }
        if (payment.getStatus() == PaymentStatus.SUCCESS) {
            if ("reversed".equals(status)) {
                reversedAfterSuccess(payment);
            }
            return; // idempotent — already granted
        }
        if (payment.getInvoiceId() == null) {
            payment.setInvoiceId(invoiceId);
        }

        switch (status) {
            case "success" -> onSuccess(payment, payload);
            case "failure" -> fail(payment, PaymentStatus.FAILURE);
            case "expired" -> fail(payment, PaymentStatus.EXPIRED);
            case "reversed" -> fail(payment, PaymentStatus.REVERSED);
            case "processing", "hold" -> mark(payment, PaymentStatus.PROCESSING);
            default -> { /* created / unknown — leave PENDING */ }
        }
    }

    /**
     * By invoice id, or else by the reference we sent (the payment's own id): a webhook can land after
     * the charge was made and before its response has stored the invoice id on the row.
     */
    private Optional<Payment> findPayment(String invoiceId, String reference) {
        return paymentRepository.findByInvoiceId(invoiceId)
                .or(() -> parseUuid(reference).flatMap(paymentRepository::findById)
                        .filter(payment -> payment.getInvoiceId() == null));
    }

    private static Optional<UUID> parseUuid(String value) {
        if (value == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private void onSuccess(Payment payment, Map<String, Object> payload) {
        long expected = toKopiykas(payment.getAmount());
        // The amount must MATCH — an absent or non-numeric field is a mismatch, not a pass.
        // The old guard only fired when the value was a Number, so a payload that simply
        // omitted `amount` skipped the check entirely and went on to grant PRO.
        Long paid = kopiykas(payload.get("amount"));
        if (paid == null || paid != expected) {
            log.error("Billing webhook amount {} != expected {} for invoice {} — not granting",
                    paid, expected, payment.getInvoiceId());
            return;
        }
        // Locked: another payment, the referral bonus or the nightly downgrade may be writing his plan right now.
        User user = userRepository.findByIdForUpdate(payment.getUserId()).orElse(null);
        if (user == null) {
            log.error("Billing webhook: user {} for invoice {} no longer exists",
                    payment.getUserId(), payment.getInvoiceId());
            return;
        }
        // CLAIM the payment atomically before granting anything. The status read at the top
        // of handleWebhook is only an early-out; two concurrent deliveries both pass it. The
        // conditional UPDATE is what actually decides the winner — the loser sees 0 rows and
        // stops here, so one payment can never extend PRO twice.
        Instant paidAt = Instant.now();
        if (paymentRepository.claimForGrant(payment.getId(), paidAt) == 0) {
            log.info("Billing webhook for invoice {} lost the race — already granted, skipping",
                    payment.getInvoiceId());
            return;
        }
        // Mirror BOTH written columns onto the managed entity: a later flush of a stale
        // copy would otherwise write paidAt back to null and undo the claim's timestamp.
        payment.setStatus(PaymentStatus.SUCCESS);
        payment.setPaidAt(paidAt);
        if (payment.getKind() == PaymentKind.OBJECT) {
            // One object, nothing else: no PRO, no referral reward (that pays out on a subscription),
            // and no card fetch — a wallet id left by an earlier PRO checkout is not this payment's.
            addObjectCredit(user);
            log.info("One-object credit granted to {} via invoice {}", user.getEmail(), payment.getInvoiceId());
            return;
        }
        extendPro(user, payment.getDays());
        grantReferralReward(user, payment);

        // This checkout asked to save the card: monobank hands the token over in the same status
        // payload (walletData). No HTTP here — a token still being made is picked up by the reconcile.
        if (payment.getCardSave() == CardSave.PENDING) {
            applyWalletData(user, payment, payload);
        }

        if (payment.getKind() == PaymentKind.AUTO_RENEW) {
            notices.renewed(user, payment.getAmount());
        }
        log.info("PRO granted to {} via invoice {} (until {}, kind {})",
                user.getEmail(), payment.getInvoiceId(), user.getPlanExpiresAt(), payment.getKind());
    }

    /** Extends PRO by {@code days} — stacking onto a still-active subscription, or
     *  from now if lapsed/new. Clears the T-3 reminder flag so the next cycle gets one. */
    private void extendPro(User user, int days) {
        Instant now = Instant.now();
        Instant base = (user.getPlanExpiresAt() != null && user.getPlanExpiresAt().isAfter(now))
                ? user.getPlanExpiresAt()
                : now;
        // TEAM is more than PRO: its days stack, the plan stays TEAM (deep review C3).
        if (user.getPlan() != Plan.TEAM) {
            user.setPlan(Plan.PRO);
        }
        user.setPlanExpiresAt(base.plus(days, ChronoUnit.DAYS));
        user.setRenewReminderSentAt(null); // new cycle → allow one reminder
        userRepository.save(user);
    }

    /**
     * Master→master reward: when {@code payer} makes their <b>first</b> successful
     * payment and was invited by another master, the referrer earns
     * {@code referralRewardDays} of PRO. One-time per invited master, guaranteed by
     * {@code referral_rewards.referred_user_id} UNIQUE (a retried webhook or a second
     * payment can't double-grant — the existence check short-circuits, the constraint
     * is the hard backstop). A referrer already on an admin-granted <b>dateless</b> PRO
     * has nothing to extend, so the reward is recorded with 0 days (audit only).
     */
    private void grantReferralReward(User payer, Payment payment) {
        UUID referrerId = payer.getReferredByUserId();
        if (referrerId == null || referralRewardRepository.existsByReferredUserId(payer.getId())) {
            return;
        }
        User referrer = userRepository.findByIdForUpdate(referrerId).orElse(null);
        if (referrer == null) {
            return;
        }
        // A dateless PRO or TEAM (admin-granted) has nothing to extend (deep review C3: TEAM too).
        boolean datelessPro = (referrer.getPlan() == Plan.PRO || referrer.getPlan() == Plan.TEAM)
                && referrer.getPlanExpiresAt() == null;
        int grantedDays = datelessPro ? 0 : props.referralRewardDays();
        if (!datelessPro) {
            extendPro(referrer, grantedDays);
        }
        referralRewardRepository.save(ReferralReward.builder()
                .referrerId(referrerId)
                .referredUserId(payer.getId())
                .paymentId(payment.getId())
                .grantedDays(grantedDays)
                .build());
        log.info("Referral reward: {} PRO day(s) to referrer {} for {}'s first payment (payment {})",
                grantedDays, referrerId, payer.getEmail(), payment.getId());
    }

    /**
     * Money that had come in went back (a refund, a chargeback — deep review C2). The row says REVERSED, which takes
     * it out of the revenue (every figure counts SUCCESS); the admin is alerted through Sentry, as for every billing
     * case that needs a person. PRO or an object credit is NOT taken away here: whether the master keeps it is the
     * admin's call, not a webhook's.
     */
    private void reversedAfterSuccess(Payment payment) {
        payment.setStatus(PaymentStatus.REVERSED);
        log.error("Payment {} (invoice {}, {} ₴, kind {}) was REVERSED after it succeeded — PRO left as it is",
                payment.getId(), payment.getInvoiceId(), payment.getAmount(), payment.getKind());
        BackgroundErrors.capture("billing-reversed", new IllegalStateException(
                "Payment " + payment.getId() + " reversed after success (" + payment.getAmount() + " UAH, "
                        + payment.getKind() + ") — check the master's plan by hand"));
    }

    private void mark(Payment payment, PaymentStatus status) {
        payment.setStatus(status);
    }

    /**
     * A payment that did not go through. For an auto-renew charge the master hears about it the FIRST
     * time (we will try again) and the LAST time (we stopped) — once each: a repeated webhook for a row
     * already failed changes nothing.
     */
    private void fail(Payment payment, PaymentStatus status) {
        boolean news = !isFailed(payment.getStatus());
        mark(payment, status);
        if (news && payment.getKind() == PaymentKind.AUTO_RENEW) {
            userRepository.findById(payment.getUserId()).ifPresent(user -> autoRenewFailed(user, payment));
        }
    }

    private void autoRenewFailed(User user, Payment payment) {
        Instant cycle = payment.getRenewsUntil() != null ? payment.getRenewsUntil() : user.getPlanExpiresAt();
        long failures = payment.getRenewsUntil() == null ? 1
                : paymentRepository.findAutoRenewForCycle(user.getId(), cycle).stream()
                        .filter(p -> isFailed(p.getStatus())).count();
        int retriesLeft = (int) Math.max(0, AutoRenewService.MAX_ATTEMPTS - failures);
        if (failures == 1 || retriesLeft == 0) {
            Instant accessUntil = cycle == null ? Instant.now() : cycle.plus(props.graceDays(), ChronoUnit.DAYS);
            notices.chargeFailed(user, payment.getAmount(), accessUntil, retriesLeft);
        }
        log.warn("Auto-renew charge {} failed for user {} (failure {} of {})",
                payment.getId(), user.getId(), failures, AutoRenewService.MAX_ATTEMPTS);
    }

    static boolean isFailed(PaymentStatus s) {
        return s == PaymentStatus.FAILURE || s == PaymentStatus.EXPIRED || s == PaymentStatus.REVERSED;
    }

    /**
     * Reads a status payload's {@code walletData}: {@code created} with a token saves the card and turns
     * auto-renew on; {@code failed} closes it as FAILED and tells the master; nothing yet, or {@code new}
     * (monobank is still making the token), leaves it PENDING for {@link #retryCardCapture}.
     */
    private void applyWalletData(User user, Payment payment, Map<String, Object> invoice) {
        Map<?, ?> wallet = invoice.get("walletData") instanceof Map<?, ?> m ? m : null;
        Map<?, ?> info = invoice.get("paymentInfo") instanceof Map<?, ?> m ? m : Map.of();
        String status = wallet == null ? null : str(wallet.get("status"));
        String token = wallet == null ? null : str(wallet.get("cardToken"));
        if ("created".equals(status) && token != null && !token.isBlank()) {
            saveCard(user, payment, token, str(info.get("maskedPan")), str(wallet.get("walletId")));
            log.info("Auto-renew enabled for user {} (payment {})", user.getId(), payment.getId());
        } else if ("failed".equals(status)) {
            cardNotSaved(user, payment, "walletData.status=failed", false);
        } else if (wallet == null && PAID_IN_APP.equals(str(info.get("paymentMethod")))) {
            // monobank (2026-12-15): paying in the monobank app never tokenizes — a card, Apple Pay or
            // Google Pay does. Expected, not an incident: tell the master why, no alarm.
            cardNotSaved(user, payment, "paid in the monobank app", true);
        }
    }

    private void saveCard(User user, Payment payment, String token, String mask, String walletId) {
        user.setCardToken(token);
        user.setCardMask(mask);
        if (walletId != null && !walletId.isBlank()) {
            user.setWalletId(walletId); // monobank's canonical id — sent again on the next checkout
        }
        user.setRenewPeriod(payment.getPeriod()); // auto-renew recharges the SAME period
        user.setAutoRenew(true);
        payment.setCardSave(CardSave.SAVED);
    }

    private void cardNotSaved(User user, Payment payment, String why, boolean paidInApp) {
        payment.setCardSave(CardSave.FAILED);
        notices.cardNotSaved(user, paidInApp);
        if (paidInApp) {
            log.info("Card not saved for payment {}: {}", payment.getId(), why);
            return;
        }
        // Loud on purpose: this used to fail without a trace, and 4 masters ticked a box that did nothing.
        BackgroundErrors.capture("auto-renew-card", new IllegalStateException(
                "Card not saved for payment " + payment.getId() + ": " + why), SentryLevel.WARNING);
    }

    /**
     * For {@code BillingReconcileJob}: a paid checkout that asked to save the card and has no token yet.
     * Asks monobank where the invoice stands (outside any transaction), then applies its walletData under
     * the master's lock; past {@link #CARD_SAVE_WINDOW} with still nothing, it is FAILED and he is told.
     */
    public void retryCardCapture(Payment payment) {
        if (payment.getInvoiceId() == null) {
            return;
        }
        Map<String, Object> invoice = monobankClient.invoiceStatus(payment.getInvoiceId());
        if (invoice == null) {
            return;
        }
        inTransaction(() -> {
            Payment fresh = paymentRepository.findById(payment.getId()).orElse(null);
            if (fresh == null || fresh.getCardSave() != CardSave.PENDING) {
                return null; // the webhook got there first
            }
            User user = userRepository.findByIdForUpdate(fresh.getUserId()).orElse(null);
            if (user == null) {
                return null;
            }
            applyWalletData(user, fresh, invoice);
            Instant since = fresh.getPaidAt() != null ? fresh.getPaidAt() : fresh.getCreatedAt();
            if (fresh.getCardSave() == CardSave.PENDING && since.isBefore(Instant.now().minus(CARD_SAVE_WINDOW))) {
                cardNotSaved(user, fresh, "no token from monobank within " + CARD_SAVE_WINDOW, false);
            }
            return null;
        });
    }

    private Map<String, Object> parse(byte[] body) {
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = objectMapper.readValue(body, Map.class);
            return map;
        } catch (Exception e) {
            log.warn("Failed to parse billing webhook body: {}", e.getMessage());
            return null;
        }
    }

    private static long toKopiykas(BigDecimal uah) {
        return uah.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact();
    }

    /**
     * The webhook's {@code amount} in kopiykas, or null when it is absent or not a number.
     * A JSON-string amount is accepted (some gateways quote numerics); anything else —
     * including a missing field — returns null so the caller refuses to grant.
     */
    private static Long kopiykas(Object raw) {
        if (raw instanceof Number n) {
            return n.longValue();
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}
