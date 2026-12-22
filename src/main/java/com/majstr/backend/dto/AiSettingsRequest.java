package com.majstr.backend.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/** The USD → UAH rate the «🤖 ШІ-виклики» screen converts with (iteration-assistant-1-ai-calls). */
public record AiSettingsRequest(@NotNull @DecimalMin(value = "1") @DecimalMax(value = "1000") BigDecimal usdUah) {
}
