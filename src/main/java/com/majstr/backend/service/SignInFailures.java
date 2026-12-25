package com.majstr.backend.service;

import com.majstr.backend.config.BackgroundErrors;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * When OUR side of a «Sign in with Google / Telegram» breaks — the keys could not be read, the provider's answer
 * could not be parsed, no key fits the token, the provider is unreachable — Sentry hears it (owner, 2026-12-25).
 * Until then such a break was a WARN in the Railway log and every sign-in failed silently (Telegram's gzipped keys,
 * 2026-12-24). A master's own refusal (an expired code, a forged or stale token) is NOT ours and is never reported.
 *
 * <p>At most once an hour per cause: one break fails every sign-in, and one event is enough. What is sent is the
 * cause and a fixed message — never a token, a code, a name or an email.</p>
 */
public class SignInFailures {

    static final Duration QUIET = Duration.ofHours(1);

    private final Clock clock;
    private final BiConsumer<String, Throwable> sink;
    private final Map<String, Instant> lastSent = new ConcurrentHashMap<>();

    public SignInFailures(Clock clock, BiConsumer<String, Throwable> sink) {
        this.clock = clock;
        this.sink = sink;
    }

    /** The real one: {@code background=sign-in:<cause>} in Sentry. */
    public static SignInFailures toSentry(Clock clock) {
        return new SignInFailures(clock, (cause, error) -> BackgroundErrors.capture("sign-in:" + cause, error));
    }

    /**
     * Reports {@code cause} unless it was reported within the last hour. {@code message} is ours (fixed text); the
     * underlying error is attached only as its type — its message may carry what the provider sent.
     */
    public void report(String cause, String message, Throwable underlying) {
        Instant now = clock.instant();
        boolean[] send = {false};
        lastSent.compute(cause, (k, last) -> {
            if (last == null || !now.isBefore(last.plus(QUIET))) {
                send[0] = true;
                return now;
            }
            return last;
        });
        if (send[0]) {
            String type = underlying == null ? "" : " (" + underlying.getClass().getSimpleName() + ")";
            sink.accept(cause, new IllegalStateException(message + type));
        }
    }
}
