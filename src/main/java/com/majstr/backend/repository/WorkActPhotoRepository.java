package com.majstr.backend.repository;

import com.majstr.backend.entity.WorkActPhoto;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface WorkActPhotoRepository extends JpaRepository<WorkActPhoto, UUID> {

    List<WorkActPhoto> findByWorkActIdOrderBySortOrderAsc(UUID workActId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM WorkActPhoto p WHERE p.workActId = :workActId")
    void deleteByWorkActId(@Param("workActId") UUID workActId);
}
