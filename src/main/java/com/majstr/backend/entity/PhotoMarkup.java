package com.majstr.backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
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

import java.time.Instant;
import java.util.UUID;

/**
 * The markup over one object photo (V233, iteration-photo-markup): a vector layer the PWA owns, and
 * the composite it rendered for the client. The photo itself is never changed. One per photo; it goes
 * with the photo by the FK cascade, and its composite blob after the row (StorageCleanup).
 */
@Entity
@Table(name = "photo_markup")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(of = "id")
public class PhotoMarkup {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "photo_id", nullable = false, updatable = false)
    private UUID photoId;

    /** The PWA's JSON document, as sent. The server checked its outer shape and size only. */
    @Column(name = "layer", nullable = false)
    private String layer;

    /** «Приховані роботи»: the composite carries a stamp with the date, the object and the master. */
    @Column(name = "hidden_works", nullable = false)
    private boolean hiddenWorks;

    /** What the client sees in place of the photo; null until one was uploaded. */
    @Column(name = "composite_key")
    private String compositeKey;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void prePersist() {
        if (id == null) {
            id = UUID.randomUUID();
        }
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = Instant.now();
    }
}
