package com.majstr.backend.repository;

import com.majstr.backend.entity.BetaFeedback;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface BetaFeedbackRepository extends JpaRepository<BetaFeedback, UUID> {

    List<BetaFeedback> findTop200ByOrderByCreatedAtDesc();
}
