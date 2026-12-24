package com.majstr.backend.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * «Скласти кошторис ›» from the measurements (iteration-assistant-3): the kinds of work he ticked and his answers; an
 * answer not sent takes the typical one. Every figure of the estimate is the server's — the measured elements, the
 * counts he confirmed. {@code markupMetres} is only a pre-fill for the chase and cable questions: the sum of the
 * electrical routes of the object's «Розмітка на фото», computed by the PWA with the markup's own geometry, shown
 * «з розмітки» and confirmed by his tap.
 */
public record AssistantSketchRequest(
        @NotNull UUID projectId,
        @NotEmpty @Size(max = 10) List<@NotBlank @Size(max = 20) String> trades,
        @Valid @Size(max = 40) List<Answer> answers,
        @DecimalMin("0") @DecimalMax("100000") BigDecimal markupMetres,
        /**
         * The attempt's id, made by the phone (deep review A4): a retry after a lost answer sends it again and gets the
         * same run back — one run, one estimate. Optional.
         */
        UUID id
) {
    public AssistantSketchRequest(UUID projectId, List<String> trades, List<Answer> answers, BigDecimal markupMetres) {
        this(projectId, trades, answers, markupMetres, null);
    }

    /** @param choice YES / NO or an option key; {@code number} a NUMBER answer; {@code rows} COUNTS / ROOMS */
    public record Answer(
            @NotBlank @Size(max = 40) String key,
            @Size(max = 255) String choice,
            @DecimalMin("0") @DecimalMax("100000") BigDecimal number,
            @Valid @Size(max = 600) List<Row> rows
    ) {}

    public record Row(
            @NotNull UUID room,
            @NotBlank @Size(max = 20) String what,
            @NotNull @Min(0) @Max(99) Integer n
    ) {}
}
