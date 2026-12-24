package com.majstr.backend.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;

import java.math.BigDecimal;

/**
 * «Так» ({@code accept}) or «Лишити» on one «Друге око» hint (iteration-assistant-2b); {@code quantity} — the number he
 * changed on a «Схоже, забув» row before «Так» (null = as offered).
 */
public record AssistantHintDecisionRequest(
        boolean accept,
        @DecimalMin(value = "0.0", inclusive = false) @Digits(integer = 12, fraction = 3) BigDecimal quantity) {
}
