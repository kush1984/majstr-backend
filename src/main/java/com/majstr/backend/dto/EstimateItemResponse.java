package com.majstr.backend.dto;

import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.PercentBaseKind;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.MeasurementRefs;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.entity.Unit;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.UUID;

public record EstimateItemResponse(
        UUID id,
        ItemType type,
        String name,
        String category,
        /**
         * Snapshot of the position's trade at add time (V125). Null for a line the master typed
         * himself (no catalog source) or an ADDENDUM row (off-estimate act work). The estimate
         * board / portal render a trade badge on category headers only when the estimate carries
         * ≥ 2 distinct non-null trades — a NULL row does not count as a "trade".
         */
        Trade trade,
        /**
         * Plain-words explanation of the position, frozen onto the line when it was added from the
         * catalog (V119). The client reads the estimate in the portal and in the PDF, and a name
         * like «Підготовка ГКЛ під фарбування · Q4 (еліт)» says nothing to him on its own. Null
         * for a line the master wrote himself.
         */
        String description,
        Unit unit,
        BigDecimal quantity,
        BigDecimal unitPrice,
        BigDecimal lineTotal,
        int sortOrder,
        /** Measurement elements this line's quantity was summed from (empty = none) —
         *  drives the "Вибрати з замірів" pre-selection. */
        List<UUID> measurementRefs,
        /** True when the master edited the quantity by hand — drives the overwrite warning. */
        boolean quantityManual,
        /**
         * For a {@code PERCENT} line: what it is a percentage OF — MANUAL / POSITION / TOTAL.
         * Null on every other line. The client needs it to word the row («10 % від «Шафа»») and to
         * preselect the right base in the editor.
         */
        PercentBaseKind percentBaseKind,
        /**
         * The first base line, for an installed app that has not updated yet (it reads one base);
         * a current build reads {@link #percentBaseItemIds}.
         */
        UUID percentBaseItemId,
        /** The lines this percentage is measured against ({@code POSITION}, V221); empty otherwise. */
        List<UUID> percentBaseItemIds,
        /**
         * The live link is off — the master typed the amount himself, or the base was deleted. The
         * row keeps its last computed amount and the screen offers to re-attach it.
         */
        boolean baseDetached,
        /**
         * Snapshot of what a FROZEN percent line meant before consolidation — the signed percent,
         * what it was a share of, and the source estimate's name. Null on every other line (a
         * detached-but-not-frozen line, e.g. a deleted POSITION base, has no origin snapshot either
         * — {@code baseDetached} alone covers that case).
         */
        String baseOriginLabel,
        /**
         * How much of this line has already been closed by SIGNED work acts (acts iteration) — drives
         * the estimate board's «✓ закрито» / «40 / 136,5» chip. {@code null} when nothing is closed
         * or the estimate isn't SIGNED (only a signed estimate's lines can be closed by an act); a
         * DRAFT act never contributes, same rule as the running total.
         */
        BigDecimal closedByActs,
        /**
         * How much of this line the master marked done himself — «Закрити позиції» (V236). Owner-only,
         * like everything on this DTO; {@code null} when there is no mark or the estimate isn't SIGNED.
         */
        BigDecimal closedManually,
        /**
         * What this line cost in the estimate it was duplicated FROM — the crew's own price, or on
         * a PERCENT line the crew's own percent (V85). Null on an ordinary estimate and on a line
         * added to a copy afterwards.
         *
         * <p><b>Owner-only, and the one field here that must never leak.</b> It travels because the
         * editor recomputes «Бригаді / Твоя націнка» locally — the PWA is offline-first and cannot
         * wait for a server figure on a draft it is still editing. No public DTO tree may carry it:
         * {@code PublicEstimateView}, {@code PublicPortalView} and {@code PublicActView} each define
         * their own line record, and {@code PublicEstimateIsolationTest} fails the build if one of
         * them ever grows this name.</p>
         */
        BigDecimal sourceUnitPrice,
        /** The master's own comment (V206); null = none. */
        String note,
        /** Whether the client sees {@link #note}. */
        boolean noteVisible,
        /** The room of a consolidated estimate this line belongs to (V232); null = none. */
        String room
) {
    public static EstimateItemResponse from(EstimateItem item) {
        return from(item, null);
    }

    public static EstimateItemResponse from(EstimateItem item, BigDecimal closedByActs) {
        return from(item, closedByActs, null);
    }

    public static EstimateItemResponse from(EstimateItem item, BigDecimal closedByActs, BigDecimal closedManually) {
        // The STORED amount (V88), never recomputed here. A percentage of the estimate's own
        // subtotal cannot be derived from one row, and re-deriving on read is exactly how a signed
        // estimate would drift behind the client's back.
        BigDecimal lineTotal = item.getLineTotal() == null
                ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
                : item.getLineTotal();
        return new EstimateItemResponse(
                item.getId(),
                item.getType(),
                item.getName(),
                item.getCategory(),
                item.getTrade(),
                item.getDescription(),
                item.getUnit(),
                item.getQuantity(),
                item.getUnitPrice(),
                lineTotal,
                item.getSortOrder(),
                MeasurementRefs.parse(item.getMeasurementRefs()),
                item.isQuantityManual(),
                item.getPercentBaseKind(),
                item.getPercentBaseItemIds().isEmpty() ? null : item.getPercentBaseItemIds().get(0),
                List.copyOf(item.getPercentBaseItemIds()),
                item.isBaseDetached(),
                item.getBaseOriginLabel(),
                closedByActs,
                closedManually,
                item.getSourceUnitPrice(),
                item.getNote(),
                item.isNoteVisible(),
                item.getRoom()
        );
    }
}
