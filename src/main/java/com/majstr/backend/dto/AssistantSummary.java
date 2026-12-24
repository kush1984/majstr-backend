package com.majstr.backend.dto;

import java.math.BigDecimal;

/**
 * The home card's line (2026-12-24): «Грудень: N цін клієнтам, забутого додано на X ₴».
 *
 * @param monthSent  prices «Помічник» made that went to a client this month (the training sample never counts)
 * @param monthAdded what accepted FORGOT / CHEAP hints added to them, lines still in the estimate
 * @param triedAny   «Помічник» ever made a price for him (the example too) — «Спробувати на прикладі» is gone then
 */
public record AssistantSummary(long monthSent, BigDecimal monthAdded, boolean triedAny) {}
