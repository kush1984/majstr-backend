package com.majstr.backend.dto;

import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.PercentBaseKind;
import com.majstr.backend.entity.Unit;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record EstimateItemRequest(
        @NotNull ItemType type,
        @NotBlank @Size(max = 255) String name,
        @Size(max = 100) String category,
        @NotNull Unit unit,
        /**
         * For {@code unit = PERCENT} this is THE PERCENT (10 = 10 %), not a count — and a
         * «% від кошторису» line may be NEGATIVE, which is a discount (-15 = −15 % off that subtotal).
         * Range is enforced in {@link #isQuantityUsable()} because it depends on the base: only a
         * TOTAL-base percent allows a minus, every other line must be positive (a «-3 шт» line is a
         * data-entry bug, not a discount).
         */
        @NotNull @Digits(integer = 12, fraction = 3) BigDecimal quantity,
        /**
         * Price per unit — or, on a {@code PERCENT} line with a {@link PercentBaseKind#MANUAL}
         * base, the base sum itself.
         *
         * <p>Relaxed from {@code @DecimalMin("0.01")} to zero-or-more: a percentage OF ANOTHER LINE
         * or OF THE TOTAL has no price at all, and the old rule would have rejected it with a
         * validation error the master could do nothing about. Since inline editing (2026-10-26) an
         * ordinary line may cost 0 too; only a manual-base «%» line still needs a price above zero
         * — see {@link #isUnitPriceUsable()}.</p>
         */
        @NotNull @PositiveOrZero
        @Digits(integer = 13, fraction = 2) BigDecimal unitPrice,
        @PositiveOrZero Integer sortOrder,
        /** Measurement elements the master picked for this line (selection memory). When
         *  present and {@code quantityManual} is false, the server recomputes {@code quantity}
         *  from these (authoritative, unit-checked) and ignores the sent quantity. */
        List<UUID> measurementRefs,
        /** True once the master edited the quantity by hand — then the sent quantity is kept
         *  and measurements don't overwrite it. */
        boolean quantityManual,
        /**
         * For a {@code PERCENT} line: what it is a percentage OF. Null elsewhere; a PERCENT line
         * that omits it is read as {@link PercentBaseKind#MANUAL}, which is the shape «%» already
         * had — the sum in the price column.
         */
        PercentBaseKind percentBaseKind,
        /**
         * The one line an older build measures a percentage against. Still read — an installed app
         * that has not updated, or its offline queue, sends this — and folded into
         * {@link #baseItemIds()}; a current build sends {@link #percentBaseItemIds} instead.
         */
        UUID percentBaseItemId,
        /**
         * The master's own comment on the line (V206). <b>Three-valued</b>: absent (null) leaves the
         * stored one alone — an inline price edit, or an older build replaying its queue, must not wipe
         * it; blank clears it; text sets it. Either way the line's library hint ({@code description})
         * goes: to the master the two are one comment.
         */
        @Size(max = 500) String note,
        /** Whether the client sees {@link #note}; null leaves it as is (a new line: visible). */
        Boolean noteVisible,
        /**
         * The lines this percentage is measured against ({@link PercentBaseKind#POSITION}), as the
         * sum of their amounts (V221), in the order he ticked them.
         *
         * <p>The server keeps only ORDINARY lines of the same estimate. That check is the only cycle
         * protection the feature needs: a percentage can never point at a percentage, so no cycle
         * can be built in the first place.</p>
         */
        @Size(max = 200) List<UUID> percentBaseItemIds,
        /**
         * The room of a consolidated estimate the line goes into (V232). <b>Three-valued</b>, like
         * {@link #note}: absent (null) leaves an edited line where it is — an older build, or its
         * offline queue, never sends it and must not pull lines out of their rooms; blank takes the
         * line out of any room; text puts it in that room. On a new line, null and blank are the same:
         * no room.
         */
        @Size(max = 255) String room
) {

    /** Every caller that names its base lines but not a room — the line stays where it is. */
    public EstimateItemRequest(ItemType type, String name, String category, Unit unit, BigDecimal quantity,
                               BigDecimal unitPrice, Integer sortOrder, List<UUID> measurementRefs,
                               boolean quantityManual, PercentBaseKind percentBaseKind, UUID percentBaseItemId,
                               String note, Boolean noteVisible, List<UUID> percentBaseItemIds) {
        this(type, name, category, unit, quantity, unitPrice, sortOrder, measurementRefs, quantityManual,
                percentBaseKind, percentBaseItemId, note, noteVisible, percentBaseItemIds, null);
    }

    /** Every caller that does not touch the comment — it stays as it is. */
    public EstimateItemRequest(ItemType type, String name, String category, Unit unit, BigDecimal quantity,
                               BigDecimal unitPrice, Integer sortOrder, List<UUID> measurementRefs,
                               boolean quantityManual, PercentBaseKind percentBaseKind, UUID percentBaseItemId) {
        this(type, name, category, unit, quantity, unitPrice, sortOrder, measurementRefs, quantityManual,
                percentBaseKind, percentBaseItemId, null, null);
    }

    /** A request naming at most one base line. */
    public EstimateItemRequest(ItemType type, String name, String category, Unit unit, BigDecimal quantity,
                               BigDecimal unitPrice, Integer sortOrder, List<UUID> measurementRefs,
                               boolean quantityManual, PercentBaseKind percentBaseKind, UUID percentBaseItemId,
                               String note, Boolean noteVisible) {
        this(type, name, category, unit, quantity, unitPrice, sortOrder, measurementRefs, quantityManual,
                percentBaseKind, percentBaseItemId, note, noteVisible, null);
    }

    /**
     * The base lines named, whichever field named them: the list when it is sent, else the single
     * id an older build sends. Duplicates dropped, order kept.
     */
    public List<UUID> baseItemIds() {
        if (percentBaseItemIds != null) {
            return percentBaseItemIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        }
        return percentBaseItemId == null ? List.of() : List.of(percentBaseItemId);
    }

    /**
     * A price of zero is only meaningful where nothing is priced per unit: a percentage measured
     * against another line or against the estimate's total.
     */
    /**
     * An ordinary line may cost 0 (owner ruling 2026-10-26, inline editing: an emptied price cell is
     * 0 and is saved — the same 0 a catalog or template line already arrives with); a negative is
     * refused by {@code @PositiveOrZero}. Only a «%» line measured against a hand-typed base
     * ({@link PercentBaseKind#MANUAL}) still needs that base above zero: its price IS the base.
     */
    @AssertTrue(message = "unitPrice must be greater than 0")
    public boolean isUnitPriceUsable() {
        if (unitPrice == null) {
            return true; // @NotNull already reports this one
        }
        boolean manualBasePercent = unit == Unit.PERCENT
                && (percentBaseKind == null || percentBaseKind == PercentBaseKind.MANUAL);
        return !manualBasePercent || unitPrice.compareTo(BigDecimal.ZERO) > 0;
    }

    /** A base line may only be named when the base actually is a line. */
    @AssertTrue(message = "percentBaseItemIds is only valid with percentBaseKind = POSITION")
    public boolean isBaseItemConsistent() {
        return baseItemIds().isEmpty() || percentBaseKind == PercentBaseKind.POSITION;
    }

    /**
     * How far a percent may swing depends on what it is a percent OF. «Від позиції» is a markup on a
     * single line — always positive. «Від кошторису» ({@link PercentBaseKind#TOTAL}) measures the
     * works- or materials-subtotal and MAY be negative — a minus is a discount off it. Zero is
     * meaningless either way, so it is rejected too. Every non-percent unit must be a positive count
     * (a «-3 шт» line is a data-entry bug, not a discount).
     */
    /**
     * An ordinary line's quantity may be 0 — «not counted yet», the state a bundle's lines are born
     * in and the board already shows (owner ruling 2026-10-26: an emptied quantity cell saves 0). A
     * negative quantity is still a data-entry bug. A «%» line keeps its rules: a percentage of 0 is
     * no line at all, and only a «% від кошторису» one may be negative (a discount).
     */
    @AssertTrue(message = "quantity must not be negative (a «%» line must not be 0; only a «% від кошторису» one may be negative)")
    public boolean isQuantityUsable() {
        if (quantity == null) {
            return true; // @NotNull already reports this one
        }
        if (unit == Unit.PERCENT) {
            return percentBaseKind == PercentBaseKind.TOTAL
                    ? quantity.compareTo(BigDecimal.ZERO) != 0
                    : quantity.compareTo(BigDecimal.ZERO) > 0;
        }
        return quantity.compareTo(BigDecimal.ZERO) >= 0;
    }

    /**
     * The AMOUNT must fit the column and the words (review B-85).
     *
     * <p>Both factors are bounded on their own — 12 integer digits of quantity, 13 of price — and
     * their product is not: {@code line_total NUMERIC(15,2)} overflows at 10¹³, which is a 500 on
     * save, and {@link com.majstr.backend.service.HryvniaInWords} stops at milliards, so the PDF's
     * «сума словами» would silently say less than the figure above it on anything bigger. A single
     * line is capped where both of those hold.</p>
     *
     * <p>A «%» line is excluded: its amount is derived from a base this request cannot see, and the
     * bound belongs on the lines the base is made of.</p>
     */
    @AssertTrue(message = "quantity × unitPrice must not exceed 999 999 999 999.99")
    public boolean isAmountWithinRange() {
        if (quantity == null || unitPrice == null || unit == Unit.PERCENT) {
            return true;
        }
        // 999 999 999 999.99, not 9 999 999 999 999.99 (review B-97): HryvniaInWords spells up to
        // milliards, and 1 000 000 000 000.00 printed «гривень 00 копійок» under the figure.
        return quantity.multiply(unitPrice).abs().compareTo(MAX_LINE_AMOUNT) <= 0;
    }

    /** The largest single line the PDF can still put into words. */
    public static final BigDecimal MAX_LINE_AMOUNT = new BigDecimal("999999999999.99");
}
