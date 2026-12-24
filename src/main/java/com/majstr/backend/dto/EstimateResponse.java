package com.majstr.backend.dto;

import com.majstr.backend.entity.EstimateKind;
import com.majstr.backend.entity.EstimateStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record EstimateResponse(
        UUID id,
        UUID projectId,
        String name,
        EstimateStatus status,
        LocalDate validUntil,
        String notes,
        /** What the applied bundle promised the client — the finish level and its tolerances.
         *  A snapshot taken when the bundle was applied (V121), null for an estimate built by
         *  hand. Read-only: there is no request field for it. */
        String qualityNote,
        Instant createdAt,
        Instant updatedAt,
        /** When the client signed it, null until then. Read-only; the editor shows it in the
         *  next-step block. */
        Instant signedAt,
        List<EstimateItemResponse> items,
        BigDecimal worksSubtotal,
        BigDecimal materialsSubtotal,
        BigDecimal total,
        /** Deposit paid up front (завдаток); null = none. */
        BigDecimal depositAmount,
        /** total − deposit, clamped at 0 (залишок). Equals total when no deposit. */
        BigDecimal balance,
        /** For a consolidated estimate: the ids of the estimates it was rolled up from (empty
         *  otherwise). Lets the client offer those sources' receipts when building the PDF. */
        List<UUID> sourceEstimateIds,
        /** «Бригаді / Твоя націнка» while the copy is still a draft, so the master sees what he is
         *  about to send BEFORE he sends it. Same figures the economy panel reports once it is
         *  signed, and null on anything but a markup duplicate. Owner-only: see
         *  {@link CrewMarginResponse}. */
        CrewMarginResponse crewMargin,
        /** REGULAR, or ADDENDUM — «Матеріали за чеками / Додатково до акта № N», written by a signed
         *  act. The editor reads it to drop «Створити акт»: those lines were accepted by that act. */
        EstimateKind kind,
        /** Why this SIGNED estimate cannot be reopened now, and what to do — null when it can (or
         *  is not signed). The editor shows it instead of offering a button that would refuse. */
        ReopenBlock reopenBlock,
        /** SIGNED by his «Погоджено усно» (V250), not by the client online — the editor says so. */
        boolean agreedOffline
) {
    /** Callers that build a response outside the agreement flow (tests, imports): not agreed offline. */
    public EstimateResponse(UUID id, UUID projectId, String name, EstimateStatus status, LocalDate validUntil,
                            String notes, String qualityNote, Instant createdAt, Instant updatedAt, Instant signedAt,
                            List<EstimateItemResponse> items, BigDecimal worksSubtotal, BigDecimal materialsSubtotal,
                            BigDecimal total, BigDecimal depositAmount, BigDecimal balance,
                            List<UUID> sourceEstimateIds, CrewMarginResponse crewMargin, EstimateKind kind,
                            ReopenBlock reopenBlock) {
        this(id, projectId, name, status, validUntil, notes, qualityNote, createdAt, updatedAt, signedAt, items,
                worksSubtotal, materialsSubtotal, total, depositAmount, balance, sourceEstimateIds, crewMargin, kind,
                reopenBlock, false);
    }
}
