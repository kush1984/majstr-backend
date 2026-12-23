package com.majstr.backend.service;

import com.majstr.backend.billing.MonobankClient;
import com.majstr.backend.billing.MonobankSignatureVerifier;
import com.majstr.backend.config.BillingProperties;
import com.majstr.backend.dto.CheckoutResponse;
import com.majstr.backend.entity.BillingPeriod;
import com.majstr.backend.entity.CardSave;
import com.majstr.backend.entity.Payment;
import com.majstr.backend.entity.PaymentKind;
import com.majstr.backend.entity.PaymentStatus;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.ReferralReward;
import com.majstr.backend.entity.User;
import com.majstr.backend.repository.PaymentRepository;
import com.majstr.backend.repository.ReferralRewardRepository;
import com.majstr.backend.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class BillingServiceTest {

    @Mock MonobankClient monobankClient;
    @Mock MonobankSignatureVerifier signatureVerifier;
    @Mock PaymentRepository paymentRepository;
    @Mock UserRepository userRepository;
    @Mock ReferralRewardRepository referralRewardRepository;
    @Mock AutoRenewNotices notices;
    @Mock PlatformTransactionManager transactionManager;

    private final ObjectMapper mapper = JsonMapper.builder().build();

    private BillingProperties props(String token) {
        return props(token, true);
    }

    private BillingProperties props(String token, boolean allowDevSim) {
        return new BillingProperties(token, "https://api.monobank.ua",
                new BigDecimal("299"), 30, new BigDecimal("1494"), new BigDecimal("2748"), 3,
                "http://ret", "http://hook", allowDevSim, 3, 30, 15, 3, new BigDecimal("149"), true);
    }

    private BillingService service(BillingProperties props) {
        return new BillingService(props, monobankClient, signatureVerifier,
                paymentRepository, userRepository, referralRewardRepository, mapper, notices, transactionManager);
    }

    private User freeUser(UUID id) {
        return User.builder().id(id).email("m@x").plan(Plan.FREE).build();
    }

    @Test
    void checkout_devMode_grantsProImmediatelyAndReturnsReturnUrl() {
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        given(userRepository.findById(uid)).willReturn(Optional.of(user));
        ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
        given(paymentRepository.save(saved.capture())).willAnswer(i -> i.getArgument(0));

        CheckoutResponse resp = service(props("")).checkout(uid, false, BillingPeriod.MONTH); // blank token → dev

        assertThat(resp.pageUrl()).isEqualTo("http://ret");
        assertThat(user.getPlan()).isEqualTo(Plan.PRO);
        assertThat(user.getPlanExpiresAt()).isCloseTo(
                Instant.now().plus(30, ChronoUnit.DAYS), within60s());
        assertThat(saved.getValue().getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        verify(userRepository).save(user);
    }

    @Test
    void checkout_unverifiedEmail_throwsAndGrantsNothing() {
        UUID uid = UUID.randomUUID();
        User user = freeUser(uid); // emailVerified defaults false
        given(userRepository.findById(uid)).willReturn(Optional.of(user));

        assertThatThrownBy(() -> service(props("")).checkout(uid, false, BillingPeriod.MONTH))
                .isInstanceOf(com.majstr.backend.exception.EmailNotVerifiedException.class);
        assertThat(user.getPlan()).isEqualTo(Plan.FREE);
        verify(paymentRepository, never()).save(any());
    }

    @Test
    void checkout_noToken_withSimulationDisabled_throwsAndGrantsNothing() {
        // Prod footgun guard: no MONOBANK_TOKEN + dev-sim off must NOT grant free PRO.
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        given(userRepository.findById(uid)).willReturn(Optional.of(user));
        given(paymentRepository.save(any(Payment.class))).willAnswer(i -> i.getArgument(0));

        assertThatThrownBy(() -> service(props("", false)).checkout(uid, false, BillingPeriod.MONTH))
                .isInstanceOf(IllegalStateException.class);
        assertThat(user.getPlan()).isEqualTo(Plan.FREE);
        verify(userRepository, never()).save(any());
    }

    @Test
    void checkout_configured_createsInvoiceAndDoesNotGrantYet() {
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        given(userRepository.findById(uid)).willReturn(Optional.of(user));
        given(paymentRepository.save(any(Payment.class))).willAnswer(i -> {
            Payment p = i.getArgument(0);
            if (p.getId() == null) p.setId(UUID.randomUUID()); // simulate @PrePersist
            return p;
        });
        given(monobankClient.createInvoice(anyLong(), eq(980), anyString(), anyString(), any(), anyString()))
                .willReturn(new MonobankClient.InvoiceCreated("inv123", "http://pay"));

        CheckoutResponse resp = service(props("tok")).checkout(uid, false, BillingPeriod.MONTH);

        assertThat(resp.pageUrl()).isEqualTo("http://pay");
        assertThat(user.getPlan()).isEqualTo(Plan.FREE); // granted only by the webhook
        verify(userRepository, never()).save(any());
        verify(paymentRepository).attachInvoice(any(), eq("inv123"));
    }

    @Test
    void checkout_theRowCommitsBeforeTheGatewayIsCalled() {
        UUID uid = UUID.randomUUID();
        given(userRepository.findById(uid)).willReturn(Optional.of(verifiedFreeUser(uid)));
        given(paymentRepository.save(any(Payment.class))).willAnswer(i -> withId(i.getArgument(0)));
        given(monobankClient.createInvoice(anyLong(), eq(980), anyString(), anyString(), any(), anyString()))
                .willReturn(new MonobankClient.InvoiceCreated("inv123", "http://pay"));

        service(props("tok")).checkout(uid, false, BillingPeriod.MONTH);

        InOrder order = inOrder(paymentRepository, transactionManager, monobankClient);
        order.verify(paymentRepository).save(any(Payment.class));
        order.verify(transactionManager).commit(any());
        order.verify(monobankClient).createInvoice(anyLong(), eq(980), anyString(), anyString(), any(), anyString());
        order.verify(paymentRepository).attachInvoice(any(), eq("inv123"));
    }

    @Test
    void checkout_invoiceFailure_closesTheRowAndPropagates() {
        UUID uid = UUID.randomUUID();
        Payment[] saved = new Payment[1];
        given(userRepository.findById(uid)).willReturn(Optional.of(verifiedFreeUser(uid)));
        given(paymentRepository.save(any(Payment.class))).willAnswer(i -> saved[0] = withId(i.getArgument(0)));
        given(paymentRepository.findById(any())).willAnswer(i -> Optional.of(saved[0]));
        given(monobankClient.createInvoice(anyLong(), eq(980), anyString(), anyString(), any(), anyString()))
                .willThrow(new ResourceAccessException("timeout"));

        assertThatThrownBy(() -> service(props("tok")).checkout(uid, false, BillingPeriod.MONTH))
                .isInstanceOf(ResourceAccessException.class);

        assertThat(saved[0].getStatus()).isEqualTo(PaymentStatus.FAILURE);
    }

    @Test
    void chargeAutoRenew_theRowCommitsBeforeTheCardIsCharged() {
        UUID uid = UUID.randomUUID();
        given(userRepository.findByIdForUpdate(uid)).willReturn(Optional.of(renewable(uid)));
        given(paymentRepository.save(any(Payment.class))).willAnswer(i -> withId(i.getArgument(0)));
        given(monobankClient.tokenPayment(anyString(), anyLong(), eq(980), anyString(), anyString()))
                .willReturn("inv-renew");

        service(props("tok")).chargeAutoRenew(uid);

        InOrder order = inOrder(paymentRepository, transactionManager, monobankClient);
        order.verify(paymentRepository).save(any(Payment.class));
        order.verify(transactionManager).commit(any());
        order.verify(monobankClient).tokenPayment(anyString(), anyLong(), eq(980), anyString(), anyString());
        order.verify(paymentRepository).attachInvoice(any(), eq("inv-renew"));
    }

    @Test
    void chargeAutoRenew_aTimeoutLeavesTheRowPendingSoNothingChargesAgain() {
        UUID uid = UUID.randomUUID();
        Payment[] saved = new Payment[1];
        given(userRepository.findByIdForUpdate(uid)).willReturn(Optional.of(renewable(uid)));
        given(paymentRepository.save(any(Payment.class))).willAnswer(i -> saved[0] = withId(i.getArgument(0)));
        given(monobankClient.tokenPayment(anyString(), anyLong(), eq(980), anyString(), anyString()))
                .willThrow(new ResourceAccessException("read timed out"));

        assertThatThrownBy(() -> service(props("tok")).chargeAutoRenew(uid))
                .isInstanceOf(ResourceAccessException.class);

        // The money may have moved: the row must survive, still open, and still committed.
        assertThat(saved[0].getStatus()).isEqualTo(PaymentStatus.PENDING);
        verify(transactionManager, never()).rollback(any());
    }

    @Test
    void chargeAutoRenew_aServerErrorIsUnknownTooAndStaysPending() {
        UUID uid = UUID.randomUUID();
        Payment[] saved = new Payment[1];
        given(userRepository.findByIdForUpdate(uid)).willReturn(Optional.of(renewable(uid)));
        given(paymentRepository.save(any(Payment.class))).willAnswer(i -> saved[0] = withId(i.getArgument(0)));
        given(monobankClient.tokenPayment(anyString(), anyLong(), eq(980), anyString(), anyString()))
                .willThrow(HttpServerErrorException.create(HttpStatus.BAD_GATEWAY, "bad", HttpHeaders.EMPTY, new byte[0], null));

        assertThatThrownBy(() -> service(props("tok")).chargeAutoRenew(uid))
                .isInstanceOf(HttpServerErrorException.class);

        assertThat(saved[0].getStatus()).isEqualTo(PaymentStatus.PENDING);
    }

    @Test
    void chargeAutoRenew_aRefusalMovedNoMoneySoTheRowCloses() {
        UUID uid = UUID.randomUUID();
        Payment[] saved = new Payment[1];
        given(userRepository.findByIdForUpdate(uid)).willReturn(Optional.of(renewable(uid)));
        given(paymentRepository.save(any(Payment.class))).willAnswer(i -> saved[0] = withId(i.getArgument(0)));
        given(paymentRepository.findById(any())).willAnswer(i -> Optional.of(saved[0]));
        given(monobankClient.tokenPayment(anyString(), anyLong(), eq(980), anyString(), anyString()))
                .willThrow(HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "no", HttpHeaders.EMPTY, new byte[0], null));

        given(userRepository.findById(uid)).willReturn(Optional.of(renewable(uid)));
        given(paymentRepository.findAutoRenewForCycle(eq(uid), any())).willAnswer(i -> saved[0] == null ? List.of() : List.of(saved[0]));

        assertThatThrownBy(() -> service(props("tok")).chargeAutoRenew(uid))
                .isInstanceOf(HttpClientErrorException.class);

        assertThat(saved[0].getStatus()).isEqualTo(PaymentStatus.FAILURE);
        // The first failure of the cycle is told — with two retries still to come.
        verify(notices).chargeFailed(any(), eq(new BigDecimal("299")), any(), eq(2));
    }

    @Test
    void webhook_thatBeatsTheChargeResponse_findsTheRowByReference() {
        UUID uid = UUID.randomUUID();
        User user = freeUser(uid);
        Payment payment = pending(uid, null);
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv-early")).willReturn(Optional.empty());
        given(paymentRepository.findById(payment.getId())).willReturn(Optional.of(payment));
        given(paymentRepository.claimForGrant(any(), any())).willReturn(1);
        given(userRepository.findByIdForUpdate(uid)).willReturn(Optional.of(user));

        service(props("tok")).handleWebhook(("{\"invoiceId\":\"inv-early\",\"status\":\"success\",\"amount\":29900,"
                + "\"reference\":\"" + payment.getId() + "\"}").getBytes(StandardCharsets.UTF_8), "sig");

        assertThat(payment.getInvoiceId()).isEqualTo("inv-early");
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(user.getPlan()).isEqualTo(Plan.PRO);
    }

    @Test
    void webhook_aReferenceCannotTakeOverARowThatHasAnotherInvoice() {
        Payment other = pending(UUID.randomUUID(), "inv-other");
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv-new")).willReturn(Optional.empty());
        given(paymentRepository.findById(other.getId())).willReturn(Optional.of(other));

        service(props("tok")).handleWebhook(("{\"invoiceId\":\"inv-new\",\"status\":\"success\",\"amount\":29900,"
                + "\"reference\":\"" + other.getId() + "\"}").getBytes(StandardCharsets.UTF_8), "sig");

        assertThat(other.getInvoiceId()).isEqualTo("inv-other");
        assertThat(other.getStatus()).isEqualTo(PaymentStatus.PENDING);
        verify(paymentRepository, never()).claimForGrant(any(), any());
    }

    @Test
    void webhook_aFailureWhileApplyingEscapesSoMonobankDeliversAgain() {
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv1")).willThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> service(props("tok")).handleWebhook(body("inv1", "success", 29900), "sig"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void webhook_aForgedSignatureOpensNoTransaction() {
        given(signatureVerifier.verify(any(), any(), any())).willReturn(false);
        given(monobankClient.publicKey()).willReturn("pk");

        service(props("tok")).handleWebhook(body("inv1", "success", 29900), "bad");

        verifyNoInteractions(transactionManager);
    }

    @Test
    void reconcile_appliesWhatMonobankSaysLikeAWebhook() {
        UUID uid = UUID.randomUUID();
        User user = freeUser(uid);
        Payment payment = pending(uid, "inv1");
        given(monobankClient.invoiceStatus("inv1")).willReturn(Map.of("status", "success", "amount", 29900));
        given(paymentRepository.findByInvoiceId("inv1")).willReturn(Optional.of(payment));
        given(paymentRepository.claimForGrant(any(), any())).willReturn(1);
        given(userRepository.findByIdForUpdate(uid)).willReturn(Optional.of(user));

        service(props("tok")).reconcile(payment);

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(user.getPlan()).isEqualTo(Plan.PRO);
    }

    @Test
    void reconcile_closesAnExpiredInvoice_whichNoWebhookEverReports() {
        Payment payment = pending(UUID.randomUUID(), "inv1");
        given(monobankClient.invoiceStatus("inv1")).willReturn(Map.of("invoiceId", "inv1", "status", "expired"));
        given(paymentRepository.findByInvoiceId("inv1")).willReturn(Optional.of(payment));

        service(props("tok")).reconcile(payment);

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
    }

    private User renewable(UUID id) {
        User user = verifiedFreeUser(id);
        user.setCardToken("card-token");
        user.setAutoRenew(true);
        user.setPlan(Plan.PRO);
        user.setPlanExpiresAt(Instant.now().plus(6, ChronoUnit.HOURS));
        return user;
    }

    private static Payment withId(Payment payment) {
        if (payment.getId() == null) {
            payment.setId(UUID.randomUUID()); // simulate @PrePersist
        }
        return payment;
    }

    @Test
    void webhook_success_grantsProAndIsAmountChecked() {
        UUID uid = UUID.randomUUID();
        User user = freeUser(uid);
        Payment payment = pending(uid, "inv1");
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv1")).willReturn(Optional.of(payment));
        given(paymentRepository.claimForGrant(any(), any())).willReturn(1); // won the race
        given(userRepository.findByIdForUpdate(uid)).willReturn(Optional.of(user));

        service(props("tok")).handleWebhook(body("inv1", "success", 29900), "sig");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(payment.getPaidAt()).isNotNull();
        assertThat(user.getPlan()).isEqualTo(Plan.PRO);
        assertThat(user.getPlanExpiresAt()).isCloseTo(
                Instant.now().plus(30, ChronoUnit.DAYS), within60s());
        verify(userRepository).save(user);
    }

    /**
     * Deep review C2: monobank reverses a payment that had already succeeded (a refund, a chargeback). The row
     * says REVERSED — so it leaves the revenue, every figure of which counts SUCCESS — the admin is alerted, and
     * PRO is NOT taken away automatically (that is the admin's call).
     */
    @Test
    void webhook_reversedAfterSuccess_isRecorded_leavesRevenue_andKeepsPro() {
        UUID uid = UUID.randomUUID();
        User user = freeUser(uid);
        user.setPlan(Plan.PRO);
        Instant until = Instant.now().plus(20, ChronoUnit.DAYS);
        user.setPlanExpiresAt(until);
        Payment payment = pending(uid, "inv1");
        payment.setStatus(PaymentStatus.SUCCESS);
        payment.setPaidAt(Instant.now().minus(10, ChronoUnit.DAYS));
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv1")).willReturn(Optional.of(payment));

        service(props("tok")).handleWebhook(body("inv1", "reversed", 29900), "sig");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REVERSED);
        assertThat(user.getPlan()).isEqualTo(Plan.PRO);
        assertThat(user.getPlanExpiresAt()).isEqualTo(until);
        verify(userRepository, never()).save(any());
    }

    @Test
    void webhook_success_stacksOntoStillActiveSubscription() {
        UUID uid = UUID.randomUUID();
        Instant activeUntil = Instant.now().plus(10, ChronoUnit.DAYS);
        User user = freeUser(uid);
        user.setPlan(Plan.PRO);
        user.setPlanExpiresAt(activeUntil);
        Payment payment = pending(uid, "inv1");
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv1")).willReturn(Optional.of(payment));
        given(paymentRepository.claimForGrant(any(), any())).willReturn(1); // won the race
        given(userRepository.findByIdForUpdate(uid)).willReturn(Optional.of(user));

        service(props("tok")).handleWebhook(body("inv1", "success", 29900), "sig");

        // Extends from the current end, not from now.
        assertThat(user.getPlanExpiresAt()).isCloseTo(
                activeUntil.plus(30, ChronoUnit.DAYS), within60s());
    }

    @Test
    void webhook_amountMismatch_doesNotGrant() {
        UUID uid = UUID.randomUUID();
        User user = freeUser(uid);
        Payment payment = pending(uid, "inv1");
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv1")).willReturn(Optional.of(payment));

        service(props("tok")).handleWebhook(body("inv1", "success", 10000), "sig"); // 100.00, not 299.00

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(user.getPlan()).isEqualTo(Plan.FREE);
        verify(userRepository, never()).save(any());
        verify(paymentRepository, never()).claimForGrant(any(), any()); // never even claimed
    }

    @Test
    void webhook_amountMissing_doesNotGrant() {
        // The old guard only fired when `amount` WAS a number, so a payload that omitted it
        // skipped the check and granted PRO on a malformed-but-signed webhook.
        UUID uid = UUID.randomUUID();
        User user = freeUser(uid);
        Payment payment = pending(uid, "inv1");
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv1")).willReturn(Optional.of(payment));

        byte[] noAmount = "{\"invoiceId\":\"inv1\",\"status\":\"success\",\"ccy\":980}"
                .getBytes(StandardCharsets.UTF_8);
        service(props("tok")).handleWebhook(noAmount, "sig");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(user.getPlan()).isEqualTo(Plan.FREE);
        verify(paymentRepository, never()).claimForGrant(any(), any());
        verify(userRepository, never()).save(any());
    }

    @Test
    void webhook_concurrentDelivery_losesTheClaimAndGrantsNothing() {
        // Two deliveries in flight: both pass the status read at the top, so the atomic
        // claim is what decides. The loser (0 rows updated) must not extend PRO — that
        // race is how one month's payment used to buy two.
        UUID uid = UUID.randomUUID();
        User user = freeUser(uid);
        Payment payment = pending(uid, "inv1");
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv1")).willReturn(Optional.of(payment));
        given(userRepository.findByIdForUpdate(uid)).willReturn(Optional.of(user));
        given(paymentRepository.claimForGrant(any(), any())).willReturn(0); // lost the race

        service(props("tok")).handleWebhook(body("inv1", "success", 29900), "sig");

        assertThat(user.getPlan()).isEqualTo(Plan.FREE);
        assertThat(user.getPlanExpiresAt()).isNull();
        verify(userRepository, never()).save(any());
    }

    @Test
    void webhook_invalidSignature_isIgnored() {
        given(signatureVerifier.verify(any(), any(), any())).willReturn(false);
        given(monobankClient.publicKey()).willReturn("pk");

        service(props("tok")).handleWebhook(body("inv1", "success", 29900), "bad");

        verify(paymentRepository, never()).findByInvoiceId(any());
        verify(userRepository, never()).save(any());
    }

    @Test
    void webhook_alreadySuccess_isIdempotent() {
        Payment payment = pending(UUID.randomUUID(), "inv1");
        payment.setStatus(PaymentStatus.SUCCESS);
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv1")).willReturn(Optional.of(payment));

        service(props("tok")).handleWebhook(body("inv1", "success", 29900), "sig");

        verify(userRepository, never()).findById(any());
        verify(userRepository, never()).save(any());
    }

    @Test
    void checkout_halfYear_grantsSixMonthsAndRemembersPeriodForAutoRenew() {
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        given(userRepository.findById(uid)).willReturn(Optional.of(user));
        ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
        given(paymentRepository.save(saved.capture())).willAnswer(i -> i.getArgument(0));

        service(props("")).checkout(uid, true, BillingPeriod.HALF_YEAR); // dev + opt-in auto-renew

        // Amount + days come from the server-side period, never the client.
        assertThat(saved.getValue().getAmount()).isEqualByComparingTo("1494");
        assertThat(saved.getValue().getDays()).isEqualTo(180);
        assertThat(saved.getValue().getPeriod()).isEqualTo(BillingPeriod.HALF_YEAR);
        assertThat(user.getPlanExpiresAt()).isCloseTo(
                Instant.now().plus(180, ChronoUnit.DAYS), within60s());
        // Auto-renew will recharge the SAME period.
        assertThat(user.getRenewPeriod()).isEqualTo(BillingPeriod.HALF_YEAR);
        assertThat(user.isAutoRenew()).isTrue();
    }

    @Test
    void checkout_year_grantsTwelveMonthsAndRemembersPeriodForAutoRenew() {
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        given(userRepository.findById(uid)).willReturn(Optional.of(user));
        ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
        given(paymentRepository.save(saved.capture())).willAnswer(i -> i.getArgument(0));

        service(props("")).checkout(uid, true, BillingPeriod.YEAR); // dev + opt-in auto-renew

        // 229 ₴/mo paid once for 12 months — amount and days both server-derived.
        assertThat(saved.getValue().getAmount()).isEqualByComparingTo("2748");
        assertThat(saved.getValue().getDays()).isEqualTo(360);
        assertThat(saved.getValue().getPeriod()).isEqualTo(BillingPeriod.YEAR);
        assertThat(user.getPlanExpiresAt()).isCloseTo(
                Instant.now().plus(360, ChronoUnit.DAYS), within60s());
        // An annual subscription renews for a YEAR, not a month.
        assertThat(user.getRenewPeriod()).isEqualTo(BillingPeriod.YEAR);
        assertThat(user.isAutoRenew()).isTrue();
    }

    @Test
    void webhook_firstPayment_grantsReferralRewardToReferrer() {
        UUID referrerId = UUID.randomUUID();
        UUID payerId = UUID.randomUUID();
        User referrer = freeUser(referrerId);
        User payer = freeUser(payerId);
        payer.setReferredByUserId(referrerId);
        Payment payment = pending(payerId, "inv1");
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv1")).willReturn(Optional.of(payment));
        given(paymentRepository.claimForGrant(any(), any())).willReturn(1); // won the race
        given(userRepository.findByIdForUpdate(payerId)).willReturn(Optional.of(payer));
        given(referralRewardRepository.existsByReferredUserId(payerId)).willReturn(false);
        given(userRepository.findByIdForUpdate(referrerId)).willReturn(Optional.of(referrer));

        service(props("tok")).handleWebhook(body("inv1", "success", 29900), "sig");

        // Payer got PRO; referrer earned a 30-day reward + an audit row.
        assertThat(payer.getPlan()).isEqualTo(Plan.PRO);
        assertThat(referrer.getPlan()).isEqualTo(Plan.PRO);
        assertThat(referrer.getPlanExpiresAt()).isCloseTo(
                Instant.now().plus(30, ChronoUnit.DAYS), within60s());
        ArgumentCaptor<ReferralReward> reward = ArgumentCaptor.forClass(ReferralReward.class);
        verify(referralRewardRepository).save(reward.capture());
        assertThat(reward.getValue().getReferrerId()).isEqualTo(referrerId);
        assertThat(reward.getValue().getReferredUserId()).isEqualTo(payerId);
        assertThat(reward.getValue().getGrantedDays()).isEqualTo(30);
    }

    /** Deep review C3: a TEAM master who pays, or whose invitee pays, stays TEAM — the days stack, the plan stays. */
    @Test
    void team_staysTeam_whenHePays_andWhenHisInviteePays() {
        UUID referrerId = UUID.randomUUID();
        UUID payerId = UUID.randomUUID();
        Instant referrerUntil = Instant.now().plus(5, ChronoUnit.DAYS);
        Instant payerUntil = Instant.now().plus(10, ChronoUnit.DAYS);
        User referrer = freeUser(referrerId);
        referrer.setPlan(Plan.TEAM);
        referrer.setPlanExpiresAt(referrerUntil);
        User payer = freeUser(payerId);
        payer.setPlan(Plan.TEAM);
        payer.setPlanExpiresAt(payerUntil);
        payer.setReferredByUserId(referrerId);
        Payment payment = pending(payerId, "inv1");
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv1")).willReturn(Optional.of(payment));
        given(paymentRepository.claimForGrant(any(), any())).willReturn(1);
        given(userRepository.findByIdForUpdate(payerId)).willReturn(Optional.of(payer));
        given(referralRewardRepository.existsByReferredUserId(payerId)).willReturn(false);
        given(userRepository.findByIdForUpdate(referrerId)).willReturn(Optional.of(referrer));

        service(props("tok")).handleWebhook(body("inv1", "success", 29900), "sig");

        assertThat(payer.getPlan()).isEqualTo(Plan.TEAM);
        assertThat(payer.getPlanExpiresAt()).isCloseTo(payerUntil.plus(30, ChronoUnit.DAYS), within60s());
        assertThat(referrer.getPlan()).isEqualTo(Plan.TEAM);
        assertThat(referrer.getPlanExpiresAt()).isCloseTo(referrerUntil.plus(30, ChronoUnit.DAYS), within60s());
    }

    /** Deep review C3: a dateless TEAM referrer has nothing to extend — 0 days, like a dateless PRO; still TEAM. */
    @Test
    void team_datelessReferrer_getsZeroDays_andStaysTeam() {
        UUID referrerId = UUID.randomUUID();
        UUID payerId = UUID.randomUUID();
        User referrer = freeUser(referrerId);
        referrer.setPlan(Plan.TEAM);
        User payer = freeUser(payerId);
        payer.setReferredByUserId(referrerId);
        Payment payment = pending(payerId, "inv1");
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv1")).willReturn(Optional.of(payment));
        given(paymentRepository.claimForGrant(any(), any())).willReturn(1);
        given(userRepository.findByIdForUpdate(payerId)).willReturn(Optional.of(payer));
        given(referralRewardRepository.existsByReferredUserId(payerId)).willReturn(false);
        given(userRepository.findByIdForUpdate(referrerId)).willReturn(Optional.of(referrer));

        service(props("tok")).handleWebhook(body("inv1", "success", 29900), "sig");

        assertThat(referrer.getPlan()).isEqualTo(Plan.TEAM);
        assertThat(referrer.getPlanExpiresAt()).isNull();
        ArgumentCaptor<ReferralReward> reward = ArgumentCaptor.forClass(ReferralReward.class);
        verify(referralRewardRepository).save(reward.capture());
        assertThat(reward.getValue().getGrantedDays()).isZero();
    }

    @Test
    void webhook_referralRewardNotGrantedTwice() {
        UUID referrerId = UUID.randomUUID();
        UUID payerId = UUID.randomUUID();
        User payer = freeUser(payerId);
        payer.setReferredByUserId(referrerId);
        Payment payment = pending(payerId, "inv2");
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv2")).willReturn(Optional.of(payment));
        given(paymentRepository.claimForGrant(any(), any())).willReturn(1); // won the race
        given(userRepository.findByIdForUpdate(payerId)).willReturn(Optional.of(payer));
        given(referralRewardRepository.existsByReferredUserId(payerId)).willReturn(true); // already rewarded

        service(props("tok")).handleWebhook(body("inv2", "success", 29900), "sig");

        // Second payment of an already-rewarded invitee grants nothing (one-time).
        verify(referralRewardRepository, never()).save(any());
        verify(userRepository, never()).findByIdForUpdate(referrerId);
    }

    private User verifiedFreeUser(UUID id) {
        User u = freeUser(id);
        u.setEmailVerified(true); // trial requires a verified email
        return u;
    }

    @Test
    void startTrial_freeUnusedVerified_grantsProForTrialDaysAndStamps() {
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        given(userRepository.findWithTradesById(uid)).willReturn(Optional.of(user));

        BillingProperties props = props("tok");
        User result = service(props).startTrial(uid);

        assertThat(result.getPlan()).isEqualTo(Plan.PRO);
        assertThat(result.getTrialStartedAt()).isNotNull();
        // Read from the config rather than hardcoded: this assertion said «5» and broke the day the
        // trial was lengthened to 15, which is a test failing for a decision it was never about.
        // What it exists to prove is that startTrial grants exactly what is configured.
        assertThat(result.getPlanExpiresAt()).isCloseTo(
                Instant.now().plus(props.trialDays(), ChronoUnit.DAYS), within60s());
    }

    @Test
    void startTrial_unverifiedEmail_throwsAndGrantsNothing() {
        UUID uid = UUID.randomUUID();
        User user = freeUser(uid); // emailVerified defaults false
        given(userRepository.findWithTradesById(uid)).willReturn(Optional.of(user));

        assertThatThrownBy(() -> service(props("tok")).startTrial(uid))
                .isInstanceOf(com.majstr.backend.exception.EmailNotVerifiedException.class);
        assertThat(user.getPlan()).isEqualTo(Plan.FREE);
        assertThat(user.getTrialStartedAt()).isNull();
    }

    @Test
    void startTrial_switchedOff_throwsAndGrantsNothing() {
        // trial-days 0 is the off switch (2026-11-11): never a PRO that lapses the moment it starts.
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        given(userRepository.findWithTradesById(uid)).willReturn(Optional.of(user));
        BillingProperties off = new BillingProperties("tok", "https://api.monobank.ua",
                new BigDecimal("299"), 30, new BigDecimal("1494"), new BigDecimal("2748"), 3,
                "http://ret", "http://hook", true, 3, 30, 0, 3, new BigDecimal("149"), true);

        assertThatThrownBy(() -> service(off).startTrial(uid))
                .isInstanceOf(com.majstr.backend.exception.TrialNotAvailableException.class);
        assertThat(user.getPlan()).isEqualTo(Plan.FREE);
        assertThat(user.getTrialStartedAt()).isNull();
    }

    @Test
    void startTrial_alreadyUsed_throwsAndGrantsNothing() {
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        user.setTrialStartedAt(Instant.now().minus(10, ChronoUnit.DAYS));
        given(userRepository.findWithTradesById(uid)).willReturn(Optional.of(user));

        assertThatThrownBy(() -> service(props("tok")).startTrial(uid))
                .isInstanceOf(com.majstr.backend.exception.TrialNotAvailableException.class);
        assertThat(user.getPlan()).isEqualTo(Plan.FREE);
    }

    @Test
    void startTrial_notFree_throws() {
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        user.setPlan(Plan.PRO); // already PRO — nothing to trial
        given(userRepository.findWithTradesById(uid)).willReturn(Optional.of(user));

        assertThatThrownBy(() -> service(props("tok")).startTrial(uid))
                .isInstanceOf(com.majstr.backend.exception.TrialNotAvailableException.class);
        assertThat(user.getTrialStartedAt()).isNull();
    }

    // ---- one-off object (V214) ----------------------------------------------

    @Test
    void checkoutObject_devMode_addsACreditAtTheObjectPriceAndNoPro() {
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        given(userRepository.findById(uid)).willReturn(Optional.of(user));
        ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
        given(paymentRepository.save(saved.capture())).willAnswer(i -> i.getArgument(0));

        CheckoutResponse resp = service(props("")).checkoutObject(uid);

        assertThat(resp.pageUrl()).isEqualTo("http://ret?for=object");
        assertThat(saved.getValue().getKind()).isEqualTo(PaymentKind.OBJECT);
        assertThat(saved.getValue().getAmount()).isEqualByComparingTo("149");
        assertThat(saved.getValue().getDays()).isZero();
        verify(userRepository).addObjectCredit(uid);
        assertThat(user.getPlan()).isEqualTo(Plan.FREE);
    }

    @Test
    void checkoutObject_unverifiedEmail_throwsAndSavesNothing() {
        UUID uid = UUID.randomUUID();
        given(userRepository.findById(uid)).willReturn(Optional.of(freeUser(uid)));

        assertThatThrownBy(() -> service(props("")).checkoutObject(uid))
                .isInstanceOf(com.majstr.backend.exception.EmailNotVerifiedException.class);
        verify(paymentRepository, never()).save(any());
    }

    @Test
    void checkoutObject_configured_sendsThePayerBackToTheObjectReturnAndCreditsNothingYet() {
        UUID uid = UUID.randomUUID();
        given(userRepository.findById(uid)).willReturn(Optional.of(verifiedFreeUser(uid)));
        given(paymentRepository.save(any(Payment.class))).willAnswer(i -> withId(i.getArgument(0)));
        given(monobankClient.createInvoice(eq(14900L), eq(980), anyString(), anyString(), any(),
                org.mockito.ArgumentMatchers.startsWith("http://ret?for=object&p=")))
                .willReturn(new MonobankClient.InvoiceCreated("inv-obj", "http://pay"));

        CheckoutResponse resp = service(props("tok")).checkoutObject(uid);

        assertThat(resp.pageUrl()).isEqualTo("http://pay");
        verify(userRepository, never()).addObjectCredit(any());
        verify(paymentRepository).attachInvoice(any(), eq("inv-obj"));
    }

    @Test
    void checkoutObject_toUnlockAnObject_carriesItsIdBackOnTheReturnUrl() {
        UUID uid = UUID.randomUUID();
        UUID object = UUID.randomUUID();
        given(userRepository.findById(uid)).willReturn(Optional.of(verifiedFreeUser(uid)));
        given(paymentRepository.save(any(Payment.class))).willAnswer(i -> withId(i.getArgument(0)));
        given(monobankClient.createInvoice(eq(14900L), eq(980), anyString(), anyString(), any(),
                org.mockito.ArgumentMatchers.startsWith("http://ret?for=object&unlock=" + object + "&p=")))
                .willReturn(new MonobankClient.InvoiceCreated("inv-obj", "http://pay"));

        assertThat(service(props("tok")).checkoutObject(uid, object).pageUrl()).isEqualTo("http://pay");
    }

    @Test
    void checkout_configured_bringsThePayerBackWithThePaymentId() {
        UUID uid = UUID.randomUUID();
        given(userRepository.findById(uid)).willReturn(Optional.of(verifiedFreeUser(uid)));
        Payment[] saved = new Payment[1];
        given(paymentRepository.save(any(Payment.class))).willAnswer(i -> saved[0] = withId(i.getArgument(0)));
        ArgumentCaptor<String> redirect = ArgumentCaptor.forClass(String.class);
        given(monobankClient.createInvoice(anyLong(), eq(980), anyString(), anyString(), any(), redirect.capture()))
                .willReturn(new MonobankClient.InvoiceCreated("inv123", "http://pay"));

        service(props("tok")).checkout(uid, false, BillingPeriod.MONTH);

        // The return page reads THIS payment to report the purchase (iteration-gtm-events).
        assertThat(redirect.getValue()).isEqualTo("http://ret?p=" + saved[0].getId());
    }

    @Test
    void paymentOf_hisOwnPayment_readsStatusAmountAndWhatItBought() {
        UUID uid = UUID.randomUUID();
        UUID pid = UUID.randomUUID();
        given(paymentRepository.findById(pid)).willReturn(Optional.of(Payment.builder()
                .id(pid).userId(uid).amount(new java.math.BigDecimal("149.00")).ccy(980)
                .status(PaymentStatus.SUCCESS).plan(Plan.FREE).kind(PaymentKind.OBJECT).build()));

        var read = service(props("tok")).paymentOf(pid, uid);

        assertThat(read.id()).isEqualTo(pid);
        assertThat(read.paid()).isTrue();
        assertThat(read.amount()).isEqualByComparingTo("149");
        assertThat(read.currency()).isEqualTo("UAH");
        assertThat(read.kind()).isEqualTo("OBJECT");
    }

    @Test
    void paymentOf_aPendingSubscription_isNotPaidYetAndReadsAsPro() {
        UUID uid = UUID.randomUUID();
        UUID pid = UUID.randomUUID();
        given(paymentRepository.findById(pid)).willReturn(Optional.of(Payment.builder()
                .id(pid).userId(uid).amount(new java.math.BigDecimal("199.00")).ccy(980)
                .status(PaymentStatus.PENDING).plan(Plan.PRO).kind(PaymentKind.CHECKOUT).build()));

        var read = service(props("tok")).paymentOf(pid, uid);

        assertThat(read.paid()).isFalse();
        assertThat(read.kind()).isEqualTo("PRO");
    }

    @Test
    void paymentOf_someoneElsesPayment_isNotFound() {
        UUID pid = UUID.randomUUID();
        given(paymentRepository.findById(pid)).willReturn(Optional.of(Payment.builder()
                .id(pid).userId(UUID.randomUUID()).amount(java.math.BigDecimal.TEN).ccy(980)
                .status(PaymentStatus.SUCCESS).plan(Plan.PRO).kind(PaymentKind.CHECKOUT).build()));

        assertThatThrownBy(() -> service(props("tok")).paymentOf(pid, UUID.randomUUID()))
                .isInstanceOf(com.majstr.backend.exception.ResourceNotFoundException.class);
    }

    @Test
    void webhook_successForAnObject_addsACreditAndGrantsNoPro() {
        UUID uid = UUID.randomUUID();
        User user = freeUser(uid);
        user.setWalletId("left-by-an-earlier-pro-checkout");
        Payment payment = Payment.builder()
                .id(UUID.randomUUID()).userId(uid).invoiceId("inv-obj")
                .amount(new BigDecimal("149")).ccy(980)
                .status(PaymentStatus.PENDING).plan(Plan.FREE).days(0).kind(PaymentKind.OBJECT)
                .build();
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv-obj")).willReturn(Optional.of(payment));
        given(paymentRepository.claimForGrant(any(), any())).willReturn(1);
        given(userRepository.findByIdForUpdate(uid)).willReturn(Optional.of(user));

        service(props("tok")).handleWebhook(body("inv-obj", "success", 14900), "sig");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        verify(userRepository).addObjectCredit(uid);
        assertThat(user.getPlan()).isEqualTo(Plan.FREE);
        assertThat(user.getPlanExpiresAt()).isNull();
        assertThat(payment.getCardSave()).isNull();
        verify(referralRewardRepository, never()).save(any());
    }

    @Test
    void webhook_objectAmountMismatch_creditsNothing() {
        UUID uid = UUID.randomUUID();
        Payment payment = Payment.builder()
                .id(UUID.randomUUID()).userId(uid).invoiceId("inv-obj")
                .amount(new BigDecimal("149")).ccy(980)
                .status(PaymentStatus.PENDING).plan(Plan.FREE).days(0).kind(PaymentKind.OBJECT)
                .build();
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv-obj")).willReturn(Optional.of(payment));

        service(props("tok")).handleWebhook(body("inv-obj", "success", 100), "sig");

        verify(userRepository, never()).addObjectCredit(any());
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
    }

    private static Payment pending(UUID uid, String invoiceId) {
        return Payment.builder()
                .id(UUID.randomUUID()).userId(uid).invoiceId(invoiceId)
                .amount(new BigDecimal("299")).ccy(980)
                .status(PaymentStatus.PENDING).plan(Plan.PRO).days(30)
                .build();
    }

    // ---- auto-renew: the card comes from walletData (iteration-auto-renew-2) ----

    private Payment cardSavingCheckout(UUID uid, String invoiceId) {
        return Payment.builder()
                .id(UUID.randomUUID()).userId(uid).invoiceId(invoiceId)
                .amount(new BigDecimal("299")).ccy(980).status(PaymentStatus.PENDING)
                .plan(Plan.PRO).days(30).period(BillingPeriod.MONTH).kind(PaymentKind.CHECKOUT)
                .cardSave(CardSave.PENDING)
                .build();
    }

    private void webhookFinds(Payment payment, User user) {
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId(payment.getInvoiceId())).willReturn(Optional.of(payment));
        given(paymentRepository.claimForGrant(any(), any())).willReturn(1);
        given(userRepository.findByIdForUpdate(user.getId())).willReturn(Optional.of(user));
    }

    private static byte[] paidWithWallet(String invoiceId, String walletData) {
        return ("{\"invoiceId\":\"" + invoiceId + "\",\"status\":\"success\",\"amount\":29900,\"ccy\":980,"
                + "\"paymentInfo\":{\"maskedPan\":\"444403******1902\"},\"walletData\":" + walletData + "}")
                .getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void webhook_walletDataCreated_savesTheCardAndTurnsAutoRenewOn() {
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        Payment payment = cardSavingCheckout(uid, "inv-card");
        webhookFinds(payment, user);

        service(props("tok")).handleWebhook(paidWithWallet("inv-card",
                "{\"cardToken\":\"tok-1\",\"walletId\":\"mono-wallet\",\"status\":\"created\"}"), "sig");

        assertThat(user.getPlan()).isEqualTo(Plan.PRO);
        assertThat(user.getCardToken()).isEqualTo("tok-1");
        assertThat(user.getCardMask()).isEqualTo("444403******1902");
        assertThat(user.getWalletId()).as("monobank's canonical id, not ours").isEqualTo("mono-wallet");
        assertThat(user.getRenewPeriod()).isEqualTo(BillingPeriod.MONTH);
        assertThat(user.isAutoRenew()).isTrue();
        assertThat(payment.getCardSave()).isEqualTo(CardSave.SAVED);
        verify(notices, never()).cardNotSaved(any(), anyBoolean());
    }

    @Test
    void webhook_noWalletData_leavesItPendingForTheReconcile() {
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        Payment payment = cardSavingCheckout(uid, "inv-none");
        webhookFinds(payment, user);

        service(props("tok")).handleWebhook(body("inv-none", "success", 29900), "sig");

        assertThat(user.getPlan()).isEqualTo(Plan.PRO); // the payment itself stands
        assertThat(user.isAutoRenew()).isFalse();
        assertThat(user.getCardToken()).isNull();
        assertThat(payment.getCardSave()).isEqualTo(CardSave.PENDING);
    }

    @Test
    void webhook_walletDataFailed_closesItAndTellsTheMaster() {
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        Payment payment = cardSavingCheckout(uid, "inv-fail");
        webhookFinds(payment, user);

        service(props("tok")).handleWebhook(paidWithWallet("inv-fail",
                "{\"walletId\":\"w\",\"status\":\"failed\"}"), "sig");

        assertThat(user.isAutoRenew()).isFalse();
        assertThat(payment.getCardSave()).isEqualTo(CardSave.FAILED);
        verify(notices).cardNotSaved(user, false);
    }

    @Test
    void webhook_paidInTheMonobankApp_isToldWhyNoCardWasSaved() {
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        Payment payment = cardSavingCheckout(uid, "inv-app");
        webhookFinds(payment, user);

        // What prod returned: paid in the monobank app, no walletData — the app never saves a card.
        service(props("tok")).handleWebhook(("{\"invoiceId\":\"inv-app\",\"status\":\"success\",\"amount\":29900,"
                + "\"ccy\":980,\"paymentInfo\":{\"paymentMethod\":\"monobank\"}}").getBytes(StandardCharsets.UTF_8), "sig");

        assertThat(user.getPlan()).isEqualTo(Plan.PRO);
        assertThat(user.isAutoRenew()).isFalse();
        assertThat(payment.getCardSave()).isEqualTo(CardSave.FAILED);
        verify(notices).cardNotSaved(user, true);
    }

    @Test
    void checkout_tokenizationOff_neverAsksToSaveTheCard() {
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        given(userRepository.findById(uid)).willReturn(Optional.of(user));
        ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
        given(paymentRepository.save(saved.capture())).willAnswer(i -> withId(i.getArgument(0)));
        given(monobankClient.createInvoice(anyLong(), eq(980), anyString(), anyString(), any(), anyString()))
                .willReturn(new MonobankClient.InvoiceCreated("inv-off", "http://pay"));
        BillingProperties off = new BillingProperties("tok", "https://api.monobank.ua",
                new BigDecimal("299"), 30, new BigDecimal("1494"), new BigDecimal("2748"), 3,
                "http://ret", "http://hook", false, 3, 30, 15, 3, new BigDecimal("149"), false);

        service(off).checkout(uid, true, BillingPeriod.MONTH); // a stale client still ticks the box

        verify(monobankClient).createInvoice(anyLong(), eq(980), anyString(), anyString(), isNull(), anyString());
        assertThat(saved.getValue().getCardSave()).isNull();
    }

    @Test
    void checkout_optIn_marksThePaymentAndReusesMonobanksWalletId() {
        UUID uid = UUID.randomUUID();
        User user = verifiedFreeUser(uid);
        user.setWalletId("mono-wallet");
        given(userRepository.findById(uid)).willReturn(Optional.of(user));
        ArgumentCaptor<Payment> saved = ArgumentCaptor.forClass(Payment.class);
        given(paymentRepository.save(saved.capture())).willAnswer(i -> withId(i.getArgument(0)));
        given(monobankClient.createInvoice(anyLong(), eq(980), anyString(), anyString(), any(), anyString()))
                .willReturn(new MonobankClient.InvoiceCreated("inv-on", "http://pay"));

        service(props("tok")).checkout(uid, true, BillingPeriod.MONTH);

        verify(monobankClient).createInvoice(anyLong(), eq(980), anyString(), anyString(), eq("mono-wallet"), anyString());
        assertThat(saved.getValue().getCardSave()).isEqualTo(CardSave.PENDING);
    }

    @Test
    void webhook_aRepeatedFailure_isToldOnce() {
        UUID uid = UUID.randomUUID();
        User user = renewable(uid);
        Payment payment = Payment.builder()
                .id(UUID.randomUUID()).userId(uid).invoiceId("inv-rf")
                .amount(new BigDecimal("299")).ccy(980).status(PaymentStatus.PENDING)
                .plan(Plan.PRO).days(30).kind(PaymentKind.AUTO_RENEW).renewsUntil(user.getPlanExpiresAt())
                .build();
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
        given(paymentRepository.findByInvoiceId("inv-rf")).willReturn(Optional.of(payment));
        given(userRepository.findById(uid)).willReturn(Optional.of(user));
        given(paymentRepository.findAutoRenewForCycle(eq(uid), any())).willReturn(List.of(payment));

        service(props("tok")).handleWebhook(body("inv-rf", "failure", 29900), "sig");
        service(props("tok")).handleWebhook(body("inv-rf", "failure", 29900), "sig");

        verify(notices).chargeFailed(eq(user), any(), any(), eq(2));
    }

    private static byte[] body(String invoiceId, String status, long amount) {
        return ("{\"invoiceId\":\"" + invoiceId + "\",\"status\":\"" + status
                + "\",\"amount\":" + amount + ",\"ccy\":980}").getBytes(StandardCharsets.UTF_8);
    }

    private static org.assertj.core.data.TemporalUnitOffset within60s() {
        return new org.assertj.core.data.TemporalUnitWithinOffset(60, ChronoUnit.SECONDS);
    }
}
