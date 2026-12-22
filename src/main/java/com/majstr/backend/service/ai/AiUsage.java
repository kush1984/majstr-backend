package com.majstr.backend.service.ai;

import java.math.BigDecimal;
import java.util.Map;

/**
 * What a provider reported a call used (iteration-assistant-1-ai-calls). {@code inputTokens} are the UNcached
 * ones on every provider — Anthropic reports them that way, OpenAI's include the cached part and are reduced
 * here — so one price formula fits both.
 */
public record AiUsage(long inputTokens, long outputTokens, long cachedTokens, long cacheWriteTokens,
                      BigDecimal audioSeconds) {

    public static final AiUsage NONE = new AiUsage(0, 0, 0, 0, BigDecimal.ZERO);

    /** Anthropic Messages: {@code usage.input_tokens} (uncached), cache read / creation separately. */
    static AiUsage fromAnthropic(Map<?, ?> resp) {
        if (resp == null || !(resp.get("usage") instanceof Map<?, ?> u)) return NONE;
        return new AiUsage(num(u.get("input_tokens")), num(u.get("output_tokens")),
                num(u.get("cache_read_input_tokens")), num(u.get("cache_creation_input_tokens")), BigDecimal.ZERO);
    }

    /** OpenAI Responses: {@code usage.input_tokens} INCLUDES {@code input_tokens_details.cached_tokens}. */
    static AiUsage fromOpenAi(Map<?, ?> resp) {
        if (resp == null || !(resp.get("usage") instanceof Map<?, ?> u)) return NONE;
        long input = num(u.get("input_tokens"));
        long cached = u.get("input_tokens_details") instanceof Map<?, ?> d ? num(d.get("cached_tokens")) : 0;
        return new AiUsage(Math.max(0, input - cached), num(u.get("output_tokens")), cached, 0, BigDecimal.ZERO);
    }

    static long num(Object value) {
        return value instanceof Number n ? Math.max(0, n.longValue()) : 0;
    }
}
