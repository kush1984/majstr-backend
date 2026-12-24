package com.majstr.backend.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The admin's «Помічник» block on «🤖 ШІ-виклики» (iteration-assistant-2b): the funnel started → priced → checked →
 * sent with the median time from the first word, what «Друге око» found and what became of it, and whether the FREE
 * teaser leads to PRO. Masters only ({@code role = USER}); read from the server's own rows, not analytics.
 */
@Service
@RequiredArgsConstructor
public class AdminAssistantService {

    private static final Set<Integer> PERIODS = Set.of(7, 30, 90);

    private final JdbcTemplate jdbc;

    public record Funnel(int days, long started, long priced, long checked, long sent, Long medianSeconds,
                         Map<String, Map<String, Long>> hints, long teaserClicks, long teaserMasters,
                         long paidAfterTeaser, long fromSketch, long sentFromSketch,
                         Map<String, Map<String, Long>> nudges, List<QualityWeek> quality, List<Pair> pairs) {}

    /**
     * One week of «Помічник»'s lines as sent (iteration-assistant-6): {@code lines} it made, {@code unchanged} of them
     * sent as made; the rest were corrected. Counters only.
     */
    public record QualityWeek(java.time.LocalDate week, long lines, long unchanged, long quantityChanged, long replaced,
                              long deleted, long added, long skipped) {}

    /** «Слова → позиція» taught by at least {@link #PAIR_MASTERS} masters — no names, only how many. */
    public record Pair(String words, String item, long masters) {}

    static final int PAIR_MASTERS = 2;

    @Transactional(readOnly = true)
    public Funnel funnel(int days) {
        int period = PERIODS.contains(days) ? days : 30;
        Timestamp from = Timestamp.from(Instant.now().minus(period, ChronoUnit.DAYS));
        Map<String, Object> f = jdbc.queryForMap("""
                SELECT count(*) AS started,
                       count(*) FILTER (WHERE s.priced_at IS NOT NULL) AS priced,
                       count(*) FILTER (WHERE s.step IN ('CHECK', 'SEND', 'DONE') AND s.priced_at IS NOT NULL) AS checked,
                       count(*) FILTER (WHERE s.sent_at IS NOT NULL) AS sent,
                       count(*) FILTER (WHERE s.source = 'SKETCH') AS sketch,
                       count(*) FILTER (WHERE s.source = 'SKETCH' AND s.sent_at IS NOT NULL) AS sketch_sent,
                       percentile_cont(0.5) WITHIN GROUP (ORDER BY extract(epoch FROM s.sent_at - s.started_at))
                           FILTER (WHERE s.sent_at IS NOT NULL) AS median
                FROM assistant_session s JOIN users u ON u.id = s.owner_id AND u.role = 'USER'
                WHERE s.started_at >= ? AND s.sample = false
                """, from);
        Map<String, Map<String, Long>> hints = new LinkedHashMap<>();
        for (String kind : List.of("FORGOT", "CHEAP", "MISMATCH")) hints.put(kind, new LinkedHashMap<>());
        jdbc.query("""
                SELECT h.kind, h.state, count(*) AS n
                FROM assistant_hint h JOIN users u ON u.id = h.owner_id AND u.role = 'USER'
                JOIN assistant_session s ON s.id = h.session_id AND s.sample = false
                WHERE h.created_at >= ?
                GROUP BY h.kind, h.state
                """, rs -> {
            hints.computeIfAbsent(rs.getString("kind"), k -> new LinkedHashMap<>()).put(rs.getString("state"), rs.getLong("n"));
        }, from);
        Map<String, Object> t = jdbc.queryForMap("""
                SELECT count(*) AS clicks, count(DISTINCT e.user_id) AS masters,
                       count(DISTINCT e.user_id) FILTER (WHERE EXISTS (
                           SELECT 1 FROM payments p WHERE p.user_id = e.user_id AND p.status = 'SUCCESS'
                             AND p.paid_at >= e.created_at AND p.paid_at < e.created_at + interval '7 days')) AS paid
                FROM upgrade_event e JOIN users u ON u.id = e.user_id AND u.role = 'USER'
                WHERE e.type = 'CLICK' AND e.trigger_source = 'SECOND_EYE' AND e.created_at >= ?
                """, from);
        // Nudges (iteration-assistant-4): by kind — shown, pushed, acted on, put off, switched off.
        Map<String, Map<String, Long>> nudges = new LinkedHashMap<>();
        for (String kind : List.of("CLIENT_SILENT", "ACT_NOT_SIGNED", "ESTIMATE_NOT_SENT", "CLIENT_OWES")) {
            nudges.put(kind, new LinkedHashMap<>());
        }
        jdbc.query("""
                SELECT n.kind, n.action, count(*) AS c
                FROM nudge_event n JOIN users u ON u.id = n.owner_id AND u.role = 'USER'
                WHERE n.created_at >= ?
                GROUP BY n.kind, n.action
                """, rs -> {
            nudges.computeIfAbsent(rs.getString("kind"), k -> new LinkedHashMap<>())
                    .put(rs.getString("action"), rs.getLong("c"));
        }, from);
        // The training sample never counts (2026-12-24): its runs keep no counters, and the funnel leaves them out.
        List<QualityWeek> quality = jdbc.query("""
                SELECT date_trunc('week', q.sent_at AT TIME ZONE 'Europe/Kyiv')::date AS week,
                       sum(q.unchanged + q.quantity_changed + q.replaced + q.deleted) AS lines, sum(q.unchanged) AS unchanged,
                       sum(q.quantity_changed) AS qty, sum(q.replaced) AS replaced, sum(q.deleted) AS deleted,
                       sum(q.added) AS added, sum(q.skipped) AS skipped
                FROM assistant_quality q JOIN users u ON u.id = q.owner_id AND u.role = 'USER'
                WHERE q.sent_at >= ?
                GROUP BY 1 ORDER BY 1 DESC
                """, (rs, i) -> new QualityWeek(rs.getObject("week", java.time.LocalDate.class), rs.getLong("lines"),
                rs.getLong("unchanged"), rs.getLong("qty"), rs.getLong("replaced"), rs.getLong("deleted"),
                rs.getLong("added"), rs.getLong("skipped")), from);
        List<Pair> pairs = jdbc.query("""
                SELECT s.spoken_normalized AS words, c.name AS item, count(DISTINCT s.owner_id) AS masters
                FROM catalog_item_synonym s
                JOIN catalog_items c ON c.id = s.catalog_item_id
                JOIN users u ON u.id = s.owner_id AND u.role = 'USER'
                GROUP BY s.spoken_normalized, c.name
                HAVING count(DISTINCT s.owner_id) >= ?
                ORDER BY masters DESC, words LIMIT 20
                """, (rs, i) -> new Pair(rs.getString("words"), rs.getString("item"), rs.getLong("masters")), PAIR_MASTERS);
        Object median = f.get("median");
        return new Funnel(period, num(f.get("started")), num(f.get("priced")), num(f.get("checked")), num(f.get("sent")),
                median == null ? null : Math.round(((Number) median).doubleValue()), hints, num(t.get("clicks")),
                num(t.get("masters")), num(t.get("paid")), num(f.get("sketch")), num(f.get("sketch_sent")), nudges,
                quality, pairs);
    }

    private static long num(Object v) {
        return v == null ? 0 : ((Number) v).longValue();
    }
}
