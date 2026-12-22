package com.majstr.backend.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The admin «🤖 ШІ-виклики» screen (iteration-assistant-1-ai-calls): what model calls cost, by flow, by model, by
 * day and by master — hryvnias at the admin's own rate. A call with no price for its model counts in
 * {@code unpricedCalls} and adds nothing to a sum, so a missing price is visible instead of silently cheap.
 */
public final class AdminAiCalls {

    private AdminAiCalls() {
    }

    public record Summary(int days, BigDecimal usdUah, long calls, long errors, long refused, long unpricedCalls,
                          BigDecimal costUsd, BigDecimal costUah, List<String> unpricedModels,
                          List<Group> byFlow, List<Group> byModel, List<Day> daily) {}

    /** {@code unpricedCalls}: calls in this group with no price for their model — their cost is not in {@code costUah}. */
    public record Group(String key, long calls, long errors, long unpricedCalls, long inputTokens, long outputTokens,
                        long cachedTokens, BigDecimal audioSeconds, BigDecimal costUah, long avgDurationMs) {}

    public record Day(LocalDate day, long calls, BigDecimal costUah) {}

    /** One master: plan now, calls and their cost in the period, what he paid us in it, and the difference. */
    public record Master(UUID userId, String email, String name, String plan, long calls, BigDecimal costUah,
                         BigDecimal paidUah, BigDecimal marginUah, boolean aiAbovePaid) {}

    /** One call — counters only, never what was said or shown. */
    public record Call(Instant at, String flow, String actor, String provider, String model, long inputTokens,
                       long outputTokens, long cachedTokens, BigDecimal audioSeconds, int imageCount,
                       BigDecimal costUah, int durationMs, String status, int retries) {}

    public record Price(UUID id, String provider, String model, BigDecimal inputPerMtok, BigDecimal outputPerMtok,
                        BigDecimal cachedPerMtok, BigDecimal cacheWritePerMtok, BigDecimal audioPerMinute,
                        Instant validFrom, String note) {}
}
