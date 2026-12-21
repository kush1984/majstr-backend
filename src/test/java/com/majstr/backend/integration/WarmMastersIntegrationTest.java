package com.majstr.backend.integration;

import com.majstr.backend.dto.WarmMaster;
import com.majstr.backend.dto.WarmMastersResponse;
import com.majstr.backend.security.JwtService;
import com.majstr.backend.service.WarmMastersService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * «Впирались у ліміт — напиши їм» against real Postgres and the real security chain: who is warm, the
 * order the owner reads it in, the bot's number never in it, the funnel's 2-hour credit, and ADMIN only.
 *
 * <p>The database is shared across the run, so assertions are about the masters made HERE; the funnel
 * test uses a trigger name of its own.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WarmMastersIntegrationTest extends IntegrationTestBase {

    private static final String BOT_PHONE = "+380671112233";

    @Autowired JdbcTemplate jdbc;
    @Autowired Environment env;
    @Autowired JwtService jwtService;
    @Autowired WarmMastersService service;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void aLimitTapOrThreeTapsMakeHimWarm_neverPaidAndRecentFirst() {
        UUID recentNeverPaid = master("USER", true, 1);
        click(recentNeverPaid, "OBJECT_LIMIT", 0);
        click(recentNeverPaid, "OBJECT_LIMIT", 0);
        click(recentNeverPaid, "PROFILE", 0);
        UUID oldNeverPaid = master("USER", true, 30);
        click(oldNeverPaid, "READ_ONLY_OBJECT", 0);
        UUID paid = master("USER", true, 0);
        for (int i = 0; i < 3; i++) click(paid, "PROFILE", 0);
        payment(paid, "SUCCESS", 0);
        UUID twoTaps = master("USER", true, 1);
        click(twoTaps, "PROFILE", 0);
        click(twoTaps, "OBJECT_PROFIT", 0);
        // The profile's «Купити обʼєкт разово» shows to every FREE master: not a limit.
        UUID profileObject = master("USER", true, 1);
        click(profileObject, "PROFILE_OBJECT", 0);
        UUID admin = master("ADMIN", true, 0);
        click(admin, "OBJECT_LIMIT", 0);

        List<WarmMaster> rows = service.report().masters();
        List<UUID> ids = rows.stream().map(WarmMaster::userId).toList();

        assertThat(ids).contains(recentNeverPaid, oldNeverPaid, paid)
                .doesNotContain(twoTaps, profileObject, admin);
        assertThat(ids.indexOf(recentNeverPaid)).isLessThan(ids.indexOf(oldNeverPaid));
        assertThat(ids.indexOf(oldNeverPaid)).isLessThan(ids.indexOf(paid));

        WarmMaster r = rows.get(ids.indexOf(recentNeverPaid));
        assertThat(r.limitClicks()).isEqualTo(2);
        assertThat(r.totalClicks()).isEqualTo(3);
        assertThat(r.clicksByTrigger()).containsExactly(Map.entry("OBJECT_LIMIT", 2L), Map.entry("PROFILE", 1L));
        assertThat(r.phone()).isEqualTo("+380501234567");
        assertThat(r.everPaid()).isFalse();
        assertThat(rows.get(ids.indexOf(paid)).everPaid()).isTrue();
    }

    @Test
    void aPaymentIsCreditedToTheLastClickWithinTwoHours() {
        String trigger = "IT_" + UUID.randomUUID().toString().substring(0, 8);
        UUID paidAfterTap = master("USER", true, 0);
        click(paidAfterTap, trigger, 30);
        payment(paidAfterTap, "SUCCESS", 20);
        UUID abandoned = master("USER", true, 0);
        click(abandoned, trigger, 30);
        payment(abandoned, "EXPIRED", 25);
        UUID tooLate = master("USER", true, 0);
        click(tooLate, trigger, 300);
        payment(tooLate, "SUCCESS", 60);
        UUID unverified = master("USER", false, 0);
        click(unverified, trigger, 10);

        WarmMastersResponse.FunnelRow row = service.report().funnel().stream()
                .filter(f -> f.trigger().equals(trigger)).findFirst().orElseThrow();

        assertThat(row.clicks()).isEqualTo(4);
        assertThat(row.masters()).isEqualTo(4);
        assertThat(row.unverifiedNow()).isEqualTo(1);
        assertThat(row.openedInvoice()).isEqualTo(2);
        assertThat(row.paid()).isEqualTo(1);
    }

    @Test
    void onlyAnAdminReadsIt_andTheBotsNumberIsNeverInIt() throws Exception {
        UUID warm = master("USER", true, 0);
        click(warm, "ESTIMATE_LIMIT", 0);
        UUID user = master("USER", true, 0);
        UUID admin = master("ADMIN", true, 0);

        assertThat(get(null).statusCode()).isEqualTo(401);
        assertThat(get(bearer(user)).statusCode()).isEqualTo(403);

        HttpResponse<String> ok = get(bearer(admin));
        assertThat(ok.statusCode()).isEqualTo(200);
        assertThat(ok.body()).contains(warm.toString()).contains("+380501234567")
                .doesNotContain(BOT_PHONE).doesNotContain("contactPhone");
    }

    private UUID master(String role, boolean verified, int lastActiveDaysAgo) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        Timestamp lastActive = Timestamp.from(Instant.now().minus(Duration.ofDays(lastActiveDaysAgo)));
        jdbc.update("""
                INSERT INTO users (id, email, email_canonical, password_hash, full_name, phone, contact_phone,
                                   company_name, referral_code, email_verified, plan, role, created_at, updated_at,
                                   last_active_at)
                VALUES (?, ?, ?, 'x', 'Петро', '+380501234567', ?, 'ФОП', ?, ?, 'FREE', ?, ?, ?, ?)
                """, id, id + "@t.ua", id + "@t.ua", BOT_PHONE, id.toString().substring(0, 10), verified, role,
                now, now, lastActive);
        return id;
    }

    private void click(UUID userId, String trigger, int minutesAgo) {
        jdbc.update("INSERT INTO upgrade_event (id, user_id, type, trigger_source, created_at) VALUES (?, ?, 'CLICK', ?, ?)",
                UUID.randomUUID(), userId, trigger, Timestamp.from(Instant.now().minus(Duration.ofMinutes(minutesAgo))));
    }

    private void payment(UUID userId, String status, int minutesAgo) {
        jdbc.update("""
                INSERT INTO payments (id, user_id, provider, amount, ccy, status, plan, days, kind, created_at)
                VALUES (?, ?, 'MONOBANK', 299, 980, ?, 'PRO', 30, 'CHECKOUT', ?)
                """, UUID.randomUUID(), userId, status, Timestamp.from(Instant.now().minus(Duration.ofMinutes(minutesAgo))));
    }

    private String bearer(UUID userId) {
        return "Bearer " + jwtService.generateAccessToken(userId, userId + "@t.ua");
    }

    private HttpResponse<String> get(String authorization) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + env.getProperty("local.server.port")
                + "/api/admin/metrics/warm-masters")).header("X-Forwarded-For", "198.51.100.8").GET();
        if (authorization != null) b.header("Authorization", authorization);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
