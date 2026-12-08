package com.majstr.backend.dto;

import com.majstr.backend.entity.BetaFeature;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** «Написати відгук» from inside a beta feature (V233). */
public record BetaFeedbackRequest(
        @NotNull BetaFeature feature,
        @NotBlank @Size(max = 2000) String text
) {}
