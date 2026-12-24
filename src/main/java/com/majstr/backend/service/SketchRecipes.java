package com.majstr.backend.service;

import com.majstr.backend.dto.MeasurementsResponse;
import com.majstr.backend.entity.MeasurementType;
import com.majstr.backend.entity.Trade;
import com.majstr.backend.entity.Unit;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * «Скласти кошторис» from the measurements (iteration-assistant-3): for each kind of work the list of «what to know»,
 * the typical answers, and the lines it makes — all in code, no model. What the sketch already says (floor, walls net
 * of openings, ceilings, perimeter, doors) is never asked; a line's quantity is the room's measured elements
 * ({@code refs}, summed by the server) or a count the master confirmed. Names are the library's; where several fit,
 * the one he uses most is taken by the caller ({@code candidates}, first = the default).
 *
 * <p>Pure: no database, no prices — {@link SketchEstimateService} resolves the names against his catalog and prices.</p>
 */
public final class SketchRecipes {

    private SketchRecipes() {}

    // ---- the rooms, as the measurements describe them ---------------------------------------------------------

    /** What a room is, read off its name — it decides the typical answers, never a figure. */
    public enum Kind { BATH, WC, KITCHEN, HALL, BALCONY, STORAGE, ROOM }

    /** A word that STARTS so — «облицювання» must not read as «ванна» (SecondEyeService's lesson). */
    private static Pattern starts(String stems) {
        return Pattern.compile("(?<![\\p{L}'ʼ’])(" + stems + ")", Pattern.UNICODE_CHARACTER_CLASS);
    }

    private static final Map<Kind, Pattern> KIND_BY_NAME = new LinkedHashMap<>();

    static {
        KIND_BY_NAME.put(Kind.BATH, starts("ванн|санвуз|с/в|душ"));
        KIND_BY_NAME.put(Kind.WC, starts("туалет|вбиральн|убиральн|wc"));
        KIND_BY_NAME.put(Kind.KITCHEN, starts("кухн"));
        KIND_BY_NAME.put(Kind.HALL, starts("коридор|передпок|хол|тамбур|прихож"));
        KIND_BY_NAME.put(Kind.BALCONY, starts("балкон|лоджі|терас"));
        KIND_BY_NAME.put(Kind.STORAGE, starts("гардероб|комор|кладов|пральн"));
    }

    public static Kind kindOf(String roomName) {
        String n = roomName == null ? "" : roomName.toLowerCase(Locale.ROOT);
        for (Map.Entry<Kind, Pattern> e : KIND_BY_NAME.entrySet()) {
            if (e.getValue().matcher(n).find()) return e.getKey();
        }
        return Kind.ROOM;
    }

    static boolean wet(Kind k) {
        return k == Kind.BATH || k == Kind.WC || k == Kind.KITCHEN;
    }

    /** An opening this tall reaches the floor — a door (a window on a sill is lower). */
    static final double DOOR_HEIGHT_M = 1.9;

    /** One opening of a wall, in metres. */
    public record Opening(double w, double h, int n) {
        boolean door() {
            return h >= DOOR_HEIGHT_M;
        }
    }

    /**
     * One wall element: its id, its measured area (net of openings), and — for a rectangle — its length and height in
     * metres (height 0 = the sketch had none: «to measure»).
     */
    public record Wall(UUID id, BigDecimal area, Double length, Double height, String unit, List<Opening> openings) {}

    /**
     * A measured room. {@code floor} / {@code ceilings} / {@code walls} are the element ids of that surface; the
     * areas are their measured results.
     */
    public record Room(UUID id, String name, Kind kind, List<UUID> floor, BigDecimal floorArea, List<UUID> ceilings,
                       BigDecimal ceilingArea, List<Wall> walls, UUID perimeter, BigDecimal perimeterLength) {

        BigDecimal wallArea() {
            return walls.stream().map(Wall::area).reduce(BigDecimal.ZERO, BigDecimal::add);
        }

        List<UUID> wallIds() {
            return walls.stream().map(Wall::id).toList();
        }

        /** A wall measured with no height: its area is 0 until the height is known. */
        boolean wallsPending() {
            return walls.stream().anyMatch(w -> w.height() != null && w.height() <= 0);
        }

        /** The room's height: the tallest rectangular wall, metres; null = unknown. */
        Double height() {
            return walls.stream().map(Wall::height).filter(h -> h != null && h > 0).max(Double::compare).orElse(null);
        }

        double wallLength() {
            return walls.stream().map(Wall::length).filter(l -> l != null && l > 0).mapToDouble(Double::doubleValue).sum();
        }

        List<Opening> openings() {
            return walls.stream().flatMap(w -> w.openings().stream()).toList();
        }

        int doors() {
            return openings().stream().filter(Opening::door).mapToInt(Opening::n).sum();
        }

        int windows() {
            return openings().stream().filter(o -> !o.door()).mapToInt(Opening::n).sum();
        }

        double doorWidth() {
            return openings().stream().filter(Opening::door).mapToDouble(o -> o.w() * o.n()).sum();
        }
    }

    /** The surfaces by the element names the sketch and the manual editor write: «Підлога», «Стеля», «Стін…», «Периметр». */
    public static Room roomOf(MeasurementsResponse.Room r) {
        List<UUID> floor = new ArrayList<>();
        List<UUID> ceilings = new ArrayList<>();
        List<Wall> walls = new ArrayList<>();
        BigDecimal floorArea = BigDecimal.ZERO;
        BigDecimal ceilingArea = BigDecimal.ZERO;
        UUID perimeter = null;
        BigDecimal perimeterLength = null;
        for (MeasurementsResponse.Item i : r.items()) {
            String n = i.name() == null ? "" : i.name().trim().toLowerCase(Locale.ROOT);
            BigDecimal result = i.result() == null ? BigDecimal.ZERO : i.result();
            if (i.type() == MeasurementType.SURFACE && n.startsWith("підлог")) {
                floor.add(i.id());
                floorArea = floorArea.add(result);
            } else if (i.type() == MeasurementType.SURFACE && n.startsWith("стел")) {
                ceilings.add(i.id());
                ceilingArea = ceilingArea.add(result);
            } else if (i.type() == MeasurementType.SURFACE && n.startsWith("стін")) {
                walls.add(wallOf(i.id(), result, i.payload()));
            } else if (i.type() == MeasurementType.LINEAR && n.startsWith("периметр") && perimeter == null
                    && result.signum() > 0) {
                perimeter = i.id();
                perimeterLength = result;
            }
        }
        return new Room(r.id(), r.name(), kindOf(r.name()), floor, floorArea, ceilings, ceilingArea, walls, perimeter,
                perimeterLength);
    }

    static Wall wallOf(UUID id, BigDecimal area, JsonNode payload) {
        String unit = payload == null || payload.get("unit") == null || payload.get("unit").isNull()
                ? null : payload.get("unit").asString();
        double f = "MM".equals(unit) ? 0.001 : "CM".equals(unit) ? 0.01 : 1;
        Double length = null;
        Double height = null;
        JsonNode segs = payload == null ? null : payload.get("segments");
        if (segs != null && segs.isArray()) {
            double l = 0;
            double h = 0;
            boolean rect = !segs.isEmpty();
            for (JsonNode s : segs) {
                JsonNode shape = s.get("shape");
                JsonNode v = s.get("values");
                if (shape != null && "rect".equals(shape.asString()) && v != null) {
                    l += v.path("a").asDouble(0) * f;
                    h = Math.max(h, v.path("b").asDouble(0) * f);
                } else if (shape == null && s.get("l") != null) {
                    // A pre-shapes rectangle, metres.
                    l += s.path("l").asDouble(0);
                    h = Math.max(h, s.path("w").asDouble(0));
                } else {
                    rect = false;
                }
            }
            if (rect) {
                length = l;
                height = h;
            }
        }
        List<Opening> openings = new ArrayList<>();
        JsonNode ops = payload == null ? null : payload.get("openings");
        if (ops != null && ops.isArray()) {
            for (JsonNode o : ops) {
                int n = o.get("n") == null || o.get("n").isNull() ? 1 : Math.max(0, o.get("n").asInt(1));
                openings.add(new Opening(o.path("w").asDouble(0) * f, o.path("h").asDouble(0) * f, n));
            }
        }
        return new Wall(id, area, length, height, unit, openings);
    }

    // ---- the kinds of work ------------------------------------------------------------------------------------

    /**
     * One chip of «Скласти кошторис?». The order is the order the work is done in a room — the lines follow it.
     * {@code mine} = the profile trades that make it «Твоє»; {@code trade} = where his rows for it usually sit.
     */
    public enum Group {
        PLASTER("Штукатурка", Trade.PAINTER, EnumSet.of(Trade.BUILDER)),
        DRYWALL("Гіпсокартон", Trade.DRYWALL, EnumSet.of(Trade.DRYWALL)),
        ELECTRICAL("Електрика", Trade.ELECTRICAL, EnumSet.of(Trade.ELECTRICAL)),
        PLUMBING("Сантехніка", Trade.PLUMBING, EnumSet.of(Trade.PLUMBING)),
        TILING("Плитка", Trade.TILING, EnumSet.of(Trade.TILING)),
        PAINTING("Малярні роботи", Trade.PAINTER, EnumSet.of(Trade.PAINTER)),
        FLOORING("Підлоги", Trade.FLOORING, EnumSet.of(Trade.FLOORING));

        public final String label;
        public final Trade trade;
        final Set<Trade> mine;

        Group(String label, Trade trade, Set<Trade> mine) {
            this.label = label;
            this.trade = trade;
            this.mine = mine;
        }

        public static Group of(String key) {
            for (Group g : values()) if (g.name().equals(key)) return g;
            return null;
        }
    }

    // ---- the questions ------------------------------------------------------------------------------------------

    /** One row of a COUNTS / ROOMS question: a room and what is counted in it. */
    public record Row(UUID room, String roomName, String what, int n) {}

    public record Option(String key, String label) {}

    /**
     * @param kind   YES_NO / CHOICE (one of {@code options}) / NUMBER / COUNTS (rows, «−/+») / ROOMS (rows, on/off)
     * @param group  the chip it belongs to; null = asked whatever is ticked (the height)
     * @param value  the typical choice; {@code number} the typical number
     */
    public record Question(String key, Group group, String kind, String title, List<Option> options, String value,
                           BigDecimal number, List<Row> rows) {}

    static final String YES = "YES";
    static final String NO = "NO";
    private static final List<Option> YES_NO = List.of(new Option(YES, "Так"), new Option(NO, "Ні"));

    /** The height asked when walls came without one; pre-filled, «типово — виправ». */
    static final BigDecimal TYPICAL_HEIGHT = new BigDecimal("2.7");

    /** Typical points per room kind: sockets, switches, lights — shown, corrected with «−/+». */
    static int[] typicalPoints(Kind k) {
        return switch (k) {
            case KITCHEN -> new int[] {6, 1, 2};
            case BATH -> new int[] {1, 1, 2};
            case WC -> new int[] {0, 1, 1};
            case HALL -> new int[] {2, 2, 2};
            case BALCONY -> new int[] {1, 1, 1};
            case STORAGE -> new int[] {0, 1, 1};
            case ROOM -> new int[] {4, 1, 1};
        };
    }

    /** Typical water / drain points of a wet room. */
    static int[] typicalWater(Kind k) {
        return switch (k) {
            case BATH -> new int[] {5, 4};
            case WC -> new int[] {1, 1};
            case KITCHEN -> new int[] {3, 2};
            default -> new int[] {0, 0};
        };
    }

    /** Where tile goes by default: a bathroom / WC floor and walls, a kitchen apron, nothing elsewhere. */
    static Set<String> typicalTile(Kind k) {
        return switch (k) {
            case BATH, WC -> Set.of("FLOOR", "WALLS");
            case KITCHEN -> Set.of("APRON");
            default -> Set.of();
        };
    }

    /** The «Висота стель» question, when walls came without a height. */
    public static Question heightQuestion() {
        return new Question("height", null, "NUMBER", "Висота стель, м", List.of(), null, TYPICAL_HEIGHT, List.of());
    }

    /** What each kind of work asks — and only that. {@code formats}: his tile sizes, the most used first. */
    public static List<Question> questions(Group g, List<Room> rooms, List<String> formats) {
        List<Question> out = new ArrayList<>();
        switch (g) {
            case PAINTING -> out.add(new Question("painting.ceilings", g, "YES_NO", "Стелі теж фарбуємо?", YES_NO, YES,
                    null, List.of()));
            case PLASTER -> out.add(new Question("plaster.ceilings", g, "YES_NO", "Стелі теж штукатуримо?", YES_NO, NO,
                    null, List.of()));
            case DRYWALL -> out.add(new Question("drywall.where", g, "CHOICE", "Що обшиваємо гіпсокартоном?",
                    List.of(new Option("CEILING", "Стелю"), new Option("WALLS", "Стіни"), new Option("BOTH", "Обидва")),
                    "CEILING", null, List.of()));
            case TILING -> {
                List<Row> rows = new ArrayList<>();
                for (Room r : rooms) {
                    Set<String> on = typicalTile(r.kind());
                    rows.add(new Row(r.id(), r.name(), "FLOOR", on.contains("FLOOR") ? 1 : 0));
                    rows.add(new Row(r.id(), r.name(), "WALLS", on.contains("WALLS") ? 1 : 0));
                    if (r.kind() == Kind.KITCHEN) rows.add(new Row(r.id(), r.name(), "APRON", 1));
                }
                out.add(new Question("tiling.where", g, "ROOMS", "Де плитка?", List.of(), null, null, rows));
                Double h = rooms.stream().map(Room::height).filter(x -> x != null).max(Double::compare).orElse(null);
                out.add(new Question("tiling.height", g, "NUMBER", "Висота плитки на стінах, м", List.of(), null,
                        h == null ? TYPICAL_HEIGHT : BigDecimal.valueOf(h).setScale(2, RoundingMode.HALF_UP), List.of()));
                List<Option> opts = formats.stream().limit(4).map(f -> new Option(f, f)).toList();
                if (!opts.isEmpty()) {
                    out.add(new Question("tiling.format", g, "CHOICE", "Формат плитки", opts, opts.get(0).key(), null,
                            List.of()));
                }
            }
            case FLOORING -> out.add(new Question("flooring.cover", g, "CHOICE", "Яке покриття?",
                    List.of(new Option("LAMINATE", "Ламінат"), new Option("VINYL", "Кварцвініл"),
                            new Option("SCREED", "Стяжка"), new Option("OTHER", "Інше")), "LAMINATE", null, List.of()));
            case ELECTRICAL -> {
                List<Row> rows = new ArrayList<>();
                for (Room r : rooms) {
                    int[] p = typicalPoints(r.kind());
                    rows.add(new Row(r.id(), r.name(), "SOCKETS", p[0]));
                    rows.add(new Row(r.id(), r.name(), "SWITCHES", p[1]));
                    rows.add(new Row(r.id(), r.name(), "LIGHTS", p[2]));
                }
                out.add(new Question("electrical.points", g, "COUNTS", "Точки в кімнатах", List.of(), null, null, rows));
                out.add(new Question("electrical.panel", g, "YES_NO", "Щит міняємо?", YES_NO, NO, null, List.of()));
                out.add(new Question("electrical.wall", g, "CHOICE", "Штроби в чому?",
                        List.of(new Option("CONCRETE", "Бетон"), new Option("BRICK", "Цегла"),
                                new Option("AERATED", "Газоблок")), "BRICK", null, List.of()));
                out.add(new Question("electrical.lights", g, "YES_NO", "Світильники вішаємо?", YES_NO, NO, null,
                        List.of()));
            }
            case PLUMBING -> {
                List<Room> wet = rooms.stream().filter(r -> wet(r.kind())).toList();
                List<Row> rows = new ArrayList<>();
                for (Room r : wet.isEmpty() ? rooms : wet) {
                    int[] p = typicalWater(r.kind());
                    rows.add(new Row(r.id(), r.name(), "WATER", p[0]));
                    rows.add(new Row(r.id(), r.name(), "DRAIN", p[1]));
                }
                out.add(new Question("plumbing.points", g, "COUNTS", "Точки води й каналізації", List.of(), null, null,
                        rows));
            }
        }
        return out;
    }

    // ---- the answers ----------------------------------------------------------------------------------------------

    /** The master's answers by question key; anything missing takes the typical answer. */
    public record Answers(Map<String, String> choices, Map<String, BigDecimal> numbers, Map<String, List<Row>> rows) {

        String choice(Question q) {
            String v = choices.get(q.key());
            return v != null && q.options().stream().anyMatch(o -> o.key().equals(v)) ? v : q.value();
        }

        BigDecimal number(Question q, BigDecimal min, BigDecimal max) {
            BigDecimal v = numbers.get(q.key());
            return v != null && v.compareTo(min) >= 0 && v.compareTo(max) <= 0 ? v : q.number();
        }

        /** A row's count: his, else the typical one; a room that is not this object's is never read. */
        int count(Question q, UUID room, String what) {
            List<Row> his = rows.get(q.key());
            if (his != null) {
                for (Row r : his) {
                    if (r.room().equals(room) && r.what().equals(what)) return Math.max(0, Math.min(99, r.n()));
                }
            }
            return q.rows().stream().filter(r -> r.room().equals(room) && r.what().equals(what)).mapToInt(Row::n)
                    .findFirst().orElse(0);
        }
    }

    // ---- the lines ------------------------------------------------------------------------------------------------

    /** Where a line's quantity comes from. */
    public enum Source { REFS, COUNT, ASK }

    /**
     * One line to make. {@code candidates}: the names that fit, first = the default; {@code refs}: the measured
     * elements whose sum is the quantity (REFS); {@code quantity}: a count or a computed length / area (COUNT);
     * ASK = a one-number question on «Ціна» ({@code markup} = may be pre-filled «з розмітки»).
     */
    public record Planned(Group group, UUID room, String roomName, int roomIndex, int order, List<String> candidates,
                          Unit unit, Source source, List<UUID> refs, BigDecimal quantity, boolean markup) {}

    /** Protection is the first line of a room and clean-up the last, whichever kinds of work asked for them. */
    static final int FIRST = -1_000;
    static final int LAST = 1_000_000;

    static final List<String> PROTECT = List.of("Захист підлоги картоном", "Укривання підлоги плівкою");
    static final List<String> CLEANUP = List.of("Прибирання приміщення після робіт");

    /** Builds every line of the ticked kinds of work for the rooms, from the answers. */
    public static List<Planned> plan(List<Group> groups, List<Room> rooms, Answers a, List<String> formats) {
        List<Planned> out = new ArrayList<>();
        boolean tilingOn = groups.contains(Group.TILING);
        for (Group g : groups) {
            List<Question> qs = questions(g, rooms, formats);
            for (int ri = 0; ri < rooms.size(); ri++) {
                planRoom(out, g, rooms.get(ri), ri, qs, a, rooms, tilingOn);
            }
            planObject(out, g, rooms.size(), qs, a);
        }
        return out;
    }

    private static Question q(List<Question> qs, String key) {
        return qs.stream().filter(x -> x.key().equals(key)).findFirst().orElse(null);
    }

    private static void planRoom(List<Planned> out, Group g, Room r, int ri, List<Question> qs, Answers a, List<Room> all,
                                 boolean tilingOn) {
        Lines l = new Lines(out, g, r, ri);
        switch (g) {
            case PAINTING -> {
                boolean ceilings = YES.equals(a.choice(q(qs, "painting.ceilings")));
                // Walls under tile are not painted: none when tiled to the ceiling, the rest above a lower tile line.
                BigDecimal painted = paintedWalls(tilingOn, all, r, a);
                boolean walls = painted == null ? !r.walls().isEmpty() : painted.signum() > 0;
                if (!walls && (!ceilings || r.ceilings().isEmpty())) return;
                l.floor(FIRST, PROTECT);
                l.painted(1, ceilings, painted, List.of("Грунтування перед шпаклівкою"), null);
                l.painted(2, ceilings, painted, List.of("Шпаклювання фінішне (2–4 рази)", "Шпаклівка стін під фарбування"),
                        List.of("Шпаклювання фінішне (2–4 рази)", "Шпаклівка стелі під фарбування"));
                l.painted(3, ceilings, painted, List.of("Шліфування стін/стель (фінішне)"), null);
                l.painted(4, ceilings, painted, List.of("Грунт-фарба (праймер під фарбу)"), null);
                l.painted(5, ceilings, painted, List.of("Фарбування стін/стель (білий)"),
                        List.of("Фарбування стін/стель (білий)", "Фарбування стелі водоемульсійною фарбою"));
                l.floor(LAST, CLEANUP);
            }
            case PLASTER -> {
                boolean ceilings = YES.equals(a.choice(q(qs, "plaster.ceilings")));
                if (r.walls().isEmpty() && (!ceilings || r.ceilings().isEmpty())) return;
                l.floor(FIRST, PROTECT);
                l.surfaces(1, ceilings, List.of("Грунтування основи перед штукатуркою, армуванням"), null);
                l.surfaces(2, ceilings, List.of("Штукатурні роботи"),
                        List.of("Ручна штукатурка стелі по маяках", "Штукатурні роботи"));
                l.surfaces(3, ceilings, List.of("Шліфування штукатурки"), null);
                l.floor(LAST, CLEANUP);
            }
            case DRYWALL -> {
                String where = a.choice(q(qs, "drywall.where"));
                boolean walls = !"CEILING".equals(where);
                boolean ceilings = !"WALLS".equals(where);
                if ((!walls || r.walls().isEmpty()) && (!ceilings || r.ceilings().isEmpty())) return;
                l.floor(FIRST, PROTECT);
                if (walls) l.walls(1, List.of("Монтаж гіпсокартону на стіни"));
                if (ceilings) l.ceilings(2, List.of("Монтаж гіпсокартону на стелю рівну"));
                l.surfacesOnly(3, walls, ceilings, List.of("Шпаклювання швів ГКЛ та шурупів зі шліфуванням"));
                l.floor(LAST, CLEANUP);
            }
            case TILING -> {
                Question where = q(qs, "tiling.where");
                boolean floor = a.count(where, r.id(), "FLOOR") > 0;
                boolean walls = a.count(where, r.id(), "WALLS") > 0;
                boolean apron = r.kind() == Kind.KITCHEN && a.count(where, r.id(), "APRON") > 0;
                if (!floor && !walls && !apron) return;
                Question fq = q(qs, "tiling.format");
                String format = fq == null ? "Укладання плитки 300х600" : a.choice(fq);
                BigDecimal tileHeight = a.number(q(qs, "tiling.height"), new BigDecimal("0.1"), new BigDecimal("6"));
                Tiled tiled = tiledWalls(r, tileHeight);
                l.floor(FIRST, PROTECT);
                if (floor || walls) {
                    l.tile(1, List.of("Ґрунтування поверхні"), floor, walls, tiled);
                    if (r.kind() == Kind.BATH && floor) l.floor(2, List.of("Нанесення гідроізоляційної мастики у 2 шари"));
                    l.tile(3, List.of(format), floor, walls, tiled);
                    l.tile(4, List.of("Заповнення швів цементною сумішшю"), floor, walls, tiled);
                }
                // The apron's size is in no sketch: one number on «Ціна».
                if (apron) l.ask(5, List.of(format), Unit.M2, false);
                l.floor(LAST, CLEANUP);
            }
            case FLOORING -> {
                if (r.kind() == Kind.BATH || r.kind() == Kind.WC || r.kind() == Kind.BALCONY || r.floor().isEmpty()) return;
                if (tiledFloor(tilingOn, all, r, a)) return;
                String cover = a.choice(q(qs, "flooring.cover"));
                switch (cover) {
                    case "VINYL" -> {
                        l.floor(1, List.of("Укладання замкового кварцвінілу (SPC) на підкладку"));
                        l.skirting(2);
                    }
                    case "SCREED" -> {
                        l.floor(1, List.of("Ґрунтування основи під стяжку"));
                        l.floor(2, List.of("Встановлення маяків для стяжки"));
                        BigDecimal total = flooredArea(all, a, tilingOn);
                        l.floor(3, List.of(total.compareTo(new BigDecimal("20")) <= 0
                                ? "Цементно-піщана стяжка до 20м2" : "Цементно-піщана стяжка понад 20м2"));
                    }
                    case "OTHER" -> l.floor(1, List.of("Укладання покриття підлоги"));
                    default -> {
                        l.floor(1, List.of("Укладання ламінату прямим способом"));
                        l.skirting(2);
                    }
                }
            }
            case ELECTRICAL -> {
                Question pts = q(qs, "electrical.points");
                int sockets = a.count(pts, r.id(), "SOCKETS");
                int switches = a.count(pts, r.id(), "SWITCHES");
                int lights = a.count(pts, r.id(), "LIGHTS");
                String wall = a.choice(q(qs, "electrical.wall"));
                String in = switch (wall) {
                    case "CONCRETE" -> "в бетоні";
                    case "AERATED" -> "в газоблоці";
                    default -> "в цеглі";
                };
                int boxes = sockets + switches;
                if (boxes > 0) {
                    l.count(1, List.of("Отвір для підрозетника " + in), Unit.PIECE, boxes);
                    l.count(2, List.of("Монтаж підрозетника"), Unit.PIECE, boxes);
                    if (r.kind() == Kind.BATH && sockets > 0) {
                        l.count(3, List.of("Установка та підключення вологозахищеної розетки IP44"), Unit.PIECE, sockets);
                        if (switches > 0) l.count(3, List.of("Установка та підключення розеток та вимикачів"), Unit.PIECE, switches);
                    } else {
                        l.count(3, List.of("Установка та підключення розеток та вимикачів"), Unit.PIECE, boxes);
                    }
                }
                if (lights > 0) {
                    boolean hang = YES.equals(a.choice(q(qs, "electrical.lights")));
                    l.count(4, List.of(hang ? "Установка та підключення підвісного світильника, люстри простої"
                            : "Вивід кабелю під світильник або техніку з клемником"), Unit.PIECE, lights);
                }
            }
            case PLUMBING -> {
                Question pts = q(qs, "plumbing.points");
                int water = a.count(pts, r.id(), "WATER");
                int drain = a.count(pts, r.id(), "DRAIN");
                if (water > 0) l.count(1, List.of("Виводи по точках з кінцевим елементом"), Unit.POINT, water);
                if (drain > 0) l.count(2, List.of("Виводи каналізації по точках"), Unit.POINT, drain);
            }
        }
    }

    /** What belongs to the object, not a room: chases, cable, the panel. */
    private static void planObject(List<Planned> out, Group g, int roomCount, List<Question> qs, Answers a) {
        if (g != Group.ELECTRICAL) return;
        Question pts = q(qs, "electrical.points");
        int any = pts.rows().stream().mapToInt(r -> a.count(pts, r.room(), r.what())).sum();
        Lines l = new Lines(out, g, null, roomCount);
        if (any > 0) {
            String wall = a.choice(q(qs, "electrical.wall"));
            String chase = switch (wall) {
                case "CONCRETE" -> "Штроблення під електрокабель 20х20 мм (в бетоні)";
                case "AERATED" -> "Штроблення під електрокабель 20х20 в газоблоці";
                default -> "Штроблення під електрокабель 20х20 мм (в цеглі)";
            };
            l.ask(1, List.of(chase), Unit.LINEAR_METER, true);
            l.ask(2, List.of("Прокладка кабелю перерізом до 2,5 мм² в гофрованій трубі"), Unit.LINEAR_METER, true);
        }
        if (YES.equals(a.choice(q(qs, "electrical.panel")))) {
            l.count(3, List.of("Демонтаж старого електрощита"), Unit.PIECE, 1);
            l.count(4, List.of("Монтаж електрощита накладного 12-36 модулів"), Unit.PIECE, 1);
            l.ask(5, List.of("Збірка та комутація електрощита, за 1 модуль"), Unit.PIECE, false);
        }
    }

    /**
     * The walls left to paint when «Плитка» is ticked and this room's walls are tiled: 0 when tiled to the ceiling, the
     * area above the tile line otherwise; null = no tile on these walls (paint them all, tied to the measurements).
     */
    static BigDecimal paintedWalls(boolean tilingOn, List<Room> all, Room r, Answers a) {
        if (!tilingOn || r.walls().isEmpty()) return null;
        List<Question> tq = questions(Group.TILING, all, List.of());
        if (a.count(tq.get(0), r.id(), "WALLS") <= 0) return null;
        Tiled t = tiledWalls(r, a.number(tq.get(1), new BigDecimal("0.1"), new BigDecimal("6")));
        return t.whole() ? BigDecimal.ZERO : r.wallArea().subtract(t.area()).max(BigDecimal.ZERO);
    }

    /** A room whose floor is tiled gets no other floor covering — when «Плитка» is ticked at all. */
    private static boolean tiledFloor(boolean tilingOn, List<Room> all, Room r, Answers a) {
        if (!tilingOn) return false;
        Question where = questions(Group.TILING, all, List.of()).get(0);
        return a.count(where, r.id(), "FLOOR") > 0;
    }

    /** The floor area the screed covers: every room the floor work goes into (it picks «до / понад 20 м²»). */
    private static BigDecimal flooredArea(List<Room> all, Answers a, boolean tilingOn) {
        BigDecimal sum = BigDecimal.ZERO;
        for (Room r : all) {
            if (r.kind() == Kind.BATH || r.kind() == Kind.WC || r.kind() == Kind.BALCONY) continue;
            if (tiledFloor(tilingOn, all, r, a)) continue;
            sum = sum.add(r.floorArea());
        }
        return sum;
    }

    /** Tile on the walls up to {@code height}: the walls themselves when it is the room's height, else computed. */
    record Tiled(boolean whole, BigDecimal area) {}

    static Tiled tiledWalls(Room r, BigDecimal height) {
        Double roomHeight = r.height();
        // Tile cannot run above the wall: the room's height or more is the whole wall.
        if (height == null || roomHeight == null || height.doubleValue() >= roomHeight - 0.005) {
            return new Tiled(true, r.wallArea());
        }
        double h = height.doubleValue();
        double area = r.wallLength() * h;
        for (Opening o : r.openings()) {
            // A door from the floor; a window taken on a 0,9 m sill.
            double overlap = o.door() ? Math.min(h, o.h()) : Math.max(0, Math.min(h, 0.9 + o.h()) - 0.9);
            area -= o.w() * overlap * o.n();
        }
        return new Tiled(false, BigDecimal.valueOf(Math.max(0, area)).setScale(2, RoundingMode.HALF_UP));
    }

    /** Collects one room's lines of one kind of work. */
    private record Lines(List<Planned> out, Group g, Room r, int ri) {

        void floor(int order, List<String> names) {
            if (r.floor().isEmpty()) return;
            out.add(planned(order, names, Unit.M2, Source.REFS, r.floor(), r.floorArea(), false));
        }

        void walls(int order, List<String> names) {
            if (r.walls().isEmpty()) return;
            out.add(planned(order, names, Unit.M2, Source.REFS, r.wallIds(), r.wallArea(), false));
        }

        void ceilings(int order, List<String> names) {
            if (r.ceilings().isEmpty()) return;
            out.add(planned(order, names, Unit.M2, Source.REFS, r.ceilings(), r.ceilingArea(), false));
        }

        /** Walls and, if asked, ceilings — one line when the same name fits both, two when the ceiling has its own. */
        void surfaces(int order, boolean ceilings, List<String> wallNames, List<String> ceilingNames) {
            if (ceilingNames == null || !ceilings) {
                surfacesOnly(order, true, ceilings, wallNames);
                return;
            }
            walls(order, wallNames);
            ceilings(order, ceilingNames);
        }

        /** Painting: {@code painted} null = every wall (tied to them), else that many m² of wall (computed). */
        void painted(int order, boolean ceilings, BigDecimal painted, List<String> wallNames, List<String> ceilingNames) {
            if (painted == null) {
                surfaces(order, ceilings, wallNames, ceilingNames);
                return;
            }
            if (painted.signum() > 0) {
                out.add(planned(order, wallNames, Unit.M2, Source.COUNT, List.of(), painted, false));
            }
            if (ceilings) ceilings(order, ceilingNames == null ? wallNames : ceilingNames);
        }

        void surfacesOnly(int order, boolean walls, boolean ceilings, List<String> names) {
            List<UUID> refs = new ArrayList<>();
            BigDecimal area = BigDecimal.ZERO;
            if (walls) {
                refs.addAll(r.wallIds());
                area = area.add(r.wallArea());
            }
            if (ceilings) {
                refs.addAll(r.ceilings());
                area = area.add(r.ceilingArea());
            }
            if (refs.isEmpty()) return;
            out.add(planned(order, names, Unit.M2, Source.REFS, refs, area, false));
        }

        void tile(int order, List<String> names, boolean floor, boolean walls, Tiled tiled) {
            if (walls && !tiled.whole()) {
                // Walls to a height other than the room's: computed, not tied to the walls.
                if (floor) floor(order, names);
                if (tiled.area().signum() > 0) {
                    out.add(planned(order, names, Unit.M2, Source.COUNT, List.of(), tiled.area(), false));
                }
                return;
            }
            List<UUID> refs = new ArrayList<>();
            BigDecimal area = BigDecimal.ZERO;
            if (floor) {
                refs.addAll(r.floor());
                area = area.add(r.floorArea());
            }
            if (walls) {
                refs.addAll(r.wallIds());
                area = area.add(r.wallArea());
            }
            if (refs.isEmpty()) return;
            out.add(planned(order, names, Unit.M2, Source.REFS, refs, area, false));
        }

        /** Skirting: the perimeter less the doors — only when the sketch gave the perimeter. */
        void skirting(int order) {
            if (r.perimeter() == null || r.perimeterLength() == null) return;
            BigDecimal len = r.perimeterLength().subtract(BigDecimal.valueOf(r.doorWidth()))
                    .setScale(2, RoundingMode.HALF_UP);
            if (len.signum() <= 0) return;
            out.add(planned(order, List.of("Монтаж плінтуса пластик", "Монтаж плінтуса шпонованого МДФ",
                    "Монтаж плінтуса дерев'яного"), Unit.LINEAR_METER, Source.COUNT, List.of(), len, false));
        }

        void count(int order, List<String> names, Unit unit, int n) {
            if (n <= 0) return;
            out.add(planned(order, names, unit, Source.COUNT, List.of(), BigDecimal.valueOf(n), false));
        }

        void ask(int order, List<String> names, Unit unit, boolean markup) {
            out.add(planned(order, names, unit, Source.ASK, List.of(), null, markup));
        }

        private Planned planned(int order, List<String> names, Unit unit, Source source, List<UUID> refs,
                                BigDecimal quantity, boolean markup) {
            // A measured surface that came out 0 (no height yet) is asked, never a 0 line.
            if (source == Source.REFS && (quantity == null || quantity.signum() <= 0)) {
                source = Source.ASK;
                refs = List.of();
                quantity = null;
            }
            return new Planned(g, r == null ? null : r.id(), r == null ? null : r.name(), ri, order, names, unit,
                    source, refs, quantity, markup);
        }
    }
}
