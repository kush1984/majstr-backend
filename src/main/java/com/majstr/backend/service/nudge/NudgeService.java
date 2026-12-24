package com.majstr.backend.service.nudge;

import com.majstr.backend.config.BackgroundErrors;
import com.majstr.backend.config.LocalizationConfig;
import com.majstr.backend.dto.NudgePrefsView;
import com.majstr.backend.dto.NudgeView;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.MasterNotifier;
import com.majstr.backend.service.nudge.NudgePolicy.Candidate;
import com.majstr.backend.service.nudge.NudgePolicy.Kind;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The master's nudges (iteration-assistant-4): reads what can be nudged, keeps per-thing state ({@code nudge_state}),
 * his switches ({@code nudge_pref}) and what happened ({@code nudge_event}), and pushes at most one client nudge a day.
 * Every rule is {@link NudgePolicy}'s; this class only reads and writes. Nothing here ever writes to the client.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NudgeService {

    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final MasterNotifier notifier;

    /** The window read from the data — a day wider than the policy's, which decides exactly. */
    private static final String WINDOW = "interval '" + (NudgePolicy.WINDOW_DAYS + 1) + " days'";
    /** An object nudges nothing once it is the sample, cancelled or completed. */
    private static final String LIVE_OBJECT =
            "p.sample = false AND p.status NOT IN ('CANCELLED', 'COMPLETED') AND p.completed_at IS NULL";

    // ---- the home screen -------------------------------------------------------------------------------------------

    /** The one nudge to show now, or empty; showing it is a reminder (once a day). */
    public Optional<NudgeView> current(UUID ownerId) {
        LocalDate today = today();
        Map<Kind, Boolean> enabled = enabled(ownerId);
        Map<String, State> states = states(ownerId);
        for (Row row : rows(ownerId)) {
            Candidate c = row.candidate();
            if (!enabled.get(c.kind())) continue;
            State s = states.getOrDefault(key(c.kind(), c.entityId()), State.NONE);
            if (s.muted() || (s.snoozedUntil() != null && s.snoozedUntil().isAfter(Instant.now()))) continue;
            int due = NudgePolicy.due(c.kind(), day(c.since()), today);
            boolean shownToday = today.equals(s.lastShownOn());
            if (!NudgePolicy.showNow(due, s.reminders(), shownToday)) continue;
            if (!shownToday) {
                deliver(ownerId, c, NudgePolicy.afterDelivery(due, s.reminders()), today, false);
                event(ownerId, c.kind(), c.entityId(), "SHOWN");
            }
            return Optional.of(view(c, row.hasLink(), today));
        }
        return Optional.empty();
    }

    /** «Завтра»: back tomorrow at 9:00 — today's showing does not use up a reminder. */
    public void snooze(UUID ownerId, Kind kind, UUID entityId) {
        requireOwned(ownerId, kind, entityId);
        LocalDate today = today();
        Instant tomorrow = today.plusDays(1).atTime(9, 0).atZone(LocalizationConfig.ZONE).toInstant();
        jdbc.update("""
                INSERT INTO nudge_state (id, owner_id, kind, entity_id, snoozed_until) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (owner_id, kind, entity_id) DO UPDATE SET
                    reminders = CASE WHEN nudge_state.last_shown_on = ? THEN greatest(nudge_state.reminders - 1, 0)
                                     ELSE nudge_state.reminders END,
                    last_shown_on = NULL, snoozed_until = EXCLUDED.snoozed_until, updated_at = now()
                """, UUID.randomUUID(), ownerId, kind.name(), entityId, Timestamp.from(tomorrow), Date.valueOf(today));
        event(ownerId, kind, entityId, "SNOOZED");
    }

    /** «Не нагадувати про цей …» — for good, until «Повернути». */
    public void mute(UUID ownerId, Kind kind, UUID entityId, boolean muted) {
        requireOwned(ownerId, kind, entityId);
        jdbc.update("""
                INSERT INTO nudge_state (id, owner_id, kind, entity_id, muted) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (owner_id, kind, entity_id) DO UPDATE SET muted = EXCLUDED.muted, updated_at = now()
                """, UUID.randomUUID(), ownerId, kind.name(), entityId, muted);
        event(ownerId, kind, entityId, muted ? "MUTED" : "UNMUTED");
    }

    /** What he did that the server cannot see (sent the client a reminder, opened the thing). */
    public void acted(UUID ownerId, Kind kind, UUID entityId, String action) {
        requireOwned(ownerId, kind, entityId);
        event(ownerId, kind, entityId, action);
        if ("REMIND_CLIENT".equals(action)) {
            // He reminded the client: the card is done for today (the next reminder, if any, comes on its own day).
            Instant tomorrow = today().plusDays(1).atTime(9, 0).atZone(LocalizationConfig.ZONE).toInstant();
            jdbc.update("UPDATE nudge_state SET snoozed_until = ?, updated_at = now() WHERE owner_id = ? AND kind = ? AND entity_id = ?",
                    Timestamp.from(tomorrow), ownerId, kind.name(), entityId);
        }
    }

    /** «Погоджено усно» from the CLIENT_SILENT card (the estimate is already checked his). */
    public void recordAgreed(UUID ownerId, UUID estimateId) {
        event(ownerId, Kind.CLIENT_SILENT, estimateId, "AGREED");
    }

    // ---- «Я → Підказки» ----------------------------------------------------------------------------------------------

    public NudgePrefsView prefs(UUID ownerId) {
        Map<Kind, Boolean> enabled = enabled(ownerId);
        List<NudgePrefsView.KindPref> kinds = new ArrayList<>();
        for (Kind k : Kind.values()) kinds.add(new NudgePrefsView.KindPref(k.name(), enabled.get(k)));
        List<NudgePrefsView.Muted> muted = jdbc.query("""
                SELECT s.kind, s.entity_id, p.id AS project_id, p.name AS project_name,
                       coalesce(e.name, a.title, a.number) AS name
                FROM nudge_state s
                LEFT JOIN estimates e ON e.id = s.entity_id AND s.kind IN ('ESTIMATE_NOT_SENT', 'CLIENT_SILENT')
                LEFT JOIN work_act a ON a.id = s.entity_id AND s.kind = 'ACT_NOT_SIGNED'
                JOIN projects p ON p.id = coalesce(e.project_id, a.project_id,
                                                   CASE WHEN s.kind = 'CLIENT_OWES' THEN s.entity_id END)
                WHERE s.owner_id = ? AND s.muted = true AND p.owner_id = ?
                ORDER BY s.updated_at DESC
                """, (rs, i) -> new NudgePrefsView.Muted(rs.getString("kind"), rs.getObject("entity_id", UUID.class),
                rs.getObject("project_id", UUID.class), rs.getString("project_name"), rs.getString("name")),
                ownerId, ownerId);
        return new NudgePrefsView(kinds, muted);
    }

    public NudgePrefsView setEnabled(UUID ownerId, Kind kind, boolean enabled) {
        jdbc.update("""
                INSERT INTO nudge_pref (owner_id, kind, enabled) VALUES (?, ?, ?)
                ON CONFLICT (owner_id, kind) DO UPDATE SET enabled = EXCLUDED.enabled
                """, ownerId, kind.name(), enabled);
        event(ownerId, kind, null, enabled ? "KIND_ON" : "KIND_OFF");
        return prefs(ownerId);
    }

    // ---- the morning push ---------------------------------------------------------------------------------------------

    /**
     * The 9:05 Kyiv run: for every master, the most urgent client nudge due today — at most one push a day, through
     * {@link MasterNotifier} (push + Telegram), with no client name and no sum. Each master is fail-soft on his own.
     */
    public int pushDue() {
        LocalDate today = today();
        Map<UUID, List<Row>> byOwner = new LinkedHashMap<>();
        for (Row row : rows(null)) {
            if (row.candidate().kind().clientFacing) {
                byOwner.computeIfAbsent(row.candidate().ownerId(), k -> new ArrayList<>()).add(row);
            }
        }
        int sent = 0;
        for (Map.Entry<UUID, List<Row>> e : byOwner.entrySet()) {
            try {
                if (pushOne(e.getKey(), e.getValue(), today)) sent++;
            } catch (RuntimeException ex) {
                BackgroundErrors.capture("nudge push", ex);
            }
        }
        log.info("Nudges: {} pushed to {} masters with something due", sent, byOwner.size());
        return sent;
    }

    private boolean pushOne(UUID ownerId, List<Row> rows, LocalDate today) {
        Integer pushedToday = jdbc.queryForObject("""
                SELECT count(*) FROM nudge_event WHERE owner_id = ? AND action = 'PUSHED'
                  AND (created_at AT TIME ZONE 'Europe/Kyiv')::date = ?
                """, Integer.class, ownerId, Date.valueOf(today));
        if (pushedToday != null && pushedToday > 0) return false;
        Map<Kind, Boolean> enabled = enabled(ownerId);
        Map<String, State> states = states(ownerId);
        for (Row row : rows) {
            Candidate c = row.candidate();
            if (!enabled.get(c.kind())) continue;
            State s = states.getOrDefault(key(c.kind(), c.entityId()), State.NONE);
            if (s.muted() || (s.snoozedUntil() != null && s.snoozedUntil().isAfter(Instant.now()))) continue;
            if (today.equals(s.lastShownOn())) continue; // today's reminder is already given
            int due = NudgePolicy.due(c.kind(), day(c.since()), today);
            if (due <= s.reminders()) continue;
            User master = users.findById(ownerId).orElse(null);
            if (master == null) return false;
            deliver(ownerId, c, NudgePolicy.afterDelivery(due, s.reminders()), today, true);
            event(ownerId, c.kind(), c.entityId(), "PUSHED");
            notifier.notify(master, notice(c, ChronoUnit.DAYS.between(day(c.since()), today)));
            return true;
        }
        return false;
    }

    /** The push and the bot's line: what happened and how long ago — never the client's name or a sum. */
    static MasterNotifier.Notice notice(Candidate c, long days) {
        String ago = days(days) + " тому";
        return switch (c.kind()) {
            case CLIENT_SILENT -> {
                String body = "Ціну надіслано " + ago + ", відповіді нема"
                        + (c.clientViewedAt() != null ? ", клієнт відкривав, але не підписав" : "")
                        + ". Готовий текст нагадування — в Majstr.";
                yield new MasterNotifier.Notice("Клієнт мовчить", body, "/dashboard",
                        "🔔 Клієнт мовчить: ціну надіслано " + ago + ". Нагадати — в Majstr.");
            }
            case ACT_NOT_SIGNED -> new MasterNotifier.Notice("Акт чекає підпису",
                    "Акт надіслано " + ago + ", клієнт ще не підтвердив. Готовий текст нагадування — в Majstr.", "/dashboard",
                    "🔔 Акт чекає підпису: надіслано " + ago + ". Нагадати — в Majstr.");
            case CLIENT_OWES -> new MasterNotifier.Notice("Оплата ще не надійшла",
                    "Роботу закрито " + ago + ", розрахунку ще нема. Готовий текст нагадування — в Majstr.", "/dashboard",
                    "🔔 Оплата ще не надійшла: роботу закрито " + ago + ". Нагадати — в Majstr.");
            case ESTIMATE_NOT_SENT -> throw new IllegalStateException("not pushed");
        };
    }

    /** «1 день», «2 дні», «5 днів». */
    static String days(long n) {
        long mod100 = n % 100;
        long mod10 = n % 10;
        String word = mod10 == 1 && mod100 != 11 ? "день"
                : mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14) ? "дні" : "днів";
        return n + " " + word;
    }

    // ---- reading ----------------------------------------------------------------------------------------------------

    private record Row(Candidate candidate, boolean hasLink) {}

    private record State(int reminders, LocalDate lastShownOn, Instant snoozedUntil, boolean muted) {
        static final State NONE = new State(0, null, null, false);
    }

    /** Everything that can be nudged now, his or (null) everyone's, in the home screen's order. */
    private List<Row> rows(UUID ownerId) {
        String owner = ownerId == null ? "" : " AND p.owner_id = '" + ownerId + "'";
        List<Row> out = new ArrayList<>();
        out.addAll(jdbc.query("""
                SELECT p.owner_id, e.id, p.id AS pid, p.name AS pname, e.name AS ename,
                       least(e.sent_at, e.text_sent_at) AS since, e.client_viewed_at, e.sent_at IS NOT NULL AS link
                FROM estimates e JOIN projects p ON p.id = e.project_id
                WHERE %s%s
                  AND ((e.status = 'SENT' AND e.sent_at IS NOT NULL) OR (e.status = 'DRAFT' AND e.text_sent_at IS NOT NULL))
                  AND least(e.sent_at, e.text_sent_at) >= now() - %s
                  AND NOT EXISTS (SELECT 1 FROM project_messages m
                                  WHERE m.project_id = p.id AND m.created_at > least(e.sent_at, e.text_sent_at))
                  -- Another version of the same deal was signed AFTER this one was sent (deep review A3, the owner's
                  -- correction): its parent, a duplicate of it, another duplicate of the same parent, or a consolidated
                  -- estimate it went into — the client answered, just not on this sheet. A version signed before this
                  -- one was sent does not silence it: this one waits for its own signature.
                  AND NOT EXISTS (SELECT 1 FROM estimates v
                                  WHERE v.id <> e.id AND v.status = 'SIGNED'
                                    AND v.signed_at >= least(e.sent_at, e.text_sent_at)
                                    AND (v.id = e.duplicated_from_id OR v.duplicated_from_id = e.id
                                         OR (e.duplicated_from_id IS NOT NULL AND v.duplicated_from_id = e.duplicated_from_id)
                                         OR v.id IN (SELECT c.consolidated_estimate_id FROM estimate_consolidation_sources c
                                                     WHERE c.source_estimate_id = e.id)))
                """.formatted(LIVE_OBJECT, owner, WINDOW), (rs, i) -> row(rs, Kind.CLIENT_SILENT)));
        out.addAll(jdbc.query("""
                SELECT p.owner_id, a.id, p.id AS pid, p.name AS pname, coalesce(a.title, a.number) AS ename,
                       a.sent_at AS since, NULL::timestamptz AS client_viewed_at, true AS link
                FROM work_act a JOIN projects p ON p.id = a.project_id
                WHERE %s%s AND a.status = 'SENT' AND a.sent_at >= now() - %s
                """.formatted(LIVE_OBJECT, owner, WINDOW), (rs, i) -> row(rs, Kind.ACT_NOT_SIGNED)));
        out.addAll(jdbc.query("""
                SELECT p.owner_id, p.id, p.id AS pid, p.name AS pname, NULL AS ename,
                       coalesce(p.completed_at, p.updated_at) AS since, NULL::timestamptz AS client_viewed_at, false AS link
                FROM projects p
                WHERE p.sample = false AND p.status = 'AWAITING_PAYMENT'%s
                  AND coalesce(p.completed_at, p.updated_at) >= now() - %s
                """.formatted(owner, WINDOW), (rs, i) -> row(rs, Kind.CLIENT_OWES)));
        out.addAll(jdbc.query("""
                SELECT p.owner_id, e.id, p.id AS pid, p.name AS pname, e.name AS ename,
                       e.updated_at AS since, NULL::timestamptz AS client_viewed_at, false AS link
                FROM estimates e JOIN projects p ON p.id = e.project_id
                WHERE %s%s AND e.status = 'DRAFT' AND e.kind <> 'ADDENDUM'
                  AND e.text_sent_at IS NULL AND e.sent_at IS NULL
                  AND e.updated_at <= now() - interval '24 hours' AND e.updated_at >= now() - %s
                  AND EXISTS (SELECT 1 FROM estimate_items i WHERE i.estimate_id = e.id AND i.line_total > 0)
                  AND NOT EXISTS (SELECT 1 FROM assistant_session s
                                  WHERE s.estimate_id = e.id AND s.step <> 'DONE' AND s.dismissed_at IS NULL)
                  -- A copy of it, or a consolidated estimate it went into, already went to the client — sent (by link
                  -- or as text) or signed: this draft was sent in another form.
                  AND NOT EXISTS (SELECT 1 FROM estimates v
                                  WHERE (v.duplicated_from_id = e.id
                                         OR v.id IN (SELECT c.consolidated_estimate_id FROM estimate_consolidation_sources c
                                                     WHERE c.source_estimate_id = e.id))
                                    AND (v.status IN ('SENT', 'SIGNED') OR v.text_sent_at IS NOT NULL))
                  -- He made the estimate's PDF after its last change (deep review A3): he sent it his own way.
                  -- pdf_render knows the object, not the estimate — an object's PDF made since counts.
                  AND NOT EXISTS (SELECT 1 FROM pdf_render r
                                  WHERE r.project_id = p.id AND r.document = 'ESTIMATE' AND r.reader = 'MASTER'
                                    AND r.created_at >= e.updated_at)
                """.formatted(LIVE_OBJECT, owner, WINDOW), (rs, i) -> row(rs, Kind.ESTIMATE_NOT_SENT)));
        out.sort((x, y) -> NudgePolicy.ORDER.compare(x.candidate(), y.candidate()));
        return out;
    }

    private static Row row(ResultSet rs, Kind kind) throws SQLException {
        Timestamp viewed = rs.getTimestamp("client_viewed_at");
        return new Row(new Candidate(rs.getObject("owner_id", UUID.class), kind, rs.getObject("id", UUID.class),
                rs.getObject("pid", UUID.class), rs.getString("pname"), rs.getString("ename"),
                rs.getTimestamp("since").toInstant(), viewed == null ? null : viewed.toInstant()),
                rs.getBoolean("link"));
    }

    private Map<Kind, Boolean> enabled(UUID ownerId) {
        Map<Kind, Boolean> out = new EnumMap<>(Kind.class);
        for (Kind k : Kind.values()) out.put(k, k.enabledByDefault);
        jdbc.query("SELECT kind, enabled FROM nudge_pref WHERE owner_id = ?", rs -> {
            Kind k = Kind.of(rs.getString("kind"));
            if (k != null) out.put(k, rs.getBoolean("enabled"));
        }, ownerId);
        return out;
    }

    private Map<String, State> states(UUID ownerId) {
        Map<String, State> out = new HashMap<>();
        jdbc.query("""
                SELECT kind, entity_id, reminders, last_shown_on, snoozed_until, muted FROM nudge_state WHERE owner_id = ?
                """, rs -> {
            Date shown = rs.getDate("last_shown_on");
            Timestamp snoozed = rs.getTimestamp("snoozed_until");
            out.put(rs.getString("kind") + "|" + rs.getObject("entity_id", UUID.class),
                    new State(rs.getInt("reminders"), shown == null ? null : shown.toLocalDate(),
                            snoozed == null ? null : snoozed.toInstant(), rs.getBoolean("muted")));
        }, ownerId);
        return out;
    }

    private void deliver(UUID ownerId, Candidate c, int reminders, LocalDate today, boolean pushed) {
        jdbc.update("""
                INSERT INTO nudge_state (id, owner_id, kind, entity_id, reminders, last_shown_on, pushed_on)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (owner_id, kind, entity_id) DO UPDATE SET reminders = EXCLUDED.reminders,
                    last_shown_on = EXCLUDED.last_shown_on, snoozed_until = NULL,
                    pushed_on = coalesce(EXCLUDED.pushed_on, nudge_state.pushed_on), updated_at = now()
                """, UUID.randomUUID(), ownerId, c.kind().name(), c.entityId(), Math.min(2, reminders),
                Date.valueOf(today), pushed ? Date.valueOf(today) : null);
    }

    private void event(UUID ownerId, Kind kind, UUID entityId, String action) {
        jdbc.update("INSERT INTO nudge_event (id, owner_id, kind, entity_id, action) VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID(), ownerId, kind.name(), entityId, action);
    }

    /** The thing is his — or 404, before anything is written (IDOR). */
    private void requireOwned(UUID ownerId, Kind kind, UUID entityId) {
        String sql = switch (kind) {
            case ESTIMATE_NOT_SENT, CLIENT_SILENT ->
                    "SELECT count(*) FROM estimates e JOIN projects p ON p.id = e.project_id WHERE e.id = ? AND p.owner_id = ?";
            case ACT_NOT_SIGNED ->
                    "SELECT count(*) FROM work_act a JOIN projects p ON p.id = a.project_id WHERE a.id = ? AND p.owner_id = ?";
            case CLIENT_OWES -> "SELECT count(*) FROM projects p WHERE p.id = ? AND p.owner_id = ?";
        };
        Integer n = jdbc.queryForObject(sql, Integer.class, entityId, ownerId);
        if (n == null || n == 0) throw new ResourceNotFoundException("Nothing to nudge about");
    }

    private static NudgeView view(Candidate c, boolean hasLink, LocalDate today) {
        return new NudgeView(c.kind().name(), c.entityId(), c.projectId(), c.projectName(), c.entityName(), c.since(),
                ChronoUnit.DAYS.between(day(c.since()), today), c.clientViewedAt(), hasLink);
    }

    private static String key(Kind kind, UUID entityId) {
        return kind.name() + "|" + entityId;
    }

    private static LocalDate today() {
        return LocalDate.now(LocalizationConfig.ZONE);
    }

    private static LocalDate day(Instant at) {
        return at.atZone(LocalizationConfig.ZONE).toLocalDate();
    }
}
