package com.majstr.backend.integration;

import com.majstr.backend.dto.CalculatedMaterialLine;
import com.majstr.backend.dto.CalculatorObjectResponse;
import com.majstr.backend.dto.EstimateResponse;
import com.majstr.backend.dto.ProfileTradesRequest;
import com.majstr.backend.dto.PublicMaterialCalcRequest;
import com.majstr.backend.dto.PublicMaterialCalcRequest.DrywallWork;
import com.majstr.backend.dto.PublicMaterialCalcRequest.Inputs;
import com.majstr.backend.dto.PublicMaterialCalcRequest.PlasterKind;
import com.majstr.backend.dto.PublicMaterialCalcRequest.Concrete;
import com.majstr.backend.dto.PublicMaterialCalcRequest.Foundation;
import com.majstr.backend.dto.PublicMaterialCalcRequest.Masonry;
import com.majstr.backend.dto.PublicMaterialCalcRequest.PublicCalculator;
import com.majstr.backend.dto.PublicMaterialCalcRequest.ScreedKind;
import com.majstr.backend.dto.PublicMaterialCalcRequest.TileFormat;
import com.majstr.backend.dto.ShoppingListItemResponse;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.service.CalculatorObjectService;
import com.majstr.backend.service.EstimateService;
import com.majstr.backend.service.ProfileService;
import com.majstr.backend.service.PublicMaterialCalculatorService;
import com.majstr.backend.service.ShoppingListService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A public calculator's result becomes his first object after sign-up (iteration-public-pages): his
 * catalog's positions at the page's quantities, and a shopping list the APP computed. The list must hold
 * what the page showed — when it does not, the two formulas have drifted apart, and this test is the alarm.
 */
@SpringBootTest
class CalculatorObjectIntegrationTest extends IntegrationTestBase {

    @Autowired JdbcTemplate jdbc;
    @Autowired CalculatorObjectService service;
    @Autowired PublicMaterialCalculatorService publicCalculator;
    @Autowired ProfileService profileService;
    @Autowired EstimateService estimateService;
    @Autowired ShoppingListService shoppingListService;

    private UUID ownerId;

    @BeforeEach
    void seed() {
        ownerId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, email, email_canonical, password_hash, full_name, referral_code, email_verified)
                VALUES (?, ?, ?, 'x', 'Майстер', ?, TRUE)
                """, ownerId, ownerId + "@t.ua", ownerId + "@t.ua", ownerId.toString().substring(0, 8));
    }

    private static Inputs inputs(BigDecimal area, TileFormat format, DrywallWork work, BigDecimal perimeter,
                                 PlasterKind plaster, ScreedKind screed, BigDecimal mm) {
        return new Inputs(area, null, format, null, null, null, null, work, perimeter, null,
                plaster, null, screed, mm, null, null, null, null);
    }

    private static PublicMaterialCalcRequest req(PublicCalculator kind, Inputs in) {
        return new PublicMaterialCalcRequest(kind, in);
    }

    private void trades(Trade... trades) {
        profileService.updateTrades(ownerId, new ProfileTradesRequest(Set.of(trades)));
    }

    /** The page's figures and the app's list, material by material — they must be the same numbers. */
    private void sameAsThePage(PublicMaterialCalcRequest req, CalculatorObjectResponse created) {
        Map<String, BigDecimal> page = publicCalculator.calculate(req).materials().stream()
                .collect(Collectors.toMap(CalculatedMaterialLine::name, CalculatedMaterialLine::quantity));
        Map<String, BigDecimal> list = shoppingListService.get(created.projectId(), ownerId).items().stream()
                .collect(Collectors.toMap(ShoppingListItemResponse::name, ShoppingListItemResponse::quantity));
        assertThat(list).isNotEmpty();
        assertThat(list.keySet()).as("the same materials").isEqualTo(page.keySet());
        page.forEach((name, qty) -> assertThat(list.get(name)).as(name).isEqualByComparingTo(qty));
    }

    @Test
    void tile_becomesAnObjectWithHisPositions_andTheSameMaterials() {
        trades(Trade.TILING);
        PublicMaterialCalcRequest req = req(PublicCalculator.TILE,
                inputs(new BigDecimal("12.5"), TileFormat.T300X600, null, null, null, null, null));

        CalculatorObjectResponse created = service.create(req, ownerId, UUID.randomUUID());

        assertThat(created.missing()).isEmpty();
        EstimateResponse estimate = estimateService.get(created.estimateId(), ownerId);
        assertThat(estimate.items()).extracting(i -> i.name())
                .containsExactly("Ґрунтування поверхні", "Укладання плитки 300х600");
        assertThat(estimate.items()).allSatisfy(i -> assertThat(i.quantity()).isEqualByComparingTo("12.5"));
        sameAsThePage(req, created);
    }

    @Test
    void drywallCeiling_carriesThePerimeter() {
        trades(Trade.DRYWALL);
        PublicMaterialCalcRequest req = req(PublicCalculator.DRYWALL,
                inputs(new BigDecimal("16"), null, DrywallWork.CEILING, new BigDecimal("16"), null, null, null));

        sameAsThePage(req, service.create(req, ownerId, UUID.randomUUID()));
    }

    @Test
    void plaster_carriesTheLayer() {
        trades(Trade.PAINTER);
        PublicMaterialCalcRequest req = req(PublicCalculator.PLASTER,
                inputs(new BigDecimal("30"), null, null, null, PlasterKind.GYPSUM, null, new BigDecimal("15")));

        sameAsThePage(req, service.create(req, ownerId, UUID.randomUUID()));
    }

    @Test
    void screed_carriesTheLayerAndThePerimeter() {
        trades(Trade.FLOORING);
        PublicMaterialCalcRequest req = req(PublicCalculator.SCREED,
                inputs(new BigDecimal("18"), null, null, new BigDecimal("17"), null, ScreedKind.CEMENT, new BigDecimal("50")));

        CalculatorObjectResponse created = service.create(req, ownerId, UUID.randomUUID());

        // His catalog sells the damper tape by the м.п.: the perimeter is its quantity.
        assertThat(created.missing()).isEmpty();
        assertThat(estimateService.get(created.estimateId(), ownerId).items())
                .filteredOn(i -> i.name().equals("Монтаж демпферної стрічки"))
                .singleElement().satisfies(i -> assertThat(i.quantity()).isEqualByComparingTo("17"));
        sameAsThePage(req, created);
    }

    @Test
    void concrete_becomesHisPositionWithTheSameMaterials() {
        trades(Trade.BUILDER);
        PublicMaterialCalcRequest req = req(PublicCalculator.CONCRETE, sized(new Concrete(Foundation.STRIP, null,
                new BigDecimal("24"), new BigDecimal("0.4"), new BigDecimal("0.7"), null, null, null), null));

        CalculatorObjectResponse created = service.create(req, ownerId, UUID.randomUUID());

        assertThat(created.missing()).isEmpty();
        sameAsThePage(req, created);
    }

    @Test
    void blockWall_carriesTheFirstCoursesSection_andBuysWhatThePageBuys() {
        trades(Trade.BUILDER);
        PublicMaterialCalcRequest req = req(PublicCalculator.GAS_BLOCK, sized(null, new Masonry(new BigDecimal("12"),
                new BigDecimal("2.8"), new BigDecimal("3"), new BigDecimal("300"), new BigDecimal("600"),
                new BigDecimal("200"), true)));

        CalculatorObjectResponse created = service.create(req, ownerId, UUID.randomUUID());

        assertThat(created.missing()).isEmpty();
        assertThat(estimateService.get(created.estimateId(), ownerId).items()).extracting(i -> i.name())
                .containsExactly("Кладка стін з газоблоку або піноблоку 300 мм",
                        "Кладка першого (вирівнюючого) ряду газоблоку на цементний розчин");
        sameAsThePage(req, created);
    }

    @Test
    void aBlockThicknessTheLibraryDoesNotSell_goesIntoTheDescriptionUnderItsOwnName() {
        trades(Trade.BUILDER);
        PublicMaterialCalcRequest req = req(PublicCalculator.GAS_BLOCK, sized(null, new Masonry(new BigDecimal("10"),
                new BigDecimal("3"), null, new BigDecimal("375"), new BigDecimal("625"), new BigDecimal("250"), false)));

        CalculatorObjectResponse created = service.create(req, ownerId, UUID.randomUUID());

        assertThat(created.missing()).containsExactly("Кладка стін з газоблоку або піноблоку 375 мм — 11,25 м³");
    }

    private static Inputs sized(Concrete concrete, Masonry masonry) {
        return new Inputs(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                concrete, masonry);
    }

    @Test
    void aPositionHisCatalogLacks_isNeverInvented_itsQuantityGoesIntoTheDescription() {
        trades(Trade.ELECTRICAL); // no tiling positions in his catalog
        PublicMaterialCalcRequest req = req(PublicCalculator.TILE,
                inputs(new BigDecimal("10"), TileFormat.T600X600, null, null, null, null, null));

        CalculatorObjectResponse created = service.create(req, ownerId, UUID.randomUUID());

        assertThat(estimateService.get(created.estimateId(), ownerId).items()).isEmpty();
        assertThat(created.missing()).anySatisfy(m -> assertThat(m).startsWith("Укладання плитки 600х600 — 10 м²"));
        String description = jdbc.queryForObject("SELECT description FROM projects WHERE id = ?", String.class,
                created.projectId());
        assertThat(description).contains("Укладання плитки 600х600 — 10 м²");
    }

    @Test
    void takesAFreeSlot_andAReplayCreatesNothingTwice() {
        trades(Trade.DRYWALL);
        PublicMaterialCalcRequest req = req(PublicCalculator.DRYWALL,
                inputs(new BigDecimal("8"), null, DrywallWork.WALL, null, null, null, null));
        UUID id = UUID.randomUUID();

        CalculatorObjectResponse first = service.create(req, ownerId, id);
        CalculatorObjectResponse again = service.create(req, ownerId, id);

        assertThat(again.projectId()).isEqualTo(first.projectId());
        Integer objects = jdbc.queryForObject("SELECT count(*) FROM projects WHERE owner_id = ?", Integer.class, ownerId);
        Integer lifetime = jdbc.queryForObject("SELECT lifetime_project_count FROM users WHERE id = ?", Integer.class, ownerId);
        assertThat(objects).isEqualTo(1);
        assertThat(lifetime).isEqualTo(1);
        assertThat(estimateService.listForProject(first.projectId(), ownerId)).hasSize(1);
    }
}
