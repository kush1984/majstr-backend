package com.majstr.backend.service.ai;

import com.majstr.backend.config.AiFlowsProperties;
import com.majstr.backend.config.AnthropicProperties;
import com.majstr.backend.config.OpenAiProperties;
import com.majstr.backend.exception.AiExtractionException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * The per-call accounting without a database (iteration-assistant-1-ai-calls): every outcome of a flow writes
 * exactly one row with the right status and whose bill it is; usage is read from both providers' answers; the
 * cost formula is the price list's.
 */
class AiCallAccountingTest {

    private final AiCallRecorder recorder = mock(AiCallRecorder.class);

    private JsonExtractor answering(AiUsage usage) {
        return new JsonExtractor() {
            @Override
            public String requestJson(List<AiInput> input, String systemPrompt, Map<String, Object> schema) {
                return "{}";
            }

            @Override
            public AiReply requestReply(List<AiInput> input, String systemPrompt, Map<String, Object> schema) {
                return new AiReply("{}", usage);
            }

            @Override
            public String providerName() {
                return "anthropic:claude-sonnet-5-5";
            }
        };
    }

    private AiExtractors extractors(JsonExtractor extractor, int callsPerHour) {
        return new AiExtractors(new AiFlowsProperties(null, null, null), new AnthropicProperties("", "m", 1),
                new OpenAiProperties("", "m", 1, null), extractor, new AiFlowBudget(callsPerHour), recorder);
    }

    @Test
    void anAnsweredCall_isOneOkRow_withTheProvidersUsage_theImages_andWhoseBillItIs() {
        AiUsage usage = new AiUsage(1200, 300, 5000, 0, BigDecimal.ZERO);
        UUID owner = UUID.randomUUID();
        UUID project = UUID.randomUUID();
        try (var ignored = AiCallContext.open(owner, project, AiCallContext.Actor.CLIENT)) {
            extractors(answering(usage), 10).forFlow(AiFlow.PAYMENT_RECEIPT)
                    .requestJson(AiInput.image("image/jpeg", new byte[] {1}, "read"), "p", Map.of());
        }
        ArgumentCaptor<AiCallRecorder.Call> call = ArgumentCaptor.forClass(AiCallRecorder.Call.class);
        verify(recorder).record(call.capture());
        AiCallRecorder.Call c = call.getValue();
        assertThat(c.status()).isEqualTo(AiCallRecorder.Status.OK);
        assertThat(c.flow()).isEqualTo("PAYMENT_RECEIPT");
        assertThat(c.provider()).isEqualTo("anthropic");
        assertThat(c.model()).isEqualTo("claude-sonnet-5-5");
        assertThat(c.usage()).isEqualTo(usage);
        assertThat(c.imageCount()).isEqualTo(1);
        assertThat(c.caller()).isEqualTo(new AiCallContext.Caller(owner, project, AiCallContext.Actor.CLIENT));
        // The context is gone after the block: the next call is nobody's until someone opens one.
        assertThat(AiCallContext.current().userId()).isNull();
    }

    @Test
    void aFailedCall_andACallTheHourlyCeilingRefused_areRowsToo() {
        JsonExtractor failing = new JsonExtractor() {
            @Override
            public String requestJson(List<AiInput> input, String systemPrompt, Map<String, Object> schema) {
                throw new AiExtractionException("error.ai.unavailable");
            }

            @Override
            public String providerName() {
                return "openai:gpt-5.6";
            }
        };
        AiExtractors extractors = extractors(failing, 1);
        assertThatThrownBy(() -> extractors.forFlow(AiFlow.DICTATION).requestJson(List.of(), "", Map.of()))
                .isInstanceOf(AiExtractionException.class);
        assertThatThrownBy(() -> extractors.forFlow(AiFlow.DICTATION).requestJson(List.of(), "", Map.of()))
                .isInstanceOf(AiExtractionException.class);

        ArgumentCaptor<AiCallRecorder.Call> calls = ArgumentCaptor.forClass(AiCallRecorder.Call.class);
        verify(recorder, times(2)).record(calls.capture());
        assertThat(calls.getAllValues()).extracting(AiCallRecorder.Call::status)
                .containsExactly(AiCallRecorder.Status.ERROR, AiCallRecorder.Status.REFUSED_BY_BUDGET);
        assertThat(calls.getAllValues()).extracting(AiCallRecorder.Call::provider).containsOnly("openai");
    }

    @Test
    void usageIsReadFromBothProviders_cachedTokensNeverCountedTwice() {
        assertThat(AiUsage.fromAnthropic(Map.of("usage", Map.of("input_tokens", 100, "output_tokens", 20,
                "cache_read_input_tokens", 900, "cache_creation_input_tokens", 50))))
                .isEqualTo(new AiUsage(100, 20, 900, 50, BigDecimal.ZERO));
        // OpenAI's input_tokens include the cached ones.
        assertThat(AiUsage.fromOpenAi(Map.of("usage", Map.of("input_tokens", 1000, "output_tokens", 40,
                "input_tokens_details", Map.of("cached_tokens", 600)))))
                .isEqualTo(new AiUsage(400, 40, 600, 0, BigDecimal.ZERO));
        assertThat(AiUsage.fromAnthropic(Map.of())).isEqualTo(AiUsage.NONE);
        assertThat(SpeechToText.usageOf(Map.of("usage", Map.of("type", "duration", "seconds", 12.5))).audioSeconds())
                .isEqualByComparingTo("12.5");
        assertThat(SpeechToText.usageOf(Map.of("usage", Map.of("type", "tokens", "input_tokens", 80,
                "output_tokens", 15)))).isEqualTo(new AiUsage(80, 15, 0, 0, BigDecimal.ZERO));
    }

    @Test
    void costIsThePriceListPerMillionTokens_plusAudioPerMinute() {
        AiCallRecorder.Price price = new AiCallRecorder.Price(new BigDecimal("3"), new BigDecimal("15"),
                new BigDecimal("0.3"), new BigDecimal("3.75"), new BigDecimal("0.006"), Instant.EPOCH);
        // 1M in × 3 + 0.2M out × 15 + 2M cached × 0.3 + 0.1M written × 3.75 + 60 s × 0.006/min
        AiUsage usage = new AiUsage(1_000_000, 200_000, 2_000_000, 100_000, new BigDecimal("60"));
        assertThat(AiCallRecorder.cost(usage, price)).isEqualByComparingTo("6.981");
        assertThat(price.json()).contains("\"inputPerMtok\":3").contains("\"validFrom\":\"1970-01-01T00:00:00Z\"");
    }

    @Test
    void providerNamesSplitIntoProviderAndModel_anUnconfiguredFlowFitsItsColumns() {
        assertThat(AiCallRecorder.providerAndModel("anthropic:claude-haiku-5-5"))
                .containsExactly("anthropic", "claude-haiku-5-5");
        assertThat(AiCallRecorder.providerAndModel("unconfigured (flow model 'anthropic:x' needs ANTHROPIC_API_KEY)"))
                .containsExactly("unconfigured", "none");
        assertThat(AiCallRecorder.providerAndModel(null)).containsExactly("unknown", "unknown");
    }
}
