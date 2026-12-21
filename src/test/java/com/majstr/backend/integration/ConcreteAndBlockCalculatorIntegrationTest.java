package com.majstr.backend.integration;

import com.majstr.backend.dto.CalculatedMaterialLine;
import com.majstr.backend.dto.PublicMaterialCalcRequest;
import com.majstr.backend.dto.PublicMaterialCalcRequest.Concrete;
import com.majstr.backend.dto.PublicMaterialCalcRequest.ConcreteMix;
import com.majstr.backend.dto.PublicMaterialCalcRequest.Foundation;
import com.majstr.backend.dto.PublicMaterialCalcRequest.Inputs;
import com.majstr.backend.dto.PublicMaterialCalcRequest.Masonry;
import com.majstr.backend.dto.PublicMaterialCalcRequest.PostSection;
import com.majstr.backend.dto.PublicMaterialCalcRequest.PublicCalculator;
import com.majstr.backend.dto.PublicMaterialCalcResponse;
import com.majstr.backend.service.MaterialCalculatorService.CalcLine;
import com.majstr.backend.service.PublicMaterialCalculatorService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * «Калькулятор бетону» and «Калькулятор газоблоку» (iteration-concrete-block-calculators): the sizes become a
 * volume or an area, the library's own positions buy the materials, the blocks come out in pieces of the
 * visitor's block, and nothing is counted that the library has no checked figure for — rebar, masonry
 * reinforcement (owner, 2026-12-21).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ConcreteAndBlockCalculatorIntegrationTest extends IntegrationTestBase {

    private static final AtomicInteger NEXT_IP = new AtomicInteger(1);

    @Autowired PublicMaterialCalculatorService publicService;
    @Autowired JdbcTemplate jdbc;
    @Autowired Environment env;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void readyMixIsTheStripsVolumePlusTheNormsOwnOneAndAHalfPercent_andNoRebar() {
        PublicMaterialCalcResponse res = publicService.calculate(concrete(new Concrete(Foundation.STRIP, null,
                bd("30"), bd("0.4"), bd("0.8"), null, null, null)));

        assertThat(res.geometry().volume()).isEqualByComparingTo("9.6");
        CalculatedMaterialLine concrete = only(res, "Бетон товарний");
        assertThat(concrete.baseQuantity()).isEqualByComparingTo("9.6");
        assertThat(concrete.wastePercent()).isEqualByComparingTo("1.5");
        assertThat(concrete.quantity()).isEqualByComparingTo("10"); // 9,744 bought as whole m³, as in the app
        assertThat(names(res)).doesNotContain("Арматура").hasSize(1);
    }

    @Test
    void siteMixBuysCementSandAndCrushedStonePerCubicMetre() {
        PublicMaterialCalcResponse res = publicService.calculate(concrete(new Concrete(Foundation.SLAB, ConcreteMix.SITE,
                bd("6"), bd("4"), bd("0.2"), null, null, null)));

        assertThat(res.geometry().volume()).isEqualByComparingTo("4.8");
        assertThat(only(res, "Цемент").baseQuantity()).isEqualByComparingTo("1593.6");
        assertThat(only(res, "Щебінь").baseQuantity()).isEqualByComparingTo("3.84");
        assertThat(only(res, "Пісок").baseQuantity()).isEqualByComparingTo("2.4");
    }

    @Test
    void postsAreCountTimesSectionTimesDepth_roundOrSquare() {
        PublicMaterialCalcResponse round = publicService.calculate(concrete(new Concrete(Foundation.POSTS, null,
                null, null, bd("1.5"), 10, bd("200"), null)));
        PublicMaterialCalcResponse square = publicService.calculate(concrete(new Concrete(Foundation.POSTS, null,
                null, null, bd("1.5"), 10, bd("200"), PostSection.SQUARE)));

        assertThat(round.geometry().volume()).isEqualByComparingTo("0.471"); // 10 × π × 0,1² × 1,5
        assertThat(square.geometry().volume()).isEqualByComparingTo("0.6");
    }

    @Test
    void aWallsBlocksComeFromTheNormsCubicMetresWithTheAllowance_inPiecesOfHisBlock() {
        // 10 × 3 − 4 = 26 m² × 0,3 = 7,8 m³; the norm buys 0,99 of it = 7,722 m³, + 10 % = 8,4942 m³;
        // a 600 × 200 × 300 block is 0,036 m³ → 235,95 → 236 pieces.
        PublicMaterialCalcResponse res = publicService.calculate(block(wall("10", "3", "4", "300", "600", "200", false)));

        assertThat(res.geometry().area()).isEqualByComparingTo("26");
        assertThat(res.geometry().volume()).isEqualByComparingTo("7.8");
        assertThat(res.geometry().blocks()).isEqualTo(236);
        assertThat(only(res, "Блок газобетонний").baseQuantity()).isEqualByComparingTo("7.722");
        assertThat(only(res, "Клей для газобетону").baseQuantity()).isEqualByComparingTo("195");
    }

    @Test
    void aPartitionIsPerSquareMetreTimesItsThickness() {
        // 4 × 3 = 12 m² × 100 mm × 0,001 = 1,2 m³ (V151 wrote 0,00099 into a 4-decimal column, which kept
        // 0,0010 — a partition buys 1,00 m³ per m³ where a wall buys 0,99), + 10 % → / 0,012 m³ = 110.
        PublicMaterialCalcResponse res = publicService.calculate(block(wall("4", "3", null, "100", "600", "200", false)));

        assertThat(only(res, "Блок газобетонний").baseQuantity()).isEqualByComparingTo("1.2");
        assertThat(res.geometry().blocks()).isEqualTo(110);
        assertThat(lines(wall("4", "3", null, "100", "600", "200", false)))
                .containsExactly("Кладка перегородки з газоблоку (піноблоку) до 50 м²");
    }

    @Test
    void aThicknessTheLibraryDoesNotSellIsCountedByTheSameNormButCarriedUnderItsOwnName() {
        PublicMaterialCalcResponse w375 = publicService.calculate(block(wall("10", "3", null, "375", "625", "250", false)));
        PublicMaterialCalcResponse w300 = publicService.calculate(block(wall("10", "3", null, "300", "625", "250", false)));

        // Per m³ the two thicknesses buy the same figure: 30 m² × 0,375 × 0,99 and × 0,3 × 0,99.
        assertThat(only(w375, "Блок газобетонний").baseQuantity()).isEqualByComparingTo("11.138");
        assertThat(only(w300, "Блок газобетонний").baseQuantity()).isEqualByComparingTo("8.91");
        assertThat(publicService.plan(block(wall("10", "3", null, "375", "625", "250", false))).lines())
                .extracting(CalcLine::name)
                .containsExactly("Кладка стін з газоблоку або піноблоку 375 мм");
    }

    @Test
    void theFirstCourseOnMortarReadsTheWallsThicknessAsItsSection() {
        // 6,1 kg of cement per м.п. per metre of section: 10 m × 0,3 m = 18,3 kg.
        PublicMaterialCalcResponse res = publicService.calculate(block(wall("10", "3", null, "300", "600", "200", true)));

        assertThat(only(res, "Цемент").baseQuantity()).isEqualByComparingTo("18.3");
        assertThat(res.missing()).isEmpty();
    }

    @Test
    void everyPositionTheTwoPagesNameIsStillInTheLibrary() {
        for (String position : List.of("Бетонування фундаменту з міксера (приймання, вібрування)",
                "Приготування бетонного розчину для фундаменту",
                "Кладка перегородки з газоблоку (піноблоку) до 50 м²",
                "Кладка перегородки з газоблоку (піноблоку) від 50 м²",
                "Кладка стін з газоблоку або піноблоку 200 мм",
                "Кладка стін з газоблоку або піноблоку 300 мм",
                "Кладка першого (вирівнюючого) ряду газоблоку на цементний розчин")) {
            Integer n = jdbc.queryForObject("SELECT count(*) FROM catalog_templates WHERE name = ?", Integer.class, position);
            assertThat(n).as(position).isPositive();
        }
    }

    @Test
    void wrongOrMissingSizesAreA400InUkrainian() throws Exception {
        HttpResponse<String> openings = post("""
                {"calculator":"GAS_BLOCK","inputs":{"masonry":{"lengthM":2,"heightM":2,"openingsArea":4,
                 "thicknessMm":300,"blockLengthMm":600,"blockHeightMm":200}}}
                """);
        assertThat(openings.statusCode()).isEqualTo(400);
        assertThat(openings.body()).contains("Вікна й двері займають більше");

        assertThat(post("{\"calculator\":\"GAS_BLOCK\",\"inputs\":{}}").body()).contains("Вкажіть довжину й висоту стін");
        assertThat(post("""
                {"calculator":"CONCRETE","inputs":{"concrete":{"foundation":"POSTS","heightM":1.5}}}
                """).body()).contains("Вкажіть, скільки стовпчиків");
        assertThat(post("""
                {"calculator":"GAS_BLOCK","inputs":{"masonry":{"lengthM":2,"heightM":2,
                 "thicknessMm":40,"blockLengthMm":600,"blockHeightMm":200}}}
                """).statusCode()).isEqualTo(400);
        // The four older pages still need their area.
        assertThat(post("{\"calculator\":\"SCREED\",\"inputs\":{\"screed\":\"CEMENT\"}}").body()).contains("Вкажіть площу");
    }

    private static Masonry wall(String length, String height, String openings, String mm, String blockL, String blockH,
                                boolean firstRow) {
        return new Masonry(bd(length), bd(height), openings == null ? null : bd(openings), bd(mm), bd(blockL), bd(blockH),
                firstRow);
    }

    private List<String> lines(Masonry m) {
        return publicService.plan(block(m)).lines().stream().map(CalcLine::name).toList();
    }

    private static PublicMaterialCalcRequest concrete(Concrete c) {
        return new PublicMaterialCalcRequest(PublicCalculator.CONCRETE, inputs(c, null));
    }

    private static PublicMaterialCalcRequest block(Masonry m) {
        return new PublicMaterialCalcRequest(PublicCalculator.GAS_BLOCK, inputs(null, m));
    }

    private static Inputs inputs(Concrete c, Masonry m) {
        return new Inputs(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                c, m);
    }

    private static CalculatedMaterialLine only(PublicMaterialCalcResponse res, String namePrefix) {
        List<CalculatedMaterialLine> found = res.materials().stream().filter(m -> m.name().startsWith(namePrefix)).toList();
        assertThat(found).as("a line named %s in %s", namePrefix, names(res)).hasSize(1);
        return found.getFirst();
    }

    private static List<String> names(PublicMaterialCalcResponse res) {
        return res.materials().stream().map(CalculatedMaterialLine::name).toList();
    }

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    private HttpResponse<String> post(String json) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + env.getProperty("local.server.port")
                        + "/api/public/materials/calc"))
                .header("Content-Type", "application/json")
                // Each call its own address: the page's per-IP limit is not what this test is about.
                .header("X-Forwarded-For", "203.0.113." + NEXT_IP.getAndIncrement())
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
