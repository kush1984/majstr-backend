package com.majstr.backend.integration;

import com.majstr.backend.dto.AssistantAnswerRequest;
import com.majstr.backend.dto.AssistantSentRequest;
import com.majstr.backend.dto.AssistantStartRequest;
import com.majstr.backend.dto.AssistantView;
import com.majstr.backend.dto.EstimateItemResponse;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.AssistantMemoryService;
import com.majstr.backend.service.AssistantService;
import com.majstr.backend.service.DictationRateLimiter;
import com.majstr.backend.service.EstimateService;
import com.majstr.backend.service.PriceHintService;
import com.majstr.backend.service.ProjectService;
import com.majstr.backend.service.SecondEyeService;
import com.majstr.backend.service.ai.AiAccess;
import com.majstr.backend.service.ai.AiExtractors;
import com.majstr.backend.service.importer.AssistantExtractor;
import com.majstr.backend.service.importer.DictationExtractor;
import com.majstr.backend.service.importer.DictationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * «Помічник» remembers the master (iteration-assistant-6): «Це не та робота» teaches «слова → позиція» and
 * «Скасувати» returns the line and the memory; a price for a work outside his catalog is remembered there once; three
 * «Лишити» in a row mute a hint, «Так» resets the count; the sent estimate leaves counters only; the example runs in
 * the training sample, outside every figure; «Ви додали забуте» counts only lines still in the estimate.
 */
class AssistantMemoryIntegrationTest extends IntegrationTestBase {

    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;
    @Autowired AiExtractors extractors;
    @Autowired DictationExtractor dictationExtractor;
    @Autowired DictationService dictation;
    @Autowired PriceHintService priceHints;
    @Autowired ProjectService projects;
    @Autowired EstimateService estimates;
    @Autowired UserRepository users;
    @Autowired AiAccess aiAccess;
    @Autowired DictationRateLimiter rateLimiter;
    @Autowired com.majstr.backend.repository.CatalogItemRepository catalogItems;
    @Autowired SecondEyeService secondEye;
    @Autowired com.majstr.backend.service.SketchEstimateService sketch;
    @Autowired PlatformTransactionManager transactions;
    @Autowired AssistantMemoryService memory;
    @Autowired com.majstr.backend.service.CatalogService catalogService;
    @Autowired com.majstr.backend.repository.CatalogItemSynonymRepository synonyms;
    @Autowired com.majstr.backend.service.SampleProjectService sampleProjects;

    private static DictationExtractor.Spoken said(String name, String qty) {
        return new DictationExtractor.Spoken(name, "м2", qty == null ? null : new BigDecimal(qty), null, "WORK");
    }

    private static AssistantExtractor.Heard heard(DictationExtractor.Spoken... items) {
        return new AssistantExtractor.Heard(null, null, null, List.of(items));
    }

    private AssistantService service(AssistantExtractor.Heard heard) {
        AssistantExtractor fake = new AssistantExtractor(extractors, objectMapper, dictationExtractor) {
            @Override
            public Heard extract(String text, List<String> catalog) {
                return heard;
            }
        };
        return new AssistantService(jdbc, objectMapper, fake, dictation, priceHints, projects, estimates, users,
                aiAccess, rateLimiter, catalogItems, secondEye, sketch, transactions, memory, catalogService, synonyms,
                sampleProjects);
    }

    private AssistantView start(UUID master, AssistantService service) {
        return service.start(master, new AssistantStartRequest("ванна", null));
    }

    private EstimateItemResponse line(UUID master, AssistantView v, String name) {
        return estimates.get(v.estimateId(), master).items().stream().filter(i -> i.name().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError(name + " not in the estimate"));
    }

    private UUID row(UUID master, String name) {
        return jdbc.queryForObject("SELECT id FROM catalog_items WHERE owner_id = ? AND name = ?", UUID.class, master, name);
    }

    private int pairs(UUID master) {
        return jdbc.queryForObject("SELECT count(*) FROM catalog_item_synonym WHERE owner_id = ?", Integer.class, master);
    }

    // ---- 2: «Це не та робота» ---------------------------------------------------------------------------------

    @Test
    void aLineReplacedFromHisCatalog_teachesThePair_andUndoReturnsTheLineAndTheMemory() {
        UUID master = master("PRO");
        AssistantService service = service(heard(said("плитка на підлогу", "14")));
        AssistantView v = start(master, service);
        EstimateItemResponse heardLine = line(master, v, "Укладання плитки на підлогу");

        v = service.replaceLine(master, v.id(), heardLine.id(), row(master, "Укладання плитки 600х600"));

        EstimateItemResponse replaced = line(master, v, "Укладання плитки 600х600");
        assertThat(replaced.id()).isEqualTo(heardLine.id());
        assertThat(replaced.quantity()).isEqualByComparingTo("14");   // same unit: the quantity stays
        assertThat(replaced.unitPrice()).isEqualByComparingTo("1100"); // his row's price
        assertThat(v.taught()).isEqualTo(new AssistantView.Taught("плитка на підлогу", "Укладання плитки 600х600"));
        assertThat(pairs(master)).isEqualTo(1);

        v = service.undo(master, v.id());

        EstimateItemResponse back = line(master, v, "Укладання плитки на підлогу");
        assertThat(back.unitPrice()).isEqualByComparingTo("950");
        assertThat(back.quantity()).isEqualByComparingTo("14");
        assertThat(pairs(master)).isZero();
        assertThat(v.taught()).isNull();

        // Taught again, the next run reads his words as that row — the model's pick does not replace them.
        service.replaceLine(master, v.id(), back.id(), row(master, "Укладання плитки 600х600"));
        AssistantView next = start(master, service);
        assertThat(line(master, next, "Укладання плитки 600х600").quantity()).isEqualByComparingTo("14");
    }

    @Test
    void anotherUnit_theLineWaitsAsAQuantityQuestion_andUndoPutsItBack() {
        UUID master = master("PRO");
        AssistantService service = service(heard(said("плитка на підлогу", "14")));
        AssistantView v = start(master, service);
        EstimateItemResponse heardLine = line(master, v, "Укладання плитки на підлогу");

        v = service.replaceLine(master, v.id(), heardLine.id(), row(master, "Винесення та вивезення будівельного сміття"));

        assertThat(estimates.get(v.estimateId(), master).items()).isEmpty();
        assertThat(v.questions()).singleElement().satisfies(q -> {
            assertThat(q.kind()).isEqualTo("QUANTITY");
            assertThat(q.unit()).isEqualTo("M3");
        });

        v = service.undo(master, v.id());

        assertThat(v.questions()).isEmpty();
        assertThat(line(master, v, "Укладання плитки на підлогу").quantity()).isEqualByComparingTo("14");
        assertThat(pairs(master)).isZero();
    }

    @Test
    void aQuestionAnsweredFromHisCatalog_joinsTheEstimate_andIsRemembered() {
        UUID master = master("PRO");
        AssistantService service = service(heard(said("плитка на підлогу", "14"), said("бордюр з мозаїки ручної роботи", "3")));
        AssistantView v = start(master, service);
        String key = v.questions().stream().filter(q -> q.name().startsWith("Бордюр")).findFirst().orElseThrow().key();

        v = service.replaceQuestion(master, v.id(), key, row(master, "Укладання плитки 600х600"));

        assertThat(v.questions()).noneMatch(q -> q.key().equals(key));
        assertThat(estimates.get(v.estimateId(), master).items()).extracting(EstimateItemResponse::name)
                .contains("Укладання плитки 600х600");
        assertThat(pairs(master)).isEqualTo(1);

        v = service.undo(master, v.id());
        assertThat(v.questions()).anyMatch(q -> q.key().equals(key));
        assertThat(estimates.get(v.estimateId(), master).items()).extracting(EstimateItemResponse::name)
                .doesNotContain("Укладання плитки 600х600");
        assertThat(pairs(master)).isZero();
    }

    @Test
    void someoneElsesCatalogRow_isNotFound() {
        UUID master = master("PRO");
        UUID stranger = master("PRO");
        AssistantService service = service(heard(said("плитка на підлогу", "14")));
        AssistantView v = start(master, service);
        UUID line = line(master, v, "Укладання плитки на підлогу").id();
        UUID theirs = row(stranger, "Укладання плитки 600х600");
        assertThatThrownBy(() -> service.replaceLine(master, v.id(), line, theirs)).isInstanceOf(ResourceNotFoundException.class);
        assertThat(pairs(master)).isZero();
    }

    // ---- 3: «Запам'ятати ціну в каталозі» -----------------------------------------------------------------------

    @Test
    void aPriceForAWorkOutsideHisCatalog_isRememberedThereOnce_neverTheApproximateOne() {
        UUID master = master("PRO");
        String work = "Реставрація кахляної печі";
        AssistantService service = service(heard(said("реставрація кахляної печі", "3")));
        // Two runs asked before either answer: both remember, the catalog's own upsert keeps one row.
        List<AssistantView> runs = List.of(start(master, service), start(master, service));
        for (AssistantView v : runs) {
            AssistantView.Question q = v.questions().stream().filter(x -> x.kind().equals("PRICE")).findFirst().orElseThrow();
            assertThat(q.offerRemember()).isTrue();
            service.answer(master, v.id(), new AssistantAnswerRequest(q.key(), new BigDecimal("700"), false, true));
        }
        assertThat(jdbc.queryForList("SELECT default_price FROM catalog_items WHERE owner_id = ? AND name = ?",
                BigDecimal.class, master, work)).singleElement().satisfies(p -> assertThat(p).isEqualByComparingTo("700"));
        // Next time it is his price — nothing asked.
        AssistantView next = start(master, service);
        assertThat(next.questions()).isEmpty();
        assertThat(line(master, next, work).unitPrice()).isEqualByComparingTo("700");

        // A work of his catalog at 0 ₴: it is in his catalog already — not offered.
        catalog(master, "Укладання плитки на сходи", "0");
        AssistantView v = start(master, service(heard(said("Укладання плитки на сходи", "3"))));
        assertThat(v.questions()).allSatisfy(q -> assertThat(q.offerRemember()).isFalse());
    }

    // ---- 4: «Більше не раджу» ------------------------------------------------------------------------------------

    /** No object name: every run is a new object, never «Додати в «…»?». */
    private static final AssistantExtractor.Heard BATH = new AssistantExtractor.Heard(null, null, null,
            List.of(said("Укладання плитки на підлогу", "14"), said("Заповнення швів цементною сумішшю", "14"),
                    said("Демонтаж плитки", "14"), said("Фарбування стелі", "14")));

    private AssistantView.Hint protect(AssistantView v) {
        return v.secondEye().visible().stream().filter(h -> h.title().startsWith("Захист")).findFirst().orElse(null);
    }

    private void leaveProtect(UUID master, AssistantService service) {
        AssistantView v = service.toCheck(master, start(master, service).id());
        service.decide(master, v.id(), protect(v).id(), false, null);
    }

    @Test
    void threeLeftInARow_inDifferentEstimates_muteTheHint_yesResets_andReturnBringsItBack() {
        UUID master = master("PRO");
        AssistantService service = service(BATH);
        leaveProtect(master, service);
        leaveProtect(master, service);
        // «Так» starts the count over.
        AssistantView v = service.toCheck(master, start(master, service).id());
        service.decide(master, v.id(), protect(v).id(), true, null);
        leaveProtect(master, service);
        leaveProtect(master, service);
        AssistantView fifth = service.toCheck(master, start(master, service).id());
        assertThat(protect(fifth)).isNotNull();
        // Twice in the SAME estimate counts once.
        service.decide(master, fifth.id(), protect(fifth).id(), false, null);

        AssistantView after = service.toCheck(master, start(master, service).id());
        assertThat(protect(after)).isNull();
        var muted = memory.list(master).muted();
        assertThat(muted).singleElement().satisfies(m -> assertThat(m.kind()).isEqualTo("FORGOT"));

        memory.unmute(master, muted.get(0).id());
        AssistantView again = service.toCheck(master, start(master, service).id());
        assertThat(protect(again)).isNotNull();
    }

    // ---- 6: the counters ---------------------------------------------------------------------------------------

    @Test
    void theSentPrice_leavesCountersOnly_andHisWordsAreGone() {
        UUID master = master("PRO");
        AssistantService service = service(heard(said("плитка на підлогу", "14"), said("Демонтаж плитки", "14"),
                said("Захист підлоги картоном", "20"), said("бордюр з мозаїки ручної роботи", "3")));
        AssistantView v = start(master, service);
        String skipped = v.questions().get(0).key();
        service.answer(master, v.id(), new AssistantAnswerRequest(skipped, null, true));
        service.setQuantity(master, v.id(), line(master, v, "Демонтаж плитки").id(), new BigDecimal("16"));
        estimates.deleteItem(v.estimateId(), line(master, v, "Захист підлоги картоном").id(), master);
        v = service.replaceLine(master, v.id(), line(master, v, "Укладання плитки на підлогу").id(),
                row(master, "Укладання плитки 600х600"));
        assertThat(jdbc.queryForObject("SELECT line_words IS NOT NULL FROM assistant_session WHERE id = ?", Boolean.class,
                v.id())).isTrue();

        service.toSend(master, v.id());
        service.sent(master, v.id(), new AssistantSentRequest("TEXT"));

        var counts = jdbc.queryForMap("SELECT * FROM assistant_quality WHERE session_id = ?", v.id());
        assertThat(counts).containsEntry("unchanged", 0).containsEntry("quantity_changed", 1).containsEntry("replaced", 1)
                .containsEntry("deleted", 1).containsEntry("added", 0).containsEntry("skipped", 1);
        assertThat(jdbc.queryForMap("SELECT line_words, composed, undo FROM assistant_session WHERE id = ?", v.id()))
                .containsEntry("line_words", null).containsEntry("composed", null).containsEntry("undo", null);
        // Sent twice (a retry): one row.
        service.sent(master, v.id(), new AssistantSentRequest("TEXT"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_quality WHERE session_id = ?", Integer.class, v.id()))
                .isEqualTo(1);
    }

    @Test
    void putAway_hisWordsAreGone() {
        UUID master = master("PRO");
        AssistantService service = service(heard(said("плитка на підлогу", "14")));
        AssistantView v = start(master, service);
        service.dismiss(master, v.id());
        assertThat(jdbc.queryForObject("SELECT line_words IS NULL AND composed IS NULL FROM assistant_session WHERE id = ?",
                Boolean.class, v.id())).isTrue();
    }

    // ---- B: the example; C, D: what «Друге око» added --------------------------------------------------------

    @Test
    void theExample_runsInTheSample_outsideTheCapAndEveryFigure_andNeverGoesToAClient() {
        UUID master = master("FREE");
        AssistantService service = service(heard());
        assertThat(service.summary(master).triedAny()).isFalse();

        AssistantView v = service.startExample(master, UUID.randomUUID());

        assertThat(v.sample()).isTrue();
        assertThat(v.positions()).isPositive();
        assertThat(jdbc.queryForObject("SELECT sample FROM projects WHERE id = ?", Boolean.class, v.projectId())).isTrue();
        assertThat(jdbc.queryForObject("SELECT lifetime_project_count FROM users WHERE id = ?", Integer.class, master)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_call WHERE user_id = ?", Integer.class, master)).isZero();
        assertThatThrownBy(() -> service.clientText(master, v.id())).isInstanceOf(ResourceNotFoundException.class);
        assertThat(service.open(master)).isEmpty();

        service.toSend(master, v.id());
        AssistantView done = service.sent(master, v.id(), new AssistantSentRequest("TEXT"));
        assertThat(done.step()).isEqualTo("DONE");
        assertThat(done.sentAt()).isNull();
        assertThat(jdbc.queryForObject("SELECT text_sent_at FROM estimates WHERE id = ?", java.sql.Timestamp.class,
                v.estimateId())).isNull();
        assertThat(service.summary(master).monthSent()).isZero();
        assertThat(service.summary(master).triedAny()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_quality WHERE owner_id = ?", Integer.class, master))
                .isZero();
        // A second tap opens the same example.
        assertThat(service.startExample(master, UUID.randomUUID()).id()).isEqualTo(v.id());
    }

    @Test
    void addedByCheck_countsAcceptedForgotAndCheapLines_stillInTheEstimate() {
        UUID master = master("PRO");
        AssistantService service = service(BATH);
        AssistantView v = service.toCheck(master, start(master, service).id());
        assertThat(v.addedByCheck()).isEqualByComparingTo("0");
        AssistantView.Hint hint = protect(v);
        v = service.decide(master, v.id(), hint.id(), true, null);
        BigDecimal added = line(master, v, hint.title()).lineTotal();
        assertThat(v.addedByCheck()).isEqualByComparingTo(added);
        service.toSend(master, v.id());
        service.sent(master, v.id(), new AssistantSentRequest("TEXT"));
        assertThat(service.summary(master).monthSent()).isEqualTo(1);
        assertThat(service.summary(master).monthAdded()).isEqualByComparingTo(added);

        estimates.deleteItem(v.estimateId(), line(master, v, hint.title()).id(), master);
        assertThat(service.get(master, v.id()).addedByCheck()).isEqualByComparingTo("0");
    }

    // ---- review 2026-12-24 ----------------------------------------------------------------------------------------

    private BigDecimal works(UUID master, AssistantView v) {
        return estimates.get(v.estimateId(), master).worksSubtotal();
    }

    private AssistantView.Question question(AssistantView v, String name) {
        return v.questions().stream().filter(q -> q.name().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError(name + " not asked: " + v.questions()));
    }

    @Test
    void review1_aRowWithNoPrice_asksThePrice_keepsTheQuantity_andTheAnswerFillsThatRow() {
        UUID master = master("PRO");
        catalog(master, "Укладання плитки 600х1200", "0");
        UUID unpriced = row(master, "Укладання плитки 600х1200");
        AssistantService service = service(heard(said("плитка на підлогу", "14")));
        AssistantView v = start(master, service);

        v = service.replaceLine(master, v.id(), line(master, v, "Укладання плитки на підлогу").id(), unpriced);

        assertThat(estimates.get(v.estimateId(), master).items()).isEmpty(); // never the old work's 950 ₴
        AssistantView.Question q = question(v, "Укладання плитки 600х1200");
        assertThat(q.kind()).isEqualTo("PRICE");
        assertThat(q.offerRemember()).isTrue();
        v = service.answer(master, v.id(), new AssistantAnswerRequest(q.key(), new BigDecimal("1300"), false, true));

        EstimateItemResponse made = line(master, v, "Укладання плитки 600х1200");
        assertThat(made.quantity()).isEqualByComparingTo("14");
        assertThat(made.unitPrice()).isEqualByComparingTo("1300");
        assertThat(jdbc.queryForList("SELECT id FROM catalog_items WHERE owner_id = ? AND name = ?", UUID.class, master,
                "Укладання плитки 600х1200")).containsExactly(unpriced);
        assertThat(jdbc.queryForObject("SELECT default_price FROM catalog_items WHERE id = ?", BigDecimal.class, unpriced))
                .isEqualByComparingTo("1300");
    }

    @Test
    void review1_aQuestionResolvedByARowWithNoPrice_neverKeepsTheQuestionsOldPrice() {
        UUID master = master("PRO");
        catalog(master, "Фарбування стелі в два шари", "0");
        AssistantService service = service(heard(said("Фарбування стелі", null)));
        AssistantView v = start(master, service);
        assertThat(question(v, "Фарбування стелі").kind()).isEqualTo("QUANTITY"); // priced 120 ₴, quantity asked

        v = service.replaceQuestion(master, v.id(), question(v, "Фарбування стелі").key(),
                row(master, "Фарбування стелі в два шари"));
        AssistantView.Question asked = question(v, "Фарбування стелі в два шари");
        v = service.answer(master, v.id(), new AssistantAnswerRequest(asked.key(), new BigDecimal("10"), false));

        // The quantity answered, the price is still asked: the old 120 ₴ was not his row's.
        assertThat(estimates.get(v.estimateId(), master).items()).isEmpty();
        AssistantView.Question price = question(v, "Фарбування стелі в два шари");
        assertThat(price.kind()).isEqualTo("PRICE");
        assertThat(price.offerRemember()).isTrue();
    }

    @Test
    void review2_undoAfterTheAnswer_leavesOnlyTheOldLine_andTheMemoryAsBefore() {
        UUID master = master("PRO");
        AssistantService service = service(heard(said("плитка на підлогу", "14")));
        AssistantView v = start(master, service);
        BigDecimal before = works(master, v);

        v = service.replaceLine(master, v.id(), line(master, v, "Укладання плитки на підлогу").id(),
                row(master, "Винесення та вивезення будівельного сміття"));
        v = service.answer(master, v.id(), new AssistantAnswerRequest(
                question(v, "Винесення та вивезення будівельного сміття").key(), new BigDecimal("2"), false));
        assertThat(works(master, v)).isEqualByComparingTo("1200");

        v = service.undo(master, v.id());

        assertThat(estimates.get(v.estimateId(), master).items()).extracting(EstimateItemResponse::name)
                .containsExactly("Укладання плитки на підлогу");
        assertThat(works(master, v)).isEqualByComparingTo(before);
        assertThat(pairs(master)).isZero();
    }

    @Test
    void review3_approximateOnlyWhileTheMarketPriceIsStillThere_andBackAfterUndo() {
        UUID master = master("PRO");
        catalog(master, "Отвір під коробку в цеглі", "90", "PIECE"); // a name the matcher does not take for it
        AssistantService service = service(heard(new DictationExtractor.Spoken("Монтаж підрозетника", "шт",
                new BigDecimal("5"), null, "WORK")));
        AssistantView v = start(master, service);
        assertThat(v.approximate()).containsExactly("Монтаж підрозетника");

        v = service.replaceLine(master, v.id(), line(master, v, "Монтаж підрозетника").id(),
                row(master, "Отвір під коробку в цеглі"));
        assertThat(v.approximate()).isEmpty();

        v = service.undo(master, v.id());
        assertThat(v.approximate()).containsExactly("Монтаж підрозетника");
    }

    private java.util.Map<String, Object> sentCounts(UUID master, AssistantService service, AssistantView v) {
        service.toSend(master, v.id());
        service.sent(master, v.id(), new AssistantSentRequest("TEXT"));
        return jdbc.queryForMap("SELECT unchanged, quantity_changed, replaced, deleted, added, skipped FROM assistant_quality"
                + " WHERE session_id = ?", v.id());
    }

    @Test
    void review7_aQuestionResolvedFromTheCatalog_isReplaced() {
        UUID master = master("PRO");
        AssistantService service = service(heard(said("плитка на підлогу", "14"), said("бордюр з мозаїки ручної роботи", "3")));
        AssistantView v = start(master, service);
        v = service.replaceQuestion(master, v.id(), question(v, "Бордюр з мозаїки ручної роботи").key(),
                row(master, "Укладання плитки 600х600"));
        assertThat(sentCounts(master, service, v)).containsEntry("unchanged", 1).containsEntry("replaced", 1)
                .containsEntry("deleted", 0).containsEntry("added", 0);
    }

    @Test
    void review7_aLineReplacedByAnotherUnit_isOneReplaced_andAfterUndoNothing() {
        UUID master = master("PRO");
        AssistantService service = service(heard(said("плитка на підлогу", "14")));
        AssistantView v = start(master, service);
        v = service.replaceLine(master, v.id(), line(master, v, "Укладання плитки на підлогу").id(),
                row(master, "Винесення та вивезення будівельного сміття"));
        v = service.answer(master, v.id(), new AssistantAnswerRequest(
                question(v, "Винесення та вивезення будівельного сміття").key(), new BigDecimal("2"), false));
        assertThat(sentCounts(master, service, v)).containsEntry("unchanged", 0).containsEntry("replaced", 1)
                .containsEntry("deleted", 0).containsEntry("added", 0);

        jdbc.update("DELETE FROM catalog_item_synonym WHERE owner_id = ?", master); // the first run taught these words
        AssistantView undone = start(master, service);
        undone = service.replaceLine(master, undone.id(), line(master, undone, "Укладання плитки на підлогу").id(),
                row(master, "Винесення та вивезення будівельного сміття"));
        undone = service.answer(master, undone.id(), new AssistantAnswerRequest(
                question(undone, "Винесення та вивезення будівельного сміття").key(), new BigDecimal("2"), false));
        undone = service.undo(master, undone.id());
        assertThat(sentCounts(master, service, undone)).containsEntry("unchanged", 1).containsEntry("replaced", 0)
                .containsEntry("deleted", 0).containsEntry("added", 0);
    }

    @Test
    void review8_putAwayWhileChoosingTheObject_hisWordsLeaveWhatWasPricedToo() {
        UUID master = master("PRO");
        AssistantService service = service(new AssistantExtractor.Heard("Ванна, Садова 14", null, null,
                List.of(said("плитка на підлогу", "14"))));
        start(master, service); // makes «Ванна, Садова 14»
        AssistantView choosing = start(master, service);
        assertThat(choosing.choices()).isNotEmpty();
        assertThat(jdbc.queryForObject("SELECT questions -> 'build' ->> 'words' FROM assistant_session WHERE id = ?",
                String.class, choosing.id())).contains("плитка на підлогу");

        service.dismiss(master, choosing.id());

        assertThat(jdbc.queryForObject("SELECT coalesce(questions -> 'build' ->> 'words', 'none') FROM assistant_session WHERE id = ?",
                String.class, choosing.id())).isEqualTo("none");
    }

    @Test
    void review10_aRememberedNewWork_isFiledUnderThisEstimatesTrade() {
        UUID master = master("PRO");
        jdbc.update("INSERT INTO user_trades (user_id, trade) VALUES (?, 'PAINTER')", master); // two trades: no guess by profile
        AssistantService service = service(heard(said("плитка на підлогу", "14"), said("реставрація кахляної печі", "3")));
        AssistantView v = start(master, service);
        AssistantView.Question q = question(v, "Реставрація кахляної печі");
        service.answer(master, v.id(), new AssistantAnswerRequest(q.key(), new BigDecimal("700"), false, true));
        assertThat(jdbc.queryForObject("SELECT trade FROM catalog_items WHERE owner_id = ? AND name = ?", String.class,
                master, "Реставрація кахляної печі")).isEqualTo("TILING");
    }

    // ---- live run, 2026-12-24 ------------------------------------------------------------------------------------

    @Test
    void live_aForgotHintSaysWhy_andAToldRunIsTeachable() {
        UUID master = master("PRO");
        AssistantService service = service(BATH);
        AssistantView v = start(master, service);
        assertThat(v.teachable()).isTrue(); // his heard words are on its lines
        v = service.toCheck(master, v.id());
        assertThat(protect(v).detail()).isEqualTo("щоб не зіпсувати підлогу під час робіт");
    }

    // ---- fixture -------------------------------------------------------------------------------------------------

    private UUID master(String plan) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, email, email_canonical, password_hash, full_name, referral_code, email_verified,
                                   plan, role, created_at, updated_at, lifetime_project_count, plan_expires_at, region)
                VALUES (?, ?, ?, 'x', 'Андрій', ?, true, ?, 'USER', now(), now(), 0, NULL, 'CHERNIHIV')
                """, id, id + "@t.ua", id + "@t.ua", id.toString().substring(0, 10), plan);
        jdbc.update("INSERT INTO user_trades (user_id, trade) VALUES (?, 'TILING')", id);
        catalog(id, "Укладання плитки на підлогу", "950");
        catalog(id, "Укладання плитки 600х600", "1100");
        catalog(id, "Заповнення швів цементною сумішшю", "170");
        catalog(id, "Демонтаж плитки", "250");
        catalog(id, "Фарбування стелі", "120");
        catalog(id, "Захист підлоги картоном", "30");
        catalog(id, "Прибирання приміщення після робіт", "40");
        catalog(id, "Винесення та вивезення будівельного сміття", "600", "M3");
        return id;
    }

    private void catalog(UUID owner, String name, String price) {
        catalog(owner, name, price, "M2");
    }

    private void catalog(UUID owner, String name, String price, String unit) {
        jdbc.update("DELETE FROM catalog_items WHERE owner_id = ? AND name = ?", owner, name);
        jdbc.update("""
                INSERT INTO catalog_items (id, owner_id, name, type, unit, default_price, created_at, trade, source,
                                           sort_order, in_price_list, own_price)
                VALUES (?, ?, ?, 'WORK', ?, ?, now(), 'TILING', 'MANUAL', 0, false, true)
                """, UUID.randomUUID(), owner, name, unit, new BigDecimal(price));
    }
}
