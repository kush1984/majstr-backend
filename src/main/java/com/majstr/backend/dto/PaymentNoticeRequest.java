package com.majstr.backend.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The client's «Я оплатив» off a portal (V217). The amount is what he says he sent — the master
 * records the money himself once it lands; the receipt, if any, comes as the multipart files.
 */
public record PaymentNoticeRequest(
        @NotNull @DecimalMin("0.01") @DecimalMax("999999999.99") @Digits(integer = 9, fraction = 2)
        BigDecimal amount,
        /** Optional: the portal already knows whose object it is. */
        @Size(max = 255) String authorName,
        @Size(max = 2000) String comment,
        /**
         * The submission's id, made by the page once per «Повідомити майстра» (deep review B4): a retry after a lost
         * answer sends it again and gets the first answer back — one notice, one reading, one payment. Optional.
         */
        UUID id
) {
    public PaymentNoticeRequest(BigDecimal amount, String authorName, String comment) {
        this(amount, authorName, comment, null);
    }
}
