package com.majstr.backend.service;

import com.majstr.backend.dto.AssistantView;
import com.majstr.backend.dto.EstimateItemRequest;
import com.majstr.backend.dto.EstimateItemResponse;
import com.majstr.backend.dto.EstimateResponse;
import com.majstr.backend.dto.PriceHintResponse;
import com.majstr.backend.entity.CatalogItem;
import com.majstr.backend.entity.ItemType;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.feature.Feature;
import com.majstr.backend.feature.FeatureGuard;
import com.majstr.backend.repository.CatalogItemRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.EstimateService.ImportEstimateData.ImportItem;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * «Друге око» v1 (iteration-assistant-2b) — the assistant's «Перевірка», on OUR data only, no model call:
 * <ul>
 *   <li><b>FORGOT</b> — what a job of this kind nearly always has and this estimate lacks: floor protection, the
 *       clean-up, debris removal after a demolition, waterproofing under bathroom tiles. The row is HIS catalog's,
 *       at his price; the quantity is the floor from the room's sizes he said (or the «підлога» lines; unknown → no
 *       hint by area), 1 m³ of debris — shown and editable.</li>
 *   <li><b>CHEAP</b> — his price is 15 %+ under the median of 3+ masters of HIS oblast (the price hint's OBLAST level
 *       only — a country figure is not «your market»).</li>
 *   <li><b>MISMATCH</b> — grout or tile washing counted for a different area than the tiles laid.</li>
 * </ul>
 * A hint changes nothing until «Так»; then it adds the line or sets the price / the quantity through the estimate's
 * own doors. Every hint is a row ({@code assistant_hint}): shown, teased, accepted, rejected. FREE sees the count and
 * the sum, two hints of FORGOT + CHEAP together and every MISMATCH; the rest is behind PRO ({@link Feature#SECOND_EYE}).
 */
@Service
@RequiredArgsConstructor
public class SecondEyeService {

    /** «Дешевше за ринок» from this far under his oblast's median. */
    static final BigDecimal CHEAP_BELOW = new BigDecimal("0.85");
    /** «Не сходиться» from this far apart. */
    static final BigDecimal MISMATCH_OVER = new BigDecimal("0.10");
    static final int FREE_FULL = 2;

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final EstimateService estimates;
    private final CatalogItemRepository catalogItems;
    private final PriceHintService priceHints;
    private final UserRepository users;
    private final FeatureGuard features;
    private final org.springframework.transaction.PlatformTransactionManager transactionManager;

    private org.springframework.transaction.support.TransactionTemplate tx() {
        return new org.springframework.transaction.support.TransactionTemplate(transactionManager);
    }

    /**
     * What «Так» does. {@code baseQuantity} / {@code basePrice} — the line as the hint saw it: «Так» on a line he has
     * changed since is refused, never forced (null on an older hint or an ADD).
     */
    public record Action(String type, UUID itemId, String name, String category, String unit, BigDecimal quantity,
                         BigDecimal price, BigDecimal baseQuantity, BigDecimal basePrice) {
        Action(String type, UUID itemId, String name, String category, String unit, BigDecimal quantity, BigDecimal price) {
            this(type, itemId, name, category, unit, quantity, price, null, null);
        }
    }

    /** «Так» on a hint whose line changed or is gone since it was read — read the hints again. */
    static org.springframework.web.server.ResponseStatusException stale(String why) {
        return new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT, why);
    }

    /** One hint as found, before it is stored. */
    record Found(String kind, String key, String title, String detail, BigDecimal amount, Action action) {}


    // ---- finding ------------------------------------------------------------------------------------------

    /**
     * The hints of a run as the estimate is NOW (owner's fixes, 2026-12-23): found again on every look at «Перевірка»;
     * a hint he decided (ACCEPTED / REJECTED) is never offered again, an undecided one that no longer holds is dropped,
     * one that still holds is updated in place (same id), a new one is added. FREE: two of FORGOT + CHEAP, every
     * MISMATCH, the rest TEASED.
     */
    public void refresh(UUID ownerId, UUID sessionId, UUID estimateId, String projectName, BigDecimal roomFloor) {
        EstimateResponse estimate = estimates.get(estimateId, ownerId);
        User user = users.findById(ownerId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        List<Found> found = new ArrayList<>();
        found.addAll(forgot(estimate, catalogItems.findByOwnerIdOrderByNameAsc(ownerId), projectName, roomFloor));
        found.addAll(cheap(ownerId, estimate));
        found.addAll(mismatch(estimate));
        // «Більше не раджу» (iteration-assistant-6): what he left three times in a row is not offered to him again.
        java.util.Set<String> muted = new java.util.HashSet<>(jdbc.queryForList(
                "SELECT rule_key FROM assistant_hint_mute WHERE owner_id = ? AND muted_at IS NOT NULL", String.class, ownerId));
        found.removeIf(f -> muted.contains(ruleKey(f.kind(), f.key(), f.title())));
        boolean full = features.isEnabled(user, Feature.SECOND_EYE);
        tx().executeWithoutResult(status -> {
            java.util.Map<String, String> states = new java.util.HashMap<>();
            jdbc.query("SELECT hint_key, state FROM assistant_hint WHERE session_id = ? AND owner_id = ? FOR UPDATE",
                    rs -> { states.put(rs.getString("hint_key"), rs.getString("state")); }, sessionId, ownerId);
            List<Found> open = found.stream().filter(f -> !decided(states.get(f.key()))).toList();
            java.util.Set<String> keys = new java.util.HashSet<>(open.stream().map(Found::key).toList());
            for (var e : states.entrySet()) {
                if (!decided(e.getValue()) && !keys.contains(e.getKey())) {
                    jdbc.update("DELETE FROM assistant_hint WHERE session_id = ? AND hint_key = ?", sessionId, e.getKey());
                }
            }
            // FREE's two count the ones he already decided: deciding never opens a teased hint.
            int used = (int) states.entrySet().stream().filter(e -> decided(e.getValue())
                    && (e.getKey().startsWith("forgot:") || e.getKey().startsWith("cheap:"))).count();
            List<Found> shown = full ? open : freeShown(open, used);
            for (Found f : open) {
                jdbc.update("""
                        INSERT INTO assistant_hint (id, session_id, owner_id, kind, hint_key, title, detail, amount, payload, state)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
                        ON CONFLICT (session_id, hint_key) DO UPDATE SET title = EXCLUDED.title, detail = EXCLUDED.detail,
                            amount = EXCLUDED.amount, payload = EXCLUDED.payload, state = EXCLUDED.state
                        WHERE assistant_hint.state IN ('SHOWN', 'TEASED')
                        """, UUID.randomUUID(), sessionId, ownerId, f.kind(), f.key(), clip(f.title(), 255),
                        f.detail() == null ? null : clip(f.detail(), 255), f.amount(), objectMapper.writeValueAsString(f.action()),
                        shown.contains(f) ? "SHOWN" : "TEASED");
            }
        });
    }

    /** Three «Лишити» in a row, each in a different estimate, and the hint is not offered to him again. */
    static final int MUTE_AFTER = 3;

    /**
     * What «Більше не раджу» is kept by: FORGOT by its rule («forgot:protect»), CHEAP by the work's name; MISMATCH never
     * (null) — a figure that does not add up is always said.
     */
    static String ruleKey(String kind, String hintKey, String title) {
        return switch (kind) {
            case "FORGOT" -> hintKey;
            case "CHEAP" -> {
                String key = "cheap:" + com.majstr.backend.service.importer.CatalogMatcher.normalize(title == null ? "" : title);
                yield key.length() <= 300 ? key : key.substring(0, 300);
            }
            default -> null;
        };
    }

    /** «Лишити» counts once per estimate; «Так» starts the count over. A run on the training sample counts nothing. */
    private void countDecision(UUID ownerId, UUID sessionId, UUID estimateId, String kind, String hintKey, String title,
                               boolean accept) {
        String rule = ruleKey(kind, hintKey, title);
        if (rule == null) return;
        Boolean sample = jdbc.queryForObject("SELECT sample FROM assistant_session WHERE id = ?", Boolean.class, sessionId);
        if (Boolean.TRUE.equals(sample)) return;
        if (accept) {
            jdbc.update("""
                    UPDATE assistant_hint_mute SET rejections = 0, last_estimate_id = NULL, updated_at = now()
                    WHERE owner_id = ? AND rule_key = ? AND muted_at IS NULL
                    """, ownerId, rule);
            return;
        }
        jdbc.update("""
                INSERT INTO assistant_hint_mute (id, owner_id, kind, rule_key, label, rejections, last_estimate_id, muted_at)
                VALUES (?, ?, ?, ?, ?, 1, ?, CASE WHEN 1 >= ? THEN now() END)
                ON CONFLICT (owner_id, rule_key) DO UPDATE SET
                    rejections = CASE WHEN assistant_hint_mute.last_estimate_id IS DISTINCT FROM EXCLUDED.last_estimate_id
                                      THEN assistant_hint_mute.rejections + 1 ELSE assistant_hint_mute.rejections END,
                    muted_at = CASE WHEN assistant_hint_mute.muted_at IS NOT NULL THEN assistant_hint_mute.muted_at
                                    WHEN assistant_hint_mute.last_estimate_id IS DISTINCT FROM EXCLUDED.last_estimate_id
                                         AND assistant_hint_mute.rejections + 1 >= ? THEN now() END,
                    last_estimate_id = EXCLUDED.last_estimate_id, label = EXCLUDED.label, updated_at = now()
                """, UUID.randomUUID(), ownerId, kind, rule, clip(title == null ? "" : title, 255), estimateId, MUTE_AFTER,
                MUTE_AFTER);
    }

    private static boolean decided(String state) {
        return "ACCEPTED".equals(state) || "REJECTED".equals(state);
    }

    /**
     * FREE (owner, 2026-12-23): two hints in full out of FORGOT and CHEAP together — the most useful by sum — and every
     * MISMATCH (a figure that does not add up is never kept back); the rest TEASED.
     */
    static List<Found> freeShown(List<Found> found) {
        return freeShown(found, 0);
    }

    /** {@code used} — FORGOT / CHEAP hints he already decided; they count towards FREE's two. */
    static List<Found> freeShown(List<Found> found, int used) {
        List<Found> shown = new ArrayList<>(found.stream()
                .filter(f -> f.kind().equals("FORGOT") || f.kind().equals("CHEAP"))
                .sorted(Comparator.comparing((Found f) -> f.amount().abs()).reversed())
                .limit(Math.max(0, FREE_FULL - used)).toList());
        found.stream().filter(f -> f.kind().equals("MISMATCH")).forEach(shown::add);
        return shown;
    }

    // FORGOT ------------------------------------------------------------------------------------------------

    /** What a FORGOT row's quantity is measured by. */
    private enum Basis {
        /** The floor: the room's sizes he said, or the «підлога» lines; unknown → the card asks the number. */
        FLOOR,
        /** The tile being laid: Σ m² of the tile-laying lines (grout and primer cover exactly that). */
        TILES,
        /** One (a load of debris). */
        ONE
    }

    /**
     * @param present  the job is already in the estimate
     * @param when     offered only when this holds (null = always)
     * @param wetFloor measured by the floor of the wet rooms (waterproofing), not the whole object
     * @param bigJob   protection and clean-up are not offered for a single small job
     */
    private record Rule(String key, String needle, java.util.function.Predicate<List<EstimateItemResponse>> present,
                        java.util.function.Predicate<List<EstimateItemResponse>> when, boolean bathroomOnly, Basis basis,
                        boolean wetFloor, boolean bigJob) {}

    /**
     * A bathroom, by a word that STARTS with it — «облицювання», «фарбування», «ґрунтування» end in «-вання» and once
     * offered bathroom waterproofing in a kitchen.
     */
    private static final java.util.regex.Pattern BATHROOM =
            java.util.regex.Pattern.compile("(?<![\\p{L}'ʼ’])(ванн|санвуз|душ|унітаз)", java.util.regex.Pattern.UNICODE_CHARACTER_CLASS);

    private static java.util.function.Predicate<List<EstimateItemResponse>> says(String... needles) {
        return items -> containsAny(items, needles);
    }

    /** A tile is being laid — the one predicate ({@link TileWork#laying}) the tile area and «Не сходиться» use too. */
    private static final java.util.function.Predicate<List<EstimateItemResponse>> TILE_LAID =
            items -> items.stream().anyMatch(i -> TileWork.laying(i.name()));

    private static final List<Rule> FORGOT = List.of(
            new Rule("protect", "захист підлоги", says("захист"), null, false, Basis.FLOOR, false, true),
            new Rule("primer", "ґрунтування поверхні", says("ґрунт", "грунт"), TILE_LAID, false, Basis.TILES, false, false),
            new Rule("waterproof", "гідроізоляційної мастики", says("гідроізол"), TILE_LAID, true, Basis.FLOOR, true, false),
            // «Заповнення швів…» IS grouting; a sealant («герметиком») is not.
            new Rule("grout", "затирання швів від 3 мм",
                    items -> items.stream().anyMatch(i -> TileWork.grout(i.name())), TILE_LAID, false, Basis.TILES, false, false),
            new Rule("debris", "винесення та вивезення будівельного сміття", says("сміття"), says("демонтаж"), false,
                    Basis.ONE, false, false),
            new Rule("cleanup", "прибирання приміщення після робіт", says("прибирання"), null, false, Basis.FLOOR, false, true));

    /** Why each FORGOT hint is offered — one short reason per rule (owner, 2026-12-24): a hint always says why. */
    static final java.util.Map<String, String> WHY = java.util.Map.of(
            "protect", "щоб не зіпсувати підлогу під час робіт",
            "primer", "щоб плитка добре трималась",
            "waterproof", "ванна — мокра зона",
            "grout", "плитку кладете, а затирки нема",
            "debris", "є демонтаж — буде сміття",
            "cleanup", "клієнт чекає чисту кімнату");

    static List<Found> forgot(EstimateResponse estimate, List<CatalogItem> catalog, String projectName,
                              BigDecimal roomFloor) {
        List<EstimateItemResponse> works = estimate.items().stream().filter(i -> i.type() == ItemType.WORK).toList();
        if (works.isEmpty()) return List.of();
        BigDecimal floor = roomFloor != null && roomFloor.signum() > 0 ? roomFloor : floorArea(works);
        BigDecimal tiles = tileArea(works);
        String all = (projectName == null ? "" : projectName + " ") + String.join(" ",
                works.stream().map(i -> i.name() + (i.room() == null ? "" : " " + i.room())).toList());
        boolean bathroom = BATHROOM.matcher(all.toLowerCase(Locale.ROOT)).find();
        BigDecimal wetFloor = wetFloor(works, floor);
        List<Found> out = new ArrayList<>();
        for (Rule r : FORGOT) {
            if (r.present().test(works)) continue;
            if (r.when() != null && !r.when().test(works)) continue;
            if (r.bathroomOnly() && !bathroom) continue;
            // One small job is not offered protection and clean-up; the rest follow from the job itself.
            if (works.size() < 2 && r.bigJob()) continue;
            // His WORK rows only — a material of the same name is not a job.
            Optional<CatalogItem> row = catalog.stream()
                    .filter(c -> c.getType() == ItemType.WORK)
                    .filter(c -> c.getName() != null && c.getName().toLowerCase(Locale.ROOT).contains(r.needle()))
                    .filter(c -> c.getDefaultPrice() != null && c.getDefaultPrice().signum() > 0)
                    .findFirst();
            if (row.isEmpty()) continue;
            CatalogItem c = row.get();
            BigDecimal qty;
            if (r.basis() == Basis.ONE) {
                qty = BigDecimal.ONE;
            } else if (c.getUnit() != Unit.M2) {
                qty = null; // a row not in m² — his number, never a silent «1»
            } else if (r.basis() == Basis.TILES) {
                if (tiles == null || tiles.signum() <= 0) continue;
                qty = tiles;
            } else {
                qty = r.wetFloor() ? wetFloor : floor;
            }
            // An unknown floor is ASKED on the card (empty field, «Так» waits for his number) — never guessed from
            // another line, never silently dropped.
            if (qty != null && qty.signum() <= 0) qty = null;
            BigDecimal amount = qty == null ? BigDecimal.ZERO : qty.multiply(c.getDefaultPrice()).setScale(2, RoundingMode.HALF_UP);
            out.add(new Found("FORGOT", "forgot:" + r.key(), c.getName(), WHY.get(r.key()), amount,
                    new Action("ADD", null, c.getName(), c.getCategory(), c.getUnit().name(), qty, c.getDefaultPrice())));
        }
        return out;
    }

    private static String roomOf(EstimateItemResponse i) {
        return i.room() == null || i.room().isBlank() ? null : i.room().trim();
    }

    private static boolean floorLine(EstimateItemResponse i) {
        return i.unit() == Unit.M2 && i.quantity() != null && i.quantity().signum() > 0
                && i.name().toLowerCase(Locale.ROOT).contains("підлог");
    }

    /**
     * The floor from the «підлога» lines — ONE floor per room, never the sum of the jobs done on it (demolition,
     * primer and tile on a 4 m² floor are 4 m², not 12): in a room its largest such line; with no rooms one figure
     * when they agree, else unknown (asked, not guessed). Unknown → null: no hint by area.
     */
    static BigDecimal floorArea(List<EstimateItemResponse> works) {
        java.util.Map<String, List<BigDecimal>> byRoom = new java.util.LinkedHashMap<>();
        for (EstimateItemResponse i : works) {
            if (!floorLine(i)) continue;
            byRoom.computeIfAbsent(String.valueOf(roomOf(i)), k -> new ArrayList<>()).add(i.quantity());
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (java.util.Map.Entry<String, List<BigDecimal>> e : byRoom.entrySet()) {
            BigDecimal one = oneFloor(e.getKey().equals("null"), e.getValue());
            if (one == null) return null;
            sum = sum.add(one);
        }
        return sum.signum() > 0 ? sum : null;
    }

    private static BigDecimal oneFloor(boolean noRoom, List<BigDecimal> values) {
        if (!noRoom) return values.stream().max(BigDecimal::compareTo).orElse(null);
        java.util.Set<BigDecimal> distinct = new java.util.TreeSet<>(values);
        return distinct.size() == 1 ? distinct.iterator().next() : null;
    }

    /**
     * Waterproofing goes under the wet rooms only: with rooms, the floors of the rooms named as a bathroom / WC (the
     * sketch's floor of the whole flat is not the bathroom's); with none, the one floor known.
     */
    static BigDecimal wetFloor(List<EstimateItemResponse> works, BigDecimal floor) {
        boolean rooms = works.stream().anyMatch(i -> roomOf(i) != null);
        if (!rooms) return floor;
        java.util.Map<String, List<BigDecimal>> wet = new java.util.LinkedHashMap<>();
        for (EstimateItemResponse i : works) {
            String room = roomOf(i);
            if (room == null || !floorLine(i) || !BATHROOM.matcher(room.toLowerCase(Locale.ROOT)).find()) continue;
            wet.computeIfAbsent(room, k -> new ArrayList<>()).add(i.quantity());
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (List<BigDecimal> v : wet.values()) sum = sum.add(oneFloor(false, v));
        return sum.signum() > 0 ? sum : null;
    }

    /** The tile being laid, m² — the lines {@link TileWork#laying} says are laying. */
    static BigDecimal tileArea(List<EstimateItemResponse> works) {
        BigDecimal sum = BigDecimal.ZERO;
        for (EstimateItemResponse i : works) {
            if (i.unit() != Unit.M2 || i.quantity() == null || !TileWork.laying(i.name())) continue;
            sum = sum.add(i.quantity());
        }
        return sum.signum() > 0 ? sum : null;
    }

    private static boolean containsAny(List<EstimateItemResponse> items, String[] needles) {
        for (EstimateItemResponse i : items) {
            String n = i.name().toLowerCase(Locale.ROOT);
            for (String needle : needles) if (n.contains(needle)) return true;
        }
        return false;
    }

    // CHEAP -------------------------------------------------------------------------------------------------

    private List<Found> cheap(UUID ownerId, EstimateResponse estimate) {
        List<Found> out = new ArrayList<>();
        for (EstimateItemResponse i : estimate.items()) {
            if (i.type() != ItemType.WORK || i.unitPrice() == null || i.unitPrice().signum() <= 0
                    || i.quantity() == null || i.quantity().signum() <= 0 || i.unit() == Unit.PERCENT) continue;
            Optional<PriceHintResponse> hint = priceHints.hint(ownerId, i.name(), i.unit());
            if (hint.isEmpty() || !"OBLAST".equals(hint.get().level())) continue;
            // Compared with the EXACT median; rounded only for showing (and for «Так»), to tens from 100 ₴, to the
            // hryvnia below — a 25 ₴ median is 25, not 30.
            BigDecimal exact = hint.get().price();
            if (i.unitPrice().compareTo(exact.multiply(CHEAP_BELOW)) >= 0) continue;
            BigDecimal median = shown(exact);
            if (median.compareTo(i.unitPrice()) <= 0) continue;
            BigDecimal amount = median.subtract(i.unitPrice()).multiply(i.quantity()).setScale(2, RoundingMode.HALF_UP);
            out.add(new Found("CHEAP", "cheap:" + i.id(), i.name(),
                    "у вас " + AssistantService.money(i.unitPrice()) + ", у вашій області зазвичай " + AssistantService.money(median)
                            + " (" + masters(hint.get().mastersCount()) + ")",
                    amount, new Action("PRICE", i.id(), i.name(), null, i.unit().name(), i.quantity(), median,
                            i.quantity(), i.unitPrice())));
        }
        return out;
    }

    /** The oblast figure as shown: to tens from 100 ₴, to the hryvnia below. */
    static BigDecimal shown(BigDecimal exact) {
        int scale = exact.compareTo(new BigDecimal("100")) >= 0 ? -1 : 0;
        return exact.setScale(scale, RoundingMode.HALF_UP).setScale(2, RoundingMode.UNNECESSARY);
    }

    /** «1 майстер», «3 майстри», «5 майстрів». */
    static String masters(Integer count) {
        int n = count == null ? 0 : count;
        int mod100 = n % 100;
        int mod10 = n % 10;
        String word = mod10 == 1 && mod100 != 11 ? "майстер"
                : mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14) ? "майстри" : "майстрів";
        return n + " " + word;
    }

    // MISMATCH ----------------------------------------------------------------------------------------------

    /**
     * Grout and washing counted for a different area than the tile laid — per ROOM (a bathroom 20/20 and a WC 8/8 are
     * both right), or over the whole estimate when it has no rooms. Grout and washing are compared separately; when
     * several lines of one kind do not add up, which one is wrong is unclear and nothing is said.
     */
    static List<Found> mismatch(EstimateResponse estimate) {
        java.util.Map<String, List<EstimateItemResponse>> byRoom = new java.util.LinkedHashMap<>();
        for (EstimateItemResponse i : estimate.items()) {
            if (i.type() != ItemType.WORK || i.unit() != Unit.M2 || i.quantity() == null) continue;
            byRoom.computeIfAbsent(String.valueOf(roomOf(i)), k -> new ArrayList<>()).add(i);
        }
        List<Found> out = new ArrayList<>();
        for (List<EstimateItemResponse> room : byRoom.values()) {
            BigDecimal tiles = room.stream().filter(i -> TileWork.laying(i.name()))
                    .map(EstimateItemResponse::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (tiles.signum() <= 0) continue;
            for (java.util.function.Predicate<String> kind : List.<java.util.function.Predicate<String>>of(
                    TileWork::grout, TileWork::washing)) {
                List<EstimateItemResponse> lines = room.stream().filter(i -> kind.test(i.name())).toList();
                if (lines.isEmpty()) continue;
                BigDecimal counted = lines.stream().map(EstimateItemResponse::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
                if (counted.subtract(tiles).abs().compareTo(tiles.multiply(MISMATCH_OVER)) <= 0) continue;
                if (lines.size() > 1) continue; // which of them is wrong is not ours to guess
                EstimateItemResponse i = lines.get(0);
                if (i.unitPrice() == null) continue;
                BigDecimal amount = tiles.subtract(i.quantity()).multiply(i.unitPrice()).setScale(2, RoundingMode.HALF_UP);
                out.add(new Found("MISMATCH", "mismatch:" + i.id(), i.name(),
                        "тут " + strip(i.quantity()) + " м², а плитки " + strip(tiles) + " м²",
                        amount, new Action("QUANTITY", i.id(), i.name(), null, "M2", tiles, i.unitPrice(),
                                i.quantity(), i.unitPrice())));
            }
        }
        return out;
    }

    // ---- reading and deciding ------------------------------------------------------------------------------

    public AssistantView.SecondEye hints(UUID ownerId, UUID sessionId) {
        User user = users.findById(ownerId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        boolean full = features.isEnabled(user, Feature.SECOND_EYE);
        List<AssistantView.Hint> visible = new ArrayList<>();
        int teased = 0;
        BigDecimal teasedAmount = BigDecimal.ZERO;
        for (var row : jdbc.queryForList("""
                SELECT id, kind, title, detail, amount, state, payload::text AS payload FROM assistant_hint
                WHERE session_id = ? AND owner_id = ? ORDER BY abs(amount) DESC
                """, sessionId, ownerId)) {
            String state = (String) row.get("state");
            if ("TEASED".equals(state) && !full) {
                teased++;
                teasedAmount = teasedAmount.add(((BigDecimal) row.get("amount")).max(BigDecimal.ZERO));
                continue;
            }
            Action a = objectMapper.readValue((String) row.get("payload"), Action.class);
            visible.add(new AssistantView.Hint((UUID) row.get("id"), (String) row.get("kind"), (String) row.get("title"),
                    (String) row.get("detail"), (BigDecimal) row.get("amount"), "TEASED".equals(state) ? "SHOWN" : state,
                    "ADD".equals(a.type()), a.quantity(), a.unit(), a.price()));
        }
        return new AssistantView.SecondEye(visible, teased, teasedAmount, full);
    }

    /**
     * «Так» (with the quantity he may have changed) or «Лишити». A teased hint needs PRO. The hint row is locked and
     * the estimate changed in the SAME transaction as the state: a second «Так» (a double tap) finds it decided and
     * adds nothing. A line changed or gone since the hint was read is refused (409), never forced.
     */
    public void decide(UUID ownerId, UUID sessionId, UUID estimateId, UUID hintId, boolean accept, BigDecimal quantity) {
        tx().executeWithoutResult(status -> {
            var rows = jdbc.queryForList("""
                    SELECT state, kind, hint_key, title, payload::text AS payload FROM assistant_hint
                    WHERE id = ? AND session_id = ? AND owner_id = ? FOR UPDATE
                    """, hintId, sessionId, ownerId);
            if (rows.isEmpty()) throw new ResourceNotFoundException("Hint not found");
            String state = (String) rows.get(0).get("state");
            if (decided(state)) return;
            if ("TEASED".equals(state)) {
                User user = users.findById(ownerId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
                features.requireFeature(user, Feature.SECOND_EYE);
            }
            UUID line = null;
            if (accept) {
                line = apply(ownerId, estimateId, objectMapper.readValue((String) rows.get(0).get("payload"), Action.class), quantity);
            }
            jdbc.update("UPDATE assistant_hint SET state = ?, decided_at = now(), item_id = ? WHERE id = ?",
                    accept ? "ACCEPTED" : "REJECTED", line, hintId);
            countDecision(ownerId, sessionId, estimateId, (String) rows.get(0).get("kind"), (String) rows.get(0).get("hint_key"),
                    (String) rows.get(0).get("title"), accept);
        });
    }

    /**
     * PRO's «Додати все»: every open hint accepted as offered — one whose line changed or is gone is skipped and the
     * rest go in; a card still waiting for his number stays open («Додати всі» never invents a floor).
     */
    public void acceptAll(UUID ownerId, UUID sessionId, UUID estimateId) {
        User user = users.findById(ownerId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        features.requireFeature(user, Feature.SECOND_EYE);
        for (UUID id : jdbc.queryForList("SELECT id FROM assistant_hint WHERE session_id = ? AND owner_id = ? AND state IN ('SHOWN', 'TEASED')",
                UUID.class, sessionId, ownerId)) {
            List<String> payload = jdbc.queryForList("SELECT payload::text FROM assistant_hint WHERE id = ?", String.class, id);
            if (payload.isEmpty() || objectMapper.readValue(payload.get(0), Action.class).quantity() == null) continue;
            try {
                decide(ownerId, sessionId, estimateId, id, true, null);
            } catch (org.springframework.web.server.ResponseStatusException | ResourceNotFoundException skipped) {
                // its line changed or is gone — the rest still go in
            }
        }
    }

    /** Applies «Так»; answers the line it added or changed. */
    private UUID apply(UUID ownerId, UUID estimateId, Action a, BigDecimal quantity) {
        BigDecimal qty = quantity != null && quantity.signum() > 0 && "ADD".equals(a.type()) ? quantity : a.quantity();
        if (qty == null) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "This hint needs a quantity");
        }
        switch (a.type()) {
            case "ADD" -> {
                java.util.Set<UUID> before = new java.util.HashSet<>();
                for (EstimateItemResponse i : estimates.get(estimateId, ownerId).items()) before.add(i.id());
                EstimateResponse after = estimates.appendItems(estimateId, List.of(new ImportItem(ItemType.WORK, a.name(),
                        a.category(), Unit.valueOf(a.unit()), qty, a.price())), ownerId);
                return after.items().stream().map(EstimateItemResponse::id).filter(id -> !before.contains(id)).findFirst()
                        .orElse(null);
            }
            case "PRICE", "QUANTITY" -> {
                EstimateItemResponse item = estimates.get(estimateId, ownerId).items().stream()
                        .filter(i -> i.id().equals(a.itemId())).findFirst()
                        .orElseThrow(() -> stale("The line is gone"));
                if (changed(a.baseQuantity(), item.quantity()) || changed(a.basePrice(), item.unitPrice())) {
                    throw stale("The line changed since the hint was read");
                }
                // Never lower a price he has raised: «Дешевше за ринок» only ever raises.
                if ("PRICE".equals(a.type()) && item.unitPrice() != null && item.unitPrice().compareTo(a.price()) >= 0) {
                    throw stale("The price is already at or above the market figure");
                }
                estimates.updateItem(estimateId, item.id(), new EstimateItemRequest(item.type(), item.name(), item.category(),
                        item.unit(), "QUANTITY".equals(a.type()) ? a.quantity() : item.quantity(),
                        "PRICE".equals(a.type()) ? a.price() : item.unitPrice(), item.sortOrder(), item.measurementRefs(),
                        "QUANTITY".equals(a.type()) || item.quantityManual(), item.percentBaseKind(), item.percentBaseItemId(),
                        item.note(), item.noteVisible(), item.percentBaseItemIds(), item.room()), ownerId);
                return item.id();
            }
            default -> throw new IllegalStateException("Unknown hint action " + a.type());
        }
    }

    private static boolean changed(BigDecimal then, BigDecimal now) {
        return then != null && (now == null || then.compareTo(now) != 0);
    }

    private static String strip(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString().replace('.', ',');
    }

    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
