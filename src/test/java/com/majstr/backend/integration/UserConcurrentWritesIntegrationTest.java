package com.majstr.backend.integration;

import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.Role;
import com.majstr.backend.entity.User;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.BillingExpiryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Deep review B3 (2026-12-23): two transactions writing the same master. A profile save that loaded him before
 * a payment landed must not write the old plan back; the nightly downgrade must not undo a payment that came in
 * while it ran.
 */
class UserConcurrentWritesIntegrationTest extends IntegrationTestBase {

    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired BillingExpiryService expiry;

    @Test
    void aProfileSaveLoadedBeforeThePayment_doesNotWriteTheOldPlanBack() throws Exception {
        UUID id = master(Plan.FREE, null);
        CountDownLatch loaded = new CountDownLatch(1);
        CountDownLatch paid = new CountDownLatch(1);

        CompletableFuture<Void> profile = CompletableFuture.runAsync(() -> new TransactionTemplate(transactionManager)
                .executeWithoutResult(s -> {
                    User user = users.findById(id).orElseThrow();
                    loaded.countDown();
                    await(paid);
                    user.setFullName("Петро Новий");
                }));
        await(loaded);
        Instant until = Instant.now().plus(30, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        jdbc.update("UPDATE users SET plan = 'PRO', plan_expires_at = ?, object_credits = 2 WHERE id = ?",
                Timestamp.from(until), id);
        paid.countDown();
        profile.get(30, TimeUnit.SECONDS);

        var row = jdbc.queryForMap("SELECT plan, plan_expires_at, object_credits, full_name FROM users WHERE id = ?", id);
        assertThat(row.get("full_name")).isEqualTo("Петро Новий");
        assertThat(row.get("plan")).isEqualTo("PRO");
        assertThat(((Timestamp) row.get("plan_expires_at")).toInstant()).isEqualTo(until);
        assertThat(row.get("object_credits")).isEqualTo(2);
    }

    @Test
    void theNightlyDowngrade_doesNotUndoAPaymentThatLandedWhileItRan() throws Exception {
        UUID id = master(Plan.PRO, Instant.now().minus(2, ChronoUnit.DAYS));
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Instant until = Instant.now().plus(30, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);

        // The payment holds his row, as onSuccess does, and extends PRO.
        CompletableFuture<Void> payment = CompletableFuture.runAsync(() -> new TransactionTemplate(transactionManager)
                .executeWithoutResult(s -> {
                    User user = users.findByIdForUpdate(id).orElseThrow();
                    user.setPlanExpiresAt(until);
                    locked.countDown();
                    await(release);
                }));
        await(locked);
        CompletableFuture<Void> nightly = CompletableFuture.runAsync(expiry::downgradeExpired);
        Thread.sleep(500); // the downgrade has read the expired list and is at his row
        release.countDown();
        payment.get(30, TimeUnit.SECONDS);
        nightly.get(30, TimeUnit.SECONDS);

        var row = jdbc.queryForMap("SELECT plan, plan_expires_at FROM users WHERE id = ?", id);
        assertThat(row.get("plan")).isEqualTo("PRO");
        assertThat(((Timestamp) row.get("plan_expires_at")).toInstant()).isEqualTo(until);
    }

    private UUID master(Plan plan, Instant expiresAt) {
        String u = UUID.randomUUID().toString();
        return users.save(User.builder()
                .email(u + "@example.com").emailCanonical(u + "@example.com").passwordHash("x")
                .emailVerified(true).plan(plan).planExpiresAt(expiresAt).role(Role.USER).fullName("Петро")
                .referralCode(u.substring(0, 10)).build()).getId();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) throw new IllegalStateException("timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
