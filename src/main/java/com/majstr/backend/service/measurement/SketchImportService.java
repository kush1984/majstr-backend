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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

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
        String json = extractors.forFlow(AiFlow.SKETCH).requestJson(content, SKETCH_PROMPT, SCHEMA);
        return toReview(json);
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

        String unitGuess = normUnit(str(root.get("unitGuess")));
        double factor = factor(unitGuess);

        List<SketchParseResponse.Room> rooms = new ArrayList<>();
        int roomNo = 0;
        for (Object ro : asList(root.get("rooms"))) {
            if (!(ro instanceof Map<?, ?> rm)) continue;
            roomNo++;
            String roomName = str(rm.get("name"));
            if (roomName == null) roomName = "Кімната " + roomNo;

            List<SketchParseResponse.Item> items = new ArrayList<>();
            for (Map<String, Object> im : splitWalls(asList(rm.get("items")))) {
                SketchParseResponse.Item item = mapItem(im, unitGuess, factor);
                if (item != null) items.add(item);
            }
            rooms.add(new SketchParseResponse.Room(roomName, conf(rm.get("confidence")), items));
        }

        List<String> warnings = new ArrayList<>();
        for (Object w : asList(root.get("warnings"))) {
            String s = str(w);
            if (s != null) warnings.add(s);
        }
        // Anything but a clear HAND_DRAWN goes to the import conveyor. Defaulting the other way
        // would mean a model that forgot the field silently gets the кроки treatment, which is the
        // failure this field exists to stop.
        String kind = "HAND_DRAWN".equalsIgnoreCase(String.valueOf(str(root.get("sheetKind"))))
                ? "HAND_DRAWN" : "PRINTED_PLAN";
        return new SketchParseResponse(kind, rooms, unitGuess, warnings);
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
        Map<String, Object> seg = new LinkedHashMap<>();
        seg.put("shape", "poly");
        seg.put("mode", dirs.toString());
        seg.put("values", values);
        return seg;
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
              • (B) or (C) → "PRINTED_PLAN". STOP after naming it: return "rooms": [] and put one
                line in warnings saying what the sheet is. Do NOT transcribe it here.
                This is not laziness — a printed plan is passed to the project-import flow, which
                reconciles each room's PRINTED AREA against its dimension chains, merges several
                sheets into one set of rooms, and guarantees every room a floor, a ceiling and four
                walls even where nothing was legible. This path has none of that: it can only return
                the shapes you draw, so a plan read here loses the printed areas (there is nowhere
                to put them) and leaves rooms without walls. Naming the sheet is worth more than
                reading it badly.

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
                Use the number as the room name when nothing else names it («Приміщення 7»).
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
              - For each room give the surfaces a finisher needs, from the room's own chains: «Стеля»
                and «Підлога» each as one rect {a, b} of the room's two sides, and «Стіни» as one
                rect {a = the room's perimeter, b = the ceiling height} with a note saying it was
                taken as perimeter × height. If a room's own chains are not printed, leave its sizes
                0 and set confidence low — the printed AREA is not a substitute for them.
              - A circled number by the entrance is the FLAT number, not a room.
              - The photo is of paper, so it is skewed and lit unevenly: read the PRINTED figures
                only. Never take a size by measuring the image — a perspective makes that wrong.

            SEVERAL SHEETS may arrive in one call. They are pages of the SAME flat — a plan and its
            schedule, or a sheet per floor. Carry a room's name from the sheet that names it to the
            sheet that sizes it, and return each room ONCE.

            YOUR TASK: recognise the rooms, the surfaces in each, and THEIR SIZES; attach each written
            size to the correct side of the correct figure; pick the figure from the allowed shapes.
            You are extracting geometry only — the system computes areas.

            For each room return name (or "" → the system names it) and confidence.
            For each element return:
              - type: "SURFACE" (a wall/ceiling/floor area, m²), "PARTITION" (a free-standing partition
                measured by faces), or "LINEAR" (reveals/skirting run, linear metres). Most are SURFACE.
              - name: "Стеля", "Стіна 1", "Підлога", "Відкоси", … (Ukrainian; "" if unnamed).
                WALLS ARE ONE ELEMENT EACH: «Стіна 1», «Стіна 2», … (or the sheet's own label for a
                wall, if it writes one), each with that wall's planes and the windows/doors IN THAT
                wall. Never one «Стіни» element with a plane per wall — the master prices walls
                apart (plasters two, tiles the third), and an element is the smallest thing an
                estimate line can pick. Several planes in one wall element only when they are ONE
                wall (a gable: rect + tri).
                EVERY ROOM GETS ITS WALLS, one per side of its outline, EVEN WHEN NO HEIGHT IS
                WRITTEN on the sheet: then each wall is a "rect" with a = that side's length and
                b = 0 (the height the master fills in), confidence "low" and the note «висоту не
                вказано». A wall is never dropped for a missing height — the master keeps the
                lengths and types one height; deleting a wall he does not need is one tap.
              - unit: "M2" for SURFACE/PARTITION, "LINEAR_METER" for LINEAR.
              - confidence: high/medium/low. Anything you inferred or half-read → low.
              - note: a short Ukrainian note when you guessed or a size was unreadable (else "").
              - planes (SURFACE only): the figures the surface is made of. Each plane:
                  shape: one of "rect" (rectangle a×b),
                         "lshape" (an L-shaped room — a rectangle with one corner stepped in:
                                   A = the overall length, B = the overall width, i.e. the two
                                   LONG outer sides; a = the step's length measured along A,
                                   b = its depth measured along B. CAPITAL A and B are the
                                   gabarits, lowercase a and b the cut-out corner),
                         "trap" (trapezoid a=top,b=bottom,h),
                         "attic" (mansard a=width,b=side wall,h=apex), "tri" (triangle b=base,h=height),
                         "cut" (cut corner a,b,c,d),
                         "poly" (a room walked SIDE BY SIDE — see below). Use the SIMPLEST shape
                         that fits.
                  mode: "" normally; for "attic" use "sym" or "asym"; for "tri" use "bh" or "sss".
                  values: {A,B,a,b,c,d,h} — fill ONLY the letters that shape uses; put 0 for any
                          size you cannot read. A rectangular room ceiling = one "rect" plane {a,b}.
                  sides: [] for every shape except "poly".

            A ROOM WITH A COMPLEX OUTLINE — niches, pilasters, steps, a corridor bend: any outline
            with right-angle corners that is neither a rectangle nor one L — is NEVER its gabarit
            rectangle (that overstates the floor and loses walls). Its «Підлога» and «Стеля» are
            ONE "poly" plane each: "sides" = the outline walked CLOCKWISE from its top-left corner,
            every side in order, each {dir, len}: dir "R" (to the right on the sheet), "D" (down),
            "L" (left), "U" (up); len = that side's written length. Short sides count (a 0,17
            pilaster face is a side). values all 0, mode "". The walk must come back to its start:
            the R lengths add up to the L lengths, the D to the U — if they do not, a side is
            misread: keep what is written, set confidence low and name the sides in the note.
            A side with no length written → len 0 (never guessed). Its walls: one «Стіна N» per
            side, a "rect" with a = that side's length and b = the room height.

            AN L-SHAPED ROOM (Г-подібна) — a plan whose outline has SIX corners, one of them
            stepped inwards — is the commonest non-rectangular room on кроки, and drawing it as a
            rectangle overstates the floor by the whole missing corner:
              - «Підлога» and «Стеля» are ONE "lshape" plane each, never a "rect" of the gabarits
                and never two rectangles.
              - A side written as a chain of segments (4,75 + 4,75) is their SUM — the gabarit A is
                9,50, not 4,75. The step's own sides are a and b; when only the outer chains are
                written, a = the long side minus the short side opposite it (likewise b).
              - It has SIX walls, not four: «Стіна 1» … «Стіна 6», each one wall's length × the
                room height, with the windows and doors in THAT wall.
              - If the chains do not close (the short sides plus the step do not add up to the
                gabarit), do NOT adjust any number to make them agree: write each size as read, set
                the room's confidence low and say in the note which sides disagree.

            ON A HAND-DRAWN SHEET TOO, a figure that is struck through with another written beside
            it is SUPERSEDED: take the new one, never the crossed-out one, and say so in the note.
            A room height written once for the room («висота 2,85», «h=2,85») is the height of
            every wall in it.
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

    private static Map<String, Object> roomSchema() {
        return obj(List.of("name", "confidence", "items"),
                Map.of("name", STRING, "confidence", STRING, "items", arr(itemSchema())));
    }

    private static final Map<String, Object> SCHEMA = obj(
            List.of("sheetKind", "rooms", "unitGuess", "warnings"),
            Map.of("sheetKind", STRING, "rooms", arr(roomSchema()),
                    "unitGuess", STRING, "warnings", arr(STRING)));
}
