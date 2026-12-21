package com.majstr.backend.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * A public calculator's answer: the buying lines exactly as the app's «Матеріали» screen builds
 * them (quantity, unit, packages and the per-position explanation in {@code sources}), the
 * allowance applied, and the questions still unanswered — {@code PERIMETER} when a ceiling's
 * perimeter was not given. {@code geometry} — what the concrete and block pages computed from the
 * sizes (null on the others).
 */
public record PublicMaterialCalcResponse(
        List<CalculatedMaterialLine> materials,
        BigDecimal wastePercent,
        List<String> missing,
        Geometry geometry
) {
    /**
     * {@code area} — the walls' m² without the openings; {@code volume} — the concrete's m³ by the sizes (no
     * allowance) or the walls' m³; {@code blocks} — pieces of the visitor's block, from the block m³ the norm
     * buys WITH its allowance (not from the m³ rounded up for buying).
     */
    public record Geometry(BigDecimal area, BigDecimal volume, Integer blocks) {}
}
