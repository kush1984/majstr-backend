package com.majstr.backend.service.nudge;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;

/**
 * Every rule of the master's nudges in one place (iteration-assistant-4, owner 2026-12-22/23) — what counts as due,
 * how often, in what order. Pure: {@link NudgeService} reads the candidates and keeps the state.
 *
 * <ul>
 *   <li>At most TWO reminders per thing (CLIENT_SILENT on day 2 and 5, …); a reminder is a DAY it was shown on the
 *   home screen or pushed. A thing first seen when both are due (sent before the release, or he did not open the app
 *   between the two days) gets ONE, never both in a row.</li>
 *   <li>Only things from the last {@link #WINDOW_DAYS} days.</li>
 *   <li>One nudge at a time on the home screen: about the client first, then the oldest.</li>
 *   <li>Push and Telegram only about the client, at most one a day, from the 9:05 Kyiv run.</li>
 * </ul>
 */
public final class NudgePolicy {

    private NudgePolicy() {}

    /** Nothing older than this is nudged — a months-old estimate is not «silent», it is history. */
    public static final int WINDOW_DAYS = 14;

    public enum Kind {
        /** Ready, never sent (no link, no text) — 24 h after the last edit. Home screen only. */
        ESTIMATE_NOT_SENT(false, true, 1, 3),
        /** Sent (link or text) 2+ days ago, no signature, no reply. */
        CLIENT_SILENT(true, true, 2, 5),
        /** An act sent 3+ days ago, not signed. */
        ACT_NOT_SIGNED(true, true, 3, 6),
        /** Work closed, money owed — off unless he switches it on. */
        CLIENT_OWES(true, false, 3, 7);

        /** About the client: may be pushed. */
        public final boolean clientFacing;
        /** On when he has not chosen. */
        public final boolean enabledByDefault;
        final int firstDay;
        final int secondDay;

        Kind(boolean clientFacing, boolean enabledByDefault, int firstDay, int secondDay) {
            this.clientFacing = clientFacing;
            this.enabledByDefault = enabledByDefault;
            this.firstDay = firstDay;
            this.secondDay = secondDay;
        }

        public static Kind of(String name) {
            for (Kind k : values()) if (k.name().equals(name)) return k;
            return null;
        }
    }

    /** How many reminders the thing should have had by now: 0, 1 or 2. */
    public static int due(Kind kind, LocalDate since, LocalDate today) {
        long days = ChronoUnit.DAYS.between(since, today);
        if (days > WINDOW_DAYS) return 0;
        if (days >= kind.secondDay) return 2;
        if (days >= kind.firstDay) return 1;
        return 0;
    }

    /**
     * Whether a reminder is to be given now. {@code delivered} = reminders already given; {@code shownToday} = today's
     * reminder was already given (the card stays on the home screen for the rest of that day).
     */
    public static boolean showNow(int due, int delivered, boolean shownToday) {
        return shownToday || due > delivered;
    }

    /**
     * What giving a reminder now leaves as «delivered»: the due count itself, so a thing that missed its first day gets
     * one reminder for both, never two in a row.
     */
    public static int afterDelivery(int due, int delivered) {
        return Math.max(due, delivered);
    }

    /** A thing that can be nudged, as read from the data. */
    public record Candidate(java.util.UUID ownerId, Kind kind, java.util.UUID entityId, java.util.UUID projectId,
                            String projectName,
                            String entityName, java.time.Instant since, java.time.Instant clientViewedAt) {}

    /** The home screen's order: about the client before his own drafts, then the oldest first. */
    public static final Comparator<Candidate> ORDER = Comparator
            .comparing((Candidate c) -> !c.kind().clientFacing)
            .thenComparing(Candidate::since);

    public static List<Candidate> ordered(List<Candidate> candidates) {
        return candidates.stream().sorted(ORDER).toList();
    }
}
