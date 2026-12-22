package com.majstr.backend.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * A new price row for one model (iteration-assistant-1-ai-calls): USD per million tokens, audio per minute.
 * A price is never edited in place — a new row with its own {@code validFrom} (blank = now) replaces it from then on.
 */
public record AiModelPriceRequest(
        @NotBlank @Size(max = 20) String provider,
        @NotBlank @Size(max = 80) String model,
        @NotNull @DecimalMin("0") BigDecimal inputPerMtok,
        @NotNull @DecimalMin("0") BigDecimal outputPerMtok,
        @NotNull @DecimalMin("0") BigDecimal cachedPerMtok,
        @NotNull @DecimalMin("0") BigDecimal cacheWritePerMtok,
        @NotNull @DecimalMin("0") BigDecimal audioPerMinute,
        Instant validFrom,
        @Size(max = 255) String note) {
}
