package com.majstr.backend.service;

import com.majstr.backend.config.LocalizationConfig;
import com.majstr.backend.dto.AdminAiCalls;
import com.majstr.backend.dto.AiModelPriceRequest;
import com.majstr.backend.dto.AiSettingsRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The admin «🤖 ШІ-виклики» screen (iteration-assistant-1-ai-calls): reads {@code ai_call}, converts at the
 * admin's USD → UAH rate, and keeps the price list. Masters only ({@code role = USER}) in the per-master table;
 * the totals count every call, the admin's own tests included, because the bill does.
 */
@Service
@RequiredArgsConstructor
public class AdminAiCallService {

    /** The periods the screen offers. */
    static final Set<Integer> PERIODS = Set.of(7, 30, 90);
    private static final int MASTER_ROWS = 300;
    private static final int CALL_ROWS = 300;

    private final JdbcTemplate jdbc;

    @Transactional(readOnly = true)
    public AdminAiCalls.Summary summary(int days) {
        int period = period(days);
        Timestamp from = from(period);
        BigDecimal rate = rate();
        Map<String, Object> t = jdbc.queryForMap("""
                SELECT count(*) AS calls,
                       count(*) FILTER (WHERE status IN ('ERROR', 'TIMEOUT')) AS errors,
                       count(*) FILTER (WHERE status = 'REFUSED_BY_BUDGET') AS refused,
                       count(*) FILTER (WHERE cost_usd IS NULL AND status <> 'REFUSED_BY_BUDGET') AS unpriced,
                       coalesce(sum(cost_usd), 0) AS cost
                FROM ai_call WHERE created_at >= ?
                """, from);
        List<String> unpricedModels = jdbc.queryForList("""
                SELECT DISTINCT provider || ':' || model FROM ai_call
                WHERE created_at >= ? AND cost_usd IS NULL AND status <> 'REFUSED_BY_BUDGET'
                ORDER BY 1
                """, String.class, from);
        BigDecimal costUsd = (BigDecimal) t.get("cost");
        return new AdminAiCalls.Summary(period, rate, ((Number) t.get("calls")).longValue(),
                ((Number) t.get("errors")).longValue(), ((Number) t.get("refused")).longValue(),
                ((Number) t.get("unpriced")).longValue(), costUsd.setScale(4, RoundingMode.HALF_UP),
                uah(costUsd, rate), unpricedModels, groups("flow", from, rate),
                groups("provider || ':' || model", from, rate), daily(period, from, rate));
    }

    @Transactional(readOnly = true)
    public List<AdminAiCalls.Master> masters(int days) {
        Timestamp from = from(period(days));
        BigDecimal rate = rate();
        return jdbc.query("""
                WITH spent AS (
                    SELECT user_id, count(*) AS calls, coalesce(sum(cost_usd), 0) AS cost
                    FROM ai_call WHERE created_at >= ? AND user_id IS NOT NULL
                    GROUP BY user_id
                ), paid AS (
                    SELECT user_id, sum(amount) AS paid
                    FROM payments WHERE status = 'SUCCESS' AND paid_at >= ?
                    GROUP BY user_id
                )
                SELECT u.id, u.email, u.full_name,
                       CASE WHEN u.plan <> 'FREE' AND (u.plan_expires_at IS NULL OR u.plan_expires_at > now())
                            THEN u.plan ELSE 'FREE' END AS plan,
                       s.calls, s.cost, coalesce(p.paid, 0) AS paid
                FROM spent s
                JOIN users u ON u.id = s.user_id AND u.role = 'USER'
                LEFT JOIN paid p ON p.user_id = s.user_id
                ORDER BY s.cost DESC, s.calls DESC
                LIMIT ?
                """, (rs, i) -> {
            BigDecimal cost = uah(rs.getBigDecimal("cost"), rate);
            BigDecimal paid = rs.getBigDecimal("paid").setScale(2, RoundingMode.HALF_UP);
            return new AdminAiCalls.Master(rs.getObject("id", UUID.class), rs.getString("email"),
                    rs.getString("full_name"), rs.getString("plan"), rs.getLong("calls"), cost, paid,
                    paid.subtract(cost), cost.compareTo(paid) > 0);
        }, from, from, MASTER_ROWS);
    }

    @Transactional(readOnly = true)
    public List<AdminAiCalls.Call> calls(UUID userId, int days) {
        Timestamp from = from(period(days));
        BigDecimal rate = rate();
        return jdbc.query("""
                SELECT created_at, flow, actor, provider, model, input_tokens, output_tokens, cached_tokens,
                       audio_seconds, image_count, cost_usd, duration_ms, status, retries
                FROM ai_call WHERE user_id = ? AND created_at >= ?
                ORDER BY created_at DESC
                LIMIT ?
                """, (rs, i) -> new AdminAiCalls.Call(rs.getTimestamp("created_at").toInstant(), rs.getString("flow"),
                rs.getString("actor"), rs.getString("provider"), rs.getString("model"), rs.getLong("input_tokens"),
                rs.getLong("output_tokens"), rs.getLong("cached_tokens"), rs.getBigDecimal("audio_seconds"),
                rs.getInt("image_count"), rs.getBigDecimal("cost_usd") == null ? null
                        : uah(rs.getBigDecimal("cost_usd"), rate),
                rs.getInt("duration_ms"), rs.getString("status"), rs.getInt("retries")), userId, from, CALL_ROWS);
    }

    @Transactional(readOnly = true)
    public List<AdminAiCalls.Price> prices() {
        return jdbc.query("""
                SELECT id, provider, model, input_per_mtok, output_per_mtok, cached_per_mtok, cache_write_per_mtok,
                       audio_per_minute, valid_from, note
                FROM ai_model_price ORDER BY provider, model, valid_from DESC
                """, (rs, i) -> price(rs));
    }

    /** A new row: the old price stays for the calls made at it. Same model + same moment twice is refused. */
    @Transactional
    public AdminAiCalls.Price addPrice(AiModelPriceRequest req) {
        String provider = req.provider().trim().toLowerCase(Locale.ROOT);
        String model = req.model().trim();
        Instant validFrom = (req.validFrom() == null ? Instant.now() : req.validFrom()).truncatedTo(ChronoUnit.SECONDS);
        Integer clash = jdbc.queryForObject(
                "SELECT count(*) FROM ai_model_price WHERE provider = ? AND model = ? AND valid_from = ?",
                Integer.class, provider, model, Timestamp.from(validFrom));
        if (clash != null && clash > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A price for " + provider + ":" + model + " already starts at " + validFrom);
        }
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO ai_model_price (id, provider, model, input_per_mtok, output_per_mtok, cached_per_mtok,
                    cache_write_per_mtok, audio_per_minute, valid_from, note)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, provider, model, req.inputPerMtok(), req.outputPerMtok(), req.cachedPerMtok(),
                req.cacheWritePerMtok(), req.audioPerMinute(), Timestamp.from(validFrom),
                req.note() == null || req.note().isBlank() ? null : req.note().trim());
        return jdbc.queryForObject("""
                SELECT id, provider, model, input_per_mtok, output_per_mtok, cached_per_mtok, cache_write_per_mtok,
                       audio_per_minute, valid_from, note
                FROM ai_model_price WHERE id = ?
                """, (rs, i) -> price(rs), id);
    }

    @Transactional
    public BigDecimal setRate(AiSettingsRequest req) {
        BigDecimal rate = req.usdUah().setScale(4, RoundingMode.HALF_UP);
        jdbc.update("UPDATE ai_settings SET usd_uah = ?, updated_at = now() WHERE id = 1", rate);
        return rate;
    }

    private List<AdminAiCalls.Group> groups(String key, Timestamp from, BigDecimal rate) {
        // `key` is one of two fixed expressions written in this class — never anything from a request.
        return jdbc.query("SELECT " + key + """
                 AS k, count(*) AS calls,
                       count(*) FILTER (WHERE status IN ('ERROR', 'TIMEOUT')) AS errors,
                       count(*) FILTER (WHERE cost_usd IS NULL AND status <> 'REFUSED_BY_BUDGET') AS unpriced,
                       coalesce(sum(input_tokens), 0) AS input, coalesce(sum(output_tokens), 0) AS output,
                       coalesce(sum(cached_tokens), 0) AS cached, coalesce(sum(audio_seconds), 0) AS audio,
                       coalesce(sum(cost_usd), 0) AS cost, coalesce(avg(duration_ms), 0) AS avg_ms
                FROM ai_call WHERE created_at >= ?
                GROUP BY 1 ORDER BY cost DESC, calls DESC
                """, (rs, i) -> new AdminAiCalls.Group(rs.getString("k"), rs.getLong("calls"), rs.getLong("errors"),
                rs.getLong("unpriced"), rs.getLong("input"), rs.getLong("output"), rs.getLong("cached"), rs.getBigDecimal("audio"),
                uah(rs.getBigDecimal("cost"), rate), Math.round(rs.getDouble("avg_ms"))), from);
    }

    /** One bar per Kyiv day, the empty days included, so a quiet day reads as zero instead of disappearing. */
    private List<AdminAiCalls.Day> daily(int period, Timestamp from, BigDecimal rate) {
        Map<LocalDate, AdminAiCalls.Day> byDay = new LinkedHashMap<>();
        LocalDate today = LocalDate.now(LocalizationConfig.ZONE);
        for (int i = period - 1; i >= 0; i--) {
            LocalDate d = today.minusDays(i);
            byDay.put(d, new AdminAiCalls.Day(d, 0, BigDecimal.ZERO.setScale(2)));
        }
        jdbc.query("""
                SELECT (created_at AT TIME ZONE ?)::date AS day, count(*) AS calls, coalesce(sum(cost_usd), 0) AS cost
                FROM ai_call WHERE created_at >= ?
                GROUP BY 1
                """, rs -> {
            LocalDate d = rs.getObject("day", LocalDate.class);
            if (byDay.containsKey(d)) {
                byDay.put(d, new AdminAiCalls.Day(d, rs.getLong("calls"), uah(rs.getBigDecimal("cost"), rate)));
            }
        }, LocalizationConfig.ZONE.getId(), from);
        return new ArrayList<>(byDay.values());
    }

    private BigDecimal rate() {
        return jdbc.queryForObject("SELECT usd_uah FROM ai_settings WHERE id = 1", BigDecimal.class);
    }

    private static BigDecimal uah(BigDecimal usd, BigDecimal rate) {
        return (usd == null ? BigDecimal.ZERO : usd).multiply(rate).setScale(2, RoundingMode.HALF_UP);
    }

    static int period(int days) {
        return PERIODS.contains(days) ? days : 30;
    }

    private static Timestamp from(int period) {
        return Timestamp.from(Instant.now().minus(period, ChronoUnit.DAYS));
    }

    private static AdminAiCalls.Price price(ResultSet rs) throws SQLException {
        return new AdminAiCalls.Price(rs.getObject("id", UUID.class), rs.getString("provider"), rs.getString("model"),
                rs.getBigDecimal("input_per_mtok"), rs.getBigDecimal("output_per_mtok"),
                rs.getBigDecimal("cached_per_mtok"), rs.getBigDecimal("cache_write_per_mtok"),
                rs.getBigDecimal("audio_per_minute"), rs.getTimestamp("valid_from").toInstant(), rs.getString("note"));
    }
}
