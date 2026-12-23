package com.majstr.backend.integration;

import com.majstr.backend.dto.SignRequest;
import com.majstr.backend.exception.WorkActConflictException;
import com.majstr.backend.service.ProjectPortalService;
import com.majstr.backend.service.PublicEstimateService;
import com.majstr.backend.service.ShareLinkService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Deep review C4 (2026-12-23): an estimate with no position is not an offer — it cannot be shared (link, letter,
 * «надіслано», the object's portal) nor signed. A position at 0 ₴ is a position (owner, 2026-12-24): it goes.
 */
class EmptyEstimateIntegrationTest extends IntegrationTestBase {

    @Autowired JdbcTemplate jdbc;
    @Autowired ShareLinkService shareLinks;
    @Autowired ProjectPortalService portal;
    @Autowired PublicEstimateService publicEstimates;

    @Test
    void anEmptyEstimate_isNotShared_norPublished_norSigned() {
        Fixture f = fixture(false);

        assertEmpty(() -> shareLinks.create(f.estimate, f.owner));
        assertEmpty(() -> shareLinks.markSent(f.estimate, f.owner));
        assertEmpty(() -> portal.update(f.project, List.of(f.estimate), f.owner));
        jdbc.update("UPDATE estimates SET portal_visible = true, status = 'SENT' WHERE id = ?", f.estimate);
        long version = jdbc.queryForObject("SELECT version FROM estimates WHERE id = ?", Long.class, f.estimate);
        assertEmpty(() -> publicEstimates.signPortal(f.token, f.estimate,
                new SignRequest("Марія Петренко", "+380672222222", version), "203.0.113.7"));
        assertThat(jdbc.queryForObject("SELECT status FROM estimates WHERE id = ?", String.class, f.estimate))
                .isEqualTo("SENT");
    }

    @Test
    void aPositionAtZero_isEnoughToShareAndSign() {
        Fixture f = fixture(true);

        assertThat(shareLinks.create(f.estimate, f.owner).url()).isNotBlank();
        portal.update(f.project, List.of(f.estimate), f.owner);
        jdbc.update("UPDATE estimates SET status = 'SENT' WHERE id = ?", f.estimate);
        long version = jdbc.queryForObject("SELECT version FROM estimates WHERE id = ?", Long.class, f.estimate);
        publicEstimates.signPortal(f.token, f.estimate, new SignRequest("Марія Петренко", "+380672222222", version),
                "203.0.113.7");
        assertThat(jdbc.queryForObject("SELECT status FROM estimates WHERE id = ?", String.class, f.estimate))
                .isEqualTo("SIGNED");
    }

    private static void assertEmpty(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(WorkActConflictException.class,
                e -> assertThat(e.getCode()).isEqualTo("ESTIMATE_EMPTY"));
    }

    private record Fixture(UUID owner, UUID project, UUID estimate, String token) {}

    /** A PRO master with a name, an object with a portal link, an estimate — with one line at 0 ₴, or none. */
    private Fixture fixture(boolean withLine) {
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
                INSERT INTO estimates (id, project_id, status, count_in_economy, created_at, updated_at)
                VALUES (?, ?, 'DRAFT', true, now(), now())
                """, estimate, project);
        if (withLine) {
            jdbc.update("""
                    INSERT INTO estimate_items (id, estimate_id, type, name, unit, quantity, unit_price, line_total, sort_order)
                    VALUES (?, ?, 'WORK', 'За домовленістю', 'M2', 10, 0, 0, 0)
                    """, UUID.randomUUID(), estimate);
        }
        String token = "p-" + UUID.randomUUID();
        jdbc.update("INSERT INTO project_share_links (id, project_id, token, kind) VALUES (?, ?, ?, 'PORTAL')",
                UUID.randomUUID(), project, token);
        return new Fixture(owner, project, estimate, token);
    }
}
