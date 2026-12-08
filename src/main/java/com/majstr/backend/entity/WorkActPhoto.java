package com.majstr.backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/**
 * An object photo the master put WITH an act (V234) — «Фото до акта». A link while the act is open; at
 * the signature the picture is copied into the signed document ({@code SignedSnapshot.ActPhoto}), and
 * these rows are never written again.
 */
@Entity
@Table(name = "work_act_photo")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(of = "id")
public class WorkActPhoto {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "work_act_id", nullable = false, updatable = false)
    private UUID workActId;

    @Column(name = "photo_id", nullable = false, updatable = false)
    private UUID photoId;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;
}
