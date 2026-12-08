package com.majstr.backend.repository;

import com.majstr.backend.entity.PhotoMarkup;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PhotoMarkupRepository extends JpaRepository<PhotoMarkup, UUID> {

    Optional<PhotoMarkup> findByPhotoId(UUID photoId);

    List<PhotoMarkup> findByPhotoIdIn(Collection<UUID> photoIds);

    /** Every composite of this object's photos, read BEFORE a delete whose cascade takes the rows. */
    @Query("""
            SELECT m.compositeKey FROM PhotoMarkup m, ProjectPhoto p
            WHERE m.photoId = p.id AND p.projectId = :projectId AND m.compositeKey IS NOT NULL
            """)
    List<String> findCompositeKeysByProjectId(@Param("projectId") UUID projectId);
}
