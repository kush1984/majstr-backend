package com.majstr.backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One receipt or invoice attached to a {@link WorkAct} — a label, an amount typed by the master and
 * (optionally) a photo of the paper (act-receipts iteration). Materials the master bought and
 * re-bills on the act; the line items on the paper are deliberately NOT parsed — the master's own
 * request was «чек 1 — сума, чек 2 — сума, разом».
 *
 * <p>The photo is an ACT-OWNED copy in storage, never a reference to a {@code ProjectPhoto}: an act
 * is a frozen document, so deleting an object photo must not change what a signed act shows — or
 * break its {@code doc_hash}, which covers the receipts block.</p>
 */
@Entity
@Table(name = "work_act_receipt")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(of = "id")
public class WorkActReceipt {

    /**
     * Optimistic lock (review B-80). A PATCH that read this row before a concurrent sign committed
     * wrote the whole entity back and reset {@code billed_on_act_id} to NULL — the V134 stamp that
     * is the only thing keeping one paper from being billed twice. The loser is now a 409.
     *
     * <p><b>A WRAPPER, and that is the second half of the fix</b> (review B-43). These rows carry a
     * CLIENT-assigned id, so {@code save()} could not tell a create from an update and went through
     * {@code em.merge}: a concurrent replay of the same queued receipt UPDATED the winner's row —
     * resetting {@code expense_id}, the fiscal identity and {@code billed_on_act_id} to builder
     * defaults — and the duplicate-key recovery in the service never ran, because no key was ever
     * violated. Spring Data reads a NULLABLE version attribute as «is this new?»: null means insert,
     * the insert collides, and the recovery that re-reads the winner's row finally fires.</p>
     */
    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "work_act_id", nullable = false, updatable = false)
    private WorkAct workAct;

    @Column(name = "label", nullable = false, length = 160)
    private String label;

    @Column(name = "amount", nullable = false, precision = 15, scale = 2)
    private BigDecimal amount;

    /**
     * How much of this receipt went back to the shop (V115). Leftover material the client does not
     * need is returned in part, against no document of its own — so this is a number on the purchase
     * receipt, never a second row.
     *
     * <p><b>Capped at {@link #amount} by a DB CHECK, and that cap is load-bearing:</b> every figure
     * downstream bills {@link #billedAmount()}, so a receipt can shrink to zero but never turn into
     * negative money in the ADDENDUM, the MATERIALS expense or «Прийнято актами».</p>
     */
    @Column(name = "returned_amount", nullable = false, precision = 15, scale = 2)
    @Builder.Default
    private BigDecimal returnedAmount = BigDecimal.ZERO;

    /** What the client is actually billed for this receipt: paid less returned. */
    public BigDecimal billedAmount() {
        BigDecimal returned = returnedAmount == null ? BigDecimal.ZERO : returnedAmount;
        return amount.subtract(returned);
    }

    /** The date printed on the receipt, if the master bothered to type it. */
    @Column(name = "issued_at")
    private LocalDate issuedAt;

    /** Act-owned storage key of the photo, or null when only an amount was entered. */
    @Column(name = "storage_key", length = 255, updatable = false)
    private String storageKey;

    /** The receipt's POSITIONS were recognized and carried into the act as its own lines (round 2):
     *  the photo stays as proof, but the amount is NOT billed a second time — excluded from «Разом
     *  за чеками»/payable, from the ADDENDUM rollup and from accepted-by-acts. The expense posting
     *  is the one place it still counts: the master's own spend is real either way. */
    @Builder.Default
    @Column(name = "itemized", nullable = false)
    private boolean itemized = false;

    /**
     * The printed fiscal identity of the paper, off its QR code (V134, review item B-04) — the same
     * two columns {@link ProjectReceipt} has carried since V129, so the two tables finally have a
     * comparable key and the same slip filed in both can be noticed.
     *
     * <p>Nullable and never a constraint: the photo is saved before anything is read off it, a
     * hand-written товарний чек has no identity at all, and a vision read never produces one.</p>
     */
    @Column(name = "fiscal_fn", length = 64)
    private String fiscalFn;

    @Column(name = "fiscal_id", length = 64)
    private String fiscalId;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    /**
     * The object receipt this paper was TAKEN from («Взяти з чеків обʼєкта», V235), or the one the master
     * confirmed as its twin. The link by id is what makes a paper without a fiscal QR one paper on both
     * sides — see {@code ReceiptTwins}. Nulled when the object receipt is deleted; the act row keeps its
     * own copy of everything.
     */
    @Column(name = "source_project_receipt_id")
    private UUID sourceProjectReceiptId;

    /** He answered «Ні, інший» to a possible twin (V235): never asked again. */
    @Column(name = "twin_dismissed", nullable = false)
    @Builder.Default
    private boolean twinDismissed = false;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        if (id == null) {
            id = UUID.randomUUID();
        }
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
