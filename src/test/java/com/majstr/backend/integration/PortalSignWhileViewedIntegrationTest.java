package com.majstr.backend.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Deep review A1 (2026-12-23): signing on the project portal answered with the portal view, and that view stamped
 * «відкрив» (`ClientViews.opened`, its own transaction) on the very estimate row the signature had just locked — the
 * stamp waited for the signature, the signature for the stamp, until the 30 s statement timeout rolled the signature
 * back. It happened whenever the last «відкрив» was empty or older than 10 minutes.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PortalSignWhileViewedIntegrationTest extends IntegrationTestBase {

    @Autowired JdbcTemplate jdbc;
    @Autowired Environment env;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Test
    void signingOnThePortal_whenTheLastViewIsOlderThanTenMinutes_signsAtOnce() throws Exception {
        Fixture f = fixture("now() - interval '15 minutes'");

        long started = System.nanoTime();
        HttpResponse<String> res = sign(f);
        long seconds = Duration.ofNanos(System.nanoTime() - started).toSeconds();

        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT status FROM estimates WHERE id = ?", String.class, f.estimate))
                .isEqualTo("SIGNED");
        assertThat(seconds).as("no wait on a row lock").isLessThan(10);
        // Signing is not opening: the answer to a signature does not stamp «відкрив».
        Thread.sleep(1500);
        assertThat(jdbc.queryForObject("SELECT client_viewed_at < now() - interval '10 minutes' FROM estimates WHERE id = ?",
                Boolean.class, f.estimate)).isTrue();
    }

    @Test
    void signingOnThePortal_whenNeverViewed_signsAtOnce() throws Exception {
        Fixture f = fixture("NULL");

        long started = System.nanoTime();
        HttpResponse<String> res = sign(f);
        assertThat(Duration.ofNanos(System.nanoTime() - started).toSeconds()).as("no wait on a row lock").isLessThan(10);

        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT status FROM estimates WHERE id = ?", String.class, f.estimate))
                .isEqualTo("SIGNED");
    }

    /** «Після підпису перегляд не позначати» (owner): not on the signed sheet, nor on another sheet of the same portal. */
    @Test
    void signingOnThePortal_doesNotStampTheOtherSheetsOfThePortalEither() throws Exception {
        Fixture f = fixture("now() - interval '15 minutes'");
        UUID project = jdbc.queryForObject("SELECT project_id FROM estimates WHERE id = ?", UUID.class, f.estimate);
        UUID other = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO estimates (id, project_id, status, count_in_economy, portal_visible, sent_at, client_viewed_at,
                                       created_at, updated_at)
                VALUES (?, ?, 'SENT', true, true, now() - interval '1 day', now() - interval '15 minutes', now(), now())
                """, other, project);

        assertThat(sign(f).statusCode()).isEqualTo(200);

        Thread.sleep(1500);
        assertThat(jdbc.queryForObject("SELECT client_viewed_at < now() - interval '10 minutes' FROM estimates WHERE id = ?",
                Boolean.class, other)).isTrue();
    }

    private record Fixture(String token, UUID estimate) {}

    private Fixture fixture(String viewedAt) {
        UUID owner = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, email, email_canonical, password_hash, full_name, phone, company_name, referral_code,
                                   email_verified, plan, role, created_at, updated_at, lifetime_project_count)
                VALUES (?, ?, ?, 'x', 'Майстер', '+380000000000', 'ФОП', ?, true, 'PRO', 'USER', now(), now(), 0)
                """, owner, owner + "@t.ua", owner + "@t.ua", owner.toString().substring(0, 10));
        UUID project = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, owner_id, name, address, status) VALUES (?, ?, 'Обʼєкт', 'вул. 1', 'IN_PROGRESS')",
                project, owner);
        UUID estimate = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO estimates (id, project_id, status, count_in_economy, portal_visible, sent_at, client_viewed_at,
                                       created_at, updated_at)
                VALUES (?, ?, 'SENT', true, true, now() - interval '1 day', %s, now(), now())
                """.formatted(viewedAt), estimate, project);
        jdbc.update("""
                INSERT INTO estimate_items (id, estimate_id, type, name, unit, quantity, unit_price, line_total, sort_order)
                VALUES (?, ?, 'WORK', 'Роботи', 'M2', 10, 100, 1000, 0)
                """, UUID.randomUUID(), estimate);
        String token = "p-" + UUID.randomUUID();
        jdbc.update("INSERT INTO project_share_links (id, project_id, token, kind) VALUES (?, ?, ?, 'PORTAL')",
                UUID.randomUUID(), project, token);
        return new Fixture(token, estimate);
    }

    private HttpResponse<String> sign(Fixture f) throws Exception {
        long version = jdbc.queryForObject("SELECT version FROM estimates WHERE id = ?", Long.class, f.estimate);
        return http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + env.getProperty("local.server.port") + "/api/public/portal/" + f.token + "/estimates/" + f.estimate + "/sign"))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"clientName\":\"Марія Петренко\",\"clientPhone\":\"+380672222222\",\"version\":" + version + "}"))
                .build(), HttpResponse.BodyHandlers.ofString());
    }
}
