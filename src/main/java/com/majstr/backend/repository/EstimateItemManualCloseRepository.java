package com.majstr.backend.repository;

import com.majstr.backend.entity.EstimateItemManualClose;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** «Закрити позиції» (V236) — the master's own done-marks on estimate lines. */
public interface EstimateItemManualCloseRepository extends JpaRepository<EstimateItemManualClose, UUID> {

    /**
     * Every manual mark on the object's estimate lines. Rows: {@code [estimate_item_id (UUID),
     * quantity (BigDecimal)]}. Unfiltered by estimate status on purpose, like
     * {@code WorkActItemRepository.sumSignedQuantitiesByEstimateItem}: the readers already walk only
     * the estimates they count.
     */
    @Query(value = """
            SELECT m.estimate_item_id, m.quantity
            FROM estimate_item_manual_close m
            JOIN estimate_items ei ON ei.id = m.estimate_item_id
            JOIN estimates e ON e.id = ei.estimate_id
            WHERE e.project_id = :projectId
            """, nativeQuery = true)
    List<Object[]> findQuantitiesByProject(@Param("projectId") UUID projectId);

    /** The marks on one estimate's lines (same row shape). */
    @Query(value = """
            SELECT m.estimate_item_id, m.quantity
            FROM estimate_item_manual_close m
            JOIN estimate_items ei ON ei.id = m.estimate_item_id
            WHERE ei.estimate_id = :estimateId
            """, nativeQuery = true)
    List<Object[]> findQuantitiesByEstimate(@Param("estimateId") UUID estimateId);

    /**
     * The value of the manually closed work, owner's economy only: each mark is its line's share of
     * the line total, over the SAME estimates as «За договором» (SIGNED ∧ counted) — the
     * {@code sumSignedActLineTotals} rule, so the numerator never outgrows its denominator.
     */
    @Query(value = """
            SELECT COALESCE(SUM(ROUND(ei.line_total * m.quantity / NULLIF(ei.quantity, 0), 2)), 0)
            FROM estimate_item_manual_close m
            JOIN estimate_items ei ON ei.id = m.estimate_item_id
            JOIN estimates e ON e.id = ei.estimate_id
            WHERE e.project_id = :projectId
              AND e.status = 'SIGNED'
              AND e.count_in_economy = true
            """, nativeQuery = true)
    BigDecimal sumClosedValue(@Param("projectId") UUID projectId);

    /** Whether any line of the estimate carries a mark. */
    @Query(value = """
            SELECT EXISTS (SELECT 1 FROM estimate_item_manual_close m
                           JOIN estimate_items ei ON ei.id = m.estimate_item_id
                           WHERE ei.estimate_id = :estimateId)
            """, nativeQuery = true)
    boolean existsByEstimate(@Param("estimateId") UUID estimateId);

    /** Reopening an estimate clears its marks — they were made against the signed quantities. */
    @Modifying
    @Query(value = """
            DELETE FROM estimate_item_manual_close m
            USING estimate_items ei
            WHERE ei.id = m.estimate_item_id AND ei.estimate_id = :estimateId
            """, nativeQuery = true)
    int deleteByEstimate(@Param("estimateId") UUID estimateId);
}
