package com.majstr.backend.integration;

import com.majstr.backend.dto.EstimateCreateRequest;
import com.majstr.backend.dto.NudgePrefsView;
import com.majstr.backend.dto.NudgeView;
import com.majstr.backend.dto.ProjectRequest;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.service.EstimateAgreementService;
import com.majstr.backend.service.EstimateService;
import com.majstr.backend.service.MetricsService;
import com.majstr.backend.service.ProjectService;
import com.majstr.backend.service.nudge.NudgePolicy.Kind;
import com.majstr.backend.service.nudge.NudgeService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The master's nudges on a real database (iteration-assistant-4): «Клієнт мовчить» on day 2 and day 5 and then
 * silence, one reminder for a thing sent before the release, gone after a client message, never on the sample;
 * «Завтра», «Не нагадувати», a kind switched off; one push a day; «Погоджено усно» → SIGNED, offline, counted apart.
 */
class NudgeIntegrationTest extends IntegrationTestBase {

    @Autowired JdbcTemplate jdbc;
    @Autowired ProjectService projects;
    @Autowired EstimateService estimates;
    @Autowired NudgeService nudges;
    @Autowired EstimateAgreementService agreement;
    @Autowired MetricsService metrics;
    @Autowired com.majstr.backend.service.PublicEstimateService publicEstimates;

    @Test
    void clientSilent_dayTwo_thenNotDayThree_thenDayFive_thenSilence() {
        UUID master = master();
        UUID estimate = sentEstimate(master, "Садова 14", 2);

        NudgeView v = nudges.current(master).orElseThrow();
        assertThat(v.kind()).isEqualTo("CLIENT_SILENT");
        assertThat(v.entityId()).isEqualTo(estimate);
        assertThat(v.days()).isEqualTo(2);
        assertThat(v.hasLink()).isTrue();
        assertThat(nudges.current(master)).isPresent(); // the rest of that day
        assertThat(events(master, "SHOWN")).isEqualTo(1);

        // Day 3: its first reminder was given.
        nextDay(master, estimate, 3);
        assertThat(nudges.current(master)).isEmpty();
        // Day 5: the second.
        nextDay(master, estimate, 5);
        assertThat(nudges.current(master)).isPresent();
        // Day 6 on: silence.
        nextDay(master, estimate, 6);
        assertThat(nudges.current(master)).isEmpty();
    }

    @Test
    void sentBeforeTheRelease_getsOneReminder_notTwo_andNothingPastFourteenDays() {
        UUID master = master();
        sentEstimate(master, "Стара", 20);
        UUID estimate = sentEstimate(master, "Липова 3", 7);

        assertThat(nudges.current(master).orElseThrow().entityId()).isEqualTo(estimate);
        assertThat(jdbc.queryForObject("SELECT reminders FROM nudge_state WHERE entity_id = ?", Integer.class, estimate))
                .isEqualTo(2);
        nextDay(master, estimate, 8);
        assertThat(nudges.current(master)).isEmpty();
    }

    @Test
    void aClientMessageAfterTheSend_theSample_aCancelledObject_noNudge() {
        UUID master = master();
        UUID estimate = sentEstimate(master, "Відповів", 3);
        UUID project = jdbc.queryForObject("SELECT project_id FROM estimates WHERE id = ?", UUID.class, estimate);
        jdbc.update("""
                INSERT INTO project_messages (id, project_id, estimate_id, author_name, message, created_at, is_read, kind)
                VALUES (?, ?, ?, 'Клієнт', 'Дорого', now(), false, 'MESSAGE')
                """, UUID.randomUUID(), project, estimate);
        UUID sample = sentEstimate(master, "Приклад", 3);
        jdbc.update("UPDATE projects SET sample = true WHERE id = (SELECT project_id FROM estimates WHERE id = ?)", sample);
        UUID cancelled = sentEstimate(master, "Скасований", 3);
        jdbc.update("UPDATE projects SET status = 'CANCELLED' WHERE id = (SELECT project_id FROM estimates WHERE id = ?)",
                cancelled);

        assertThat(nudges.current(master)).isEmpty();
    }

    @Test
    void tomorrow_mute_kindOff_andTheRestStillWorks() {
        UUID master = master();
        UUID estimate = sentEstimate(master, "Садова 14", 2);
        nudges.current(master);

        nudges.snooze(master, Kind.CLIENT_SILENT, estimate);
        assertThat(nudges.current(master)).isEmpty();
        // Tomorrow 9:00 it is back and still counts as its first reminder.
        jdbc.update("UPDATE nudge_state SET snoozed_until = now() - interval '1 minute' WHERE entity_id = ?", estimate);
        jdbc.update("UPDATE estimates SET sent_at = now() - interval '3 days' WHERE id = ?", estimate);
        assertThat(nudges.current(master)).isPresent();

        nudges.mute(master, Kind.CLIENT_SILENT, estimate, true);
        assertThat(nudges.current(master)).isEmpty();
        NudgePrefsView prefs = nudges.prefs(master);
        assertThat(prefs.muted()).extracting(NudgePrefsView.Muted::entityId).containsExactly(estimate);
        assertThat(prefs.kinds()).filteredOn(k -> k.kind().equals("CLIENT_OWES"))
                .allMatch(k -> !k.enabled());

        UUID other = sentEstimate(master, "Липова 3", 2);
        assertThat(nudges.current(master).orElseThrow().entityId()).isEqualTo(other);
        nudges.setEnabled(master, Kind.CLIENT_SILENT, false);
        assertThat(nudges.current(master)).isEmpty();
    }

    @Test
    void readyButNotSent_isOnTheHomeScreen_afterTheClient_andNeverPushed() {
        UUID master = master();
        UUID draft = estimate(master, "Чернетка");
        jdbc.update("UPDATE estimates SET updated_at = now() - interval '2 days' WHERE id = ?", draft);
        UUID silent = sentEstimate(master, "Садова 14", 2);

        assertThat(nudges.current(master).orElseThrow().entityId()).isEqualTo(silent);
        nudges.mute(master, Kind.CLIENT_SILENT, silent, true);
        NudgeView v = nudges.current(master).orElseThrow();
        assertThat(v.kind()).isEqualTo("ESTIMATE_NOT_SENT");

        nudges.pushDue();
        assertThat(events(master, "PUSHED")).isZero();
    }

    @Test
    void onePushADay_aboutTheClient() {
        UUID master = master();
        sentEstimate(master, "Садова 14", 2);
        sentEstimate(master, "Липова 3", 2);

        nudges.pushDue();
        nudges.pushDue();

        assertThat(events(master, "PUSHED")).isEqualTo(1);
    }

    @Test
    void aForeignThing_isNotFound() {
        UUID mine = master();
        UUID other = master();
        UUID estimate = sentEstimate(mine, "Садова 14", 2);

        assertThatThrownBy(() -> nudges.snooze(other, Kind.CLIENT_SILENT, estimate))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> nudges.mute(other, Kind.CLIENT_SILENT, estimate, true))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM nudge_state WHERE entity_id = ?", Long.class, estimate))
                .isZero();
    }

    @Test
    void agreedOffline_isSigned_frozenAsOffline_countedApart_andTheNudgeIsGone() {
        UUID master = master();
        UUID estimate = sentEstimate(master, "Садова 14", 2);
        long onlineBefore = metrics.activationFunnel().withSigned();
        long offlineBefore = metrics.activationFunnel().agreedOffline();

        var signed = agreement.agreeOffline(estimate, master);

        assertThat(signed.status().name()).isEqualTo("SIGNED");
        assertThat(jdbc.queryForObject("SELECT agreed_offline FROM estimates WHERE id = ?", Boolean.class, estimate))
                .isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT d.snapshot::text LIKE '%"offline":true%' FROM signed_document d
                JOIN estimates e ON e.signed_document_id = d.id WHERE e.id = ?
                """, Boolean.class, estimate)).isTrue();
        assertThat(metrics.activationFunnel().withSigned()).isEqualTo(onlineBefore);
        assertThat(metrics.activationFunnel().agreedOffline()).isEqualTo(offlineBefore + 1);
        assertThat(events(master, "AGREED")).isEqualTo(1);
        assertThat(nudges.current(master)).isEmpty();
        assertThatThrownBy(() -> agreement.agreeOffline(estimate, master)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> agreement.agreeOffline(estimate, master()))
                .isInstanceOfAny(ResourceNotFoundException.class, org.springframework.security.access.AccessDeniedException.class);
    }

    @Test
    void theClientOpeningTheLink_isStamped_andTheSignedPageSaysAgreedByWord() {
        UUID master = master();
        UUID estimate = sentEstimate(master, "Садова 14", 2);
        String token = "tok-" + UUID.randomUUID();
        jdbc.update("INSERT INTO estimate_share_links (id, estimate_id, token, created_at, revoked) VALUES (?, ?, ?, now(), false)",
                UUID.randomUUID(), estimate, token);

        publicEstimates.view(token);

        // Stamped on its own pool after the page (deep review A2): wait for it.
        long until = System.currentTimeMillis() + 5_000;
        while (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT client_viewed_at IS NOT NULL FROM estimates WHERE id = ?",
                Boolean.class, estimate)) && System.currentTimeMillis() < until) {
            Thread.onSpinWait();
        }
        assertThat(jdbc.queryForObject("SELECT client_viewed_at IS NOT NULL FROM estimates WHERE id = ?", Boolean.class,
                estimate)).isTrue();
        assertThat(nudges.current(master).orElseThrow().clientViewedAt()).isNotNull();

        agreement.agreeOffline(estimate, master);
        var page = publicEstimates.view(token);
        assertThat(page.signature().agreedOffline()).isTrue();
        assertThat(com.majstr.backend.service.EstimatePdfService.agreedOfflineLine(java.time.Instant.parse("2026-12-23T10:00:00Z")))
                .isEqualTo("Погоджено усно (позначив майстер, 23.12.2026)");
    }

    /** Deep review A3: the client signed another version of the same deal — this one is not «silent». */
    @Test
    void clientSilent_isNotShown_whenAnotherVersionOfTheDealIsSigned() {
        UUID master = master();
        UUID parent = sentEstimate(master, "Садова 14", 2);
        UUID project = jdbc.queryForObject("SELECT project_id FROM estimates WHERE id = ?", UUID.class, parent);
        UUID copy = estimates.createForProject(project, new EstimateCreateRequest(null, null, null), master).id();
        jdbc.update("UPDATE estimates SET status = 'SENT', sent_at = now() - interval '2 days', duplicated_from_id = ? WHERE id = ?",
                parent, copy);
        UUID sibling = estimates.createForProject(project, new EstimateCreateRequest(null, null, null), master).id();
        jdbc.update("UPDATE estimates SET status = 'SIGNED', signed_at = now(), duplicated_from_id = ? WHERE id = ?",
                parent, sibling);

        // the parent: its duplicate is signed; the copy: its sibling (the same parent's other duplicate) is signed
        assertThat(nudges.current(master)).isEmpty();

        jdbc.update("UPDATE estimates SET status = 'SENT', signed_at = NULL WHERE id = ?", sibling);
        jdbc.update("UPDATE estimates SET status = 'SIGNED', signed_at = now() WHERE id = ?", parent);
        // the copy: its parent is signed; the sibling is SENT with sent_at NULL — not a candidate
        assertThat(nudges.current(master)).isEmpty();
    }

    /**
     * Owner's correction to A3: another version silences the reminder only if it was signed AFTER this one was sent —
     * a signed original must not silence a new copy that waits for its own signature.
     */
    @Test
    void clientSilent_aVersionSignedBeforeThisOneWasSent_doesNotSilenceIt() {
        UUID master = master();
        UUID original = estimate(master, "Садова 14");
        jdbc.update("UPDATE estimates SET status = 'SIGNED', signed_at = now() - interval '10 days' WHERE id = ?", original);
        UUID project = jdbc.queryForObject("SELECT project_id FROM estimates WHERE id = ?", UUID.class, original);
        UUID copy = estimates.createForProject(project, new EstimateCreateRequest(null, null, null), master).id();
        jdbc.update("UPDATE estimates SET status = 'SENT', sent_at = now() - interval '2 days', duplicated_from_id = ? WHERE id = ?",
                original, copy);
        estimates.appendItems(copy, List.of(new EstimateService.ImportEstimateData.ImportItem(ItemType.WORK,
                "Укладання плитки 300х600", null, Unit.M2, new BigDecimal("12"), new BigDecimal("950"))), master);

        assertThat(nudges.current(master).orElseThrow().entityId()).as("the copy waits for its own signature").isEqualTo(copy);
    }

    /** CLIENT_SILENT: not when a consolidated estimate it went into is signed. */
    @Test
    void clientSilent_isNotShown_whenTheConsolidatedEstimateItWentIntoIsSigned() {
        UUID master = master();
        UUID part = sentEstimate(master, "Садова 14", 2);
        UUID project = jdbc.queryForObject("SELECT project_id FROM estimates WHERE id = ?", UUID.class, part);
        UUID whole = estimates.createForProject(project, new EstimateCreateRequest(null, null, null), master).id();
        jdbc.update("INSERT INTO estimate_consolidation_sources (consolidated_estimate_id, source_estimate_id) VALUES (?, ?)",
                whole, part);
        assertThat(nudges.current(master).orElseThrow().entityId()).isEqualTo(part);

        jdbc.update("UPDATE estimates SET status = 'SIGNED', signed_at = now() WHERE id = ?", whole);
        assertThat(nudges.current(master)).isEmpty();
    }

    /** ESTIMATE_NOT_SENT: not when a copy of it, or a consolidated estimate it went into, was sent or signed. */
    @Test
    void readyButNotSent_isNotShown_whenACopyOrTheConsolidatedOneWentToTheClient() {
        UUID master = master();
        UUID draft = estimate(master, "Чернетка");
        jdbc.update("UPDATE estimates SET updated_at = now() - interval '2 days' WHERE id = ?", draft);
        UUID project = jdbc.queryForObject("SELECT project_id FROM estimates WHERE id = ?", UUID.class, draft);
        assertThat(nudges.current(master).orElseThrow().kind()).isEqualTo("ESTIMATE_NOT_SENT");

        // a copy sent as text
        UUID copy = estimates.createForProject(project, new EstimateCreateRequest(null, null, null), master).id();
        jdbc.update("UPDATE estimates SET duplicated_from_id = ?, text_sent_at = now() WHERE id = ?", draft, copy);
        assertThat(nudges.current(master).filter(n -> n.entityId().equals(draft))).isEmpty();

        // a copy signed
        jdbc.update("UPDATE estimates SET text_sent_at = NULL, status = 'SIGNED', signed_at = now() WHERE id = ?", copy);
        assertThat(nudges.current(master).filter(n -> n.entityId().equals(draft))).isEmpty();

        // no copy; a consolidated one with it, sent by link
        jdbc.update("DELETE FROM estimates WHERE id = ?", copy);
        assertThat(nudges.current(master).orElseThrow().entityId()).isEqualTo(draft);
        UUID whole = estimates.createForProject(project, new EstimateCreateRequest(null, null, null), master).id();
        jdbc.update("INSERT INTO estimate_consolidation_sources (consolidated_estimate_id, source_estimate_id) VALUES (?, ?)",
                whole, draft);
        jdbc.update("UPDATE estimates SET status = 'SENT', sent_at = now() - interval '20 days' WHERE id = ?", whole);
        assertThat(nudges.current(master).filter(n -> n.entityId().equals(draft))).isEmpty();
    }

    /** Deep review C4: «Він погодився» on an estimate with no position is refused — nothing was agreed. */
    @Test
    void agreedOffline_onAnEstimateWithNoPosition_isRefused_aPositionAtZeroIsAgreed() {
        UUID master = master();
        UUID project = projects.create(new ProjectRequest("Порожній", null, null, null), master).id();
        UUID empty = estimates.createForProject(project, new EstimateCreateRequest(null, null, null), master).id();
        jdbc.update("UPDATE estimates SET status = 'SENT', sent_at = now() WHERE id = ?", empty);

        assertThatThrownBy(() -> agreement.agreeOffline(empty, master))
                .isInstanceOfSatisfying(com.majstr.backend.exception.WorkActConflictException.class,
                        e -> assertThat(e.getCode()).isEqualTo("ESTIMATE_EMPTY"));
        assertThat(jdbc.queryForObject("SELECT status FROM estimates WHERE id = ?", String.class, empty)).isEqualTo("SENT");

        // a position at 0 ₴ is a position (owner, 2026-12-24)
        estimates.appendItems(empty, List.of(new EstimateService.ImportEstimateData.ImportItem(ItemType.WORK,
                "За домовленістю", null, Unit.M2, new BigDecimal("1"), BigDecimal.ZERO)), master);
        agreement.agreeOffline(empty, master);
        assertThat(jdbc.queryForObject("SELECT status FROM estimates WHERE id = ?", String.class, empty)).isEqualTo("SIGNED");
    }

    /** Deep review A3: «готовий, але не надісланий» — not when he made the PDF after the last change (he sent it). */
    @Test
    void readyButNotSent_isNotShown_whenHeMadeThePdfAfterTheLastChange() {
        UUID master = master();
        UUID draft = estimate(master, "Чернетка");
        jdbc.update("UPDATE estimates SET updated_at = now() - interval '2 days' WHERE id = ?", draft);
        UUID project = jdbc.queryForObject("SELECT project_id FROM estimates WHERE id = ?", UUID.class, draft);
        jdbc.update("""
                INSERT INTO pdf_render (id, owner_id, project_id, document, reader, created_at)
                VALUES (gen_random_uuid(), ?, ?, 'ESTIMATE', 'MASTER', now() - interval '1 day')
                """, master, project);

        assertThat(nudges.current(master)).isEmpty();

        // a PDF made BEFORE the last change does not count
        jdbc.update("UPDATE pdf_render SET created_at = now() - interval '3 days' WHERE project_id = ?", project);
        assertThat(nudges.current(master).orElseThrow().kind()).isEqualTo("ESTIMATE_NOT_SENT");
    }

    // ---- fixture ---------------------------------------------------------------------------------------------------

    private UUID sentEstimate(UUID master, String object, int daysAgo) {
        UUID id = estimate(master, object);
        jdbc.update("UPDATE estimates SET status = 'SENT', sent_at = now() - make_interval(days => ?) WHERE id = ?",
                daysAgo, id);
        return id;
    }

    private UUID estimate(UUID master, String object) {
        UUID project = projects.create(new ProjectRequest(object, null, null, null), master).id();
        UUID id = estimates.createForProject(project, new EstimateCreateRequest(null, null, null), master).id();
        estimates.appendItems(id, List.of(new EstimateService.ImportEstimateData.ImportItem(ItemType.WORK,
                "Укладання плитки 300х600", null, Unit.M2, new BigDecimal("10"), new BigDecimal("950"))), master);
        return id;
    }

    /** Moves the thing to «day N» and yesterday's showing to yesterday. */
    private void nextDay(UUID master, UUID estimate, int day) {
        jdbc.update("UPDATE estimates SET sent_at = now() - make_interval(days => ?) WHERE id = ?", day, estimate);
        jdbc.update("UPDATE nudge_state SET last_shown_on = last_shown_on - 1 WHERE owner_id = ?", master);
    }

    private long events(UUID master, String action) {
        return Optional.ofNullable(jdbc.queryForObject(
                "SELECT count(*) FROM nudge_event WHERE owner_id = ? AND action = ?", Long.class, master, action)).orElse(0L);
    }

    private UUID master() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, email, email_canonical, password_hash, full_name, referral_code, email_verified,
                                   plan, role, created_at, updated_at, lifetime_project_count, plan_expires_at)
                VALUES (?, ?, ?, 'x', 'Андрій', ?, true, 'PRO', 'USER', now(), now(), 0, NULL)
                """, id, id + "@t.ua", id + "@t.ua", id.toString().substring(0, 10));
        return id;
    }
}
