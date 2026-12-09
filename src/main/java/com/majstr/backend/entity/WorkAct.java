package com.majstr.backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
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
 * A work act (Акт виконаних робіт) — a document built from a signed estimate's positions, signed
 * separately by the client (acts iteration). Its line items ({@link WorkActItem}) are frozen copies
 * so the act reads identically after the underlying estimate is edited or deleted.
 */
@Entity
@Table(name = "work_act")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(of = "id")
public class WorkAct {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    /** The master (owner). Numbering is continuous per this user; UNIQUE(user_id, number). */
    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "project_id", nullable = false, updatable = false)
    private Project project;

    /** Display number («7» or «7/2026», per {@link User#getActNumberFormat()}). */
    @Column(name = "number", nullable = false, length = 20)
    private String number;

    /** Optional stage name («Штукатурні роботи») — how masters actually label interim acts. Shown
     *  after the number in the list, the PDF heading and the portal; frozen by signing. */
    @Column(name = "title", length = 120)
    private String title;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 20)
    private WorkActKind kind;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private WorkActStatus status;

    @Column(name = "issued_at", nullable = false)
    private LocalDate issuedAt;

    /** The period this act covers — both mandatory, separate from {@link #issuedAt}. */
    @Column(name = "period_from", nullable = false)
    private LocalDate periodFrom;

    @Column(name = "period_to", nullable = false)
    private LocalDate periodTo;

    @Column(name = "place", length = 120)
    private String place;

    @Column(name = "contract_ref", length = 255)
    private String contractRef;

    @Column(name = "note", columnDefinition = "text")
    private String note;

    /** Editor preference, persisted per act: when off, the PWA hides MATERIAL estimate lines from
     *  the act editor AND excludes them from the saved lines/totals (WYSIWYG — review fix). The
     *  PDF/portal render whatever lines the act actually holds, so they need no filter of their own. */
    @Builder.Default
    @Column(name = "show_materials", nullable = false)
    private boolean showMaterials = true;

    @Builder.Default
    @Column(name = "show_cumulative", nullable = false)
    private boolean showCumulative = true;

    /** On signing, post each attached receipt as a MATERIALS/RECEIPT {@code object_expense}.
     *
     *  <p>The javadoc here used to point at an expense-journal screen and at «Прибуток» on the
     *  object; both are gone (review B-85). What the flag still decides is real: an
     *  {@code object_expense} is what «Мої гроші» reads on the expense side, so with the flag OFF
     *  the act's receipts are money the master paid out that his own month never sees. ON is the
     *  default for exactly that reason, and the one case for OFF is a master who records the same
     *  purchase as an object receipt marked «це моя витрата» (V129) — then it is already there. */
    @Builder.Default
    @Column(name = "receipts_to_expenses", nullable = false)
    private boolean receiptsToExpenses = true;

    /** PDF-appendix-only toggle (master feedback): whether «ДОДАТОК: ФОТО ЧЕКІВ» pages render.
     *  The receipts MONEY table always does (it explains «До сплати»), and the portal always shows
     *  the photos. Frozen by signing like everything else. */
    @Builder.Default
    @Column(name = "show_receipt_photos", nullable = false)
    private boolean showReceiptPhotos = true;

    /** Advances to net off against this act's total (→ «До сплати»). */
    @Column(name = "advance_offset", precision = 15, scale = 2)
    private BigDecimal advanceOffset;

    /** Reserved (гарантійне утримання) — no UI yet, laid in for later. */
    @Column(name = "retention_percent", precision = 5, scale = 2)
    private BigDecimal retentionPercent;

    @Column(name = "sent_at")
    private Instant sentAt;

    @Column(name = "signed_at")
    private Instant signedAt;

    @Column(name = "signer_name", length = 255)
    private String signerName;

    @Column(name = "signer_phone", length = 50)
    private String signerPhone;

    @Column(name = "signer_ip", length = 64)
    private String signerIp;

    @Column(name = "signer_user_agent", length = 512)
    private String signerUserAgent;

    /** True when the master signed on the client's behalf via the offline path (no signer_ip/UA). */
    @Builder.Default
    @Column(name = "signed_offline", nullable = false)
    private boolean signedOffline = false;

    /** Tamper-evidence stamp set at signing. Since V150 the SHA-256 of the stored snapshot (B-76);
     *  before it, of PDF bytes no render could reproduce — left as stored. */
    @Column(name = "doc_hash", length = 64)
    private String docHash;

    /** The snapshot this signature froze (V150, B-76); null for a document signed before it,
     *  which keeps rendering live. */
    @Column(name = "signed_document_id")
    private UUID signedDocumentId;

    /** The auto-created «Додаткові роботи до акта № N» estimate, if this act was signed with
     *  additional positions. {@code ON DELETE SET NULL}. */
    @Column(name = "addendum_estimate_id")
    private UUID addendumEstimateId;

    /** When the master turned this SIGNED FINAL act into an interim one (V236) — the signed snapshot
     *  still says FINAL; only the act's role on the object changed. Null otherwise. */
    @Column(name = "final_reverted_at")
    private Instant finalRevertedAt;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        if (id == null) {
            id = UUID.randomUUID();
        }
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
        if (status == null) {
            status = WorkActStatus.DRAFT;
        }
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
