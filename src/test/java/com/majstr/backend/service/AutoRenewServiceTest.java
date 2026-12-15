package com.majstr.backend.service;

import com.majstr.backend.config.BillingProperties;
import com.majstr.backend.entity.Payment;
import com.majstr.backend.entity.PaymentStatus;
import com.majstr.backend.entity.User;
import com.majstr.backend.repository.PaymentRepository;
import com.majstr.backend.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AutoRenewServiceTest {

    @Mock BillingService billingService;
    @Mock AutoRenewNotices notices;
    @Mock UserRepository userRepository;
    @Mock PaymentRepository paymentRepository;

    private AutoRenewService service() {
        BillingProperties props = new BillingProperties("tok", "https://api.monobank.ua",
                new BigDecimal("299"), 30, new BigDecimal("1494"), new BigDecimal("2748"), 5,
                "http://ret", "http://hook", true, 3, 30, 15, 3, new BigDecimal("149"), true);
        return new AutoRenewService(props, billingService, notices, userRepository, paymentRepository);
    }

    private User due(UUID id, Instant expiresAt) {
        return User.builder().id(id).email("m@x").autoRenew(true).cardToken("tok").cardMask("mask")
                .planExpiresAt(expiresAt).build();
    }

    private Payment attempt(PaymentStatus status, Instant createdAt) {
        return Payment.builder().id(UUID.randomUUID()).status(status).createdAt(createdAt).build();
    }

    private static Instant ago(Duration d) {
        return Instant.now().minus(d);
    }

    @Test
    void sendReminders_sendsOneReminderAndMarksIt() {
        UUID id = UUID.randomUUID();
        Instant expires = Instant.now().plus(2, ChronoUnit.DAYS);
        User u = due(id, expires);
        given(userRepository.findAutoRenewReminderDue(any(), any())).willReturn(List.of(u));

        service().sendReminders();

        // The reminder names the day the charge goes out — one day ahead of the end — and the price.
        verify(notices).reminder(u, expires.minus(1, ChronoUnit.DAYS), new BigDecimal("299"));
        assertThat(u.getRenewReminderSentAt()).isNotNull();
        verify(userRepository).save(u);
    }

    @Test
    void chargeDue_looksOneDayAhead_soProNeverLapses() {
        given(userRepository.findAutoRenewChargeDue(any(), any())).willReturn(List.of());

        service().chargeDue();

        ArgumentCaptor<Instant> before = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> graceStart = ArgumentCaptor.forClass(Instant.class);
        verify(userRepository).findAutoRenewChargeDue(before.capture(), graceStart.capture());
        assertThat(before.getValue()).isCloseTo(Instant.now().plus(1, ChronoUnit.DAYS),
                within(60, ChronoUnit.SECONDS));
        assertThat(graceStart.getValue()).isCloseTo(Instant.now().minus(5, ChronoUnit.DAYS),
                within(60, ChronoUnit.SECONDS));
    }

    @Test
    void chargeDue_firstAttempt_charges() {
        UUID id = UUID.randomUUID();
        User u = due(id, Instant.now().plus(10, ChronoUnit.HOURS));
        given(userRepository.findAutoRenewChargeDue(any(), any())).willReturn(List.of(u));
        given(paymentRepository.findAutoRenewForCycle(id, u.getPlanExpiresAt())).willReturn(List.of());

        service().chargeDue();

        verify(billingService).chargeAutoRenew(id);
    }

    @Test
    void chargeDue_inFlightPending_skips() {
        UUID id = UUID.randomUUID();
        User u = due(id, Instant.now().minus(1, ChronoUnit.HOURS));
        given(userRepository.findAutoRenewChargeDue(any(), any())).willReturn(List.of(u));
        given(paymentRepository.findAutoRenewForCycle(eq(id), any()))
                .willReturn(List.of(attempt(PaymentStatus.PENDING, ago(Duration.ofDays(1)))));

        service().chargeDue();

        verify(billingService, never()).chargeAutoRenew(any());
    }

    @Test
    void chargeDue_anotherRunWonTheCycle_isQuiet() {
        UUID id = UUID.randomUUID();
        User u = due(id, Instant.now().plus(1, ChronoUnit.HOURS));
        given(userRepository.findAutoRenewChargeDue(any(), any())).willReturn(List.of(u));
        given(paymentRepository.findAutoRenewForCycle(eq(id), any())).willReturn(List.of());
        willThrow(new DataIntegrityViolationException("ux_payments_auto_renew_cycle"))
                .given(billingService).chargeAutoRenew(id);

        assertThatCode(() -> service().chargeDue()).doesNotThrowAnyException();
    }

    @Test
    void mayCharge_followsDayZeroOneThree() {
        Instant now = Instant.now();
        // Nothing yet → go.
        assertThat(AutoRenewService.mayCharge(List.of(), now)).isTrue();
        // One failure: wait a day.
        assertThat(AutoRenewService.mayCharge(
                List.of(attempt(PaymentStatus.FAILURE, now.minus(Duration.ofHours(5)))), now)).isFalse();
        assertThat(AutoRenewService.mayCharge(
                List.of(attempt(PaymentStatus.FAILURE, now.minus(Duration.ofHours(23).plusMinutes(30)))), now))
                .as("a cron run a few minutes early still counts as the next day").isTrue();
        // Two failures: wait two days after the second.
        List<Payment> two = List.of(
                attempt(PaymentStatus.FAILURE, now.minus(Duration.ofDays(1))),
                attempt(PaymentStatus.EXPIRED, now.minus(Duration.ofDays(2))));
        assertThat(AutoRenewService.mayCharge(two, now)).isFalse();
        List<Payment> twoOld = List.of(
                attempt(PaymentStatus.FAILURE, now.minus(Duration.ofDays(2))),
                attempt(PaymentStatus.FAILURE, now.minus(Duration.ofDays(3))));
        assertThat(AutoRenewService.mayCharge(twoOld, now)).isTrue();
        // Three failures: stop.
        List<Payment> three = List.of(
                attempt(PaymentStatus.FAILURE, now.minus(Duration.ofDays(5))),
                attempt(PaymentStatus.FAILURE, now.minus(Duration.ofDays(6))),
                attempt(PaymentStatus.FAILURE, now.minus(Duration.ofDays(7))));
        assertThat(AutoRenewService.mayCharge(three, now)).isFalse();
        // Paid this cycle → never again.
        assertThat(AutoRenewService.mayCharge(
                List.of(attempt(PaymentStatus.SUCCESS, now.minus(Duration.ofDays(3)))), now)).isFalse();
    }
}
