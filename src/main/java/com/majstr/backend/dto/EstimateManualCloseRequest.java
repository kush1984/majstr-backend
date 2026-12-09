package com.majstr.backend.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * «Закрити позиції» (V236): set how much of each listed estimate line the master closed himself.
 * {@code quantity} is the WHOLE manual mark for the line, not an increment; 0 removes it («відкрити
 * знову»). Lines not listed are left as they are.
 */
public record EstimateManualCloseRequest(
        @NotNull @Size(max = 1000) List<@Valid @NotNull Line> lines
) {
    public record Line(
            @NotNull UUID estimateItemId,
            @NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 3) BigDecimal quantity
    ) {}
}
