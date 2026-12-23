package com.majstr.backend.service;

import com.majstr.backend.config.BillingProperties;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.User;
import com.majstr.backend.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

@ExtendWith(MockitoExtension.class)
class BillingExpiryServiceTest {

    @Mock UserRepository userRepository;

    private BillingExpiryService service() {
        BillingProperties props = new BillingProperties("", "https://api.monobank.ua",
                new BigDecimal("299"), 30, new BigDecimal("1494"), new BigDecimal("2748"), 3,
                "http://ret", "http://hook", true, 3, 30, 15, 3, new BigDecimal("149"), true);
        return new BillingExpiryService(userRepository,
                org.mockito.Mockito.mock(org.springframework.transaction.PlatformTransactionManager.class), props);
    }

    @Test
    void downgradeExpired_flipsLapsedProToFreeAndClearsExpiry() {
        User lapsed = User.builder()
                .id(UUID.randomUUID()).email("m@x").plan(Plan.PRO)
                .planExpiresAt(Instant.now().minus(5, ChronoUnit.DAYS))
                .build();
        given(userRepository.findExpiredSubscriptionIds(any(), any())).willReturn(List.of(lapsed.getId()));
        given(userRepository.findByIdForUpdate(lapsed.getId())).willReturn(java.util.Optional.of(lapsed));

        service().downgradeExpired();

        assertThat(lapsed.getPlan()).isEqualTo(Plan.FREE);
        assertThat(lapsed.getPlanExpiresAt()).isNull();
    }

    @Test
    void downgradeExpired_noExpiredSubscriptionsIsANoOp() {
        given(userRepository.findExpiredSubscriptionIds(any(), any())).willReturn(List.of());

        service().downgradeExpired(); // must not throw
    }

    @Test
    void downgradeExpired_passesTwoThresholds_nowAndNowMinusGrace() {
        // The fix lives in HOW the window is applied: `now` for anything with no charge pending, and
        // `now - grace` only for a renewable subscription. Folding them into one cutoff is what gave
        // a 5-day trial nearly nine days of PRO.
        ArgumentCaptor<Instant> nowArg = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> graceArg = ArgumentCaptor.forClass(Instant.class);
        given(userRepository.findExpiredSubscriptionIds(any(), any())).willReturn(List.of());

        service().downgradeExpired();

        verify(userRepository).findExpiredSubscriptionIds(nowArg.capture(), graceArg.capture());
        assertThat(Duration.between(graceArg.getValue(), nowArg.getValue()).toDays()).isEqualTo(3);
    }
}
