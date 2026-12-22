package com.majstr.backend.integration;

import com.majstr.backend.dto.AdminAiCalls;
import com.majstr.backend.dto.AiModelPriceRequest;
import com.majstr.backend.dto.AiSettingsRequest;
import com.majstr.backend.security.JwtService;
import com.majstr.backend.service.AdminAiCallService;
import com.majstr.backend.service.ai.AiCallContext;
import com.majstr.backend.service.ai.AiCallRecorder;
import com.majstr.backend.service.ai.AiExtractors;
import com.majstr.backend.service.ai.AiFlow;
import com.majstr.backend.service.ai.AiUsage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The per-call accounting on a real database (iteration-assistant-1-ai-calls): a call is written with its cost at
 * the price of the day and whose bill it is; a model with no price is written without a cost; the admin screen
 * adds up only masters in its per-master table; the table holds counters and never a word of what was sent.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AiCallIntegrationTest extends IntegrationTestBase {

    @Autowired JdbcTemplate jdbc;
    @Autowired AiCallRecorder recorder;
    @Autowired AiExtractors extractors;
    @Autowired AdminAiCallService admin;
    @Autowired JwtService jwtService;
    @Autowired Environment env;

    @Test
    void aCallIsWrittenAtThePriceOfTheDay_andAModelWithoutAPriceIsWrittenWithoutACost() {
        UUID master = user("USER");
        String model = "test-model-" + UUID.randomUUID().toString().substring(0, 8);
        price(model, Instant.now().minus(10, ChronoUnit.DAYS), "3", "15");
        price(model, Instant.now().plus(10, ChronoUnit.DAYS), "300", "1500"); // not yet valid

        recorder.record(call(master, model, new AiUsage(1_000_000, 100_000, 0, 0, BigDecimal.ZERO)));
        recorder.record(call(master, "no-price-" + model, new AiUsage(500, 50, 0, 0, BigDecimal.ZERO)));

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT model, cost_usd, price_snapshot::text AS snap, actor FROM ai_call WHERE user_id = ? ORDER BY model",
                master);
        assertThat(rows).hasSize(2);
        Map<String, Object> priced = rows.stream().filter(r -> model.equals(r.get("model"))).findFirst().orElseThrow();
        assertThat((BigDecimal) priced.get("cost_usd")).isEqualByComparingTo("4.5"); // 1M × 3 + 0.1M × 15
        assertThat((String) priced.get("snap")).contains("\"inputPerMtok\": 3");
        Map<String, Object> unpriced = rows.stream().filter(r -> !model.equals(r.get("model"))).findFirst().orElseThrow();
        assertThat(unpriced.get("cost_usd")).isNull();
        assertThat(unpriced.get("snap")).isNull();
    }

    @Test
    void aRealFlowCall_writesItsRow_onTheBillOfTheContextItRanIn() {
        UUID owner = user("USER");
        UUID project = project(owner);
        // No key in tests: the flow fails — and that failure is a row too, on the owner's bill.
        try (var ignored = AiCallContext.open(owner, project, AiCallContext.Actor.CLIENT)) {
            assertThatThrownBy(() -> extractors.forFlow(AiFlow.PAYMENT_RECEIPT).requestJson(List.of(), "p", Map.of()))
                    .isInstanceOf(RuntimeException.class);
        }
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT flow, actor, status, project_id, provider FROM ai_call WHERE user_id = ?", owner);
        assertThat(row.get("flow")).isEqualTo("PAYMENT_RECEIPT");
        assertThat(row.get("actor")).isEqualTo("CLIENT");
        assertThat(row.get("status")).isEqualTo("ERROR");
        assertThat(row.get("project_id")).isEqualTo(project);
    }

    @Test
    void theAdminScreen_countsOnlyMastersPerMaster_setsTheirPaymentAgainstTheirAiCost_andRedFlagsALoss() {
        String model = "screen-model-" + UUID.randomUUID().toString().substring(0, 8);
        price(model, Instant.now().minus(1, ChronoUnit.DAYS), "1000", "0"); // $1 per 1000 input tokens
        UUID loss = user("USER");
        UUID payer = user("USER");
        UUID anAdmin = user("ADMIN");
        recorder.record(call(loss, model, new AiUsage(10_000, 0, 0, 0, BigDecimal.ZERO)));   // $10
        recorder.record(call(payer, model, new AiUsage(1_000, 0, 0, 0, BigDecimal.ZERO)));   // $1
        recorder.record(call(anAdmin, model, new AiUsage(1_000, 0, 0, 0, BigDecimal.ZERO)));
        jdbc.update("""
                INSERT INTO payments (id, user_id, provider, amount, ccy, status, plan, days, created_at, paid_at)
                VALUES (?, ?, 'MONOBANK', 299, 980, 'SUCCESS', 'PRO', 30, now(), now())
                """, UUID.randomUUID(), payer);
        admin.setRate(new AiSettingsRequest(new BigDecimal("40")));

        List<AdminAiCalls.Master> masters = admin.masters(30);
        assertThat(masters).extracting(AdminAiCalls.Master::userId).contains(loss, payer).doesNotContain(anAdmin);
        AdminAiCalls.Master lossRow = masters.stream().filter(m -> m.userId().equals(loss)).findFirst().orElseThrow();
        assertThat(lossRow.costUah()).isEqualByComparingTo("400.00");
        assertThat(lossRow.aiAbovePaid()).isTrue();
        AdminAiCalls.Master payerRow = masters.stream().filter(m -> m.userId().equals(payer)).findFirst().orElseThrow();
        assertThat(payerRow.paidUah()).isEqualByComparingTo("299.00");
        assertThat(payerRow.marginUah()).isEqualByComparingTo("259.00");
        assertThat(payerRow.aiAbovePaid()).isFalse();

        AdminAiCalls.Summary summary = admin.summary(7);
        assertThat(summary.usdUah()).isEqualByComparingTo("40");
        assertThat(summary.daily()).hasSize(7);
        assertThat(summary.byModel()).extracting(AdminAiCalls.Group::key).contains("anthropic:" + model);
        assertThat(admin.calls(loss, 30)).singleElement().satisfies(c -> {
            assertThat(c.flow()).isEqualTo("DICTATION");
            assertThat(c.costUah()).isEqualByComparingTo("400.00");
        });
        admin.setRate(new AiSettingsRequest(new BigDecimal("42")));
    }

    @Test
    void aPriceIsANewRow_theSameModelAndMomentTwiceIsRefused() {
        String model = "row-model-" + UUID.randomUUID().toString().substring(0, 8);
        Instant at = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        AiModelPriceRequest req = new AiModelPriceRequest("Anthropic", model, BigDecimal.ONE, BigDecimal.TEN,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, at, "list price");
        AdminAiCalls.Price added = admin.addPrice(req);
        assertThat(added.provider()).isEqualTo("anthropic");
        assertThat(added.validFrom()).isEqualTo(at);
        assertThatThrownBy(() -> admin.addPrice(req)).isInstanceOf(ResponseStatusException.class);
        assertThat(admin.prices()).extracting(AdminAiCalls.Price::model).contains(model);
    }

    @Test
    void theTableHoldsCountersOnly_neverWhatWasSentOrHeard() {
        List<String> columns = jdbc.queryForList(
                "SELECT column_name FROM information_schema.columns WHERE table_name = 'ai_call'", String.class);
        assertThat(Set.copyOf(columns)).isEqualTo(Set.of("id", "user_id", "actor", "flow", "provider", "model",
                "input_tokens", "output_tokens", "cached_tokens", "cache_write_tokens", "audio_seconds", "image_count",
                "cost_usd", "price_snapshot", "duration_ms", "status", "retries", "project_id", "created_at"));
    }

    @Test
    void theScreenIsForTheAdminOnly() throws Exception {
        UUID master = user("USER");
        String token = jwtService.generateAccessToken(master, master + "@t.ua");
        assertThat(get("/api/admin/ai-calls/summary", null)).isEqualTo(401);
        assertThat(get("/api/admin/ai-calls/summary", token)).isEqualTo(403);
        UUID anAdmin = user("ADMIN");
        assertThat(get("/api/admin/ai-calls/summary?days=7", jwtService.generateAccessToken(anAdmin, anAdmin + "@t.ua")))
                .isEqualTo(200);
    }

    private AiCallRecorder.Call call(UUID userId, String model, AiUsage usage) {
        return new AiCallRecorder.Call(new AiCallContext.Caller(userId, null, AiCallContext.Actor.MASTER), "DICTATION",
                "anthropic", model, usage, 0, 1200, AiCallRecorder.Status.OK, 0);
    }

    private void price(String model, Instant validFrom, String input, String output) {
        jdbc.update("""
                INSERT INTO ai_model_price (id, provider, model, input_per_mtok, output_per_mtok, valid_from)
                VALUES (?, 'anthropic', ?, ?, ?, ?)
                """, UUID.randomUUID(), model, new BigDecimal(input), new BigDecimal(output), Timestamp.from(validFrom));
    }

    private UUID user(String role) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, email, email_canonical, password_hash, full_name, referral_code, email_verified,
                                   plan, role, created_at, updated_at)
                VALUES (?, ?, ?, 'x', 'Петро', ?, true, 'FREE', ?, now(), now())
                """, id, id + "@t.ua", id + "@t.ua", id.toString().substring(0, 10), role);
        return id;
    }

    private UUID project(UUID owner) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, owner_id, name, status, created_at, updated_at) VALUES (?, ?, 'Ванна', 'DRAFT', now(), now())",
                id, owner);
        return id;
    }

    private int get(String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + env.getProperty("local.server.port") + path));
        if (token != null) b.header("Authorization", "Bearer " + token);
        return HttpClient.newHttpClient().send(b.GET().build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
