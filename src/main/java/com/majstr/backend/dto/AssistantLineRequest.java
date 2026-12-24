package com.majstr.backend.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;

/** «Ціна»: a heard quantity corrected on its row (iteration-assistant-2b). */
public record AssistantLineRequest(@NotNull @Positive @DecimalMax("1000000") BigDecimal quantity) {}
