package com.majstr.backend.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * «Взяти з чеків обʼєкта» (iteration-receipt-link): take one of the object's receipts into the act. The
 * act gets a copy BY VALUE — label, sum, date, fiscal code, and its own copy of the photo — linked by id,
 * so the same paper is one paper on both sides even without a QR.
 */
public record WorkActReceiptFromObjectRequest(@NotNull UUID projectReceiptId) {
}
