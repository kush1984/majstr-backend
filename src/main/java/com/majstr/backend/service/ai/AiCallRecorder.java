package com.majstr.backend.service.ai;

import com.majstr.backend.config.BackgroundErrors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The one door every model call is written through (iteration-assistant-1-ai-calls): {@code ai_call} gets
 * whose bill it is, the flow, provider and model, the usage the provider reported, the cost at the price of
 * the day ({@code ai_model_price}, the row kept as {@code price_snapshot}), the time and how it ended.
 *
 * <p>COUNTERS ONLY — no prompt, text, photo or audio reaches this class. It writes in its own transaction
 * AFTER the call returned (the HTTP to the model is never inside one), and it never fails the call it
 * describes: a write that fails is reported through {@link BackgroundErrors} and dropped.</p>
 */
@Slf4j
@Component
public class AiCallRecorder {

    public enum Status { OK, ERROR, TIMEOUT, REFUSED_BY_BUDGET }

    /** One call, as the accounting sees it. {@code flow} is an {@link AiFlow} name, or VOICE for the bot. */
    public record Call(AiCallContext.Caller caller, String flow, String provider, String model, AiUsage usage,
                       int imageCount, long durationMs, Status status, int retries) {}

    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);
    private static final BigDecimal SIXTY = BigDecimal.valueOf(60);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate ownTransaction;

    public AiCallRecorder(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void record(Call call) {
        try {
            ownTransaction.executeWithoutResult(tx -> insert(call, Instant.now()));
        } catch (RuntimeException e) {
            BackgroundErrors.capture("ai-call-record", e);
        }
    }

    /** «anthropic:claude-sonnet-5-5» → [anthropic, claude-sonnet-5-5]; anything else → [name, «unknown»]. */
    public static String[] providerAndModel(String providerName) {
        if (providerName == null || providerName.isBlank()) return new String[] {"unknown", "unknown"};
        // A flow with no key reports «unconfigured (<why>)» — the why may quote a «vendor:model» spec.
        if (providerName.startsWith("unconfigured")) return new String[] {"unconfigured", "none"};
        int colon = providerName.indexOf(':');
        if (colon < 0) return new String[] {clip(providerName.trim().toLowerCase(Locale.ROOT), 20), "unknown"};
        String model = providerName.substring(colon + 1).trim();
        return new String[] {clip(providerName.substring(0, colon).trim().toLowerCase(Locale.ROOT), 20),
                model.isEmpty() ? "unknown" : clip(model, 80)};
    }

    private static String clip(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    private void insert(Call call, Instant at) {
        AiUsage u = call.usage() == null ? AiUsage.NONE : call.usage();
        Price price = priceAt(call.provider(), call.model(), at);
        BigDecimal cost = price == null || call.status() == Status.REFUSED_BY_BUDGET ? null : cost(u, price);
        String snapshot = price == null ? null : price.json();
        AiCallContext.Caller caller = call.caller();
        jdbc.update("""
                INSERT INTO ai_call (id, user_id, actor, flow, provider, model, input_tokens, output_tokens,
                    cached_tokens, cache_write_tokens, audio_seconds, image_count, cost_usd, price_snapshot,
                    duration_ms, status, retries, project_id, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?, ?)
                """,
                UUID.randomUUID(), caller.userId(), caller.actor().name(), call.flow(), call.provider(), call.model(),
                u.inputTokens(), u.outputTokens(), u.cachedTokens(), u.cacheWriteTokens(), u.audioSeconds(),
                call.imageCount(), cost, snapshot, (int) Math.min(Integer.MAX_VALUE, Math.max(0, call.durationMs())),
                call.status().name(), call.retries(), caller.projectId(), Timestamp.from(at));
    }

    static BigDecimal cost(AiUsage u, Price p) {
        BigDecimal tokens = per(u.inputTokens(), p.input())
                .add(per(u.outputTokens(), p.output()))
                .add(per(u.cachedTokens(), p.cached()))
                .add(per(u.cacheWriteTokens(), p.cacheWrite()));
        BigDecimal audio = u.audioSeconds().multiply(p.audioPerMinute()).divide(SIXTY, MathContext.DECIMAL64);
        return tokens.add(audio).setScale(6, RoundingMode.HALF_UP);
    }

    private static BigDecimal per(long tokens, BigDecimal perMillion) {
        return BigDecimal.valueOf(tokens).multiply(perMillion).divide(MILLION, MathContext.DECIMAL64);
    }

    private Price priceAt(String provider, String model, Instant at) {
        List<Price> rows = jdbc.query("""
                SELECT input_per_mtok, output_per_mtok, cached_per_mtok, cache_write_per_mtok, audio_per_minute,
                       valid_from
                FROM ai_model_price
                WHERE provider = ? AND model = ? AND valid_from <= ?
                ORDER BY valid_from DESC
                LIMIT 1
                """, (rs, i) -> new Price(rs.getBigDecimal(1), rs.getBigDecimal(2), rs.getBigDecimal(3),
                rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getTimestamp(6).toInstant()),
                provider, model, Timestamp.from(at));
        return rows.isEmpty() ? null : rows.get(0);
    }

    record Price(BigDecimal input, BigDecimal output, BigDecimal cached, BigDecimal cacheWrite,
                 BigDecimal audioPerMinute, Instant validFrom) {

        /** The row the cost was taken from — numbers and a date only, built by hand to stay dependency-free. */
        String json() {
            Map<String, Object> m = Map.of("inputPerMtok", input, "outputPerMtok", output, "cachedPerMtok", cached,
                    "cacheWritePerMtok", cacheWrite, "audioPerMinute", audioPerMinute);
            StringBuilder sb = new StringBuilder("{");
            m.forEach((k, v) -> sb.append('"').append(k).append("\":").append(((BigDecimal) v).toPlainString()).append(','));
            return sb.append("\"validFrom\":\"").append(validFrom).append("\"}").toString();
        }
    }
}
