package com.majstr.backend.service;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** A broken sign-in on OUR side reaches Sentry — once an hour per cause, with our words only (owner, 2026-12-25). */
class SignInFailuresTest {

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-25T10:00:00Z"));
    private final List<String> sent = new ArrayList<>();
    private final SignInFailures failures = new SignInFailures(clock(), (cause, e) -> sent.add(cause + " | " + e.getMessage()));

    @Test
    void onceAnHourPerCause_eachCauseOnItsOwn() {
        failures.report("telegram:keys", "Could not read keys", new IllegalStateException("secret body"));
        failures.report("telegram:keys", "Could not read keys", null);
        failures.report("google:keys", "Could not read keys", null);
        assertThat(sent).hasSize(2);

        now.set(now.get().plusSeconds(59 * 60));
        failures.report("telegram:keys", "Could not read keys", null);
        assertThat(sent).hasSize(2);

        now.set(now.get().plusSeconds(60));
        failures.report("telegram:keys", "Could not read keys", null);
        assertThat(sent).hasSize(3);
    }

    @Test
    void theUnderlyingErrorTravelsAsItsTypeOnly_neverItsMessage() {
        failures.report("telegram:token-answer", "Telegram's answer could not be parsed",
                new IllegalArgumentException("{\"id_token\":\"eyJ…\",\"name\":\"Петро\"}"));

        assertThat(sent).containsExactly(
                "telegram:token-answer | Telegram's answer could not be parsed (IllegalArgumentException)");
    }

    private Clock clock() {
        return new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
    }
}
