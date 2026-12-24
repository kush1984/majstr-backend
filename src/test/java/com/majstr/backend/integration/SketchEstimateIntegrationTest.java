package com.majstr.backend.integration;

import com.majstr.backend.dto.AssistantSketchPlan;
import com.majstr.backend.dto.AssistantSketchRequest;
import com.majstr.backend.dto.AssistantView;
import com.majstr.backend.dto.EstimateItemResponse;
import com.majstr.backend.dto.EstimateResponse;
import com.majstr.backend.dto.MeasurementItemRequest;
import com.majstr.backend.dto.SketchCommitRequest;
import com.majstr.backend.dto.MeasurementsResponse;
import com.majstr.backend.dto.ProjectRequest;
import com.majstr.backend.dto.AssistantAnswerRequest;
import com.majstr.backend.entity.MeasurementType;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.feature.FeatureNotAvailableException;
import com.majstr.backend.service.AssistantService;
import com.majstr.backend.service.EstimateService;
import com.majstr.backend.service.ProjectService;
import com.majstr.backend.service.SketchEstimateService;
import com.majstr.backend.service.measurement.MeasurementService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * «Скласти кошторис» from the measurements on a real database (iteration-assistant-3): the plan offers his trades
 * ticked and asks the height when walls came without one; one estimate by rooms, his rows at his price, the rest
 * «орієнтовно»; lines tied to the measured elements (the server's sum); the answered height lands in «Заміри»;
 * chases and cable asked, pre-filled «з розмітки»; FREE is refused, a foreign object is not found.
 */
class SketchEstimateIntegrationTest extends IntegrationTestBase {

    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;
    @Autowired ProjectService projects;
    @Autowired EstimateService estimates;
    @Autowired MeasurementService measurements;
    @Autowired SketchEstimateService sketch;
    @Autowired AssistantService assistant;

    @Test
    void plan_hisTradesTicked_heightAskedForWallsWithoutOne_summaryFromTheSketch() {
        UUID master = master("PRO");
        Fixture f = object(master);

        AssistantSketchPlan plan = sketch.plan(master, f.project);

        assertThat(plan.summary().rooms()).isEqualTo(2);
        assertThat(plan.summary().floor()).isEqualByComparingTo("16.0");
        assertThat(plan.summary().doors()).isEqualTo(2);
        assertThat(plan.summary().windows()).isEqualTo(1);
        assertThat(plan.questions().get(0).key()).isEqualTo("height");
        assertThat(plan.trades()).filteredOn(AssistantSketchPlan.Trade::selected)
                .extracting(AssistantSketchPlan.Trade::key).containsExactly("ELECTRICAL", "PAINTING");
        AssistantSketchPlan.Trade painting = plan.trades().stream().filter(t -> t.key().equals("PAINTING")).findFirst()
                .orElseThrow();
        assertThat(painting.questions()).isEqualTo(1);
        assertThat(painting.ownPrices()).isTrue();
        assertThat(plan.trades().stream().filter(t -> t.key().equals("FLOORING")).findFirst().orElseThrow().ownPrices())
                .isFalse();
    }

    @Test
    void build_oneEstimateByRooms_tiedToTheMeasurements_heightWrittenBack_metresAskedFromTheMarkup() {
        UUID master = master("PRO");
        Fixture f = object(master);

        AssistantView v = assistant.startFromSketch(master, new AssistantSketchRequest(f.project,
                List.of("PAINTING", "ELECTRICAL"),
                List.of(new AssistantSketchRequest.Answer("height", null, new BigDecimal("2.5"), null),
                        new AssistantSketchRequest.Answer("painting.ceilings", "NO", null, null)),
                new BigDecimal("23.44")));

        assertThat(v.step()).isEqualTo("PRICE");
        assertThat(v.source()).isEqualTo("SKETCH");
        EstimateResponse estimate = estimates.get(v.estimateId(), master);
        List<EstimateItemResponse> items = estimate.items();

        // The kitchen: his painting row at his price, the walls' sum through the measurement refs.
        EstimateItemResponse paint = item(items, "Кухня", "Фарбування стін/стель (білий)");
        assertThat(paint.unitPrice()).isEqualByComparingTo("120");
        assertThat(paint.quantity()).isEqualByComparingTo("35.2"); // 14 × 2,7 − 0,8 × 2 − 1 × 1
        assertThat(paint.measurementRefs()).containsExactly(f.kitchenWall);
        assertThat(paint.category()).isEqualTo("Малярні роботи");
        // The bathroom's walls had no height: 2,5 m answered → written into «Заміри» → 8 × 2,5 − 0,8 × 2 = 18,4.
        assertThat(item(items, "Ванна", "Фарбування стін/стель (білий)").quantity()).isEqualByComparingTo("18.4");
        MeasurementsResponse tree = measurements.tree(f.project, master);
        assertThat(tree.rooms().stream().flatMap(r -> r.items().stream()).filter(i -> i.id().equals(f.bathWall))
                .findFirst().orElseThrow().result()).isEqualByComparingTo("18.4");
        // Protection first, clean-up last in the room.
        List<EstimateItemResponse> kitchen = items.stream().filter(i -> "Кухня".equals(i.room())).toList();
        assertThat(kitchen.get(0).name()).isEqualTo("Захист підлоги картоном");
        assertThat(kitchen.get(kitchen.size() - 1).name()).isEqualTo("Прибирання приміщення після робіт");
        // A row he lacks is the library's name at the market figure, said «орієнтовно».
        assertThat(item(items, "Кухня", "Шпаклювання фінішне (2–4 рази)").unitPrice()).isPositive();
        assertThat(v.approximate()).contains("Шпаклювання фінішне (2–4 рази)");
        // Electrical points: kitchen 6 sockets + 1 switch, the bathroom's socket waterproof.
        assertThat(item(items, "Кухня", "Монтаж підрозетника").quantity()).isEqualByComparingTo("7");
        assertThat(item(items, "Ванна", "Установка та підключення вологозахищеної розетки IP44").quantity())
                .isEqualByComparingTo("1");
        assertThat(items).noneMatch(i -> i.unitPrice().signum() == 0);

        // Chases and cable: asked, pre-filled with the markup's metres; nothing of ours.
        List<AssistantView.Question> asked = v.questions();
        assertThat(asked).extracting(AssistantView.Question::name).containsExactly(
                "Штроблення під електрокабель 20х20 мм (в цеглі)",
                "Прокладка кабелю перерізом до 2,5 мм² в гофрованій трубі");
        assertThat(asked).allMatch(q -> "MARKUP".equals(q.suggestedVia()) && q.suggested().compareTo(new BigDecimal("23.4")) == 0);

        int before = items.size();
        v = assistant.answer(master, v.id(), new AssistantAnswerRequest(asked.get(0).key(), new BigDecimal("23.4"), false));
        v = assistant.answer(master, v.id(), new AssistantAnswerRequest(v.questions().get(0).key(), null, true));
        assertThat(v.questions()).isEmpty();
        List<EstimateItemResponse> after = estimates.get(v.estimateId(), master).items();
        assertThat(after).hasSize(before + 1);
        EstimateItemResponse chase = after.stream().filter(i -> i.name().startsWith("Штроблення")).findFirst().orElseThrow();
        assertThat(chase.room()).isNull();
        assertThat(chase.quantity()).isEqualByComparingTo("23.4");
        assertThat(chase.category()).isEqualTo("Електрика");

        // The run goes on like a told one.
        assertThat(assistant.toCheck(master, v.id()).step()).isEqualTo("CHECK");
    }

    @Test
    void free_isRefused_aForeignObjectIsNotFound() {
        UUID free = master("FREE");
        Fixture own = object(free);
        assertThatThrownBy(() -> sketch.plan(free, own.project)).isInstanceOf(FeatureNotAvailableException.class);
        assertThatThrownBy(() -> assistant.startFromSketch(free, new AssistantSketchRequest(own.project,
                List.of("PAINTING"), List.of(), null))).isInstanceOf(FeatureNotAvailableException.class);

        UUID pro = master("PRO");
        assertThatThrownBy(() -> sketch.plan(pro, own.project))
                .isInstanceOfAny(ResourceNotFoundException.class, AccessDeniedException.class);
        assertThatThrownBy(() -> assistant.startFromSketch(pro, new AssistantSketchRequest(own.project,
                List.of("PAINTING"), List.of(), null)))
                .isInstanceOfAny(ResourceNotFoundException.class, AccessDeniedException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_session WHERE owner_id = ?", Long.class, pro))
                .isZero();
    }

    // ---- fixture ---------------------------------------------------------------------------------------------------

    // ---- deep review A4: the phone's attempt id; the run, its estimate and its lines in one transaction ------------

    private AssistantSketchRequest attempt(UUID project, UUID id) {
        return new AssistantSketchRequest(project, List.of("PAINTING"),
                List.of(new AssistantSketchRequest.Answer("height", null, new BigDecimal("2.5"), null)), null, id);
    }

    private long count(String sql, UUID project) {
        return jdbc.queryForObject(sql, Long.class, project);
    }

    @Test
    void theSameAttemptTwice_isOneRunAndOneEstimate() {
        UUID master = master("PRO");
        Fixture f = object(master);
        UUID id = UUID.randomUUID();

        AssistantView first = assistant.startFromSketch(master, attempt(f.project, id));
        AssistantView again = assistant.startFromSketch(master, attempt(f.project, id));

        assertThat(first.id()).isEqualTo(id);
        assertThat(again.id()).isEqualTo(id);
        assertThat(again.estimateId()).isEqualTo(first.estimateId());
        assertThat(count("SELECT count(*) FROM assistant_session WHERE project_id = ?", f.project)).isOne();
        assertThat(count("SELECT count(*) FROM estimates WHERE project_id = ?", f.project)).isOne();
        // someone else's id is not his
        UUID other = master("PRO");
        Fixture theirs = object(other);
        assertThatThrownBy(() -> assistant.startFromSketch(other, attempt(theirs.project, id)))
                .isInstanceOf(com.majstr.backend.exception.ResourceNotFoundException.class);
    }

    @Test
    void twoCopiesOfOneAttemptAtOnce_areOneRun() throws Exception {
        UUID master = master("PRO");
        Fixture f = object(master);
        UUID id = UUID.randomUUID();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var go = new java.util.concurrent.CountDownLatch(1);
        try {
            var a = pool.submit(() -> { go.await(); return assistant.startFromSketch(master, attempt(f.project, id)); });
            var b = pool.submit(() -> { go.await(); return assistant.startFromSketch(master, attempt(f.project, id)); });
            go.countDown();
            assertThat(a.get().id()).isEqualTo(id);
            assertThat(b.get().id()).isEqualTo(id);
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT count(*) FROM assistant_session WHERE project_id = ?", f.project)).isOne();
        assertThat(count("SELECT count(*) FROM estimates WHERE project_id = ?", f.project)).isOne();
    }

    @Test
    void aFailureHalfWay_leavesNoRunNoEstimateAndNoHeight() {
        UUID master = master("PRO");
        Fixture f = object(master);
        jdbc.update("UPDATE projects SET name = 'ATOMIC-FAIL' WHERE id = ?", f.project);
        jdbc.execute("""
                CREATE OR REPLACE FUNCTION a4_fail() RETURNS trigger AS $$
                BEGIN
                  IF (SELECT p.name FROM estimates e JOIN projects p ON p.id = e.project_id WHERE e.id = NEW.estimate_id)
                     = 'ATOMIC-FAIL' THEN RAISE EXCEPTION 'A4 test: the lines fail'; END IF;
                  RETURN NEW;
                END $$ LANGUAGE plpgsql""");
        jdbc.execute("CREATE TRIGGER a4_fail BEFORE INSERT ON estimate_items FOR EACH ROW EXECUTE FUNCTION a4_fail()");
        try {
            assertThatThrownBy(() -> assistant.startFromSketch(master, attempt(f.project, UUID.randomUUID())));
        } finally {
            jdbc.execute("DROP TRIGGER a4_fail ON estimate_items");
            jdbc.execute("DROP FUNCTION a4_fail()");
        }
        assertThat(count("SELECT count(*) FROM assistant_session WHERE project_id = ?", f.project)).isZero();
        assertThat(count("SELECT count(*) FROM estimates WHERE project_id = ?", f.project)).isZero();
        MeasurementsResponse tree = measurements.tree(f.project, master);
        assertThat(tree.rooms().stream().flatMap(r -> r.items().stream()).filter(i -> i.id().equals(f.bathWall))
                .findFirst().orElseThrow().result()).as("the height was not written into «Заміри» either")
                .isEqualByComparingTo("0");
    }

    // ---- «Це не та робота» on a line from the measurements (iteration-assistant-6, review round 2) -----------------

    /** A run from the sketch (painting, both rooms), its kitchen wall painting line: 35,2 m² × 120 ₴, tied to the wall. */
    private AssistantView sketchRun(UUID master, Fixture f) {
        return assistant.startFromSketch(master, new AssistantSketchRequest(f.project, List.of("PAINTING"),
                List.of(new AssistantSketchRequest.Answer("height", null, new BigDecimal("2.5"), null),
                        new AssistantSketchRequest.Answer("painting.ceilings", "NO", null, null)), null));
    }

    private UUID row(UUID master, String name) {
        return jdbc.queryForObject("SELECT id FROM catalog_items WHERE owner_id = ? AND name = ?", UUID.class, master, name);
    }

    private AssistantView.Question asked(AssistantView v, String name) {
        return v.questions().stream().filter(q -> q.name().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError(name + " not asked: " + v.questions()));
    }

    @Test
    void aSketchRun_hasNoHeardWords_soNothingToTeach() {
        UUID master = master("PRO");
        assertThat(sketchRun(master, object(master)).teachable()).isFalse();
    }

    @Test
    void anotherUnit_theAnsweredLineStaysInItsRoom() {
        UUID master = master("PRO");
        catalog(master, "Фарбування кімнати під ключ", "PIECE", "3000", "PAINTER");
        Fixture f = object(master);
        AssistantView v = sketchRun(master, f);
        EstimateItemResponse paint = item(estimates.get(v.estimateId(), master).items(), "Кухня", "Фарбування стін/стель (білий)");

        v = assistant.replaceLine(master, v.id(), paint.id(), row(master, "Фарбування кімнати під ключ"));
        v = assistant.answer(master, v.id(), new AssistantAnswerRequest(asked(v, "Фарбування кімнати під ключ").key(),
                BigDecimal.ONE, false));

        EstimateItemResponse made = item(estimates.get(v.estimateId(), master).items(), "Кухня", "Фарбування кімнати під ключ");
        assertThat(made.quantity()).isEqualByComparingTo("1");
        assertThat(made.unitPrice()).isEqualByComparingTo("3000");
    }

    @Test
    void aRowWithNoPrice_sameUnit_theAnsweredLineKeepsItsRoomQuantityAndMeasurements() {
        UUID master = master("PRO");
        catalog(master, "Фарбування стін фарбою преміум", "M2", "0", "PAINTER");
        Fixture f = object(master);
        AssistantView v = sketchRun(master, f);
        EstimateItemResponse paint = item(estimates.get(v.estimateId(), master).items(), "Кухня", "Фарбування стін/стель (білий)");

        v = assistant.replaceLine(master, v.id(), paint.id(), row(master, "Фарбування стін фарбою преміум"));
        AssistantView.Question q = asked(v, "Фарбування стін фарбою преміум");
        assertThat(q.kind()).isEqualTo("PRICE");
        v = assistant.answer(master, v.id(), new AssistantAnswerRequest(q.key(), new BigDecimal("150"), false));

        EstimateItemResponse made = item(estimates.get(v.estimateId(), master).items(), "Кухня", "Фарбування стін фарбою преміум");
        assertThat(made.quantity()).isEqualByComparingTo("35.2");
        assertThat(made.measurementRefs()).containsExactly(f.kitchenWall);
        assertThat(made.unitPrice()).isEqualByComparingTo("150");
    }

    @Test
    void undo_beforeAndAfterTheAnswer_theLineAsItWas_inItsRoom_theSameTotal() {
        UUID master = master("PRO");
        catalog(master, "Фарбування кімнати під ключ", "PIECE", "3000", "PAINTER");
        Fixture f = object(master);
        AssistantView v = sketchRun(master, f);
        EstimateResponse start = estimates.get(v.estimateId(), master);
        EstimateItemResponse paint = item(start.items(), "Кухня", "Фарбування стін/стель (білий)");

        // before the answer
        v = assistant.replaceLine(master, v.id(), paint.id(), row(master, "Фарбування кімнати під ключ"));
        v = assistant.undo(master, v.id());
        assertAsBefore(master, v, start, paint, f);

        // after the answer
        paint = item(estimates.get(v.estimateId(), master).items(), "Кухня", "Фарбування стін/стель (білий)");
        v = assistant.replaceLine(master, v.id(), paint.id(), row(master, "Фарбування кімнати під ключ"));
        v = assistant.answer(master, v.id(), new AssistantAnswerRequest(asked(v, "Фарбування кімнати під ключ").key(),
                BigDecimal.ONE, false));
        v = assistant.undo(master, v.id());
        assertAsBefore(master, v, start, paint, f);
    }

    @Test
    void aMaterialRow_staysAMaterialInItsRoom_outOfTheWorksTotal() {
        UUID master = master("PRO");
        jdbc.update("""
                INSERT INTO catalog_items (id, owner_id, name, type, unit, default_price, created_at, trade, source,
                                           sort_order, in_price_list, own_price)
                VALUES (?, ?, 'Фарба інтерʼєрна біла', 'MATERIAL', 'PIECE', 900, now(), 'PAINTER', 'MANUAL', 0, false, true)
                """, UUID.randomUUID(), master);
        Fixture f = object(master);
        AssistantView v = sketchRun(master, f);
        EstimateResponse start = estimates.get(v.estimateId(), master);
        EstimateItemResponse paint = item(start.items(), "Кухня", "Фарбування стін/стель (білий)");

        v = assistant.replaceLine(master, v.id(), paint.id(), row(master, "Фарба інтерʼєрна біла"));
        v = assistant.answer(master, v.id(), new AssistantAnswerRequest(asked(v, "Фарба інтерʼєрна біла").key(),
                new BigDecimal("2"), false));

        EstimateResponse now = estimates.get(v.estimateId(), master);
        EstimateItemResponse paintTin = item(now.items(), "Кухня", "Фарба інтерʼєрна біла");
        assertThat(paintTin.type()).isEqualTo(com.majstr.backend.entity.ItemType.MATERIAL);
        assertThat(now.worksSubtotal()).isEqualByComparingTo(start.worksSubtotal().subtract(paint.lineTotal()));
    }

    private void assertAsBefore(UUID master, AssistantView v, EstimateResponse start, EstimateItemResponse paint, Fixture f) {
        EstimateResponse now = estimates.get(v.estimateId(), master);
        assertThat(now.worksSubtotal()).isEqualByComparingTo(start.worksSubtotal());
        assertThat(now.items()).noneMatch(i -> i.name().equals("Фарбування кімнати під ключ"));
        EstimateItemResponse back = item(now.items(), "Кухня", "Фарбування стін/стель (білий)");
        assertThat(back.quantity()).isEqualByComparingTo("35.2");
        assertThat(back.unitPrice()).isEqualByComparingTo("120");
        assertThat(back.measurementRefs()).containsExactly(f.kitchenWall);
        assertThat(back.quantityManual()).isEqualTo(paint.quantityManual());
        assertThat(back.sortOrder()).isEqualTo(paint.sortOrder());
    }

    private record Fixture(UUID project, UUID kitchenWall, UUID bathWall) {}

    /**
     * A kitchen 3 × 4 with its walls 2,7 m high (one door, one window), and a bathroom 2 × 2 whose walls have no height
     * — saved the way a recognised sketch is ({@code createFromSketch}).
     */
    private Fixture object(UUID master) {
        UUID project = projects.create(new ProjectRequest("Садова 14", null, null, null), master).id();
        MeasurementsResponse tree = measurements.createFromSketch(project, master, List.of(
                new SketchCommitRequest.Room("Кухня", List.of(
                        item("Підлога", rect(3000, 4000, "")),
                        item("Стеля", rect(3000, 4000, "")),
                        item("Стіна 1", rect(14000, 2700, "{\"w\":800,\"h\":2000,\"n\":1},{\"w\":1000,\"h\":1000,\"n\":1}")))),
                new SketchCommitRequest.Room("Ванна", List.of(
                        item("Підлога", rect(2000, 2000, "")),
                        item("Стіна 1", rect(8000, 0, "{\"w\":800,\"h\":2000,\"n\":1}"))))));
        return new Fixture(project, wall(tree, "Кухня"), wall(tree, "Ванна"));
    }

    private MeasurementItemRequest item(String name, String payload) {
        return new MeasurementItemRequest(name, MeasurementType.SURFACE, objectMapper.readTree(payload), null);
    }

    private static UUID wall(MeasurementsResponse tree, String room) {
        return tree.rooms().stream().filter(r -> r.name().equals(room)).flatMap(r -> r.items().stream())
                .filter(i -> i.name().startsWith("Стіна")).findFirst().orElseThrow().id();
    }

    private static String rect(int a, int b, String openings) {
        return "{\"unit\":\"MM\",\"segments\":[{\"shape\":\"rect\",\"mode\":\"d\",\"values\":{\"a\":" + a + ",\"b\":" + b
                + "}}],\"openings\":[" + openings + "]}";
    }

    private static EstimateItemResponse item(List<EstimateItemResponse> items, String room, String name) {
        return items.stream().filter(i -> room.equals(i.room()) && name.equals(i.name())).findFirst()
                .orElseThrow(() -> new AssertionError(room + " / " + name + " not in " + items.stream()
                        .map(i -> i.room() + ": " + i.name()).toList()));
    }

    private UUID master(String plan) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, email, email_canonical, password_hash, full_name, referral_code, email_verified,
                                   plan, role, created_at, updated_at, lifetime_project_count, plan_expires_at)
                VALUES (?, ?, ?, 'x', 'Андрій', ?, true, ?, 'USER', now(), now(), 0, NULL)
                """, id, id + "@t.ua", id + "@t.ua", id.toString().substring(0, 10), plan);
        jdbc.update("INSERT INTO user_trades (user_id, trade) VALUES (?, 'PAINTER'), (?, 'ELECTRICAL')", id, id);
        catalog(id, "Захист підлоги картоном", "M2", "30", "PAINTER");
        catalog(id, "Грунтування перед шпаклівкою", "M2", "45", "PAINTER");
        catalog(id, "Фарбування стін/стель (білий)", "M2", "120", "PAINTER");
        catalog(id, "Прибирання приміщення після робіт", "M2", "40", "PAINTER");
        catalog(id, "Отвір для підрозетника в цеглі", "PIECE", "140", "ELECTRICAL");
        catalog(id, "Монтаж підрозетника", "PIECE", "60", "ELECTRICAL");
        catalog(id, "Установка та підключення розеток та вимикачів", "PIECE", "150", "ELECTRICAL");
        return id;
    }

    private void catalog(UUID owner, String name, String unit, String price, String trade) {
        jdbc.update("""
                INSERT INTO catalog_items (id, owner_id, name, type, unit, default_price, created_at, trade, source,
                                           sort_order, in_price_list, own_price)
                VALUES (?, ?, ?, 'WORK', ?, ?, now(), ?, 'MANUAL', 0, false, true)
                """, UUID.randomUUID(), owner, name, unit, new BigDecimal(price), trade);
    }
}
