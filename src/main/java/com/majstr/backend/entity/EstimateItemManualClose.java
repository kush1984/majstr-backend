package com.majstr.backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * «Закрити позиції» (V236, iteration-final-act): how much of one estimate line the master marked done
 * himself, without a work act. Owner-only — it counts as done for the acts' remainder, the estimate's
 * «закрито» chip and the owner's economy, and is never shown to the client.
 *
 * <p>The line is held as a raw id, not an association, for the same reason as
 * {@link EstimateMaterialParam}: a mark is not an edit of the signed document, so it must never touch
 * the {@code Estimate} aggregate and its {@code @Version}. The FK cascades in the migration.</p>
 */
@Entity
@Table(name = "estimate_item_manual_close")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(of = "estimateItemId")
public class EstimateItemManualClose {

    @Id
    @Column(name = "estimate_item_id", nullable = false, updatable = false)
    private UUID estimateItemId;

    @Column(name = "quantity", nullable = false, precision = 15, scale = 3)
    private BigDecimal quantity;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
