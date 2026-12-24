package com.majstr.backend.service;

import com.majstr.backend.dto.MeasurementsResponse;
import com.majstr.backend.entity.MeasurementType;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.service.SketchRecipes.Answers;
import com.majstr.backend.service.SketchRecipes.Group;
import com.majstr.backend.service.SketchRecipes.Kind;
import com.majstr.backend.service.SketchRecipes.Planned;
import com.majstr.backend.service.SketchRecipes.Room;
import com.majstr.backend.service.SketchRecipes.Row;
import com.majstr.backend.service.SketchRecipes.Source;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * «Скласти кошторис» rules (iteration-assistant-3): what a room is by its name, the surfaces read off the measurement
 * names, the lines each kind of work makes, and that nothing measured as 0 becomes a 0 line.
 */
class SketchRecipesTest {

    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private static final Answers TYPICAL = new Answers(Map.of(), Map.of(), Map.of());

    @Test
    void aRoomIsReadByAWordThatStartsSo() {
        assertThat(SketchRecipes.kindOf("Ванна")).isEqualTo(Kind.BATH);
        assertThat(SketchRecipes.kindOf("3 Санвузол")).isEqualTo(Kind.BATH);
        assertThat(SketchRecipes.kindOf("1 Тамбур")).isEqualTo(Kind.HALL);
        assertThat(SketchRecipes.kindOf("Кухня-вітальня")).isEqualTo(Kind.KITCHEN);
        assertThat(SketchRecipes.kindOf("Туалет")).isEqualTo(Kind.WC);
        // «-вання» inside a word is not a bathroom.
        assertThat(SketchRecipes.kindOf("Облицювання")).isEqualTo(Kind.ROOM);
        assertThat(SketchRecipes.kindOf("Спальня")).isEqualTo(Kind.ROOM);
    }

    @Test
    void surfacesComeFromTheElementNames_wallsKeepLengthHeightAndDoors() {
        UUID floor = UUID.randomUUID();
        UUID wall = UUID.randomUUID();
        UUID perim = UUID.randomUUID();
        MeasurementsResponse.Room r = new MeasurementsResponse.Room(UUID.randomUUID(), "Кухня", null, 0, List.of(
                item(floor, "Підлога", MeasurementType.SURFACE, "12", "{}"),
                item(UUID.randomUUID(), "Стеля", MeasurementType.SURFACE, "12", "{}"),
                item(wall, "Стіна 1", MeasurementType.SURFACE, "36.2", """
                        {"unit":"MM","segments":[{"shape":"rect","mode":"d","values":{"a":14000,"b":2700}}],
                         "openings":[{"w":800,"h":2000,"n":1},{"w":1200,"h":1400,"n":2}]}"""),
                item(perim, "Периметр", MeasurementType.LINEAR, "14", "{}")), null, null, null);

        Room room = SketchRecipes.roomOf(r);

        assertThat(room.kind()).isEqualTo(Kind.KITCHEN);
        assertThat(room.floor()).containsExactly(floor);
        assertThat(room.floorArea()).isEqualByComparingTo("12");
        assertThat(room.wallIds()).containsExactly(wall);
        assertThat(room.height()).isEqualTo(2.7);
        assertThat(room.wallLength()).isEqualTo(14.0);
        assertThat(room.doors()).isEqualTo(1);
        assertThat(room.windows()).isEqualTo(2);
        assertThat(room.doorWidth()).isEqualTo(0.8);
        assertThat(room.perimeter()).isEqualTo(perim);
        assertThat(room.wallsPending()).isFalse();
    }

    @Test
    void painting_wallsOnlyWhenCeilingsSaidNo_protectionFirstCleanupLast() {
        Room kitchen = room("Кухня", "12", "36.2", 2.7);
        Answers no = new Answers(Map.of("painting.ceilings", "NO"), Map.of(), Map.of());

        List<Planned> lines = SketchEstimateService.merge(SketchRecipes.plan(List.of(Group.PAINTING), List.of(kitchen), no,
                List.of()));

        assertThat(lines.get(0).candidates().get(0)).isEqualTo("Захист підлоги картоном");
        assertThat(lines.get(lines.size() - 1).candidates().get(0)).isEqualTo("Прибирання приміщення після робіт");
        Planned paint = byName(lines, "Фарбування стін/стель (білий)");
        assertThat(paint.source()).isEqualTo(Source.REFS);
        assertThat(paint.refs()).containsExactlyElementsOf(kitchen.wallIds());
        assertThat(paint.quantity()).isEqualByComparingTo("36.2");
        assertThat(paint.unit()).isEqualTo(Unit.M2);
    }

    @Test
    void painting_ceilingsYes_aCeilingWithItsOwnRowIsItsOwnLine() {
        Room kitchen = room("Кухня", "12", "36.2", 2.7);

        List<Planned> lines = SketchRecipes.plan(List.of(Group.PAINTING), List.of(kitchen), TYPICAL, List.of());

        // Primer fits both: one line on walls + ceiling.
        Planned primer = byName(lines, "Грунтування перед шпаклівкою");
        assertThat(primer.quantity()).isEqualByComparingTo("48.2");
        // The finish coat has a ceiling wording of its own: two lines.
        assertThat(lines.stream().filter(p -> p.order() == 2)).hasSize(2);
    }

    @Test
    void twoKindsOfWorkInOneRoom_oneProtectionAndOneCleanup() {
        Room kitchen = room("Кухня", "12", "36.2", 2.7);

        List<Planned> lines = SketchEstimateService.merge(SketchRecipes.plan(List.of(Group.PLASTER, Group.PAINTING),
                List.of(kitchen), TYPICAL, List.of()));

        assertThat(lines.stream().filter(p -> p.candidates().get(0).equals("Захист підлоги картоном"))).hasSize(1);
        assertThat(lines.stream().filter(p -> p.candidates().get(0).equals("Прибирання приміщення після робіт"))).hasSize(1);
        // Plaster before painting — the order the work is done in.
        int plaster = indexOf(lines, "Штукатурні роботи");
        int paint = indexOf(lines, "Фарбування стін/стель (білий)");
        assertThat(plaster).isLessThan(paint);
    }

    @Test
    void wallsWithoutAHeight_areAsked_neverA0Line() {
        Room hall = new Room(UUID.randomUUID(), "Коридор", Kind.HALL, List.of(UUID.randomUUID()), new BigDecimal("6"),
                List.of(), BigDecimal.ZERO, List.of(new SketchRecipes.Wall(UUID.randomUUID(), BigDecimal.ZERO, 10.0, 0.0,
                "MM", List.of())), null, null);
        assertThat(hall.wallsPending()).isTrue();

        List<Planned> lines = SketchRecipes.plan(List.of(Group.PAINTING), List.of(hall),
                new Answers(Map.of("painting.ceilings", "NO"), Map.of(), Map.of()), List.of());

        Planned paint = byName(lines, "Фарбування стін/стель (білий)");
        assertThat(paint.source()).isEqualTo(Source.ASK);
        assertThat(paint.quantity()).isNull();
    }

    @Test
    void tiles_toAHeightBelowTheCeiling_areComputed_doorsFromTheFloor() {
        Room bath = new Room(UUID.randomUUID(), "Ванна", Kind.BATH, List.of(UUID.randomUUID()), new BigDecimal("4"),
                List.of(), BigDecimal.ZERO, List.of(new SketchRecipes.Wall(UUID.randomUUID(), new BigDecimal("18.4"), 8.0,
                2.5, "MM", List.of(new SketchRecipes.Opening(0.8, 2.0, 1)))), null, null);

        SketchRecipes.Tiled whole = SketchRecipes.tiledWalls(bath, new BigDecimal("2.5"));
        SketchRecipes.Tiled part = SketchRecipes.tiledWalls(bath, new BigDecimal("1.5"));

        assertThat(whole.whole()).isTrue();
        assertThat(part.whole()).isFalse();
        assertThat(part.area()).isEqualByComparingTo("10.80"); // 8 × 1,5 − 0,8 × 1,5
    }

    @Test
    void tiling_typical_bathFloorAndWallsWithWaterproofing_kitchenApronAsked() {
        Room bath = room("Ванна", "4", "18.4", 2.5);
        Room kitchen = room("Кухня", "12", "36.2", 2.5);
        Room bedroom = room("Спальня", "14", "40", 2.5);

        List<Planned> lines = SketchRecipes.plan(List.of(Group.TILING), List.of(bath, kitchen, bedroom), TYPICAL,
                List.of("Укладання плитки 300х600"));

        Planned bathTile = lines.stream().filter(p -> p.room().equals(bath.id())
                && p.candidates().get(0).equals("Укладання плитки 300х600")).findFirst().orElseThrow();
        assertThat(bathTile.quantity()).isEqualByComparingTo("22.4"); // floor 4 + walls 18,4
        assertThat(lines).anyMatch(p -> p.room().equals(bath.id())
                && p.candidates().get(0).equals("Нанесення гідроізоляційної мастики у 2 шари"));
        Planned apron = lines.stream().filter(p -> p.room().equals(kitchen.id()) && p.source() == Source.ASK)
                .findFirst().orElseThrow();
        assertThat(apron.candidates()).containsExactly("Укладання плитки 300х600");
        assertThat(lines).noneMatch(p -> bedroom.id().equals(p.room()));
    }

    @Test
    void flooring_skipsBathAndATiledFloor_screedPicksItsSizeByTheArea() {
        Room bath = room("Ванна", "4", "18.4", 2.5);
        Room kitchen = room("Кухня", "12", "36.2", 2.5);
        Room bedroom = room("Спальня", "14", "40", 2.5);
        Answers tiledKitchen = new Answers(Map.of("flooring.cover", "SCREED"), Map.of(), Map.of("tiling.where",
                List.of(new Row(kitchen.id(), null, "FLOOR", 1))));

        List<Planned> screed = SketchRecipes.plan(List.of(Group.TILING, Group.FLOORING), List.of(bath, kitchen, bedroom),
                tiledKitchen, List.of("Укладання плитки 300х600")).stream().filter(p -> p.group() == Group.FLOORING).toList();

        assertThat(screed).allMatch(p -> bedroom.id().equals(p.room()));
        assertThat(screed).anyMatch(p -> p.candidates().get(0).equals("Цементно-піщана стяжка до 20м2")); // 14 m² only

        List<Planned> laminate = SketchRecipes.plan(List.of(Group.FLOORING), List.of(bath, kitchen, bedroom), TYPICAL,
                List.of());
        assertThat(laminate).noneMatch(p -> bath.id().equals(p.room()));
        assertThat(laminate.stream().filter(p -> p.candidates().get(0).equals("Укладання ламінату прямим способом")))
                .hasSize(2);
    }

    @Test
    void skirting_isThePerimeterLessTheDoors_onlyWhenThePerimeterIsKnown() {
        UUID perim = UUID.randomUUID();
        Room bedroom = new Room(UUID.randomUUID(), "Спальня", Kind.ROOM, List.of(UUID.randomUUID()), new BigDecimal("14"),
                List.of(), BigDecimal.ZERO, List.of(new SketchRecipes.Wall(UUID.randomUUID(), new BigDecimal("40"), 15.0,
                2.7, "MM", List.of(new SketchRecipes.Opening(0.9, 2.1, 1)))), perim, new BigDecimal("15"));

        Planned skirting = SketchRecipes.plan(List.of(Group.FLOORING), List.of(bedroom), TYPICAL, List.of()).stream()
                .filter(p -> p.unit() == Unit.LINEAR_METER).findFirst().orElseThrow();

        assertThat(skirting.quantity()).isEqualByComparingTo("14.10");
        assertThat(SketchRecipes.plan(List.of(Group.FLOORING), List.of(room("Спальня", "14", "40", 2.7)), TYPICAL,
                List.of())).noneMatch(p -> p.unit() == Unit.LINEAR_METER);
    }

    @Test
    void electrical_countsPerRoom_bathSocketsWaterproof_metresAsked_panelWhenSaidYes() {
        Room bath = room("Ванна", "4", "18.4", 2.5);
        Room kitchen = room("Кухня", "12", "36.2", 2.5);
        Answers a = new Answers(Map.of("electrical.panel", "YES", "electrical.wall", "CONCRETE"), Map.of(), Map.of());

        List<Planned> lines = SketchRecipes.plan(List.of(Group.ELECTRICAL), List.of(bath, kitchen), a, List.of());

        Planned kitchenHoles = lines.stream().filter(p -> kitchen.id().equals(p.room())
                && p.candidates().get(0).equals("Отвір для підрозетника в бетоні")).findFirst().orElseThrow();
        assertThat(kitchenHoles.quantity()).isEqualByComparingTo("7"); // 6 sockets + 1 switch
        assertThat(lines).anyMatch(p -> bath.id().equals(p.room())
                && p.candidates().get(0).equals("Установка та підключення вологозахищеної розетки IP44"));
        List<Planned> asked = lines.stream().filter(p -> p.source() == Source.ASK).toList();
        assertThat(asked).extracting(p -> p.candidates().get(0)).containsExactly(
                "Штроблення під електрокабель 20х20 мм (в бетоні)",
                "Прокладка кабелю перерізом до 2,5 мм² в гофрованій трубі",
                "Збірка та комутація електрощита, за 1 модуль");
        assertThat(asked.get(0).markup()).isTrue();
        assertThat(asked.get(2).markup()).isFalse();
        assertThat(asked).allMatch(p -> p.room() == null);
    }

    @Test
    void electrical_hisCounts_zeroEverywhere_noLinesAtAll() {
        Room kitchen = room("Кухня", "12", "36.2", 2.5);
        Answers none = new Answers(Map.of(), Map.of(), Map.of("electrical.points", List.of(
                new Row(kitchen.id(), null, "SOCKETS", 0), new Row(kitchen.id(), null, "SWITCHES", 0),
                new Row(kitchen.id(), null, "LIGHTS", 0))));

        assertThat(SketchRecipes.plan(List.of(Group.ELECTRICAL), List.of(kitchen), none, List.of())).isEmpty();
    }

    @Test
    void plumbing_onlyTheWetRooms() {
        Room bath = room("Ванна", "4", "18.4", 2.5);
        Room bedroom = room("Спальня", "14", "40", 2.5);

        List<Planned> lines = SketchRecipes.plan(List.of(Group.PLUMBING), List.of(bath, bedroom), TYPICAL, List.of());

        assertThat(lines).allMatch(p -> bath.id().equals(p.room()) && p.unit() == Unit.POINT);
        assertThat(lines).extracting(Planned::quantity).usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("5"), new BigDecimal("4"));
    }

    @Test
    void theHeightIsWrittenIntoTheWallsWithout_inTheirOwnUnit() throws Exception {
        JsonNode wall = JSON.readTree("""
                {"unit":"MM","segments":[{"shape":"rect","mode":"d","values":{"a":3200,"b":0}}],"openings":[]}""");

        JsonNode filled = SketchEstimateService.withHeight(wall, new BigDecimal("2.6"));

        assertThat(filled.get("segments").get(0).get("values").get("b").asDouble()).isEqualTo(2600.0);
        assertThat(SketchEstimateService.withHeight(filled, new BigDecimal("3"))).isNull(); // already has one
    }

    @Test
    void painting_wallsUnderTileAreNotPainted_aLowerTileLineLeavesTheRest() {
        Room bath = room("Ванна", "4", "18.4", 2.5);
        List<Group> both = List.of(Group.TILING, Group.PAINTING);

        // Tiled to the ceiling (the typical answer): no wall painting, only the ceiling.
        List<Planned> full = SketchRecipes.plan(both, List.of(bath), TYPICAL, List.of("Укладання плитки 300х600"))
                .stream().filter(p -> p.group() == Group.PAINTING && p.order() == 5).toList();
        assertThat(full).hasSize(1);
        assertThat(full.get(0).refs()).containsExactlyElementsOf(bath.ceilings());

        // Tile to 1,5 m: the walls above it are painted — 18,4 − 14 × 1,5 = 0 here, so a taller room.
        Room tall = new Room(UUID.randomUUID(), "Ванна", Kind.BATH, List.of(UUID.randomUUID()), new BigDecimal("4"),
                List.of(), BigDecimal.ZERO, List.of(new SketchRecipes.Wall(UUID.randomUUID(), new BigDecimal("24"), 8.0,
                3.0, "MM", List.of())), null, null);
        Answers low = new Answers(Map.of(), Map.of("tiling.height", new BigDecimal("1.5")), Map.of());
        Planned paint = SketchRecipes.plan(both, List.of(tall), low, List.of("Укладання плитки 300х600")).stream()
                .filter(p -> p.group() == Group.PAINTING && p.order() == 5).findFirst().orElseThrow();
        assertThat(paint.source()).isEqualTo(Source.COUNT);
        assertThat(paint.quantity()).isEqualByComparingTo("12.00"); // 24 − 8 × 1,5
    }

    @Test
    void tileCannotRunAboveTheWall_aHeightOverTheRoomIsTheWholeWall() {
        Room bath = room("Ванна", "4", "18.4", 2.5);
        assertThat(SketchRecipes.tiledWalls(bath, new BigDecimal("2.7")).whole()).isTrue();
    }

    @Test
    void theSameRowTwiceInARoom_isOneLine_protectionIsGeneralWork() {
        UUID w = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        List<SketchEstimateService.Resolved> joined = SketchEstimateService.joinSameRow(List.of(
                new SketchEstimateService.Resolved(null, "Шпаклювання фінішне (2–4 рази)", "Малярні роботи", Unit.M2,
                        new BigDecimal("34.5"), new BigDecimal("240"), List.of(w), "Кухня", false),
                new SketchEstimateService.Resolved(null, "Шпаклювання фінішне (2–4 рази)", "Малярні роботи", Unit.M2,
                        new BigDecimal("12"), new BigDecimal("240"), List.of(c), "Кухня", false),
                new SketchEstimateService.Resolved(null, "Шпаклювання фінішне (2–4 рази)", "Малярні роботи", Unit.M2,
                        new BigDecimal("14"), new BigDecimal("240"), List.of(UUID.randomUUID()), "Спальня", false)));

        assertThat(joined).hasSize(2);
        assertThat(joined.get(0).refs()).containsExactly(w, c);
        assertThat(joined.get(0).quantity()).isEqualByComparingTo("46.5");

        Room kitchen = room("Кухня", "12", "36.2", 2.7);
        Planned protect = SketchRecipes.plan(List.of(Group.TILING), List.of(kitchen), TYPICAL, List.of("Укладання плитки 300х600"))
                .stream().filter(p -> p.order() == SketchRecipes.FIRST).findFirst().orElseThrow();
        assertThat(SketchEstimateService.category(protect)).isEqualTo("Загальні роботи");
    }

    // ---- helpers --------------------------------------------------------------------------------------------------

    private static Room room(String name, String floor, String walls, double height) {
        return new Room(UUID.randomUUID(), name, SketchRecipes.kindOf(name), List.of(UUID.randomUUID()),
                new BigDecimal(floor), List.of(UUID.randomUUID()), new BigDecimal(floor),
                List.of(new SketchRecipes.Wall(UUID.randomUUID(), new BigDecimal(walls), 14.0, height, "MM", List.of())),
                null, null);
    }

    private static MeasurementsResponse.Item item(UUID id, String name, MeasurementType type, String result, String payload) {
        return new MeasurementsResponse.Item(id, name, type, type.unit(), new BigDecimal(result), JSON.readTree(payload), 0);
    }

    private static Planned byName(List<Planned> lines, String name) {
        return lines.stream().filter(p -> p.candidates().get(0).equals(name)).findFirst().orElseThrow();
    }

    private static int indexOf(List<Planned> lines, String name) {
        for (int i = 0; i < lines.size(); i++) if (lines.get(i).candidates().get(0).equals(name)) return i;
        return -1;
    }
}
