package com.majstr.backend.dto;

import com.majstr.backend.entity.BetaFeature;

import java.time.Instant;
import java.util.UUID;

/** One beta note for the admin's «Від майстрів → Бета» tab: who wrote it, so the admin can call back. */
public record AdminBetaFeedbackRow(
        UUID id,
        UUID userId,
        String email,
        String fullName,
        BetaFeature feature,
        String text,
        Instant createdAt
) {}
