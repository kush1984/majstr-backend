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
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "projects")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(of = "id")
public class Project {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_id", nullable = false, updatable = false)
    private User owner;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "client_id")
    private Client client;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    /** Optional since V192; documents print no «Адреса» line while it is empty. */
    @Column(name = "address", length = 512)
    private String address;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 50)
    private ProjectStatus status;

    /** Set when status enters COMPLETED, cleared when it leaves. Drives the "completed this month" metric. */
    @Column(name = "completed_at")
    private Instant completedAt;

    /** Lifetime counters: how many estimates were ever created / deleted in this
     *  object. Never decremented — they reveal churn (delete→create) that the
     *  concurrent FREE cap can't see. Admin-only visibility; no gate today. */
    @Column(name = "estimates_created", nullable = false)
    @Builder.Default
    private int estimatesCreated = 0;

    @Column(name = "estimates_deleted", nullable = false)
    @Builder.Default
    private int estimatesDeleted = 0;

    /** The client's page shows «Зведення» after the positions, not at the top (V202). The master's choice. */
    @Column(name = "portal_summary_at_bottom", nullable = false)
    @Builder.Default
    private boolean portalSummaryAtBottom = false;

    /** The training sample (V197): outside the cap, freely deleted, read by no metric. Set once, at creation. */
    @Column(name = "sample", nullable = false, updatable = false)
    @Builder.Default
    private boolean sample = false;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** Took one of the FREE cap's slots (V230): every manual create not paid for, and a transferred
     *  object made while a slot was free. {@code ObjectWriteGuard} keeps the first of THESE writable on
     *  FREE. Set once, at creation. */
    @Column(name = "counts_in_cap", nullable = false, updatable = false)
    @Builder.Default
    private boolean countsInCap = false;

    /** Set when «Перенести в Majstr» created this object (V201): it takes a FREE slot only while one is
     *  free (V230, {@link #countsInCap}). */
    @Column(name = "transferred_at", updatable = false)
    private Instant transferredAt;

    /** Paid for with a one-off object credit (V214): PRO's per-object limits and the logo on its
     *  PDFs, never the AI features. Set at creation, or later when a view-only object is unlocked with
     *  a credit (iteration-read-only-objects); never cleared. */
    @Column(name = "paid_at")
    private Instant paidAt;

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
            status = ProjectStatus.DRAFT;
        }
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
