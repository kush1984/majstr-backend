package com.majstr.backend.service;

import com.majstr.backend.dto.AssistantView;
import com.majstr.backend.entity.CatalogItem;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.service.importer.AssistantExtractor;
import com.majstr.backend.service.importer.DictationExtractor;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The assistant's code-side rules (iteration-assistant-2a): the client's message, the model's pointing at catalog
 * rows (only rows he has), the trade tie-breaker, and the narrowing of a big catalog.
 */
class AssistantServiceTest {

    @Test
    void theClientMessage_sectionsWithSums_worksTotal_materialsApart_hisName_noMarkupInAName() {
        String text = AssistantService.clientText("Ванна, Садова 14 [+15%]",
                List.of(new AssistantView.Section("Укладання плитки", new BigDecimal("22800")),
                        new AssistantView.Section("Демонтаж", new BigDecimal("1250.5"))),
                new BigDecimal("24050.5"), true, "Андрій");
        assertThat(text).isEqualTo("""
                Добрий день! Ванна, Садова 14:
                • Укладання плитки — 22\u00A0800\u00A0₴
                • Демонтаж — 1\u00A0250,50\u00A0₴
                Разом роботи: 24\u00A0050,50\u00A0₴.
                Матеріали окремо.
                Андрій, майстер""");
        assertThat(AssistantService.clientText(null, List.of(), BigDecimal.ZERO, false, null))
                .isEqualTo("Добрий день!\nРазом роботи: 0\u00A0₴.");
    }

    @Test
    void sums_keepTheirThousandsAndTheirHryvniaTogether_noBreakSpaces() {
        assertThat(AssistantService.money(new BigDecimal("52871"))).isEqualTo("52\u00A0871\u00A0₴");
        assertThat(AssistantService.money(new BigDecimal("1250.5"))).isEqualTo("1\u00A0250,50\u00A0₴");
        assertThat(AssistantService.money(new BigDecimal("25"))).doesNotContain(" ");
    }

    @Test
    void theClientReadsTheWorksWhileThereAreFew_bySectionOnceItIsLong() {
        var few = estimate(9 - 1);
        assertThat(AssistantService.forClient(few)).extracting(AssistantView.Section::name).startsWith("Робота 1", "Робота 2");
        var many = estimate(AssistantService.CLIENT_LINES + 1);
        assertThat(AssistantService.forClient(many)).extracting(AssistantView.Section::name).containsExactly("Плитка");
    }

    private static com.majstr.backend.dto.EstimateResponse estimate(int works) {
        List<com.majstr.backend.dto.EstimateItemResponse> items = new ArrayList<>();
        for (int i = 1; i <= works; i++) {
            com.majstr.backend.dto.EstimateItemResponse item = org.mockito.Mockito.mock(com.majstr.backend.dto.EstimateItemResponse.class);
            org.mockito.Mockito.when(item.type()).thenReturn(com.majstr.backend.entity.ItemType.WORK);
            org.mockito.Mockito.when(item.name()).thenReturn("Робота " + i);
            org.mockito.Mockito.when(item.category()).thenReturn("Плитка");
            org.mockito.Mockito.when(item.lineTotal()).thenReturn(BigDecimal.TEN);
            items.add(item);
        }
        com.majstr.backend.dto.EstimateResponse e = org.mockito.Mockito.mock(com.majstr.backend.dto.EstimateResponse.class);
        org.mockito.Mockito.when(e.items()).thenReturn(items);
        return e;
    }

    @Test
    void theModelOnlyPointsAtRowsHeHas_anythingElseKeepsHisWords() {
        List<CatalogItem> catalog = List.of(item("Демонтаж плитки", Trade.TILING), item("Укладання плитки 300х600", Trade.TILING),
                item("Монтаж інсталяції для унітазу", Trade.PLUMBING));
        AssistantExtractor.Heard heard = new AssistantExtractor.Heard(null, null, null, List.of(
                spoken("зняти стару плитку"), spoken("плитка на стіни"), spoken("розетки")),
                new ArrayList<>(java.util.Arrays.asList("Демонтаж плитки", "Укладання плитки вигадана", null)));

        List<DictationExtractor.Spoken> pointed = AssistantService.pointed(heard, catalog, new ArrayList<>(), java.util.Map.of());

        assertThat(pointed).extracting(DictationExtractor.Spoken::name)
                .containsExactly("Демонтаж плитки", "Плитка на стіни", "Розетки");
        assertThat(AssistantService.tradeOf(heard, catalog)).isEqualTo(Trade.TILING);
    }

    @Test
    void noSizeSaid_theFirstSizeInHisCatalogOrder_everyTime_andItIsSaid() {
        CatalogItem big = item("Укладання плитки 300х600", Trade.TILING);
        big.setDefaultPrice(new BigDecimal("950"));
        CatalogItem mosaic = item("Укладання плитки 100х100", Trade.TILING);
        mosaic.setDefaultPrice(new BigDecimal("1400"));
        CatalogItem small = item("Укладання плитки 300х300", Trade.TILING);
        small.setDefaultPrice(new BigDecimal("1000"));
        List<CatalogItem> catalog = List.of(mosaic, small, big);
        // No history: the cheapest — an ordinary format, never the mosaic — whatever the model picked.
        for (String modelPick : List.of("Укладання плитки 100х100", "Укладання плитки 300х300", "Укладання плитки 300х600")) {
            List<String> assumed = new ArrayList<>();
            AssistantExtractor.Heard heard = new AssistantExtractor.Heard(null, null, null, List.of(spoken("плитка на стіни")),
                    List.of(modelPick));
            assertThat(AssistantService.pointed(heard, catalog, assumed, java.util.Map.of())).extracting(DictationExtractor.Spoken::name)
                    .containsExactly("Укладання плитки 300х600");
            assertThat(assumed).containsExactly("Укладання плитки 300х600");
        }
        // His history wins over price: he lays 300×300 most.
        List<String> fromHistory = new ArrayList<>();
        AssistantService.pointed(new AssistantExtractor.Heard(null, null, null, List.of(spoken("плитка")),
                List.of("Укладання плитки 300х600")), catalog, fromHistory, java.util.Map.of("Укладання плитки 300х300", 7L));
        assertThat(fromHistory).containsExactly("Укладання плитки 300х300");
        // A size he DID say is his choice — kept.
        List<String> assumed = new ArrayList<>();
        AssistantExtractor.Heard said = new AssistantExtractor.Heard(null, null, null, List.of(spoken("плитка 30 на 30")),
                List.of("Укладання плитки 300х300"));
        assertThat(AssistantService.pointed(said, catalog, assumed, java.util.Map.of())).extracting(DictationExtractor.Spoken::name)
                .containsExactly("Укладання плитки 300х300");
        assertThat(assumed).isEmpty();
    }

    @Test
    void anAreaSaidOnceIsOfferedForTheNextJob_twoAreasOrPiecesAreNoGuess() {
        var demolition = line("Демонтаж плитки", com.majstr.backend.entity.Unit.M2, "14");
        var laying = line("Укладання плитки 300х600", com.majstr.backend.entity.Unit.M2, null);
        var s = AssistantService.sameUnitQuantity(List.of(demolition, laying), laying, com.majstr.backend.entity.Unit.M2);
        assertThat(s.getKey()).isEqualByComparingTo("14");
        assertThat(s.getValue()).isEqualTo("Демонтаж плитки");

        var walls = line("Штукатурка стін", com.majstr.backend.entity.Unit.M2, "30");
        assertThat(AssistantService.sameUnitQuantity(List.of(demolition, walls, laying), laying,
                com.majstr.backend.entity.Unit.M2)).isNull();
        var mixer = line("Змішувач", com.majstr.backend.entity.Unit.PIECE, "1");
        var sink = line("Раковина", com.majstr.backend.entity.Unit.PIECE, null);
        assertThat(AssistantService.sameUnitQuantity(List.of(mixer, sink), sink, com.majstr.backend.entity.Unit.PIECE)).isNull();
    }

    @Test
    void theSameSurfaceWins_overOtherAreasInTheEstimate() {
        var apron = line("Облицювання фартуха", com.majstr.backend.entity.Unit.M2, "1.8");
        var plaster = line("Штукатурка стін", com.majstr.backend.entity.Unit.M2, "25");
        var paint = line("фарбування стін", com.majstr.backend.entity.Unit.M2, null);
        List<String> surfaces = java.util.Arrays.asList(null, "WALLS", "WALLS");
        var s = AssistantService.sameSurfaceQuantity(List.of(apron, plaster, paint), surfaces, 2);
        assertThat(s.getKey()).isEqualByComparingTo("25");
        assertThat(s.getValue()).isEqualTo("Штукатурка стін");
        // By unit alone there are two areas — no guess.
        assertThat(AssistantService.sameUnitQuantity(List.of(apron, plaster, paint), paint, com.majstr.backend.entity.Unit.M2)).isNull();
    }

    private static com.majstr.backend.dto.DictationParseResponse.DictationItem line(String name,
            com.majstr.backend.entity.Unit unit, String qty) {
        return new com.majstr.backend.dto.DictationParseResponse.DictationItem(name, name, unit,
                qty == null ? null : new BigDecimal(qty), null, com.majstr.backend.entity.ItemType.WORK, null, null, null, List.of());
    }

    @Test
    void aBigCatalogIsNarrowedToTheRowsSharingAWordWithWhatHeSaid() {
        List<CatalogItem> catalog = new ArrayList<>();
        for (int i = 0; i < AssistantService.CATALOG_CAP + 50; i++) catalog.add(item("Фарбування стелі " + i, Trade.PAINTER));
        catalog.add(item("Демонтаж плитки", Trade.TILING));
        List<String> names = AssistantService.catalogNames(catalog, "зняти плитку у ванній");
        assertThat(names).containsExactly("Демонтаж плитки");
        assertThat(AssistantService.catalogNames(catalog.subList(0, 10), "будь-що")).hasSize(10);
    }

    /** The library's tile-laying rows by size, at the library's prices (V82). */
    private static List<CatalogItem> librarySizes(String... skip) {
        List<CatalogItem> out = new ArrayList<>();
        String[][] rows = {{"100х100", "1100"}, {"200х200", "880"}, {"300х300", "900"}, {"300х600", "950"},
                {"300х900", "950"}, {"600х600", "900"}, {"600х1200", "1000"}, {"800х800", "950"}, {"800х1600", "1077"}};
        for (String[] r : rows) {
            if (java.util.Arrays.asList(skip).contains(r[0])) continue;
            CatalogItem c = item("Укладання плитки " + r[0], Trade.TILING);
            c.setDefaultPrice(new BigDecimal(r[1]));
            out.add(c);
        }
        return out;
    }

    @Test
    void noSizeSaid_noHistory_theUsualSizeForTheSurface_neverTheCheapest() {
        List<CatalogItem> library = librarySizes();
        assertThat(AssistantService.typicalSize(library, java.util.Map.of(), "WALLS")).contains("Укладання плитки 300х600");
        assertThat(AssistantService.typicalSize(library, java.util.Map.of(), "FLOOR")).contains("Укладання плитки 600х600");
        assertThat(AssistantService.typicalSize(library, java.util.Map.of(), null)).contains("Укладання плитки 300х600");
        // His catalog has neither: the middle one by price, not the 200×200 at 880 ₴.
        List<CatalogItem> without = librarySizes("300х600", "600х600");
        assertThat(AssistantService.typicalSize(without, java.util.Map.of(), "WALLS")).contains("Укладання плитки 800х800");
        // His history still wins.
        assertThat(AssistantService.typicalSize(library, java.util.Map.of("Укладання плитки 200х200", 3L), "FLOOR"))
                .contains("Укладання плитки 200х200");
        // A tie at the top of his history: the surface's usual size if it is among them, else as before.
        java.util.Map<String, Long> tie = java.util.Map.of("Укладання плитки 300х600", 1L, "Укладання плитки 600х600", 1L);
        assertThat(AssistantService.typicalSize(library, tie, "WALLS")).contains("Укладання плитки 300х600");
        assertThat(AssistantService.typicalSize(library, tie, "FLOOR")).contains("Укладання плитки 600х600");
        java.util.Map<String, Long> clear = java.util.Map.of("Укладання плитки 300х900", 3L, "Укладання плитки 300х600", 1L);
        assertThat(AssistantService.typicalSize(library, clear, "WALLS")).contains("Укладання плитки 300х900");
        // Through pointed(): a floor heard with no size.
        List<String> assumed = new ArrayList<>();
        AssistantExtractor.Heard floor = new AssistantExtractor.Heard(null, null, null, List.of(spoken("плитка на підлогу")),
                List.of("Укладання плитки 200х200"), List.of("FLOOR"), AssistantExtractor.Room.NONE);
        assertThat(AssistantService.pointed(floor, library, assumed, java.util.Map.of()))
                .extracting(DictationExtractor.Spoken::name).containsExactly("Укладання плитки 600х600");
        assertThat(assumed).containsExactly("Укладання плитки 600х600");
    }

    @Test
    void aWordingHeTaught_beatsTheModelsOtherPick() {
        // iteration-assistant-6: he once corrected «плитка на підлогу» to his 600×600 row; the model now points at 300×600.
        CatalogItem taught = item("Укладання плитки 600х600", Trade.TILING);
        taught.setId(java.util.UUID.randomUUID());
        CatalogItem modelPick = item("Укладання плитки 300х600", Trade.TILING);
        modelPick.setId(java.util.UUID.randomUUID());
        List<CatalogItem> catalog = List.of(taught, modelPick);
        java.util.Map<String, java.util.UUID> synonyms = java.util.Map.of(
                com.majstr.backend.service.importer.CatalogMatcher.normalize("плитка на підлогу"), taught.getId());
        AssistantExtractor.Heard heard = new AssistantExtractor.Heard(null, null, null, List.of(spoken("плитка на підлогу")),
                List.of("Укладання плитки 300х600"));

        List<DictationExtractor.Spoken> pointed = AssistantService.pointed(heard, catalog, new ArrayList<>(),
                java.util.Map.of(), synonyms);

        assertThat(com.majstr.backend.service.importer.CatalogMatcher.match(pointed.get(0).name(), catalog, synonyms))
                .contains(taught);
        // Without what he taught, the model's pick stands.
        List<DictationExtractor.Spoken> untaught = AssistantService.pointed(heard, catalog, new ArrayList<>(), java.util.Map.of());
        assertThat(com.majstr.backend.service.importer.CatalogMatcher.match(untaught.get(0).name(), catalog, java.util.Map.of()))
                .contains(modelPick);
    }

    private static CatalogItem item(String name, Trade trade) {
        CatalogItem c = new CatalogItem();
        c.setName(name);
        c.setTrade(trade);
        return c;
    }

    private static DictationExtractor.Spoken spoken(String name) {
        return new DictationExtractor.Spoken(name, "м2", BigDecimal.ONE, null, "WORK");
    }
}
