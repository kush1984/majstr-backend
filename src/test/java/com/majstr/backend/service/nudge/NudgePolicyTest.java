package com.majstr.backend.service.nudge;

import com.majstr.backend.service.MasterNotifier;
import com.majstr.backend.service.nudge.NudgePolicy.Candidate;
import com.majstr.backend.service.nudge.NudgePolicy.Kind;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The nudge rules (iteration-assistant-4): two reminders at most, one when both are due, the 14-day window, order. */
class NudgePolicyTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 23);

    @Test
    void clientSilent_dayTwoAndDayFive_thenSilence_andNothingPastTheWindow() {
        assertThat(NudgePolicy.due(Kind.CLIENT_SILENT, TODAY.minusDays(1), TODAY)).isZero();
        assertThat(NudgePolicy.due(Kind.CLIENT_SILENT, TODAY.minusDays(2), TODAY)).isEqualTo(1);
        assertThat(NudgePolicy.due(Kind.CLIENT_SILENT, TODAY.minusDays(4), TODAY)).isEqualTo(1);
        assertThat(NudgePolicy.due(Kind.CLIENT_SILENT, TODAY.minusDays(5), TODAY)).isEqualTo(2);
        assertThat(NudgePolicy.due(Kind.CLIENT_SILENT, TODAY.minusDays(14), TODAY)).isEqualTo(2);
        assertThat(NudgePolicy.due(Kind.CLIENT_SILENT, TODAY.minusDays(15), TODAY)).isZero();
        assertThat(NudgePolicy.due(Kind.ACT_NOT_SIGNED, TODAY.minusDays(2), TODAY)).isZero();
        assertThat(NudgePolicy.due(Kind.ACT_NOT_SIGNED, TODAY.minusDays(3), TODAY)).isEqualTo(1);
    }

    @Test
    void aReminderIsADay_bothDueAtOnceGiveOne_neverTwoInARow() {
        // Day 2: due 1, none given → show; delivered becomes 1.
        assertThat(NudgePolicy.showNow(1, 0, false)).isTrue();
        assertThat(NudgePolicy.afterDelivery(1, 0)).isEqualTo(1);
        // Day 3: still due 1, given 1 → nothing (unless already shown today).
        assertThat(NudgePolicy.showNow(1, 1, false)).isFalse();
        assertThat(NudgePolicy.showNow(1, 1, true)).isTrue();
        // First seen on day 6 (sent before the release): ONE reminder that counts for both.
        assertThat(NudgePolicy.showNow(2, 0, false)).isTrue();
        assertThat(NudgePolicy.afterDelivery(2, 0)).isEqualTo(2);
        assertThat(NudgePolicy.showNow(2, 2, false)).isFalse();
    }

    @Test
    void theClientFirst_thenTheOldest_andOnlyClientNudgesArePushed_owesOffByDefault() {
        Candidate draft = candidate(Kind.ESTIMATE_NOT_SENT, "2026-12-10T10:00:00Z");
        Candidate silentNew = candidate(Kind.CLIENT_SILENT, "2026-12-20T10:00:00Z");
        Candidate actOld = candidate(Kind.ACT_NOT_SIGNED, "2026-12-15T10:00:00Z");

        assertThat(NudgePolicy.ordered(List.of(draft, silentNew, actOld))).containsExactly(actOld, silentNew, draft);
        assertThat(Kind.ESTIMATE_NOT_SENT.clientFacing).isFalse();
        assertThat(Kind.CLIENT_OWES.enabledByDefault).isFalse();
    }

    @Test
    void thePushNamesNoClientAndNoSum_andSaysTheClientOpenedIt() {
        Candidate opened = new Candidate(UUID.randomUUID(), Kind.CLIENT_SILENT, UUID.randomUUID(), UUID.randomUUID(),
                "Іван Петренко, Садова 14", "Ванна", Instant.parse("2026-12-21T10:00:00Z"),
                Instant.parse("2026-12-22T18:00:00Z"));

        MasterNotifier.Notice n = NudgeService.notice(opened, 2);

        assertThat(n.title()).isEqualTo("Клієнт мовчить");
        assertThat(n.body()).contains("2 дні тому").contains("відкривав");
        assertThat(n.body() + n.telegram()).doesNotContain("Іван").doesNotContain("Садова").doesNotContain("₴");
        assertThat(NudgeService.days(1)).isEqualTo("1 день");
        assertThat(NudgeService.days(5)).isEqualTo("5 днів");
        assertThat(NudgeService.days(22)).isEqualTo("22 дні");
        assertThat(NudgeService.days(11)).isEqualTo("11 днів");
    }

    private static Candidate candidate(Kind kind, String since) {
        return new Candidate(UUID.randomUUID(), kind, UUID.randomUUID(), UUID.randomUUID(), "Обʼєкт", null,
                Instant.parse(since), null);
    }
}
