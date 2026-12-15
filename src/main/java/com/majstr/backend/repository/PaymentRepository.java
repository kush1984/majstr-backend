package com.majstr.backend.repository;

import com.majstr.backend.entity.Payment;
import com.majstr.backend.entity.PaymentKind;
import com.majstr.backend.entity.PaymentStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    /** The webhook looks a payment up by the gateway invoice id (UNIQUE) and is
     *  idempotent on it — a repeated success never extends PRO twice. */
    Optional<Payment> findByInvoiceId(String invoiceId);

    /** AUTO_RENEW attempts for a user in the current retry window (created after a
     *  cutoff) — the scheduler reads these to avoid double-charging and to decide
     *  retry vs give-up. */
    @Query("""
            SELECT p FROM Payment p
            WHERE p.userId = :userId AND p.kind = com.majstr.backend.entity.PaymentKind.AUTO_RENEW
              AND p.createdAt >= :after
            ORDER BY p.createdAt DESC
            """)
    List<Payment> findAutoRenewSince(@Param("userId") UUID userId, @Param("after") Instant after);

    /** Every AUTO_RENEW attempt at ONE cycle (V243 {@code renews_until}), newest first — the job reads
     *  these for «in flight?», «how many failed?» and «when was the last try?». */
    @Query("""
            SELECT p FROM Payment p
            WHERE p.userId = :userId AND p.kind = com.majstr.backend.entity.PaymentKind.AUTO_RENEW
              AND p.renewsUntil = :renewsUntil
            ORDER BY p.createdAt DESC
            """)
    List<Payment> findAutoRenewForCycle(@Param("userId") UUID userId, @Param("renewsUntil") Instant renewsUntil);

    /** Paid checkouts that asked to save the card and have no answer yet — the reconcile asks again. */
    @Query("""
            SELECT p FROM Payment p
            WHERE p.status = com.majstr.backend.entity.PaymentStatus.SUCCESS
              AND p.cardSave = com.majstr.backend.entity.CardSave.PENDING
            ORDER BY p.createdAt ASC
            """)
    List<Payment> findCardSavePending(Pageable pageable);

    /** One-off objects (V214) this master paid for since {@code after} — the «PRO is cheaper» hint. */
    @Query("""
            SELECT COUNT(p) FROM Payment p
            WHERE p.userId = :userId AND p.kind = com.majstr.backend.entity.PaymentKind.OBJECT
              AND p.status = com.majstr.backend.entity.PaymentStatus.SUCCESS AND p.paidAt >= :after
            """)
    long countPaidObjectsSince(@Param("userId") UUID userId, @Param("after") Instant after);

    /** The most recent payment of a kind for a user — the admin's "last auto-charge". */
    Optional<Payment> findFirstByUserIdAndKindOrderByCreatedAtDesc(UUID userId, PaymentKind kind);

    /**
     * Atomically CLAIM a payment for granting: flips it to SUCCESS only if it is not
     * already, and reports how many rows that touched.
     *
     * <p>This is the concurrency guard for the webhook. Reading the status and then
     * writing it is check-then-act: monobank retrying a delivery while the first is
     * still in flight let BOTH transactions read PENDING and BOTH call {@code extendPro},
     * so one month's payment bought two. A conditional UPDATE makes the winner unambiguous
     * — the row lock serialises the second transaction, which then sees 0 rows affected
     * and grants nothing.</p>
     *
     * @return 1 for the caller that claimed it, 0 for every later delivery
     */
    // flush (so nothing pending is lost) but do NOT clear: clearing would detach the
    // caller's Payment and User, and the caller keeps using both. It re-syncs the two
    // touched fields on its in-memory copy instead.
    @Modifying(flushAutomatically = true)
    @Query("""
            UPDATE Payment p SET p.status = com.majstr.backend.entity.PaymentStatus.SUCCESS,
                                 p.paidAt = :paidAt
            WHERE p.id = :id AND p.status <> com.majstr.backend.entity.PaymentStatus.SUCCESS
            """)
    int claimForGrant(@Param("id") UUID id, @Param("paidAt") Instant paidAt);

    /** Stores the gateway's invoice id, unless a webhook that got here first already did. */
    @Modifying
    @Query("UPDATE Payment p SET p.invoiceId = :invoiceId WHERE p.id = :id AND p.invoiceId IS NULL")
    int attachInvoice(@Param("id") UUID id, @Param("invoiceId") String invoiceId);

    /**
     * What {@code BillingReconcileJob} looks at, oldest first: still open past the point a webhook
     * should have closed it. A CHECKOUT row with no invoice id is left out: no payment page ever
     * existed for it, so there is nothing to settle.
     */
    @Query("""
            SELECT p FROM Payment p
            WHERE p.status IN (com.majstr.backend.entity.PaymentStatus.PENDING,
                               com.majstr.backend.entity.PaymentStatus.PROCESSING)
              AND p.createdAt < :olderThan AND p.createdAt >= :newerThan
              AND (p.invoiceId IS NOT NULL OR p.kind = com.majstr.backend.entity.PaymentKind.AUTO_RENEW)
            ORDER BY p.createdAt ASC
            """)
    List<Payment> findUnsettled(@Param("olderThan") Instant olderThan, @Param("newerThan") Instant newerThan,
                                Pageable pageable);

    // ---- admin metrics -----------------------------------------------------
    //
    // A SUCCESS payment is the ONLY honest evidence that money changed hands. The dashboard used
    // to call PRO+TEAM "платні", which counts a 5-day trial and an admin grant as revenue — a
    // number that would not have moved on the day the first real 299 ₴ arrived. Everything below
    // is keyed on the payments table for exactly that reason.

    /** Masters who have EVER paid — the denominator-free headline number. */
    @Query("""
            SELECT COUNT(DISTINCT p.userId) FROM Payment p
            WHERE p.status = com.majstr.backend.entity.PaymentStatus.SUCCESS
            """)
    long countEverPaid();

    /** The ids, so the plan split can tell a bought PRO from a trial one without a query per user. */
    @Query("""
            SELECT DISTINCT p.userId FROM Payment p
            WHERE p.status = com.majstr.backend.entity.PaymentStatus.SUCCESS
            """)
    Set<UUID> findEverPaidUserIds();

    @Query("""
            SELECT COUNT(p) FROM Payment p
            WHERE p.status = com.majstr.backend.entity.PaymentStatus.SUCCESS
            """)
    long countSuccessfulPayments();

    /**
     * Gross revenue in the account's currency. COALESCE because SUM over no rows is NULL, and a
     * null here would render as an empty tile rather than as «0 ₴» — on the day before the first
     * payment those look identical and mean different things.
     */
    @Query("""
            SELECT COALESCE(SUM(p.amount), 0) FROM Payment p
            WHERE p.status = com.majstr.backend.entity.PaymentStatus.SUCCESS
            """)
    BigDecimal sumRevenue();

    @Query("""
            SELECT COALESCE(SUM(p.amount), 0) FROM Payment p
            WHERE p.status = com.majstr.backend.entity.PaymentStatus.SUCCESS AND p.paidAt >= :after
            """)
    BigDecimal sumRevenueSince(@Param("after") Instant after);

    /** Auto-renew charges since {@code after} that ended in {@code statuses} — the admin's 30-day tally. */
    @Query("""
            SELECT COUNT(p) FROM Payment p
            WHERE p.kind = com.majstr.backend.entity.PaymentKind.AUTO_RENEW
              AND p.status IN :statuses AND p.createdAt >= :after
            """)
    long countAutoRenewSince(@Param("statuses") Collection<PaymentStatus> statuses,
                             @Param("after") Instant after);

    /** The last few, newest first — «хто саме заплатив», which no aggregate can answer. */
    @Query("""
            SELECT p FROM Payment p
            WHERE p.status = com.majstr.backend.entity.PaymentStatus.SUCCESS
            ORDER BY p.paidAt DESC
            """)
    List<Payment> findRecentSuccessful(Pageable pageable);
}
