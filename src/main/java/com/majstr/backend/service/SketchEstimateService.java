package com.majstr.backend.service;

import com.majstr.backend.dto.AssistantSketchPlan;
import com.majstr.backend.dto.AssistantSketchRequest;
import com.majstr.backend.dto.MeasurementItemRequest;
import com.majstr.backend.dto.MeasurementsResponse;
import com.majstr.backend.entity.CatalogItem;
import com.majstr.backend.entity.MeasurementType;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.feature.Feature;
import com.majstr.backend.feature.FeatureGuard;
import com.majstr.backend.repository.CatalogItemRepository;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.SketchRecipes.Group;
import com.majstr.backend.service.SketchRecipes.Planned;
import com.majstr.backend.service.SketchRecipes.Room;
import com.majstr.backend.service.catalog.CatalogNameKey;
import com.majstr.backend.service.measurement.MeasurementService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * «Скласти кошторис» from the measurements (iteration-assistant-3): reads the object's rooms, offers the kinds of
 * work ({@link SketchRecipes}), and turns the ticked ones into lines — his own catalog rows where he has them, at his
 * price, else the market figure «орієнтовно» ({@link PriceHintService}), else a one-number question. No model call.
 * PRO ({@link Feature#SKETCH_IMPORT}), as the sketch itself.
 */
@Service
@RequiredArgsConstructor
public class SketchEstimateService {

    private final JdbcTemplate jdbc;
    private final FeatureGuard featureGuard;
    private final UserRepository users;
    private final ProjectService projects;
    private final MeasurementService measurements;
    private final CatalogItemRepository catalogItems;
    private final PriceHintService priceHints;

    /** «Укладання плитки 300х600»: the tile laying rows that differ only by the size. */
    private static final Pattern TILE_FORMAT =
            Pattern.compile("^Укладання плитки \\d+\\s*[хxХX×]\\s*\\d+$", Pattern.UNICODE_CASE);
    /** Offered when his catalog sells no tile size of its own. */
    static final List<String> LIBRARY_FORMATS = List.of("Укладання плитки 300х600", "Укладання плитки 600х600",
            "Укладання плитки 300х300", "Укладання плитки 600х1200");

    // ---- «Скласти кошторис?» -------------------------------------------------------------------------------------

    public AssistantSketchPlan plan(UUID ownerId, UUID projectId) {
        requireFeature(ownerId);
        String projectName = projects.get(projectId, ownerId).name();
        List<Room> rooms = rooms(projectId, ownerId);
        if (rooms.isEmpty()) throw new ResourceNotFoundException("No measured rooms");
        List<CatalogItem> catalog = catalogItems.findByOwnerIdOrderByNameAsc(ownerId);
        List<String> formats = formats(catalog, usage(ownerId));
        Set<Trade> mine = trades(ownerId);

        List<AssistantSketchPlan.Question> questions = new ArrayList<>();
        if (rooms.stream().anyMatch(Room::wallsPending)) questions.add(dto(SketchRecipes.heightQuestion()));
        List<AssistantSketchPlan.Trade> trades = new ArrayList<>();
        SketchRecipes.Answers typical = new SketchRecipes.Answers(Map.of(), Map.of(), Map.of());
        for (Group g : Group.values()) {
            List<SketchRecipes.Question> qs = SketchRecipes.questions(g, rooms, formats);
            qs.forEach(q -> questions.add(dto(q)));
            boolean isMine = g.mine.stream().anyMatch(mine::contains);
            trades.add(new AssistantSketchPlan.Trade(g.name(), g.label, isMine, isMine, qs.size(),
                    ownPrices(SketchRecipes.plan(List.of(g), rooms, typical, formats), catalog)));
        }
        return new AssistantSketchPlan(projectId, projectName, summary(rooms), trades, questions);
    }

    static AssistantSketchPlan.Summary summary(List<Room> rooms) {
        BigDecimal floor = rooms.stream().map(Room::floorArea).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal walls = rooms.stream().map(Room::wallArea).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal ceilings = rooms.stream().map(Room::ceilingArea).reduce(BigDecimal.ZERO, BigDecimal::add);
        Double height = rooms.stream().map(Room::height).filter(h -> h != null).max(Double::compare).orElse(null);
        return new AssistantSketchPlan.Summary(rooms.size(), scale(floor), scale(walls), scale(ceilings),
                rooms.stream().mapToInt(Room::windows).sum(), rooms.stream().mapToInt(Room::doors).sum(),
                height == null ? null : BigDecimal.valueOf(height).setScale(2, RoundingMode.HALF_UP));
    }

    private static BigDecimal scale(BigDecimal v) {
        return v.setScale(1, RoundingMode.HALF_UP);
    }

    private static AssistantSketchPlan.Question dto(SketchRecipes.Question q) {
        return new AssistantSketchPlan.Question(q.key(), q.group() == null ? null : q.group().name(), q.kind(),
                q.title(), q.options().stream().map(o -> new AssistantSketchPlan.Option(o.key(), o.label())).toList(),
                q.value(), q.number(),
                q.rows().stream().map(r -> new AssistantSketchPlan.Row(r.room(), r.roomName(), r.what(), r.n())).toList());
    }

    /** He has his own price for at least one work of this kind. */
    private static boolean ownPrices(List<Planned> lines, List<CatalogItem> catalog) {
        Set<String> names = new java.util.HashSet<>();
        lines.forEach(p -> p.candidates().forEach(n -> names.add(CatalogNameKey.of(n))));
        return catalog.stream().anyMatch(c -> c.getName() != null && names.contains(CatalogNameKey.of(c.getName()))
                && c.getDefaultPrice() != null && c.getDefaultPrice().signum() > 0);
    }

    // ---- «Скласти кошторис ›» --------------------------------------------------------------------------------------

    /**
     * A line resolved to a name and a price, ready for the estimate ({@code ask} false), or waiting as a one-number
     * question on «Ціна» ({@code ask} true: the quantity, or the price, or both are missing).
     */
    record Resolved(UUID catalogItemId, String name, String category, Unit unit, BigDecimal quantity,
                    BigDecimal price, List<UUID> refs, String room, boolean markup) {
        boolean complete() {
            return quantity != null && quantity.signum() > 0 && price != null && price.signum() > 0;
        }
    }

    record Built(List<Resolved> lines, List<String> approximate, BigDecimal floorArea) {}

    /**
     * Writes the answered ceiling height into the walls measured without one (his own answer about the object, so the
     * estimate lines stay tied to «Заміри»), then plans and resolves every line. Nothing else is written here — the
     * estimate is made by the caller through its own doors.
     */
    public Built build(UUID ownerId, AssistantSketchRequest req, Map<String, Long> usage) {
        requireFeature(ownerId);
        projects.get(req.projectId(), ownerId);
        List<Group> groups = new ArrayList<>();
        for (Group g : Group.values()) if (req.trades().contains(g.name())) groups.add(g);
        if (groups.isEmpty()) throw new ResourceNotFoundException("No kind of work ticked");

        SketchRecipes.Answers answers = answers(req);
        BigDecimal height = answers.numbers().get("height");
        if (height != null && height.compareTo(new BigDecimal("1.5")) >= 0 && height.compareTo(new BigDecimal("6")) <= 0) {
            fillHeights(ownerId, req.projectId(), height);
        }
        List<Room> rooms = rooms(req.projectId(), ownerId);
        if (rooms.isEmpty()) throw new ResourceNotFoundException("No measured rooms");

        List<CatalogItem> catalog = catalogItems.findByOwnerIdOrderByNameAsc(ownerId);
        List<String> formats = formats(catalog, usage);
        List<Planned> planned = merge(SketchRecipes.plan(groups, rooms, answers, formats));
        List<Resolved> out = new ArrayList<>();
        List<String> approximate = new ArrayList<>();
        for (Planned p : planned) {
            Optional<CatalogItem> row = pick(p, catalog, usage);
            String name = row.map(CatalogItem::getName).orElse(p.candidates().get(0));
            BigDecimal price = row.map(CatalogItem::getDefaultPrice).filter(v -> v != null && v.signum() > 0).orElse(null);
            if (price == null) {
                price = priceHints.hint(ownerId, name, p.unit()).map(h -> h.price())
                        .filter(v -> v != null && v.signum() > 0).orElse(null);
                if (price != null && !approximate.contains(name)) approximate.add(name);
            }
            BigDecimal quantity = p.source() == SketchRecipes.Source.ASK ? null : p.quantity();
            out.add(new Resolved(row.map(CatalogItem::getId).orElse(null), name, category(p), p.unit(), quantity,
                    price, p.source() == SketchRecipes.Source.REFS ? p.refs() : List.of(), p.roomName(), p.markup()));
        }
        out = joinSameRow(out);
        BigDecimal floor = rooms.stream().map(Room::floorArea).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Built(out, approximate, floor.signum() > 0 ? floor : null);
    }

    /** Protection and clean-up belong to no one kind of work: the client reads them under «Загальні роботи». */
    static String category(Planned p) {
        if (p.candidates().equals(SketchRecipes.PROTECT) || p.candidates().equals(SketchRecipes.CLEANUP)) {
            return TradeLabel.ua(Trade.GENERAL);
        }
        return p.group().label;
    }

    /**
     * Two lines that came out as the same row in one room (the walls' and the ceiling's finish coat, when his catalog
     * has one wording for both) are one line: measured elements joined, or the numbers added. A question is never
     * joined.
     */
    static List<Resolved> joinSameRow(List<Resolved> lines) {
        Map<String, Resolved> byKey = new LinkedHashMap<>();
        for (Resolved r : lines) {
            if (r.quantity() == null) {
                byKey.put(UUID.randomUUID().toString(), r);
                continue;
            }
            String key = r.room() + "|" + r.name() + "|" + r.unit();
            Resolved had = byKey.get(key);
            if (had == null || had.quantity() == null) {
                byKey.putIfAbsent(key, r);
                continue;
            }
            boolean measured = !had.refs().isEmpty() && !r.refs().isEmpty();
            List<UUID> refs = new ArrayList<>(had.refs());
            if (measured) r.refs().stream().filter(id -> !refs.contains(id)).forEach(refs::add);
            byKey.put(key, new Resolved(had.catalogItemId(), had.name(), had.category(), had.unit(),
                    had.quantity().add(r.quantity()), had.price(), measured ? List.copyOf(refs) : List.of(), had.room(),
                    false));
        }
        return new ArrayList<>(byKey.values());
    }

    static SketchRecipes.Answers answers(AssistantSketchRequest req) {
        Map<String, String> choices = new HashMap<>();
        Map<String, BigDecimal> numbers = new HashMap<>();
        Map<String, List<SketchRecipes.Row>> rows = new HashMap<>();
        if (req.answers() != null) {
            for (AssistantSketchRequest.Answer a : req.answers()) {
                if (a.choice() != null) choices.put(a.key(), a.choice());
                if (a.number() != null) numbers.put(a.key(), a.number());
                if (a.rows() != null) {
                    rows.put(a.key(), a.rows().stream()
                            .map(r -> new SketchRecipes.Row(r.room(), null, r.what(), r.n())).toList());
                }
            }
        }
        return new SketchRecipes.Answers(choices, numbers, rows);
    }

    /**
     * The same line asked for by two kinds of work in one room (protection, clean-up) is one line: refs joined, counts
     * added; the order is the room's, then the order the work is done in, protection first and clean-up last.
     */
    static List<Planned> merge(List<Planned> planned) {
        Map<String, Planned> byKey = new LinkedHashMap<>();
        for (Planned p : planned) {
            if (p.source() == SketchRecipes.Source.ASK) {
                byKey.put(UUID.randomUUID().toString(), p);
                continue;
            }
            String key = p.room() + "|" + String.join("/", p.candidates()) + "|" + p.unit();
            Planned had = byKey.get(key);
            if (had == null) {
                byKey.put(key, p);
            } else if (had.source() == SketchRecipes.Source.REFS && p.source() == SketchRecipes.Source.REFS) {
                Set<UUID> refs = new LinkedHashSet<>(had.refs());
                refs.addAll(p.refs());
                BigDecimal q = had.refs().containsAll(p.refs()) ? had.quantity() : had.quantity().add(p.quantity());
                byKey.put(key, new Planned(had.group(), had.room(), had.roomName(), had.roomIndex(),
                        Math.min(had.order(), p.order()), had.candidates(), had.unit(), had.source(), List.copyOf(refs),
                        q, false));
            } else {
                byKey.put(key, new Planned(had.group(), had.room(), had.roomName(), had.roomIndex(),
                        Math.min(had.order(), p.order()), had.candidates(), had.unit(), SketchRecipes.Source.COUNT,
                        List.of(), had.quantity().add(p.quantity()), false));
            }
        }
        List<Planned> out = new ArrayList<>(byKey.values());
        out.sort(Comparator.comparingInt(Planned::roomIndex).thenComparingLong(SketchEstimateService::rank));
        return out;
    }

    private static long rank(Planned p) {
        if (p.order() == SketchRecipes.FIRST) return Long.MIN_VALUE;
        if (p.order() == SketchRecipes.LAST) return Long.MAX_VALUE;
        return p.group().ordinal() * 1000L + p.order();
    }

    /**
     * His row for the line: among the names that fit, the one he uses most in his estimates (else the first he has),
     * in the unit asked; of two rows of that name, the one filed under the kind of work's trade. None → empty: the
     * library's name, priced «орієнтовно».
     */
    static Optional<CatalogItem> pick(Planned p, List<CatalogItem> catalog, Map<String, Long> usage) {
        CatalogItem best = null;
        long bestUse = -1;
        for (String candidate : p.candidates()) {
            String key = CatalogNameKey.of(candidate);
            List<CatalogItem> rows = catalog.stream()
                    .filter(c -> c.getName() != null && c.getUnit() == p.unit() && key.equals(CatalogNameKey.of(c.getName())))
                    .sorted(Comparator.comparing((CatalogItem c) -> c.getTrade() != p.group().trade)
                            .thenComparing(c -> c.getDefaultPrice() == null || c.getDefaultPrice().signum() <= 0))
                    .toList();
            if (rows.isEmpty()) continue;
            long use = usage.getOrDefault(rows.get(0).getName(), 0L);
            if (use > bestUse) {
                best = rows.get(0);
                bestUse = use;
            }
        }
        return Optional.ofNullable(best);
    }

    /** His tile sizes, the one he uses most first, else his 300х600 first; none → the library's usual ones. */
    static List<String> formats(List<CatalogItem> catalog, Map<String, Long> usage) {
        List<String> his = catalog.stream().map(CatalogItem::getName)
                .filter(n -> n != null && TILE_FORMAT.matcher(n.trim()).matches()).distinct()
                .sorted(Comparator.comparingLong((String n) -> -usage.getOrDefault(n, 0L))
                        .thenComparing(n -> !n.contains("300х600"))
                        .thenComparing(n -> n))
                .toList();
        return his.isEmpty() ? LIBRARY_FORMATS : his;
    }

    // ---- reading ---------------------------------------------------------------------------------------------------

    /** The rooms that have a floor, a ceiling or walls — what a price can be made of. */
    private List<Room> rooms(UUID projectId, UUID ownerId) {
        MeasurementsResponse tree = measurements.tree(projectId, ownerId);
        return tree.rooms().stream().map(SketchRecipes::roomOf)
                .filter(r -> !r.floor().isEmpty() || !r.ceilings().isEmpty() || !r.walls().isEmpty())
                .toList();
    }

    /** «Висота стель» answered: each wall rectangle measured with no height gets it, in the wall's own unit. */
    private void fillHeights(UUID ownerId, UUID projectId, BigDecimal height) {
        MeasurementsResponse tree = measurements.tree(projectId, ownerId);
        for (MeasurementsResponse.Room room : tree.rooms()) {
            for (MeasurementsResponse.Item item : room.items()) {
                if (item.type() != MeasurementType.SURFACE || item.name() == null
                        || !item.name().trim().toLowerCase(java.util.Locale.ROOT).startsWith("стін")) continue;
                JsonNode filled = withHeight(item.payload(), height);
                if (filled != null) {
                    measurements.updateItem(projectId, room.id(), item.id(), ownerId,
                            new MeasurementItemRequest(item.name(), item.type(), filled, item.sortOrder()));
                }
            }
        }
    }

    /** The payload with every rectangle of height 0 given {@code height}; null = nothing to fill. */
    static JsonNode withHeight(JsonNode payload, BigDecimal height) {
        if (payload == null || !(payload.get("segments") instanceof tools.jackson.databind.node.ArrayNode)) return null;
        String unit = payload.get("unit") == null || payload.get("unit").isNull() ? null : payload.get("unit").asString();
        double f = "MM".equals(unit) ? 1000 : "CM".equals(unit) ? 100 : 1;
        ObjectNode copy = (ObjectNode) payload.deepCopy();
        boolean changed = false;
        for (JsonNode s : copy.get("segments")) {
            JsonNode v = s.get("values");
            if (s.get("shape") != null && "rect".equals(s.get("shape").asString()) && v instanceof ObjectNode values
                    && values.path("a").asDouble(0) > 0 && values.path("b").asDouble(0) <= 0) {
                values.put("b", height.doubleValue() * f);
                changed = true;
            }
        }
        return changed ? copy : null;
    }

    private Set<Trade> trades(UUID ownerId) {
        Set<Trade> out = EnumSet.noneOf(Trade.class);
        for (String t : jdbc.queryForList("SELECT trade FROM user_trades WHERE user_id = ?", String.class, ownerId)) {
            try {
                out.add(Trade.valueOf(t));
            } catch (IllegalArgumentException ignored) {
                // a trade this build does not know
            }
        }
        return out;
    }

    /** How often each name stands in his own estimates — the wording and the tile size he usually works with. */
    Map<String, Long> usage(UUID ownerId) {
        Map<String, Long> out = new HashMap<>();
        jdbc.query("""
                SELECT i.name, count(*) AS n
                FROM estimate_items i JOIN estimates e ON e.id = i.estimate_id JOIN projects p ON p.id = e.project_id
                WHERE p.owner_id = ? AND p.sample = false
                GROUP BY i.name
                """, rs -> {
            out.put(rs.getString("name"), rs.getLong("n"));
        }, ownerId);
        return out;
    }

    private void requireFeature(UUID ownerId) {
        User user = users.findById(ownerId).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        featureGuard.requireFeature(user, Feature.SKETCH_IMPORT);
    }
}
