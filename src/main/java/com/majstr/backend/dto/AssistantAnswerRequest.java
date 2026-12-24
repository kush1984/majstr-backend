package com.majstr.backend.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * The answer to one thing the assistant did not hear (iteration-assistant-2a): one number for the question's
 * {@code key}, or {@code skip} to leave the position out. Never a zero price. {@code remember} — a price for a work
 * not in his catalog is also written there (iteration-assistant-6; null = no).
 */
public record AssistantAnswerRequest(
        @NotBlank @Size(max = 40) String key,
        @DecimalMin(value = "0.0", inclusive = false) @Digits(integer = 12, fraction = 3) BigDecimal value,
        boolean skip,
        Boolean remember) {

    public AssistantAnswerRequest(String key, BigDecimal value, boolean skip) {
        this(key, value, skip, null);
    }
}
