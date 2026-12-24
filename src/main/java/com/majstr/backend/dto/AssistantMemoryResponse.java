package com.majstr.backend.dto;

import java.util.List;
import java.util.UUID;

/**
 * «Я → Помічник запам'ятав» (iteration-assistant-6): what «Помічник» keeps about him, and nothing else.
 *
 * @param words his wordings and the row of his catalog each one means («Ваші слова», ✕ deletes)
 * @param muted hints he answered «Лишити» three times in a row («Більше не раджу», «Повернути»)
 */
public record AssistantMemoryResponse(List<Word> words, List<Muted> muted) {

    public record Word(UUID id, String spoken, String itemName) {}

    /** {@code kind} FORGOT (by rule, {@code label} = the work it offers) or CHEAP (by the work's name). */
    public record Muted(UUID id, String kind, String label) {}
}
