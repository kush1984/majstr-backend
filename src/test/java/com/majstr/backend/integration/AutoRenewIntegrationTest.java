package com.majstr.backend.integration;

import com.majstr.backend.billing.MonobankClient;
import com.majstr.backend.billing.MonobankSignatureVerifier;
import com.majstr.backend.entity.BillingPeriod;
import com.majstr.backend.entity.CardSave;
import com.majstr.backend.entity.Payment;
import com.majstr.backend.entity.PaymentKind;
import com.majstr.backend.entity.PaymentStatus;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.Role;
import com.majstr.backend.entity.User;
import com.majstr.backend.repository.PaymentRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.AutoRenewService;
import com.majstr.backend.service.BillingReconcileJob;
import com.majstr.backend.service.BillingService;
import com.majstr.backend.service.MasterNotifier;
import com.majstr.backend.service.ProfileService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Auto-renew end to end on real transactions (iteration-auto-renew-2): the card is saved from the
 * webhook's walletData (or by the reconcile asking again), the job charges ONCE per cycle however often
 * it runs, failures retry on day 0 / 1 / 3 and are told first and last, a switched-off subscription is
 * never charged, and a webhook delivered twice renews once.
 */
// Same properties and mocks as BillingChargeIntegrationTest: they share one cached context (one pool).
@SpringBootTest(properties = {
        "app.billing.monobank-token=test-token",
        "app.billing.tokenization-enabled=true",
        "app.billing.grace-days=5"})
class AutoRenewIntegrationTest extends IntegrationTestBase {

    @MockitoBean MonobankClient monobankClient;
    @MockitoBean MonobankSignatureVerifier signatureVerifier;
    @MockitoBean MasterNotifier masterNotifier;

    @Autowired BillingService billingService;
    @Autowired AutoRenewService autoRenewService;
    @Autowired BillingReconcileJob reconcileJob;
    @Autowired ProfileService profileService;
    @Autowired UserRepository userRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired JdbcTemplate jdbc;

    private User master(boolean autoRenew, Instant expiresAt) {
        String unique = UUID.randomUUID().toString();
        String email = unique + "@majstr.test";
        return userRepository.save(User.builder()
                .email(email)
                .emailCanonical(email)
                .emailVerified(true)
                .passwordHash("x")
                .fullName("Майстер")
                .plan(expiresAt == null ? Plan.FREE : Plan.PRO)
                .role(Role.USER)
                .referralCode(unique.substring(0, 10))
                .autoRenew(autoRenew)
                .cardToken(autoRenew ? "card-" + unique : null)
                .cardMask(autoRenew ? "444403******1902" : null)
                .renewPeriod(autoRenew ? BillingPeriod.MONTH : null)
                .planExpiresAt(expiresAt)
                // This cycle's T-3 reminder already went out, so a test hears only what it is about.
                .renewReminderSentAt(autoRenew ? Instant.now() : null)
                .build());
    }

    /** Every charge gets its own invoice id; the count says how many reached the gateway. */
    private AtomicInteger countCharges(User user) {
        AtomicInteger charges = new AtomicInteger();
        given(monobankClient.tokenPayment(eq(user.getCardToken()), anyLong(), anyInt(), anyString(), anyString()))
                .willAnswer(call -> "inv-" + charges.incrementAndGet() + "-" + call.getArgument(3));
        return charges;
    }

    private void webhooksVerify() {
        given(signatureVerifier.verify(any(), any(), any())).willReturn(true);
        given(monobankClient.publicKey()).willReturn("pk");
    }

    private void deliver(String invoiceId, String status, String extra) {
        billingService.handleWebhook(("{\"invoiceId\":\"" + invoiceId + "\",\"status\":\"" + status
                + "\",\"amount\":29900,\"ccy\":980" + extra + "}").getBytes(StandardCharsets.UTF_8), "sig");
    }

    private List<Payment> autoRenewsOf(User user) {
        return paymentRepository.findAutoRenewSince(user.getId(), Instant.now().minus(30, ChronoUnit.DAYS));
    }

    private Payment latest(User user) {
        return autoRenewsOf(user).getFirst();
    }

    /** A day passes: every attempt this master has is that much older. */
    private void daysPass(User user, int days) {
        jdbc.update("UPDATE payments SET created_at = created_at - make_interval(days => ?) WHERE user_id = ?",
                days, user.getId());
    }

    private List<String> titlesTold() {
        ArgumentCaptor<MasterNotifier.Notice> told = ArgumentCaptor.forClass(MasterNotifier.Notice.class);
        verify(masterNotifier, atLeastOnce()).notify(any(), told.capture());
        return told.getAllValues().stream().map(MasterNotifier.Notice::title).toList();
    }

    @Test
    void twoRunsOfTheJob_evenAtOnce_chargeTheCycleOnce() {
        User user = master(true, Instant.now().plus(6, ChronoUnit.HOURS)); // ends within the day ahead
        AtomicInteger charges = countCharges(user);

        CompletableFuture<Void> a = CompletableFuture.runAsync(autoRenewService::runAutoRenew);
        CompletableFuture<Void> b = CompletableFuture.runAsync(autoRenewService::runAutoRenew);
        CompletableFuture.allOf(a, b).join();
        autoRenewService.runAutoRenew(); // and once more, the next morning's run before the webhook

        assertThat(charges.get()).isEqualTo(1);
        assertThat(autoRenewsOf(user)).hasSize(1);
        assertThat(latest(user).getRenewsUntil()).isNotNull();
    }

    @Test
    void notDueYet_isNotCharged_butIsRemindedOnce() {
        User user = master(true, Instant.now().plus(2, ChronoUnit.DAYS));
        jdbc.update("UPDATE users SET renew_reminder_sent_at = NULL WHERE id = ?", user.getId());
        AtomicInteger charges = countCharges(user);

        autoRenewService.runAutoRenew();
        autoRenewService.runAutoRenew();

        assertThat(charges.get()).isZero();
        verify(masterNotifier, times(1)).notify(any(), any());
        assertThat(titlesTold().getFirst()).startsWith("Автопродовження PRO ");
    }

    @Test
    void aFailedCharge_retriesOnDayOneAndThree_toldFirstAndLast() {
        webhooksVerify();
        User user = master(true, Instant.now().plus(6, ChronoUnit.HOURS));
        AtomicInteger charges = countCharges(user);

        // Day 0: charge, refused.
        autoRenewService.runAutoRenew();
        deliver(latest(user).getInvoiceId(), "failure", "");
        assertThat(titlesTold()).containsExactly("Не вдалося списати 299 ₴");

        // The same day again: no retry yet.
        autoRenewService.runAutoRenew();
        assertThat(charges.get()).isEqualTo(1);

        // Day 1: retry, refused — not told again (we keep trying).
        daysPass(user, 1);
        autoRenewService.runAutoRenew();
        assertThat(charges.get()).isEqualTo(2);
        deliver(latest(user).getInvoiceId(), "failure", "");
        assertThat(titlesTold()).hasSize(1);

        // Day 2: still waiting for day 3.
        daysPass(user, 1);
        autoRenewService.runAutoRenew();
        assertThat(charges.get()).isEqualTo(2);

        // Day 3: last try, refused — told that we stopped.
        daysPass(user, 1);
        autoRenewService.runAutoRenew();
        assertThat(charges.get()).isEqualTo(3);
        deliver(latest(user).getInvoiceId(), "failure", "");
        assertThat(titlesTold()).hasSize(2);

        // Nothing more, however long we wait — the downgrade job ends it after grace.
        daysPass(user, 3);
        autoRenewService.runAutoRenew();
        assertThat(charges.get()).isEqualTo(3);
        User after = userRepository.findById(user.getId()).orElseThrow();
        assertThat(after.getPlan()).isEqualTo(Plan.PRO); // PRO holds through grace
    }

    @Test
    void switchedOffMidPeriod_isNeverCharged_andKeepsProToTheEnd() {
        Instant end = Instant.now().plus(6, ChronoUnit.HOURS);
        User user = master(true, end);
        AtomicInteger charges = countCharges(user);

        profileService.setAutoRenew(user.getId(), false);
        autoRenewService.runAutoRenew();

        assertThat(charges.get()).isZero();
        User after = userRepository.findById(user.getId()).orElseThrow();
        assertThat(after.isAutoRenew()).isFalse();
        assertThat(after.getPlan()).isEqualTo(Plan.PRO);
        assertThat(after.getPlanExpiresAt()).isCloseTo(end, within(1, ChronoUnit.SECONDS));
    }

    @Test
    void aSuccessDeliveredTwice_renewsOnce_andIsToldOnce() {
        webhooksVerify();
        User user = master(true, Instant.now().plus(6, ChronoUnit.HOURS));
        countCharges(user);
        autoRenewService.runAutoRenew();
        String invoice = latest(user).getInvoiceId();
        Instant before = userRepository.findById(user.getId()).orElseThrow().getPlanExpiresAt();

        deliver(invoice, "success", "");
        deliver(invoice, "success", "");

        Instant after = userRepository.findById(user.getId()).orElseThrow().getPlanExpiresAt();
        assertThat(after).isCloseTo(before.plus(30, ChronoUnit.DAYS),
                within(1, ChronoUnit.SECONDS));
        assertThat(titlesTold()).singleElement().asString().startsWith("PRO продовжено до ");
        // The renewed cycle is a new one: the job has nothing to charge.
        autoRenewService.runAutoRenew();
        assertThat(autoRenewsOf(user)).hasSize(1);
    }

    @Test
    void aCheckoutWithTheBox_savesTheCardFromTheWebhook() {
        webhooksVerify();
        User user = master(false, null);
        given(monobankClient.createInvoice(anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .willReturn(new MonobankClient.InvoiceCreated("inv-box-" + user.getId(), "http://pay"));

        billingService.checkout(user.getId(), true, BillingPeriod.MONTH);
        deliver("inv-box-" + user.getId(), "success", ",\"paymentInfo\":{\"maskedPan\":\"444403******1902\"},"
                + "\"walletData\":{\"cardToken\":\"tok-x\",\"walletId\":\"mono-w\",\"status\":\"created\"}");

        User after = userRepository.findById(user.getId()).orElseThrow();
        assertThat(after.getPlan()).isEqualTo(Plan.PRO);
        assertThat(after.isAutoRenew()).isTrue();
        assertThat(after.getCardToken()).isEqualTo("tok-x");
        assertThat(after.getWalletId()).isEqualTo("mono-w");
        Payment paid = paymentRepository.findByInvoiceId("inv-box-" + user.getId()).orElseThrow();
        assertThat(paid.getCardSave()).isEqualTo(CardSave.SAVED);
        assertThat(paid.getKind()).isEqualTo(PaymentKind.CHECKOUT);
    }

    @Test
    void aTokenStillBeingMade_isPickedUpByTheReconcile() {
        webhooksVerify();
        User user = master(false, null);
        String invoice = "inv-late-" + user.getId();
        given(monobankClient.createInvoice(anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .willReturn(new MonobankClient.InvoiceCreated(invoice, "http://pay"));
        billingService.checkout(user.getId(), true, BillingPeriod.MONTH);
        deliver(invoice, "success", ",\"walletData\":{\"walletId\":\"tmp\",\"status\":\"new\"}");
        assertThat(userRepository.findById(user.getId()).orElseThrow().isAutoRenew()).isFalse();

        given(monobankClient.invoiceStatus(invoice)).willReturn(Map.of(
                "invoiceId", invoice, "status", "success", "amount", 29900,
                "paymentInfo", Map.of("maskedPan", "444403******1902"),
                "walletData", Map.of("cardToken", "tok-late", "walletId", "mono-w2", "status", "created")));
        reconcileJob.reconcile();

        User after = userRepository.findById(user.getId()).orElseThrow();
        assertThat(after.isAutoRenew()).isTrue();
        assertThat(after.getCardToken()).isEqualTo("tok-late");
        assertThat(paymentRepository.findByInvoiceId(invoice).orElseThrow().getCardSave()).isEqualTo(CardSave.SAVED);
        verify(masterNotifier, never()).notify(any(), any());
    }

    @Test
    void noTokenWithinADay_isClosedAsNotSaved_andTold() {
        webhooksVerify();
        User user = master(false, null);
        String invoice = "inv-never-" + user.getId();
        given(monobankClient.createInvoice(anyLong(), anyInt(), anyString(), anyString(), anyString(), anyString()))
                .willReturn(new MonobankClient.InvoiceCreated(invoice, "http://pay"));
        billingService.checkout(user.getId(), true, BillingPeriod.MONTH);
        deliver(invoice, "success", ""); // monobank sent no walletData at all — what prod saw
        jdbc.update("UPDATE payments SET paid_at = now() - interval '25 hours' WHERE invoice_id = ?", invoice);
        given(monobankClient.invoiceStatus(invoice)).willReturn(Map.of(
                "invoiceId", invoice, "status", "success", "amount", 29900));

        reconcileJob.reconcile();

        assertThat(paymentRepository.findByInvoiceId(invoice).orElseThrow().getCardSave()).isEqualTo(CardSave.FAILED);
        assertThat(userRepository.findById(user.getId()).orElseThrow().isAutoRenew()).isFalse();
        assertThat(titlesTold()).containsExactly("Автопродовження не ввімкнулося");
    }
}
