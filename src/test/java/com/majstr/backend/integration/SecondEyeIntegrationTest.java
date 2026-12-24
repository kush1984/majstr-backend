package com.majstr.backend.integration;

import com.majstr.backend.dto.AssistantStartRequest;
import com.majstr.backend.dto.AssistantView;
import com.majstr.backend.feature.FeatureNotAvailableException;
import com.majstr.backend.repository.CatalogItemRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.AdminAssistantService;
import com.majstr.backend.service.AssistantService;
import com.majstr.backend.service.DictationRateLimiter;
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
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * «Друге око» on a real database (iteration-assistant-2b): what a bathroom estimate forgot comes from HIS catalog at
 * his price with the floor area; FREE sees the count, the sum and two hints in full, the rest needs PRO; «Так» adds
 * the line, «Лишити» adds nothing; PRO's «Додати все»; «Дешевше за ринок» only on his oblast's 3+-master median;
 * every hint is a row the admin funnel counts.
 */
class SecondEyeIntegrationTest extends IntegrationTestBase {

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
    @Autowired CatalogItemRepository catalogItems;
    @Autowired SecondEyeService secondEye;
    @Autowired com.majstr.backend.service.SketchEstimateService sketch;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired com.majstr.backend.service.AssistantMemoryService memory;
    @Autowired com.majstr.backend.service.CatalogService catalogService;
    @Autowired com.majstr.backend.repository.CatalogItemSynonymRepository synonyms;
    @Autowired com.majstr.backend.service.SampleProjectService sampleProjects;
    @Autowired AdminAssistantService admin;

    /** A bathroom with tiles and a demolition, and nothing else. */
    private static final AssistantExtractor.Heard BATHROOM = new AssistantExtractor.Heard("Ванна, Садова 14", null, null,
            List.of(new DictationExtractor.Spoken("Демонтаж плитки", "м2", new BigDecimal("24"), null, "WORK"),
                    new DictationExtractor.Spoken("Укладання плитки на підлогу", "м2", new BigDecimal("4"), null, "WORK"),
                    new DictationExtractor.Spoken("Укладання плитки на стіни", "м2", new BigDecimal("20"), null, "WORK")));

    /** The owner's live case (2026-12-23): «демонтаж плитки 14 квадратів і монтаж нової» — no room sizes said. */
    private static final AssistantExtractor.Heard NO_SIZES = new AssistantExtractor.Heard("Ванна, Шевченка 20", null, null,
            List.of(new DictationExtractor.Spoken("Демонтаж плитки", "м2", new BigDecimal("14"), null, "WORK"),
                    new DictationExtractor.Spoken("Укладання плитки на стіни", "м2", new BigDecimal("14"), null, "WORK")));

    private AssistantService service() {
        return service(BATHROOM);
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

    @Test
    void free_seesTheCountTheSumAndTwoHints_theRestNeedsPro_andYesAddsTheLine() {
        UUID master = master("FREE");
        AssistantService service = service();
        AssistantView v = service.toCheck(master, service.start(master, new AssistantStartRequest("ванна", null)).id());

        assertThat(v.step()).isEqualTo("CHECK");
        AssistantView.SecondEye eye = v.secondEye();
        assertThat(eye.full()).isFalse();
        assertThat(eye.visible()).hasSize(2);
        assertThat(eye.teasedCount()).isEqualTo(2);
        assertThat(eye.teasedAmount()).isPositive();
        // The two most useful: waterproofing 4 m² × 174 = 696 and debris 1 m³ × 600 = 600 lead protection and cleanup.
        assertThat(eye.visible()).extracting(AssistantView.Hint::title)
                .containsExactly("Нанесення гідроізоляційної мастики у 2 шари", "Винесення та вивезення будівельного сміття");
        assertThat(eye.visible().get(0).quantity()).isEqualByComparingTo("4"); // the floor

        BigDecimal before = v.worksTotal();
        AssistantView.Hint waterproof = eye.visible().get(0);
        v = service.decide(master, v.id(), waterproof.id(), true, new BigDecimal("6"));
        assertThat(v.worksTotal()).isEqualByComparingTo(before.add(new BigDecimal("1044"))); // 6 × 174, his changed quantity
        v = service.decide(master, v.id(), eye.visible().get(1).id(), false, null);
        assertThat(v.worksTotal()).isEqualByComparingTo(before.add(new BigDecimal("1044")));

        UUID teased = jdbc.queryForObject("SELECT id FROM assistant_hint WHERE session_id = ? AND state = 'TEASED' LIMIT 1",
                UUID.class, v.id());
        UUID run = v.id();
        assertThatThrownBy(() -> service.decide(master, run, teased, true, null)).isInstanceOf(FeatureNotAvailableException.class);
        assertThatThrownBy(() -> service.acceptAll(master, run)).isInstanceOf(FeatureNotAvailableException.class);

        assertThat(jdbc.queryForList("SELECT state FROM assistant_hint WHERE session_id = ? ORDER BY state", String.class, run))
                .containsExactly("ACCEPTED", "REJECTED", "TEASED", "TEASED");
    }

    @Test
    void pro_seesEveryHint_andAddsThemAll() {
        UUID master = master("PRO");
        AssistantService service = service();
        AssistantView v = service.toCheck(master, service.start(master, new AssistantStartRequest("ванна", null)).id());
        assertThat(v.secondEye().full()).isTrue();
        assertThat(v.secondEye().visible()).hasSize(4);
        assertThat(v.secondEye().teasedCount()).isZero();
        int before = v.positions();

        v = service.acceptAll(master, v.id());

        assertThat(v.positions()).isEqualTo(before + 4);
        assertThat(service.toSend(master, v.id()).step()).isEqualTo("SEND");
    }

    @Test
    void noRoomSizes_groutAndPrimerTakeTheTileArea_theFloorIsAskedNotGuessed_andAddAllLeavesItOpen() {
        UUID master = master("PRO");
        item(master, "Затирання швів від 3 мм цементною сумішшю", "M2", "174");
        item(master, "Ґрунтування поверхні", "M2", "43");
        AssistantService service = service(NO_SIZES);
        AssistantView v = service.toCheck(master, service.start(master, new AssistantStartRequest("ванна", null)).id());

        var byTitle = new java.util.HashMap<String, AssistantView.Hint>();
        v.secondEye().visible().forEach(h -> byTitle.put(h.title(), h));
        assertThat(byTitle.get("Затирання швів від 3 мм цементною сумішшю").quantity()).isEqualByComparingTo("14");
        assertThat(byTitle.get("Ґрунтування поверхні").quantity()).isEqualByComparingTo("14");
        assertThat(byTitle.get("Винесення та вивезення будівельного сміття").quantity()).isEqualByComparingTo("1");
        AssistantView.Hint waterproof = byTitle.get("Нанесення гідроізоляційної мастики у 2 шари");
        assertThat(waterproof.quantity()).isNull();                 // the floor was not said: asked on the card
        assertThat(waterproof.price()).isEqualByComparingTo("174"); // so the card can count his number
        assertThat(byTitle.get("Захист підлоги картоном").quantity()).isNull();

        UUID run = v.id();
        assertThatThrownBy(() -> service.decide(master, run, waterproof.id(), true, null))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        int before = v.positions();
        v = service.acceptAll(master, run);
        assertThat(v.positions()).isEqualTo(before + 3);            // grout, primer, debris — never a guessed floor
        assertThat(jdbc.queryForList("SELECT title FROM assistant_hint WHERE session_id = ? AND state = 'SHOWN' ORDER BY title",
                String.class, run)).containsExactly("Захист підлоги картоном", "Нанесення гідроізоляційної мастики у 2 шари",
                "Прибирання приміщення після робіт");
        v = service.decide(master, run, waterproof.id(), true, new BigDecimal("5"));
        assertThat(v.positions()).isEqualTo(before + 4);
    }

    @Test
    void cheaperThanHisOblast_onlyOnA3MasterMedian_andYesSetsTheMedian() {
        UUID master = master("PRO");
        jdbc.update("UPDATE users SET region = 'LVIV' WHERE id = ?", master);
        jdbc.update("""
                INSERT INTO regional_price (id, region, name_key, sample_name, item_type, unit, median_price, masters_count,
                                            min_price, max_price, computed_at)
                VALUES (?, 'LVIV', ?, 'Укладання плитки на підлогу', 'WORK', 'M2', 1200, 5, 900, 1500, now())
                ON CONFLICT DO NOTHING
                """, UUID.randomUUID(), CatalogNameKey.of("Укладання плитки на підлогу"));
        AssistantService service = service();
        AssistantView v = service.toCheck(master, service.start(master, new AssistantStartRequest("ванна", null)).id());

        AssistantView.Hint cheap = v.secondEye().visible().stream().filter(h -> h.kind().equals("CHEAP")).findFirst().orElseThrow();
        assertThat(cheap.detail()).contains("950\u00A0₴").contains("1\u00A0200\u00A0₴").contains("5 майстрів");
        assertThat(cheap.amount()).isEqualByComparingTo("1000"); // (1200 − 950) × 4
        BigDecimal before = v.worksTotal();
        v = service.decide(master, v.id(), cheap.id(), true, null);
        assertThat(v.worksTotal()).isEqualByComparingTo(before.add(new BigDecimal("1000")));
    }

    @Test
    void theAdminFunnelCountsTheRunAndItsHints() {
        AdminAssistantService.Funnel before = admin.funnel(30);
        UUID master = master("FREE");
        AssistantService service = service();
        AssistantView v = service.toCheck(master, service.start(master, new AssistantStartRequest("ванна", null)).id());
        service.toSend(master, v.id());
        service.sent(master, v.id(), new com.majstr.backend.dto.AssistantSentRequest("TEXT"));

        AdminAssistantService.Funnel after = admin.funnel(30);
        assertThat(after.started()).isEqualTo(before.started() + 1);
        assertThat(after.checked()).isEqualTo(before.checked() + 1);
        assertThat(after.sent()).isEqualTo(before.sent() + 1);
        assertThat(after.medianSeconds()).isNotNull();
        assertThat(after.hints().get("FORGOT").getOrDefault("TEASED", 0L))
                .isGreaterThan(before.hints().get("FORGOT").getOrDefault("TEASED", 0L));
    }

    private UUID master(String plan) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, email, email_canonical, password_hash, full_name, referral_code, email_verified,
                                   plan, role, created_at, updated_at, lifetime_project_count, plan_expires_at)
                VALUES (?, ?, ?, 'x', 'Андрій', ?, true, ?, 'USER', now(), now(), 0, NULL)
                """, id, id + "@t.ua", id + "@t.ua", id.toString().substring(0, 10), plan);
        item(id, "Демонтаж плитки", "M2", "250");
        item(id, "Укладання плитки на підлогу", "M2", "950");
        item(id, "Укладання плитки на стіни", "M2", "950");
        item(id, "Захист підлоги картоном", "M2", "30");
        item(id, "Прибирання приміщення після робіт", "M2", "40");
        item(id, "Нанесення гідроізоляційної мастики у 2 шари", "M2", "174");
        item(id, "Винесення та вивезення будівельного сміття", "M3", "600");
        return id;
    }

    private void item(UUID owner, String name, String unit, String price) {
        jdbc.update("""
                INSERT INTO catalog_items (id, owner_id, name, type, unit, default_price, created_at, trade, source,
                                           sort_order, in_price_list, own_price)
                VALUES (?, ?, ?, 'WORK', ?, ?, now(), 'TILING', 'MANUAL', 0, false, true)
                """, UUID.randomUUID(), owner, name, unit, new BigDecimal(price));
    }
}
