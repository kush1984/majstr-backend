package com.majstr.backend.repository;

import com.majstr.backend.entity.WorkActReceipt;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WorkActReceiptRepository extends JpaRepository<WorkActReceipt, UUID> {

    /**
     * The act's receipts in the ONE order they are shown in — newest paper first, undated on top
     * (receipts-batch iteration, master's request). Every reader goes through this: the editor
     * list, the PDF, the client portal and the ADDENDUM rollup, so the four can never disagree
     * about which receipt is «1.».
     *
     * <p>Undated first is deliberate: a receipt with no date is one the master still has to look
     * at, so it belongs where he lands. {@code sortOrder} only breaks ties — it is insertion order,
     * which is what the whole list used to be sorted by.</p>
     */
    @Query("""
            SELECT r FROM WorkActReceipt r
            WHERE r.workAct.id = :actId
            ORDER BY r.issuedAt DESC NULLS FIRST, r.sortOrder ASC, r.createdAt ASC
            """)
    List<WorkActReceipt> findByWorkActIdNewestFirst(@Param("actId") UUID actId);

    Optional<WorkActReceipt> findByIdAndWorkActId(UUID id, UUID workActId);

    /**
     * Every receipt on any of this OBJECT's acts whose paper is identified by its printed fiscal
     * code, OLDEST FIRST (review item B-04) — the act-side twin of
     * {@code ProjectReceiptRepository.findIdentifiedByProjectId}, and the reason V134 gave this
     * table {@code fiscal_fn}/{@code fiscal_id} at all.
     *
     * <p>Scoped by PROJECT, not by act: the same slip filed on two different acts of one object is
     * exactly as wrong as filing it twice on one. The act is fetched because every warning built
     * from these rows names it («цей чек уже в акті № 7»).</p>
     *
     * <p>Blank codes are excluded for the same reason as on the object side — see
     * {@code ProjectReceiptRepository.findIdentifiedByProjectId} (B-21).</p>
     */
    @Query("""
            SELECT r FROM WorkActReceipt r JOIN FETCH r.workAct wa
            WHERE wa.project.id = :projectId
              AND r.fiscalFn IS NOT NULL AND TRIM(r.fiscalFn) <> ''
              AND r.fiscalId IS NOT NULL AND TRIM(r.fiscalId) <> ''
            ORDER BY r.createdAt ASC, r.sortOrder ASC
            """)
    List<WorkActReceipt> findIdentifiedByProjectId(@Param("projectId") UUID projectId);

    /**
     * Every act receipt of the object that was TAKEN from an object receipt (V235) on an act that still
     * bills it — not REJECTED. Rows: {@code [sourceProjectReceiptId, actId, actNumber, actStatus]}. A
     * REJECTED act bills nothing, so its links free the object receipt for the next act.
     */
    @Query("""
            SELECT r.sourceProjectReceiptId, wa.id, wa.number, wa.status FROM WorkActReceipt r JOIN r.workAct wa
            WHERE wa.project.id = :projectId
              AND r.sourceProjectReceiptId IS NOT NULL
              AND wa.status <> com.majstr.backend.entity.WorkActStatus.REJECTED
            """)
    List<Object[]> findLinksByProjectId(@Param("projectId") UUID projectId);

    /** Content check for the empty-act guard: receipts make an act signable too (round 2). */
    boolean existsByWorkActId(UUID workActId);

    long countByWorkActId(UUID workActId);

    /**
     * Is any receipt still unpriced? Since the receipts-batch iteration a photographed receipt is
     * saved BEFORE it is read, so amount 0 is a normal intermediate state — and this is what stops
     * it reaching a document: see {@link com.majstr.backend.service.ActReceiptCompleteness}.
     */
    @Query("""
            SELECT COUNT(r) > 0 FROM WorkActReceipt r
            WHERE r.workAct.id = :actId AND r.amount <= 0
            """)
    boolean existsUnpricedByWorkActId(@Param("actId") UUID actId);

    @Query("SELECT COALESCE(MAX(r.sortOrder), -1) FROM WorkActReceipt r WHERE r.workAct.id = :actId")
    int maxSortOrder(@Param("actId") UUID actId);

    /** This act's BILLED receipts — paid less returned (V115), itemized ones excluded (their
     *  positions already carry the money as act lines, round 2). Feeds the «ДОВІДКОВО» accepted
     *  figure for an unsigned act. */
    @Query("""
            SELECT COALESCE(SUM(r.amount - r.returnedAmount), 0) FROM WorkActReceipt r
            WHERE r.workAct.id = :actId AND r.itemized = false
            """)
    BigDecimal sumByWorkActId(@Param("actId") UUID actId);

    /**
     * Σ receipt amounts over the object's SIGNED acts — the receipts half of «Прийнято актами».
     *
     * <p>Nets the partial returns (V115) for the same reason the ADDENDUM does: material handed
     * back to the shop was never accepted by anybody, and the two figures are compared.</p>
     *
     * <p><b>Pairs with {@code WorkActItemRepository.sumSignedActLineTotals}: both must be added
     * wherever «Прийнято актами» is computed.</b> Signing rolls the receipts into the act's SIGNED
     * ADDENDUM estimate ({@code count_in_economy = true}), so they are inside «За договором»; leaving
     * them out here would make the numerator smaller than the money the client actually owes and the
     * works axis would read a phantom «Невідпрацьований аванс» the moment the act is paid.</p>
     */
    @Query(value = """
            SELECT COALESCE(SUM(r.amount - r.returned_amount), 0)
            FROM work_act_receipt r
            JOIN work_act wa ON wa.id = r.work_act_id
            WHERE wa.project_id = :projectId
              AND wa.status = 'SIGNED'
              AND r.itemized = false
            """, nativeQuery = true)
    BigDecimal sumSignedActReceipts(@Param("projectId") UUID projectId);

    /** The same sum limited to acts signed no later than {@code asOf} — the «ДОВІДКОВО» block of an
     *  already-signed act must not grow when a later act is signed (review B-77). */
    @Query(value = """
            SELECT COALESCE(SUM(r.amount - r.returned_amount), 0)
            FROM work_act_receipt r
            JOIN work_act wa ON wa.id = r.work_act_id
            WHERE wa.project_id = :projectId
              AND wa.status = 'SIGNED'
              AND wa.signed_at <= :asOf
              AND r.itemized = false
            """, nativeQuery = true)
    BigDecimal sumSignedActReceiptsAsOf(@Param("projectId") UUID projectId,
                                        @Param("asOf") java.time.Instant asOf);

    /**
     * Every act receipt in a period whose money left the MASTER's pocket and is recorded nowhere
     * else (review B-33) — the act-side half of
     * {@code ProjectReceiptRepository.findOutOfPocketByOwnerAndPeriod}.
     *
     * <p>Signed acts only: an unsigned act is a draft bill, and the money on it is re-billed paper
     * the master may still delete. {@code receipts_to_expenses = false} is the whole point — with
     * the flag ON, {@code ActAddendumCreator} already posted each receipt as an
     * {@code object_expenses} row, which «Мої гроші» reads anyway; only with it OFF is this the sole
     * record of the spend.</p>
     *
     * <p>The {@code NOT EXISTS} is the V134 twin check. A slip photographed at the till AND attached
     * to an act is ONE payment, and {@code ActReceiptReconciler} stamped the object row with this
     * act's id at sign time; without this clause the same money would be counted once here and once
     * as an out-of-pocket object receipt. A row with no fiscal identity matches nothing and is
     * therefore kept — «no identity» is not «a twin» (B-21) — unless it was TAKEN from the object
     * receipt ({@code sourceProjectReceiptId}, V235): the same rule as {@code ReceiptTwins}.</p>
     *
     * <p>Itemized receipts (the legacy flag) are deliberately NOT filtered out: that flag decides how
     * the CLIENT is billed, and this query asks what the master spent — the same reasoning
     * {@code ActAddendumCreator.postReceiptExpenses} already follows. A fully returned receipt
     * (V115) cost nothing and is skipped.</p>
     */
    @Query("""
            SELECT r FROM WorkActReceipt r JOIN FETCH r.workAct wa JOIN FETCH wa.project
            WHERE wa.userId = :ownerId
              AND (:projectId IS NULL OR wa.project.id = :projectId)
              AND (:projectId IS NOT NULL OR wa.project.sample = false)
              AND wa.status = com.majstr.backend.entity.WorkActStatus.SIGNED
              AND wa.receiptsToExpenses = false
              AND r.amount - r.returnedAmount > 0
              AND NOT EXISTS (SELECT pr.id FROM ProjectReceipt pr
                              WHERE pr.billedOnActId = wa.id
                                AND ((pr.fiscalFn = r.fiscalFn AND pr.fiscalId = r.fiscalId)
                                     OR pr.id = r.sourceProjectReceiptId))
              AND r.createdAt >= :fromTs AND r.createdAt < :toTs
            ORDER BY r.createdAt DESC
            """)
    List<WorkActReceipt> findOutOfPocketByOwnerAndPeriod(@Param("ownerId") UUID ownerId,
                                                         @Param("fromTs") Instant fromTs,
                                                         @Param("toTs") Instant toTs,
                                                         @Param("projectId") UUID projectId);

    /** Every stored photo of this object's ACT receipts, for the same reason as the object ones
     *  (B-26) — the act rows cascade through the project and take the keys with them. */
    @Query("""
            SELECT r.storageKey FROM WorkActReceipt r
            WHERE r.workAct.project.id = :projectId
            """)
    List<String> findStorageKeysByProjectId(@Param("projectId") UUID projectId);

    /** The stored photos of ONE act's receipts, for an act delete. Keys only: a loaded receipt row
     *  would still point at the act being removed, and Hibernate refuses that flush. */
    @Query("""
            SELECT r.storageKey FROM WorkActReceipt r
            WHERE r.workAct.id = :actId
            """)
    List<String> findStorageKeysByWorkActId(@Param("actId") UUID actId);

    /**
     * Every SIGNED act of the master that bills receipts, with what they bill (paid less returned),
     * oldest signature first — the material the client's «на матеріал» money is applied to,
     * act by act ({@code MaterialRefundSplit.toActs}). Row: project id, act id, act number,
     * signed at, sum.
     */
    @Query("""
            SELECT wa.project.id, wa.id, wa.number, wa.signedAt, SUM(r.amount - r.returnedAmount)
            FROM WorkActReceipt r JOIN r.workAct wa
            WHERE wa.userId = :ownerId
              AND (:projectId IS NULL OR wa.project.id = :projectId)
              AND (:projectId IS NOT NULL OR wa.project.sample = false)
              AND wa.status = com.majstr.backend.entity.WorkActStatus.SIGNED
              AND r.itemized = false
            GROUP BY wa.project.id, wa.id, wa.number, wa.signedAt
            HAVING SUM(r.amount - r.returnedAmount) > 0
            ORDER BY wa.signedAt ASC, wa.id ASC
            """)
    List<Object[]> sumSignedActReceiptsByActForOwner(@Param("ownerId") UUID ownerId,
                                                     @Param("projectId") UUID projectId);

    /** The billed receipts of these acts, oldest first — the rows an act that posts no expenses
     *  shows in «Мої гроші», and so what the client's material money is spread over there. */
    @Query("""
            SELECT r FROM WorkActReceipt r
            WHERE r.workAct.id IN :actIds
              AND r.itemized = false
              AND r.amount - r.returnedAmount > 0
            ORDER BY r.createdAt ASC, r.id ASC
            """)
    List<WorkActReceipt> findBilledByWorkActIds(@Param("actIds") java.util.Collection<UUID> actIds);
}
