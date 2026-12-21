package com.majstr.backend.service;

import com.majstr.backend.dto.WarmMaster;
import com.majstr.backend.dto.WarmMastersResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * «Впирались у ліміт — напиши їм» and the PRO button → invoice → paid funnel for the admin.
 * Two queries over {@code upgrade_event} + {@code payments}, {@code role = USER} only; nothing here
 * leaves the admin API (no PostHog, no GTM).
 */
@Service
@RequiredArgsConstructor
public class WarmMastersService {

    /** Buttons that only show when a FREE limit stopped him. {@code PROFILE_OBJECT} is not one: the profile
     *  offers the one-off object to every FREE master, at the cap or not. */
    static final Set<String> LIMIT_TRIGGERS =
            Set.of("OBJECT_LIMIT", "ESTIMATE_LIMIT", "READ_ONLY_OBJECT", "PHOTO_LIMIT", "OFFLINE_LIMIT");
    /** Any PRO button this many times makes him warm even without a limit. */
    static final int MANY_CLICKS = 3;
    /** A payment is credited to the last click this long before its invoice. */
    static final String ATTRIBUTION_WINDOW = "2 hours";
    static final String NO_CLICK = "NONE";
    static final int LIST_LIMIT = 500;

    private final JdbcTemplate jdbc;

    @Transactional(readOnly = true)
    public WarmMastersResponse report() {
        return new WarmMastersResponse(funnel(), masters());
    }

    private List<WarmMastersResponse.FunnelRow> funnel() {
        return jdbc.query("""
                WITH clicks AS (
                    SELECT e.user_id, COALESCE(e.trigger_source, 'OTHER') AS trig, e.created_at
                    FROM upgrade_event e JOIN users u ON u.id = e.user_id
                    WHERE e.type = 'CLICK' AND u.role = 'USER'
                ), pay AS (
                    SELECT p.user_id, p.status,
                           COALESCE((SELECT c.trig FROM clicks c
                                     WHERE c.user_id = p.user_id
                                       AND c.created_at <= p.created_at
                                       AND c.created_at > p.created_at - CAST(? AS interval)
                                     ORDER BY c.created_at DESC LIMIT 1), ?) AS trig
                    FROM payments p JOIN users u ON u.id = p.user_id
                    WHERE p.kind IN ('CHECKOUT', 'OBJECT') AND u.role = 'USER'
                ), clicked AS (
                    SELECT c.trig, COUNT(*) AS clicks, COUNT(DISTINCT c.user_id) AS masters,
                           COUNT(DISTINCT c.user_id) FILTER (WHERE NOT u.email_verified) AS unverified
                    FROM clicks c JOIN users u ON u.id = c.user_id
                    GROUP BY c.trig
                ), opened AS (
                    SELECT trig, COUNT(DISTINCT user_id) AS opened,
                           COUNT(DISTINCT user_id) FILTER (WHERE status = 'SUCCESS') AS paid
                    FROM pay GROUP BY trig
                )
                SELECT COALESCE(c.trig, o.trig) AS trig, COALESCE(c.clicks, 0) AS clicks,
                       COALESCE(c.masters, 0) AS masters, COALESCE(c.unverified, 0) AS unverified,
                       COALESCE(o.opened, 0) AS opened, COALESCE(o.paid, 0) AS paid
                FROM clicked c FULL JOIN opened o ON o.trig = c.trig
                ORDER BY clicks DESC, trig
                """, (rs, i) -> new WarmMastersResponse.FunnelRow(rs.getString("trig"), rs.getLong("clicks"),
                rs.getLong("masters"), rs.getLong("unverified"), rs.getLong("opened"), rs.getLong("paid")),
                ATTRIBUTION_WINDOW, NO_CLICK);
    }

    /** Never paid first, then the most recently seen: the top of the list is who to write to today. */
    private List<WarmMaster> masters() {
        String limitList = LIMIT_TRIGGERS.stream().sorted().map(t -> "'" + t + "'").collect(Collectors.joining(", "));
        return jdbc.query("""
                WITH ev AS (
                    SELECT e.user_id, COALESCE(e.trigger_source, 'OTHER') AS trig, COUNT(*) AS n
                    FROM upgrade_event e JOIN users u ON u.id = e.user_id
                    WHERE e.type = 'CLICK' AND u.role = 'USER'
                    GROUP BY e.user_id, COALESCE(e.trigger_source, 'OTHER')
                ), per AS (
                    SELECT user_id, SUM(n) AS total,
                           COALESCE(SUM(n) FILTER (WHERE trig IN (%s)), 0) AS limit_clicks,
                           STRING_AGG(REPLACE(trig, ',', ' ') || ':' || n, ',' ORDER BY n DESC, trig) AS by_trigger
                    FROM ev GROUP BY user_id
                ), warm AS (
                    SELECT u.id, u.full_name, u.email, u.phone, u.plan, u.referral_source, u.last_active_at,
                           per.total, per.limit_clicks, per.by_trigger,
                           EXISTS (SELECT 1 FROM payments pm WHERE pm.user_id = u.id AND pm.status = 'SUCCESS')
                               AS ever_paid
                    FROM per JOIN users u ON u.id = per.user_id
                    WHERE per.limit_clicks > 0 OR per.total >= ?
                )
                SELECT w.*,
                       (SELECT COUNT(*) FROM projects p WHERE p.owner_id = w.id AND NOT p.sample) AS objects,
                       (SELECT COUNT(*) FROM estimates es JOIN projects p ON p.id = es.project_id
                        WHERE p.owner_id = w.id AND NOT p.sample AND es.kind <> 'ADDENDUM') AS estimates,
                       (SELECT COUNT(*) FROM estimates es JOIN projects p ON p.id = es.project_id
                        WHERE p.owner_id = w.id AND NOT p.sample AND es.kind <> 'ADDENDUM'
                          AND es.status = 'SIGNED') AS signed
                FROM warm w
                ORDER BY w.ever_paid, w.last_active_at DESC NULLS LAST, w.email
                LIMIT ?
                """.formatted(limitList), WarmMastersService::master, MANY_CLICKS, LIST_LIMIT);
    }

    private static WarmMaster master(ResultSet rs, int i) throws SQLException {
        Timestamp lastActive = rs.getTimestamp("last_active_at");
        return new WarmMaster(
                rs.getObject("id", UUID.class),
                rs.getString("full_name"),
                rs.getString("email"),
                rs.getString("phone"),
                rs.getString("plan"),
                rs.getString("referral_source"),
                rs.getLong("objects"),
                rs.getLong("estimates"),
                rs.getLong("signed"),
                rs.getLong("limit_clicks"),
                rs.getLong("total"),
                byTrigger(rs.getString("by_trigger")),
                lastActive != null ? lastActive.toInstant() : null,
                rs.getBoolean("ever_paid"));
    }

    /** {@code "OBJECT_LIMIT:5,PROFILE:2"} → an ordered map; the SQL already sorted it. A trigger is the
     *  client's free text ({@code /api/upgrade/click}), so the SQL blanks any comma in it. */
    static Map<String, Long> byTrigger(String packed) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (packed == null || packed.isBlank()) return out;
        for (String part : packed.split(",")) {
            int colon = part.lastIndexOf(':');
            out.put(part.substring(0, colon), Long.parseLong(part.substring(colon + 1)));
        }
        return out;
    }
}
