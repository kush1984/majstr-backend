package com.majstr.backend.integration;

import com.majstr.backend.dto.AssistantStartRequest;
import com.majstr.backend.dto.AssistantView;
import com.majstr.backend.dto.ProjectRequest;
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
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * «Помічник» never makes an object he did not ask for (owner's fixes, 2026-12-23): a heard address that is one of
 * his live objects is ASKED («Додати в «Садова 14» чи новий об'єкт?») before any object or FREE slot is used; the
 * sample and a cancelled object are never offered; a view-only object is offered marked as such. A run is started
 * idempotently under the id the phone made, claimed atomically before the model is called, and a retry after a
 * partial failure goes on with the estimate already made.
 */
class AssistantProjectChoiceIntegrationTest extends IntegrationTestBase {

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

    private static final AssistantExtractor.Heard SADOVA = new AssistantExtractor.Heard("Ванна", "вул. Садова 14", null,
            List.of(new DictationExtractor.Spoken("укладання плитки", "м2", new BigDecimal("20"), null, "WORK")));

    private final AtomicInteger modelCalls = new AtomicInteger();

    private AssistantService service(AssistantExtractor.Heard heard) {
        AssistantExtractor fake = new AssistantExtractor(extractors, objectMapper, dictationExtractor) {
            @Override
            public Heard extract(String text, List<String> catalog) {
                modelCalls.incrementAndGet();
                return heard;
            }
        };
        return new AssistantService(jdbc, objectMapper, fake, dictation, priceHints, projects, estimates, users,
                aiAccess, rateLimiter, catalogItems, secondEye, sketch, transactions, memory, catalogService, synonyms,
                sampleProjects);
    }

    @Test
    void aHeardAddressThatIsHisObject_isAsked_beforeAnyObjectOrSlot_thenGoesIntoIt() {
        UUID master = master("FREE");
        catalogItem(master, "Укладання плитки", "900");
        UUID sadova = projects.create(new ProjectRequest("Квартира, Садова 14", null, null, null), master).id();
        int slotsBefore = lifetimeObjects(master);
        AssistantService service = service(SADOVA);

        AssistantView v = service.start(master, new AssistantStartRequest("Садова 14, ванна…", null));

        assertThat(v.step()).isEqualTo("TELL");
        assertThat(v.estimateId()).isNull();
        assertThat(v.choices()).extracting(AssistantView.Choice::projectId).containsExactly(sadova);
        assertThat(objects(master)).isEqualTo(1);
        assertThat(lifetimeObjects(master)).isEqualTo(slotsBefore);

        v = service.chooseProject(master, v.id(), sadova);

        assertThat(v.step()).isEqualTo("PRICE");
        assertThat(v.projectId()).isEqualTo(sadova);
        assertThat(v.worksTotal()).isEqualByComparingTo("18000");
        assertThat(objects(master)).isEqualTo(1);
        assertThat(modelCalls.get()).as("the choice never reads the words again").isEqualTo(1);
    }

    @Test
    void aNewObjectAfterAll_isMadeFromWhatWasHeard() {
        UUID master = master("PRO");
        catalogItem(master, "Укладання плитки", "900");
        projects.create(new ProjectRequest("Квартира, Садова 14", null, null, null), master);
        AssistantService service = service(SADOVA);
        AssistantView v = service.start(master, new AssistantStartRequest("Садова 14, ванна…", null));

        v = service.chooseProject(master, v.id(), null);

        assertThat(v.step()).isEqualTo("PRICE");
        assertThat(v.projectName()).isEqualTo("Ванна");
        assertThat(objects(master)).isEqualTo(2);
    }

    @Test
    void theSampleAndACancelledObject_areNeverOffered_aViewOnlyOneIsMarked() {
        UUID master = master("PRO");
        catalogItem(master, "Укладання плитки", "900");
        UUID sample = projects.create(new ProjectRequest("Садова 14", null, null, null), master).id();
        jdbc.update("UPDATE projects SET sample = true WHERE id = ?", sample);
        UUID cancelled = projects.create(new ProjectRequest("Садова 14, кухня", null, null, null), master).id();
        jdbc.update("UPDATE projects SET status = 'CANCELLED' WHERE id = ?", cancelled);
        AssistantService service = service(SADOVA);

        AssistantView v = service.start(master, new AssistantStartRequest("Садова 14, ванна…", null));

        assertThat(v.step()).as("nothing to choose — a new object, as before").isEqualTo("PRICE");
        assertThat(v.projectId()).isNotIn(sample, cancelled);

        UUID free = master("FREE");
        catalogItem(free, "Укладання плитки", "900");
        UUID locked = projects.create(new ProjectRequest("Садова 14", null, null, null), free).id();
        jdbc.update("UPDATE projects SET counts_in_cap = false WHERE id = ?", locked);
        AssistantView asked = service.start(free, new AssistantStartRequest("Садова 14, ванна…", null));
        assertThat(asked.choices()).singleElement().satisfies(c -> {
            assertThat(c.projectId()).isEqualTo(locked);
            assertThat(c.readOnly()).isTrue();
        });
    }

    @Test
    void theSameAttemptTwice_isOneRunAndOneEstimate() {
        UUID master = master("PRO");
        catalogItem(master, "Укладання плитки", "900");
        AssistantService service = service(new AssistantExtractor.Heard("Ванна", "Липова 3", null, SADOVA.items()));
        UUID attempt = UUID.randomUUID();

        AssistantView first = service.start(master, new AssistantStartRequest("Липова 3, ванна…", null, attempt));
        AssistantView again = service.start(master, new AssistantStartRequest("Липова 3, ванна…", null, attempt));

        assertThat(first.id()).isEqualTo(attempt);
        assertThat(again.id()).isEqualTo(attempt);
        assertThat(again.estimateId()).isEqualTo(first.estimateId());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assistant_session WHERE owner_id = ?", Long.class, master))
                .isEqualTo(1);
        assertThat(modelCalls.get()).isEqualTo(1);
        // Someone else's id is not his.
        UUID other = master("PRO");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.start(other,
                new AssistantStartRequest("x", null, attempt)))
                .isInstanceOf(com.majstr.backend.exception.ResourceNotFoundException.class);
    }

    @Test
    void aRunAlreadyClaimed_isNotRunTwice_andAnExpiredClaimIsTakenOver() {
        UUID master = master("PRO");
        catalogItem(master, "Укладання плитки", "900");
        AssistantService service = service(new AssistantExtractor.Heard("Ванна", "Липова 3", null, SADOVA.items()));
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO assistant_session (id, owner_id, step, heard_text, claimed_until)
                VALUES (?, ?, 'TELL', 'Липова 3, ванна', now() + interval '1 minute')
                """, id, master);

        AssistantView v = service.run(master, id);

        assertThat(v.busy()).isTrue();
        assertThat(modelCalls.get()).isZero();
        assertThat(v.estimateId()).isNull();

        jdbc.update("UPDATE assistant_session SET claimed_until = now() - interval '1 minute' WHERE id = ?", id);
        v = service.run(master, id);
        assertThat(v.step()).isEqualTo("PRICE");
        assertThat(v.busy()).isFalse();
    }

    @Test
    void aRetryAfterAPartialFailure_goesOnWithTheEstimateAlreadyMade() {
        UUID master = master("PRO");
        catalogItem(master, "Укладання плитки", "900");
        UUID project = projects.create(new ProjectRequest("Липова 3", null, null, null), master).id();
        UUID made = estimates.createForProject(project, new com.majstr.backend.dto.EstimateCreateRequest(null, null, null),
                master).id();
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO assistant_session (id, owner_id, project_id, estimate_id, step, heard_text)
                VALUES (?, ?, ?, ?, 'TELL', 'ванна')
                """, id, master, project, made);
        AssistantService service = service(SADOVA);

        AssistantView v = service.run(master, id);

        assertThat(v.step()).isEqualTo("PRICE");
        assertThat(v.estimateId()).isEqualTo(made);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM estimates WHERE project_id = ?", Long.class, project))
                .isEqualTo(1);
        assertThat(v.worksTotal()).isEqualByComparingTo("18000");
    }

    // ---- fixture ---------------------------------------------------------------------------------------------------

    private int objects(UUID master) {
        return jdbc.queryForObject("SELECT count(*) FROM projects WHERE owner_id = ?", Integer.class, master);
    }

    private int lifetimeObjects(UUID master) {
        return jdbc.queryForObject("SELECT lifetime_project_count FROM users WHERE id = ?", Integer.class, master);
    }

    private UUID master(String plan) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, email, email_canonical, password_hash, full_name, referral_code, email_verified,
                                   plan, role, created_at, updated_at, lifetime_project_count, plan_expires_at)
                VALUES (?, ?, ?, 'x', 'Андрій', ?, true, ?, 'USER', now(), now(), 0, NULL)
                """, id, id + "@t.ua", id + "@t.ua", id.toString().substring(0, 10), plan);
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
