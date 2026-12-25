package com.majstr.backend.service;

import com.majstr.backend.dto.CalculatedMaterialLine;
import com.majstr.backend.dto.CalculatedMaterialRow;
import com.majstr.backend.dto.MaterialApplyRequest;
import com.majstr.backend.dto.MaterialCalculationResponse;
import com.majstr.backend.dto.MaterialLineRequest;
import com.majstr.backend.dto.PerPositionAnswers;
import com.majstr.backend.dto.StoredMaterialParams;
import com.majstr.backend.entity.Estimate;
import com.majstr.backend.entity.EstimateItem;
import com.majstr.backend.entity.EstimateStatus;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.MasterMaterialPref;
import com.majstr.backend.entity.Material;
import com.majstr.backend.entity.MaterialNorm;
import com.majstr.backend.entity.MaterialPrefKey;
import com.majstr.backend.entity.NormBasis;
import com.majstr.backend.entity.PercentBaseKind;
import com.majstr.backend.entity.Project;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.repository.CatalogItemRepository;
import com.majstr.backend.repository.EstimateItemRepository;
import com.majstr.backend.repository.MasterMaterialPrefRepository;
import com.majstr.backend.repository.MaterialNormRepository;
import com.majstr.backend.repository.MaterialRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The calculator's arithmetic, and every way an earlier draft of it got the master the wrong amount
 * of material without anything looking broken.
 *
 * <p>Three of these are regressions on real bugs: a per-м.п. norm run against a per-м.п. position
 * (draft 1 converted units and bought several times too much), a norm surviving a catalog rebuild
 * (draft 2 keyed norms on a catalog id that V116 deletes), and a norm answering for a position of
 * ANOTHER trade (draft 3 fell back to name and unit alone, so one drywall line in an estimate of 39
 * bought the whole painting section's materials). The name keying itself is pinned in
 * {@code MaterialNormLookupIntegrationTest} and the shipped catalog in
 * {@code MaterialCalculatorIntegrationTest}, where a real schema can show them.</p>
 */
@ExtendWith(MockitoExtension.class)
class MaterialCalculatorServiceTest {

    private static final UUID OWNER = UUID.randomUUID();
    private static final UUID ESTIMATE = UUID.randomUUID();
    private static final BigDecimal NO_WASTE = BigDecimal.ZERO;

    @Mock EstimateService estimateService;
    @Mock EstimateItemRepository itemRepository;
    @Mock MaterialNormRepository normRepository;
    @Mock MaterialRepository materialRepository;
    @Mock MasterMaterialPrefRepository prefRepository;
    @Mock CatalogItemRepository catalogItemRepository;
    @Mock ShoppingListService shoppingListService;
    @Mock MaterialParamService paramService;
    @Mock MaterialAliasService aliasService;
    @Mock TileLayoutService tileLayoutService;

    @InjectMocks MaterialCalculatorService service;

    /** What {@link #given} hands back from {@code loadOwned}; a test may sign it first. */
    private final Estimate estimate = new Estimate();

    // --- units: the bug that made the first draft unusable ----------------------------------

    @Test
    void aLinearMetreNormMultipliesALinearMetreQuantityAndNothingIsConverted() {
        Material tape = material("TAPE", "Стрічка-серпянка", Unit.LINEAR_METER, null, null);
        given(item("Заповнення стиків", Unit.LINEAR_METER, "40", Trade.DRYWALL),
                norm(Trade.DRYWALL, "заповнення стиків", Unit.LINEAR_METER, tape, "1.05"));

        CalculatedMaterialLine line = only(calculate(NO_WASTE, null));

        assertThat(line.unit()).isEqualTo(Unit.LINEAR_METER);
        assertThat(line.baseQuantity()).isEqualByComparingTo("42");
        assertThat(line.sources()).singleElement()
                .satisfies(s -> assertThat(s.unit()).isEqualTo(Unit.LINEAR_METER));
    }

    /** A norm written for m² must never be reached by a position priced per м.п. — same name. */
    @Test
    void aNormForAnotherUnitOfTheSamePositionIsNotUsed() {
        Material glass = material("FIBER", "Склополотно", Unit.M2, null, null);
        given(item("Поклейка склополотна", Unit.LINEAR_METER, "10", Trade.DRYWALL),
                norm(Trade.DRYWALL, "поклейка склополотна", Unit.M2, glass, "1.1"));

        MaterialCalculationResponse result = calculate(NO_WASTE, null);

        assertThat(result.materials()).isEmpty();
        assertThat(result.coverage().trades()).isEmpty();
    }

    // --- accumulation -----------------------------------------------------------------------

    @Test
    void twoPositionsWantingTheSameMaterialBecomeOneRowWithBothSources() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, null, null);
        MaterialNorm walls = norm(Trade.DRYWALL, "монтаж на стіни", Unit.M2, sheet, "1.0");
        MaterialNorm ceiling = norm(Trade.DRYWALL, "монтаж на стелю", Unit.M2, sheet, "1.0");
        given(List.of(item("Монтаж на стіни", Unit.M2, "20", Trade.DRYWALL),
                        item("Монтаж на стелю", Unit.M2, "15", Trade.DRYWALL)),
                List.of(walls, ceiling));

        CalculatedMaterialLine line = only(calculate(NO_WASTE, null));

        assertThat(line.baseQuantity()).isEqualByComparingTo("35");
        assertThat(line.sources()).hasSize(2);
    }

    // --- coverage ---------------------------------------------------------------------------

    /**
     * The report names what it COUNTED, and stays silent about the rest. An earlier draft listed
     * every unanswered position; on the master's own estimate that filled the screen with 31 lines
     * of demolition and cleanup — «то думаю треба забрати» (his ruling, 2026-09-11).
     */
    @Test
    void aPositionWithNoNormIsNotCountedAndNamesNoTrade() {
        given(item("Монтаж арки з гіпсокартону", Unit.PIECE, "1", Trade.DRYWALL), (MaterialNorm) null);

        MaterialCalculationResponse result = calculate(NO_WASTE, null);

        assertThat(result.coverage().trades()).isEmpty();
        assertThat(result.coverage().otherWorks()).isFalse();
        assertThat(result.materials()).isEmpty();
    }

    /**
     * A surcharge is not work: it could never have a norm of its own, so it contributes no trade —
     * and the line it rides along with still contributes its own.
     */
    @Test
    void aPercentLineNamesNoTradeOfItsOwn() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, null, null);
        given(List.of(item("Монтаж на стіни", Unit.M2, "20", Trade.DRYWALL),
                        item("Монтаж на висоті (більше 3м)", Unit.PERCENT, "10", Trade.DRYWALL)),
                List.of(norm(Trade.DRYWALL, "монтаж на стіни", Unit.M2, sheet, "1.0")));

        MaterialCalculationResponse result = calculate(NO_WASTE, null);

        assertThat(result.coverage().trades()).containsExactly("DRYWALL");
    }

    /** A MATERIAL line is what he already decided to buy — explaining it back to him is noise. */
    @Test
    void aMaterialTheMasterAlreadyListedIsNotRecalculated() {
        given(List.of(item(ItemType.MATERIAL, "Лист ГКЛ", Unit.M2, "12", Trade.DRYWALL)), List.of());

        MaterialCalculationResponse result = calculate(NO_WASTE, null);

        assertThat(result.coverage().trades()).isEmpty();
        assertThat(result.materials()).isEmpty();
    }

    @Test
    void aNormSayingTheWorkConsumesNothingCountsAsCoveredAndBuysNothing() {
        given(item("Демонтаж перегородки з гіпсокартону", Unit.M2, "12", Trade.DRYWALL),
                norm(Trade.DRYWALL, "демонтаж перегородки з гіпсокартону", Unit.M2, null, null));

        MaterialCalculationResponse result = calculate(NO_WASTE, null);

        // The recorded «checked, consumes nothing» verdict still counts — the trade is named.
        assertThat(result.coverage().trades()).containsExactly("DRYWALL");
        assertThat(result.materials()).isEmpty();
    }

    /**
     * Masters keep their price list inside an estimate — «Штукатурні роботи (від) — 0 м²» — and on
     * the master's own test estimate 31 of 39 lines were exactly that. Each one reached a norm and
     * bought 0 of something: «звідки у матеріалах стільки матеріалів» (2026-09-11).
     */
    @Test
    void aPriceListRowWithNoQuantityIsNotCountedAndBuysNothing() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, null, null);
        given(item("Монтаж на стіни", Unit.M2, "0", Trade.DRYWALL),
                norm(Trade.DRYWALL, "монтаж на стіни", Unit.M2, sheet, "1.0"));

        MaterialCalculationResponse result = calculate(NO_WASTE, null);

        assertThat(result.materials()).isEmpty();
        assertThat(result.coverage().trades()).isEmpty();
        assertThat(result.coverage().otherWorks()).isFalse();
    }

    /**
     * {@code estimate_items.trade} is nullable by design (V125), so a COUNTED position may name no
     * trade at all. Omitting it would understate what was counted; folding it into {@code OTHER}
     * would erase a distinction V125 keeps on purpose — so it gets its own flag.
     */
    @Test
    void aCountedPositionWithNoTradeIsReportedAsOtherWorks() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, null, null);
        given(item("Монтаж на стіни", Unit.M2, "20", null),
                norm(Trade.DRYWALL, "монтаж на стіни", Unit.M2, sheet, "1.0"));

        MaterialCalculationResponse result = calculate(NO_WASTE, null);

        assertThat(result.coverage().trades()).isEmpty();
        assertThat(result.coverage().otherWorks()).isTrue();
    }

    /**
     * «Порахували матеріали для: Гіпсокартон, Малярні роботи» — the master's wording. The trades are
     * the POSITIONS' own, each named once, in the order the estimate mentions them. Reading the
     * NORM's trade instead would answer «Гіпсокартон» for every one of these lines.
     */
    @Test
    void theTradesAreNamedOnceEachInTheOrderTheEstimateMentionsThem() {
        Material putty = material("PUTTY", "Шпаклівка фінішна", Unit.KG, null, null);
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, null, null);
        Material glass = material("FIBER", "Склополотно", Unit.M2, null, null);
        given(List.of(item("Шпаклювання фінішне", Unit.M2, "30", Trade.PAINTER),
                        item("Монтаж на стіни", Unit.M2, "20", Trade.DRYWALL),
                        item("Поклейка склополотна", Unit.M2, "12", Trade.PAINTER)),
                List.of(norm(Trade.PAINTER, "шпаклювання фінішне", Unit.M2, putty, "1.2"),
                        norm(Trade.DRYWALL, "монтаж на стіни", Unit.M2, sheet, "1.0"),
                        norm(Trade.PAINTER, "поклейка склополотна", Unit.M2, glass, "1.1")));

        assertThat(calculate(NO_WASTE, null).coverage().trades())
                .containsExactly("PAINTER", "DRYWALL");
    }

    // --- which norm may answer for a position -----------------------------------------------

    @Test
    void aLineWithNoTradeAtAllStillFindsItsNorm() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, null, null);
        given(item("Монтаж на стіни", Unit.M2, "20", null),
                norm(Trade.DRYWALL, "монтаж на стіни", Unit.M2, sheet, "1.0"));

        assertThat(only(calculate(NO_WASTE, null)).baseQuantity()).isEqualByComparingTo("20");
    }

    /**
     * The master's own test estimate, reduced to two lines: «Шпаклювання фінішне» is a PAINTING
     * position for him, and the only norm for that name is a DRYWALL one. An earlier draft took it
     * anyway — «оце все з малярки не має взагалі попадати» (his ruling, 2026-09-11). The position is
     * left alone, and it names no trade in the coverage line either: nothing was counted for it.
     */
    @Test
    void aNormFromAnotherTradeIsNotAnAnswerForThisPosition() {
        Material putty = material("PUTTY", "Шпаклівка фінішна", Unit.KG, null, null);
        given(item("Шпаклювання фінішне", Unit.M2, "30", Trade.PAINTER),
                norm(Trade.DRYWALL, "шпаклювання фінішне", Unit.M2, putty, "1.2"));

        MaterialCalculationResponse result = calculate(NO_WASTE, null);

        assertThat(result.materials()).isEmpty();
        assertThat(result.coverage().trades()).isEmpty();
        assertThat(result.coverage().otherWorks()).isFalse();
    }

    /** A norm with no trade of its own is general — it is the one kind that answers for anyone. */
    @Test
    void aNormWithNoTradeAnswersForAPositionOfAnyTrade() {
        Material primer = material("PRIMER", "Ґрунтовка", Unit.LITRE, null, null);
        given(item("Грунтування", Unit.M2, "50", Trade.PAINTER),
                norm(null, "грунтування", Unit.M2, primer, "0.2"));

        assertThat(only(calculate(NO_WASTE, null)).baseQuantity()).isEqualByComparingTo("10");
    }

    /**
     * A general norm beside a trade-specific one is NOT a disagreement — it answers for anyone
     * (§25), so there is exactly one real candidate trade here and nothing to be ambiguous about.
     * Counting the null as a second value made a tradeless position refuse a set that was never in
     * conflict: the drywall sheet AND the general primer both belong on the list.
     */
    @Test
    void aGeneralNormBesideATradesOwnIsNotADisagreement() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, null, null);
        Material primer = material("PRIMER", "Ґрунтовка", Unit.LITRE, null, null);
        given(item("Монтаж на стіни", Unit.M2, "20", null),
                norm(Trade.DRYWALL, "монтаж на стіни", Unit.M2, sheet, "1.0"),
                norm(null, "монтаж на стіни", Unit.M2, primer, "0.1"));

        MaterialCalculationResponse result = calculate(NO_WASTE, null);

        assertThat(result.materials()).extracting(CalculatedMaterialLine::name)
                .containsExactlyInAnyOrder("Лист ГКЛ", "Ґрунтовка");
        // It still names no trade of its own — the position carries none, and the norm's is not the
        // position's (that rule is what keeps «Гіпсокартон» off a line that is not one).
        assertThat(result.coverage().trades()).isEmpty();
        assertThat(result.coverage().otherWorks()).isTrue();
    }

    @Test
    void normsFromTwoTradesThatDisagreeLeaveThePositionUncounted() {
        Material putty = material("PUTTY", "Шпаклівка", Unit.KG, null, null);
        Material glue = material("GLUE", "Клей", Unit.KG, null, null);
        given(item("Спірна позиція", Unit.M2, "10", null),
                norm(Trade.DRYWALL, "спірна позиція", Unit.M2, putty, "1.0"),
                norm(Trade.TILING, "спірна позиція", Unit.M2, glue, "5.0"));

        MaterialCalculationResponse result = calculate(NO_WASTE, null);

        assertThat(result.materials()).isEmpty();
        assertThat(result.coverage().trades()).isEmpty();
        assertThat(result.coverage().otherWorks()).isFalse();
    }

    /** The line's own trade settles it — the disagreement above is only a fallback problem. */
    @Test
    void thePositionsOwnTradeWinsOverAnotherTradesNorm() {
        Material putty = material("PUTTY", "Шпаклівка", Unit.KG, null, null);
        Material glue = material("GLUE", "Клей", Unit.KG, null, null);
        given(item("Спірна позиція", Unit.M2, "10", Trade.TILING),
                norm(Trade.DRYWALL, "спірна позиція", Unit.M2, putty, "1.0"),
                norm(Trade.TILING, "спірна позиція", Unit.M2, glue, "5.0"));

        CalculatedMaterialLine line = only(calculate(NO_WASTE, null));

        assertThat(line.name()).isEqualTo("Клей");
        assertThat(line.baseQuantity()).isEqualByComparingTo("50");
    }

    // --- waste and rounding -----------------------------------------------------------------

    @Test
    void theWasteAllowanceIsAppliedOnTopOfTheBaseQuantity() {
        Material wool = material("WOOL", "Мінеральна вата", Unit.M2, null, null);
        given(item("Утеплення", Unit.M2, "100", Trade.DRYWALL),
                norm(Trade.DRYWALL, "утеплення", Unit.M2, wool, "1.0"));

        CalculatedMaterialLine line = only(calculate(new BigDecimal("15"), null));

        assertThat(line.wastePercent()).isEqualByComparingTo("15");
        assertThat(line.baseQuantity()).isEqualByComparingTo("100");
        assertThat(line.quantity()).isEqualByComparingTo("115");
    }

    /**
     * Norms audit §1.1: a piece per piece of work, sold one by one, is not wasted — 12 breakers
     * × 1,10 rounded up to whole pieces bought 14, and one bought two.
     */
    @Test
    void aWholeNumberOfPiecesPerPieceOfWorkTakesNoAllowance() {
        Material breaker = material("BREAKER", "Автоматичний вимикач", Unit.PIECE, null, null);
        given(item("Встановлення автомата", Unit.PIECE, "12", Trade.ELECTRICAL),
                norm(Trade.ELECTRICAL, "встановлення автомата", Unit.PIECE, breaker, "1"));

        CalculatedMaterialLine line = only(calculate(new BigDecimal("10"), null));

        assertThat(line.quantity()).isEqualByComparingTo("12");
        assertThat(line.wastePercent()).isEqualByComparingTo("0");
    }

    /** Calculator review 2026-11-27: a set or a point is counted like a piece — one gate kit, not two. */
    @Test
    void aSetPerSetAndAPiecePerPointTakeNoAllowance() {
        Material kit = material("GATE_KIT", "Комплект фурнітури", Unit.SET, null, null);
        given(item("Монтаж фурнітури воріт", Unit.SET, "1", Trade.METAL),
                norm(Trade.METAL, "монтаж фурнітури воріт", Unit.SET, kit, "1"));
        assertThat(only(calculate(new BigDecimal("10"), null)).quantity()).isEqualByComparingTo("1");

        Material elbow = material("ELBOW", "Водорозетка", Unit.PIECE, null, null);
        given(item("Виводи по точках", Unit.POINT, "8", Trade.PLUMBING),
                norm(Trade.PLUMBING, "виводи по точках", Unit.POINT, elbow, "1"));
        assertThat(only(calculate(new BigDecimal("10"), null)).quantity()).isEqualByComparingTo("8");
    }

    /**
     * V227: a norm's own 0 is «no allowance», not «use the master's» — a fence panel bought whole. A
     * norm with no figure of its own (NULL) still takes his.
     */
    @Test
    void aNormsOwnZeroMeansNoAllowanceAndNoFigureMeansTheMasters() {
        Material panel = material("PANEL", "Панель огорожі", Unit.PIECE, null, null);
        Material post = material("POST", "Стовп", Unit.PIECE, null, null);
        given(item("Монтаж секції", Unit.LINEAR_METER, "5", Trade.METAL),
                wasted(norm(Trade.METAL, "монтаж секції", Unit.LINEAR_METER, panel, "0.4"), "0"),
                norm(Trade.METAL, "монтаж секції", Unit.LINEAR_METER, post, "0.4"));

        MaterialCalculationResponse result = calculate(new BigDecimal("10"), null);

        CalculatedMaterialLine panels = result.materials().stream()
                .filter(m -> m.materialId().equals(panel.getId())).findFirst().orElseThrow();
        CalculatedMaterialLine posts = result.materials().stream()
                .filter(m -> m.materialId().equals(post.getId())).findFirst().orElseThrow();
        assertThat(panels.quantity()).isEqualByComparingTo("2");
        assertThat(panels.wastePercent()).isEqualByComparingTo("0");
        assertThat(posts.quantity()).isEqualByComparingTo("3");
    }

    /** Pieces counted per m², or sold in a pack, are still bought with the allowance. */
    @Test
    void piecesPerSquareMetreOrInAPackKeepTheAllowance() {
        Material dowel = material("DOWEL", "Дюбель тарілчастий", Unit.PIECE, null, null);
        given(item("Утеплення фасаду", Unit.M2, "20", Trade.BUILDER),
                norm(Trade.BUILDER, "утеплення фасаду", Unit.M2, dowel, "5"));
        assertThat(only(calculate(new BigDecimal("10"), null)).quantity()).isEqualByComparingTo("110");

        Material screws = material("SCREW", "Саморізи", Unit.PIECE, "100", "пачка");
        given(item("Монтаж розетки", Unit.PIECE, "10", Trade.ELECTRICAL),
                norm(Trade.ELECTRICAL, "монтаж розетки", Unit.PIECE, screws, "4"));
        assertThat(only(calculate(new BigDecimal("10"), null)).wastePercent()).isEqualByComparingTo("10");
    }

    @Test
    void theMastersOwnAllowanceIsUsedWhenTheRequestNamesNone() {
        Material wool = material("WOOL", "Мінеральна вата", Unit.M2, null, null);
        given(item("Утеплення", Unit.M2, "100", Trade.DRYWALL),
                norm(Trade.DRYWALL, "утеплення", Unit.M2, wool, "1.0"));
        when(prefRepository.findByUserIdAndPrefKey(OWNER, MaterialPrefKey.WASTE_PERCENT))
                .thenReturn(Optional.of(pref(MaterialPrefKey.WASTE_PERCENT, "5")));

        MaterialCalculationResponse result = calculate(null, null);

        assertThat(result.wastePercent()).isEqualByComparingTo("5");
        assertThat(only(result).quantity()).isEqualByComparingTo("105");
    }

    @Test
    void withNoAllowanceAnywhereTenPercentIsApplied() {
        Material wool = material("WOOL", "Мінеральна вата", Unit.M2, null, null);
        given(item("Утеплення", Unit.M2, "100", Trade.DRYWALL),
                norm(Trade.DRYWALL, "утеплення", Unit.M2, wool, "1.0"));

        assertThat(calculate(null, null).wastePercent()).isEqualByComparingTo("10");
    }

    /**
     * Two positions can consume ONE material and waste it differently — adhesive combed onto a flat
     * wall is not the same loss as the same bag worked into a stair nose — so each amount is grown
     * by its OWN norm's allowance as it arrives.
     *
     * <p>The bucket used to take the MAXIMUM of the allowances it saw and apply that to everything
     * in it, which bought the flat wall's 100 m² of adhesive for a loss only the stairs have.</p>
     */
    @Test
    void eachPositionsAmountIsGrownByItsOwnNormsAllowance() {
        Material glue = material("TILE_ADHESIVE_C2", "Клей для плитки C2", Unit.KG, null, null);
        MaterialNorm wall =
                wasted(norm(Trade.TILING, "укладання плитки 600х600", Unit.M2, glue, "1.0"), "5");
        MaterialNorm stairs =
                wasted(norm(Trade.TILING, "облицювання сходів плиткою", Unit.M2, glue, "2.0"), "20");
        given(List.of(item("Укладання плитки 600х600", Unit.M2, "100", Trade.TILING),
                        item("Облицювання сходів плиткою", Unit.M2, "10", Trade.TILING)),
                List.of(wall, stairs));

        CalculatedMaterialLine line = only(calculate(NO_WASTE, null));

        // 100 × 1,05 + 20 × 1,2 = 129. The maximum would have been 120 × 1,2 = 144.
        assertThat(line.baseQuantity()).isEqualByComparingTo("120");
        assertThat(line.quantity()).as("each position's own allowance, not the worst of them")
                .isEqualByComparingTo("129");
        // One line still states ONE percent, and it is what the two allowances came to: 129/120.
        assertThat(line.wastePercent()).isEqualByComparingTo("7.5");
    }

    /**
     * Every shipped norm today carries 0 (V127), so the allowance in play is the master's own one
     * for all of them — and the figure he reads back has to be HIS number, not a division's
     * rounding of it. A bucket that never mixes allowances hands the one it was given straight back.
     */
    @Test
    void oneSharedAllowanceIsReportedExactlyAsItWasGiven() {
        Material glue = material("TILE_ADHESIVE_C2", "Клей для плитки C2", Unit.KG, null, null);
        given(List.of(item("Укладання плитки 600х600", Unit.M2, "100", Trade.TILING),
                        item("Облицювання сходів плиткою", Unit.M2, "10", Trade.TILING)),
                List.of(norm(Trade.TILING, "укладання плитки 600х600", Unit.M2, glue, "1.0"),
                        norm(Trade.TILING, "облицювання сходів плиткою", Unit.M2, glue, "2.0")));

        CalculatedMaterialLine line = only(calculate(new BigDecimal("15"), null));

        assertThat(line.wastePercent().toPlainString())
                .as("his own figure, verbatim").isEqualTo("15");
        assertThat(line.quantity()).isEqualByComparingTo("138");
    }

    /**
     * A norm WITH an allowance of its own overrides the master's global one. That means THIS
     * material is wasted differently in THIS work, not that he is careless — so the response still
     * reports the figure he asked for while the line reports what was actually applied to it.
     */
    @Test
    void aNormsOwnAllowanceOverridesTheMastersGlobalOne() {
        Material glue = material("TILE_ADHESIVE_C2", "Клей для плитки C2", Unit.KG, null, null);
        given(item("Облицювання сходів плиткою", Unit.M2, "100", Trade.TILING),
                wasted(norm(Trade.TILING, "облицювання сходів плиткою", Unit.M2, glue, "1.0"), "25"));

        MaterialCalculationResponse result = calculate(new BigDecimal("5"), null);

        assertThat(result.wastePercent())
                .as("what he asked for, unchanged").isEqualByComparingTo("5");
        assertThat(only(result).wastePercent()).isEqualByComparingTo("25");
        assertThat(only(result).quantity()).isEqualByComparingTo("125");
    }

    /** Half a bag is not sold, and being one bag short stops the work — so rounding is always UP. */
    @Test
    void aPackagedMaterialIsRoundedUpToAWholePackage() {
        Material putty = material("PUTTY", "Шпаклівка фінішна", Unit.KG, "25", "мішок");
        given(item("Шпаклювання", Unit.M2, "23", Trade.DRYWALL),
                norm(Trade.DRYWALL, "шпаклювання", Unit.M2, putty, "1.1"));

        CalculatedMaterialLine line = only(calculate(NO_WASTE, null));

        assertThat(line.baseQuantity()).isEqualByComparingTo("25.3");
        assertThat(line.packages()).isEqualTo(2);
        assertThat(line.packageName()).isEqualTo("мішок");
        assertThat(line.quantity()).isEqualByComparingTo("50");
    }

    @Test
    void aLooseMaterialIsRoundedUpToAWholeUnit() {
        Material wool = material("WOOL", "Мінеральна вата", Unit.M2, null, null);
        given(item("Утеплення", Unit.M2, "10", Trade.DRYWALL),
                norm(Trade.DRYWALL, "утеплення", Unit.M2, wool, "1.05"));

        CalculatedMaterialLine line = only(calculate(NO_WASTE, null));

        assertThat(line.baseQuantity()).isEqualByComparingTo("10.5");
        assertThat(line.quantity()).isEqualByComparingTo("11");
        assertThat(line.packages()).isNull();
    }

    // --- the layout surcharge lines scale the tile of the position they ride on -----------------

    @Test
    void aDiagonalLineScalesTheTileOfItsPositionByTheDiagonalFigure() {
        assertThat(tileFor(PercentBaseKind.POSITION, "Укладання плитки по діагоналі (плюс % до м.кв.)"))
                .isEqualByComparingTo("21");
    }

    @Test
    void aHerringboneLineScalesTheTileOfItsPositionByTheHerringboneFigure() {
        assertThat(tileFor(PercentBaseKind.POSITION, "Укладання плитки ялинкою (плюс % до м.кв.)"))
                .isEqualByComparingTo("21.8");
    }

    @Test
    void aTotalBasedHerringboneLineMarksEveryPosition() {
        assertThat(tileFor(PercentBaseKind.TOTAL, "Укладання плитки ялинкою (плюс % до м.кв.)"))
                .isEqualByComparingTo("21.8");
    }

    @Test
    void aPositionMarkedBothDiagonalAndHerringboneTakesTheHerringboneFigure() {
        Material tile = material("CERAMIC_TILE_300X600", "Плитка", Unit.M2, null, null);
        EstimateItem laying = item("Укладання плитки 300х600", Unit.M2, "20", Trade.TILING);
        given(List.of(laying,
                        surcharge("Укладання плитки по діагоналі (плюс % до м.кв.)", PercentBaseKind.POSITION, laying),
                        surcharge("Укладання плитки ялинкою (плюс % до м.кв.)", PercentBaseKind.POSITION, laying)),
                List.of(norm(Trade.TILING, "укладання плитки 300х600", Unit.M2, tile, "1.00")));

        assertThat(only(calculate(NO_WASTE, null)).baseQuantity()).isEqualByComparingTo("21.8");
    }

    @Test
    void aLayoutLineDoesNotScaleTheAdhesiveOfThatPosition() {
        Material adhesive = material("TILE_ADHESIVE", "Клей для плитки", Unit.KG, null, null);
        EstimateItem laying = item("Укладання плитки 300х600", Unit.M2, "20", Trade.TILING);
        given(List.of(laying,
                        surcharge("Укладання плитки ялинкою (плюс % до м.кв.)", PercentBaseKind.POSITION, laying)),
                List.of(norm(Trade.TILING, "укладання плитки 300х600", Unit.M2, adhesive, "5")));

        assertThat(only(calculate(NO_WASTE, null)).baseQuantity()).isEqualByComparingTo("100");
    }

    /** The tile of one 20 m² laying position with one surcharge line of {@code kind}, no allowance. */
    private BigDecimal tileFor(PercentBaseKind kind, String surchargeName) {
        Material tile = material("CERAMIC_TILE_300X600", "Плитка", Unit.M2, null, null);
        EstimateItem laying = item("Укладання плитки 300х600", Unit.M2, "20", Trade.TILING);
        given(List.of(laying, surcharge(surchargeName, kind, laying)),
                List.of(norm(Trade.TILING, "укладання плитки 300х600", Unit.M2, tile, "1.00")));
        return only(calculate(NO_WASTE, null)).baseQuantity();
    }

    private EstimateItem surcharge(String name, PercentBaseKind kind, EstimateItem base) {
        EstimateItem line = item(name, Unit.PERCENT, "15", Trade.TILING);
        line.setPercentBaseKind(kind);
        if (kind == PercentBaseKind.POSITION) {
            line.setPercentBaseItemIds(new java.util.ArrayList<>(List.of(base.getId())));
        }
        return line;
    }

    /** Exactly one package must not become two — CEILING has to see an exact division. */
    @Test
    void anExactNumberOfPackagesIsNotRoundedUpToOneMore() {
        Material putty = material("PUTTY", "Шпаклівка фінішна", Unit.KG, "25", "мішок");
        given(item("Шпаклювання", Unit.M2, "50", Trade.DRYWALL),
                norm(Trade.DRYWALL, "шпаклювання", Unit.M2, putty, "1.0"));

        assertThat(only(calculate(NO_WASTE, null)).packages()).isEqualTo(2);
    }

    @Test
    void theSheetSizeHabitDecidesHowManySheetsAreBought() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, "3.0", "лист");
        given(item("Монтаж на стіни", Unit.M2, "36", Trade.DRYWALL),
                norm(Trade.DRYWALL, "монтаж на стіни", Unit.M2, sheet, "1.0"));
        when(prefRepository.findByUserIdAndPrefKey(OWNER, MaterialPrefKey.GKL_SHEET))
                .thenReturn(Optional.of(pref(MaterialPrefKey.GKL_SHEET, "1200x3000")));

        CalculatedMaterialLine line = only(calculate(NO_WASTE, null));

        // 36 m² of a 3.6 m² sheet is 10, not the 12 the shipped 3.0 m² default would have bought.
        assertThat(line.packageSize()).isEqualByComparingTo("3.6");
        assertThat(line.packages()).isEqualTo(10);
    }

    /**
     * The habit is about FLAT sheets. «GKL_SHEET_ARCH» is a different product with its own package
     * (an arched sheet is sold thinner and smaller), and a prefix match handed it the master's
     * 1200×3000 area — so the calculator bought 10 arched sheets where 12 are needed, and he is
     * short on site with no way to see why.
     */
    @Test
    void theSheetSizeHabitDoesNotReachADifferentSheetProduct() {
        Material arch = material("GKL_SHEET_ARCH", "Лист ГКЛ арочний", Unit.M2, "3.0", "лист");
        given(item("Монтаж арки", Unit.M2, "36", Trade.DRYWALL),
                norm(Trade.DRYWALL, "монтаж арки", Unit.M2, arch, "1.0"));
        when(prefRepository.findByUserIdAndPrefKey(OWNER, MaterialPrefKey.GKL_SHEET))
                .thenReturn(Optional.of(pref(MaterialPrefKey.GKL_SHEET, "1200x3000")));

        CalculatedMaterialLine line = only(calculate(NO_WASTE, null));

        assertThat(line.packageSize()).isEqualByComparingTo("3.0");
        assertThat(line.packages()).isEqualTo(12);
    }

    // --- the perimeter parameter ------------------------------------------------------------

    @Test
    void aPerimeterNormIsReportedAsAMissingParameterRatherThanGuessedFromTheArea() {
        Material track = material("PROFILE_UD", "Профіль UD 27×28", Unit.LINEAR_METER, null, null);
        given(item("Монтаж на стелю", Unit.M2, "20", Trade.DRYWALL),
                perimeterNorm(Trade.DRYWALL, "монтаж на стелю", Unit.M2, track, "1.05"));

        MaterialCalculationResponse result = calculate(NO_WASTE, null);

        assertThat(result.materials()).isEmpty();
        assertThat(result.parameters()).singleElement().satisfies(p -> {
            assertThat(p.parameter()).isEqualTo("PERIMETER");
            assertThat(p.materialName()).isEqualTo("Профіль UD 27×28");
        });
        // The position is still counted: its other materials are known, only this one figure is not.
        assertThat(result.coverage().trades()).containsExactly("DRYWALL");
    }

    /**
     * The bound was declared beside the thickness's and the section's and then applied to neither
     * the query string nor the stored row (V145), so the one answer asked ONCE for the whole
     * estimate was the only unbounded one. A typo of three extra digits is IGNORED exactly as a
     * per-position answer out of range is: the card asks again instead of putting a six-digit coil
     * of profile on the list.
     */
    @Test
    void aPerimeterBeyondTheBoundIsAskedAgainInsteadOfBought() {
        Material track = material("PROFILE_UD", "Профіль UD 27×28", Unit.LINEAR_METER, null, null);
        given(item("Монтаж на стелю", Unit.M2, "20", Trade.DRYWALL),
                perimeterNorm(Trade.DRYWALL, "монтаж на стелю", Unit.M2, track, "1.05"));

        MaterialCalculationResponse result = calculate(NO_WASTE,
                MaterialCalculatorService.MAX_PERIMETER_M.add(BigDecimal.ONE));

        assertThat(result.materials()).isEmpty();
        assertThat(result.perimeter()).isNull();
        assertThat(result.parameters()).singleElement()
                .satisfies(parameter -> assertThat(parameter.parameter()).isEqualTo("PERIMETER"));
    }

    /** One room, one perimeter: a wall AND a ceiling position must not buy the track twice. */
    @Test
    void aPerimeterNormIsAppliedOncePerEstimateAndTheLargerFigureWins() {
        Material track = material("PROFILE_UD", "Профіль UD 27×28", Unit.LINEAR_METER, null, null);
        given(List.of(item("Монтаж на стелю", Unit.M2, "20", Trade.DRYWALL),
                        item("Монтаж на стіни", Unit.M2, "30", Trade.DRYWALL)),
                List.of(perimeterNorm(Trade.DRYWALL, "монтаж на стелю", Unit.M2, track, "1.05"),
                        perimeterNorm(Trade.DRYWALL, "монтаж на стіни", Unit.M2, track, "2.1")));

        CalculatedMaterialLine line = only(calculate(NO_WASTE, new BigDecimal("20")));

        assertThat(line.baseQuantity()).isEqualByComparingTo("42");
        assertThat(line.sources()).singleElement().satisfies(s -> {
            assertThat(s.basis()).isEqualTo(NormBasis.PERIMETER);
            assertThat(s.quantity()).isEqualByComparingTo("20");
            assertThat(s.estimateItemId()).isNull();
        });
    }

    // --- the section parameter: a короб asks per POSITION ------------------------------------

    /**
     * The length is on the estimate line; the розгортка is not, and a per-м.п. board figure would be
     * wrong by a factor of six. So the position NAMES ITSELF in the question — «який переріз у
     * короба (прямого)?» — rather than the screen showing one anonymous box to fill in.
     */
    @Test
    void aSectionNormIsReportedWithItsPositionRatherThanGuessedFromTheLength() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, null, null);
        EstimateItem box = item("Монтаж короба (прямого)", Unit.LINEAR_METER, "12", Trade.DRYWALL);
        given(box, sectionNorm(Trade.DRYWALL, "монтаж короба (прямого)",
                Unit.LINEAR_METER, sheet, "1.0"));

        MaterialCalculationResponse result = calculate(NO_WASTE, null, null);

        assertThat(result.materials()).isEmpty();
        assertThat(result.parameters()).singleElement().satisfies(p -> {
            assertThat(p.parameter()).isEqualTo("SECTION");
            assertThat(p.materialName()).isEqualTo("Лист ГКЛ");
            assertThat(p.estimateItemId()).isEqualTo(box.getId());
            assertThat(p.positionName()).isEqualTo("Монтаж короба (прямого)");
        });
        // Counted, like the perimeter case: we know this position's materials, not one figure.
        assertThat(result.coverage().trades()).containsExactly("DRYWALL");
    }

    /** «12 м.п. × переріз 0,4 м × 2,2 = 10,56 м²» — the m² is computed, never typed. */
    @Test
    void aSectionNormMultipliesTheLengthByTheSectionTheMasterTyped() {
        Material rib = material("PROFILE_CD", "Профіль CD 60×27", Unit.LINEAR_METER, null, null);
        EstimateItem box = item("Монтаж короба (прямого)", Unit.LINEAR_METER, "12", Trade.DRYWALL);
        given(box, sectionNorm(Trade.DRYWALL, "монтаж короба (прямого)",
                Unit.LINEAR_METER, rib, "2.2"));

        CalculatedMaterialLine line = only(calculate(NO_WASTE, null, box.getId() + ":0.4"));

        assertThat(line.baseQuantity()).isEqualByComparingTo("10.56");
        assertThat(line.sources()).singleElement().satisfies(s -> {
            assertThat(s.basis()).isEqualTo(NormBasis.SECTION);
            assertThat(s.quantity()).isEqualByComparingTo("12");
            // Carried apart from the coefficient, which stays the norm's own editable figure.
            assertThat(s.param()).isEqualByComparingTo("0.4");
            assertThat(s.qtyPerUnit()).isEqualByComparingTo("2.2");
        });
    }

    /**
     * Unlike the perimeter, which is one room's one figure, a короб and a ніша are two boxes. Merging
     * them — or letting one answer stand for both — is silently wrong for one of them.
     */
    @Test
    void twoBoxesEachApplyTheirOwnSectionAndAreNeverMerged() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, null, null);
        EstimateItem straight = item("Монтаж короба (прямого)", Unit.LINEAR_METER, "10", Trade.DRYWALL);
        EstimateItem niche = item("Монтаж ніші", Unit.LINEAR_METER, "4", Trade.DRYWALL);
        given(List.of(straight, niche),
                List.of(sectionNorm(Trade.DRYWALL, "монтаж короба (прямого)",
                                Unit.LINEAR_METER, sheet, "1.0"),
                        sectionNorm(Trade.DRYWALL, "монтаж ніші", Unit.LINEAR_METER, sheet, "1.0")));

        CalculatedMaterialLine line = only(calculate(NO_WASTE, null,
                straight.getId() + ":0.4," + niche.getId() + ":1.2"));

        // 10 × 0,4 + 4 × 1,2 = 8,8. One section for both would have read 5,6 or 16,8.
        assertThat(line.baseQuantity()).isEqualByComparingTo("8.8");
        assertThat(line.sources()).hasSize(2);
    }

    /**
     * The half of a короб that V127's existing rule already answers: the UD track runs ALONG the box,
     * so it is per м.п. of the position's own unit and must not wait on a figure it never needed.
     */
    @Test
    void aQuantityNormOnTheSamePositionIsAnsweredWithNoSectionAtAll() {
        Material track = material("PROFILE_UD", "Профіль UD 27×28", Unit.LINEAR_METER, null, null);
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, null, null);
        EstimateItem box = item("Монтаж короба (прямого)", Unit.LINEAR_METER, "12", Trade.DRYWALL);
        given(box,
                norm(Trade.DRYWALL, "монтаж короба (прямого)", Unit.LINEAR_METER, track, "2.1"),
                sectionNorm(Trade.DRYWALL, "монтаж короба (прямого)",
                        Unit.LINEAR_METER, sheet, "1.0"));

        MaterialCalculationResponse result = calculate(NO_WASTE, null, null);

        assertThat(only(result).name()).isEqualTo("Профіль UD 27×28");
        assertThat(only(result).baseQuantity()).isEqualByComparingTo("25.2");
        assertThat(result.parameters()).singleElement()
                .satisfies(p -> assertThat(p.materialName()).isEqualTo("Лист ГКЛ"));
    }

    /**
     * The ids belong to estimate lines the master is still editing, so a stale or fat-fingered entry
     * is ordinary. It re-asks the question; a 400 would be an empty screen with no way forward.
     */
    @Test
    void aMalformedSectionEntryIsIgnoredRatherThanRejected() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, null, null);
        EstimateItem box = item("Монтаж короба (прямого)", Unit.LINEAR_METER, "12", Trade.DRYWALL);
        given(box, sectionNorm(Trade.DRYWALL, "монтаж короба (прямого)",
                Unit.LINEAR_METER, sheet, "1.0"));

        MaterialCalculationResponse result = calculate(NO_WASTE, null,
                "not-a-uuid:0.4,," + box.getId() + ":abc," + UUID.randomUUID() + ":0.5");

        assertThat(result.materials()).isEmpty();
        assertThat(result.parameters()).singleElement()
                .satisfies(p -> assertThat(p.parameter()).isEqualTo("SECTION"));
    }

    // --- STEP: the one basis that divides (V152) ---------------------------------------------

    /**
     * An underfloor loop is laid at a spacing the name does not carry, so it is asked per position
     * with the norm's suggestion pre-filled visibly — like a thickness, never applied silently.
     */
    @Test
    void aStepNormIsAskedForWithItsSuggestion() {
        Material pipe = material("UFH_PIPE", "Труба для теплої підлоги", Unit.LINEAR_METER, null, null);
        EstimateItem floor = item("Монтаж трубної системи тепла підлога з утеплювачем", Unit.M2, "20",
                Trade.PLUMBING);
        given(floor, stepNorm(Trade.PLUMBING, "монтаж трубної системи тепла підлога з утеплювачем",
                Unit.M2, pipe, "975", "150"));

        MaterialCalculationResponse result = calculate(NO_WASTE, null, null);

        assertThat(result.materials()).isEmpty();
        assertThat(result.parameters()).singleElement().satisfies(p -> {
            assertThat(p.parameter()).isEqualTo("STEP");
            assertThat(p.estimateItemId()).isEqualTo(floor.getId());
            assertThat(p.suggested()).isEqualByComparingTo("150");
        });
    }

    /** «20 м² × 975 ÷ 150 мм = 130 м», and a tighter loop buys more pipe, not less. */
    @Test
    void aStepNormDividesByTheSpacingTheMasterTyped() {
        Material pipe = material("UFH_PIPE", "Труба для теплої підлоги", Unit.LINEAR_METER, null, null);
        EstimateItem floor = item("Монтаж трубної системи тепла підлога з утеплювачем", Unit.M2, "20",
                Trade.PLUMBING);
        given(floor, stepNorm(Trade.PLUMBING, "монтаж трубної системи тепла підлога з утеплювачем",
                Unit.M2, pipe, "975", "150"));

        CalculatedMaterialLine at150 = only(calculateWithSteps(StoredMaterialParams.EMPTY,
                floor.getId() + ":150"));
        assertThat(at150.baseQuantity()).isEqualByComparingTo("130");
        assertThat(at150.sources()).singleElement().satisfies(s -> {
            assertThat(s.basis()).isEqualTo(NormBasis.STEP);
            assertThat(s.param()).isEqualByComparingTo("150");
            assertThat(s.qtyPerUnit()).isEqualByComparingTo("975");
        });

        CalculatedMaterialLine at100 = only(calculateWithSteps(StoredMaterialParams.EMPTY,
                floor.getId() + ":100"));
        assertThat(at100.baseQuantity()).isEqualByComparingTo("195");
    }

    /** A spacing answered on another device rides back, and one above the bound is ignored. */
    @Test
    void aStoredStepAnswersAndAnAbsurdOneIsIgnored() {
        Material pipe = material("UFH_PIPE", "Труба для теплої підлоги", Unit.LINEAR_METER, null, null);
        EstimateItem floor = item("Монтаж трубної системи тепла підлога з утеплювачем", Unit.M2, "10",
                Trade.PLUMBING);
        given(floor, stepNorm(Trade.PLUMBING, "монтаж трубної системи тепла підлога з утеплювачем",
                Unit.M2, pipe, "975", "150"));
        StoredMaterialParams stored = new StoredMaterialParams(null, Map.of(), Map.of(),
                Map.of(floor.getId(), new BigDecimal("200")), Map.of(), Map.of(), Map.of(), Map.of());

        MaterialCalculationResponse result = calculateWithSteps(stored, null);
        assertThat(result.parameters()).isEmpty();
        assertThat(only(result).baseQuantity()).isEqualByComparingTo("48.75"); // 10 × 975 ÷ 200
        assertThat(result.answers().steps()).containsEntry(floor.getId(), new BigDecimal("200"));

        MaterialCalculationResponse typo = calculateWithSteps(StoredMaterialParams.EMPTY,
                floor.getId() + ":1500");
        assertThat(typo.parameters()).singleElement()
                .satisfies(p -> assertThat(p.parameter()).isEqualTo("STEP"));
    }

    // --- SIDES: a fence counted from its sides (V227) -----------------------------------------

    /**
     * 25 + 15 + 25 m in one run and a 10 m run past the gate: 10 + 6 + 10 + 4 = 30 panels on 30 + 2
     * posts — no allowance on either, and until the sides are given, both are asked for, not guessed.
     */
    @Test
    void aFenceIsCountedSideBySideWithAnEndPostPerRun() {
        Material panel = material("PANEL_3D", "Панель 3D-огорожі", Unit.PIECE, null, null);
        Material post = material("POST_3D", "Стовп для 3D-огорожі", Unit.PIECE, null, null);
        EstimateItem fence = item("Монтаж секції 3D-сітки", Unit.LINEAR_METER, "75", Trade.METAL);
        MaterialNorm panels = wasted(basisNorm(Trade.METAL, "монтаж секції 3d-сітки", Unit.LINEAR_METER,
                panel, "1", NormBasis.SIDES, null), "0");
        panels.setBaselineParam(new BigDecimal("2.5"));
        MaterialNorm posts = wasted(basisNorm(Trade.METAL, "монтаж секції 3d-сітки", Unit.LINEAR_METER,
                post, "1", NormBasis.SIDES, null), "0");
        posts.setBaselineParam(new BigDecimal("2.5"));
        posts.setQtyPerRun(BigDecimal.ONE);
        given(fence, panels, posts);

        MaterialCalculationResponse asked = calculateWith(StoredMaterialParams.EMPTY, PerPositionAnswers.NONE);
        assertThat(asked.materials()).isEmpty();
        assertThat(asked.parameters()).hasSize(2)
                .allSatisfy(p -> {
                    assertThat(p.parameter()).isEqualTo("SIDES");
                    assertThat(p.estimateItemId()).isEqualTo(fence.getId());
                    assertThat(p.suggested()).isNull();
                });

        StoredMaterialParams stored = new StoredMaterialParams(null, Map.of(), Map.of(), Map.of(), Map.of(),
                Map.of(), Map.of(), Map.of(fence.getId(), "25 + 15 + 25; 10"));
        MaterialCalculationResponse result = calculateWith(stored, PerPositionAnswers.NONE);

        assertThat(result.parameters()).isEmpty();
        assertThat(result.materials()).hasSize(2);
        assertThat(lineOf(result, panel).quantity()).isEqualByComparingTo("30");
        assertThat(lineOf(result, panel).wastePercent()).isEqualByComparingTo("0");
        assertThat(lineOf(result, post).quantity()).isEqualByComparingTo("32");
    }

    // --- LENGTH / REINFORCEMENT / CHASE_SECTION: three more per-position figures (V168) -------

    /** A riser is sold per piece; its pipe is 2 risers × 3,0 m = 6 m, the length suggested. */
    @Test
    void aLengthNormMultipliesByTheMetresAndIsSuggested() {
        Material pipe = material("PIPE_SEWER_110", "Труба каналізаційна", Unit.LINEAR_METER, null, null);
        EstimateItem riser = item("Заміна стояка", Unit.PIECE, "2", Trade.PLUMBING);
        given(riser, basisNorm(Trade.PLUMBING, "заміна стояка", Unit.PIECE, pipe, "1", NormBasis.LENGTH, "3.0"));

        MaterialCalculationResponse asked = calculateWith(StoredMaterialParams.EMPTY, PerPositionAnswers.NONE);
        assertThat(asked.materials()).isEmpty();
        assertThat(asked.parameters()).singleElement().satisfies(p -> {
            assertThat(p.parameter()).isEqualTo("LENGTH");
            assertThat(p.suggested()).isEqualByComparingTo("3.0");
        });

        CalculatedMaterialLine line = only(calculateWith(StoredMaterialParams.EMPTY,
                new PerPositionAnswers(null, null, null, riser.getId() + ":3", null, null)));
        assertThat(line.baseQuantity()).isEqualByComparingTo("6");
        assertThat(line.sources()).singleElement().satisfies(s -> {
            assertThat(s.basis()).isEqualTo(NormBasis.LENGTH);
            assertThat(s.param()).isEqualByComparingTo("3");
        });
    }

    /** The design's number, never ours: asked with no suggestion, and an absurd ratio is ignored. */
    @Test
    void aRebarRatioIsAskedWithoutASuggestionAndMultipliesTheVolume() {
        Material rebar = material("REBAR", "Арматура", Unit.KG, null, null);
        EstimateItem slab = item("Фундаментна плита", Unit.M3, "12", Trade.BUILDER);
        given(slab, basisNorm(Trade.BUILDER, "фундаментна плита", Unit.M3, rebar, "1", NormBasis.REINFORCEMENT, null));

        assertThat(calculateWith(StoredMaterialParams.EMPTY, PerPositionAnswers.NONE).parameters())
                .singleElement().satisfies(p -> {
                    assertThat(p.parameter()).isEqualTo("REINFORCEMENT");
                    assertThat(p.suggested()).isNull();
                });
        StoredMaterialParams stored = new StoredMaterialParams(null, Map.of(), Map.of(), Map.of(), Map.of(),
                Map.of(slab.getId(), new BigDecimal("120")), Map.of(), Map.of());
        assertThat(only(calculateWith(stored, PerPositionAnswers.NONE)).baseQuantity())
                .isEqualByComparingTo("1440"); // 12 м³ × 120 кг/м³
        assertThat(calculateWith(StoredMaterialParams.EMPTY,
                new PerPositionAnswers(null, null, null, null, slab.getId() + ":1200", null)).parameters())
                .singleElement().satisfies(p -> assertThat(p.parameter()).isEqualTo("REINFORCEMENT"));
    }

    /** A 40×40 chase is four 20×20 chases' worth of gypsum, which one SECTION sum could not say. */
    @Test
    void aChaseSectionMultipliesBySquareCentimetres() {
        Material gypsum = material("GYPSUM_BUILDING", "Гіпс будівельний", Unit.KG, null, null);
        EstimateItem chase = item("Закладення штроб", Unit.LINEAR_METER, "50", Trade.ELECTRICAL);
        given(chase, basisNorm(Trade.ELECTRICAL, "закладення штроб", Unit.LINEAR_METER, gypsum, "0.1",
                NormBasis.CHASE_SECTION, "4"));

        assertThat(only(calculateWith(StoredMaterialParams.EMPTY,
                new PerPositionAnswers(null, null, null, null, null, chase.getId() + ":4"))).baseQuantity())
                .isEqualByComparingTo("20"); // 50 м × 4 см² × 0,1
        assertThat(only(calculateWith(StoredMaterialParams.EMPTY,
                new PerPositionAnswers(null, null, null, null, null, chase.getId() + ":16"))).baseQuantity())
                .isEqualByComparingTo("80");
    }

    // --- THICKNESS: the millimetres are the bill (V137) ---------------------------------------

    /**
     * «Штукатурка стін (до 2 см)» names a BOUND, not a thickness, and the same position is 15 mm on
     * one wall and 8 on another. The figure is asked for, with the norm's own suggestion attached so
     * the app can pre-fill it VISIBLY — open-questions §15: announced, never silently applied.
     */
    @Test
    void aThicknessNormIsAskedForAndCarriesTheSuggestionItDoesNotApply() {
        Material plaster = material("PLASTER_GYPSUM", "Штукатурка гіпсова", Unit.KG, "30", "мішок");
        EstimateItem walls = item("Штукатурка стін (до 2 см)", Unit.M2, "20", Trade.PAINTER);
        given(walls, thicknessNorm(Trade.PAINTER, "штукатурка стін (до 2 см)",
                Unit.M2, plaster, "0.95", "15"));

        MaterialCalculationResponse result = calculate(NO_WASTE, null, null);

        assertThat(result.materials()).isEmpty();
        assertThat(result.parameters()).singleElement().satisfies(p -> {
            assertThat(p.parameter()).isEqualTo("THICKNESS");
            assertThat(p.materialName()).isEqualTo("Штукатурка гіпсова");
            assertThat(p.estimateItemId()).isEqualTo(walls.getId());
            assertThat(p.positionName()).isEqualTo("Штукатурка стін (до 2 см)");
            assertThat(p.suggested()).isEqualByComparingTo("15");
        });
        assertThat(result.coverage().trades()).containsExactly("PAINTER");
    }

    /** «20 м² × 15 мм × 0,95 = 285 кг» — the coefficient is per m² PER MILLIMETRE. */
    @Test
    void aThicknessNormMultipliesTheAreaByTheMillimetresTheMasterTyped() {
        Material plaster = material("PLASTER_GYPSUM", "Штукатурка гіпсова", Unit.KG, null, null);
        EstimateItem walls = item("Штукатурка стін (до 2 см)", Unit.M2, "20", Trade.PAINTER);
        given(walls, thicknessNorm(Trade.PAINTER, "штукатурка стін (до 2 см)",
                Unit.M2, plaster, "0.95", "15"));

        CalculatedMaterialLine line = only(calculate(NO_WASTE, null, null, walls.getId() + ":15"));

        assertThat(line.baseQuantity()).isEqualByComparingTo("285");
        assertThat(line.sources()).singleElement().satisfies(s -> {
            assertThat(s.basis()).isEqualTo(NormBasis.THICKNESS);
            assertThat(s.param()).isEqualByComparingTo("15");
            assertThat(s.qtyPerUnit()).isEqualByComparingTo("0.95");
        });
    }

    /**
     * One estimate plasters walls at 15 mm and a ceiling at 10. The answer belongs to the POSITION,
     * which is the whole reason this is not a master preference: one number would be wrong for one
     * of the two, and nothing on the screen would say so.
     */
    @Test
    void twoLayersEachApplyTheirOwnThicknessAndAreNeverMerged() {
        Material plaster = material("PLASTER_GYPSUM", "Штукатурка гіпсова", Unit.KG, null, null);
        EstimateItem walls = item("Штукатурка стін (до 2 см)", Unit.M2, "20", Trade.PAINTER);
        EstimateItem ceiling = item("Штукатурка стелі (до 2 см)", Unit.M2, "10", Trade.PAINTER);
        given(List.of(walls, ceiling),
                List.of(thicknessNorm(Trade.PAINTER, "штукатурка стін (до 2 см)",
                                Unit.M2, plaster, "1.0", "15"),
                        thicknessNorm(Trade.PAINTER, "штукатурка стелі (до 2 см)",
                                Unit.M2, plaster, "1.0", "15")));

        CalculatedMaterialLine line = only(calculate(NO_WASTE, null, null,
                walls.getId() + ":15," + ceiling.getId() + ":10"));

        // 20 × 15 + 10 × 10 = 400. One figure for both would have read 450 or 300.
        assertThat(line.baseQuantity()).isEqualByComparingTo("400");
        assertThat(line.sources()).hasSize(2);
    }

    /**
     * The two questions travel as two parameters, and this is why: one line can be a box with a
     * розгортка AND a layer with a thickness. A shared map would answer one of them with the other's
     * number — 0,4 mm of plaster, or a короб 15 m deep — and neither would look wrong on screen.
     */
    @Test
    void aSectionAnswerIsNotAlsoAnAnswerToTheThicknessQuestion() {
        Material plaster = material("PLASTER_GYPSUM", "Штукатурка гіпсова", Unit.KG, null, null);
        EstimateItem walls = item("Штукатурка стін (до 2 см)", Unit.M2, "20", Trade.PAINTER);
        given(walls, thicknessNorm(Trade.PAINTER, "штукатурка стін (до 2 см)",
                Unit.M2, plaster, "0.95", "15"));

        MaterialCalculationResponse result = calculate(NO_WASTE, null, walls.getId() + ":0.4", null);

        assertThat(result.materials()).isEmpty();
        assertThat(result.parameters()).singleElement()
                .satisfies(p -> assertThat(p.parameter()).isEqualTo("THICKNESS"));
    }

    // --- the answers are remembered on the ESTIMATE, not on the device (V142) -----------------

    /**
     * The bug V142 exists for, from the read side: he answered the thickness on his phone, opened
     * the same estimate on his laptop, and the card asked again with our suggestion back in the
     * field — one estimate, two shopping lists. A request carrying NO parameter is exactly that
     * second device, and the stored answer has to be the one that counts.
     */
    @Test
    void aStoredAnswerIsUsedWhenTheRequestCarriesNoneAndComesBackWithTheCalculation() {
        Material plaster = material("PLASTER_GYPSUM", "Штукатурка гіпсова", Unit.KG, null, null);
        EstimateItem walls = item("Штукатурка стін (до 2 см)", Unit.M2, "20", Trade.PAINTER);
        given(walls, thicknessNorm(Trade.PAINTER, "штукатурка стін (до 2 см)",
                Unit.M2, plaster, "0.95", "15"));
        StoredMaterialParams stored = new StoredMaterialParams(
                null, Map.of(), Map.of(walls.getId(), new BigDecimal("10")), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());

        MaterialCalculationResponse result = calculate(stored, NO_WASTE, null, null, null);

        assertThat(result.parameters()).isEmpty();
        assertThat(only(result).baseQuantity()).isEqualByComparingTo("190"); // 20 × 10 × 0,95
        // And it rides back, so the field opens with HIS figure on a device that has never asked.
        assertThat(result.answers().thicknesses()).containsEntry(walls.getId(), new BigDecimal("10"));
    }

    /**
     * The query string is what the SCREEN is holding, so it wins — and only for the question it
     * answers: the other box's розгортка from last week may not fall out of the calculation just
     * because this tap was about a different card.
     */
    @Test
    void aRequestParameterOverridesTheStoredAnswerForThatPositionAlone() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, null, null);
        EstimateItem straight = item("Монтаж короба (прямого)", Unit.LINEAR_METER, "10", Trade.DRYWALL);
        EstimateItem round = item("Монтаж короба (радіусного)", Unit.LINEAR_METER, "10", Trade.DRYWALL);
        given(List.of(straight, round),
                List.of(sectionNorm(Trade.DRYWALL, "монтаж короба (прямого)",
                                Unit.LINEAR_METER, sheet, "1.0"),
                        sectionNorm(Trade.DRYWALL, "монтаж короба (радіусного)",
                                Unit.LINEAR_METER, sheet, "1.0")));
        StoredMaterialParams stored = new StoredMaterialParams(null,
                Map.of(straight.getId(), new BigDecimal("0.5"),
                        round.getId(), new BigDecimal("0.8")),
                Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());

        CalculatedMaterialLine line = calculate(stored, NO_WASTE, null,
                straight.getId() + ":1.2", null).materials().get(0);

        // 10 × 1,2 (the tap) + 10 × 0,8 (last week) — not 12, and not 20.
        assertThat(line.baseQuantity()).isEqualByComparingTo("20");
        assertThat(line.sources()).extracting(src -> src.param().stripTrailingZeros())
                .containsExactlyInAnyOrder(new BigDecimal("1.2"), new BigDecimal("0.8"));
    }

    /** A perimeter is one number for the estimate, and it is remembered the same way. */
    @Test
    void aStoredPerimeterAnswersTheEstimateWideQuestion() {
        Material track = material("PROFILE_UD", "Профіль UD 27×28", Unit.LINEAR_METER, null, null);
        given(item("Монтаж на стелю", Unit.M2, "20", Trade.DRYWALL),
                perimeterNorm(Trade.DRYWALL, "монтаж на стелю", Unit.M2, track, "1.05"));
        StoredMaterialParams stored =
                new StoredMaterialParams(new BigDecimal("20"), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of());

        MaterialCalculationResponse result = calculate(stored, NO_WASTE, null, null, null);

        assertThat(result.parameters()).isEmpty();
        assertThat(result.perimeter()).isEqualByComparingTo("20");
        assertThat(only(result).baseQuantity()).isEqualByComparingTo("21");
    }

    // --- habits that rescale a shipped coefficient (V137) -------------------------------------

    /**
     * «Скільки м² з літра» × «скільки шарів» against the pair the shipped 0,22 л/м² was written for
     * (9 м²/л, 2 шари). Three coats at 12 м²/л is 3/12 ÷ (2/9) = 1,125, so 0,22 becomes 0,2475.
     *
     * <p>The SOURCE line reports the scaled figure, not the shipped one: a coefficient the master
     * cannot see is a number he cannot check, and the arithmetic must multiply out to the quantity
     * printed beside it.</p>
     */
    @Test
    void thePaintHabitRescalesTheShippedCoefficientAndTheScreenShowsTheScaledOne() {
        Material paint = material("PAINT_INTERIOR", "Фарба інтер'єрна", Unit.LITRE, null, null);
        EstimateItem walls = item("Фарбування стін", Unit.M2, "100", Trade.PAINTER);
        given(walls, norm(Trade.PAINTER, "фарбування стін", Unit.M2, paint, "0.22"));
        when(prefRepository.findByUserIdAndPrefKey(OWNER, MaterialPrefKey.PAINT_COVERAGE))
                .thenReturn(Optional.of(pref(MaterialPrefKey.PAINT_COVERAGE, "12")));
        when(prefRepository.findByUserIdAndPrefKey(OWNER, MaterialPrefKey.PAINT_COATS))
                .thenReturn(Optional.of(pref(MaterialPrefKey.PAINT_COATS, "3")));

        CalculatedMaterialLine line = only(calculate(NO_WASTE, null));

        assertThat(line.baseQuantity()).isEqualByComparingTo("24.75");
        assertThat(line.sources()).singleElement()
                .satisfies(s -> assertThat(s.qtyPerUnit()).isEqualByComparingTo("0.2475"));
    }

    /** Half the pair is still an answer: the other half falls back to the figure we shipped. */
    @Test
    void namingOnlyTheCoatsStillRescalesAgainstTheDefaultCoverage() {
        Material paint = material("PAINT_INTERIOR", "Фарба інтер'єрна", Unit.LITRE, null, null);
        EstimateItem walls = item("Фарбування стін", Unit.M2, "100", Trade.PAINTER);
        given(walls, norm(Trade.PAINTER, "фарбування стін", Unit.M2, paint, "0.22"));
        when(prefRepository.findByUserIdAndPrefKey(OWNER, MaterialPrefKey.PAINT_COVERAGE))
                .thenReturn(Optional.empty());
        when(prefRepository.findByUserIdAndPrefKey(OWNER, MaterialPrefKey.PAINT_COATS))
                .thenReturn(Optional.of(pref(MaterialPrefKey.PAINT_COATS, "3")));

        // 3 coats instead of 2, coverage unchanged: exactly half as much again.
        assertThat(only(calculate(NO_WASTE, null)).baseQuantity()).isEqualByComparingTo("33");
    }

    /** A joint twice as wide holds twice the grout, and nothing else on the list moves. */
    @Test
    void theJointWidthHabitRescalesGroutAndLeavesTheAdhesiveAlone() {
        Material grout = material("TILE_GROUT", "Затирка для швів", Unit.KG, null, null);
        Material glue = material("TILE_ADHESIVE_C1", "Клей для плитки C1", Unit.KG, null, null);
        EstimateItem tiling = item("Укладання плитки 300х600", Unit.M2, "10", Trade.TILING);
        given(tiling,
                norm(Trade.TILING, "укладання плитки 300х600", Unit.M2, grout, "0.4"),
                norm(Trade.TILING, "укладання плитки 300х600", Unit.M2, glue, "3.9"));
        when(prefRepository.findByUserIdAndPrefKey(OWNER, MaterialPrefKey.TILE_JOINT_MM))
                .thenReturn(Optional.of(pref(MaterialPrefKey.TILE_JOINT_MM, "5")));

        MaterialCalculationResponse result = calculate(NO_WASTE, null);

        assertThat(line(result, "Затирка").baseQuantity()).isEqualByComparingTo("8");
        assertThat(line(result, "Клей").baseQuantity()).isEqualByComparingTo("39");
    }

    /**
     * The habit rescales from the joint THIS norm was written for, not from the product-wide 2,5
     * ({@code baseline_param}, V144). Outdoor porcelain assumes a 3 mm joint; a master who grouts at
     * 6 buys twice as much as THAT, not 2,4 times as much as a bathroom figure nobody wrote here.
     */
    @Test
    void theHabitRescalesFromTheJointTheNormItselfAssumed() {
        Material grout = material("TILE_GROUT", "Затирка для швів", Unit.KG, null, null);
        given(item("Укладання керамограніту на вулиці", Unit.M2, "10", Trade.TILING),
                groutNorm(Trade.TILING, "укладання керамограніту на вулиці", Unit.M2, grout,
                        "0.2", "3"));
        when(prefRepository.findByUserIdAndPrefKey(OWNER, MaterialPrefKey.TILE_JOINT_MM))
                .thenReturn(Optional.of(pref(MaterialPrefKey.TILE_JOINT_MM, "6")));

        // 6/3, not 6/2,5 — which would have bought 4,8 kg for a 3 mm norm doubled.
        assertThat(only(calculate(NO_WASTE, null)).baseQuantity()).isEqualByComparingTo("4");
    }

    /**
     * And a norm written for a WIDE joint is not rescaled at all. The habit is «мій шов у плитці» —
     * a 2-3 mm answer a master gives once about ordinary tiling. Reading it onto a 10 mm masonry
     * joint says he lays brick cladding to his bathroom habit, which is not what he was asked, and
     * every such norm already carries the only joint it can sensibly have.
     *
     * <p>So the habit is not merely cancelled out here — it is never even asked for, which is what
     * keeps the arithmetic line honest about why the figure did not move.</p>
     */
    @Test
    void aNormWrittenForAWideJointIgnoresTheHabitAltogether() {
        Material grout = material("TILE_GROUT", "Затирка для швів", Unit.KG, null, null);
        given(item("Облицювання будинків клінкером «під цеглу»", Unit.M2, "10", Trade.TILING),
                groutNorm(Trade.TILING, "облицювання будинків клінкером «під цеглу»", Unit.M2,
                        grout, "2.9", "10"));

        assertThat(only(calculate(NO_WASTE, null)).baseQuantity())
                .as("the masonry joint the norm was written for stands")
                .isEqualByComparingTo("29");
        verify(prefRepository, never())
                .findByUserIdAndPrefKey(OWNER, MaterialPrefKey.TILE_JOINT_MM);
    }

    /**
     * Mosaic comes on a sheet, and its grid sets the joint (V254, owner 2026-12-25): his «мій шов у плитці» of
     * 3 mm leaves the 1,3 written for 2 mm as it is — and is never even read.
     */
    @Test
    void mosaicIgnoresHisJointHabit_theGridSetsTheJoint() {
        Material grout = material("TILE_GROUT", "Затирка для швів", Unit.KG, null, null);
        given(item("Укладання мозаїки", Unit.M2, "10", Trade.TILING),
                groutNorm(Trade.TILING, "укладання мозаїки", Unit.M2, grout, "1.3", "2"));

        assertThat(only(calculate(NO_WASTE, null)).baseQuantity()).isEqualByComparingTo("13");
        verify(prefRepository, never()).findByUserIdAndPrefKey(OWNER, MaterialPrefKey.TILE_JOINT_MM);
    }

    /** «Затирання швів у декоративній плитці, мозаїці» names no format: an ordinary row, his habit applies. */
    @Test
    void decorativeTileGroutingStillFollowsHisJoint() {
        Material grout = material("TILE_GROUT", "Затирка для швів", Unit.KG, null, null);
        given(item("Затирання швів у декоративній плитці, мозаїці", Unit.M2, "10", Trade.TILING),
                norm(Trade.TILING, "затирання швів у декоративній плитці, мозаїці", Unit.M2, grout, "0.6"));
        when(prefRepository.findByUserIdAndPrefKey(OWNER, MaterialPrefKey.TILE_JOINT_MM))
                .thenReturn(Optional.of(pref(MaterialPrefKey.TILE_JOINT_MM, "5")));

        assertThat(only(calculate(NO_WASTE, null)).baseQuantity()).isEqualByComparingTo("12");
    }

    /** 5 mm is the boundary itself, and it is exempt: that is already a wide joint, not a habit. */
    @Test
    void theExemptionStartsAtFiveMillimetres() {
        Material grout = material("TILE_GROUT", "Затирка для швів", Unit.KG, null, null);
        given(item("Заповнення товстого шва напівсухою сумішшю", Unit.M2, "10", Trade.TILING),
                groutNorm(Trade.TILING, "заповнення товстого шва напівсухою сумішшю", Unit.M2,
                        grout, "0.8", "5"));

        assertThat(only(calculate(NO_WASTE, null)).baseQuantity()).isEqualByComparingTo("8");
        verify(prefRepository, never())
                .findByUserIdAndPrefKey(OWNER, MaterialPrefKey.TILE_JOINT_MM);
    }

    /**
     * A master who corrected the coefficient has already told us the number he buys against.
     * Multiplying his answer by his own habit applies the same opinion twice, and nothing on the
     * screen would say it happened — so his habit is not merely ignored, it is never even read.
     */
    @Test
    void hisOwnCoefficientIsNeverRescaledByHisOwnHabit() {
        Material paint = material("PAINT_INTERIOR", "Фарба інтер'єрна", Unit.LITRE, null, null);
        EstimateItem walls = item("Фарбування стін", Unit.M2, "100", Trade.PAINTER);
        MaterialNorm mine = norm(Trade.PAINTER, "фарбування стін", Unit.M2, paint, "0.30");
        mine.setOwner(new User());
        given(walls, mine);

        assertThat(only(calculate(NO_WASTE, null)).baseQuantity()).isEqualByComparingTo("30");
        verify(prefRepository, never())
                .findByUserIdAndPrefKey(OWNER, MaterialPrefKey.PAINT_COVERAGE);
        verify(prefRepository, never())
                .findByUserIdAndPrefKey(OWNER, MaterialPrefKey.PAINT_COATS);
    }

    // --- «моя норма»: the master's own coefficient -------------------------------------------

    /**
     * His own row HIDES the shipped one it was forked from. If both were counted the screen would
     * show the same work buying material twice, with no clue which figure is his.
     */
    @Test
    void theMastersOwnNormHidesTheShippedOneItWasForkedFrom() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, null, null);
        MaterialNorm shipped = norm(Trade.DRYWALL, "монтаж на стіни", Unit.M2, sheet, "1.0");
        MaterialNorm mine = norm(Trade.DRYWALL, "монтаж на стіни", Unit.M2, sheet, "1.2");
        mine.setOwner(new User());
        given(List.of(item("Монтаж на стіни", Unit.M2, "10", Trade.DRYWALL)), List.of(shipped, mine));

        CalculatedMaterialLine line = only(calculate(NO_WASTE, null));

        assertThat(line.baseQuantity()).isEqualByComparingTo("12");
        assertThat(line.sources()).singleElement().satisfies(s -> {
            assertThat(s.qtyPerUnit()).isEqualByComparingTo("1.2");
            assertThat(s.normId()).isEqualTo(mine.getId());
            assertThat(s.ownNorm()).isTrue();
        });
    }

    /** Correcting one coefficient must not cost him the rest of the shipped set. */
    @Test
    void aNormForAnotherMaterialOfTheSamePositionIsUntouched() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, null, null);
        Material screws = material("SCREW", "Саморізи", Unit.PIECE, null, null);
        MaterialNorm shippedSheet = norm(Trade.DRYWALL, "монтаж на стіни", Unit.M2, sheet, "1.0");
        MaterialNorm shippedScrews = norm(Trade.DRYWALL, "монтаж на стіни", Unit.M2, screws, "20");
        MaterialNorm mineSheet = norm(Trade.DRYWALL, "монтаж на стіни", Unit.M2, sheet, "1.2");
        mineSheet.setOwner(new User());
        given(List.of(item("Монтаж на стіни", Unit.M2, "10", Trade.DRYWALL)),
                List.of(shippedSheet, shippedScrews, mineSheet));

        MaterialCalculationResponse result = calculate(NO_WASTE, null);

        assertThat(result.materials()).hasSize(2);
        assertThat(result.materials()).anySatisfy(l -> {
            assertThat(l.name()).isEqualTo("Саморізи");
            assertThat(l.sources()).singleElement()
                    .satisfies(s -> assertThat(s.ownNorm()).isFalse());
        });
    }

    /**
     * A hint, never a gate: the master is told the quantities can still move, and buys or waits as
     * he sees fit.
     */
    @Test
    void theScreenIsToldWhetherTheEstimateBehindTheFiguresIsSettled() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, null, null);
        given(item("Монтаж на стіни", Unit.M2, "10", Trade.DRYWALL),
                norm(Trade.DRYWALL, "монтаж на стіни", Unit.M2, sheet, "1.0"));

        assertThat(calculate(NO_WASTE, null).estimateSigned()).isFalse();

        estimate.setStatus(EstimateStatus.SIGNED);
        assertThat(calculate(NO_WASTE, null).estimateSigned()).isTrue();
    }

    // --- the two outputs --------------------------------------------------------------------

    @Test
    void theNumbersSentToTheShoppingListAreTheOnesTheMasterLeftOnTheScreen() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, "3.0", "лист");
        sheet.setSpec("1200×2500");
        Estimate estimate = new Estimate();
        Project project = new Project();
        project.setId(UUID.randomUUID());
        estimate.setProject(project);
        when(estimateService.loadOwned(ESTIMATE, OWNER)).thenReturn(estimate);
        when(materialRepository.findById(sheet.getId())).thenReturn(Optional.of(sheet));

        service.toShoppingList(ESTIMATE, OWNER, new MaterialApplyRequest(
                List.of(new MaterialLineRequest(sheet.getId(), new BigDecimal("7")))));

        ArgumentCaptor<List<CalculatedMaterialRow>> rows = ArgumentCaptor.captor();
        org.mockito.Mockito.verify(shoppingListService)
                .applyCalculated(eq(project.getId()), eq(OWNER), eq(ESTIMATE), rows.capture());
        assertThat(rows.getValue()).singleElement().satisfies(r -> {
            assertThat(r.quantity()).isEqualByComparingTo("7");
            assertThat(r.name()).isEqualTo("Лист ГКЛ 1200×2500");
        });
    }

    /**
     * Two lines naming one material are summed, not collapsed (review item B-31c). The result screen
     * lists what each position asks for, so the same плита arriving twice is ordinary — and when the
     * two figures happened to match, the request records were EQUAL and the map keyed by the record
     * kept one of them: he was asked to buy 12 where he needs 24.
     */
    @Test
    void twoLinesForOneMaterialAreSummed() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, "3.0", "лист");
        Estimate estimate = new Estimate();
        Project project = new Project();
        project.setId(UUID.randomUUID());
        estimate.setProject(project);
        when(estimateService.loadOwned(ESTIMATE, OWNER)).thenReturn(estimate);
        when(materialRepository.findById(sheet.getId())).thenReturn(Optional.of(sheet));

        service.toShoppingList(ESTIMATE, OWNER, new MaterialApplyRequest(List.of(
                new MaterialLineRequest(sheet.getId(), new BigDecimal("12")),
                new MaterialLineRequest(sheet.getId(), new BigDecimal("12")))));

        ArgumentCaptor<List<CalculatedMaterialRow>> rows = ArgumentCaptor.captor();
        org.mockito.Mockito.verify(shoppingListService)
                .applyCalculated(any(), any(), any(), rows.capture());
        assertThat(rows.getValue()).singleElement()
                .satisfies(r -> assertThat(r.quantity()).isEqualByComparingTo("24"));
    }

    /**
     * The list keeps the package the result screen rounded to (V174) — frozen on the row, so a
     * dictionary change later cannot relabel what the master is holding in the shop.
     */
    @Test
    void theShoppingListRowCarriesTheDictionaryPackage() {
        Material adhesive = material("TILE_ADHESIVE_C1", "Клей для плитки", Unit.KG, "25", "мішок");
        Material film = material("PE_FILM", "Плівка поліетиленова", Unit.M2, null, null);
        Estimate estimate = new Estimate();
        Project project = new Project();
        project.setId(UUID.randomUUID());
        estimate.setProject(project);
        when(estimateService.loadOwned(ESTIMATE, OWNER)).thenReturn(estimate);
        when(materialRepository.findById(adhesive.getId())).thenReturn(Optional.of(adhesive));
        when(materialRepository.findById(film.getId())).thenReturn(Optional.of(film));

        service.toShoppingList(ESTIMATE, OWNER, new MaterialApplyRequest(List.of(
                new MaterialLineRequest(adhesive.getId(), new BigDecimal("150")),
                new MaterialLineRequest(film.getId(), new BigDecimal("23")))));

        ArgumentCaptor<List<CalculatedMaterialRow>> rows = ArgumentCaptor.captor();
        org.mockito.Mockito.verify(shoppingListService)
                .applyCalculated(any(), any(), any(), rows.capture());
        assertThat(rows.getValue()).hasSize(2);
        assertThat(rows.getValue().get(0).packageSize()).isEqualByComparingTo("25");
        assertThat(rows.getValue().get(0).packageName()).isEqualTo("мішок");
        // Not sold by the package: no caption, rather than a made-up one.
        assertThat(rows.getValue().get(1).packageSize()).isNull();
        assertThat(rows.getValue().get(1).packageName()).isNull();
        // Nothing on this list is a sheet, so the sheet habit is never asked.
        org.mockito.Mockito.verify(prefRepository, org.mockito.Mockito.never())
                .findByUserIdAndPrefKey(OWNER, MaterialPrefKey.GKL_SHEET);
    }

    /** The sheet is the master's own size on the list too, never the dictionary's 3,0 m². */
    @Test
    void theShoppingListSheetIsTheMastersOwnSheetSize() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, "3.0", "лист");
        Estimate estimate = new Estimate();
        Project project = new Project();
        project.setId(UUID.randomUUID());
        estimate.setProject(project);
        when(estimateService.loadOwned(ESTIMATE, OWNER)).thenReturn(estimate);
        when(materialRepository.findById(sheet.getId())).thenReturn(Optional.of(sheet));
        when(prefRepository.findByUserIdAndPrefKey(OWNER, MaterialPrefKey.GKL_SHEET))
                .thenReturn(Optional.of(pref(MaterialPrefKey.GKL_SHEET, "1200x3000")));

        service.toShoppingList(ESTIMATE, OWNER, new MaterialApplyRequest(
                List.of(new MaterialLineRequest(sheet.getId(), new BigDecimal("36")))));

        ArgumentCaptor<List<CalculatedMaterialRow>> rows = ArgumentCaptor.captor();
        org.mockito.Mockito.verify(shoppingListService)
                .applyCalculated(any(), any(), any(), rows.capture());
        assertThat(rows.getValue()).singleElement().satisfies(r -> {
            assertThat(r.packageSize()).isEqualByComparingTo("3.6");
            assertThat(r.packageName()).isEqualTo("лист");
        });
    }

    /** Zeroing a row out on the screen is a removal, not an order for nothing. */
    @Test
    void aRowTheMasterZeroedOutIsNotSent() {
        Material sheet = material("GKL_SHEET", "Лист ГКЛ", Unit.M2, "3.0", "лист");
        Estimate estimate = new Estimate();
        Project project = new Project();
        project.setId(UUID.randomUUID());
        estimate.setProject(project);
        when(estimateService.loadOwned(ESTIMATE, OWNER)).thenReturn(estimate);

        service.toShoppingList(ESTIMATE, OWNER, new MaterialApplyRequest(
                List.of(new MaterialLineRequest(sheet.getId(), BigDecimal.ZERO))));

        ArgumentCaptor<List<CalculatedMaterialRow>> rows = ArgumentCaptor.captor();
        org.mockito.Mockito.verify(shoppingListService)
                .applyCalculated(any(), any(), any(), rows.capture());
        assertThat(rows.getValue()).isEmpty();
    }

    // ---------------------------------------------------------------------------------------

    private MaterialCalculationResponse calculate(BigDecimal waste, BigDecimal perimeter) {
        return calculate(waste, perimeter, null);
    }

    private MaterialCalculationResponse calculate(BigDecimal waste, BigDecimal perimeter,
                                                  String sections) {
        return calculate(waste, perimeter, sections, null);
    }

    private MaterialCalculationResponse calculate(BigDecimal waste, BigDecimal perimeter,
                                                  String sections, String thicknesses) {
        return calculate(StoredMaterialParams.EMPTY, waste, perimeter, sections, thicknesses);
    }

    /** The stub lives here rather than in a {@code @BeforeEach}: strict stubs would report it
     *  unnecessary for the tests that never reach the read path. */
    private MaterialCalculationResponse calculate(StoredMaterialParams stored, BigDecimal waste,
                                                  BigDecimal perimeter, String sections,
                                                  String thicknesses) {
        when(paramService.load(ESTIMATE)).thenReturn(stored);
        return service.calculate(ESTIMATE, OWNER, waste, perimeter,
                new PerPositionAnswers(sections, thicknesses, null, null, null, null));
    }

    private MaterialCalculationResponse calculateWithSteps(StoredMaterialParams stored, String steps) {
        when(paramService.load(ESTIMATE)).thenReturn(stored);
        return service.calculate(ESTIMATE, OWNER, NO_WASTE, null,
                new PerPositionAnswers(null, null, steps, null, null, null));
    }

    private CalculatedMaterialLine only(MaterialCalculationResponse result) {
        assertThat(result.materials()).hasSize(1);
        return result.materials().get(0);
    }

    private CalculatedMaterialLine line(MaterialCalculationResponse result, String namePrefix) {
        return result.materials().stream()
                .filter(l -> l.name().startsWith(namePrefix))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no material named " + namePrefix));
    }

    private void given(EstimateItem item, MaterialNorm... norms) {
        List<MaterialNorm> list = new ArrayList<>(Arrays.asList(norms));
        list.removeIf(java.util.Objects::isNull);
        given(List.of(item), list);
    }

    private void given(List<EstimateItem> items, List<MaterialNorm> norms) {
        when(estimateService.loadOwned(ESTIMATE, OWNER)).thenReturn(estimate);
        when(itemRepository.findByEstimateIdOrderBySortOrderAscIdAsc(ESTIMATE)).thenReturn(items);
        // Mirrors the service's own workLines filter, quantity included: STRICT_STUBS fails the
        // build on a stub no call reaches, and a 0-quantity row never reaches the norm lookup.
        if (items.stream().anyMatch(i -> i.getType() == ItemType.WORK && i.getUnit() != Unit.PERCENT
                && i.getQuantity().signum() > 0)) {
            when(normRepository.findAllByNameKeysForOwner(anyList(), any())).thenReturn(norms);
        }
    }

    private EstimateItem item(String name, Unit unit, String quantity, Trade trade) {
        return item(ItemType.WORK, name, unit, quantity, trade);
    }

    private EstimateItem item(ItemType type, String name, Unit unit, String quantity, Trade trade) {
        return EstimateItem.builder()
                .id(UUID.randomUUID())
                .type(type)
                .name(name)
                .unit(unit)
                .quantity(new BigDecimal(quantity))
                .trade(trade)
                .build();
    }

    private Material material(String code, String name, Unit unit, String packageSize, String packageName) {
        return Material.builder()
                .id(UUID.randomUUID())
                .code(code)
                .name(name)
                .unit(unit)
                .packageSize(packageSize == null ? null : new BigDecimal(packageSize))
                .packageUnit(packageSize == null ? null : unit)
                .packageName(packageName)
                .build();
    }

    private MaterialNorm norm(Trade trade, String nameKey, Unit unit, Material material, String qty) {
        return MaterialNorm.builder()
                .id(UUID.randomUUID())
                .trade(trade)
                .nameKey(nameKey)
                .unit(unit)
                .material(material)
                .qtyPerUnit(qty == null ? null : new BigDecimal(qty))
                .basis(NormBasis.QUANTITY)
                .build();
    }

    /** {@code waste} is the norm's OWN allowance — it overrides the master's global one. */
    private MaterialNorm wasted(MaterialNorm norm, String waste) {
        norm.setWastePercent(new BigDecimal(waste));
        return norm;
    }

    /** {@code baseline} is the joint width, in mm, this coefficient was written for (V144). */
    private MaterialNorm groutNorm(Trade trade, String nameKey, Unit unit, Material material,
                                   String qty, String baseline) {
        MaterialNorm norm = norm(trade, nameKey, unit, material, qty);
        norm.setBaselineParam(new BigDecimal(baseline));
        return norm;
    }

    private MaterialNorm perimeterNorm(Trade trade, String nameKey, Unit unit, Material material, String qty) {
        MaterialNorm norm = norm(trade, nameKey, unit, material, qty);
        norm.setBasis(NormBasis.PERIMETER);
        return norm;
    }

    private MaterialNorm sectionNorm(Trade trade, String nameKey, Unit unit, Material material,
                                     String qty) {
        MaterialNorm norm = norm(trade, nameKey, unit, material, qty);
        norm.setBasis(NormBasis.SECTION);
        return norm;
    }

    /** {@code qty} is per unit PER MILLIMETRE; {@code defaultParam} is the suggestion, in mm. */
    private MaterialNorm thicknessNorm(Trade trade, String nameKey, Unit unit, Material material,
                                       String qty, String defaultParam) {
        MaterialNorm norm = norm(trade, nameKey, unit, material, qty);
        norm.setBasis(NormBasis.THICKNESS);
        norm.setDefaultParam(new BigDecimal(defaultParam));
        return norm;
    }

    /** {@code qty} is the figure at a 1 mm spacing; {@code defaultParam} is the suggestion, in mm. */
    private MaterialNorm basisNorm(Trade trade, String nameKey, Unit unit, Material material, String qty,
                                   NormBasis basis, String defaultParam) {
        MaterialNorm norm = norm(trade, nameKey, unit, material, qty);
        norm.setBasis(basis);
        norm.setDefaultParam(defaultParam == null ? null : new BigDecimal(defaultParam));
        return norm;
    }

    private CalculatedMaterialLine lineOf(MaterialCalculationResponse result, Material material) {
        return result.materials().stream().filter(m -> m.materialId().equals(material.getId()))
                .findFirst().orElseThrow();
    }

    private MaterialCalculationResponse calculateWith(StoredMaterialParams stored, PerPositionAnswers answers) {
        when(paramService.load(ESTIMATE)).thenReturn(stored);
        return service.calculate(ESTIMATE, OWNER, NO_WASTE, null, answers);
    }

    private MaterialNorm stepNorm(Trade trade, String nameKey, Unit unit, Material material,
                                  String qty, String defaultParam) {
        MaterialNorm norm = norm(trade, nameKey, unit, material, qty);
        norm.setBasis(NormBasis.STEP);
        norm.setDefaultParam(new BigDecimal(defaultParam));
        return norm;
    }

    private MasterMaterialPref pref(MaterialPrefKey key, String value) {
        return MasterMaterialPref.builder().userId(OWNER).prefKey(key).prefValue(value).build();
    }

    // ---- review B-49: the per-position scalar -------------------------------------------

    /**
     * The parameter's own documented shape is «uuid:0,4,uuid:0,55» — a comma DECIMAL, which a
     * Ukrainian keyboard types and the controller's javadoc shows. Splitting on a bare comma cut
     * that in half: «uuid:0» parsed as zero (read as «unanswered») and «4» had no id at all, so the
     * answer vanished in silence and the card went on asking.
     */
    @Test
    void aCommaDecimalSurvivesTheSplit() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();

        Map<UUID, BigDecimal> parsed = MaterialCalculatorService.parsePerPosition(
                a + ":0,4," + b + ":0,55", new BigDecimal("5"));

        assertThat(parsed).hasSize(2);
        assertThat(parsed.get(a)).isEqualByComparingTo("0.4");
        assertThat(parsed.get(b)).isEqualByComparingTo("0.55");
    }

    /** Every request shipped so far sends dots, and they must keep working unchanged. */
    @Test
    void theDotDecimalFormStillParses() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();

        Map<UUID, BigDecimal> parsed = MaterialCalculatorService.parsePerPosition(
                a + ":0.4," + b + ":15", new BigDecimal("150"));

        assertThat(parsed).hasSize(2);
        assertThat(parsed.get(a)).isEqualByComparingTo("0.4");
        assertThat(parsed.get(b)).isEqualByComparingTo("15");
    }

    /** A semicolon is the unambiguous separator, and it works beside comma decimals. */
    @Test
    void aSemicolonSeparatesEntriesToo() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();

        Map<UUID, BigDecimal> parsed = MaterialCalculatorService.parsePerPosition(
                a + ":0,4;" + b + ":1,2", new BigDecimal("5"));

        assertThat(parsed).containsOnlyKeys(a, b);
    }

    /**
     * The bound is PER QUESTION. 400 is a plausible typo for 40 mm of screed and an impossible
     * answer for anything else — at 800 kg/m² of dry mix the shopping list reads as if we meant it.
     * Out of range is IGNORED, so the position asks again instead of showing an empty screen.
     */
    @Test
    void aFigurePastItsOwnQuestionsBoundIsIgnored() {
        UUID id = UUID.randomUUID();

        assertThat(MaterialCalculatorService.parsePerPosition(id + ":400", new BigDecimal("150")))
                .as("400 mm of screed").isEmpty();
        assertThat(MaterialCalculatorService.parsePerPosition(id + ":40", new BigDecimal("150")))
                .as("40 mm is an ordinary layer").containsKey(id);
        assertThat(MaterialCalculatorService.parsePerPosition(id + ":8", new BigDecimal("5")))
                .as("8 m of розгортка on one короб").isEmpty();
        assertThat(MaterialCalculatorService.parsePerPosition(id + ":0.45", new BigDecimal("5")))
                .as("a real розгортка").containsKey(id);
    }
}
