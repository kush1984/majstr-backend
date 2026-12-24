package com.majstr.backend.integration;

import com.majstr.backend.dto.AssistantAnswerRequest;
import com.majstr.backend.dto.AssistantSentRequest;
import com.majstr.backend.dto.AssistantStartRequest;
import com.majstr.backend.dto.AssistantView;
import com.majstr.backend.exception.LimitExceededException;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.AssistantService;
import com.majstr.backend.service.DictationRateLimiter;
import com.majstr.backend.service.EstimateService;
import com.majstr.backend.service.PriceHintService;
import com.majstr.backend.service.ProjectService;
import com.majstr.backend.service.ai.AiAccess;
import com.majstr.backend.service.ai.AiExtractors;
import com.majstr.backend.service.importer.AssistantExtractor;
import com.majstr.backend.service.importer.DictationExtractor;
import com.majstr.backend.service.importer.DictationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * «Помічник» 2a on a real database, the model replaced by what it would have read (no extra Spring context): his own
 * price wins, else the market figure «орієнтовно», else a one-number question — never a 0 ₴ line; the object and the
 * estimate are made through their own doors (the FREE cap holds and the words are kept); an unconfirmed FREE email
 * waits with the words kept; sending as text keeps DRAFT and stamps {@code text_sent_at}; the home card offers the
 * latest unsent run.
 */
class AssistantIntegrationTest extends IntegrationTestBase {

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
    @Autowired com.majstr.backend.service.SecondEyeService secondEye;
    @Autowired com.majstr.backend.service.SketchEstimateService sketch;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired com.majstr.backend.service.AssistantMemoryService memory;
    @Autowired com.majstr.backend.service.CatalogService catalogService;
    @Autowired com.majstr.backend.repository.CatalogItemSynonymRepository synonyms;
    @Autowired com.majstr.backend.service.SampleProjectService sampleProjects;

    /** What the model would have read from «Садова 14, ванна…». */
    private static final AssistantExtractor.Heard BATHROOM = new AssistantExtractor.Heard("Ванна, Садова 14",
            "вул. Садова 14", "Іван", List.of(
            new DictationExtractor.Spoken("укладання плитки", "м2", new BigDecimal("20"), null, "WORK"), // his price
            new DictationExtractor.Spoken("демонтаж плитки", "м2", new BigDecimal("20"), null, "WORK"),  // market
            new DictationExtractor.Spoken("укладання плитки на підлогу", "м2", null, null, "WORK"),       // no qty
            new DictationExtractor.Spoken("ремонт старого крана", "шт", new BigDecimal("1"), null, "WORK"))); // nothing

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

    @Test
    void hisPrice_thenTheMarketFigure_thenAQuestion_neverAZeroLine() {
        UUID master = master(true, 0);
        catalogItem(master, "Укладання плитки", "900");
        AssistantService service = service(BATHROOM);

        AssistantView v = service.start(master, new AssistantStartRequest("Садова 14, ванна…", null));

        assertThat(v.step()).isEqualTo("PRICE");
        assertThat(v.projectName()).isEqualTo("Ванна, Садова 14");
        assertThat(v.positions()).isEqualTo(2);
        // 20 × 900 (his) + 20 × 250 (the library's market figure) = 23 000
        assertThat(v.worksTotal()).isEqualByComparingTo("23000");
        assertThat(v.approximate()).containsExactly("Демонтаж плитки");
        assertThat(v.questions()).extracting(AssistantView.Question::kind).containsExactly("QUANTITY", "PRICE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM estimate_items WHERE estimate_id = ? AND unit_price <= 0",
                Integer.class, v.estimateId())).isZero();
        assertThat(jdbc.queryForObject("SELECT heard_text FROM assistant_session WHERE id = ?", String.class, v.id()))
                .as("his words are not kept once they became an estimate").isNull();

        // How many m² of floor — the floor position is priced like the walls (his own catalog) once the number is in.
        String floor = v.questions().get(0).key();
        v = service.answer(master, v.id(), new AssistantAnswerRequest(floor, new BigDecimal("4"), false));
        assertThat(v.positions()).isEqualTo(3);
        assertThat(v.worksTotal()).isEqualByComparingTo("26600"); // + 4 × 900
        // The crane he leaves out — nothing is added for it.
        v = service.answer(master, v.id(), new AssistantAnswerRequest(v.questions().get(0).key(), null, true));
        assertThat(v.questions()).isEmpty();
        assertThat(v.positions()).isEqualTo(3);
    }

    @Test
    void sentAsText_keepsDraft_stampsTheDate_andTheHomeCardMovesOn() {
        UUID master = master(true, 0);
        catalogItem(master, "Укладання плитки", "900");
        AssistantService service = service(BATHROOM);
        AssistantView v = service.start(master, new AssistantStartRequest("Садова 14, ванна…", null));
        assertThat(service.open(master)).hasValueSatisfying(o -> assertThat(o.id()).isEqualTo(v.id()));

        service.toSend(master, v.id());
        String text = service.clientText(master, v.id());
        assertThat(text).startsWith("Добрий день! Ванна, Садова 14:").contains("Разом роботи: 23\u00A0000\u00A0₴.");
        AssistantView done = service.sent(master, v.id(), new AssistantSentRequest("TEXT"));

        assertThat(done.step()).isEqualTo("DONE");
        assertThat(done.seconds()).isNotNull();
        Map<String, Object> estimate = jdbc.queryForMap("SELECT status, text_sent_at FROM estimates WHERE id = ?",
                v.estimateId());
        assertThat(estimate.get("status")).isEqualTo("DRAFT");
        assertThat(estimate.get("text_sent_at")).isNotNull();
        assertThat(service.open(master)).isEmpty();
    }

    @Test
    void tellingTheSameObjectAgain_endsTheRunLeftHalfWay_otherObjectsKeepTheirs() {
        UUID master = master(true, 0);
        catalogItem(master, "Укладання плитки", "900");
        AssistantService service = service(BATHROOM);
        AssistantView first = service.start(master, new AssistantStartRequest("Садова 14, ванна…", null));
        AssistantView again = service.start(master, new AssistantStartRequest("ванна ще раз", first.projectId()));

        assertThat(service.open(master)).hasValueSatisfying(o -> assertThat(o.id()).isEqualTo(again.id()));
        assertThat(jdbc.queryForObject("SELECT dismissed_at IS NOT NULL FROM assistant_session WHERE id = ?",
                Boolean.class, first.id())).isTrue();
    }

    @Test
    void aHeardQuantityIsCorrectedOnItsRow_andTheClientReadsTheWorks() {
        UUID master = master(true, 0);
        catalogItem(master, "Укладання плитки", "900");
        AssistantService service = service(BATHROOM);
        AssistantView v = service.start(master, new AssistantStartRequest("Садова 14, ванна…", null));
        AssistantView.Line tiles = v.lines().stream().filter(l -> l.name().equals("Укладання плитки")).findFirst().orElseThrow();
        assertThat(tiles.quantity()).isEqualByComparingTo("20");
        assertThat(tiles.unitPrice()).isEqualByComparingTo("900");

        v = service.setQuantity(master, v.id(), tiles.itemId(), new BigDecimal("18"));

        assertThat(v.worksTotal()).isEqualByComparingTo("21200"); // 18 × 900 + 20 × 250
        UUID run = v.id();
        UUID stranger = master(true, 0);
        assertThatThrownBy(() -> service.setQuantity(stranger, run, tiles.itemId(), BigDecimal.ONE))
                .isInstanceOf(com.majstr.backend.exception.ResourceNotFoundException.class);
        service.toSend(master, run);
        assertThatThrownBy(() -> service.setQuantity(master, run, tiles.itemId(), BigDecimal.ONE))
                .isInstanceOf(com.majstr.backend.exception.ResourceNotFoundException.class);   // after «Клієнту» the estimate is edited in the estimate
        assertThat(service.clientText(master, run)).contains("• Укладання плитки — 16\u00A0200\u00A0₴");
    }

    @Test
    void anUnconfirmedFreeEmail_waits_withTheWordsKept_andNothingMade() {
        UUID master = master(false, 0);
        AssistantService service = service(BATHROOM);

        AssistantView v = service.start(master, new AssistantStartRequest("Садова 14, ванна…", null));

        assertThat(v.step()).isEqualTo("TELL");
        assertThat(v.waitingEmail()).isTrue();
        assertThat(v.projectId()).isNull();
        assertThat(jdbc.queryForObject("SELECT heard_text FROM assistant_session WHERE id = ?", String.class, v.id()))
                .isEqualTo("Садова 14, ванна…");

        jdbc.update("UPDATE users SET email_verified = true WHERE id = ?", master);
        assertThat(service.run(master, v.id()).step()).isEqualTo("PRICE");
    }

    @Test
    void atTheFreeObjectCap_theLimitIsTheUsualOne_andTheWordsWait() {
        UUID master = master(true, 2);
        AssistantService service = service(BATHROOM);

        assertThatThrownBy(() -> service.start(master, new AssistantStartRequest("Садова 14, ванна…", null)))
                .isInstanceOf(LimitExceededException.class);
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT step, heard_text, project_id FROM assistant_session WHERE owner_id = ?", master);
        assertThat(row.get("step")).isEqualTo("TELL");
        assertThat(row.get("heard_text")).isEqualTo("Садова 14, ванна…");
        assertThat(row.get("project_id")).isNull();
    }

    @Test
    void nothingHeard_keepsTheWords_andMakesNothing() {
        UUID master = master(true, 0);
        AssistantView v = service(new AssistantExtractor.Heard(null, null, null, List.of()))
                .start(master, new AssistantStartRequest("добрий день", null));
        assertThat(v.heardNothing()).isTrue();
        assertThat(v.step()).isEqualTo("TELL");
        assertThat(v.projectId()).isNull();
    }

    @Test
    void aForeignRunIsNotFound() {
        UUID master = master(true, 0);
        catalogItem(master, "Укладання плитки", "900");
        AssistantService service = service(BATHROOM);
        AssistantView v = service.start(master, new AssistantStartRequest("Садова 14, ванна…", null));
        UUID stranger = master(true, 0);
        assertThatThrownBy(() -> service.get(stranger, v.id()))
                .isInstanceOf(com.majstr.backend.exception.ResourceNotFoundException.class);
        // A foreign object is refused by ProjectService's own guard (403, as on every object route) before a word is kept.
        assertThatThrownBy(() -> service.start(stranger, new AssistantStartRequest("x", v.projectId())))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_session WHERE owner_id = ?", Integer.class, stranger))
                .isZero();
    }

    private UUID master(boolean verified, int objectsMade) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, email, email_canonical, password_hash, full_name, referral_code, email_verified,
                                   plan, role, created_at, updated_at, lifetime_project_count)
                VALUES (?, ?, ?, 'x', 'Андрій', ?, ?, 'FREE', 'USER', now(), now(), ?)
                """, id, id + "@t.ua", id + "@t.ua", id.toString().substring(0, 10), verified, objectsMade);
        return id;
    }

    private void catalogItem(UUID owner, String name, String price) {
        jdbc.update("""
                INSERT INTO catalog_items (id, owner_id, name, type, unit, default_price, created_at, trade, source,
                                           sort_order, in_price_list, own_price)
                VALUES (?, ?, ?, 'WORK', 'M2', ?, now(), 'TILING', 'MANUAL', 0, false, true)
                """, UUID.randomUUID(), owner, name, new BigDecimal(price));
    }
}
