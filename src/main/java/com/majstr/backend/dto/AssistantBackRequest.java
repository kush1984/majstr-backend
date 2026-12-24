package com.majstr.backend.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** «Назад» to an earlier step (owner's fixes, 2026-12-23): Клієнту → Перевірка → Ціна. */
public record AssistantBackRequest(@NotNull @Pattern(regexp = "PRICE|CHECK") String step) {}
