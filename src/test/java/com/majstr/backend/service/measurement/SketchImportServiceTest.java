package com.majstr.backend.service.measurement;

import com.majstr.backend.dto.MeasurementItemRequest;
import com.majstr.backend.dto.MeasurementsResponse;
import com.majstr.backend.dto.SketchCommitRequest;
import com.majstr.backend.dto.SketchParseResponse;
import com.majstr.backend.entity.MeasurementType;
import com.majstr.backend.entity.Plan;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.CatalogImportException;
import com.majstr.backend.feature.Feature;
import com.majstr.backend.feature.FeatureGuard;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.ProjectService;
import com.majstr.backend.config.AiFlowsProperties;
import com.majstr.backend.config.AnthropicProperties;
import com.majstr.backend.config.OpenAiProperties;
import com.majstr.backend.service.ai.AiExtractors;
import com.majstr.backend.service.ai.AiInput;
import com.majstr.backend.service.ai.JsonExtractor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

/**
 * Sketch import: the LLM JSON → review mapping (shapes, unit conversion, unreadable → blank +
 * low confidence) and the server-recompute on commit. The Anthropic round-trip is mocked; the
 * geometry (MeasurementCalc/Shapes) runs for real so the pinned areas are genuine.
 */
@ExtendWith(MockitoExtension.class)
class SketchImportServiceTest {

    @Mock private FeatureGuard featureGuard;
    @Mock private UserRepository userRepository;
    @Mock private ProjectService projectService;
    // The flows call requestReply (a default method, per-call accounting) — it must reach the stubbed requestJson.
    @Mock(answer = org.mockito.Answers.CALLS_REAL_METHODS) private JsonExtractor extractor;
    @Mock private MeasurementService measurementService;

    private final JsonMapper mapper = JsonMapper.builder().build();
    private SketchImportService service;


    /** Every flow answered by one stub — these tests are about the service, not the routing. */
    private static AiExtractors allFlows(JsonExtractor extractor) {
        return new AiExtractors(new AiFlowsProperties(null, null, null),
                new AnthropicProperties("", "m", 1), new OpenAiProperties("", "m", 1, null), extractor, new com.majstr.backend.service.ai.AiFlowBudget(1000));
    }

    private final UUID ownerId = UUID.randomUUID();
    private final UUID objectId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new SketchImportService(featureGuard, userRepository, projectService,
                allFlows(extractor), measurementService, new MeasurementCalc(mapper), mapper);
        given(userRepository.findById(ownerId))
                .willReturn(Optional.of(User.builder().id(ownerId).plan(Plan.PRO).build()));
    }

    private static SketchImportService.Upload sheet(String filename) {
        return new SketchImportService.Upload(filename, "image/jpeg", new byte[]{1, 2, 3});
    }

    private SketchParseResponse parseWith(String json) {
        given(extractor.requestJson(anyList(), any(), any())).willReturn(json);
        return service.parse(ownerId, objectId, List.of(sheet("sketch.jpg")));
    }

    @Test
    void mapsARectangularCeilingInCentimetres() {
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[{"name":"Спальня","confidence":"high","items":[
                  {"type":"SURFACE","name":"Стеля","unit":"M2","confidence":"high","note":"",
                   "planes":[{"shape":"rect","mode":"","values":{"a":300,"b":250,"c":0,"d":0,"h":0}}],
                   "openings":[],
                   "partition":{"H":0,"W":0,"D":0,"faces":{"left":false,"right":false,"end":false,"top":false}},
                   "linear":{"H":0,"W":0,"sides":{"left":false,"right":false,"top":false,"bottom":false},"qty":1}}
                ]}],"unitGuess":"см","warnings":["масштаб не вказано"]}""");

        assertThat(resp.unitGuess()).isEqualTo("CM");
        assertThat(resp.warnings()).containsExactly("масштаб не вказано");
        assertThat(resp.rooms()).hasSize(1);
        SketchParseResponse.Room room = resp.rooms().get(0);
        assertThat(room.name()).isEqualTo("Спальня");
        assertThat(room.items()).hasSize(1);

        SketchParseResponse.Item item = room.items().get(0);
        assertThat(item.type()).isEqualTo(MeasurementType.SURFACE);
        assertThat(item.unit()).isEqualTo(Unit.M2);
        assertThat(item.confidence()).isEqualTo("high");
        assertThat(item.result()).isEqualByComparingTo("7.500"); // 300×250 cm = 7.5 m²

        Map<String, Object> payload = mapper.convertValue(item.payload(), Map.class);
        assertThat(payload.get("unit")).isEqualTo("CM");
        List<?> segments = (List<?>) payload.get("segments");
        Map<?, ?> seg = (Map<?, ?>) segments.get(0);
        assertThat(seg.get("shape")).isEqualTo("rect");
        // Unreadable (0) letters are omitted → the review field renders blank.
        // Bound the wildcard: containsOnlyKeys(K...) can't take Strings against a capture-of-?.
        @SuppressWarnings("unchecked")
        Map<String, Object> values = (Map<String, Object>) seg.get("values");
        assertThat(values).containsOnlyKeys("a", "b");
    }

    @Test
    void anLShapedFloorKeepsItsShapeInsteadOfBecomingTheGabaritsRectangle() {
        // The master's «Вітальня»: 9,50 × 6,00 overall with a 0,90 × 2,80 corner stepped in.
        // Read as a rect of the gabarits it was 57 m² — the corner's 2,52 m² billed as floor.
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[{"name":"Вітальня","confidence":"high","items":[
                  {"type":"SURFACE","name":"Підлога","unit":"M2","confidence":"high","note":"",
                   "planes":[{"shape":"lshape","mode":"","values":{"A":9.5,"B":6,"a":0.9,"b":2.8,"c":0,"d":0,"h":0}}],
                   "openings":[]}
                ]}],"unitGuess":"м","warnings":[]}""");

        SketchParseResponse.Item item = resp.rooms().get(0).items().get(0);
        assertThat(item.result()).isEqualByComparingTo("54.480"); // 9,5×6 − 0,9×2,8
        assertThat(item.confidence()).isEqualTo("high");
        Map<?, ?> seg = (Map<?, ?>) ((List<?>) mapper.convertValue(item.payload(), Map.class)
                .get("segments")).get(0);
        assertThat(seg.get("shape")).isEqualTo("lshape");
        @SuppressWarnings("unchecked")
        Map<String, Object> values = (Map<String, Object>) seg.get("values");
        // Capital gabarits and the lowercase step both survive — the editor's four L fields.
        assertThat(values).containsOnlyKeys("A", "B", "a", "b");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theModelIsOfferedTheLShapeInBothThePromptAndTheSchema() {
        // Without it the model had no way to say «Г-подібна» and drew the gabarits rectangle.
        parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[],"unitGuess":"м","warnings":[]}""");
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map<String, Object>> schema = ArgumentCaptor.forClass(Map.class);
        verify(extractor, org.mockito.Mockito.atLeastOnce()).requestJson(anyList(), prompt.capture(), schema.capture());

        // The model READS (an outline walk, a height, openings per side); the system builds the figure.
        assertThat(prompt.getValue()).contains("\"lshape\"").contains("YOU READ, THE SYSTEM BUILDS").contains("outline");
        String schemaText = mapper.writeValueAsString(schema.getValue());
        assertThat(schemaText).contains("\"A\"").contains("\"B\"").contains("\"outline\"").contains("\"dir\"")
                .contains("\"height\"");
    }

    // ---- the room built by the system from the outline the model read ------------------------

    private static String room(String name, double height, String outline) {
        return """
                {"name":"%s","confidence":"high","note":"","height":%s,"outline":[%s],"items":[]}"""
                .formatted(name, height, outline);
    }

    private static String side(String dir, double len) {
        return "{\"dir\":\"" + dir + "\",\"len\":" + len + ",\"openings\":[]}";
    }

    @Test
    void fourSidesAreARectangle_andTheRoomGetsFloorCeilingAWallPerSideAndItsPerimeter() {
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[%s],"unitGuess":"м","warnings":[]}"""
                .formatted(room("Спальня", 2.7, String.join(",", side("R", 5.01), side("D", 2.95),
                        "{\"dir\":\"L\",\"len\":5.01,\"openings\":[{\"w\":1.5,\"h\":1.4}]}", side("U", 2.95)))));

        List<SketchParseResponse.Item> items = resp.rooms().get(0).items();
        assertThat(items).extracting(SketchParseResponse.Item::name)
                .containsExactly("Підлога", "Стеля", "Стіна 1", "Стіна 2", "Стіна 3", "Стіна 4", "Периметр");
        assertThat(items.get(0).payload().toString()).contains("\"shape\":\"rect\"");
        assertThat(items.get(0).result()).isEqualByComparingTo("14.780");        // 5,01 × 2,95
        assertThat(items.get(2).result()).isEqualByComparingTo("13.527");        // 5,01 × 2,7
        assertThat(items.get(4).result()).isEqualByComparingTo("11.427");        // 5,01 × 2,7 − 1,5 × 1,4
        assertThat(items.get(6).result()).isEqualByComparingTo("15.920");        // 2 × (5,01 + 2,95)
        assertThat(items.get(6).unit()).isEqualTo(Unit.LINEAR_METER);
    }

    @Test
    void sixSidesWithOneCornerSteppedInAreAnL_moreSidesAContour_theSameWayEveryTime() {
        // The owner's middle-right room and the bottom room of the lesson sketch, by kind.
        String l = room("Кімната", 2.7, String.join(",", side("R", 5), side("D", 2.97), side("L", 4.37),
                side("U", 1.24), side("L", 0.63), side("U", 1.73)));
        // A bump on one side: eight sides — no rectangle, no single L — a contour.
        String niches = room("Вітальня", 2.7, String.join(",", side("R", 4), side("D", 2), side("L", 1),
                side("D", 1), side("L", 1), side("U", 1), side("L", 2), side("U", 2)));
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[%s,%s],"unitGuess":"м","warnings":[]}""".formatted(l, niches));

        SketchParseResponse.Item lFloor = resp.rooms().get(0).items().get(0);
        assertThat(lFloor.payload().toString()).contains("\"shape\":\"lshape\"");
        assertThat(lFloor.result()).isEqualByComparingTo("14.069"); // 5 × 2,97 − 0,63 × 1,73
        assertThat(resp.rooms().get(0).items()).filteredOn(i -> i.name().startsWith("Стіна")).hasSize(6);

        SketchParseResponse.Item contour = resp.rooms().get(1).items().get(0);
        assertThat(contour.payload().toString()).contains("\"shape\":\"poly\"").contains("\"mode\":\"RDLDLULU\"");
        assertThat(contour.result()).isEqualByComparingTo("9.000"); // 4 × 2 + the 1 × 1 bump
        assertThat(resp.rooms().get(1).items()).filteredOn(i -> i.name().startsWith("Стіна")).hasSize(8);
    }

    @Test
    void noHeightOnTheSheet_theWallsStillCome_withTheirLength_flaggedForTheHeight() {
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[%s],"unitGuess":"м","warnings":[]}"""
                .formatted(room("Кухня", 0, String.join(",", side("R", 4.2), side("D", 3.6), side("L", 4.2), side("U", 3.6)))));

        SketchParseResponse.Item wall = resp.rooms().get(0).items().get(2);
        assertThat(wall.name()).isEqualTo("Стіна 1");
        assertThat(wall.result()).isNull();
        assertThat(wall.confidence()).isEqualTo("low");
        assertThat(wall.note()).isEqualTo("висоту не вказано");
        assertThat(wall.payload().toString()).contains("\"a\":4.2").doesNotContain("\"b\"");
        assertThat(resp.rooms().get(0).items().get(0).result()).isEqualByComparingTo("15.120");
    }

    @Test
    void theLessonSketchAsSonnetReadIt_everyRoomGetsItsFigure() {
        // The model's real answer on Lesson2/…/1_Ескіз_замірника (2026-11-30), sides only.
        String top = room("", 0, String.join(",", side("R", 4.85), side("D", 2.95), side("L", 5.01),
                side("U", 0), side("R", 0), side("U", 1.95)));
        String middle = room("", 0, String.join(",", side("R", 4.38), side("D", 2.97), side("L", 5.0),
                side("U", 1.24), side("R", 0.63), side("U", 1.73)));
        String left = room("", 0, String.join(",", side("R", 1.01), side("D", 4.07), side("L", 2.25),
                side("U", 1.76), side("R", 1.23), side("U", 2.32)));
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[%s,%s,%s],"unitGuess":"м","warnings":[]}""".formatted(top, middle, left));

        // Top: two sides unread — each the only unknown on its axis, so the walk gives them:
        // R 4,85 + ? = L 5,01 → 0,16; D 2,95 = ? + 1,95 → 1,00. An L, flagged for a check.
        SketchParseResponse.Item topFloor = resp.rooms().get(0).items().get(0);
        assertThat(topFloor.payload().toString()).contains("\"shape\":\"lshape\"");
        assertThat(topFloor.result()).isNotNull();
        assertThat(topFloor.confidence()).isEqualTo("low");
        assertThat(topFloor.note()).contains("сторону 4 і 5 пораховано");
        assertThat(resp.rooms().get(0).items()).filteredOn(i -> i.name().equals("Периметр")).hasSize(1);

        // Middle and left: 5,01 against 5,00 is a tape, not a different room — both are Ls.
        assertThat(resp.rooms().get(1).items().get(0).payload().toString()).contains("\"shape\":\"lshape\"");
        assertThat(resp.rooms().get(2).items().get(0).payload().toString()).contains("\"shape\":\"lshape\"");
    }

    @Test
    void twoUnknownsOnOneAxisAreNotGuessed() {
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[%s],"unitGuess":"м","warnings":[]}"""
                .formatted(room("Хол", 2.7, String.join(",", side("R", 0), side("D", 2), side("L", 0), side("U", 2)))));

        SketchParseResponse.Item floor = resp.rooms().get(0).items().get(0);
        assertThat(floor.result()).isNull();
        assertThat(resp.rooms().get(0).items()).noneMatch(i -> i.name().equals("Периметр"));
    }

    // ---- a broken read gets one more ----------------------------------------------------------

    @Test
    void anEmptyRoomIsReadAgain_andTheBetterReadIsShown() {
        String empty = """
                {"sheetKind":"HAND_DRAWN","rooms":[{"name":"","confidence":"low","note":"","height":0,"outline":[],"items":[]}],
                 "unitGuess":"м","warnings":[]}""";
        String good = """
                {"sheetKind":"HAND_DRAWN","rooms":[%s],"unitGuess":"м","warnings":[]}"""
                .formatted(room("Кухня", 2.7, String.join(",", side("R", 4.2), side("D", 3.6), side("L", 4.2), side("U", 3.6))));
        given(extractor.requestJson(anyList(), any(), any())).willReturn(empty, good);

        SketchParseResponse resp = service.parse(ownerId, objectId, List.of(sheet("sketch.jpg")));

        assertThat(resp.rooms()).singleElement().extracting(SketchParseResponse.Room::name).isEqualTo("Кухня");
        verify(extractor, org.mockito.Mockito.times(2)).requestJson(anyList(), any(), any());
    }

    @Test
    void aGoodReadIsNotReadTwice_andAWorseSecondReadIsNotShown() {
        String good = """
                {"sheetKind":"HAND_DRAWN","rooms":[%s],"unitGuess":"м","warnings":[]}"""
                .formatted(room("Кухня", 2.7, String.join(",", side("R", 4.2), side("D", 3.6), side("L", 4.2), side("U", 3.6))));
        given(extractor.requestJson(anyList(), any(), any())).willReturn(good);
        service.parse(ownerId, objectId, List.of(sheet("sketch.jpg")));
        verify(extractor, org.mockito.Mockito.times(1)).requestJson(anyList(), any(), any());

        // A walk that does not close is the sheet's figures, not a failed read: shown, not read again.
        String open = """
                {"sheetKind":"HAND_DRAWN","rooms":[%s,%s],"unitGuess":"м","warnings":[]}"""
                .formatted(room("Кухня", 2.7, String.join(",", side("R", 4.2), side("D", 3.6), side("L", 4.2), side("U", 3.6))),
                        room("Хол", 2.7, String.join(",", side("R", 3), side("D", 2), side("L", 2), side("U", 2))));
        org.mockito.Mockito.reset(extractor);
        given(extractor.requestJson(anyList(), any(), any())).willReturn(open);
        SketchParseResponse resp = service.parse(ownerId, objectId, List.of(sheet("sketch.jpg")));
        assertThat(resp.rooms()).hasSize(2);
        verify(extractor, org.mockito.Mockito.times(1)).requestJson(anyList(), any(), any());

        // An empty room is read again; a second read with fewer complete rooms loses to the first.
        String oneEmpty = """
                {"sheetKind":"HAND_DRAWN","rooms":[%s,{"name":"","confidence":"low","note":"","height":0,"outline":[],"items":[]}],
                 "unitGuess":"м","warnings":[]}"""
                .formatted(room("Кухня", 2.7, String.join(",", side("R", 4.2), side("D", 3.6), side("L", 4.2), side("U", 3.6))));
        String worse = """
                {"sheetKind":"HAND_DRAWN","rooms":[],"unitGuess":"м","warnings":[]}""";
        org.mockito.Mockito.reset(extractor);
        given(extractor.requestJson(anyList(), any(), any())).willReturn(oneEmpty, worse);
        resp = service.parse(ownerId, objectId, List.of(sheet("sketch.jpg")));
        assertThat(resp.rooms()).hasSize(2);
        verify(extractor, org.mockito.Mockito.times(2)).requestJson(anyList(), any(), any());
    }

    @Test
    void aWallTheModelAddsAnywayForAnOutlinedRoomIsNotCountedTwice() {
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[{"name":"Кухня","confidence":"high","note":"","height":2.7,
                  "outline":[%s],
                  "items":[{"type":"SURFACE","name":"Стіни","unit":"M2","confidence":"high","note":"",
                    "planes":[{"shape":"rect","mode":"","values":{"a":15.6,"b":2.7},"sides":[]}],"openings":[]},
                   {"type":"PARTITION","name":"Перегородка","unit":"M2","confidence":"high","note":"","planes":[],"openings":[],
                    "partition":{"H":2.7,"W":3,"D":0.1,"faces":{"left":true,"right":true,"end":false,"top":false}}}]}],
                 "unitGuess":"м","warnings":[]}"""
                .formatted(String.join(",", side("R", 4.2), side("D", 3.6), side("L", 4.2), side("U", 3.6))));

        assertThat(resp.rooms().get(0).items()).extracting(SketchParseResponse.Item::name)
                .containsExactly("Підлога", "Стеля", "Стіна 1", "Стіна 2", "Стіна 3", "Стіна 4", "Периметр", "Перегородка");
    }

    @Test
    void aSixSideWalkWithOneCornerSteppedInIsNamedAnLByTheSystem() {
        // R4 D2 L1 D1 L3 U3 is a 4 × 3 with a 1 × 1 corner cut: whatever the model calls it, the server
        // names it «Г-подібна» (owner, 2026-11-30: the same kind of room came back as L once, contour once).
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[{"name":"Вітальня","confidence":"high","items":[
                  {"type":"SURFACE","name":"Підлога","unit":"M2","confidence":"high","note":"",
                   "planes":[{"shape":"poly","mode":"","values":{"A":0,"B":0,"a":0,"b":0,"c":0,"d":0,"h":0},
                     "sides":[{"dir":"R","len":4},{"dir":"D","len":2},{"dir":"L","len":1},
                              {"dir":"D","len":1},{"dir":"L","len":3},{"dir":"U","len":3}]}],
                   "openings":[]}
                ]}],"unitGuess":"м","warnings":[]}""");

        SketchParseResponse.Item item = resp.rooms().get(0).items().get(0);
        assertThat(item.result()).isEqualByComparingTo("11.000");
        assertThat(item.payload().toString()).contains("\"shape\":\"lshape\"")
                .contains("\"A\":4.0").contains("\"B\":3.0").contains("\"a\":1.0").contains("\"b\":1.0");
    }

    @Test
    void aContourWithAnUnknownTurnIsDropped_andAnUnreadSideFlagsTheElement() {
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[{"name":"Хол","confidence":"high","items":[
                  {"type":"SURFACE","name":"Підлога","unit":"M2","confidence":"high","note":"",
                   "planes":[{"shape":"poly","mode":"","values":{},
                     "sides":[{"dir":"R","len":4},{"dir":"D","len":0},{"dir":"L","len":4},{"dir":"U","len":3}]}],
                   "openings":[]},
                  {"type":"SURFACE","name":"Стеля","unit":"M2","confidence":"high","note":"",
                   "planes":[{"shape":"poly","mode":"","values":{},
                     "sides":[{"dir":"R","len":4},{"dir":"NE","len":3},{"dir":"L","len":4},{"dir":"U","len":3}]}],
                   "openings":[]}
                ]}],"unitGuess":"м","warnings":[]}""");

        List<SketchParseResponse.Item> items = resp.rooms().get(0).items();
        // An unread side: the contour stays (a blank field to fill), the element is flagged.
        assertThat(items.get(0).result()).isNull();
        assertThat(items.get(0).confidence()).isEqualTo("low");
        assertThat(items.get(0).payload().toString()).contains("\"mode\":\"RDLU\"").doesNotContain("\"s2\"");
        // A turn that is not R/D/L/U is not this room: no plane, nothing computed.
        assertThat(items.get(1).result()).isNull();
    }

    @Test
    void aGroupedWallsElementBecomesOneElementPerWallSoAnEstimateLineCanPickTwoOfThem() {
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[{"name":"Кухня","confidence":"high","items":[
                  {"type":"SURFACE","name":"Стіни","unit":"M2","confidence":"high","note":"",
                   "planes":[{"shape":"rect","mode":"","values":{"a":300,"b":250}},
                             {"shape":"rect","mode":"","values":{"a":400,"b":250}},
                             {"shape":"rect","mode":"","values":{"a":300,"b":250}}],
                   "openings":[{"w":100,"h":150}]}
                ]}],"unitGuess":"см","warnings":[]}""");

        List<SketchParseResponse.Item> items = resp.rooms().get(0).items();
        assertThat(items).extracting(SketchParseResponse.Item::name)
                .containsExactly("Стіна 1", "Стіна 2", "Стіна 3");
        // The group's window rides on the first wall: 3×2.5 − 1×1.5.
        assertThat(items.get(0).result()).isEqualByComparingTo("6.000");
        assertThat(items.get(1).result()).isEqualByComparingTo("10.000");
        assertThat(items.get(2).result()).isEqualByComparingTo("7.500");
    }

    @Test
    void oneWallMadeOfTwoFiguresStaysOneElement() {
        // A gable: a rectangle under a triangle is ONE wall — only the plural «Стіни» splits.
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[{"name":"Мансарда","confidence":"high","items":[
                  {"type":"SURFACE","name":"Стіна торцева","unit":"M2","confidence":"high","note":"",
                   "planes":[{"shape":"rect","mode":"","values":{"a":400,"b":100}},
                             {"shape":"tri","mode":"bh","values":{"b":400,"h":200}}],
                   "openings":[]}
                ]}],"unitGuess":"см","warnings":[]}""");

        List<SketchParseResponse.Item> items = resp.rooms().get(0).items();
        assertThat(items).extracting(SketchParseResponse.Item::name).containsExactly("Стіна торцева");
        assertThat(items.get(0).result()).isEqualByComparingTo("8.000");
    }

    @Test
    void unreadableSizeLeavesResultNullAndForcesLowConfidence() {
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[{"name":"","confidence":"high","items":[
                  {"type":"SURFACE","name":"Стеля","unit":"M2","confidence":"high","note":"розмір нерозбірливий",
                   "planes":[{"shape":"rect","mode":"","values":{"a":300,"b":0,"c":0,"d":0,"h":0}}],
                   "openings":[],
                   "partition":{"H":0,"W":0,"D":0,"faces":{"left":false,"right":false,"end":false,"top":false}},
                   "linear":{"H":0,"W":0,"sides":{"left":false,"right":false,"top":false,"bottom":false},"qty":1}}
                ]}],"unitGuess":"см","warnings":[]}""");

        SketchParseResponse.Room room = resp.rooms().get(0);
        assertThat(room.name()).isEqualTo("Кімната 1"); // blank name → system-named
        SketchParseResponse.Item item = room.items().get(0);
        assertThat(item.result()).isNull();          // b unreadable → invalid → no area
        assertThat(item.confidence()).isEqualTo("low"); // forced low so the master checks it
        assertThat(item.note()).isEqualTo("розмір нерозбірливий");
    }

    @Test
    void dropsAnUnknownShapeAndConvertsPartitionToMetres() {
        // A partition read in centimetres: 250×120×30 cm, default faces (2 sides + end).
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[{"name":"Санвузол","confidence":"medium","items":[
                  {"type":"PARTITION","name":"Перегородка","unit":"M2","confidence":"medium","note":"",
                   "planes":[],"openings":[],
                   "partition":{"H":250,"W":120,"D":30,"faces":{"left":true,"right":true,"end":true,"top":false}},
                   "linear":{"H":0,"W":0,"sides":{"left":false,"right":false,"top":false,"bottom":false},"qty":1}}
                ]}],"unitGuess":"см","warnings":[]}""");

        SketchParseResponse.Item item = resp.rooms().get(0).items().get(0);
        assertThat(item.type()).isEqualTo(MeasurementType.PARTITION);
        // HW·2 + HD = 2.5·1.2·2 + 2.5·0.3 = 6.75 (dimensions converted cm → m)
        assertThat(item.result()).isEqualByComparingTo("6.750");
    }

    @Test
    void surfaceWithOnlyUnknownShapesHasNoResult() {
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[{"name":"Кухня","confidence":"low","items":[
                  {"type":"SURFACE","name":"Стеля","unit":"M2","confidence":"high","note":"",
                   "planes":[{"shape":"hexagon","mode":"","values":{"a":300,"b":250,"c":0,"d":0,"h":0}}],
                   "openings":[],
                   "partition":{"H":0,"W":0,"D":0,"faces":{"left":false,"right":false,"end":false,"top":false}},
                   "linear":{"H":0,"W":0,"sides":{"left":false,"right":false,"top":false,"bottom":false},"qty":1}}
                ]}],"unitGuess":"м","warnings":[]}""");

        SketchParseResponse.Item item = resp.rooms().get(0).items().get(0);
        JsonNode payload = item.payload();
        assertThat(payload.get("segments").size()).isZero(); // hexagon dropped
        assertThat(item.result()).isNull();
        assertThat(item.confidence()).isEqualTo("low");
    }

    @Test
    void parseIsGatedBySketchImportFeature() {
        parseWith("""
                {"sheetKind":"HAND_DRAWN","rooms":[],"unitGuess":"м","warnings":[]}""");
        verify(featureGuard).requireFeature(any(User.class), eq(Feature.SKETCH_IMPORT));
        verify(projectService).loadOwned(objectId, ownerId);
    }

    @Test
    void aPrintedPlanIsNamedRatherThanRead() {
        // The recogniser names a printed plan and stops — no rooms — because the import conveyor is
        // what reconciles printed areas against gabarits and guarantees each room its walls.
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"PRINTED_PLAN","rooms":[],"unitGuess":"м",
                 "warnings":["технічний паспорт, читаю через імпорт проєкту"]}""");

        assertThat(resp.sheetKind()).isEqualTo("PRINTED_PLAN");
        assertThat(resp.rooms()).isEmpty();
    }

    // ---- a технічний паспорт is read, and held to its printed areas ---------------------------

    private static String passportRoom(String name, String number, double height, double printedArea,
                                       double across, double down) {
        return """
                {"name":"%s","number":"%s","confidence":"high","note":"","height":%s,"printedArea":%s,
                 "outline":[%s],"items":[]}"""
                .formatted(name, number, height, printedArea,
                        String.join(",", side("R", across), side("D", down), side("L", across), side("U", down)));
    }

    @Test
    void theLessonPassport_everyRoomBuiltFromItsTwoSizes_andEachFloorMatchesTheExplication() {
        // Lesson2/…/4_Техпаспорт_БТІ_план + 4а_експлікація: four rectangles, heights only in 1 and 4.
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"PASSPORT","rooms":[%s,%s,%s,%s],"unitGuess":"мм","warnings":[]}"""
                .formatted(passportRoom("Тамбур", "1", 2.57, 14.8, 2.26, 6.56),
                        // Opus listed them 1, 3, 2, 4 on one of its reads: the review follows the numbers.
                        passportRoom("Кімната", "3", 0, 11.3, 4.40, 2.56),
                        passportRoom("Коридор", "2", 0, 13.3, 3.20, 4.15),
                        passportRoom("Кухня", "4", 2.50, 9.6, 2.32, 4.13)));

        assertThat(resp.sheetKind()).isEqualTo("PASSPORT");
        assertThat(resp.unitGuess()).isEqualTo("M"); // a passport is in metres, whatever the model guessed
        assertThat(resp.rooms()).extracting(SketchParseResponse.Room::name)
                .containsExactly("1 Тамбур", "2 Коридор", "3 Кімната", "4 Кухня");
        assertThat(resp.rooms()).extracting(r -> r.items().get(0).result().toPlainString())
                .containsExactly("14.826", "13.280", "11.264", "9.582");
        assertThat(resp.rooms()).allSatisfy(r -> {
            assertThat(r.confidence()).isEqualTo("high");
            assertThat(r.items().get(0).note()).startsWith("збігається з техпаспортом");
        });
        // Room 1 has its height: walls computed. Room 2 has none: walls wait for a tape.
        assertThat(resp.rooms().get(0).items().get(2).result()).isEqualByComparingTo("5.808"); // 2,26 × 2,57
        assertThat(resp.rooms().get(1).items().get(2).result()).isNull();
        verify(extractor, org.mockito.Mockito.times(1)).requestJson(anyList(), any(), any());

        // A height in millimetres («H=2850») is metres; the name is the system's, the same every read.
        assertThat(SketchImportService.passportHeight(2850)).isEqualTo(2.85);
        assertThat(SketchImportService.passportHeight("2,57")).isEqualTo(2.57);
        assertThat(SketchImportService.passportHeight(0)).isEqualTo(0.0);

        assertThat(SketchImportService.roomName("Кухня", "4", 1)).isEqualTo("4 Кухня");
        assertThat(SketchImportService.roomName("4 Кухня", "4", 1)).isEqualTo("4 Кухня");
        assertThat(SketchImportService.roomName(null, "1а", 1)).isEqualTo("Приміщення 1а");
        assertThat(SketchImportService.roomName(null, null, 3)).isEqualTo("Кімната 3");
        assertThat(SketchImportService.roomName("Спальня", null, 1)).isEqualTo("Спальня");
        assertThat(java.util.stream.Stream.of("III", "10", "1а", "2", "1").sorted(
                java.util.Comparator.comparing(SketchImportService::numberKey)).toList())
                .containsExactly("1", "1а", "2", "10", "III");
    }

    @Test
    void aFloorThatMissesThePrintedArea_isFlaggedWithBothFigures() {
        // The August failure: an L-shaped room read as its two gabarits — 7,74 × 1,35 against 12,4.
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"PASSPORT","rooms":[%s],"unitGuess":"м","warnings":[]}"""
                .formatted(passportRoom("", "7", 2.5, 12.4, 7.74, 1.35)));

        SketchParseResponse.Room room = resp.rooms().get(0);
        assertThat(room.name()).isEqualTo("Приміщення 7");
        assertThat(room.confidence()).isEqualTo("low");
        assertThat(room.items().get(0).confidence()).isEqualTo("low");
        assertThat(room.items().get(0).note()).contains("за розмірами 10,45 м²", "у техпаспорті 12,4 м²");
        assertThat(room.items().get(1).note()).contains("у техпаспорті 12,4 м²"); // the ceiling too
        assertThat(room.items().get(2).confidence()).isEqualTo("high");          // the walls are not about area
    }

    @Test
    void aPrintedAreaOverAFloorThatCouldNotBeBuilt_asksForATape_insteadOfFailingTheRead() {
        // Prod 2026-12-08 (JAVA-SPRING-BOOT-17): both widths unread, so «Підлога» came back with no
        // result, and holding it to the printed area threw instead of saying «розміри прочитано не всі».
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"PASSPORT","rooms":[{"name":"Кухня","number":"4","confidence":"high","note":"",
                  "height":2.5,"printedArea":9.6,"outline":[%s],"items":[]}],"unitGuess":"м","warnings":[]}"""
                .formatted(String.join(",", side("R", 0), side("D", 4.13), side("L", 0), side("U", 4.13))));

        SketchParseResponse.Room room = resp.rooms().get(0);
        assertThat(room.confidence()).isEqualTo("low");
        SketchParseResponse.Item floor = room.items().stream()
                .filter(i -> "Підлога".equals(i.name())).findFirst().orElseThrow();
        assertThat(floor.result()).isNull();
        assertThat(floor.note()).contains("розміри прочитано не всі");
    }

    @Test
    void aBalconyAreaIsNeverTrusted_itIsPrintedReduced() {
        SketchParseResponse resp = parseWith("""
                {"sheetKind":"PASSPORT","rooms":[%s],"unitGuess":"м","warnings":[]}"""
                .formatted(passportRoom("Балкон", "5", 0, 1.6, 3.2, 1.6)));

        assertThat(resp.rooms().get(0).confidence()).isEqualTo("low");
        assertThat(resp.rooms().get(0).items().get(0).note()).contains("понижувальним коефіцієнтом");
    }

    @Test
    void anEmptyPassportRoomIsReadAgain_likeASketchs() {
        String empty = """
                {"sheetKind":"PASSPORT","rooms":[{"name":"","number":"1","confidence":"low","note":"","height":0,
                  "printedArea":0,"outline":[],"items":[]}],"unitGuess":"м","warnings":[]}""";
        String good = """
                {"sheetKind":"PASSPORT","rooms":[%s],"unitGuess":"м","warnings":[]}"""
                .formatted(passportRoom("", "1", 2.57, 14.8, 2.26, 6.56));
        given(extractor.requestJson(anyList(), any(), any())).willReturn(empty, good);

        SketchParseResponse resp = service.parse(ownerId, objectId, List.of(sheet("passport.jpg")));

        assertThat(resp.rooms().get(0).items()).isNotEmpty();
        verify(extractor, org.mockito.Mockito.times(2)).requestJson(anyList(), any(), any());
    }

    @Test
    void aMissingSheetKindLeansTowardsTheImportConveyor() {
        // The default leans away from кроки on purpose. A model that omits the field must not
        // quietly get the sketch treatment: reading a printed plan as кроки is the exact failure
        // this field exists to stop, and it is the one that reached production.
        SketchParseResponse resp = parseWith("""
                {"rooms":[],"unitGuess":"м","warnings":[]}""");

        assertThat(resp.sheetKind()).isEqualTo("PRINTED_PLAN");
    }

    @Test
    void everySheetGoesIntoONEcallSoTheModelCanReadThemAgainstEachOther() {
        // A flat arrives as a page per floor plus its schedule. One call per sheet would give the
        // master a separate review each and no way for the model to carry a name from one to the
        // sizes on another, which is the whole reason a set is picked at once.
        given(extractor.requestJson(anyList(), any(), any()))
                .willReturn("""
                        {"sheetKind":"PRINTED_PLAN","rooms":[],"unitGuess":"м","warnings":[]}""");

        service.parse(ownerId, objectId,
                List.of(sheet("floor-1.jpg"), sheet("floor-2.jpg"), sheet("schedule.jpg")));

        ArgumentCaptor<List<AiInput>> content = ArgumentCaptor.forClass(List.class);
        verify(extractor).requestJson(content.capture(), any(), any());
        assertThat(content.getValue().stream().filter(AiInput.Image.class::isInstance)).hasSize(3);
        // Each image announced before it, so the model can tell them apart at all.
        assertThat(content.getValue().stream()
                .filter(AiInput.Text.class::isInstance)
                .map(i -> ((AiInput.Text) i).text()))
                .contains("SHEET 1 OF 3:", "SHEET 2 OF 3:", "SHEET 3 OF 3:");
    }

    @Test
    void aSingleSheetIsSentWithNoSheetLabelling() {
        given(extractor.requestJson(anyList(), any(), any()))
                .willReturn("""
                        {"sheetKind":"PRINTED_PLAN","rooms":[],"unitGuess":"м","warnings":[]}""");

        service.parse(ownerId, objectId, List.of(sheet("plan.jpg")));

        ArgumentCaptor<List<AiInput>> content = ArgumentCaptor.forClass(List.class);
        verify(extractor).requestJson(content.capture(), any(), any());
        assertThat(content.getValue().stream()
                .filter(AiInput.Text.class::isInstance)
                .map(i -> ((AiInput.Text) i).text()))
                .noneMatch(t -> t.startsWith("SHEET"));
    }

    @Test
    void aBatchOverTheSheetCapIsRefusedRatherThanPaidFor() {
        List<SketchImportService.Upload> tooMany =
                java.util.stream.IntStream.rangeClosed(1, 11)
                        .mapToObj(i -> sheet("p" + i + ".jpg"))
                        .toList();

        assertThatThrownBy(() -> service.parse(ownerId, objectId, tooMany))
                .isInstanceOf(CatalogImportException.class)
                .hasMessage("error.import.too-many-pages");
    }

    @Test
    void aNonImageAmongTheSheetsIsRefusedBeforeAnythingIsSent() {
        List<SketchImportService.Upload> mixed = List.of(
                sheet("plan.jpg"),
                new SketchImportService.Upload("notes.txt", "text/plain", new byte[]{1}));

        assertThatThrownBy(() -> service.parse(ownerId, objectId, mixed))
                .isInstanceOf(CatalogImportException.class)
                .hasMessage("error.import.unsupported");
    }

    @Test
    void commitDelegatesToMeasurementServiceAndIsGated() {
        MeasurementsResponse tree = new MeasurementsResponse(List.of(),
                java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO);
        var rooms = List.of(new SketchCommitRequest.Room("Спальня",
                List.of(new MeasurementItemRequest("Стеля", MeasurementType.SURFACE,
                        mapper.readTree("{\"unit\":\"M\",\"segments\":[{\"shape\":\"rect\",\"values\":{\"a\":3,\"b\":2.5}}],\"openings\":[]}"),
                        0))));
        given(measurementService.createFromSketch(eq(objectId), eq(ownerId), any())).willReturn(tree);

        MeasurementsResponse result = service.commit(ownerId, objectId, new SketchCommitRequest(rooms));

        assertThat(result).isSameAs(tree);
        verify(featureGuard).requireFeature(any(User.class), eq(Feature.SKETCH_IMPORT));
        verify(measurementService).createFromSketch(eq(objectId), eq(ownerId), any());
    }
}
