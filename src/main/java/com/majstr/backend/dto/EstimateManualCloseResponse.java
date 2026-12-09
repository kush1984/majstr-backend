package com.majstr.backend.dto;

import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.Unit;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * «Закрити позиції» (V236): one SIGNED estimate's quantity-bearing lines with what acts and the
 * master's own marks closed. Owner-only.
 *
 * <p>{@code objectAllClosed}: nothing is open on the whole object any more (every counted estimate,
 * acts and marks together) — the PWA then asks «Усе закрито — завершити обʼєкт?», unless
 * {@code objectCompleted} says it already is.</p>
 */
public record EstimateManualCloseResponse(
        UUID projectId,
        String estimateName,
        List<Line> lines,
        boolean objectAllClosed,
        boolean objectCompleted
) {
    public record Line(
            UUID estimateItemId,
            ItemType type,
            String name,
            String category,
            Unit unit,
            BigDecimal unitPrice,
            BigDecimal quantity,
            BigDecimal closedByActs,
            BigDecimal closedManually
    ) {}
}
