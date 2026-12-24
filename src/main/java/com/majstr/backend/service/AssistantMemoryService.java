package com.majstr.backend.service;

import com.majstr.backend.dto.AssistantMemoryResponse;
import com.majstr.backend.dto.EstimateItemResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * What «Помічник» keeps about a master (iteration-assistant-6) — nothing learned silently, no model trained:
 * <ul>
 *   <li>his heard words per line of a run ({@code assistant_session.line_words}), so «Це не та робота» can teach the
 *       pair «слова → позиція»; cleared when the price is sent, put away, or after 30 days;</li>
 *   <li>the lines as «Помічник» made them ({@code composed}), compared with the estimate when it is sent — only the
 *       counters stay ({@code assistant_quality});</li>
 *   <li>«Я → Помічник запам'ятав»: his taught words ({@code catalog_item_synonym}) and the hints he no longer wants
 *       ({@code assistant_hint_mute}), each removable by him.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class AssistantMemoryService {

    private static final TypeReference<Map<String, String>> WORDS = new TypeReference<>() {};
    private static final TypeReference<List<Composed>> COMPOSED = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    /**
     * One line as «Помічник» made it. {@code replaced} — he corrected it with «Це не та робота» (a question resolved from
     * his catalog, a line swapped for another row); {@code key} — the question it is waiting as (another unit, a row with
     * no price, a question resolved from the catalog but still asking a number): {@code itemId} is null until answered.
     * {@code name} null = there was no line before (a question).
     */
    public record Composed(UUID itemId, String name, BigDecimal quantity, Boolean replaced, String key) {
        public Composed(UUID itemId, String name, BigDecimal quantity) {
            this(itemId, name, quantity, null, null);
        }

        boolean isReplaced() {
            return Boolean.TRUE.equals(replaced);
        }
    }

    /** What became of «Помічник»'s lines by the time the price was sent. */
    public record Counts(int unchanged, int quantityChanged, int replaced, int deleted, int added) {}

    // ---- his words per line ---------------------------------------------------------------------------------

    /** His words by line id (or question key) of this run. */
    public Map<String, String> words(UUID sessionId) {
        List<String> raw = jdbc.queryForList("SELECT line_words::text FROM assistant_session WHERE id = ?", String.class,
                sessionId);
        if (raw.isEmpty() || raw.get(0) == null) return new LinkedHashMap<>();
        return new LinkedHashMap<>(objectMapper.readValue(raw.get(0), WORDS));
    }

    /** Adds (or replaces) words under these keys; a null value removes the key. */
    public void putWords(UUID sessionId, Map<String, String> changes) {
        if (changes.isEmpty()) return;
        Map<String, String> words = words(sessionId);
        changes.forEach((k, v) -> {
            if (v == null) words.remove(k);
            else words.put(k, v);
        });
        jdbc.update("UPDATE assistant_session SET line_words = CAST(? AS jsonb) WHERE id = ?",
                words.isEmpty() ? null : objectMapper.writeValueAsString(words), sessionId);
    }

    /** The words move with the position: a question answered becomes a line, a line replaced becomes a question. */
    public void moveWords(UUID sessionId, String from, String to) {
        Map<String, String> words = words(sessionId);
        String w = words.remove(from);
        if (w == null) return;
        Map<String, String> changes = new LinkedHashMap<>();
        changes.put(from, null);
        changes.put(to, w);
        putWords(sessionId, changes);
    }

    // ---- the lines as «Помічник» made them --------------------------------------------------------------------

    public List<Composed> composed(UUID sessionId) {
        List<String> raw = jdbc.queryForList("SELECT composed::text FROM assistant_session WHERE id = ?", String.class,
                sessionId);
        if (raw.isEmpty() || raw.get(0) == null) return new ArrayList<>();
        return new ArrayList<>(objectMapper.readValue(raw.get(0), COMPOSED));
    }

    /** These lines join what «Помічник» made (a placed run, an answered question, an accepted hint). */
    public void compose(UUID sessionId, List<EstimateItemResponse> items) {
        compose(sessionId, items, null);
    }

    /**
     * The same; {@code key} — the question these lines answered: a line waiting under that key (a correction) takes the
     * first line and stays «replaced», nothing new is added for it.
     */
    public void compose(UUID sessionId, List<EstimateItemResponse> items, String key) {
        if (items.isEmpty()) return;
        List<Composed> composed = composed(sessionId);
        List<EstimateItemResponse> rest = new ArrayList<>(items);
        if (key != null) {
            for (int i = 0; i < composed.size(); i++) {
                Composed c = composed.get(i);
                if (key.equals(c.key()) && c.itemId() == null) {
                    EstimateItemResponse first = rest.remove(0);
                    // the line as it was made stays (a replaced line is counted as replaced, whatever its quantity),
                    // so «Скасувати» can put back exactly that
                    composed.set(i, new Composed(first.id(), c.name(), c.quantity(), c.replaced(), key));
                    break;
                }
            }
        }
        for (EstimateItemResponse i : rest) {
            composed.removeIf(c -> i.id().equals(c.itemId()));
            composed.add(new Composed(i.id(), i.name(), i.quantity()));
        }
        writeComposed(sessionId, composed);
    }

    /** An accepted «Не сходиться» set this quantity: it is «Помічник»'s figure, not his correction. */
    public void recompose(UUID sessionId, UUID itemId, BigDecimal quantity) {
        List<Composed> composed = composed(sessionId);
        if (composed.stream().noneMatch(c -> itemId.equals(c.itemId()))) return;
        composed.replaceAll(c -> itemId.equals(c.itemId()) ? new Composed(itemId, c.name(), quantity, c.replaced(), c.key()) : c);
        writeComposed(sessionId, composed);
    }

    /** «Це не та робота» on a line that stays a line (same unit, his price): one correction. */
    public void markReplaced(UUID sessionId, UUID itemId) {
        List<Composed> composed = composed(sessionId);
        composed.replaceAll(c -> itemId.equals(c.itemId()) ? new Composed(itemId, c.name(), c.quantity(), true, c.key()) : c);
        writeComposed(sessionId, composed);
    }

    /** The line became a question under {@code key} (another unit, a row with no price): still one correction. */
    public void waitAsQuestion(UUID sessionId, UUID itemId, String key) {
        List<Composed> composed = composed(sessionId);
        composed.replaceAll(c -> itemId.equals(c.itemId()) ? new Composed(null, c.name(), c.quantity(), true, key) : c);
        writeComposed(sessionId, composed);
    }

    /** A question resolved from his catalog: whatever it becomes is a correction. A key already waiting is kept. */
    public void questionReplaced(UUID sessionId, String key) {
        List<Composed> composed = composed(sessionId);
        if (composed.stream().anyMatch(c -> key.equals(c.key()))) return;
        composed.add(new Composed(null, null, null, true, key));
        writeComposed(sessionId, composed);
    }

    /** «Не треба» on a waiting correction: a question that never was a line is nothing; a line that was is deleted. */
    public void skipped(UUID sessionId, String key) {
        List<Composed> composed = composed(sessionId);
        composed.removeIf(c -> key.equals(c.key()) && c.name() == null);
        composed.replaceAll(c -> key.equals(c.key()) ? new Composed(null, c.name(), c.quantity(), false, key) : c);
        writeComposed(sessionId, composed);
    }

    /**
     * «Скасувати» a line's correction: the line «Помічник» made, as it was — under {@code lineId} (the same row, or the
     * one put back) — counted as made, not as corrected.
     */
    public void lineRestored(UUID sessionId, UUID oldItemId, String key, UUID lineId) {
        List<Composed> composed = composed(sessionId);
        composed.replaceAll(c -> (key != null ? key.equals(c.key()) : oldItemId.equals(c.itemId()))
                ? new Composed(lineId, c.name(), c.quantity()) : c);
        writeComposed(sessionId, composed);
    }

    /** «Скасувати» a question's correction: the question as it was — nothing of it is a line «Помічник» made. */
    public void questionRestored(UUID sessionId, String key) {
        List<Composed> composed = composed(sessionId);
        composed.removeIf(c -> key.equals(c.key()) && c.name() == null);
        composed.replaceAll(c -> key.equals(c.key()) ? new Composed(null, c.name(), c.quantity(), true, key) : c);
        writeComposed(sessionId, composed);
    }

    private void writeComposed(UUID sessionId, List<Composed> composed) {
        jdbc.update("UPDATE assistant_session SET composed = CAST(? AS jsonb) WHERE id = ?",
                objectMapper.writeValueAsString(composed), sessionId);
    }

    /** The estimate as sent against the lines «Помічник» made — by line id; a different name = replaced. */
    static Counts compare(List<Composed> composed, List<EstimateItemResponse> sent) {
        Map<UUID, EstimateItemResponse> now = new LinkedHashMap<>();
        for (EstimateItemResponse i : sent) now.put(i.id(), i);
        int unchanged = 0, quantity = 0, replaced = 0, deleted = 0;
        for (Composed c : composed) {
            if (c.itemId() == null) {
                // still a question: a correction he made; a line he left out is deleted
                if (c.isReplaced()) replaced++;
                else deleted++;
                continue;
            }
            EstimateItemResponse i = now.remove(c.itemId());
            if (i == null) deleted++;
            else if (c.isReplaced() || !Objects.equals(c.name(), i.name())) replaced++;
            else if (c.quantity() != null && i.quantity() != null && c.quantity().compareTo(i.quantity()) != 0) quantity++;
            else unchanged++;
        }
        return new Counts(unchanged, quantity, replaced, deleted, now.size());
    }

    /**
     * The price was sent: the counters are kept (once per run), his words, the composed lines and the undo are not.
     * A run on the training sample keeps no counters.
     */
    public void sent(UUID ownerId, UUID sessionId, boolean sample, List<EstimateItemResponse> estimate, int skipped) {
        List<Composed> composed = composed(sessionId);
        if (!sample && !composed.isEmpty()) {
            Counts c = compare(composed, estimate);
            jdbc.update("""
                    INSERT INTO assistant_quality (id, owner_id, session_id, unchanged, quantity_changed, replaced, deleted,
                                                   added, skipped)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (session_id) DO NOTHING
                    """, UUID.randomUUID(), ownerId, sessionId, c.unchanged(), c.quantityChanged(), c.replaced(),
                    c.deleted(), c.added(), skipped);
        }
        forget(sessionId);
    }

    /** His words, the composed lines and the undo of a run are dropped (sent, put away, 30 days). */
    public void forget(UUID sessionId) {
        jdbc.update("UPDATE assistant_session SET line_words = NULL, composed = NULL, undo = NULL WHERE id = ?", sessionId);
    }

    // ---- «Я → Помічник запам'ятав» -----------------------------------------------------------------------------

    public AssistantMemoryResponse list(UUID ownerId) {
        List<AssistantMemoryResponse.Word> words = jdbc.query("""
                SELECT s.id, s.spoken_raw, c.name FROM catalog_item_synonym s JOIN catalog_items c ON c.id = s.catalog_item_id
                WHERE s.owner_id = ? ORDER BY s.created_at DESC
                """, (rs, i) -> new AssistantMemoryResponse.Word(rs.getObject("id", UUID.class), rs.getString("spoken_raw"),
                rs.getString("name")), ownerId);
        List<AssistantMemoryResponse.Muted> muted = jdbc.query("""
                SELECT id, kind, label FROM assistant_hint_mute
                WHERE owner_id = ? AND muted_at IS NOT NULL ORDER BY muted_at DESC
                """, (rs, i) -> new AssistantMemoryResponse.Muted(rs.getObject("id", UUID.class), rs.getString("kind"),
                rs.getString("label")), ownerId);
        return new AssistantMemoryResponse(words, muted);
    }

    /** ✕ on «Ваші слова»: his pair is gone; the matcher decides again. Someone else's id changes nothing. */
    public void forgetWord(UUID ownerId, UUID id) {
        jdbc.update("DELETE FROM catalog_item_synonym WHERE id = ? AND owner_id = ?", id, ownerId);
    }

    /** «Повернути»: the hint is offered again, its count starts over. Someone else's id changes nothing. */
    public void unmute(UUID ownerId, UUID id) {
        jdbc.update("DELETE FROM assistant_hint_mute WHERE id = ? AND owner_id = ?", id, ownerId);
    }
}
