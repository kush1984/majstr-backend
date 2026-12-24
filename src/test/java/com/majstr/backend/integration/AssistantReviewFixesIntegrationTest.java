package com.majstr.backend.integration;

import com.majstr.backend.dto.AssistantAnswerRequest;
import com.majstr.backend.dto.AssistantStartRequest;
import com.majstr.backend.dto.AssistantView;
import com.majstr.backend.dto.EstimateItemRequest;
import com.majstr.backend.dto.EstimateItemResponse;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.AssistantCleanupJob;
import com.majstr.backend.service.AssistantService;
import com.majstr.backend.service.DictationRateLimiter;
import com.majstr.backend.service.EstimateAgreementService;
import com.majstr.backend.service.EstimateService;
import com.majstr.backend.service.PriceHintService;
import com.majstr.backend.service.ProjectService;
import com.majstr.backend.service.SecondEyeService;
import com.majstr.backend.service.ai.AiAccess;
import com.majstr.backend.service.ai.AiExtractors;
import com.majstr.backend.service.catalog.CatalogNameKey;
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
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The owner's review fixes, part 2 (2026-12-23): hints recomputed against the estimate as it is now, never applied
 * to a line that changed, never lowering a price he raised; a double tap adds nothing twice; the way back through the
 * steps; a reopened estimate forgets it was sent; his words cleared on «Прибрати» and old runs cleaned; the oblast
 * figure compared exactly.
 */
class AssistantReviewFixesIntegrationTest extends IntegrationTestBase {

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
    @Autowired com.majstr.backend.service.AssistantMemoryService memory;
    @Autowired com.majstr.backend.service.CatalogService catalogService;
    @Autowired com.majstr.backend.repository.CatalogItemSynonymRepository synonyms;
    @Autowired com.majstr.backend.service.SampleProjectService sampleProjects;
    @Autowired EstimateAgreementService agreement;
    @Autowired AssistantCleanupJob cleanup;

    private static DictationExtractor.Spoken said(String name, String qty) {
        return new DictationExtractor.Spoken(name, "м2", qty == null ? null : new BigDecimal(qty), null, "WORK");
    }

    /** A bathroom floor laid, its grout counted for 41 instead of 14, and a demolition. */
    private static final AssistantExtractor.Heard BATH = new AssistantExtractor.Heard("Ванна, Садова 14", null, null,
            List.of(said("Укладання плитки на підлогу", "14"), said("Заповнення швів цементною сумішшю", "41"),
                    said("Демонтаж плитки", "14"), said("Фарбування стелі", null)));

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

    private AssistantView checked(UUID master, AssistantService service) {
        return service.toCheck(master, service.start(master, new AssistantStartRequest("ванна", null)).id());
    }

    private AssistantView.Hint hint(AssistantView v, String kind) {
        return v.secondEye().visible().stream().filter(h -> h.kind().equals(kind)).findFirst()
                .orElseThrow(() -> new AssertionError(kind + " not shown: " + v.secondEye().visible()));
    }

    private EstimateItemResponse line(UUID master, AssistantView v, String name) {
        return estimates.get(v.estimateId(), master).items().stream().filter(i -> i.name().equals(name)).findFirst()
                .orElseThrow();
    }

    private void setLine(UUID master, AssistantView v, EstimateItemResponse i, BigDecimal quantity, BigDecimal price) {
        estimates.updateItem(v.estimateId(), i.id(), new EstimateItemRequest(i.type(), i.name(), i.category(), i.unit(),
                quantity, price, i.sortOrder(), i.measurementRefs(), true, i.percentBaseKind(), i.percentBaseItemId(),
                i.note(), i.noteVisible(), i.percentBaseItemIds(), i.room()), master);
    }

    // ---- 5: hints as the estimate is now -----------------------------------------------------------------------

    @Test
    void aHintIsRecomputed_aRaisedPriceIsNeverLowered_andAChangedLineIsNotTouched() {
        UUID master = master("PRO");
        median("Укладання плитки на підлогу", "1200", 5);
        AssistantService service = service(BATH);
        AssistantView v = checked(master, service);
        AssistantView.Hint cheap = hint(v, "CHEAP");
        AssistantView.Hint mismatch = hint(v, "MISMATCH");

        // He raises the tile above the oblast median himself: «дешевше за ринок» is gone, his price stays.
        setLine(master, v, line(master, v, "Укладання плитки на підлогу"), new BigDecimal("14"), new BigDecimal("1300"));
        v = service.get(master, v.id());
        assertThat(v.secondEye().visible()).extracting(AssistantView.Hint::kind).doesNotContain("CHEAP");
        UUID run = v.id();
        UUID gone = cheap.id();
        assertThatThrownBy(() -> service.decide(master, run, gone, true, null))
                .isInstanceOf(com.majstr.backend.exception.ResourceNotFoundException.class);
        assertThat(line(master, v, "Укладання плитки на підлогу").unitPrice()).isEqualByComparingTo("1300");

        // He fixes the grout to 20 himself; the old «14» is not forced onto his line.
        setLine(master, v, line(master, v, "Заповнення швів цементною сумішшю"), new BigDecimal("20"), new BigDecimal("170"));
        UUID stale = mismatch.id();
        assertThatThrownBy(() -> service.decide(master, run, stale, true, null))
                .hasMessageContaining("changed");
        assertThat(line(master, v, "Заповнення швів цементною сумішшю").quantity()).isEqualByComparingTo("20");
        // Read again, the hint is about 20 now — «Так» sets it to the tile.
        v = service.get(master, run);
        service.decide(master, run, hint(v, "MISMATCH").id(), true, null);
        assertThat(line(master, v, "Заповнення швів цементною сумішшю").quantity()).isEqualByComparingTo("14");
    }

    @Test
    void decidedHintsStayDecided_andAddAllSkipsAGoneLineAndAddsTheRest() {
        UUID master = master("PRO");
        AssistantService service = service(BATH);
        AssistantView v = checked(master, service);
        AssistantView.Hint protect = v.secondEye().visible().stream()
                .filter(h -> h.title().startsWith("Захист")).findFirst().orElseThrow();
        v = service.decide(master, v.id(), protect.id(), false, null);
        assertThat(v.secondEye().visible()).extracting(AssistantView.Hint::kind).contains("MISMATCH");
        assertThat(v.secondEye().visible()).filteredOn(h -> h.id().equals(protect.id()))
                .singleElement().extracting(AssistantView.Hint::state).isEqualTo("REJECTED");
        int before = estimates.get(v.estimateId(), master).items().size();
        // The grout line goes between his look and «Додати всі» (another tab): the stored MISMATCH points at nothing.
        estimates.deleteItem(v.estimateId(), line(master, v, "Заповнення швів цементною сумішшю").id(), master);

        secondEye.acceptAll(master, v.id(), v.estimateId());

        var items = estimates.get(v.estimateId(), master).items();
        assertThat(items.size()).as("the rest went in").isGreaterThan(before - 1);
        assertThat(items).anyMatch(i -> i.name().startsWith("Прибирання"));
        assertThat(items).noneMatch(i -> i.name().startsWith("Захист"));
    }

    @Test
    void free_aDecidedHintKeepsItsSlot_theOtherShownOneStaysShown() {
        UUID master = master("FREE");
        median("Укладання плитки на підлогу", "1200", 5);
        AssistantService service = service(BATH);
        AssistantView v = checked(master, service);
        List<AssistantView.Hint> shown = v.secondEye().visible().stream()
                .filter(h -> h.kind().equals("FORGOT") || h.kind().equals("CHEAP")).toList();
        assertThat(shown).hasSize(2);
        AssistantView.Hint top = shown.stream().max(java.util.Comparator.comparing(h -> h.amount().abs())).orElseThrow();
        AssistantView.Hint other = shown.stream().filter(h -> !h.id().equals(top.id())).findFirst().orElseThrow();
        int teased = v.secondEye().teasedCount();

        v = service.decide(master, v.id(), top.id(), false, null);
        v = service.get(master, v.id());

        assertThat(v.secondEye().visible()).filteredOn(h -> h.id().equals(other.id()))
                .singleElement().extracting(AssistantView.Hint::state).isEqualTo("SHOWN");
        assertThat(v.secondEye().teasedCount()).as("deciding opens no teased hint").isEqualTo(teased);
    }

    @Test
    void anOlderHintWithoutItsLine_neverLowersAPriceHeRaised() {
        UUID master = master("PRO");
        median("Укладання плитки на підлогу", "1200", 5);
        AssistantService service = service(BATH);
        AssistantView v = checked(master, service);
        AssistantView.Hint cheap = hint(v, "CHEAP");
        // A hint stored before the line was remembered with it.
        jdbc.update("UPDATE assistant_hint SET payload = payload - 'baseQuantity' - 'basePrice' WHERE id = ?", cheap.id());
        setLine(master, v, line(master, v, "Укладання плитки на підлогу"), new BigDecimal("14"), new BigDecimal("1300"));
        UUID run = v.id();
        UUID estimate = v.estimateId();

        assertThatThrownBy(() -> secondEye.decide(master, run, estimate, cheap.id(), true, null));

        assertThat(line(master, v, "Укладання плитки на підлогу").unitPrice()).isEqualByComparingTo("1300");
    }

    // ---- 7: a double tap -------------------------------------------------------------------------------------

    @Test
    void twoAnswersAtOnce_addTheLineOnce_twoYesAtOnce_addTheHintOnce() throws Exception {
        UUID master = master("PRO");
        AssistantService service = service(BATH);
        AssistantView v = service.start(master, new AssistantStartRequest("ванна", null));
        String key = v.questions().stream().filter(q -> q.name().startsWith("Фарбування")).findFirst().orElseThrow().key();
        int before = v.positions();
        UUID run = v.id();

        together(() -> service.answer(master, run, new AssistantAnswerRequest(key, new BigDecimal("4"), false)),
                () -> service.answer(master, run, new AssistantAnswerRequest(key, new BigDecimal("4"), false)));
        AssistantView after = service.get(master, run);
        long painting = estimates.get(after.estimateId(), master).items().stream()
                .filter(i -> i.name().startsWith("Фарбування")).count();
        assertThat(painting).isEqualTo(1);
        assertThat(after.positions()).isEqualTo(before + 1);

        AssistantView c = service.toCheck(master, run);
        AssistantView.Hint protect = c.secondEye().visible().stream()
                .filter(h -> h.title().startsWith("Захист")).findFirst().orElseThrow();
        together(() -> service.decide(master, run, protect.id(), true, new BigDecimal("4")),
                () -> service.decide(master, run, protect.id(), true, new BigDecimal("4")));
        assertThat(estimates.get(after.estimateId(), master).items().stream()
                .filter(i -> i.name().startsWith("Захист")).count()).isEqualTo(1);
    }

    private static void together(Callable<?> a, Callable<?> b) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<?> fa = pool.submit(() -> { go.await(); return a.call(); });
            Future<?> fb = pool.submit(() -> { go.await(); return b.call(); });
            go.countDown();
            fa.get();
            fb.get();
        } finally {
            pool.shutdownNow();
        }
    }

    // ---- 8: the way back ------------------------------------------------------------------------------------

    @Test
    void back_fromTheClientToTheCheckToThePrice_keepingAnswersAndDecisions_neverFromDone() {
        UUID master = master("PRO");
        AssistantService service = service(BATH);
        AssistantView v = checked(master, service);
        AssistantView.Hint protect = v.secondEye().visible().stream()
                .filter(h -> h.title().startsWith("Захист")).findFirst().orElseThrow();
        v = service.decide(master, v.id(), protect.id(), false, null);
        int questions = v.questions().size();
        service.toSend(master, v.id());

        v = service.back(master, v.id(), "CHECK");
        assertThat(v.step()).isEqualTo("CHECK");
        assertThat(v.secondEye().visible()).filteredOn(h -> h.id().equals(protect.id()))
                .singleElement().extracting(AssistantView.Hint::state).isEqualTo("REJECTED");
        v = service.back(master, v.id(), "PRICE");
        assertThat(v.step()).isEqualTo("PRICE");
        assertThat(v.questions()).hasSize(questions);

        service.toSend(master, v.id());
        service.sent(master, v.id(), new com.majstr.backend.dto.AssistantSentRequest("TEXT"));
        assertThat(service.back(master, v.id(), "PRICE").step()).isEqualTo("DONE");
    }

    // ---- 9: a reopened estimate --------------------------------------------------------------------------------

    @Test
    void aReopenedEstimate_forgetsItWasSentAndSeen() {
        UUID master = master("PRO");
        AssistantService service = service(BATH);
        AssistantView v = service.start(master, new AssistantStartRequest("ванна", null));
        jdbc.update("""
                UPDATE estimates SET status = 'SENT', sent_at = now(), text_sent_at = now(), client_viewed_at = now()
                WHERE id = ?
                """, v.estimateId());
        agreement.agreeOffline(v.estimateId(), master);

        estimates.reopen(v.estimateId(), master);

        var row = jdbc.queryForMap("SELECT sent_at, text_sent_at, client_viewed_at FROM estimates WHERE id = ?",
                v.estimateId());
        assertThat(row.get("sent_at")).isNull();
        assertThat(row.get("text_sent_at")).isNull();
        assertThat(row.get("client_viewed_at")).isNull();
    }

    // ---- «Продовжити» only for a run that still has something to do (owner, 2026-12-24) --------------------------

    @Test
    void sentFromTheEditor_orTheObjectClosed_noResumeCard() {
        UUID master = master("PRO");
        AssistantService service = service(BATH);
        AssistantView v = service.start(master, new AssistantStartRequest("ванна", null));
        assertThat(service.open(master)).isPresent();

        // sent by link from the estimate editor (not through the assistant)
        jdbc.update("UPDATE estimates SET status = 'SENT', sent_at = now() WHERE id = ?", v.estimateId());
        assertThat(service.open(master)).isEmpty();

        // sent as text
        jdbc.update("UPDATE estimates SET status = 'DRAFT', sent_at = NULL, text_sent_at = now() WHERE id = ?", v.estimateId());
        assertThat(service.open(master)).isEmpty();

        // a draft again, but the object completed / cancelled
        jdbc.update("UPDATE estimates SET text_sent_at = NULL WHERE id = ?", v.estimateId());
        assertThat(service.open(master)).isPresent();
        jdbc.update("UPDATE projects SET status = 'COMPLETED' WHERE id = ?", v.projectId());
        assertThat(service.open(master)).isEmpty();
        jdbc.update("UPDATE projects SET status = 'CANCELLED' WHERE id = ?", v.projectId());
        assertThat(service.open(master)).isEmpty();
    }

    // ---- 10: the small things ------------------------------------------------------------------------------------

    @Test
    void putAway_clearsHisWords_andOldAbandonedRunsAreCleaned() {
        UUID master = master("PRO");
        UUID kept = UUID.randomUUID();
        jdbc.update("INSERT INTO assistant_session (id, owner_id, step, heard_text) VALUES (?, ?, 'TELL', 'Садова 14')",
                kept, master);
        service(BATH).dismiss(master, kept);
        assertThat(jdbc.queryForObject("SELECT heard_text FROM assistant_session WHERE id = ?", String.class, kept)).isNull();

        UUID old = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO assistant_session (id, owner_id, step, heard_text, updated_at)
                VALUES (?, ?, 'TELL', 'Липова 3', now() - interval '31 days')
                """, old, master);
        UUID oldPriced = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO assistant_session (id, owner_id, step, heard_text, updated_at)
                VALUES (?, ?, 'PRICE', 'Кленова 9', now() - interval '31 days')
                """, oldPriced, master);
        UUID fresh = UUID.randomUUID();
        jdbc.update("INSERT INTO assistant_session (id, owner_id, step, heard_text) VALUES (?, ?, 'TELL', 'Вишнева 1')",
                fresh, master);

        cleanup.clean();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_session WHERE id = ?", Long.class, old)).isZero();
        assertThat(jdbc.queryForObject("SELECT heard_text FROM assistant_session WHERE id = ?", String.class, oldPriced)).isNull();
        assertThat(jdbc.queryForObject("SELECT heard_text FROM assistant_session WHERE id = ?", String.class, fresh))
                .isEqualTo("Вишнева 1");
    }

    @Test
    void theOblastFigure_comparedExactly_shownRounded_withTheRightWordForMasters() {
        UUID master = master("PRO");
        // 22 of an exact 25 is 88 % — not cheap; the 25 rounded to tens (30) made it look cheap.
        median("Укладання плитки на підлогу", "25", 3);
        AssistantService service = service(new AssistantExtractor.Heard("Ванна", null, null,
                List.of(said("Укладання плитки на підлогу", "14"))));
        catalog(master, "Укладання плитки на підлогу", "22");
        AssistantView v = checked(master, service);
        assertThat(v.secondEye().visible()).extracting(AssistantView.Hint::kind).doesNotContain("CHEAP");

        UUID other = master("PRO");
        catalog(other, "Укладання плитки на підлогу", "20");
        v = checked(other, service);
        AssistantView.Hint cheap = hint(v, "CHEAP");
        assertThat(cheap.detail()).contains("25\u00A0₴").contains("3 майстри");
        // The app speaks to the master as «ви» (deep review A5).
        assertThat(cheap.detail()).startsWith("у вас ").doesNotContain("у тебе");
    }

    // ---- fixture ---------------------------------------------------------------------------------------------------

    /**
     * The oblast figures are shared by every test on this database: ours live in CHERNIHIV (no other test's masters are
     * there, so a weekly median computed by another test never meets them) and none are left behind.
     */
    @org.junit.jupiter.api.AfterEach
    void forgetOurMedians() {
        jdbc.update("DELETE FROM regional_price WHERE region = 'CHERNIHIV' AND name_key = ?", CatalogNameKey.of("Укладання плитки на підлогу"));
    }

    private void median(String name, String price, int masters) {
        jdbc.update("DELETE FROM regional_price WHERE region = 'CHERNIHIV' AND name_key = ?", CatalogNameKey.of(name));
        jdbc.update("""
                INSERT INTO regional_price (id, region, name_key, sample_name, item_type, unit, median_price, masters_count,
                                            min_price, max_price, computed_at)
                VALUES (?, 'CHERNIHIV', ?, ?, 'WORK', 'M2', ?, ?, ?, ?, now())
                """, UUID.randomUUID(), CatalogNameKey.of(name), name, new BigDecimal(price), masters,
                new BigDecimal(price), new BigDecimal(price));
    }

    private UUID master(String plan) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, email, email_canonical, password_hash, full_name, referral_code, email_verified,
                                   plan, role, created_at, updated_at, lifetime_project_count, plan_expires_at, region)
                VALUES (?, ?, ?, 'x', 'Андрій', ?, true, ?, 'USER', now(), now(), 0, NULL, 'CHERNIHIV')
                """, id, id + "@t.ua", id + "@t.ua", id.toString().substring(0, 10), plan);
        catalog(id, "Укладання плитки на підлогу", "950");
        catalog(id, "Заповнення швів цементною сумішшю", "170");
        catalog(id, "Демонтаж плитки", "250");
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
