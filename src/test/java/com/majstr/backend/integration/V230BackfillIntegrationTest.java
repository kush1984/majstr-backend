package com.majstr.backend.integration;

import com.majstr.backend.dto.ProjectRequest;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.Role;
import com.majstr.backend.entity.User;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.ProjectService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V230's backfill on the data it meets in production: masters who moved jobs in BEFORE a transferred
 * object could take a FREE slot. The migration has already run on the empty test database, so this
 * re-runs its backfill statement (read from the file itself, so the two cannot drift) on seeded rows.
 */
@SpringBootTest
class V230BackfillIntegrationTest extends IntegrationTestBase {

    @Autowired ProjectService projectService;
    @Autowired UserRepository userRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    @Test
    void movedInJobsTakeOnlyTheSlotsLeft_andNothingMadeByHandBecomesViewOnly() throws IOException {
        // Moved 3 in, made nothing: the 2 oldest become his two.
        User newcomer = master(0);
        UUID[] moved = movedIn(newcomer, 3);
        // Made 1 by hand, moved 2 in: one slot left, for the oldest moved-in job.
        User oneByHand = master(0);
        UUID byHand = projectService.create(new ProjectRequest("Вручну", null, null, null), oneByHand.getId()).id();
        UUID[] movedToo = movedIn(oneByHand, 2);
        // Cap spent by hand: nothing moves.
        User spent = master(2);
        UUID[] movedLate = movedIn(spent, 2);

        String backfill = backfill();
        // The statement touches every master in the shared test database: run it and read the result in
        // ONE transaction that is rolled back, so no other test sees it.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.update("UPDATE projects SET counts_in_cap = false WHERE transferred_at IS NOT NULL");
            jdbc.execute(backfill);
            check(newcomer, moved, oneByHand, byHand, movedToo, spent, movedLate);
            status.setRollbackOnly();
        });
    }

    private void check(User newcomer, UUID[] moved, User oneByHand, UUID byHand, UUID[] movedToo,
                       User spent, UUID[] movedLate) {
        assertThat(countsInCap(moved)).containsExactly(true, true, false);
        assertThat(lifetime(newcomer)).isEqualTo(2);
        assertThat(countsInCap(byHand)).containsExactly(true);
        assertThat(countsInCap(movedToo)).containsExactly(true, false);
        assertThat(lifetime(oneByHand)).isEqualTo(2);
        assertThat(countsInCap(movedLate)).containsExactly(false, false);
        assertThat(lifetime(spent)).isEqualTo(2);
    }

    private String backfill() throws IOException {
        String sql;
        try (var in = getClass().getResourceAsStream("/db/migration/V230__project_counts_in_cap.sql")) {
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        int from = sql.indexOf("WITH free_slots");
        return sql.substring(from, sql.indexOf(';', from));
    }

    private User master(int lifetime) {
        String unique = UUID.randomUUID().toString();
        String email = unique + "@majstr.test";
        return userRepository.save(User.builder()
                .email(email).emailCanonical(email).passwordHash("x").fullName("Майстер").emailVerified(true)
                .plan(Plan.FREE).role(Role.USER).referralCode(unique.substring(0, 10))
                .lifetimeProjectCount(lifetime)
                .build());
    }

    /** Moved-in objects as V201 made them: no slot, oldest first. */
    private UUID[] movedIn(User owner, int n) {
        UUID[] ids = new UUID[n];
        for (int i = 0; i < n; i++) {
            ids[i] = UUID.randomUUID();
            jdbc.update("INSERT INTO projects (id, owner_id, name, status, created_at, updated_at, transferred_at,"
                            + " counts_in_cap) VALUES (?, ?, ?, 'DRAFT', ?, now(), now(), false)",
                    ids[i], owner.getId(), "Перенесений " + i,
                    Timestamp.from(Instant.now().minus(20 - i, ChronoUnit.DAYS)));
        }
        return ids;
    }

    private java.util.List<Boolean> countsInCap(UUID... ids) {
        return java.util.Arrays.stream(ids)
                .map(id -> jdbc.queryForObject("SELECT counts_in_cap FROM projects WHERE id = ?", Boolean.class, id))
                .toList();
    }

    private int lifetime(User user) {
        return jdbc.queryForObject("SELECT lifetime_project_count FROM users WHERE id = ?", Integer.class, user.getId());
    }
}
