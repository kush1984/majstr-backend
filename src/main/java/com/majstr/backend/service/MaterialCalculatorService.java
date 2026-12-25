package com.majstr.backend.service;

import com.majstr.backend.dto.CalculatedMaterialLine;
import com.majstr.backend.dto.CalculatedMaterialRow;
import com.majstr.backend.dto.MaterialApplyRequest;
import com.majstr.backend.dto.MaterialAvailabilityResponse;
import com.majstr.backend.dto.MaterialCalculationResponse;
import com.majstr.backend.dto.MaterialCoverage;
import com.majstr.backend.dto.MaterialLineRequest;
import com.majstr.backend.dto.MaterialParamsRequest;
import com.majstr.backend.dto.MaterialSourceLine;
import com.majstr.backend.dto.MissingParameter;
import com.majstr.backend.dto.NormPosition;
import com.majstr.backend.dto.PerPositionAnswers;
import com.majstr.backend.dto.PositionMatch;
import com.majstr.backend.dto.ShoppingListResponse;
import com.majstr.backend.dto.StoredMaterialParams;
import com.majstr.backend.dto.TileLayoutRequest;
import com.majstr.backend.dto.TileLayoutView;
import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.EstimateTileLayout;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.MasterMaterialPref;
import com.majstr.backend.entity.Material;
import com.majstr.backend.entity.MaterialNorm;
import com.majstr.backend.entity.MaterialNormAlias;
import com.majstr.backend.entity.MaterialPrefKey;
import com.majstr.backend.entity.NormBasis;
import com.majstr.backend.entity.PercentBaseKind;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.exception.TileLayoutValidationException;
import com.majstr.backend.repository.EstimateItemRepository;
import com.majstr.backend.repository.MasterMaterialPrefRepository;
import com.majstr.backend.repository.MaterialNormRepository;
import com.majstr.backend.repository.MaterialRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.Locale;

/**
 * «Скільки матеріалу купити» — the estimate's works turned into a buying list (V127).
 *
 * <p><b>Nothing here is stored.</b> The calculation runs on every request, so a corrected quantity
 * in the estimate is simply reflected the next time the master opens the screen. It becomes durable
 * only when he sends it to the shopping list or into the estimate as MATERIAL lines.</p>
 *
 * <p>Four rules, each of which has silently broken this feature in an earlier draft:</p>
 * <ol>
 *   <li><b>A unit is never converted.</b> A norm is written in the POSITION's unit, so a per-м.п.
 *       position multiplies a per-м.п. norm. 15 of the 56 DRYWALL positions are LINEAR_METER and an
 *       earlier draft ran a per-m² norm against them — no error, just far too much material.</li>
 *   <li><b>A quantity the master typed is never reinterpreted.</b> No doubling for the second face
 *       of a partition, no inferred layer count: he entered the figure, we use it. The norms are
 *       written on that basis (see the V127 preamble), so board, frame and tape all measure the
 *       same thing.</li>
 *   <li><b>Only a buying decision is counted.</b> A PERCENT surcharge, a material the master already
 *       listed, and a line whose quantity is still 0 are none of them — a price-list row
 *       («Штукатурні роботи (від) — 0 м²») would otherwise buy 0 of something and name a trade
 *       nobody is buying for. What WAS counted is named by trade in {@link MaterialCoverage}; what
 *       was not stays silent (master's ruling, 2026-09-11).</li>
 *   <li><b>The POSITION's trade decides which norms may answer.</b> A norm applies when its trade is
 *       the position's, or when the position names no trade at all ({@code estimate_items.trade} is
 *       nullable by design, V125). An earlier draft fell back to (name, unit) alone whenever the
 *       trade missed, and on the master's own estimate — one drywall line, «Вирізка отворів»,
 *       among 38 painter and tiling ones — that sold him картон, ґрунтовка and шпаклівка off the
 *       МАЛЯРНІ positions: «оце все з малярки не має взагалі попадати» (his ruling, 2026-09-11).
 *       A norm filed under no trade at all still answers for anyone — see {@link #normsFor}.</li>
 * </ol>
 *
 * <p><b>Three figures are ASKED FOR, never derived</b> (see {@link NormBasis}). The room's
 * {@link NormBasis#PERIMETER} is one number for the whole estimate — one room, one perimeter. A
 * короб's {@link NormBasis#SECTION} is one number PER POSITION (V131): a короб is sold by the м.п.
 * of its length and sheathed by the розгортка of a box the position name does not describe, and a
 * прямий короб, a радіусний one and a ніша in the same estimate are three different boxes. One
 * section for all of them would be silently wrong for two — so each asks separately, and until it
 * is answered the position's SECTION materials are reported as missing parameters and left out.
 * A layer's {@link NormBasis#THICKNESS} in millimetres is the third, asked per POSITION for the
 * same reason and answered the same way (V137) — plaster, screed and levelling compound are sold
 * per m² per mm, so the millimetres ARE the bill. Unlike a розгортка a thickness has an honest
 * suggestion, which rides the ask as {@link MissingParameter#suggested()} to be PRE-FILLED and
 * still visible; nothing is ever applied on the master's behalf. All three are REMEMBERED, on the
 * estimate and not on the device — {@code MaterialParamService}, V142 — so the second device he
 * opens the same estimate on knows them; this read path merges them under the request's own.</p>
 *
 * <p><b>Two habits rescale a shipped coefficient</b> — {@code PAINT_COVERAGE} × {@code PAINT_COATS}
 * for paint and {@code TILE_JOINT_MM} for grout (see {@link #coefficient}). Both are properties of
 * the MASTER, both scale their material linearly, and the scaled figure is what the arithmetic line
 * on screen reports — a coefficient he cannot see is a number he cannot check. V126 shipped four
 * further keys that were properties of the WORK, and V137 deleted them: the catalog already names
 * the tile format and the plaster bound, and one answer per master is wrong for the bathroom that
 * mixes 300×300 on the floor with 600×1200 on the wall.</p>
 *
 * <p>A master may correct a coefficient, and his correction is a norm of his own that HIDES the
 * shipped one — see {@link #preferOwn} and {@code MaterialNormService}. It is resolved on the read
 * path, per norm, so one edited figure never costs him the rest of the shipped set.</p>
 */
@Service
@RequiredArgsConstructor
public class MaterialCalculatorService {

    /** Applied when neither the request nor the master's own preference says otherwise. */
    static final BigDecimal DEFAULT_WASTE_PERCENT = BigDecimal.TEN;
    static final BigDecimal MAX_WASTE_PERCENT = new BigDecimal("100");

    /** Quantity precision on the way out; the buying figure itself is always a whole unit. */
    private static final int SCALE = 3;
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal MM2_PER_M2 = new BigDecimal("1000000");

    /** The one material whose packaging a master parameter overrides — see {@link #sheetArea}.
     *  Matched EXACTLY: {@code GKL_SHEET_ARCH} is a different product with its own package, and a
     *  habit about flat sheets says nothing about an arched one. */
    private static final String GKL_SHEET_CODE = "GKL_SHEET";

    /**
     * The two materials a master's HABIT rescales, and the figures the shipped norms were written
     * against (V137). They are matched by material code, not by norm, so a coefficient corrected in
     * a later migration keeps scaling with his answer instead of quietly falling out of it.
     *
     * <p>A prefix for paint — {@code PAINT_INTERIOR}, {@code PAINT_CEILING} and V138's
     * {@code PAINT_FACADE} are all spread by the same hand — and an exact code for grout, which is
     * the only material a joint width governs. The habit is applied as a RATIO, which is what lets
     * it cross a facade norm written against a different base (≈5,7 м²/л — V138's 0,35 л/м² over two
     * coats — not 9): a master who covers a third more than we assume covers a third more out there
     * too. Adhesive, primer and putty do not scale with either: they are consumed per m2 of surface,
     * and their own habit is a thickness, which the POSITION now answers.</p>
     *
     * <p><b>{@code ENAMEL_WOOD} and {@code VARNISH_CLEAR} are deliberately OUT</b> (review B-49
     * asked for this to be decided rather than fall out of a prefix). {@code PAINT_COVERAGE} is the
     * master's answer about HIS WALL PAINT, and an enamel or a clear varnish is a different product
     * with a coverage of its own — V138 wrote 0,22 and 0,20 л/м² for them over two coats of ~9 and
     * ~10 м²/л, figures read off enamel and varnish data sheets, not off his wall. Rescaling them by
     * how far he spreads emulsion would answer a question he was never asked. If a master's own
     * figure for enamel ever matters, it is a second habit, not a reuse of this one.</p>
     */
    private static final String PAINT_CODE_PREFIX = "PAINT_";
    private static final String GROUT_CODE = "TILE_GROUT";

    /** The tile itself, one material per format packaged by the piece (V171). */
    private static final String CERAMIC_TILE_PREFIX = "CERAMIC_TILE_";

    /**
     * A laid-out format the library does not ship (300×500, 200×1200): a material built for the
     * calculation and never stored — its id is derived from the format, so two custom formats are two
     * lines and the same one on two lines is one. On the buying list it is a row by NAME
     * (`material_id` NULL), «Плитка 300×500 мм» (iteration-tile-layout, stage 2).
     */
    static final String CUSTOM_TILE_CODE = "CERAMIC_TILE_CUSTOM";

    /**
     * A diagonal course needs more tile however carefully it is cut — the same 1,05 V147 wrote for
     * diagonal laminate, one figure for both coverings ({@code PublicMaterialCalculatorIntegrationTest}
     * pins that the two agree). Laminate has a diagonal POSITION of its own; tile is priced as a «%»
     * line riding on the format position, so the figure lives here and scales only the tile of the
     * position that line points at.
     */
    public static final BigDecimal DIAGONAL_LAYOUT = new BigDecimal("1.05");

    /**
     * A herringbone course: the sources a buyer is told to follow ask 15–20 % over the area (BELK
     * Tile «minimum 15 %», Prime Tiling and Original Mission Tile «15–20 % / 18–20 %», TilePro 20 %),
     * against about 10 % for a straight lay. On top of the master's own allowance (10 % by default)
     * that is 1,20 / 1,10 ≈ 1,09 — the same reading that makes {@link #DIAGONAL_LAYOUT} a 15,5 %
     * total (iteration-tile-layout §0). Before 2026-11-12 the «ялинкою» line added nothing.
     */
    public static final BigDecimal HERRINGBONE_LAYOUT = new BigDecimal("1.09");

    /** The catalog's layout surcharges, as name keys — see {@link #layoutsOf}. */
    private static final String DIAGONAL_TILE_KEY =
            NameKeys.of("Укладання плитки по діагоналі (плюс % до м.кв.)");
    private static final String HERRINGBONE_TILE_KEY =
            NameKeys.of("Укладання плитки ялинкою (плюс % до м.кв.)");

    /** How a tile course is laid, read off the estimate's surcharge lines; scales only the tile. */
    public enum CourseLayout {
        STRAIGHT(BigDecimal.ONE), DIAGONAL(DIAGONAL_LAYOUT), HERRINGBONE(HERRINGBONE_LAYOUT);

        final BigDecimal factor;

        CourseLayout(BigDecimal factor) {
            this.factor = factor;
        }
    }

    /** Square metres one litre covers in ONE coat, and how many coats — the shipped 0,22 л/м². */
    public static final BigDecimal DEFAULT_PAINT_COVERAGE = new BigDecimal("9");
    public static final BigDecimal DEFAULT_PAINT_COATS = new BigDecimal("2");

    /** The joint the shipped grout figures assume, in millimetres. */
    public static final BigDecimal DEFAULT_TILE_JOINT_MM = new BigDecimal("2.5");

    /**
     * A norm written for a joint this wide or wider is NOT scaled by the master's habit.
     *
     * <p>{@code TILE_JOINT_MM} is what he leaves between ordinary tiles. A clinker course laid «під
     * цеглу» has a 10 mm masonry joint and a thick joint filled with a semi-dry mix the same — those
     * widths come from the WORK, not from his hand, so a stored habit of 5 mm would halve a figure
     * that was never his to describe. V144's {@code baseline_param} already records which joint each
     * norm assumed, so the exemption needs no second column.</p>
     */
    private static final BigDecimal WIDE_JOINT_MM = new BigDecimal("5");

    /**
     * Upper bounds on the figures the master types, ONE PER QUESTION (review B-49).
     *
     * <p>They used to share a single 1000, which is a bound on nothing: a розгортка is metres and a
     * thickness is millimetres, so a screed typed as 400 instead of 40 passed — 400 mm of screed is
     * 800 kg/m² of dry mix on the shopping list, and the arithmetic line reads as if we meant it.
     * Each number is deliberately well past any real answer and far short of a mistyped one: 150 mm
     * covers the thickest plaster or screed layer anyone lays in one go, 5 m covers a короб's
     * розгортка (V139's suggestions are 0,1–0,3 m), 1000 m covers a room's perimeter.</p>
     */
    private static final BigDecimal MAX_SECTION_M = new BigDecimal("5");
    private static final BigDecimal MAX_THICKNESS_MM = new BigDecimal("150");
    private static final BigDecimal MAX_STEP_MM = new BigDecimal("500");
    // V168: a riser is a storey or a few (100 m is a tower), rebar runs 40-200 kg/m³ in a house, and a
    // chase is a few cm² (20×20 mm = 4) up to a pipe bundle's 50×250 = 125.
    private static final BigDecimal MAX_LENGTH_M = new BigDecimal("100");
    private static final BigDecimal MAX_REINFORCEMENT_KG_M3 = new BigDecimal("300");
    private static final BigDecimal MAX_CHASE_SECTION_CM2 = new BigDecimal("200");
    public static final BigDecimal MAX_PERIMETER_M = new BigDecimal("1000");

    private final EstimateService estimateService;
    private final EstimateItemRepository itemRepository;
    private final MaterialNormRepository normRepository;
    private final MaterialRepository materialRepository;
    private final MasterMaterialPrefRepository prefRepository;
    private final ShoppingListService shoppingListService;
    private final MaterialParamService paramService;
    private final TileLayoutService tileLayoutService;
    private final MaterialAliasService aliasService;

    @Transactional(readOnly = true)
    public MaterialCalculationResponse calculate(UUID estimateId, UUID ownerId,
                                                 BigDecimal wastePercent, BigDecimal perimeter,
                                                 PerPositionAnswers asked) {
        Habits habits = new Habits(ownerId);
        Estimate estimate = estimateService.loadOwned(estimateId, ownerId);
        // What he answered before, on whatever device he answered it on (V142). The query string is
        // the SCREEN's current state and wins per question; the stored set fills every question the
        // request is silent about, so arriving on a second device already carries his figures —
        // asking again with our default in the field is the bug this exists for.
        StoredMaterialParams stored = paramService.load(estimateId);
        if (perimeter == null) {
            perimeter = stored.perimeter();
        }
        if (perimeter != null && perimeter.compareTo(MAX_PERIMETER_M) > 0) {
            // The bound was declared with the other two and then applied to neither the query
            // string nor the stored row, so the one answer that is asked ONCE for the whole
            // estimate was the only unbounded one. Out of range is IGNORED, exactly as a
            // per-position answer is: the card asks again instead of putting a six-digit coil of
            // profile on the list.
            perimeter = null;
        }
        PerPositionAnswers given = asked == null ? PerPositionAnswers.NONE : asked;
        Map<NormBasis, Map<UUID, BigDecimal>> perPosition = new EnumMap<>(NormBasis.class);
        perPosition.put(NormBasis.SECTION, merged(stored.sections(), given.sections(), MAX_SECTION_M));
        perPosition.put(NormBasis.THICKNESS,
                merged(stored.thicknesses(), given.thicknesses(), MAX_THICKNESS_MM));
        perPosition.put(NormBasis.STEP, merged(stored.steps(), given.steps(), MAX_STEP_MM));
        perPosition.put(NormBasis.LENGTH, merged(stored.lengths(), given.lengths(), MAX_LENGTH_M));
        perPosition.put(NormBasis.REINFORCEMENT,
                merged(stored.reinforcements(), given.reinforcements(), MAX_REINFORCEMENT_KG_M3));
        perPosition.put(NormBasis.CHASE_SECTION,
                merged(stored.chaseSections(), given.chaseSections(), MAX_CHASE_SECTION_CM2));
        List<EstimateItem> items = itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId);
        List<EstimateItem> buyable = buyableLines(items);
        List<EstimateItem> works = priced(buyable);
        Map<UUID, CourseLayout> layouts = layoutsOf(items);
        List<TileLayoutView> layoutViews = new ArrayList<>();
        Map<UUID, Laid> laid = laidOut(items, layouts, tileLayoutService.load(estimateId), layoutViews);
        // Nothing to count because nothing has a quantity yet — the ordinary state of an estimate
        // straight out of a bundle. The screen says that instead of «we know no norms for this
        // work», which is a different sentence and, here, a false one.
        boolean quantitiesMissing = works.isEmpty() && !buyable.isEmpty();

        // Read BEFORE the loop because the allowance is applied PER POSITION now (§1.8): it is the
        // fallback each norm without an allowance of its own uses, not a figure for the whole line.
        BigDecimal effectiveWaste = effectiveWaste(ownerId, wastePercent);

        // A fence's sides travel only through the store (V227): text, so never on the query string.
        Map<UUID, FenceSides> sides = new HashMap<>();
        stored.sides().forEach((itemId, raw) -> FenceSides.parse(raw).ifPresent(f -> sides.put(itemId, f)));

        Computed computed = compute(works.stream().map(i -> CalcLine.of(i, layouts)).toList(),
                ownerId, habits, effectiveWaste, perimeter, perPosition, sides,
                () -> sheetArea(pref(ownerId, MaterialPrefKey.GKL_SHEET)), null, null, laid);

        List<PositionMatch> matches = matches(works.stream().map(i -> CalcLine.of(i, layouts)).toList(), ownerId);

        return new MaterialCalculationResponse(
                computed.materials(),
                new MaterialCoverage(computed.trades().stream().map(Trade::name).toList(),
                        computed.otherWorks()),
                computed.parameters(),
                effectiveWaste,
                computed.havePerimeter() ? scaled(perimeter) : null,
                estimate.getStatus() == EstimateStatus.SIGNED,
                quantitiesMissing,
                stored,
                layoutViews,
                matches);
    }

    /**
     * Every line NOT read by its own name, and how it was read instead (V204) — so nothing on the materials
     * screen is silent: a rule or his own answer says what the line is counted as; an unread line is named,
     * with the closest library positions of its unit to pick from. A line the calculation lays out by
     * tiles alone is no exception: its adhesive and grout still need the norms.
     */
    private List<PositionMatch> matches(List<CalcLine> works, UUID ownerId) {
        if (works.isEmpty()) {
            return List.of();
        }
        Lookup lookup = normsByKey(works, ownerId);
        List<NormPosition> library = null;
        Map<String, String> names = new HashMap<>();
        List<PositionMatch> out = new ArrayList<>();
        for (CalcLine line : works) {
            Resolved r = resolve(line, lookup);
            if (r.kind() == null) {
                continue;
            }
            if (library == null) {
                library = aliasService.libraryPositions();
                library.forEach(p -> names.put(MaterialAliasService.key(p.key(), p.unit()), p.name()));
            }
            String asName = r.asKey() == null ? null : names.getOrDefault(MaterialAliasService.key(r.asKey(), line.unit()), r.asKey());
            List<NormPosition> suggestions = r.kind() == PositionMatch.Kind.UNMATCHED
                    ? aliasService.suggestions(line.name(), line.unit(), line.trade(), library)
                    : List.of();
            out.add(new PositionMatch(line.id(), line.name(), line.unit(), r.kind(), r.asKey(), asName, suggestions));
        }
        return out;
    }

    /**
     * The same calculation for positions that are not an estimate's — the public calculators on the
     * site (`PublicMaterialCalculatorService`). <b>One arithmetic, two doors</b>: the estimate screen
     * and the page a visitor finds through search run through {@link #compute}, so the page can
     * never show a figure the app would not.
     *
     * <p>Anonymous by construction: no owner, so only the LIBRARY's norms (`owner IS NULL`) are
     * read, no habit of any master rescales them, and the sheet keeps the dictionary's package. The
     * one figure a visitor states that a master would state as a habit — the tile joint — is passed
     * in as {@code jointMm} and goes through the very same grout rescaling. {@code tileBoxArea} is
     * the m² printed on the visitor's box: the tile is then also counted in boxes. Nothing is stored.</p>
     */
    @Transactional(readOnly = true)
    public Computed calculateLines(List<CalcLine> lines, BigDecimal wastePercent, BigDecimal perimeter,
                                   Map<NormBasis, Map<UUID, BigDecimal>> perPosition, BigDecimal jointMm,
                                   BigDecimal tileBoxArea, OwnNorm ownNorm) {
        BigDecimal effectiveWaste = effectiveWaste(null, wastePercent);
        return compute(lines, null, Habits.anonymous(this, jointMm), effectiveWaste, perimeter,
                perPosition == null ? Map.of() : perPosition, Map.of(), () -> null, tileBoxArea, ownNorm, Map.of());
    }

    /**
     * A visitor's figure read off his own package, standing in for the library's coefficient of the
     * materials whose code starts with {@code materialCodePrefix}. It is applied exactly as a
     * master's own norm is: it replaces the coefficient, is never rescaled by a habit, and the
     * arithmetic line says it was his ({@code ownNorm}).
     */
    public record OwnNorm(String materialCodePrefix, BigDecimal qtyPerUnit) {
        boolean covers(Material material) {
            return material.getCode() != null && material.getCode().startsWith(materialCodePrefix);
        }
    }

    /** The library's coefficient a visitor's own norm would replace — what his figure is bounded by. */
    @Transactional(readOnly = true)
    public Optional<BigDecimal> libraryCoefficient(List<CalcLine> lines, String materialCodePrefix) {
        Lookup byKey = normsByKey(lines, null);
        return lines.stream()
                .flatMap(line -> normsFor(line, byKey).stream())
                .filter(n -> n.getMaterial() != null && n.getMaterial().getCode() != null
                        && n.getMaterial().getCode().startsWith(materialCodePrefix))
                .map(MaterialNorm::getQtyPerUnit)
                .findFirst();
    }

    /**
     * The figure the library suggests for one of a position's questions ({@code default_param}) —
     * what a public calculator applies when the visitor leaves the field empty, exactly as the
     * estimate screen pre-fills it. Empty when no library norm of that basis answers the position.
     */
    @Transactional(readOnly = true)
    public Optional<BigDecimal> librarySuggestion(CalcLine line, NormBasis basis) {
        return normsFor(line, normsByKey(List.of(line), null)).stream()
                .filter(n -> n.getBasis() == basis && n.getDefaultParam() != null)
                .map(MaterialNorm::getDefaultParam)
                .findFirst();
    }

    /** What {@link #compute} found: the buying lines, what it still has to ask, and what it read. */
    public record Computed(List<CalculatedMaterialLine> materials, List<MissingParameter> parameters,
                           Set<Trade> trades, boolean otherWorks, boolean havePerimeter) {}

    /**
     * One position the calculation reads — an estimate line, or a position a public calculator
     * names. Only what the arithmetic needs: which norms (name + unit + the position's trade), how
     * much, an id the per-position answers are keyed by, and how its tile is laid.
     */
    public record CalcLine(UUID id, String name, Unit unit, Trade trade, BigDecimal quantity,
                           CourseLayout layout) {
        static CalcLine of(EstimateItem item, Map<UUID, CourseLayout> layouts) {
            return new CalcLine(item.getId(), item.getName(), item.getUnit(), item.getTrade(),
                    item.getQuantity(), layouts.getOrDefault(item.getId(), CourseLayout.STRAIGHT));
        }
    }

    /**
     * The positions a «по діагоналі» or «ялинкою» line rides on. A POSITION-based line names its one
     * position; a TOTAL-based one prices the whole estimate's laying that way, so it marks every
     * line. No such line — or a renamed one — and the course is straight: the layout is read off
     * what the estimate already says, never asked as a new question. A position both lines mark
     * takes the larger figure (herringbone): the two cannot both be true of one course.
     */
    private static Map<UUID, CourseLayout> layoutsOf(List<EstimateItem> items) {
        Map<UUID, CourseLayout> layouts = new HashMap<>();
        for (EstimateItem item : items) {
            if (item.getUnit() != Unit.PERCENT) {
                continue;
            }
            String key = NameKeys.of(item.getName());
            CourseLayout layout = DIAGONAL_TILE_KEY.equals(key) ? CourseLayout.DIAGONAL
                    : HERRINGBONE_TILE_KEY.equals(key) ? CourseLayout.HERRINGBONE : null;
            if (layout == null) {
                continue;
            }
            if (item.getPercentBaseKind() == PercentBaseKind.POSITION && !item.getPercentBaseItemIds().isEmpty()) {
                item.getPercentBaseItemIds().forEach(id -> layouts.merge(id, layout, MaterialCalculatorService::wider));
            } else if (item.getPercentBaseKind() == PercentBaseKind.TOTAL) {
                items.forEach(i -> layouts.merge(i.getId(), layout, MaterialCalculatorService::wider));
            }
        }
        return layouts;
    }

    private static CourseLayout wider(CourseLayout a, CourseLayout b) {
        return a.factor.compareTo(b.factor) >= 0 ? a : b;
    }

    // ---- tile layouts (V203, iteration-tile-layout) ------------------------------------------------

    /**
     * A laid-out line the calculation buys tiles for: its stored layout, the format's material and one
     * tile's m², and what of the line the layout left to be bought by area.
     */
    record Laid(EstimateTileLayout row, UUID itemId, String name, Trade trade, BigDecimal quantity,
                CourseLayout course, Material material, BigDecimal tileArea) {
        BigDecimal remainder() {
            BigDecimal q = quantity == null ? BigDecimal.ZERO : quantity;
            return q.subtract(row.getLaidArea()).max(BigDecimal.ZERO);
        }
    }

    /**
     * The layouts that still describe their line. One is PAUSED — reported, not applied — when the line
     * is no longer m² work or its name now states another format: the layout is for a different tile,
     * and only the master can say whether to lay it out again.
     */
    private Map<UUID, Laid> laidOut(List<EstimateItem> items, Map<UUID, CourseLayout> courses,
                                    List<EstimateTileLayout> layouts, List<TileLayoutView> views) {
        Map<UUID, Laid> laid = new LinkedHashMap<>();
        if (layouts.isEmpty()) {
            return laid;
        }
        Map<UUID, EstimateItem> byId = new HashMap<>();
        items.forEach(i -> byId.put(i.getId(), i));
        for (EstimateTileLayout row : layouts) {
            EstimateItem item = byId.get(row.getEstimateItemId());
            if (item == null) {
                continue;
            }
            boolean paused = paused(item, row);
            views.add(view(row, paused));
            if (paused) {
                continue;
            }
            TileLayoutFormat format = formatOf(row);
            laid.put(item.getId(), new Laid(row, item.getId(), item.getName(), item.getTrade(),
                    item.getQuantity(), courses.getOrDefault(item.getId(), CourseLayout.STRAIGHT),
                    tileMaterial(format.format()), format.area()));
        }
        return laid;
    }

    private record TileLayoutFormat(TileFormats.Format format, BigDecimal area) {}

    private static TileLayoutFormat formatOf(EstimateTileLayout row) {
        TileFormats.Format f = new TileFormats.Format(row.getTileShortMm(), row.getTileLongMm());
        BigDecimal area = BigDecimal.valueOf((long) f.shortMm() * f.longMm())
                .divide(BigDecimal.valueOf(1_000_000), 6, RoundingMode.HALF_UP);
        return new TileLayoutFormat(f, area);
    }

    private static boolean paused(EstimateItem item, EstimateTileLayout row) {
        return item.getType() != ItemType.WORK || item.getUnit() != Unit.M2
                || !TileFormats.nameAgrees(item.getName(), new TileFormats.Format(row.getTileShortMm(), row.getTileLongMm()));
    }

    private static boolean isTile(Material material) {
        return material.getCode() != null && material.getCode().startsWith(CERAMIC_TILE_PREFIX);
    }

    /**
     * The library's material for a format (CERAMIC_TILE_300X600, short side first, V171) — or, for one
     * it does not ship, a custom one built here and never stored (see {@link #CUSTOM_TILE_CODE}).
     */
    private Material tileMaterial(TileFormats.Format f) {
        return materialRepository.findByCode(CERAMIC_TILE_PREFIX + f.shortMm() + "X" + f.longMm())
                .orElseGet(() -> {
                    BigDecimal area = BigDecimal.valueOf((long) f.shortMm() * f.longMm())
                            .divide(BigDecimal.valueOf(1_000_000), 6, RoundingMode.HALF_UP);
                    return Material.builder()
                            .id(UUID.nameUUIDFromBytes((CUSTOM_TILE_CODE + ":" + f.shortMm() + "x" + f.longMm())
                                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                            .code(CUSTOM_TILE_CODE)
                            .name("Плитка")
                            .spec(f.label())
                            .unit(Unit.M2)
                            .packageSize(area)
                            .packageUnit(Unit.M2)
                            .packageName("плитка")
                            .build();
                });
    }

    private TileLayoutView view(EstimateTileLayout row, boolean paused) {
        return new TileLayoutView(row.getEstimateItemId(), row.getTileShortMm(), row.getTileLongMm(),
                scaled(row.getLaidArea()), row.getMinTiles(), row.getMaxTiles(), row.getSpare(),
                row.tilesToBuy(), paused, row.isMeasurementsDeclined(), row.getParams());
    }

    /**
     * Store a line's tile layout (V203). Like the calculator's other answers, no {@code requireNotSigned}:
     * what the master buys to deliver a signed estimate is not the document the client signed.
     */
    @Transactional
    public TileLayoutView saveTileLayout(UUID estimateId, UUID itemId, UUID ownerId, TileLayoutRequest req) {
        estimateService.loadOwned(estimateId, ownerId);
        EstimateItem item = itemInEstimate(estimateId, itemId);
        if (item.getType() != ItemType.WORK || item.getUnit() != Unit.M2) {
            throw new TileLayoutValidationException("error.tile-layout.not-tiling");
        }
        if (req.minTiles() > req.maxTiles()) {
            throw new TileLayoutValidationException("error.tile-layout.range");
        }
        EstimateTileLayout row = tileLayoutService.save(estimateId, itemId, req);
        refreshShoppingList(estimateId, ownerId);
        return view(row, paused(item, row));
    }

    /**
     * The estimate's stored layouts, paused ones flagged — what the layout screen reopens from, without
     * running the whole calculation.
     */
    @Transactional(readOnly = true)
    public List<TileLayoutView> tileLayouts(UUID estimateId, UUID ownerId) {
        estimateService.loadOwned(estimateId, ownerId);
        List<EstimateTileLayout> rows = tileLayoutService.load(estimateId);
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<UUID, EstimateItem> byId = new HashMap<>();
        itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(estimateId).forEach(i -> byId.put(i.getId(), i));
        List<TileLayoutView> views = new ArrayList<>();
        for (EstimateTileLayout row : rows) {
            EstimateItem item = byId.get(row.getEstimateItemId());
            if (item != null) {
                views.add(view(row, paused(item, row)));
            }
        }
        return views;
    }

    /** Forget a line's layout — the line goes back to being bought by area. Idempotent. */
    @Transactional
    public void deleteTileLayout(UUID estimateId, UUID itemId, UUID ownerId) {
        estimateService.loadOwned(estimateId, ownerId);
        itemInEstimate(estimateId, itemId);
        tileLayoutService.delete(itemId);
        refreshShoppingList(estimateId, ownerId);
    }

    /**
     * A layout changes what is bought, so an estimate whose materials are ALREADY on the object's list sends
     * them again, as «У список покупок» would (owner, 2026-11-13: «нехай сам підтягується»). With his stored
     * answers and his own allowance; a quantity he typed on the list stays his (`applyCalculated`). An
     * estimate never sent to the list stays off it — putting it there is his choice.
     */
    private void refreshShoppingList(UUID estimateId, UUID ownerId) {
        UUID projectId = estimateService.loadOwned(estimateId, ownerId).getProject().getId();
        if (!shoppingListService.hasCalculatedRows(projectId, estimateId)) {
            return;
        }
        List<MaterialLineRequest> lines = calculate(estimateId, ownerId, null, null, PerPositionAnswers.NONE)
                .materials().stream()
                .map(m -> new MaterialLineRequest(m.materialId(), m.quantity()))
                .toList();
        toShoppingList(estimateId, ownerId, new MaterialApplyRequest(lines));
    }

    /** A line of THIS estimate, or the neutral 404 — never another estimate's line under this one. */
    private EstimateItem itemInEstimate(UUID estimateId, UUID itemId) {
        EstimateItem item = itemRepository.findById(itemId)
                .orElseThrow(() -> new ResourceNotFoundException("Estimate item not found: " + itemId));
        if (item.getEstimate() == null || !item.getEstimate().getId().equals(estimateId)) {
            throw new ResourceNotFoundException("Estimate item not found in estimate " + estimateId);
        }
        return item;
    }

    /**
     * The calculation itself, shared by {@link #calculate} and {@link #calculateLines}. Every rule
     * below — a norm per position, a perimeter applied once per material, the allowance grown per
     * position, rounding UP to a package — lives here and nowhere else.
     */
    private Computed compute(List<CalcLine> works, UUID ownerId, Habits habits, BigDecimal effectiveWaste,
                             BigDecimal perimeter, Map<NormBasis, Map<UUID, BigDecimal>> perPosition,
                             Map<UUID, FenceSides> fenceSides, Supplier<BigDecimal> sheetAreaRead, BigDecimal tileBoxArea, OwnNorm ownNorm,
                             Map<UUID, Laid> laid) {
        Lookup byKey = normsByKey(works, ownerId);

        Map<UUID, Bucket> buckets = new LinkedHashMap<>();
        Map<UUID, PerimeterDemand> perimeterDemand = new LinkedHashMap<>();
        List<MissingParameter> parameters = new ArrayList<>();
        Set<Trade> countedTrades = new LinkedHashSet<>();
        boolean otherWorks = false;

        // The laid part of a laid-out line: the tiles the master accepted, whole, with no allowance on
        // top — the layout already counted every cut, and its spare is in `tilesToBuy`.
        for (Laid lay : laid.values()) {
            if (lay.trade() == null) {
                otherWorks = true;
            } else {
                countedTrades.add(lay.trade());
            }
            BigDecimal tiles = BigDecimal.valueOf(lay.row().tilesToBuy());
            BigDecimal amount = tiles.multiply(lay.tileArea());
            bucket(buckets, lay.material()).addExact(new MaterialSourceLine(
                    lay.itemId(), lay.name(), Unit.PIECE, tiles, scaled(lay.tileArea()), null, false,
                    NormBasis.QUANTITY, null, scaled(amount)), amount);
        }
        Set<UUID> remainderCounted = new HashSet<>();

        for (CalcLine item : works) {
            List<MaterialNorm> norms = normsFor(item, byKey);
            if (norms.isEmpty()) {
                continue;
            }
            Laid lay = laid.get(item.id());
            // The POSITION's trade, not the norm's: a norm filed under no trade answers for anyone,
            // and naming ITS trade would then answer «Гіпсокартон» for a line that is not one.
            if (item.trade() == null) {
                otherWorks = true;
            } else {
                countedTrades.add(item.trade());
            }
            for (MaterialNorm norm : norms) {
                Material material = norm.getMaterial();
                if (material == null) {
                    continue; // the recorded «checked, consumes nothing» verdict — an answer, not a gap
                }
                if (norm.getBasis() == NormBasis.PERIMETER) {
                    perimeterDemand.merge(material.getId(), new PerimeterDemand(material, norm),
                            PerimeterDemand::larger);
                    continue;
                }
                // A laid-out line's TILE: only what the layout did not cover is bought by area, and in
                // the layout's own format. Its adhesive, grout and primer still follow the whole line.
                boolean laidTile = lay != null && isTile(material) && norm.getBasis() == NormBasis.QUANTITY;
                if (laidTile && !remainderCounted.add(item.id())) {
                    continue; // one tile per line: a second tile norm would buy the rest twice
                }
                BigDecimal quantity = laidTile ? lay.remainder() : item.quantity(); // see workLines
                if (quantity.signum() <= 0) {
                    continue;
                }
                Material into = laidTile ? lay.material() : material;
                boolean visitors = ownNorm != null && ownNorm.covers(material);
                BigDecimal per = visitors ? ownNorm.qtyPerUnit() : coefficient(norm, material, habits, item.layout());
                boolean own = visitors || norm.getOwner() != null;
                NormBasis basis = norm.getBasis();
                if (basis == NormBasis.SIDES) {
                    // Whole pieces per SIDE plus one per RUN (V227) — the line's м.п. cannot say either.
                    FenceSides sides = fenceSides.get(item.id());
                    BigDecimal module = norm.getBaselineParam();
                    if (sides == null || module == null || module.signum() <= 0) {
                        parameters.add(new MissingParameter(basis.name(), material.displayName(),
                                item.id(), item.name(), null));
                        continue;
                    }
                    BigDecimal perRun = norm.getQtyPerRun() == null ? BigDecimal.ZERO : norm.getQtyPerRun();
                    BigDecimal amount = per.multiply(BigDecimal.valueOf(sides.pieces(module)))
                            .add(perRun.multiply(BigDecimal.valueOf(sides.runCount())));
                    bucket(buckets, material).add(norm, new MaterialSourceLine(
                            item.id(), item.name(), item.unit(), scaled(sides.total()),
                            per, norm.getId(), own,
                            basis, scaled(module), scaled(amount)), amount, effectiveWaste);
                    continue;
                }
                Map<UUID, BigDecimal> answers = perPosition.get(basis);
                if (basis != NormBasis.QUANTITY) {
                    // Per POSITION, not per estimate: this box's own розгортка, this layer's own
                    // millimetres, this loop's own spacing, this riser's own length, this slab's own
                    // rebar ratio, this chase's own section — or nothing at all.
                    BigDecimal param = answers == null ? null : answers.get(item.id());
                    if (param == null || param.signum() <= 0) {
                        parameters.add(new MissingParameter(basis.name(), material.displayName(),
                                item.id(), item.name(), norm.getDefaultParam()));
                        continue;
                    }
                    // A spacing DIVIDES: the wider the loop, the less pipe per m².
                    BigDecimal amount = basis == NormBasis.STEP
                            ? quantity.multiply(per).divide(param, 10, RoundingMode.HALF_UP)
                            : quantity.multiply(param).multiply(per);
                    bucket(buckets, material).add(norm, new MaterialSourceLine(
                            item.id(), item.name(), item.unit(), scaled(quantity),
                            per, norm.getId(), own,
                            basis, scaled(param), scaled(amount)), amount, effectiveWaste);
                    continue;
                }
                BigDecimal amount = quantity.multiply(per);
                bucket(buckets, into).add(norm, new MaterialSourceLine(
                        item.id(), item.name(), item.unit(), scaled(quantity),
                        per, norm.getId(), own,
                        NormBasis.QUANTITY, null, scaled(amount)), amount, effectiveWaste);
            }
        }

        // A laid-out line no tile norm answers for (a name of the master's own, «Укладання плитки»):
        // the rest is still tile, at the layout's coefficient of the course (V171's 1,00 straight).
        for (Laid lay : laid.values()) {
            BigDecimal rest = lay.remainder();
            if (remainderCounted.contains(lay.itemId()) || rest.signum() <= 0) {
                continue;
            }
            BigDecimal per = lay.course().factor;
            BigDecimal amount = rest.multiply(per);
            bucket(buckets, lay.material()).addPlain(new MaterialSourceLine(
                    lay.itemId(), lay.name(), Unit.M2, scaled(rest), per, null, false,
                    NormBasis.QUANTITY, null, scaled(amount)), amount, effectiveWaste);
        }

        boolean havePerimeter = perimeter != null && perimeter.signum() > 0;
        for (PerimeterDemand demand : perimeterDemand.values()) {
            if (!havePerimeter) {
                parameters.add(new MissingParameter(NormBasis.PERIMETER.name(),
                        demand.material().displayName(), null, null,
                        demand.norm().getDefaultParam()));
                continue;
            }
            BigDecimal amount = perimeter.multiply(demand.norm().getQtyPerUnit());
            bucket(buckets, demand.material()).add(demand.norm(), new MaterialSourceLine(
                    null, null, Unit.LINEAR_METER, scaled(perimeter),
                    demand.norm().getQtyPerUnit(), demand.norm().getId(),
                    demand.norm().getOwner() != null,
                    NormBasis.PERIMETER, null, scaled(amount)), amount, effectiveWaste);
        }

        // Read AFTER the positions, as it always was: the sheet habit is asked only once there is
        // something to package.
        BigDecimal sheetArea = sheetAreaRead.get();
        List<CalculatedMaterialLine> materials = buckets.values().stream()
                .sorted(Comparator.<Bucket>comparingInt(Bucket::rank)
                        .thenComparing(b -> b.material.getName()))
                .map(b -> line(b, effectiveWaste, sheetArea, tileBoxArea))
                .toList();
        return new Computed(materials, parameters, countedTrades, otherWorks, havePerimeter);
    }

    /**
     * Store one of the three figures the calculation has to ask for (V142).
     *
     * <p>Here rather than on {@code MaterialParamService} because ownership is checked with
     * {@link EstimateService#loadOwned}, and the param service may not depend on EstimateService —
     * that one writes params of its own when an estimate is duplicated, and the pair would be a
     * constructor cycle.</p>
     *
     * <p>No {@code requireNotSigned}: what the master still has to buy in order to deliver a signed
     * estimate is not part of the document the client agreed to, and most of it is bought after the
     * signature. The table is untouched by the estimate's {@code @Version} for the same reason
     * (V141) — answering a thickness may not collide with a signature being given.</p>
     */
    @Transactional
    public StoredMaterialParams saveParams(UUID estimateId, UUID ownerId, MaterialParamsRequest req) {
        estimateService.loadOwned(estimateId, ownerId);
        return paramService.save(estimateId, req);
    }

    /**
     * Can this estimate be answered at all — is there anything to buy that we know how to count?
     *
     * <p>The Матеріали entry point is HIDDEN when the answer is no. DRYWALL, TILING and PAINTER
     * have norms (V127 + V137) and the rest of the trades do not, so a floorer opening the screen
     * would get an empty buying list — which reads as a broken feature rather than an absent one.
     * A trade we cannot answer for is better not offered.</p>
     *
     * <p>Deliberately its own endpoint rather than a field on {@code EstimateResponse}: that record
     * is built in ~20 places and every one of them would then pay for this lookup.</p>
     *
     * <p><b>Quantities are no part of the question</b> — see {@link #priced}. The probe asks what
     * the estimate's position NAMES can be answered for; an estimate applied from a bundle carries
     * nothing but zeros and is precisely when the button is wanted.</p>
     */
    @Transactional(readOnly = true)
    public MaterialAvailabilityResponse availability(UUID estimateId, UUID ownerId) {
        estimateService.loadOwned(estimateId, ownerId);
        List<EstimateItem> works = buyableLines(itemRepository
                .findByEstimateIdOrderBySortOrderAscIdAsc(estimateId));
        List<CalcLine> lines = works.stream().map(i -> CalcLine.of(i, Map.of())).toList();
        Lookup byKey = normsByKey(lines, ownerId);
        // The calculation's own lookup, so the probe and the result screen can never disagree —
        // plus the one condition the probe alone has: the norm must BUY something. A «checked,
        // consumes nothing» verdict (material_id IS NULL, V127) is a complete answer for the
        // coverage line, but an estimate whose every norm is one of those has nothing to show, and
        // the master met exactly that: the «Матеріали» button opened a screen with no materials.
        boolean any = lines.stream().anyMatch(item ->
                normsFor(item, byKey).stream().anyMatch(n -> n.getMaterial() != null));
        // …or a line in his own words that no norm knows yet, but that a library position of its unit
        // comes CLOSE to (V204): the screen is where he answers «це те саме, що …?», so the door must be there.
        if (!any) {
            List<NormPosition> library = null;
            for (CalcLine item : lines) {
                if (resolve(item, byKey).kind() != PositionMatch.Kind.UNMATCHED) {
                    continue;
                }
                if (library == null) {
                    library = aliasService.libraryPositions();
                }
                if (!aliasService.suggestions(item.name(), item.unit(), item.trade(), library).isEmpty()) {
                    any = true;
                    break;
                }
            }
        }
        return new MaterialAvailabilityResponse(any);
    }

    /**
     * Send the master's final numbers to the object's shopping list. He edits on the result screen,
     * so what arrives here is his decision — nothing is re-derived, and the replacement rules that
     * keep a re-run from doubling a quantity live in {@link ShoppingListService#applyCalculated}.
     */
    @Transactional
    public ShoppingListResponse toShoppingList(UUID estimateId, UUID ownerId, MaterialApplyRequest req) {
        Estimate estimate = estimateService.loadOwned(estimateId, ownerId);
        Map<UUID, Material> custom = new HashMap<>();
        for (EstimateTileLayout l : tileLayoutService.load(estimateId)) {
            Material m = tileMaterial(new TileFormats.Format(l.getTileShortMm(), l.getTileLongMm()));
            if (CUSTOM_TILE_CODE.equals(m.getCode())) {
                custom.put(m.getId(), m);
            }
        }
        Map<Material, BigDecimal> resolved = resolve(req, custom);
        // The package the result screen rounded to, by the same rule — so the sheet is the master's
        // own size. Read only when a sheet is on its way, as the calculation itself does.
        BigDecimal sheetArea = resolved.keySet().stream().anyMatch(m -> GKL_SHEET_CODE.equals(m.getCode()))
                ? sheetArea(pref(ownerId, MaterialPrefKey.GKL_SHEET))
                : null;
        List<CalculatedMaterialRow> rows = new ArrayList<>();
        resolved.forEach((material, quantity) -> {
            BigDecimal size = packageSize(material, sheetArea);
            boolean packaged = size != null && size.signum() > 0 && material.getPackageName() != null;
            // A custom tile format is no library row: it lands on the list by name (V126's dedup key).
            UUID materialId = CUSTOM_TILE_CODE.equals(material.getCode()) ? null : material.getId();
            rows.add(new CalculatedMaterialRow(
                    materialId, material.displayName(), material.getUnit(), quantity, null,
                    packaged ? size.setScale(3, RoundingMode.HALF_UP) : null,
                    packaged ? material.getPackageName() : null));
        });
        return shoppingListService.applyCalculated(
                estimate.getProject().getId(), ownerId, estimateId, rows);
    }

    // ---------------------------------------------------------------------------------------

    /**
     * What a calculation looks norms up in: the norms by key, the owner's «рахувати як» answers (V204) by
     * «wording key|unit», and the library position a wording names once spelling is set aside
     * ({@link MaterialAliasService#spellingIndex}). Shared by the calculation, the probe and the public
     * pages (which have no owner and so no answers), so every door resolves a line the same way.
     */
    record Lookup(Map<String, List<MaterialNorm>> byKey, Map<String, MaterialNormAlias> aliases,
                  Map<String, String> spelling) {}

    private Lookup normsByKey(List<CalcLine> works, UUID ownerId) {
        Map<String, MaterialNormAlias> aliases = aliasService.aliases(ownerId);
        Map<String, String> spelling = MaterialAliasService.spellingIndex(aliasService.libraryPositions());
        Map<String, List<MaterialNorm>> byKey = new LinkedHashMap<>();
        // Each line's own key, plus the library laying position a tiling line in the master's own words
        // stands for (TileFormats#libraryKeysFor) — read in the same query, used only when its own is silent.
        List<String> keys = works.stream()
                .flatMap(i -> {
                    MaterialNormAlias alias = aliases.get(MaterialAliasService.key(NameKeys.of(i.name()), i.unit()));
                    return Stream.of(Stream.of(NameKeys.of(i.name())),
                            alias != null && alias.getAsNameKey() != null ? Stream.of(alias.getAsNameKey()) : Stream.<String>empty(),
                            Stream.ofNullable(spelling.get(spellingKey(i))),
                            i.unit() == Unit.M2 ? TileFormats.libraryKeysFor(i.name()).stream() : Stream.<String>empty())
                            .flatMap(x -> x);
                })
                .distinct().toList();
        if (keys.isEmpty()) {
            return new Lookup(byKey, aliases, spelling);
        }
        for (MaterialNorm norm : preferOwn(normRepository.findAllByNameKeysForOwner(keys, ownerId))) {
            byKey.computeIfAbsent(norm.getNameKey(), k -> new ArrayList<>()).add(norm);
        }
        return new Lookup(byKey, aliases, spelling);
    }

    /**
     * A line that could consume something, whatever its quantity says yet. Both exclusions matter:
     * a PERCENT line is a surcharge, not work — it consumes nothing — and a MATERIAL line is
     * something the master already decided to buy, so running it through the norms would offer him
     * the same thing twice.
     */
    private List<EstimateItem> buyableLines(List<EstimateItem> items) {
        return items.stream()
                .filter(i -> i.getType() == ItemType.WORK)
                .filter(i -> i.getUnit() != Unit.PERCENT)
                .toList();
    }

    /**
     * ...and of those, the ones that are a decision to buy, which is where the quantity comes in.
     *
     * <p><b>A quantity of 0 was a live bug.</b> Masters keep their price list inside an estimate —
     * «Штукатурні роботи (від) — 0 м²» — and on the master's own test estimate 31 of 39 lines were
     * exactly that. Each one reached a norm and produced a material row of 0 («Картон захисний —
     * 0 м²», «Шпаклівка фінішна — 0 кг»), which is what «звідки у матеріалах стільки матеріалів»
     * was about. A line with no quantity is not yet a decision to buy anything.</p>
     *
     * <p><b>It is the CALCULATION's filter, never the probe's</b> — that was the second half of the
     * bug. An estimate straight out of a bundle has every quantity at zero, so a probe sharing this
     * filter answered «nothing to buy» and the Матеріали button was hidden at exactly the moment
     * the estimate was created: «я не бачу внизу того калькулятора». Whether we can answer for an
     * estimate is a property of its position NAMES, not of numbers the master has not typed yet.</p>
     */
    private List<EstimateItem> priced(List<EstimateItem> buyable) {
        return buyable.stream()
                .filter(i -> i.getQuantity() != null && i.getQuantity().signum() > 0)
                .toList();
    }

    /**
     * A master's own norm HIDES the default it was forked from, and nothing else. The two are paired
     * on the natural key the unique index already uses — (trade, name, unit, material) — not on a
     * link back to the default row: the norm a fork points at is addressed by NAME, and a catalog
     * rebuild (V82, V116, V122) recreates the templates that name carries, so anything id-shaped
     * would have to be repaired by every rebuild. Norm rows themselves are edited in place by a
     * correction migration (V130, V133) and are never deleted and re-seeded.
     *
     * <p>The collapse keeps the incoming sort order, so correcting one coefficient never reshuffles
     * the result screen.</p>
     */
    private Collection<MaterialNorm> preferOwn(List<MaterialNorm> norms) {
        Map<String, MaterialNorm> byNaturalKey = new LinkedHashMap<>();
        for (MaterialNorm norm : norms) {
            String key = norm.getTrade() + "|" + norm.getNameKey() + "|" + norm.getUnit() + "|"
                    + (norm.getMaterial() == null ? "" : norm.getMaterial().getId());
            if (byNaturalKey.get(key) == null || norm.getOwner() != null) {
                byNaturalKey.put(key, norm);
            }
        }
        return byNaturalKey.values();
    }

    /**
     * Which norms may answer for one position — the whole trade rule, in one place shared by the
     * calculation and the availability probe.
     *
     * <p>Two filters, and both are refusals to guess. The UNIT: a norm written for m² is not an
     * answer for the same position priced per м.п., and nothing is converted. The TRADE: the
     * position's own trade decides, so «Шпаклювання фінішне» filed under Малярні роботи never
     * reaches a DRYWALL norm. A norm carrying no trade at all is general and answers for anyone.</p>
     *
     * <p>A position with no trade of its own ({@code estimate_items.trade} is nullable by design,
     * V125 — ADDENDUM and hand-typed lines) takes every candidate, since there is nothing to
     * disagree with. Unless they span several trades: then two trades ship this name and unit, we
     * cannot tell which work it is, and picking one would put someone else's material on the list —
     * so the position is skipped and names no trade. {@code MaterialCalculatorIntegrationTest} pins
     * that the shipped catalog contains no such collision in the first place.</p>
     */
    private List<MaterialNorm> normsFor(CalcLine item, Lookup lookup) {
        return resolve(item, lookup).norms();
    }

    /** A line's norms, and how they were found (null kind = by its own name, the ordinary case). */
    private record Resolved(List<MaterialNorm> norms, PositionMatch.Kind kind, String asKey) {}

    private Resolved resolve(CalcLine item, Lookup lookup) {
        List<MaterialNorm> own = ownNorms(item, lookup.byKey());
        if (!own.isEmpty()) {
            return new Resolved(own, null, null);
        }
        MaterialNormAlias alias = lookup.aliases().get(MaterialAliasService.key(NameKeys.of(item.name()), item.unit()));
        if (alias != null) {
            if (alias.getAsNameKey() == null) {
                return new Resolved(List.of(), PositionMatch.Kind.NO_MATERIALS, null);
            }
            // His choice, so no trade filter: he said what the job is.
            List<MaterialNorm> chosen = lookup.byKey().getOrDefault(alias.getAsNameKey(), List.of()).stream()
                    .filter(n -> n.getUnit() == item.unit())
                    .toList();
            if (!chosen.isEmpty()) {
                return new Resolved(chosen, PositionMatch.Kind.MASTER, alias.getAsNameKey());
            }
            // The position he chose no longer buys anything (renamed in the library): ask again.
        }
        String same = lookup.spelling().get(spellingKey(item));
        if (same != null && !same.equals(NameKeys.of(item.name()))) {
            // The same words spelled differently — the position's own trade rule still applies.
            List<MaterialNorm> spelled = ownNorms(item, same, lookup.byKey());
            if (!spelled.isEmpty()) {
                return new Resolved(spelled, PositionMatch.Kind.RULE, same);
            }
        }
        if (item.unit() == Unit.M2) {
            for (String key : TileFormats.libraryKeysFor(item.name())) {
                List<MaterialNorm> library = lookup.byKey().getOrDefault(key, List.of()).stream()
                        .filter(n -> n.getUnit() == Unit.M2)
                        .filter(n -> n.getTrade() == null || n.getTrade() == Trade.TILING)
                        .toList();
                if (!library.isEmpty()) {
                    return new Resolved(library, PositionMatch.Kind.RULE, key);
                }
            }
        }
        return new Resolved(List.of(), PositionMatch.Kind.UNMATCHED, null);
    }

    private static String spellingKey(CalcLine item) {
        return MaterialAliasService.key(MaterialAliasService.spelling(item.name()), item.unit());
    }

    private List<MaterialNorm> ownNorms(CalcLine item, Map<String, List<MaterialNorm>> byKey) {
        return ownNorms(item, NameKeys.of(item.name()), byKey);
    }

    private List<MaterialNorm> ownNorms(CalcLine item, String key, Map<String, List<MaterialNorm>> byKey) {
        List<MaterialNorm> candidates = byKey.getOrDefault(key, List.of())
                .stream()
                .filter(n -> n.getUnit() == item.unit())
                .toList();
        if (item.trade() == null) {
            return spansSeveralTrades(candidates) ? List.of() : candidates;
        }
        return candidates.stream()
                .filter(n -> n.getTrade() == null || n.getTrade() == item.trade())
                .toList();
    }

    /**
     * Two DIFFERENT trades shipping this name and unit: we cannot tell which work the position is,
     * and picking one would buy someone else's material. A norm carrying NO trade is not a second
     * opinion — it answers for a position of any trade (§25) — so it can never make the answer
     * ambiguous and is left out before the count. Counting it as a distinct value refused positions
     * that had exactly one real candidate.
     */
    private boolean spansSeveralTrades(List<MaterialNorm> candidates) {
        return candidates.stream()
                .map(MaterialNorm::getTrade)
                .filter(trade -> trade != null)
                .distinct()
                .count() > 1;
    }

    private Bucket bucket(Map<UUID, Bucket> buckets, Material material) {
        return buckets.computeIfAbsent(material.getId(), k -> new Bucket(material));
    }

    private CalculatedMaterialLine line(Bucket bucket, BigDecimal effectiveWaste, BigDecimal sheetArea,
                                        BigDecimal tileBoxArea) {
        // Already grown position by position (see Bucket#add); the percent is only what that came to.
        BigDecimal percent = bucket.blendedWaste(effectiveWaste);
        BigDecimal withWaste = bucket.withWaste;

        BigDecimal packageSize = packageSize(bucket.material, sheetArea);
        Integer packages = null;
        BigDecimal quantity;
        if (packageSize != null && packageSize.signum() > 0) {
            // Always UP: half a bag of putty is not sold, and being short stops the work.
            BigDecimal count = withWaste.divide(packageSize, 0, RoundingMode.CEILING);
            packages = count.min(BigDecimal.valueOf(Integer.MAX_VALUE)).intValue();
            quantity = packageSize.multiply(BigDecimal.valueOf(packages));
        } else {
            quantity = withWaste.setScale(0, RoundingMode.CEILING);
        }
        // A tile box is the product's, not the dictionary's (0,72 to 1,44 m² for one format), so it is
        // counted only when someone read it off the box — the same UP rounding, of the same m².
        Integer boxes = null;
        boolean tile = bucket.material.getCode() != null
                && bucket.material.getCode().startsWith(CERAMIC_TILE_PREFIX);
        if (tile && tileBoxArea != null && tileBoxArea.signum() > 0) {
            boxes = withWaste.divide(tileBoxArea, 0, RoundingMode.CEILING)
                    .min(BigDecimal.valueOf(Integer.MAX_VALUE)).intValue();
        }
        return new CalculatedMaterialLine(
                bucket.material.getId(), bucket.material.displayName(), bucket.material.getUnit(),
                scaled(bucket.total), scaled(quantity), percent,
                packageSize == null ? null : scaled(packageSize),
                bucket.material.getPackageName(), packages,
                boxes == null ? null : scaled(tileBoxArea), boxes, bucket.sources);
    }

    /**
     * The coefficient actually used, which is the shipped one rescaled by the master's habits.
     *
     * <p>Two habits genuinely are habits — how thickly he paints, and how wide he leaves a joint —
     * and both scale their material LINEARLY, so a stored figure is enough and no second norm is
     * needed. The scale is 1 when he has said nothing, so the shipped figure stands.</p>
     *
     * <p><b>An owned norm is never rescaled.</b> A master who corrected a coefficient has already
     * told us the number he buys against; multiplying his answer by his own habit would apply the
     * same opinion twice, and he has no way to see that it happened.</p>
     */
    private BigDecimal coefficient(MaterialNorm norm, Material material, Habits habits, CourseLayout layout) {
        BigDecimal per = norm.getQtyPerUnit();
        String code = material.getCode();
        if (layout != CourseLayout.STRAIGHT && code != null && code.startsWith(CERAMIC_TILE_PREFIX)) {
            // Before the owned-norm return: the layout is the job's, not an opinion of his, so a
            // master who corrected his tile figure still lays this course diagonally or in herringbone.
            return scaleBy(per, layout.factor);
        }
        if (norm.getOwner() != null) {
            return per;
        }
        if (code == null) {
            return per;
        }
        if (code.startsWith(PAINT_CODE_PREFIX)) {
            return scaleBy(per, habits.paint());
        }
        if (GROUT_CODE.equals(code)) {
            // Against the joint THIS norm was written for, not always the product-wide 2,5 mm
            // (review B-49). «Затирання швів від 3 мм» carries 0,8 kg/m² because its joint is wider,
            // and rescaling that against 2,5 took a master's 5 mm habit and multiplied an
            // already-wide figure by two. `baseline_param` (V144) is what each norm says it assumed.
            BigDecimal baseline = norm.getBaselineParam() != null
                    ? norm.getBaselineParam()
                    : DEFAULT_TILE_JOINT_MM;
            if (baseline.compareTo(WIDE_JOINT_MM) >= 0) {
                return per;
            }
            if (gridSetsTheJoint(norm.getNameKey()) && !habits.jointTyped()) {
                return per;
            }
            return scaleBy(per, ratio(habits.jointMm(), baseline));
        }
        return per;
    }

    /**
     * Mosaic comes on a sheet, and the sheet's grid sets the joint (V254, owner 2026-12-25): a master's
     * {@code TILE_JOINT_MM} habit — what he leaves between ordinary tiles — does not rescale it. A joint typed for
     * THIS calculation (the public calculator's field) still does. «Затирання швів у декоративній плитці, мозаїці»
     * names no format, so it is not a mosaic row here.
     */
    static boolean gridSetsTheJoint(String nameKey) {
        return nameKey != null && nameKey.contains("мозаїк") && !nameKey.contains("декоративн");
    }

    /** {@code actual / assumed}, or 1 when either is missing — a habit nobody answered changes nothing. */
    private static BigDecimal ratio(BigDecimal actual, BigDecimal assumed) {
        if (actual == null || assumed == null || assumed.signum() <= 0 || actual.signum() <= 0) {
            return null; // scaleBy reads null as «no habit»
        }
        return actual.divide(assumed, 10, RoundingMode.HALF_UP);
    }

    /**
     * The two rescaling habits, each read on FIRST demand and never twice.
     *
     * <p>Not a micro-optimisation: most estimates buy neither paint nor grout, and a drywall job
     * asking the database twice for an answer nothing will consult is work done for nobody. It also
     * keeps the read honest — a pref row is touched only when a material on THIS list scales with
     * it, which is what a master's own norm relies on when it declines to be rescaled at all.</p>
     */
    private final class Habits {
        private final UUID ownerId;
        private BigDecimal paint;
        private BigDecimal joint;
        private boolean paintRead;
        private boolean jointRead;
        /** The joint was typed for this calculation, not read from his stored habit. */
        private boolean jointTyped;

        private Habits(UUID ownerId) {
            this.ownerId = ownerId;
        }

        /** Nobody's habits: no paint rescale, and the joint the visitor typed (null = the shipped one). */
        private static Habits anonymous(MaterialCalculatorService outer, BigDecimal jointMm) {
            Habits habits = outer.new Habits(null);
            habits.paintRead = true;
            habits.jointRead = true;
            habits.joint = jointMm != null && jointMm.signum() > 0 ? jointMm : null;
            habits.jointTyped = habits.joint != null;
            return habits;
        }

        private boolean jointTyped() {
            return jointTyped;
        }

        private BigDecimal paint() {
            if (!paintRead) {
                paint = paintScale(ownerId);
                paintRead = true;
            }
            return paint;
        }

        /** His joint in MILLIMETRES, raw — the ratio is per norm now (review B-49), because each
         *  grout norm says which joint its own coefficient was written for. */
        private BigDecimal jointMm() {
            if (!jointRead) {
                joint = positive(pref(ownerId, MaterialPrefKey.TILE_JOINT_MM));
                jointRead = true;
            }
            return joint;
        }
    }

    private BigDecimal scaleBy(BigDecimal per, BigDecimal scale) {
        return scale == null ? per : per.multiply(scale).setScale(4, RoundingMode.HALF_UP);
    }

    /**
     * «Скільки м² з літра» × «скільки шарів», against the pair the shipped norms were written for.
     * Null when he has said nothing or typed something we cannot read — the shipped figure then
     * stands untouched, which is the same outcome as a scale of 1 and one fewer thing to get wrong.
     */
    private BigDecimal paintScale(UUID ownerId) {
        BigDecimal coverage = positive(pref(ownerId, MaterialPrefKey.PAINT_COVERAGE));
        BigDecimal coats = positive(pref(ownerId, MaterialPrefKey.PAINT_COATS));
        if (coverage == null && coats == null) {
            return null;
        }
        BigDecimal effectiveCoverage = coverage == null ? DEFAULT_PAINT_COVERAGE : coverage;
        BigDecimal effectiveCoats = coats == null ? DEFAULT_PAINT_COATS : coats;
        return effectiveCoats.divide(effectiveCoverage, 6, RoundingMode.HALF_UP)
                .divide(DEFAULT_PAINT_COATS.divide(DEFAULT_PAINT_COVERAGE, 6, RoundingMode.HALF_UP),
                        6, RoundingMode.HALF_UP);
    }


    private BigDecimal positive(String raw) {
        BigDecimal value = parseWaste(raw);
        return value == null || value.signum() <= 0 ? null : value;
    }

    /**
     * The drywall sheet is the one material whose package the master's own habit defines: a
     * 1200×3000 sheet is 3,6 m² where the shipped default is 3,0, and rounding to the wrong sheet
     * is a wasted trip. Every other material keeps the dictionary's own packaging.
     */
    private BigDecimal packageSize(Material material, BigDecimal sheetArea) {
        if (sheetArea != null && GKL_SHEET_CODE.equals(material.getCode())) {
            return sheetArea;
        }
        return material.getPackageSize();
    }

    /** «1200x2500» to 3,0 m². Anything we cannot read falls back to the dictionary's own package. */
    private BigDecimal sheetArea(String pref) {
        if (pref == null || pref.isBlank()) {
            return null;
        }
        String[] parts = pref.toLowerCase(Locale.ROOT).split("[x×*]");
        if (parts.length != 2) {
            return null;
        }
        try {
            BigDecimal width = MaterialPrefs.number(parts[0]);
            BigDecimal height = MaterialPrefs.number(parts[1]);
            if (width == null || height == null) {
                return null;
            }
            if (width.signum() <= 0 || height.signum() <= 0) {
                return null;
            }
            return width.multiply(height).divide(MM2_PER_M2, 4, RoundingMode.HALF_UP);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private BigDecimal effectiveWaste(UUID ownerId, BigDecimal requested) {
        BigDecimal value = requested;
        if (value == null) {
            value = parseWaste(pref(ownerId, MaterialPrefKey.WASTE_PERCENT));
        }
        if (value == null) {
            value = DEFAULT_WASTE_PERCENT;
        }
        return value.max(BigDecimal.ZERO).min(MAX_WASTE_PERCENT);
    }

    /** One reader for every stored habit — comma tolerant, see {@link MaterialPrefs} (B-19). */
    private BigDecimal parseWaste(String raw) {
        return MaterialPrefs.number(raw);
    }

    private String pref(UUID ownerId, MaterialPrefKey key) {
        if (ownerId == null) {
            return null; // the public calculators: nobody's habits
        }
        return prefRepository.findByUserIdAndPrefKey(ownerId, key)
                .map(MasterMaterialPref::getPrefValue)
                .orElse(null);
    }

    /**
     * The master's lines folded onto the MATERIAL: his order is kept, a material id that is not in
     * the dictionary is ignored, and <b>two lines naming the same material are SUMMED</b>.
     *
     * <p>Keyed by the material and not by the request line, and the difference is money. Two lines
     * naming one material are ordinary — the same плита is consumed by several positions — and
     * {@code MaterialLineRequest} is a record, so {@code (material, 12)} sent twice is ONE map key:
     * the old version dropped the second silently and asked him to buy 12 where he needs 24.
     * {@code ShoppingListService.mergeInput} sums by dedup key and would have caught a pair that
     * reached it, which is exactly why this was invisible — the pair never got there.</p>
     */
    private Map<Material, BigDecimal> resolve(MaterialApplyRequest req, Map<UUID, Material> custom) {
        Map<Material, BigDecimal> resolved = new LinkedHashMap<>();
        for (MaterialLineRequest line : req.materials()) {
            if (line.quantity().signum() <= 0) {
                continue; // he zeroed the row out — that is a removal, not a purchase of nothing
            }
            Material m = custom.get(line.materialId());
            if (m == null) {
                m = materialRepository.findById(line.materialId()).orElse(null);
            }
            if (m != null) {
                resolved.merge(m, line.quantity(), BigDecimal::add);
            }
        }
        return resolved;
    }

    /**
     * The per-position figures the master typed, as they ride the query string:
     * «uuid:0.4,uuid:0.55». Shared by SECTION (metres) and THICKNESS (millimetres), which travel as
     * two separate parameters — one map per QUESTION, because one короб line can be both a box with
     * a розгортка and a layer with a thickness, and merging them would answer one with the other.
     *
     * <p>One compact scalar parameter rather than a repeated one or a request body, so asking for a
     * переріз does not turn the calculation into a POST — it stores nothing and stays a view of the
     * estimate (V127).</p>
     *
     * <p>A malformed or unknown entry is <b>ignored, never rejected</b>. The id belongs to an
     * estimate line the master is still editing, so a stale one is ordinary — and the consequence of
     * ignoring it is that the position asks for its figure again, which is a screen he can act on.
     * A 400 would be an empty screen with no way forward, for a figure that is optional by design.
     * </p>
     */
    /**
     * The stored answers, overlaid with the ones this request carries (V142).
     *
     * <p>Per question and not per request: a screen that has just been given a розгортка for one
     * короб sends that one, and the other box's answer from last week must not fall out of the
     * calculation because it was not in the query string.</p>
     */
    private Map<UUID, BigDecimal> merged(Map<UUID, BigDecimal> stored, String raw, BigDecimal max) {
        Map<UUID, BigDecimal> merged = new LinkedHashMap<>(stored);
        merged.putAll(parsePerPosition(raw, max));
        return merged;
    }

    /**
     * The separator is {@code ;} OR a comma that starts a new id (review B-49).
     *
     * <p>Splitting on a bare comma contradicted this parameter's own documented shape:
     * «uuid:0,4,uuid:0,55» — a comma DECIMAL, which the controller's javadoc shows and a Ukrainian
     * keyboard types — was cut in half, so «uuid:0» parsed as zero (ignored as «unanswered») and
     * «4» had no id at all. The answer was dropped in silence and the card went on asking. The
     * lookahead keeps every legacy dot-decimal request working: a comma is a separator only where
     * what follows it looks like the start of a UUID.</p>
     */
    static Map<UUID, BigDecimal> parsePerPosition(String raw, BigDecimal max) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        Map<UUID, BigDecimal> answers = new LinkedHashMap<>();
        for (String entry : raw.split(";|,(?=\\s*[0-9a-fA-F]{8}-)")) {
            int colon = entry.lastIndexOf(':');
            if (colon <= 0 || colon == entry.length() - 1) {
                continue;
            }
            try {
                UUID id = UUID.fromString(entry.substring(0, colon).trim());
                BigDecimal value = new BigDecimal(entry.substring(colon + 1).trim().replace(',', '.'));
                // Bounded for the same reason the PWA bounds its own field (B-18), and bounded PER
                // QUESTION since B-49: the figure is multiplied into a quantity, so a stray extra
                // digit is not a big answer, it is a shopping list nobody can read. Out of range is
                // IGNORED, not rejected — the position then asks again, which is a screen the
                // master can act on.
                if (value.signum() > 0 && value.compareTo(max) <= 0) {
                    answers.put(id, value);
                }
            } catch (IllegalArgumentException e) {
                // not an id, or not a number — the position simply asks again
            }
        }
        return answers;
    }

    private BigDecimal scaled(BigDecimal value) {
        BigDecimal rounded = value.max(BigDecimal.ZERO).setScale(SCALE, RoundingMode.HALF_UP);
        return rounded.signum() == 0 ? BigDecimal.ZERO : rounded.stripTrailingZeros();
    }

    /**
     * One material accumulating across every position that consumes it.
     *
     * <p><b>The allowance is applied PER POSITION, not per material.</b> Two positions can consume
     * one material and be wasted differently — a tile adhesive combed onto a wall is not the same
     * loss as the same bag poured into a stair nose — so each amount is grown by its OWN norm's
     * allowance as it arrives, and the line reports what the whole bucket worked out to. Taking the
     * MAXIMUM instead let the single most wasteful position's figure grow every other position's
     * amount, which buys material for a loss that nobody has.</p>
     */
    private static final class Bucket {
        private static final Set<Unit> COUNTED_UNITS = Set.of(Unit.PIECE, Unit.SET, Unit.POINT);

        private final Material material;
        private final List<MaterialSourceLine> sources = new ArrayList<>();
        private BigDecimal total = BigDecimal.ZERO;
        private BigDecimal withWaste = BigDecimal.ZERO;
        private BigDecimal onePercent;
        private boolean mixed;
        private int rank = Integer.MAX_VALUE;

        private Bucket(Material material) {
            this.material = material;
        }

        /**
         * A whole number of pieces per piece of work, sold one by one — a breaker per breaker, a
         * valve per valve, two collars per WC. Nothing of it is cut, broken or lost, so the master's
         * allowance does not apply: with it, 1 × 1,10 rounded up to whole pieces bought TWO breakers
         * for one (norms audit 2026-11-02, §1.1 — 80 library norms). Fasteners counted per m² or per
         * metre, and anything sold in a pack, keep the allowance.
         *
         * <p>«Per piece of work» is any COUNTED unit — a set or a point counts the same way (calculator
         * review 2026-11-27): one «монтаж фурнітури відкатних воріт» bought two gate kits, one
         * «вивід по точках» two wall elbows.</p>
         */
        private static boolean countedPiece(MaterialNorm norm, Material material) {
            BigDecimal qty = norm.getQtyPerUnit();
            return COUNTED_UNITS.contains(norm.getUnit())
                    && COUNTED_UNITS.contains(material.getUnit())
                    && material.getPackageSize() == null
                    && norm.getBasis() == NormBasis.QUANTITY
                    && qty != null && qty.signum() > 0
                    && qty.stripTrailingZeros().scale() <= 0;
        }

        /**
         * @param fallbackWaste the master's own global allowance, used by a norm that carries none
         *                      of its own. A norm WITH one overrides him: that means THIS material
         *                      is wasted differently here, not that he is careless.
         */
        private void add(MaterialNorm norm, MaterialSourceLine source, BigDecimal amount,
                         BigDecimal fallbackWaste) {
            // NULL = his allowance; a figure — 0 included (V227) — is the norm's own.
            BigDecimal percent = norm.getWastePercent() != null
                    ? norm.getWastePercent()
                    : countedPiece(norm, material) ? BigDecimal.ZERO : fallbackWaste;
            accumulate(source, amount, percent, norm.getSortOrder());
        }

        /** A laid-out line's tiles: counted piece by piece already, so no allowance (V203). */
        private void addExact(MaterialSourceLine source, BigDecimal amount) {
            accumulate(source, amount, BigDecimal.ZERO, 0);
        }

        /** Area with no norm behind it — a laid-out line's rest, at the master's allowance. */
        private void addPlain(MaterialSourceLine source, BigDecimal amount, BigDecimal percent) {
            accumulate(source, amount, percent, 0);
        }

        private void accumulate(MaterialSourceLine source, BigDecimal amount, BigDecimal percent, int order) {
            sources.add(source);
            total = total.add(amount);
            withWaste = withWaste.add(amount.multiply(HUNDRED.add(percent))
                    .divide(HUNDRED, 6, RoundingMode.HALF_UP));
            if (onePercent == null) {
                onePercent = percent;
            } else if (onePercent.compareTo(percent) != 0) {
                mixed = true;
            }
            rank = Math.min(rank, order);
        }

        /**
         * What the bucket's allowances work out to overall, so the line can still state ONE number.
         * While every position in the bucket carries the same allowance — which is every shipped
         * norm today, all of them at 0 (V127) — that figure is handed back UNTOUCHED, so the number
         * the master reads is his own and not a division's rounding of it.
         */
        private BigDecimal blendedWaste(BigDecimal fallbackWaste) {
            if (onePercent == null) {
                return fallbackWaste;
            }
            if (!mixed || total.signum() <= 0) {
                return onePercent;
            }
            return withWaste.divide(total, 6, RoundingMode.HALF_UP)
                    .subtract(BigDecimal.ONE)
                    .multiply(HUNDRED)
                    .setScale(2, RoundingMode.HALF_UP);
        }

        private int rank() {
            return rank;
        }
    }

    /**
     * A perimeter norm is applied ONCE per material for the whole estimate, not once per position:
     * a master who lists both a wall lining and a ceiling has one room, and adding the two would
     * buy him twice the track. The larger per-metre figure wins — a wall lining needs a run at the
     * floor and one at the ceiling where a ceiling needs a single run.
     */
    private record PerimeterDemand(Material material, MaterialNorm norm) {
        private PerimeterDemand larger(PerimeterDemand other) {
            return other.norm.getQtyPerUnit().compareTo(norm.getQtyPerUnit()) > 0 ? other : this;
        }
    }
}
