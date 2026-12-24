package com.majstr.backend.service;

import com.majstr.backend.dto.EstimateItemResponse;
import com.majstr.backend.dto.EstimateResponse;
import com.majstr.backend.entity.CatalogItem;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.Unit;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** «Схоже, забув» rules that need no database (iteration-assistant-2b). */
class SecondEyeServiceTest {

    @Test
    void aKitchenIsNotABathroom_evenWhenItsWordsEndInВання() {
        List<CatalogItem> catalog = List.of(row("Нанесення гідроізоляційної мастики у 2 шари", "174"),
                row("Затирання швів від 3 мм цементною сумішшю", "174"));
        EstimateResponse kitchen = estimate(line("Облицювання кухонного фартуха плиткою", "1.8"),
                line("Фарбування стін", "25"));

        List<String> titles = SecondEyeService.forgot(kitchen, catalog, "Кухня, Липова 7", null).stream()
                .map(SecondEyeService.Found::title).toList();

        assertThat(titles).doesNotContain("Нанесення гідроізоляційної мастики у 2 шари");
        assertThat(titles).contains("Затирання швів від 3 мм цементною сумішшю");
        assertThat(SecondEyeService.forgot(kitchen, catalog, "Ванна, Садова 14", null).stream()
                .map(SecondEyeService.Found::title).toList()).contains("Нанесення гідроізоляційної мастики у 2 шари");
    }

    @Test
    void theTileAreaIsTheTileBeingLaid_notItsRemovalOrGrout() {
        assertThat(SecondEyeService.tileArea(List.of(line("Демонтаж плитки", "14"), line("Укладання плитки 200х200", "14"),
                line("Затирання швів у плитці", "14"), line("Облицювання фартуха плиткою", "1.8"))))
                .isEqualByComparingTo("15.8");
    }

    // ---- «Не сходиться» (owner's fixes, 2026-12-23) ------------------------------------------------------------

    @Test
    void mismatch_bathAndWcEachSquare_nothing_withRoomsAndWithout() {
        assertThat(SecondEyeService.mismatch(estimate(
                lineIn("Ванна", "Укладання плитки 300х600", "20"), lineIn("Ванна", "Заповнення швів цементною сумішшю", "20"),
                lineIn("Туалет", "Укладання плитки 300х600", "8"), lineIn("Туалет", "Заповнення швів цементною сумішшю", "8"))))
                .isEmpty();
        assertThat(SecondEyeService.mismatch(estimate(
                line("Укладання плитки 300х600", "20"), line("Заповнення швів цементною сумішшю", "20"),
                line("Укладання плитки 200х200", "8"), line("Заповнення швів цементною сумішшю з латексом", "8"))))
                .isEmpty();
    }

    @Test
    void mismatch_preparingOldTileIsNotTile_nothing() {
        assertThat(SecondEyeService.mismatch(estimate(
                line("Підготовка старої плитки під укладання плитки на плитку (шліфування, знежирення)", "14"),
                line("Укладання плитки 300х600", "14"), line("Заповнення швів цементною сумішшю", "14")))).isEmpty();
    }

    @Test
    void mismatch_clinkerAndWallsTogetherAreTheTile_nothing() {
        assertThat(SecondEyeService.mismatch(estimate(
                line("Облицювання фасаду клінкерною плиткою", "10"), line("Укладання плитки 300х600", "14"),
                line("Заповнення швів цементною сумішшю", "24")))).isEmpty();
    }

    @Test
    void mismatch_fourteenLaidFortyOneGrouted_isAHint_toTheTile() {
        List<SecondEyeService.Found> found = SecondEyeService.mismatch(estimate(
                line("Укладання плитки 300х600", "14"), line("Заповнення швів цементною сумішшю", "41")));
        assertThat(found).hasSize(1);
        assertThat(found.get(0).action().quantity()).isEqualByComparingTo("14");
    }

    @Test
    void mastersWord_andTheShownFigure() {
        assertThat(SecondEyeService.masters(1)).isEqualTo("1 майстер");
        assertThat(SecondEyeService.masters(3)).isEqualTo("3 майстри");
        assertThat(SecondEyeService.masters(5)).isEqualTo("5 майстрів");
        assertThat(SecondEyeService.masters(11)).isEqualTo("11 майстрів");
        assertThat(SecondEyeService.masters(12)).isEqualTo("12 майстрів");
        assertThat(SecondEyeService.masters(21)).isEqualTo("21 майстер");
        assertThat(SecondEyeService.masters(22)).isEqualTo("22 майстри");
        assertThat(SecondEyeService.shown(new java.math.BigDecimal("25"))).isEqualByComparingTo("25");
        assertThat(SecondEyeService.shown(new java.math.BigDecimal("1234.5"))).isEqualByComparingTo("1230");
    }

    @Test
    void mismatch_ukladkaIsTile_fourteenVersusFortyOne_isAHint() {
        assertThat(SecondEyeService.mismatch(estimate(line("Укладка плитки на стіну", "14"),
                line("Заповнення швів цементною сумішшю", "41")))).hasSize(1);
    }

    @Test
    void mismatch_twoGroutLinesThatDoNotAddUp_unclearWhich_noHint_washingOnItsOwn() {
        assertThat(SecondEyeService.mismatch(estimate(line("Укладання плитки 300х600", "14"),
                line("Заповнення швів цементною сумішшю", "10"), line("Затирання швів у декоративній плитці, мозаїці", "10"))))
                .isEmpty();
        // Grout squares; the washing does not — only the washing is a hint.
        List<SecondEyeService.Found> found = SecondEyeService.mismatch(estimate(line("Укладання плитки 300х600", "14"),
                line("Заповнення швів цементною сумішшю", "14"),
                line("Миття плитки від цементного нальоту після затирання", "30")));
        assertThat(found).extracting(SecondEyeService.Found::title)
                .containsExactly("Миття плитки від цементного нальоту після затирання");
    }

    // ---- «Схоже, забув» -----------------------------------------------------------------------------------------

    private static final List<CatalogItem> TILER = List.of(
            row("Затирання швів від 3 мм цементною сумішшю", "174"), row("Ґрунтування поверхні", "43"),
            row("Нанесення гідроізоляційної мастики у 2 шари", "174"));

    private static List<String> forgotTitles(EstimateResponse e, String project, BigDecimal floor) {
        return SecondEyeService.forgot(e, TILER, project, floor).stream().map(SecondEyeService.Found::title).toList();
    }

    private static SecondEyeService.Found forgotOne(EstimateResponse e, String project, BigDecimal floor, String title) {
        return SecondEyeService.forgot(e, TILER, project, floor).stream().filter(f -> f.title().equals(title))
                .findFirst().orElseThrow(() -> new AssertionError(title + " not offered"));
    }

    @Test
    void forgot_joints_filledAreGrouted_noGroutOffered() {
        assertThat(forgotTitles(estimate(line("Укладання плитки 300х600", "14"),
                line("Заповнення швів цементною сумішшю", "14")), "Кухня", null))
                .doesNotContain("Затирання швів від 3 мм цементною сумішшю");
    }

    @Test
    void forgot_grout_coversTheTileOnly_notItsPreparation() {
        assertThat(forgotOne(estimate(line("Підготовка старої плитки під укладання плитки на плитку (шліфування, знежирення)", "14"),
                line("Укладання плитки 300х600", "14")), "Кухня", null, "Затирання швів від 3 мм цементною сумішшю")
                .action().quantity()).isEqualByComparingTo("14");
    }

    @Test
    void forgot_sidingIsNotTile_noGroutNoPrimer() {
        assertThat(forgotTitles(estimate(line("Облицювання фасаду сайдингом", "100"), line("Фарбування цоколя", "10")),
                "Будинок", null)).doesNotContain("Затирання швів від 3 мм цементною сумішшю", "Ґрунтування поверхні");
    }

    @Test
    void forgot_waterproofing_isTheFloorOnce_notEveryFloorJob() {
        assertThat(forgotOne(estimate(line("Демонтаж керамічної плитки з підлоги", "4"),
                line("Ґрунтування основи підлоги", "4"), line("Укладання плитки на підлогу", "4")), "Ванна, Садова 14", null,
                "Нанесення гідроізоляційної мастики у 2 шари").action().quantity()).isEqualByComparingTo("4");
    }

    @Test
    void forgot_floorsThatDisagreeWithoutRooms_areAsked_notGuessed() {
        assertThat(SecondEyeService.floorArea(List.of(line("Укладання плитки на підлогу", "4"),
                line("Ґрунтування основи підлоги", "6")))).isNull();
        // Rooms: one floor per room, the rooms added.
        assertThat(SecondEyeService.floorArea(List.of(lineIn("Ванна", "Укладання плитки на підлогу", "4"),
                lineIn("Ванна", "Ґрунтування основи підлоги", "4"), lineIn("Кухня", "Укладання ламінату на підлогу", "12"))))
                .isEqualByComparingTo("16");
    }

    @Test
    void forgot_waterproofing_isTheWetRoomsFloor_notTheWholeObjects() {
        // The sketch's floor of every room (16) is passed; the bathroom's floor is 4.
        assertThat(forgotOne(estimate(lineIn("Ванна", "Укладання плитки на підлогу", "4"),
                lineIn("Ванна", "Укладання плитки 300х600", "18"), lineIn("Кухня", "Укладання ламінату прямим способом", "12")),
                "Квартира, Садова 14", new BigDecimal("16"), "Нанесення гідроізоляційної мастики у 2 шари")
                .action().quantity()).isEqualByComparingTo("4");
    }

    @Test
    void forgot_onlyWorkRowsOfHisCatalog_andANonSquareMetreRowIsAsked() {
        CatalogItem material = row("Затирання швів від 3 мм цементною сумішшю", "300");
        material.setType(ItemType.MATERIAL);
        CatalogItem perPiece = row("Ґрунтування поверхні", "500");
        perPiece.setUnit(Unit.PIECE);
        List<SecondEyeService.Found> found = SecondEyeService.forgot(estimate(line("Укладання плитки 300х600", "14"),
                line("Фарбування стін", "20")), List.of(material, perPiece), "Кухня", null);
        assertThat(found).extracting(SecondEyeService.Found::title).doesNotContain("Затирання швів від 3 мм цементною сумішшю");
        SecondEyeService.Found primer = found.stream().filter(f -> f.title().equals("Ґрунтування поверхні")).findFirst().orElseThrow();
        assertThat(primer.action().quantity()).isNull(); // asked, never a silent «1»
    }

    // ---- FREE (owner, 2026-12-23): two hints of FORGOT + CHEAP together, every MISMATCH, the rest teased ----------

    private static SecondEyeService.Found hint(String kind, String title, String amount) {
        return new SecondEyeService.Found(kind, kind + ":" + title, title, null, new BigDecimal(amount), null);
    }

    @Test
    void free_twoOfForgotAndCheapTogether_everyMismatch_theRestTeased() {
        List<SecondEyeService.Found> found = List.of(
                hint("FORGOT", "Гідроізоляція", "700"), hint("FORGOT", "Сміття", "600"), hint("FORGOT", "Захист", "120"),
                hint("CHEAP", "Укладання плитки", "900"), hint("CHEAP", "Демонтаж", "50"),
                hint("MISMATCH", "Шви", "-300"), hint("MISMATCH", "Миття", "10"));

        List<String> shown = SecondEyeService.freeShown(found).stream().map(SecondEyeService.Found::title).toList();

        assertThat(shown).containsExactlyInAnyOrder("Укладання плитки", "Гідроізоляція", "Шви", "Миття");
    }

    private static CatalogItem row(String name, String price) {
        CatalogItem c = new CatalogItem();
        c.setName(name);
        c.setType(ItemType.WORK);
        c.setUnit(Unit.M2);
        c.setDefaultPrice(new BigDecimal(price));
        return c;
    }

    private static EstimateItemResponse line(String name, String qty) {
        EstimateItemResponse i = mock(EstimateItemResponse.class);
        when(i.type()).thenReturn(ItemType.WORK);
        when(i.name()).thenReturn(name);
        when(i.unit()).thenReturn(Unit.M2);
        when(i.quantity()).thenReturn(new BigDecimal(qty));
        when(i.id()).thenReturn(java.util.UUID.randomUUID());
        when(i.unitPrice()).thenReturn(new BigDecimal("100"));
        return i;
    }

    private static EstimateItemResponse lineIn(String room, String name, String qty) {
        EstimateItemResponse i = line(name, qty);
        when(i.room()).thenReturn(room);
        return i;
    }

    private static EstimateResponse estimate(EstimateItemResponse... items) {
        EstimateResponse e = mock(EstimateResponse.class);
        when(e.items()).thenReturn(new ArrayList<>(List.of(items)));
        return e;
    }
}
