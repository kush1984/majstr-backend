package com.majstr.backend.repository;

import com.majstr.backend.entity.ExpenseCategory;
import com.majstr.backend.entity.ExpenseSource;
import com.majstr.backend.entity.ObjectExpense;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ObjectExpenseRepository extends JpaRepository<ObjectExpense, UUID> {

    /** Journal for one object, newest spend first. */
    List<ObjectExpense> findByObjectIdOrderBySpentAtDescCreatedAtDesc(UUID objectId);

    /**
     * Every expense across ALL of one master's objects in a period (V135, «Мої гроші») — the first
     * owner-wide money query in this codebase; everything else here reads {@code WHERE object_id = ?}.
     *
     * <p>{@link ObjectExpense} carries a plain {@code objectId} and no association, so ownership is
     * a subquery over the master's projects rather than a join. Bounds are INCLUSIVE — «вересень»
     * ends on the 30th.</p>
     *
     * <p><b>A reimbursable till receipt is absent from this, and that is still correct — but it is no
     * longer the whole answer.</b> V129 ruled that a receipt the client pays back is a receivable,
     * not a cost, so it writes no row here, and that ruling governs the OBJECT's economy unchanged.
     * The CASH screen asks a different question — what left his pocket this month — so since review
     * B-33 it reads {@code ProjectReceiptRepository.findOutOfPocketByOwnerAndPeriod} and
     * {@code WorkActReceiptRepository.findOutOfPocketByOwnerAndPeriod} BESIDE this one. Those two
     * are written to be disjoint from this table: a receipt that posted an {@code object_expenses}
     * row (own-cost, or re-billed on a {@code receipts_to_expenses} act) is excluded there, so
     * nothing is counted twice.</p>
     */
    @Query("""
            SELECT e FROM ObjectExpense e
            WHERE e.spentAt BETWEEN :from AND :to
              AND e.objectId IN (SELECT p.id FROM Project p WHERE p.owner.id = :ownerId
                                    AND (:projectId IS NOT NULL OR p.sample = false))
              AND (:projectId IS NULL OR e.objectId = :projectId)
            ORDER BY e.spentAt DESC, e.createdAt DESC
            """)
    List<ObjectExpense> findByOwnerAndPeriod(@Param("ownerId") UUID ownerId,
                                             @Param("from") LocalDate from,
                                             @Param("to") LocalDate to,
                                             @Param("projectId") UUID projectId);

    /** Owner-scoped load for edit/delete — the service also checks the object is owned. */
    Optional<ObjectExpense> findByIdAndObjectId(UUID id, UUID objectId);

    /** Expense totals grouped by category for the economy breakdown — one query. */
    @Query("""
            SELECT e.category AS category, COALESCE(SUM(e.amount), 0) AS total
            FROM ObjectExpense e WHERE e.objectId = :objectId GROUP BY e.category
            """)
    List<CategoryTotal> sumByCategory(@Param("objectId") UUID objectId);

    /** Total expenses of one source (RECEIPT = real material cost; MANUAL = unforeseen). */
    @Query("SELECT COALESCE(SUM(e.amount), 0) FROM ObjectExpense e WHERE e.objectId = :objectId AND e.source = :source")
    BigDecimal sumBySource(@Param("objectId") UUID objectId, @Param("source") ExpenseSource source);

    /** Everything spent on the object, regardless of source or category — the "Витрати" figure
     *  the simplified (economy-rework) profit model subtracts from the contracted total. */
    @Query("SELECT COALESCE(SUM(e.amount), 0) FROM ObjectExpense e WHERE e.objectId = :objectId")
    BigDecimal sumAll(@Param("objectId") UUID objectId);

    interface CategoryTotal {
        ExpenseCategory getCategory();
        java.math.BigDecimal getTotal();
    }

    /** Whether the object carries any recorded cost — the delete guard (review B-70). */
    boolean existsByObjectId(UUID objectId);

    /** The receipt expenses posted for these acts (V184), oldest first — what the client's material
     *  money is spread over, row by row. */
    @Query("""
            SELECT e FROM ObjectExpense e
            WHERE e.workActId IN :actIds
            ORDER BY e.spentAt ASC, e.createdAt ASC, e.id ASC
            """)
    java.util.List<ObjectExpense> findByWorkActIds(@Param("actIds") java.util.Collection<java.util.UUID> actIds);

    /** The object's own MATERIALS expenses outside any act, oldest first — what the client's «на
     *  матеріал» money that paid the estimates' material lines is spread over (2026-12-09). */
    java.util.List<ObjectExpense> findByObjectIdAndCategoryAndWorkActIdIsNullAndClientRepaysFalseOrderBySpentAtAscCreatedAtAscIdAsc(
            java.util.UUID objectId, com.majstr.backend.entity.ExpenseCategory category);

    /** Σ of the object's expenses «клієнт поверне» (V237) — material the client owes for, beside the
     *  till receipts in the same receivable ({@code MaterialRefundCalculator}, {@code CashFlowService}). */
    @Query("SELECT COALESCE(SUM(e.amount), 0) FROM ObjectExpense e WHERE e.objectId = :objectId AND e.clientRepays = true")
    BigDecimal sumClientRepays(@Param("objectId") UUID objectId);

    /** {@link #sumClientRepays} per object of one owner ({@code projectId} null = all, samples out —
     *  the {@code sumReimbursableByOwner} filter). Rows: {@code [objectId, sum]}. */
    @Query("""
            SELECT e.objectId, COALESCE(SUM(e.amount), 0) FROM ObjectExpense e
            WHERE e.clientRepays = true
              AND e.objectId IN (SELECT p.id FROM Project p WHERE p.owner.id = :ownerId
                                   AND (:projectId IS NOT NULL OR p.sample = false))
              AND (:projectId IS NULL OR e.objectId = :projectId)
            GROUP BY e.objectId
            """)
    List<Object[]> sumClientRepaysByOwner(@Param("ownerId") UUID ownerId, @Param("projectId") UUID projectId);
}
