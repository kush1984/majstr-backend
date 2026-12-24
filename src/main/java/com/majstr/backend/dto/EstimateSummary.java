package com.majstr.backend.dto;

import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateKind;
import com.majstr.backend.entity.EstimateStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Lightweight view for list endpoints that returns estimates without
 * loading their items.
 */
public record EstimateSummary(
        UUID id,
        UUID projectId,
        String name,
        EstimateStatus status,
        LocalDate validUntil,
        Instant createdAt,
        Instant updatedAt,
        boolean countInEconomy,
        /**
         * Set when this estimate is a marked-up COPY of another. The list uses it to say what the
         * economy actually takes from it — «в економіку йде тільки націнка +15%» — because the
         * tick beside it means "counts", and without the note a master would reasonably read that
         * as the whole client total being his earnings. Null on an ordinary estimate.
         */
        BigDecimal markupPercent,
        /**
         * The estimate this one was copied from. The client needs the raw link, not a
         * {@code hasDuplicates} flag: it already holds the object's whole estimate list, so it can
         * see both sides of the pair from this alone — and the PARENT is the row that needs a note
         * saying its crew prices are not earnings.
         */
        UUID duplicatedFromId,
        /**
         * Set when this estimate was auto-reopened to DRAFT because a duplicate of it got signed
         * while it was still SIGNED — the id of that duplicate. The list uses it to show a "клієнт
         * підписав похідний" banner; the duplicate's own name is already in this same list (both
         * sides of the pair belong to the same project), so no extra lookup is needed here.
         */
        UUID supersededByEstimateId,
        /** REGULAR vs ADDENDUM (acts iteration). An ADDENDUM rollup is normally filtered out of the
         *  Кошториси list / pickers by the service, but the field rides along so a caller that does
         *  fetch one can attribute it to the act that spawned it. */
        EstimateKind kind,
        /** Sent by «Помічник» as text / PDF without a link (V247) — a DRAFT the client has seen. Null otherwise. */
        Instant textSentAt,
        /** SIGNED by his «Погоджено усно» (V250) — the list says «Погоджено усно», not «Підписано». */
        boolean agreedOffline
) {
    public static EstimateSummary from(Estimate estimate) {
        return new EstimateSummary(
                estimate.getId(),
                estimate.getProject().getId(),
                estimate.getName(),
                estimate.getStatus(),
                estimate.getValidUntil(),
                estimate.getCreatedAt(),
                estimate.getUpdatedAt(),
                estimate.isCountInEconomy(),
                estimate.getMarkupPercent(),
                estimate.getDuplicatedFromId(),
                estimate.getSupersededByEstimateId(),
                estimate.getKind(),
                estimate.getTextSentAt(),
                estimate.isAgreedOffline()
        );
    }
}
