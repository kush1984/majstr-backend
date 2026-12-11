package com.majstr.backend.service.measurement;

import com.majstr.backend.dto.MeasurementsResponse;
import com.majstr.backend.dto.SketchCommitRequest;
import com.majstr.backend.dto.SketchParseResponse;
import com.majstr.backend.entity.MeasurementType;
import com.majstr.backend.entity.Unit;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.AiExtractionException;
import com.majstr.backend.exception.CatalogImportException;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.feature.Feature;
import com.majstr.backend.feature.FeatureGuard;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.service.ProjectService;
import com.majstr.backend.service.ai.AiInput;
import com.majstr.backend.service.ai.AiExtractors;
import com.majstr.backend.service.ai.AiFlow;
import com.majstr.backend.service.ai.JsonExtractor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Collections;
import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Recognise a hand-drawn room sketch photo into a DRAFT set of measurement rooms/elements
 * via LLM vision — PRO-gated ({@code Feature.SKETCH_IMPORT}). One of six prompts sharing the
 * {@link com.majstr.backend.service.ai.JsonExtractor} seam, so which provider answers is
 * {@code app.ai.provider}'s business and not this class's.
 *
 * <p>{@code parse} normalises the model's output into the same payload shape the manual editor
 * uses (so the review screen redraws the identical schema for the master to compare against the
 * photo) and computes each {@code result} with {@link MeasurementCalc} — the model never
 * calculates area. Unreadable sizes are left blank + flagged (low confidence), never guessed.
 * Nothing is written; the image is discarded. {@code commit} creates the master-confirmed set
 * via {@link MeasurementService#createFromSketch} (result recomputed server-side).</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SketchImportService {

    /** The shapes the schema module knows — the LLM must return one of these or the plane is dropped. */
    private static final Set<String> SHAPES = Set.of("rect", "lshape", "trap", "attic", "tri", "cut", "poly");

    private final FeatureGuard featureGuard;
    private final UserRepository userRepository;
    private final ProjectService projectService;
    /** Whichever model `app.ai.flows.sketch` names. */
    private final AiExtractors extractors;
    private final MeasurementService measurementService;
    private final MeasurementCalc calc;
    private final ObjectMapper objectMapper;

    // ---- parse ----------------------------------------------------------------

    /** One photographed sheet on its way in. */
    public record Upload(String filename, String contentType, byte[] bytes) {}

    /**
     * Beyond this the call is neither cheap nor legible. Same number as
     * {@link ProjectImportService#MAX_PDF_PAGES} on purpose — both entry points take sheets of the
     * same flat and share the "до 10 аркушів" message, so one cap is one thing to remember.
     */
    private static final int MAX_SHEETS = ProjectImportService.MAX_PDF_PAGES;

    public SketchParseResponse parse(UUID ownerId, UUID objectId, List<Upload> uploads) {
        featureGuard.requireFeature(loadUser(ownerId), Feature.SKETCH_IMPORT);
        projectService.loadOwned(objectId, ownerId); // existence + ownership (404 / 403)
        if (uploads == null || uploads.isEmpty()) {
            throw new CatalogImportException("error.import.empty");
        }
        if (uploads.size() > MAX_SHEETS) {
            throw new CatalogImportException("error.import.too-many-pages");
        }

        // All the sheets go into ONE call. They are pages of the same flat — a plan and its
        // schedule, or a sheet per floor — and read together the model can carry a room's name from
        // one to its sizes on another. Split across calls, each answer is a separate review and the
        // master merges them by hand.
        List<AiInput> content = new ArrayList<>();
        int n = 0;
        for (Upload up : uploads) {
            String mediaType = imageMediaType(up.filename(), up.contentType());
            if (mediaType == null) {
                throw new CatalogImportException("error.import.unsupported");
            }
            n++;
            if (uploads.size() > 1) {
                // The label goes BEFORE its image: with several images in one message that is the
                // only way the model can refer to them apart, and a label placed after the last one
                // would read as part of the closing instruction.
                content.add(new AiInput.Text("SHEET " + n + " OF " + uploads.size() + ":"));
            }
            content.add(new AiInput.Image(mediaType, up.bytes()));
        }
        content.add(new AiInput.Text(uploads.size() == 1
                ? "Recognise this photographed sheet into rooms, surfaces and their sizes."
                : "The " + uploads.size() + " sheets above are the same flat. Read them together into"
                        + " rooms, surfaces and their sizes, and return each room once."));
        JsonExtractor reader = extractors.forFlow(AiFlow.SKETCH);
        SketchParseResponse first = toReview(reader.requestJson(content, SKETCH_PROMPT, SCHEMA));
        if (!needsSecondRead(first)) {
            return first;
        }
        // The model reads a hand-drawn sheet differently from run to run (owner, 2026-11-30: one
        // nameless empty room on prod, four rooms locally, the same sketch and model). An answer the
        // system can see is broken — an empty room, a walk that does not close — gets one more read,
        // and the better of the two is shown. A second failure is shown as it is, flagged.
        log.info("Sketch: first read incomplete ({} of {} rooms complete), reading again",
                completeRooms(first), first.rooms().size());
        SketchParseResponse second;
        try {
            second = toReview(reader.requestJson(content, SKETCH_PROMPT, SCHEMA));
        } catch (RuntimeException e) {
            return first; // the first read is still something to review
        }
        return completeRooms(second) > completeRooms(first) ? second : first;
    }

    /**
     * A hand-drawn answer worth a second read: no rooms, or a room with nothing in it — the model
     * failing, not the sheet. An outline that does not close is NOT read again: on a real sketch it is
     * usually the sheet's own figures that disagree (measured 2026-11-30: 5 of 6 reads of the lesson
     * sketch, both models), so a second read only doubles the wait; the master sees the gap and fixes it.
     */
    static boolean needsSecondRead(SketchParseResponse r) {
        if (PRINTED_PLAN.equals(r.sheetKind())) {
            return false; // a designer's plan is named and handed over, not read
        }
        return r.rooms().isEmpty() || r.rooms().stream().anyMatch(room -> room.items().isEmpty());
    }

    /**
     * Rooms the system could complete: something in it, and its floor (when it has one) an area —
     * a walk that closed with every side read. Walls waiting for a height do not count against it:
     * a missing height is the sheet's, not the read's.
     */
    static int completeRooms(SketchParseResponse r) {
        int n = 0;
        for (SketchParseResponse.Room room : r.rooms()) {
            if (room.items().isEmpty()) continue;
            boolean floorOk = room.items().stream()
                    .filter(i -> "Підлога".equals(i.name()))
                    .allMatch(i -> i.result() != null);
            if (floorOk) n++;
        }
        return n;
    }

    // ---- commit ---------------------------------------------------------------

    public MeasurementsResponse commit(UUID ownerId, UUID objectId, SketchCommitRequest req) {
        featureGuard.requireFeature(loadUser(ownerId), Feature.SKETCH_IMPORT);
        MeasurementsResponse tree = measurementService.createFromSketch(objectId, ownerId, req.rooms());
        int items = req.rooms().stream().mapToInt(r -> r.items().size()).sum();
        log.info("Sketch import for {} → object {} (+{} rooms, +{} elements)",
                ownerId, objectId, req.rooms().size(), items);
        return tree;
    }

    // ---- LLM JSON → review DTO -------------------------------------------------

    @SuppressWarnings("unchecked")
    private SketchParseResponse toReview(String json) {
        Map<String, Object> root;
        try {
            root = objectMapper.readValue(json, Map.class);
        } catch (Exception e) {
            log.error("Failed to parse sketch extraction JSON: {}", e.getMessage());
            throw new AiExtractionException("error.ai.unavailable", e);
        }

        String kind = sheetKind(root.get("sheetKind"));
        boolean passport = PASSPORT.equals(kind);
        // A passport is in metres by law (Постанова 488, п.60) — not left to the model's guess.
        String unitGuess = passport ? "M" : normUnit(str(root.get("unitGuess")));
        double factor = factor(unitGuess);

        List<Object> rawRooms = new ArrayList<>(asList(root.get("rooms")));
        if (passport) {
            // The model lists a passport's rooms in whatever order it read them (1, 3, 2, 4 on one
            // run, 1, 2, 3, 4 on the next); the review follows the passport's own numbers.
            rawRooms.sort(Comparator.comparing(ro -> numberKey(ro instanceof Map<?, ?> m ? str(m.get("number")) : null)));
        }

        List<SketchParseResponse.Room> rooms = new ArrayList<>();
        int roomNo = 0;
        for (Object ro : rawRooms) {
            if (!(ro instanceof Map<?, ?> rm)) continue;
            roomNo++;
            String roomName = roomName(str(rm.get("name")), str(rm.get("number")), roomNo);
            String roomConfidence = conf(rm.get("confidence"));
            Double printedArea = dbl(rm.get("printedArea"));

            List<SketchParseResponse.Item> items = new ArrayList<>();
            List<Object> outline = asList(rm.get("outline"));
            boolean built = !outline.isEmpty();
            if (built) {
                List<Map<String, Object>> sides = sidesOf(outline);
                String confidence = roomConfidence;
                String note = str(rm.get("note"));
                List<Integer> derived = closeTheWalk(sides);
                if (!derived.isEmpty()) {
                    // Computed, not read: the master checks it against the sheet.
                    confidence = "low";
                    String said = "сторону " + derived.stream().map(i -> String.valueOf(i + 1))
                            .reduce((x, y) -> x + " і " + y).orElse("")
                            + " пораховано із замикання контуру — звірте з аркушем";
                    note = note == null || note.isBlank() ? said : note + "; " + said;
                }
                Object height = passport ? passportHeight(rm.get("height")) : rm.get("height");
                for (Map<String, Object> im : roomFromOutline(sides, height, confidence, note)) {
                    SketchParseResponse.Item item = mapItem(im, unitGuess, factor);
                    if (item != null) items.add(item);
                }
                SketchParseResponse.Item perimeter = perimeterOf(new ArrayList<>(sides), factor);
                if (perimeter != null) items.add(perimeter);
            }
            for (Map<String, Object> im : splitWalls(asList(rm.get("items")))) {
                // A room the system built from its outline: a floor, ceiling or wall the model added
                // anyway would be counted twice.
                if (built && isRoomShell(str(im.get("name")))) continue;
                SketchParseResponse.Item item = mapItem(im, unitGuess, factor);
                if (item != null) items.add(item);
            }
            if (items.isEmpty()) {
                // A room with nothing in it is the model failing, not the sheet: keep its answer.
                log.warn("Sketch: room {} came back empty — model answer: {}", roomNo,
                        json.length() > 4000 ? json.substring(0, 4000) + "…" : json);
            }
            if (printedArea != null && printedArea > 0) {
                AreaCheck check = areaCheck(floorArea(items), printedArea, roomName);
                items = withAreaCheck(items, check);
                if (!check.matches()) roomConfidence = "low";
            }
            rooms.add(new SketchParseResponse.Room(roomName, roomConfidence, items));
        }

        List<String> warnings = new ArrayList<>();
        for (Object w : asList(root.get("warnings"))) {
            String s = str(w);
            if (s != null) warnings.add(s);
        }
        return new SketchParseResponse(kind, rooms, unitGuess, warnings);
    }

    static final String HAND_DRAWN = "HAND_DRAWN";
    static final String PASSPORT = "PASSPORT";
    static final String PRINTED_PLAN = "PRINTED_PLAN";

    /**
     * Anything but a clear HAND_DRAWN or PASSPORT is a designer's plan, named and not read.
     * Defaulting the other way would mean a model that forgot the field silently gets the кроки
     * treatment, which is the failure this field exists to stop.
     */
    static String sheetKind(Object raw) {
        String s = String.valueOf(str(raw)).toUpperCase(Locale.ROOT);
        return HAND_DRAWN.equals(s) || PASSPORT.equals(s) ? s : PRINTED_PLAN;
    }

    /**
     * Named by the system, the same way every read: «1 Тамбур» where the sheet gives both a number
     * and a purpose (the master finds the room on the passport by its number), «Приміщення 1» where
     * only the number is printed.
     */
    static String roomName(String name, String number, int roomNo) {
        if (name == null) return number != null ? "Приміщення " + number : "Кімната " + roomNo;
        if (number == null || name.startsWith(number + " ")) return name;
        return number + " " + name;
    }

    /**
     * A passport room number as a sort key: «2» before «10», «1а» right after «1», Roman-numbered
     * shared premises («III») and unnumbered rooms after every numbered one.
     */
    static String numberKey(String number) {
        if (number == null) return "~";
        Matcher m = Pattern.compile("^(\\d+)(.*)$").matcher(number.trim());
        return m.matches() ? String.format(Locale.ROOT, "%06d%s", Long.parseLong(m.group(1)), m.group(2)) : "}" + number;
    }

    /**
     * A passport height in metres: «H=2850» is the same field written in millimetres by some
     * offices — no room is ten metres high, so a figure over 10 is millimetres.
     */
    static Object passportHeight(Object raw) {
        Double h = dbl(raw);
        if (h == null) return raw;
        return h > 10 ? Math.round(h) / 1000.0 : h;
    }

    /**
     * How far the floor built from the sides may drift from the printed area and still be the same
     * room: the area is printed to one decimal (±0,05) and each side to two, so 3 % (and at least
     * 0,1 m²) covers rounding; a room that is not the rectangle its two sizes suggest misses by more.
     */
    static final double AREA_TOLERANCE = 0.03;

    record AreaCheck(boolean matches, String note) {}

    private static final Pattern REDUCED_AREA =
            Pattern.compile("балкон|лоджі|терас|веранд", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * The floor built from the sides against the area printed on the sheet — the check the model's
     * reading is held to (2026-08: a passport read as rectangles was off by 8 % and 16 % with nothing
     * on screen to say so). A balcony's printed area is already reduced by a coefficient (п.73), so it
     * never matches and always asks for a tape.
     */
    static AreaCheck areaCheck(BigDecimal floor, double printed, String roomName) {
        String p = area(printed);
        if (roomName != null && REDUCED_AREA.matcher(roomName).find()) {
            return new AreaCheck(false, "у техпаспорті " + p
                    + " м² — це площа з понижувальним коефіцієнтом, справжня підлога більша: заміряйте");
        }
        if (floor == null) {
            return new AreaCheck(false, "у техпаспорті " + p + " м² — розміри прочитано не всі, звірте");
        }
        double f = floor.doubleValue();
        if (Math.abs(f - printed) <= Math.max(0.1, printed * AREA_TOLERANCE)) {
            return new AreaCheck(true, "збігається з техпаспортом (" + p + " м²)");
        }
        return new AreaCheck(false, "за розмірами " + area(f) + " м², у техпаспорті " + p
                + " м² — кімната не прямокутна або цифру прочитано не так, звірте з аркушем");
    }

    private static String area(double v) {
        return String.format(Locale.ROOT, "%.2f", v).replaceAll("0$", "").replace('.', ',');
    }

    private static BigDecimal floorArea(List<SketchParseResponse.Item> items) {
        return items.stream().filter(i -> "Підлога".equals(i.name()))
                .map(SketchParseResponse.Item::result).filter(Objects::nonNull).findFirst().orElse(null);
    }

    /** The verdict on the floor and the ceiling — the two planes the printed area is about. */
    static List<SketchParseResponse.Item> withAreaCheck(List<SketchParseResponse.Item> items, AreaCheck check) {
        List<SketchParseResponse.Item> out = new ArrayList<>();
        for (SketchParseResponse.Item i : items) {
            if (!"Підлога".equals(i.name()) && !"Стеля".equals(i.name())) {
                out.add(i);
                continue;
            }
            String note = i.note() == null || i.note().isBlank() ? check.note() : i.note() + "; " + check.note();
            out.add(new SketchParseResponse.Item(i.type(), i.name(), i.unit(),
                    check.matches() ? i.confidence() : "low", note, i.payload(), i.result()));
        }
        return out;
    }

    /**
     * A grouped «Стіни» element — one plane per wall — becomes one element PER WALL, «Стіна N».
     * An element is the smallest thing an estimate line can pick, so a grouped one leaves the
     * master unable to plaster two walls and tile the third. The prompt already asks for one
     * element per wall; this is the guarantee when the model groups them anyway. Only the PLURAL
     * name splits: «Стіна торцева» drawn as rect + tri is one wall made of two figures. The group's
     * openings ride on its first wall, as they do in the project import's package.
     */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> splitWalls(List<Object> rawItems) {
        List<Map<String, Object>> out = new ArrayList<>();
        int wallNo = 0;
        for (Object io : rawItems) {
            if (!(io instanceof Map<?, ?> m)) continue;
            Map<String, Object> im = (Map<String, Object>) m;
            List<Object> planes = asList(im.get("planes"));
            String name = str(im.get("name"));
            boolean grouped = parseType(str(im.get("type"))) == MeasurementType.SURFACE
                    && name != null && name.toLowerCase(Locale.ROOT).startsWith("стіни")
                    && planes.size() > 1;
            if (!grouped) {
                out.add(im);
                continue;
            }
            for (int i = 0; i < planes.size(); i++) {
                Map<String, Object> wall = new LinkedHashMap<>(im);
                wall.put("name", "Стіна " + (++wallNo));
                wall.put("planes", List.of(planes.get(i)));
                if (i > 0) wall.put("openings", List.of());
                out.add(wall);
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private SketchParseResponse.Item mapItem(Map<String, Object> im, String unitGuess, double factor) {
        MeasurementType type = parseType(str(im.get("type")));
        Unit unit = type.unit();
        String name = str(im.get("name"));

        Map<String, Object> payload;
        switch (type) {
            case SURFACE -> {
                List<Map<String, Object>> segments = new ArrayList<>();
                for (Object po : asList(im.get("planes"))) {
                    if (!(po instanceof Map<?, ?> pm)) continue;
                    String shape = lower(str(pm.get("shape")));
                    if (shape == null || !SHAPES.contains(shape)) continue; // unknown shape → skip
                    if ("poly".equals(shape)) {
                        Map<String, Object> contour = polySegment(pm.get("sides"));
                        if (contour != null) segments.add(contour);
                        continue;
                    }
                    Map<String, Object> values = new LinkedHashMap<>();
                    if (pm.get("values") instanceof Map<?, ?> vm) {
                        // Capitals are the L-shape's gabarits (A×B); the rest are lowercase.
                        for (String key : List.of("A", "B", "a", "b", "c", "d", "h")) {
                            Double v = dbl(vm.get(key));
                            if (v != null && v > 0) values.put(key, v); // omit unreadable → blank field
                        }
                    }
                    Map<String, Object> seg = new LinkedHashMap<>();
                    seg.put("shape", shape);
                    String mode = str(pm.get("mode"));
                    if (mode != null) seg.put("mode", mode);
                    seg.put("values", values);
                    segments.add(seg);
                }
                List<Map<String, Object>> openings = new ArrayList<>();
                for (Object oo : asList(im.get("openings"))) {
                    if (!(oo instanceof Map<?, ?> om)) continue;
                    Double w = dbl(om.get("w"));
                    Double h = dbl(om.get("h"));
                    if (w != null && w > 0 && h != null && h > 0) {
                        openings.add(Map.of("w", w, "h", h, "n", 1));
                    }
                }
                payload = new LinkedHashMap<>();
                payload.put("unit", unitGuess); // surfaces carry the unit; openings share it
                payload.put("segments", segments);
                payload.put("openings", openings);
            }
            case PARTITION -> {
                Map<String, Object> p = asMap(im.get("partition"));
                payload = new LinkedHashMap<>();
                payload.put("height", metres(p.get("H"), factor));
                payload.put("width", metres(p.get("W"), factor));
                payload.put("depth", metres(p.get("D"), factor));
                payload.put("faces", faces(p.get("faces"), List.of("left", "right", "end", "top")));
            }
            case LINEAR -> {
                Map<String, Object> l = asMap(im.get("linear"));
                Integer qty = intOf(l.get("qty"));
                payload = new LinkedHashMap<>();
                payload.put("height", metres(l.get("H"), factor));
                payload.put("width", metres(l.get("W"), factor));
                payload.put("sides", faces(l.get("sides"), List.of("left", "right", "top", "bottom")));
                payload.put("qty", qty == null || qty < 1 ? 1 : qty);
            }
            default -> {
                return null;
            }
        }

        JsonNode node = objectMapper.valueToTree(payload);
        BigDecimal result = null;
        try {
            result = calc.compute(type, node);
        } catch (RuntimeException ex) {
            // Incomplete/invalid (an unreadable size) — leave the field blank, flag for a check.
        }
        // A ZERO result is not a measurement of nothing — it means nothing in this element was
        // readable (every plane dropped as an unknown shape, or a dimension left at 0). Only
        // SURFACE used to be caught, because Shapes throws on a=0; a dropped-plane surface and
        // an unreadable PARTITION/LINEAR both computed a clean 0.000 and kept the model's
        // original "high" confidence — a silent, confident zero straight into the review.
        if (result != null && result.signum() == 0) {
            result = null;
        }
        String confidence = result == null ? "low" : conf(im.get("confidence"));
        return new SketchParseResponse.Item(type, name, unit, confidence, str(im.get("note")), node, result);
    }

    /**
     * A "poly" plane — the room walked side by side (owner, 2026-11-30) — as the segment the editor
     * and {@code Shapes} read: {@code mode} the directions (R/D/L/U, one per side), {@code values}
     * s1…sN the lengths. An unreadable length is left out (a blank field, flagged by the null result),
     * an unknown direction drops the plane — a contour with a wrong turn is not that room.
     */
    static Map<String, Object> polySegment(Object rawSides) {
        StringBuilder dirs = new StringBuilder();
        Map<String, Object> values = new LinkedHashMap<>();
        for (Object so : asList(rawSides)) {
            if (!(so instanceof Map<?, ?> sm)) continue;
            String dir = str(sm.get("dir"));
            if (dir == null || !dir.trim().toUpperCase(Locale.ROOT).matches("[RDLU]")) {
                return null;
            }
            dirs.append(dir.trim().toUpperCase(Locale.ROOT));
            Double len = dbl(sm.get("len"));
            if (len != null && len > 0) values.put("s" + dirs.length(), len);
        }
        if (dirs.length() < 4) {
            return null;
        }
        Map<String, Object> simpler = simplestFigure(dirs.toString(), values);
        if (simpler != null) {
            return simpler;
        }
        Map<String, Object> seg = new LinkedHashMap<>();
        seg.put("shape", "poly");
        seg.put("mode", dirs.toString());
        seg.put("values", values);
        return seg;
    }

    // ---- the room the system builds from what the model read ---------------------

    static final String NO_HEIGHT_NOTE = "висоту не вказано";

    /**
     * The room's floor, ceiling and walls, built here from its outline walk — never drawn by the model
     * (owner, 2026-11-30: «по максимуму самим рахувати … щоб 2 рази … не отримуємо інший результат»).
     * Floor and ceiling are one plane each, the simplest figure the walk is ({@link #polySegment}:
     * rectangle, L, or the contour); a wall per side, its length × the room's height, with the openings
     * the model saw in that side. A missing height leaves every wall at b = 0 and says so. The result
     * is in the same raw shape the model's items use, so {@link #mapItem} computes and checks them all.
     */
    /** The model's outline as editable side maps — {@link #closeTheWalk} fills them in place. */
    static List<Map<String, Object>> sidesOf(List<Object> outline) {
        List<Map<String, Object>> sides = new ArrayList<>();
        for (Object so : outline) {
            if (so instanceof Map<?, ?> sm) {
                Map<String, Object> side = new LinkedHashMap<>();
                sm.forEach((k, v) -> side.put(String.valueOf(k), v));
                sides.add(side);
            }
        }
        return sides;
    }

    static List<Map<String, Object>> roomFromOutline(List<Map<String, Object>> sides, Object rawHeight,
                                                     String roomConfidence, String roomNote) {
        Double height = dbl(rawHeight);
        boolean hasHeight = height != null && height > 0;
        List<Map<String, Object>> out = new ArrayList<>();
        for (String name : List.of("Підлога", "Стеля")) {
            Map<String, Object> plane = new LinkedHashMap<>();
            plane.put("shape", "poly");
            plane.put("sides", sides);
            out.add(element(name, List.of(plane), List.of(), roomConfidence, roomNote));
        }
        int n = 0;
        for (Map<String, Object> side : sides) {
            n++;
            Double len = dbl(side.get("len"));
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("a", len == null ? 0 : len);
            values.put("b", hasHeight ? height : 0);
            Map<String, Object> plane = new LinkedHashMap<>();
            plane.put("shape", "rect");
            plane.put("mode", "");
            plane.put("values", values);
            out.add(element("Стіна " + n, List.of(plane), asList(side.get("openings")),
                    hasHeight ? roomConfidence : "low", hasHeight ? "" : NO_HEIGHT_NOTE));
        }
        return out;
    }

    /**
     * A side the model could not read is often not unknown at all: a walk with right angles must come
     * back to its start, so the lengths across add up to zero and so do the lengths down. When exactly
     * ONE side along an axis is missing, that axis's balance IS its length (owner, 2026-11-30: «по
     * максимуму самим рахувати»). Filled in place; returns the indexes filled. Two unknowns on an axis,
     * or a balance pointing the wrong way, leave the sides as they are — a guess is not a measurement.
     */
    static List<Integer> closeTheWalk(List<Map<String, Object>> sides) {
        List<Integer> filled = new ArrayList<>();
        for (String axis : List.of("RL", "DU")) {
            double balance = 0; // + along the axis's first letter
            Integer unknown = null;
            int unknowns = 0;
            for (int i = 0; i < sides.size(); i++) {
                String dir = str(sides.get(i).get("dir"));
                if (dir == null) return List.of();
                char d = dir.trim().toUpperCase(Locale.ROOT).charAt(0);
                if (axis.indexOf(d) < 0) continue;
                Double len = dbl(sides.get(i).get("len"));
                if (len == null || len <= 0) {
                    unknowns++;
                    unknown = i;
                } else {
                    balance += d == axis.charAt(0) ? len : -len;
                }
            }
            if (unknowns != 1) continue;
            char d = str(sides.get(unknown).get("dir")).trim().toUpperCase(Locale.ROOT).charAt(0);
            double len = d == axis.charAt(0) ? -balance : balance;
            if (len > 0) {
                sides.get(unknown).put("len", Math.round(len * 1000) / 1000.0);
                filled.add(unknown);
            }
        }
        filled.sort(Integer::compare);
        return filled;
    }

    private static Map<String, Object> element(String name, List<Object> planes, List<Object> openings,
                                               String confidence, String note) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("type", "SURFACE");
        e.put("name", name);
        e.put("unit", "M2");
        e.put("confidence", confidence);
        e.put("note", note == null ? "" : note);
        e.put("planes", planes);
        e.put("openings", openings);
        return e;
    }

    /**
     * The room's perimeter — Σ its outline's sides, in metres — as a «Периметр» run (LINEAR, length
     * mode): what skirting, a ceiling profile or a cornice is priced by. Only when every side was read:
     * a perimeter with a side missing would be a quiet under-count.
     */
    SketchParseResponse.Item perimeterOf(List<Object> outline, double factor) {
        double sum = 0;
        for (Object so : outline) {
            if (!(so instanceof Map<?, ?> sm)) return null;
            Double len = dbl(sm.get("len"));
            if (len == null || len <= 0) return null;
            sum += len;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("height", 0);
        payload.put("width", Math.round(sum * factor * 1000) / 1000.0);
        payload.put("sides", Map.of("left", false, "right", false, "top", true, "bottom", false));
        payload.put("qty", 1);
        payload.put("mode", "length");
        JsonNode node = objectMapper.valueToTree(payload);
        return new SketchParseResponse.Item(MeasurementType.LINEAR, "Периметр", Unit.LINEAR_METER, "high",
                null, node, calc.compute(MeasurementType.LINEAR, node));
    }

    /** «Підлога», «Стеля», «Стіна …» — what the system builds for a room with an outline. */
    static boolean isRoomShell(String name) {
        if (name == null) return false;
        String n = name.trim().toLowerCase(Locale.ROOT);
        return n.startsWith("підлог") || n.startsWith("стел") || n.startsWith("стін");
    }

    /**
     * The server, not the model, names the figure (owner, 2026-11-30: the same kind of room came back
     * once as «Г-подібна», once as a contour). A closed, fully read walk of FOUR sides is a rectangle
     * {a = its horizontal side, b = its vertical}; of SIX sides with one corner stepped in it is an L
     * {A×B the gabarits, a×b the cut corner}. Anything else — more sides, a side unread, a walk that
     * does not close — stays a contour, where the master sees the sides and the gap.
     */
    static Map<String, Object> simplestFigure(String dirs, Map<String, Object> values) {
        int n = dirs.length();
        if ((n != 4 && n != 6) || values.size() != n) {
            return null;
        }
        Map<String, Double> lens = new LinkedHashMap<>();
        values.forEach((k, v) -> lens.put(k, ((Number) v).doubleValue()));
        double area;
        try {
            area = Shapes.area("poly", dirs, lens);
        } catch (RuntimeException notAFigure) {
            return null;
        }
        List<Double> across = new ArrayList<>();
        List<Double> down = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            char d = dirs.charAt(i);
            double len = lens.get("s" + (i + 1));
            (d == 'R' || d == 'L' ? across : down).add(len);
        }
        if (across.size() != n / 2) {
            return null; // two sides in a row along one axis — not a plain rectangle or L
        }
        Map<String, Object> figure = new LinkedHashMap<>();
        Map<String, Object> v = new LinkedHashMap<>();
        if (n == 4) {
            figure.put("shape", "rect");
            v.put("a", Collections.max(across));
            v.put("b", Collections.max(down));
        } else {
            double big = Collections.max(across);
            double tall = Collections.max(down);
            double cut = big * tall - area; // the stepped-in corner's area
            // The cut corner is the pair of shorter sides whose product is that area. A tape-rounded
            // walk (5,01 against 5,00) closes within the tolerance but not exactly, so the closest pair
            // wins, within the same tolerance's share of the gabarit's area.
            Double a = null;
            Double b = null;
            double best = Double.MAX_VALUE;
            for (double w : across) {
                for (double h : down) {
                    double miss = Math.abs(w * h - cut);
                    if (w < big && h < tall && miss < best) {
                        best = miss;
                        a = w;
                        b = h;
                    }
                }
            }
            if (a == null || best > 2 * Shapes.POLY_CLOSE_TOLERANCE * big * tall) {
                return null;
            }
            figure.put("shape", "lshape");
            v.put("A", big);
            v.put("B", tall);
            v.put("a", a);
            v.put("b", b);
        }
        figure.put("mode", "");
        figure.put("values", v);
        return figure;
    }

    // ---- helpers --------------------------------------------------------------

    private User loadUser(UUID id) {
        return userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + id));
    }

    /** Convert a raw dimension in the sheet's unit to metres (PARTITION/LINEAR have no unit field). */
    private static double metres(Object raw, double factor) {
        Double v = dbl(raw);
        return v == null || v <= 0 ? 0 : v * factor;
    }

    private static Map<String, Object> faces(Object raw, List<String> keys) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> in = asMap(raw);
        for (String k : keys) {
            Object v = in.get(k);
            out.put(k, v instanceof Boolean b ? b : Boolean.parseBoolean(String.valueOf(v)));
        }
        return out;
    }

    private static MeasurementType parseType(String raw) {
        if (raw == null) return MeasurementType.SURFACE;
        String s = raw.trim().toUpperCase(Locale.ROOT);
        return switch (s) {
            case "PARTITION" -> MeasurementType.PARTITION;
            case "LINEAR" -> MeasurementType.LINEAR;
            default -> MeasurementType.SURFACE;
        };
    }

    private static String normUnit(String raw) {
        if (raw == null) return "M";
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "мм", "mm" -> "MM";
            case "см", "cm" -> "CM";
            default -> "M";
        };
    }

    private static double factor(String unit) {
        return switch (unit) {
            case "MM" -> 0.001;
            case "CM" -> 0.01;
            default -> 1;
        };
    }

    private static String conf(Object raw) {
        String s = lower(str(raw));
        return (s != null && (s.equals("high") || s.equals("medium"))) ? s : "low";
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object v) {
        return v instanceof List<?> l ? (List<Object>) l : List.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object v) {
        return v instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static String str(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static String lower(String s) {
        return s == null ? null : s.toLowerCase(Locale.ROOT);
    }

    private static Double dbl(Object v) {
        if (v == null) return null;
        try {
            String s = String.valueOf(v).trim();
            return s.isEmpty() ? null : Double.parseDouble(s.replace(',', '.'));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Integer intOf(Object v) {
        Double d = dbl(v);
        return d == null ? null : (int) Math.round(d);
    }

    /** The image media type to send to Claude, or null if this isn't a supported image upload. */
    private static String imageMediaType(String filename, String contentType) {
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (ct.equals("image/jpeg") || ct.equals("image/jpg")) return "image/jpeg";
        if (ct.equals("image/png")) return "image/png";
        if (ct.equals("image/webp")) return "image/webp";
        String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) return "image/jpeg";
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".webp")) return "image/webp";
        return null;
    }

    // ---- prompt + schema ------------------------------------------------------

    private static final String SKETCH_PROMPT = """
            You read a photographed sheet a Ukrainian builder measured a flat from. It is ONE OF
            THREE KINDS, and naming the kind is the first thing you do, because they use DIFFERENT
            UNITS and different labels — reading one by the other's rules is how a sheet comes back
            wrong rather than empty:

            (A) A HAND-DRAWN sketch (кроки): a plan or wall elevation with sizes written by hand,
                possibly several rooms on one sheet. Abbreviations are common (ст.=стіна/wall,
                стл.=стеля/ceiling, підл.=підлога/floor, пер.=перегородка/partition,
                відк.=відкоси/reveals). Dimension arrows link a number to a side.

            (B) A PRINTED DESIGNER'S PLAN — a sheet out of a дизайн-проєкт or a working set:
                printed line work, dimension CHAINS along the outside, room names spelled out with
                an UNDERLINED area in the corner, often a title block or a stamp. THIS IS THE
                COMMONEST printed sheet our masters photograph. Its sizes are in MILLIMETRES with no
                unit printed — «3500», «4730» — the ordinary construction convention.

            (C) A ТЕХНІЧНИЙ ПАСПОРТ / БТІ floor plan. Recognise it by POSITIVE evidence, not by
                elimination — at least two of: rooms labelled with a FRACTION of number over area
                set in the middle of the room; every size a small number with TWO decimals (1,97 /
                3,26) instead of bare millimetres; «h=2,50» beside a room; a header «Масштаб 1:100»
                with «ПОВЕРХ»; a БТІ title block with «Нач. БТІ / Виконав / Перевірив» and a stamp.
                If you see none of that, it is (B) — do not apply the passport rules below to a
                designer's sheet, because its «3500» is millimetres and has no second decimal to
                read.

            REPORT THE KIND IN "sheetKind", AND IT DECIDES HOW MUCH WORK TO DO:
              • (A) → "HAND_DRAWN". Read the sheet fully, as described below. This path exists for
                кроки and handles them well.
              • (C) → "PASSPORT". Read the sheet fully, by the passport rules below: each room's
                number, its sizes as an outline walk, its height and its PRINTED AREA. You only
                transcribe — the system builds the walls and checks your sizes against that area.
              • (B) → "PRINTED_PLAN". STOP after naming it: return "rooms": [] and put one line in
                warnings saying what the sheet is. Do NOT transcribe it here. A designer's set
                carries dimension chains in millimetres across many sheets; it belongs to the
                project-import flow, and naming it is worth more than reading it badly.

            KINDS (A) AND (B) USE MILLIMETRES; only (C) uses metres. When a sheet genuinely mixes
            them, the printed unit or the legend decides, never a habit.

            IF AND ONLY IF THE SHEET IS KIND (C), READ IT LIKE THIS (the rules are Постанова КМУ
            № 488 of 12.05.2023, so they hold for every Ukrainian technical passport, not just one
            office's):
              - Every room carries a FRACTION set in its middle: a NUMBER over its AREA (п.63).
                «7/4,3» is room 7 of 4,3 m². The area always carries ONE decimal (п.72); the
                numerator comes in four shapes and they do NOT mean the same thing:
                  • «7 / 4,3»    — plain number ⇒ ROOM number. The usual case.
                  • «34 – 7 / 4,3» — apartment 34, room 7 (п.67). The room number is AFTER the dash;
                    taking the whole numerator gives you the flat's number instead of the room's.
                  • «III / 12,4» — ROMAN numeral ⇒ a допоміжне приміщення (stairwell, shared
                    corridor, lift lobby) (п.65). Still a room, but a common one, not the client's.
                  • «1а / 8,2»   — a letter index ⇒ a room created by splitting room 1 (п.63).
                On a sheet drawn for a FLAT as a standalone object the bare «N/S» is the APARTMENT
                number instead (п.66) — one such label for the whole drawing, not one per room.
                Put the room's number in "number" («7», «1а», «III») and its AREA in
                "printedArea" (4,3). "name" is the room's purpose ONLY where a sheet spells it out
                (the ЕКСПЛІКАЦІЯ's «Призначення приміщення», or a word on the plan) — else "".
                ⚠️ A different fraction is printed for the flat as a whole — «45,2/62,8», житлова
                over загальна площа. There BOTH halves carry decimals and both are large. Two
                decimal numbers ⇒ areas, not a room.
              - The room's number may be pulled OUT of a small room on a leader line (виносна лінія,
                п.62) — follow the line to decide which room it belongs to, never the nearest.
              - Sizes on such sheets are in METRES with TWO decimals — 1,97 / 3,26 / 5,42 / 7,74 —
                and the law writes them with a COMMA, though studios print dots too. Both are the
                same separator. Set unitGuess "м". Scale is «1:100», «1:200» for a multi-storey
                building, or «1:500» as a fallback (п.52).
              - Room numbers restart from 1 IN EACH FLAT, clockwise from that flat's own front door
                (п.68), so one sheet may legitimately carry several rooms numbered «1» — which is
                exactly why the «34 – 7» form exists. Roman numerals run building-wide instead.
              - The ceiling height is written «h=2,50» — but the SAME field appears as «h=2.71»
                (Latin lowercase, dot), «Н=2,49» (Cyrillic capital, comma) and «H=2850» (millimetres)
                on real passports from different offices. All four are the same thing.
              - ⚠️⚠️ A BALCONY, LOGGIA, TERRACE OR VERANDA AREA IS PRINTED ALREADY REDUCED by a
                coefficient — 0,3 balcony/terrace, 0,5 loggia, 0,8 glazed balcony, 1,0 glazed
                loggia/veranda (п.73; Додаток 8 says «площа якого З УРАХУВАННЯМ ВІДПОВІДНОГО
                КОЕФІЦІЄНТА становить 3 кв. метри»). «Балкон — 1,6» is about 5 m² of real floor;
                reading it as 1,6 understates that room THREEFOLD.
                Spot the room by its NAME — балкон / лоджія / тераса / веранда — not by a marker:
                a few offices write «(30%)» or «k=1,0», most print a bare number, and the current
                official form has no coefficient column at all. Report the printed figure unchanged,
                force its confidence LOW, and say in the note that the real floor is larger and must
                be measured. Never divide it back out — glazed and unglazed differ and the sheet
                rarely says which.
              - The floor may be a ROMAN numeral («Поверх III») — that is one office's style for the
                FLOOR field, not the Roman numbering of shared premises, so it is never a room. A
                room may also be named in prose («1-а кімната») rather than numbered.
              - A size under 1 metre MAY BE LEFT OFF the drawing entirely (п.60). So a gap in a
                chain is lawful and normal — report what is printed and leave the rest 0; never
                close a chain by inventing the missing piece.
              - INK COLOUR CARRIES MEANING on a hand-finished sheet (the rule ran 2001–2023, which
                is most paper passports in circulation). The drawing and the room fractions are
                BLACK; anything else is a statement:
                  • RED, circled, by a front door — the APARTMENT number. Not a correction.
                  • BLUE — a ceiling height.
                  • RED over the line work, or a figure struck through in red with a new one beside
                    it — a change recorded against the documented layout. The struck-through value
                    is SUPERSEDED; take the replacement and say so in the note.
                  • GREEN — a SECOND, later round of changes, drawn green precisely so the two
                    survey dates stay apart. Green is the newer of the two.
                Unauthorised building work is marked by a STAMP («Збудовано самовільно»), never by a
                colour — do not read red as "illegal".
              - A room is sized by the numbers printed INSIDE it, along its walls. Usually that is
                just TWO — one across, one down (room 1: «2,26» along the bottom, «6,56» up the
                side). Then the outline is that rectangle, walked clockwise: R 2,26, D 6,56,
                L 2,26, U 6,56. Where a room has more sides printed (an L, a niche), walk them all.
                A size printed OUTSIDE the building (the overall chain) belongs to no single room.
                Never derive a side from the printed area — the system compares the two, and a
                mismatch is how the master learns the room is not the rectangle it looks like.
              - Windows and doors on a passport carry no sizes: openings []. Never estimate one.
              - The height «H=2,57» belongs to the room it is printed in; a room with none gets 0.
              - A circled number by the entrance is the FLAT number, not a room.
              - The photo is of paper, so it is skewed and lit unevenly: read the PRINTED figures
                only. Never take a size by measuring the image — a perspective makes that wrong.

            SEVERAL SHEETS may arrive in one call. They are pages of the SAME flat — a plan and its
            schedule, or a sheet per floor. Carry a room's name from the sheet that names it to the
            sheet that sizes it, and return each room ONCE. A passport's ЕКСПЛІКАЦІЯ (the table of
            rooms) is matched to the plan BY ROOM NUMBER: it gives the purpose (name) and the area
            («Загальна площа», column 6) — a table row is never a room of its own.

            YOUR TASK: recognise the rooms, the surfaces in each, and THEIR SIZES; attach each written
            size to the correct side of the correct figure; pick the figure from the allowed shapes.
            You are extracting geometry only — the system computes areas.

            YOU READ, THE SYSTEM BUILDS. Return only what is written on the sheet; never a figure,
            an area, a wall list or a perimeter — the system derives all of those from what you read,
            the same way every time. Two readings of one sheet must differ only where a digit is
            genuinely hard to read.

            For each room return:
              - name (or "" → the system names it), confidence, note (Ukrainian, "" if nothing).
                The note is for what only you saw (a struck-through figure, a doubtful digit) —
                never a missing height or missing openings: the system says those itself.
              - number: the room's number as printed («7», «1а»), "" if none.
              - printedArea: the room's AREA as printed on the sheet (a passport's fraction or its
                ЕКСПЛІКАЦІЯ; a sketch's «S=12,4»), 0 when none is written. Copied, never computed.
              - height: the room's ceiling height as written («h=2,70», «висота 2,85»); 0 when the
                sheet does not write one (never guessed, never copied from another room unless the
                sheet says it applies to all rooms).
              - outline: the room's FLOOR OUTLINE walked CLOCKWISE from its top-left corner, every
                side in order, each {dir, len, openings}: dir "R" (to the right on the sheet), "D"
                (down), "L" (left), "U" (up); len = that side's written length (a chain 4,75 + 4,75 is
                ONE side of 9,50); openings = the windows/doors drawn IN THAT SIDE, each {w, h} as
                written (h 0 if only the width is written). EVERY side counts, short ones too (a 0,17
                pilaster face, a 0,63 niche step) — a rectangle is 4 sides, an L-shaped room 6, a room
                with niches more. A side with no length written → len 0. The walk must come back to
                its start (the R lengths add up to the L lengths, the D to the U): if it does not, do
                NOT adjust any number — keep what is written, set confidence low and name the sides
                in the note.
                outline [] ONLY when the room cannot be walked with right-angle corners (a slanted or
                curved wall) — then describe its surfaces in items, below.
              - items: ONLY what the outline does not give — a free-standing partition, reveals or a
                skirting run written separately, a gable or a sloped ceiling plane, or (outline [])
                the room's surfaces. NEVER «Підлога», «Стеля» or «Стіна N» for a room that has an
                outline: the system builds the floor, the ceiling, one wall per side and the
                perimeter from it.
            For each element in items return:
              - type: "SURFACE" (an area, m²), "PARTITION" (a free-standing partition measured by
                faces), or "LINEAR" (reveals/skirting run, linear metres).
              - name: Ukrainian ("" if unnamed). unit: "M2" for SURFACE/PARTITION, "LINEAR_METER" for LINEAR.
              - confidence: high/medium/low. Anything you inferred or half-read → low.
              - note: a short Ukrainian note when you guessed or a size was unreadable (else "").
              - planes (SURFACE only): each {shape, mode, values, sides}; shape one of "rect" (a×b),
                "trap" (a=top,b=bottom,h), "attic" (a=width,b=side wall,h=apex; mode "sym"/"asym"),
                "tri" (b=base,h=height; mode "bh"/"sss"), "cut" (a,b,c,d), "lshape" (A×B gabarits,
                a×b the cut corner); values: only the letters that shape uses, 0 for an unreadable
                size; mode "" unless stated; sides [].

            ON A HAND-DRAWN SHEET TOO, a figure that is struck through with another written beside
            it is SUPERSEDED: take the new one, never the crossed-out one, and say so in the note.
            A height written once for the whole flat applies to every room; otherwise a room
            without its own height gets 0.
              - openings (SURFACE only): windows/doors to subtract, each {w,h}. None → [].
              - partition (PARTITION only): {H,W,D, faces:{left,right,end,top}} — sizes as written.
              - linear (LINEAR only): {H,W, sides:{left,right,top,bottom}, qty} — sizes as written.
                For a non-matching type, still return the object with zeros / all-false / qty 1.

            unitGuess: the unit the WRITTEN numbers are in — "мм", "см" or "м". If not stated, infer from
            plausibility (3,2 → м; 320 → см; 3200 → мм) and add a warning.
            warnings: sheet-level notes ("масштаб не вказано", "частина нерозбірлива").

            HARD RULES:
              - Do NOT invent a size that is not on the sketch. Unreadable number → 0 (never a guess),
                and set that element's confidence to "low" with a note.
              - Do NOT compute areas. Only transcribe shapes + sizes.
              - If unsure of the figure, choose the simplest compatible one ("rect") and set low confidence.
              - Return ONLY JSON matching the schema, no prose.
            """;

    private static final Map<String, Object> STRING = Map.of("type", "string");
    private static final Map<String, Object> NUMBER = Map.of("type", "number");
    private static final Map<String, Object> BOOLEAN = Map.of("type", "boolean");

    private static Map<String, Object> obj(List<String> required, Map<String, Object> properties) {
        return Map.of("type", "object", "additionalProperties", false,
                "required", required, "properties", properties);
    }

    private static Map<String, Object> arr(Object items) {
        return Map.of("type", "array", "items", items);
    }

    private static final Map<String, Object> VALUES = obj(
            List.of("A", "B", "a", "b", "c", "d", "h"),
            Map.of("A", NUMBER, "B", NUMBER, "a", NUMBER, "b", NUMBER,
                    "c", NUMBER, "d", NUMBER, "h", NUMBER));

    /** One side of a "poly" contour: its direction on the sheet (R, D, L, U) and its length. */
    private static final Map<String, Object> SIDE = obj(
            List.of("dir", "len"), Map.of("dir", STRING, "len", NUMBER));

    private static final Map<String, Object> PLANE = obj(
            List.of("shape", "mode", "values", "sides"),
            Map.of("shape", STRING, "mode", STRING, "values", VALUES, "sides", arr(SIDE)));

    private static final Map<String, Object> OPENING = obj(
            List.of("w", "h"), Map.of("w", NUMBER, "h", NUMBER));

    private static final Map<String, Object> FACES = obj(
            List.of("left", "right", "end", "top"),
            Map.of("left", BOOLEAN, "right", BOOLEAN, "end", BOOLEAN, "top", BOOLEAN));

    private static final Map<String, Object> SIDES = obj(
            List.of("left", "right", "top", "bottom"),
            Map.of("left", BOOLEAN, "right", BOOLEAN, "top", BOOLEAN, "bottom", BOOLEAN));

    private static final Map<String, Object> PARTITION = obj(
            List.of("H", "W", "D", "faces"),
            Map.of("H", NUMBER, "W", NUMBER, "D", NUMBER, "faces", FACES));

    private static final Map<String, Object> LINEAR = obj(
            List.of("H", "W", "sides", "qty"),
            Map.of("H", NUMBER, "W", NUMBER, "sides", SIDES, "qty", NUMBER));

    private static Map<String, Object> itemSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("type", STRING);
        props.put("name", STRING);
        props.put("unit", STRING);
        props.put("confidence", STRING);
        props.put("note", STRING);
        props.put("planes", arr(PLANE));
        props.put("openings", arr(OPENING));
        props.put("partition", PARTITION);
        props.put("linear", LINEAR);
        return obj(List.of("type", "name", "unit", "confidence", "note",
                "planes", "openings", "partition", "linear"), props);
    }

    /** One side of a room's floor outline: its direction, its length and the openings in it. */
    private static final Map<String, Object> OUTLINE_SIDE = obj(
            List.of("dir", "len", "openings"), Map.of("dir", STRING, "len", NUMBER, "openings", arr(OPENING)));

    private static Map<String, Object> roomSchema() {
        return obj(List.of("name", "number", "confidence", "note", "height", "printedArea", "outline", "items"),
                Map.of("name", STRING, "number", STRING, "confidence", STRING, "note", STRING,
                        "height", NUMBER, "printedArea", NUMBER,
                        "outline", arr(OUTLINE_SIDE), "items", arr(itemSchema())));
    }

    private static final Map<String, Object> SCHEMA = obj(
            List.of("sheetKind", "rooms", "unitGuess", "warnings"),
            Map.of("sheetKind", STRING, "rooms", arr(roomSchema()),
                    "unitGuess", STRING, "warnings", arr(STRING)));
}
