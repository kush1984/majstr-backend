package com.majstr.backend.service.measurement;

import com.majstr.backend.pdf.SafePdf;
import com.majstr.backend.dto.MeasurementsResponse;
import com.majstr.backend.dto.ProjectImportCommitRequest;
import com.majstr.backend.dto.ProjectImportParseResponse;
import com.majstr.backend.exception.AiExtractionException;
import com.majstr.backend.exception.CatalogImportException;
import com.majstr.backend.feature.Feature;
import com.majstr.backend.feature.FeatureGuard;
import com.majstr.backend.repository.UserRepository;
import com.majstr.backend.entity.User;
import com.majstr.backend.exception.ResourceNotFoundException;
import com.majstr.backend.service.ProjectService;
import com.majstr.backend.service.ai.AiInput;
import com.majstr.backend.service.ai.AiExtractors;
import com.majstr.backend.service.ai.AiFlow;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Import a designer's PROJECT DOCUMENTATION (обмірний план / експлікація /
 * специфікація покриттів — PDF sheets or photos) into measurement rooms.
 *
 * <p>The reliability core: these PDFs usually carry a TEXT LAYER, so the tables
 * are extracted exactly with pdfbox and the LLM only STRUCTURES text (cheap,
 * stable, precise). Vision (the native PDF/image block) is the fallback for
 * scans and photos only. Either way the model transcribes what is printed —
 * geometry (walls = perimeter × height − openings, …) is computed by our code
 * on the review screen and re-computed by the server on commit.</p>
 *
 * <p>Classification (file type + floor out of the FILENAME) happens client-side
 * before anything is uploaded — the master's 45-file archive never leaves the
 * phone; only the ~5 useful sheets are posted here, one per call. Files are
 * parsed and discarded, never stored.</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProjectImportService {

    /**
     * What the client-side classifier GUESSED this sheet is, from a filename or a stamp. It picks
     * the prompt's emphasis and nothing more: every prompt asks for everything the sheet carries,
     * and each one is told the label may be wrong.
     *
     * <p>{@code UNKNOWN} is not a failure — it is the honest answer for a page whose stamp we do
     * not recognise (a raster export with no text layer, Russian wording, a designer's own
     * naming). Those pages used to be dropped before upload; on one real 19-sheet set that meant
     * the entire import did nothing, because not one page matched a known pattern.</p>
     */
    public enum Kind { ROOM_SCHEDULE, PLAN_MEASURE, COVERINGS, UNKNOWN }

    static final int MAX_BYTES = 15 * 1024 * 1024;
    /** The PWA splits a bound set page-by-page before upload, so this only guards direct
     *  API callers; matches the client's per-run selection cap. */
    static final int MAX_PDF_PAGES = 10;
    /** Below this the "text layer" is just a stamp/title — not a table worth structuring. */
    static final int MIN_TEXT_CHARS = 150;

    private final FeatureGuard featureGuard;
    private final ProjectService projectService;
    /** Whichever model `app.ai.flows.project-docs` names — the heaviest flow, five passes deep. */
    private final AiExtractors extractors;
    private final MeasurementService measurementService;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;

    // ---- parse ----------------------------------------------------------------

    public ProjectImportParseResponse parse(UUID ownerId, UUID objectId, Kind kind,
                                            String filename, String contentType, byte[] bytes) {
        featureGuard.requireFeature(loadUser(ownerId), Feature.PROJECT_IMPORT);
        projectService.loadOwned(objectId, ownerId); // existence + ownership (404 / 403)

        if (bytes == null || bytes.length == 0) {
            throw new CatalogImportException("error.import.empty");
        }
        if (bytes.length > MAX_BYTES) {
            throw new CatalogImportException("error.import.file-too-large");
        }

        String json;
        if (isPdf(bytes)) {
            // A PLAN or a ROOM SCHEDULE always goes as the native document block: the model
            // then sees the rendered page, not a flattened text stream. The plan needs it for
            // geometry (coordinate-jumbled in raw text); the schedule needs it because a
            // designer's table often typesets a room's NAME away from its row, so text order
            // silently mis-pairs names with numbers. Coverings stay on the cheap text path —
            // a plain table that creates nothing anyway.
            // UNKNOWN goes down the vision path with them, never down the text one: a sheet we
            // could not name is far more likely to be a drawing than a plain table, and a drawing
            // read as flattened text loses the very thing it was sent for.
            if (kind == Kind.PLAN_MEASURE || kind == Kind.ROOM_SCHEDULE || kind == Kind.UNKNOWN) {
                pageGuard(bytes);
                json = withFragmentsIfNeeded(kind, bytes, extractors.forFlow(AiFlow.PROJECT_DOCS).requestJson(
                        AiInput.pdf(bytes, instruction(kind)),
                        systemPrompt(kind), SCHEMA));
            } else {
                String text = pdfText(bytes);
                if (text != null && text.trim().length() >= MIN_TEXT_CHARS) {
                    // The accurate path: exact printed figures, no vision involved.
                    json = extractors.forFlow(AiFlow.PROJECT_DOCS).requestJson(textContent(kind, text), systemPrompt(kind), SCHEMA);
                } else {
                    json = visionPdf(kind, bytes);
                }
            }
        } else {
            String mediaType = imageMediaType(filename, contentType);
            if (mediaType == null) {
                throw new CatalogImportException("error.import.unsupported");
            }
            json = visionImage(kind, mediaType, bytes);
        }
        return toReview(json);
    }

    // ---- commit ---------------------------------------------------------------

    public MeasurementsResponse commit(UUID ownerId, UUID objectId, ProjectImportCommitRequest req) {
        featureGuard.requireFeature(loadUser(ownerId), Feature.PROJECT_IMPORT);
        MeasurementsResponse tree = measurementService.createImported(objectId, ownerId, req.rooms());
        int items = req.rooms().stream().mapToInt(r -> r.items().size()).sum();
        log.info("Project import for {} → object {} (+{} rooms, +{} elements)",
                ownerId, objectId, req.rooms().size(), items);
        return tree;
    }

    // ---- recognition paths -----------------------------------------------------

    /**
     * A second look at the same sheet, in four overlapping fragments at a resolution we control —
     * but ONLY when the first look came back without geometry.
     *
     * <p>The reason it is conditional is cost: fragments are four more vision calls on the same
     * page. When the whole-page pass already produced gabarits for its rooms, they were legible and
     * there is nothing to gain. When it produced rooms with no dimensions at all — the exact failure
     * the master reported, and the predictable one for 8 pt chains on an A3 sheet squeezed into
     * 1568 px — the fragments are the only way those figures are ever read.</p>
     *
     * <p>Every failure here degrades to the whole-page answer rather than losing it: a broken render
     * returns no fragments, and a fragment call that throws is skipped with a warning.</p>
     */
    private String withFragmentsIfNeeded(Kind kind, byte[] bytes, String wholePageJson) {
        List<String> inventory;
        try {
            if (!needsFragments(kind, wholePageJson)) {
                return wholePageJson;
            }
            inventory = inventoryRoomNames(wholePageJson);
        } catch (Exception e) {
            log.warn("Could not judge whether fragments are needed ({}) — keeping the whole-page pass",
                    e.getMessage());
            return wholePageJson;
        }
        // With no inventory the anchoring sentence must not read "its rooms are: ." — an empty list
        // presented as the sheet's contents tells the model there are no rooms, on the very sheets
        // where it has to find them itself (a measure plan whose table lives in another file).
        String anchor = inventory.isEmpty()
                ? "The whole sheet was read at low resolution and NO rooms could be made out — the "
                + "table may be on a different sheet entirely. Identify the rooms in this fragment "
                + "YOURSELF, from the numbered circles, names or areas printed inside them."
                : "The whole sheet has already been read at low resolution and its rooms are: "
                + String.join("; ", inventory) + ".";
        String instruction = instruction(kind) + "\n\n" + anchor + "\n"
                + "You are now looking at ONE FRAGMENT of that same sheet, enlarged, so that the "
                + "dimension chains are legible. Extract the GEOMETRY that was unreadable before — "
                + "gabarits, ceiling heights, openings — for the rooms visible in this fragment. "
                + "Do not re-list rooms you cannot see here, and do not invent new ones.";
        List<List<AiInput>> fragments = SheetTiler.tiles(bytes, instruction);
        if (fragments.isEmpty()) {
            return wholePageJson;
        }
        List<Map<String, Object>> readings = new ArrayList<>(fragments.size());
        for (List<AiInput> fragment : fragments) {
            try {
                readings.add(readMap(extractors.forFlow(AiFlow.PROJECT_DOCS).requestJson(fragment, systemPrompt(kind), SCHEMA)));
            } catch (Exception e) {
                // One unreadable quarter must not cost the other three.
                log.warn("Fragment pass failed ({}) — continuing with the rest", e.getMessage());
            }
        }
        if (readings.isEmpty()) {
            return wholePageJson;
        }
        try {
            Map<String, Object> merged = SheetMerge.mergeGeometry(readMap(wholePageJson), readings);
            log.info("Project import read {} fragments of one sheet to recover geometry",
                    readings.size());
            return objectMapper.writeValueAsString(merged);
        } catch (Exception e) {
            log.warn("Fragment merge failed ({}) — keeping the whole-page pass", e.getMessage());
            return wholePageJson;
        }
    }

    /**
     * Whether a closer look is worth four more calls.
     *
     * <p>"No room has BOTH gabarits" rather than "some room is missing one": a plan where the model
     * read half the chains is a different situation from one where it read none, and only the second
     * is worth paying again for.</p>
     *
     * <p><b>An EMPTY answer counts.</b> The first version required {@code rooms > 0}, and that quietly
     * disabled the whole mechanism on the sheets that need it most: the Дубляни measure plan carries
     * no rooms table at all — the rooms live in a separate «експлікація» file — so a squeezed
     * whole-page pass returns nothing, the gate read "nothing to improve", and the fragments never
     * ran. Everything came back zero and the tiling looked broken when it had simply never been
     * asked to work.</p>
     *
     * <p>For a sheet nobody classified, the SHEET'S OWN title decides: the model has just told us
     * what it is, and a title page or a drawings index legitimately holds no rooms — going four
     * calls deeper on those would be paying to re-read a cover sheet.</p>
     */
    private boolean needsFragments(Kind kind, String wholePageJson) {
        ProjectImportParseResponse review = toReview(wholePageJson);
        int rooms = 0;
        int withGeometry = 0;
        for (var floor : review.floors()) {
            for (var room : floor.rooms()) {
                rooms++;
                if (room.widthMm() != null && room.lengthMm() != null) withGeometry++;
            }
        }
        // Only a DRAWING can hide dimensions worth another look — by our label, or by the stamp the
        // model just read off it. A pure schedule with ten rooms and no geometry is not a failed
        // read, it is a table: firing four vision calls at it (which the first rule did, on «rooms >
        // 0») paid for enlarging a page that has nothing to enlarge.
        boolean drawing = kind == Kind.PLAN_MEASURE || looksLikeAPlan(review.sheetTitle());
        boolean needed = withGeometry == 0 && drawing;
        // Logged either way: "why did the fragments not run" cost a round trip to answer once.
        log.info("Whole-page pass: kind={} sheet='{}' rooms={} withGeometry={} → fragments={}",
                kind, review.sheetTitle(), rooms, withGeometry, needed);
        return needed;
    }

    /** The model's own words for the sheet — «ОБМІРНИЙ ПЛАН», «ПЛАН ПІДЛОГ», «02_обмірний план». */
    private static boolean looksLikeAPlan(String sheetTitle) {
        if (sheetTitle == null) {
            return false;
        }
        String t = sheetTitle.toLowerCase(Locale.ROOT);
        return t.contains("план") || t.contains("обмір") || t.contains("plan");
    }

    private String visionPdf(Kind kind, byte[] bytes) {
        // Only non-plan scans reach here (a plan PDF short-circuits to the document
        // block above) — a single call suffices.
        return extractors.forFlow(AiFlow.PROJECT_DOCS).requestJson(
                AiInput.pdf(bytes, instruction(kind)),
                systemPrompt(kind), SCHEMA);
    }

    private String visionImage(Kind kind, String mediaType, byte[] bytes) {
        if (kind != Kind.PLAN_MEASURE && kind != Kind.UNKNOWN) {
            return extractors.forFlow(AiFlow.PROJECT_DOCS).requestJson(
                    AiInput.image(mediaType, bytes, instruction(kind)),
                    systemPrompt(kind), SCHEMA);
        }
        return twoPass(instr -> extractors.forFlow(AiFlow.PROJECT_DOCS).requestJson(
                AiInput.image(mediaType, bytes, instr), systemPrompt(kind), SCHEMA));
    }

    /**
     * A PHOTO of a measure plan (no text anchor) runs TWO PASSES — the cure for
     * "one run finds every room, the next finds one": a short, stable inventory
     * first, then one details call anchored to that inventory. A PDF plan page
     * doesn't need this: its printed rooms table anchors the single call.
     */
    private String twoPass(java.util.function.Function<String, String> call) {
        String inventoryJson = call.apply(INVENTORY_INSTRUCTION);
        List<String> names = inventoryRoomNames(inventoryJson);
        if (names.isEmpty()) {
            return inventoryJson;
        }
        String detailJson = call.apply(
                "Room inventory from a first pass over this sheet: " + String.join("; ", names) + ".\n"
                        + "For EVERY room in that inventory extract the details per the system prompt. "
                        + "Do not drop any room from the inventory; do not invent new ones unless clearly present.");
        return mergeInventoryIntoDetails(inventoryJson, detailJson);
    }

    private List<AiInput> textContent(Kind kind, String text) {
        return AiInput.text(instruction(kind) + "\n\n--- EXTRACTED PDF TEXT ---\n" + text);
    }

    // ---- pdf helpers -----------------------------------------------------------

    static boolean isPdf(byte[] bytes) {
        return bytes.length > 4
                && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F';
    }

    /** Page-count cap for a document-block upload (the PWA splits sets page-by-page). */
    private void pageGuard(byte[] bytes) {
        // Measured too (deep review B7): a sheet that inflates past SafePdf.DRAWINGS is refused before any model sees it.
        try (PDDocument doc = SafePdf.open(bytes, SafePdf.DRAWINGS)) {
            if (doc.getNumberOfPages() > MAX_PDF_PAGES) {
                throw new CatalogImportException("error.import.too-many-pages");
            }
        } catch (SafePdf.TooHeavy e) {
            log.warn("PDF refused: {}", e.getMessage());
            throw new CatalogImportException("error.import.pdf-too-heavy");
        } catch (CatalogImportException e) {
            throw e;
        } catch (Exception e) {
            log.warn("PDF page-count check failed ({}), letting the model try", e.getMessage());
        }
    }

    /** Text layer of the whole file, or null when unreadable (encrypted/corrupt → vision). */
    private String pdfText(byte[] bytes) {
        try (PDDocument doc = SafePdf.open(bytes, SafePdf.DRAWINGS)) {
            if (doc.getNumberOfPages() > MAX_PDF_PAGES) {
                throw new CatalogImportException("error.import.too-many-pages");
            }
            return dedupeDoubledText(SafePdf.text(doc, SafePdf.DRAWINGS));
        } catch (SafePdf.TooHeavy e) {
            log.warn("PDF refused: {}", e.getMessage());
            throw new CatalogImportException("error.import.pdf-too-heavy");
        } catch (CatalogImportException e) {
            throw e;
        } catch (Exception e) {
            log.warn("PDF text extraction failed ({}), falling back to vision", e.getMessage());
            return null;
        }
    }

    /**
     * Collapses text that a PDF painted twice over itself, line by line.
     *
     * <p>One studio's files draw every string on top of itself: «02_обмірний план 02_обмірний план»,
     * «ТВ ТВ духовка духовка». On paper it is invisible — the second copy lands exactly on the first
     * — but through the text path it doubles every figure in a specification table, which would
     * double a quantity the master then buys.</p>
     *
     * <p>The repeated unit is a whole text ITEM, so it can be several tokens long — «ТВ ТВ духовка
     * духовка» is three items doubled, not one — and the longest run is collapsed first so a
     * three-word item is not mistaken for three doubled words.</p>
     *
     * <p>This DOES collapse two genuinely equal adjacent figures («800 800» → «800»), and that is
     * acceptable only because of where it runs: the text path serves specification tables, whose
     * rows are name + quantity + unit. Dimension chains, where repeated figures are normal and
     * meaningful, are read on the vision path and never pass through here. Move this call and that
     * reasoning stops holding.</p>
     */
    static String dedupeDoubledText(String text) {
        if (text == null || text.isBlank()) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        for (String line : text.split("\n", -1)) {
            if (out.length() > 0) out.append('\n');
            out.append(dedupeLine(line));
        }
        return out.toString();
    }

    private static String dedupeLine(String line) {
        String[] tokens = line.trim().split("\\s+");
        if (tokens.length < 2) {
            return line;
        }
        // The whole line drawn twice — the common case, and the only one that is unambiguous.
        if (tokens.length % 2 == 0 && halvesMatch(tokens)) {
            return String.join(" ", Arrays.copyOfRange(tokens, 0, tokens.length / 2));
        }
        // Otherwise collapse adjacent repeats of a run, longest run first: an item of three words
        // drawn twice must not be mistaken for three separate doubled words.
        List<String> kept = new ArrayList<>(List.of(tokens));
        for (int size = Math.min(6, kept.size() / 2); size >= 1; size--) {
            for (int i = 0; i + 2 * size <= kept.size(); ) {
                if (kept.subList(i, i + size).equals(kept.subList(i + size, i + 2 * size))) {
                    kept.subList(i + size, i + 2 * size).clear();
                } else {
                    i++;
                }
            }
        }
        return String.join(" ", kept);
    }

    private static boolean halvesMatch(String[] tokens) {
        int half = tokens.length / 2;
        for (int i = 0; i < half; i++) {
            if (!tokens[i].equals(tokens[half + i])) return false;
        }
        return true;
    }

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

    // ---- LLM JSON → review DTO -------------------------------------------------

    @SuppressWarnings("unchecked")
    private ProjectImportParseResponse toReview(String json) {
        Map<String, Object> root = readMap(json);

        List<ProjectImportParseResponse.Floor> floors = new ArrayList<>();
        for (Object fo : asList(root.get("floors"))) {
            if (!(fo instanceof Map<?, ?> fm)) continue;
            List<ProjectImportParseResponse.Room> rooms = new ArrayList<>();
            for (Object ro : asList(fm.get("rooms"))) {
                if (!(ro instanceof Map<?, ?> rm)) continue;
                rooms.add(room((Map<String, Object>) rm));
            }
            List<String> onSheet = new ArrayList<>();
            for (Object o : asList(fm.get("roomsOnThisSheet"))) {
                String s = str(o);
                if (s != null) onSheet.add(s);
            }
            floors.add(new ProjectImportParseResponse.Floor(str(fm.get("floor")), onSheet, rooms));
        }

        List<ProjectImportParseResponse.Covering> coverings = new ArrayList<>();
        for (Object co : asList(root.get("coverings"))) {
            if (!(co instanceof Map<?, ?> cm)) continue;
            String name = str(cm.get("name"));
            BigDecimal qty = positive(cm.get("qty"));
            if (name == null || qty == null) continue;
            String unit = "LINEAR_METER".equalsIgnoreCase(str(cm.get("unit"))) ? "LINEAR_METER" : "M2";
            coverings.add(new ProjectImportParseResponse.Covering(name, str(cm.get("kind")), qty, unit));
        }

        BigDecimal totalArea = null;
        if (root.get("totals") instanceof Map<?, ?> tm) {
            totalArea = positive(tm.get("totalAreaM2"));
        }

        Map<String, BigDecimal> heights = new LinkedHashMap<>();
        for (Object ho : asList(root.get("ceilingHeights"))) {
            if (!(ho instanceof Map<?, ?> hm)) continue;
            String floor = str(hm.get("floor"));
            BigDecimal h = positive(hm.get("heightMm"));
            if (floor != null && h != null) heights.put(floor, h);
        }

        List<String> warnings = new ArrayList<>();
        for (Object w : asList(root.get("warnings"))) {
            String s = str(w);
            if (s != null) warnings.add(s);
        }
        return new ProjectImportParseResponse(floors, coverings, totalArea, heights, warnings,
                str(root.get("sheetTitle")));
    }

    @SuppressWarnings("unchecked")
    private ProjectImportParseResponse.Room room(Map<String, Object> rm) {
        List<ProjectImportParseResponse.Opening> openings = new ArrayList<>();
        boolean partialOpening = false;
        for (Object oo : asList(rm.get("openings"))) {
            if (!(oo instanceof Map<?, ?> om)) continue;
            BigDecimal w = positive(om.get("wMm"));
            BigDecimal h = positive(om.get("hMm"));
            if (w == null && h == null) continue; // nothing was read at all
            if (w == null || h == null) {
                // HALF an opening is still worth keeping. This used to be dropped, which is why a
                // sheet marking «Нпр=2200» beside every door produced no openings at all: the
                // heights were printed, the widths had to come off a chain, and one missing figure
                // discarded the pair. The missing side goes as 0 (subtracts nothing, breaks no
                // arithmetic) and the room is flagged so the review asks for it.
                partialOpening = true;
                if (w == null) w = BigDecimal.ZERO;
                if (h == null) h = BigDecimal.ZERO;
            }
            boolean door = "двері".equalsIgnoreCase(str(om.get("kind")));
            // A door always reaches the floor; otherwise honour the model's flag.
            boolean toFloor = door || bool(om.get("toFloor"));
            openings.add(new ProjectImportParseResponse.Opening(
                    door ? "двері" : "вікно",
                    w, h, positive(om.get("sillMm")), toFloor, str(om.get("note"))));
        }
        List<BigDecimal> segments = new ArrayList<>();
        for (Object so : asList(rm.get("wallSegmentsMm"))) {
            BigDecimal v = positive(so);
            if (v != null) segments.add(v);
        }
        BigDecimal area = positive(rm.get("areaM2"));
        BigDecimal perimeter = positive(rm.get("perimeterMm"));
        List<String> uncertain = new ArrayList<>();
        for (Object uo : asList(rm.get("uncertain"))) {
            String s = str(uo);
            if (s != null && !uncertain.contains(s)) uncertain.add(s);
        }
        BigDecimal width = positive(rm.get("widthMm"));
        BigDecimal length = positive(rm.get("lengthMm"));
        // An area nowhere on the sheet is ordinary (a bare measure plan prints none), so it no
        // longer damns the whole row — it is one unconfirmed FIELD. It only means "check this"
        // when there are also no gabarits to compute it from.
        if (area == null && !uncertain.contains("areaM2")) uncertain.add("areaM2");
        if (partialOpening && !uncertain.contains("openings")) uncertain.add("openings");
        String confidence = conf(rm.get("confidence"));
        if (area == null && (width == null || length == null)) confidence = "low";
        else if (!uncertain.isEmpty() && "high".equals(confidence)) confidence = "medium";
        return new ProjectImportParseResponse.Room(
                str(rm.get("number")), str(rm.get("name")), area, perimeter,
                segments.isEmpty() ? null : segments,
                width, length,
                positive(rm.get("cutWidthMm")), positive(rm.get("cutDepthMm")),
                positive(rm.get("ceilingHmm")),
                openings, confidence, str(rm.get("note")),
                uncertain);
    }

    // ---- two-pass merge --------------------------------------------------------

    /** Room labels ("№4 Спальня") from the inventory pass — the anchor list for pass 2. */
    private List<String> inventoryRoomNames(String inventoryJson) {
        List<String> names = new ArrayList<>();
        ProjectImportParseResponse inv = toReview(inventoryJson);
        for (var floor : inv.floors()) {
            for (var room : floor.rooms()) {
                String label = (room.number() != null ? "№" + room.number() + " " : "")
                        + (room.name() != null ? room.name() : "");
                if (!label.isBlank()) names.add(label.trim());
            }
        }
        return names;
    }

    /** Pass 2 wins on details; a room pass 2 lost is re-added from pass 1 with a warning. */
    private String mergeInventoryIntoDetails(String inventoryJson, String detailJson) {
        try {
            ProjectImportParseResponse inv = toReview(inventoryJson);
            ProjectImportParseResponse det = toReview(detailJson);
            List<String> detKeys = new ArrayList<>();
            for (var f : det.floors()) {
                for (var r : f.rooms()) detKeys.add(roomKey(r));
            }
            boolean lost = false;
            for (var f : inv.floors()) {
                for (var r : f.rooms()) {
                    if (!detKeys.contains(roomKey(r))) lost = true;
                }
            }
            if (!lost) {
                return detailJson;
            }
            // Rebuild: details as-is + the lost inventory rooms appended to their floor.
            Map<String, Object> root = readMap(detailJson);
            log.info("Project import pass 2 lost rooms — re-adding from inventory");
            Map<String, Object> merged = new LinkedHashMap<>(root);
            merged.put("floors", mergedFloors(inv, det));
            List<Object> warnings = new ArrayList<>(asList(root.get("warnings")));
            warnings.add("Частину кімнат відновлено з першого проходу — перевірте деталі");
            merged.put("warnings", warnings);
            return objectMapper.writeValueAsString(merged);
        } catch (Exception e) {
            log.warn("Two-pass merge failed ({}), using the details pass as-is", e.getMessage());
            return detailJson;
        }
    }

    private List<Map<String, Object>> mergedFloors(ProjectImportParseResponse inv,
                                                   ProjectImportParseResponse det) {
        List<String> detKeys = new ArrayList<>();
        for (var f : det.floors()) {
            for (var r : f.rooms()) detKeys.add(roomKey(r));
        }
        // Serialize back through plain maps so the merged JSON matches the schema shape.
        List<Map<String, Object>> floors = new ArrayList<>();
        for (var f : det.floors()) {
            floors.add(floorMap(f));
        }
        for (var f : inv.floors()) {
            List<ProjectImportParseResponse.Room> lost = f.rooms().stream()
                    .filter(r -> !detKeys.contains(roomKey(r)))
                    .map(r -> new ProjectImportParseResponse.Room(
                            r.number(), r.name(), r.areaM2(), r.perimeterMm(), r.wallSegmentsMm(),
                            r.widthMm(), r.lengthMm(), r.cutWidthMm(), r.cutDepthMm(), r.ceilingHmm(),
                            r.openings(), "low", "відновлено з інвентарного проходу",
                            r.uncertain()))
                    .toList();
            if (lost.isEmpty()) continue;
            Map<String, Object> target = floors.stream()
                    .filter(fm -> java.util.Objects.equals(fm.get("floor"), f.floor() == null ? "" : f.floor()))
                    .findFirst().orElse(null);
            if (target == null) {
                target = new LinkedHashMap<>();
                target.put("floor", f.floor() == null ? "" : f.floor());
                target.put("roomsOnThisSheet", f.roomsOnThisSheet());
                target.put("rooms", new ArrayList<>());
                floors.add(target);
            }
            @SuppressWarnings("unchecked")
            List<Object> rooms = (List<Object>) target.get("rooms");
            for (var r : lost) rooms.add(roomMap(r));
        }
        return floors;
    }

    private static String roomKey(ProjectImportParseResponse.Room r) {
        String number = r.number() == null ? "" : r.number().trim();
        if (!number.isEmpty()) return "#" + number;
        return (r.name() == null ? "" : r.name().trim().toLowerCase(Locale.ROOT));
    }

    private static Map<String, Object> floorMap(ProjectImportParseResponse.Floor f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("floor", f.floor() == null ? "" : f.floor());
        m.put("roomsOnThisSheet", f.roomsOnThisSheet());
        List<Object> rooms = new ArrayList<>();
        for (var r : f.rooms()) rooms.add(roomMap(r));
        m.put("rooms", rooms);
        return m;
    }

    private static Map<String, Object> roomMap(ProjectImportParseResponse.Room r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("number", r.number() == null ? "" : r.number());
        m.put("name", r.name() == null ? "" : r.name());
        m.put("areaM2", r.areaM2() == null ? 0 : r.areaM2());
        m.put("perimeterMm", r.perimeterMm() == null ? 0 : r.perimeterMm());
        m.put("wallSegmentsMm", r.wallSegmentsMm() == null ? List.of() : r.wallSegmentsMm());
        m.put("widthMm", r.widthMm() == null ? 0 : r.widthMm());
        m.put("lengthMm", r.lengthMm() == null ? 0 : r.lengthMm());
        m.put("cutWidthMm", r.cutWidthMm() == null ? 0 : r.cutWidthMm());
        m.put("cutDepthMm", r.cutDepthMm() == null ? 0 : r.cutDepthMm());
        m.put("ceilingHmm", r.ceilingHmm() == null ? 0 : r.ceilingHmm());
        List<Object> openings = new ArrayList<>();
        for (var o : r.openings()) {
            Map<String, Object> om = new LinkedHashMap<>();
            om.put("kind", o.kind());
            om.put("wMm", o.wMm());
            om.put("hMm", o.hMm());
            om.put("sillMm", o.sillMm() == null ? 0 : o.sillMm());
            om.put("toFloor", Boolean.TRUE.equals(o.toFloor()));
            om.put("note", o.note() == null ? "" : o.note());
            openings.add(om);
        }
        m.put("openings", openings);
        m.put("confidence", r.confidence());
        m.put("note", r.note() == null ? "" : r.note());
        m.put("uncertain", r.uncertain() == null ? List.of() : r.uncertain());
        return m;
    }

    // ---- small parse helpers ---------------------------------------------------

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(String json) {
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (Exception e) {
            log.error("Failed to parse project import JSON: {}", e.getMessage());
            throw new AiExtractionException("error.ai.unavailable", e);
        }
    }

    private static List<Object> asList(Object o) {
        return o instanceof List<?> l ? new ArrayList<>(l) : List.of();
    }

    private static String str(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? null : s;
    }

    /** Number sentinel: 0 / negative / non-numeric all mean "not printed" → null. */
    private static BigDecimal positive(Object o) {
        if (o instanceof Number n) {
            BigDecimal v = new BigDecimal(n.toString());
            return v.signum() > 0 ? v : null;
        }
        return null;
    }

    /** Lenient boolean read from the parsed JSON (true / "true" → true; anything else false). */
    private static boolean bool(Object o) {
        if (o instanceof Boolean b) return b;
        return "true".equalsIgnoreCase(String.valueOf(o));
    }

    private static String conf(Object o) {
        String s = str(o);
        if ("high".equalsIgnoreCase(s)) return "high";
        if ("medium".equalsIgnoreCase(s)) return "medium";
        return "low";
    }

    private User loadUser(UUID ownerId) {
        return userRepository.findById(ownerId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + ownerId));
    }

    // ---- prompts + schema -------------------------------------------------------

    private static String systemPrompt(Kind kind) {
        return switch (kind) {
            case ROOM_SCHEDULE -> SCHEDULE_PROMPT;
            case PLAN_MEASURE -> PLAN_PROMPT;
            case COVERINGS -> COVERINGS_PROMPT;
            case UNKNOWN -> GENERIC_PROMPT;
        };
    }

    /**
     * The label travels as a HINT, never as a contract. Measured on four real sets: one 19-sheet
     * project has no measure plan at all, another's areas sit on the floor-finish sheets, a third
     * marks heights only as level marks. A prompt that assumes its label is right extracts nothing
     * from any of them, and the master sees an empty screen with no reason given.
     */
    private static String instruction(Kind kind) {
        String hint = switch (kind) {
            case ROOM_SCHEDULE -> "a room schedule (експлікація приміщень)";
            case PLAN_MEASURE -> "a measure plan (обмірний план)";
            case COVERINGS -> "a coverings specification (специфікація покриттів)";
            case UNKNOWN -> "unclassified — we could not tell from its name or stamp";
        };
        return "This sheet was labelled " + hint + " from its file name — A GUESS, made before "
                + "anything on it was read, and wrong often enough that you must not rely on it. "
                + "Read the sheet's own stamp, report it in sheetTitle, and extract EVERYTHING it "
                + "carries of what the system prompt asks for — whatever kind of sheet it turns "
                + "out to be.";
    }

    private static final String INVENTORY_INSTRUCTION =
            "FIRST PASS — INVENTORY ONLY: list EVERY room on this sheet (number, name, area if printed). "
                    + "Leave perimeters, wall segments and openings empty. Completeness over detail.";

    private static final String COMMON_RULES = """

            HARD RULES:
              - This is design-project documentation from a Ukrainian studio, and every studio draws
                and labels differently. The conventions named below are EXAMPLES of what such sheets
                use — they are NOT a closed list, and a sheet that follows none of them is normal.
              - THE SHEET'S OWN LEGEND OUTRANKS EVERYTHING HERE. Designers print one
                («Умовні позначення», «Условные обозначения», «Legend», «Примітки») and it defines
                that sheet's marks, its units and its abbreviations. Read it FIRST and use it. When a
                mark is not in the legend and not in the list below, transcribe it verbatim into the
                note rather than interpreting it with a formula of your own.
              - LANGUAGE VARIES. The same sheets appear in Ukrainian and in Russian, occasionally in
                English, and one set often mixes them: обмірний план / обмерный план / measure plan;
                експлікація / экспликация / room schedule; специфікація / спецификация; поверх /
                этаж / floor; двері / двери / door; вікно / окно / window; висота / высота / height;
                Загальна площа / Общая площадь / Total area. Match on MEANING, not on the spelling
                of one language.
              - READ THE DRAWING VISUALLY. An embedded text layer is unreliable in ways that all
                look like data: Cyrillic CID fonts fail to extract, a scan's OCR layer floats out of
                alignment with the cells it belongs to, some sheets carry EVERY string twice, and a
                plan exported from a drawing tool can leave a text layer of nothing but loose
                numbers with no names or headers at all. Trust the pixels you SEE, and treat the
                text as a hint that has to agree with them.
              - A LETTER AMONG FIGURES IS NOT A FIGURE. A north arrow «N», a sheet code «А-03», a
                mark «Д 01» or a group number «гр.3» sit in the same visual row as dimensions and
                must never be read as one.
              - A SHEET MAY BE A FLATTENED IMAGE at low resolution — a whole album exported from a
                photo editor. If the figures are genuinely illegible, say so in warnings («аркуш —
                растр низької якості, розміри не читаються») rather than reporting confident zeros:
                the master can then send a better copy instead of trusting an empty result.
              - A PHOTOGRAPHED sheet (shot at an angle) — read ONLY the printed labels, tables and
                symbols. NEVER take a dimension off a photo: perspective distorts distances. A size
                with no printed figure beside it is unknown (0), never an estimate.
              - NUMBERS. Dimensions are drawn in MILLIMETRES with no unit printed, and by convention
                with NO thousands separator — «3500», not «3 500». So a space between digits usually
                separates TWO figures of a chain, not a thousands group. Some studios do write
                «5 000» anyway, so decide by PLAUSIBILITY, never by the space alone: a wall segment
                is roughly 100–20000 mm, so «3 250» is 3250 (3 is not a wall), while «800 2 874 800»
                is three figures — 800, 2874, 800 — and not one enormous one.
                • A COMMA or a DOT is the DECIMAL separator in METRE values; studios differ and both
                  appear on one sheet. «2,7» and «2.7» are both 2.7 m.
                • BUT IN A MILLIMETRE VALUE A COMMA CAN BE A THOUSANDS SEPARATOR: «Н=2,100 мм» is
                  2100 mm, not 2.1. The unit settles it — «мм» after the figure, or a magnitude that
                  only makes sense in millimetres. The same document can carry «2.93» meaning metres
                  and «2,100 мм» meaning millimetres, a few centimetres apart on the page.
                • «45,2/62,8» is not a dimension — a fraction printed for a flat is житлова площа
                  over корисна/загальна. Report them as areas, never as a size.
                • «7/4,3» INSIDE A ROOM IS A DIFFERENT FRACTION: a NUMBER over an AREA. Two
                  fractions, one slash — tell them apart by the top half. TWO DECIMAL NUMBERS, both
                  large ⇒ житлова/загальна for the whole flat. Otherwise it is a room label, and
                  NEITHER half is ever a length.
                Ignore a stray superscript «²»/«2» after an area and «мм»/«mm»/«м» suffixes.
              - ⚠️ A ТЕХНІЧНИЙ ПАСПОРТ / БТІ FLOOR PLAN IS THE ONE SHEET THAT BREAKS THE MILLIMETRE
                CONVENTION ABOVE, and the block that follows applies TO IT ALONE. Everything else in
                this prompt — designer's plans, working drawings, обмірні плани, specifications —
                keeps the millimetre rules. Most sheets you will see are NOT passports.
                IDENTIFY IT BY POSITIVE EVIDENCE, at least two of: rooms labelled with a FRACTION of
                number over area set in the middle of the room; sizes as small numbers with TWO
                decimals (1,97 / 3,26 / 5,42) where a designer's sheet would print bare millimetres;
                «h=2,50»; a header «ПОВЕРХ» with «Масштаб 1:100» or «1:200»; a БТІ title block
                («Нач. БТІ / Виконав / Перевірив») with a stamp and signatures.
                If you cannot find two, IT IS NOT A PASSPORT — read the sheet by the rules above and
                skip this block entirely. Applying it to a designer's plan turns «3500» millimetres
                into 3500 metres, or hunts for a number/area fraction that was never printed.
                On a sheet you HAVE identified: read the chains as metres and convert (3,26 → 3260
                mm); «250» there would be nonsense as millimetres. Its conventions are fixed by
                Постанова КМУ № 488 of 12.05.2023, so they hold for every Ukrainian passport, not
                just the office that issued this one:
                • THE ROOM LABEL'S NUMERATOR has four shapes and they differ: «7/4,3» ⇒ room 7 (п.63);
                  «34 – 7 / 4,3» ⇒ apartment 34, ROOM 7 — the room number is AFTER the dash (п.67);
                  «III / 12,4» ⇒ a допоміжне приміщення, stairwell or shared corridor, numbered in
                  ROMAN numerals (п.65); «1а / 8,2» ⇒ a room split off room 1 (п.63). On a sheet
                  drawn for one flat as a standalone object a bare «N/S» is the APARTMENT number
                  instead (п.66) — one for the whole drawing, not one per room.
                • The area in that fraction always carries ONE decimal (п.72), the chains TWO (п.60).
                • A number may be pulled OUT of a cramped room on a leader line (виносна лінія,
                  п.62) — follow the line, do not assign it to whichever room it happens to sit in.
                • A dimension UNDER 1 METRE may lawfully be left off the sheet (п.60): a gap in a
                  chain is normal, so report what is printed and never close it with an invented
                  figure.
                • A circled number by the entrance door is the FLAT number (п.55), not a room.
                • LINE WEIGHT NAMES THE STRUCTURE (п.59): a DOUBLE line is a partition, an enclosed
                  veranda, a gallery or a vestibule; a SINGLE outline is a balcony, loggia, terrace
                  or open gallery; a DOTTED line is a level change — a pit, a podium, a pool. So an
                  unnamed room drawn as a single outline is a balcony, which is exactly the room
                  whose printed area is already reduced.
                • ⚠️⚠️ A BALCONY, LOGGIA, TERRACE OR VERANDA AREA IS PRINTED ALREADY REDUCED BY A
                  COEFFICIENT — 0,3 balcony/terrace, 0,5 loggia, 0,8 glazed balcony, 1,0 glazed
                  loggia/veranda (п.73). Додаток 8 states it outright: «балкон, площа якого З
                  УРАХУВАННЯМ ВІДПОВІДНОГО КОЕФІЦІЄНТА становить 3 кв. метри». So «Балкон — 1,6» is
                  about 5 m² of actual floor, and reading it as 1,6 m² understates that room
                  THREEFOLD.
                  RECOGNISE THE ROW BY ITS PURPOSE — балкон / лоджія / тераса / веранда — NOT by a
                  marker, because usually there is none: a few offices write «Балкон (30%)» or
                  «(k=1,0)», most print a bare number, and THE CURRENT OFFICIAL FORM CARRIES NO
                  COEFFICIENT COLUMN AT ALL.
                  Report the printed figure UNCHANGED, name "areaM2" in "uncertain", and say in the
                  note that it is a reduced area so the real floor is larger and must be measured.
                  Do NOT divide it back out: glazed and unglazed take different coefficients and the
                  sheet rarely says which, so a computed number would look precise and be wrong.
                • THE ЕКСПЛІКАЦІЯ CHANGED SHAPE IN 2023 and both forms carry about eleven columns,
                  so count is no guide — read the headings. The OLD one (наказ 127, Додаток 4) has a
                  dedicated «літніх, неопалюваних приміщень» column holding the balconies; the NEW
                  one (Постанова 488, Додаток 3) has no such column and folds them into «допоміжна».
                  On the new form a balcony is therefore indistinguishable from a pantry by column
                  alone — its «Функціональне призначення» text is the only thing that identifies it.
                • The floor may be written in ROMAN numerals — «Поверх III» is the 3rd floor. That is
                  one office's house style for the FLOOR field and has nothing to do with the Roman
                  numbering of shared premises below; do not read «Поверх III» as a room. A room may
                  also be named in prose instead of numbered: «1-а кімната», «2-а кімната».
                • INK COLOUR CARRIES MEANING on a hand-finished sheet (the rule ran 2001–2023, so
                  most paper passports in circulation). Drawing and room fractions are BLACK;
                  anything else is a statement: RED and circled by a front door = the APARTMENT
                  number, not a correction; BLUE = a ceiling height; RED over the line work or a
                  figure struck through in red = a recorded change, the struck-through value
                  SUPERSEDED by the one beside it; GREEN = a SECOND, later round of changes, so
                  green is the newer of the two. Unauthorised work is marked by a STAMP
                  («Збудовано самовільно»), never by colour — do not read red as "illegal".
                • Room numbers restart from 1 IN EACH FLAT, clockwise from that flat's own front
                  door (п.68) — so one floor sheet legitimately carries several rooms numbered «1».
                  That is why the «34 – 7» form exists. Roman numerals instead run building-wide,
                  from the entrance up through every floor (п.65).
              - READ THE SHEET'S OWN UNIT LEGEND when it has one («розміри вказані в міліметрах,
                відмітки в метрах») — it tells you which figures are mm and which are metres.
              - The sheet's own TITLE / stamp outranks the file name. A file named «обмірний
                план.pdf» may carry «Обмірний план ПІСЛЯ перепланування» on the sheet itself —
                the sheet always wins.
              - Transcribe WHAT IS PRINTED. Never invent a value that is not on the sheet.
              - THREE CASES, and only the first is 0:
                • nothing printed anywhere for it → 0, and name the field in "uncertain";
                • printed and you are confident → the figure, "uncertain" stays empty for it;
                • printed but you cannot CONFIRM it (a chain you had to interpret, an area that
                  doesn't reconcile, a symbol you had to read through) → STILL REPORT THE FIGURE
                  YOU READ, name the field in "uncertain", say why in note. Do NOT zero it and do
                  NOT bend it to fit. A number the master can check beats an empty field: he is
                  standing in the flat and can measure it in ten seconds — but only if he knows
                  which one to check.
              - "uncertain" holds FIELD NAMES of that room: "areaM2", "widthMm", "lengthMm",
                "perimeterMm", "ceilingHmm", "openings". Empty list = everything reported is solid.
              - WHERE a figure came from decides its confidence, and say the source in the note:
                a specification table or a printed schedule → "high"; counted or read off the
                drawing's own chains and symbols → "medium"; carried over from a neighbouring room
                or otherwise assumed → "low", and the note must say it was assumed and why.
              - Do NOT compute areas, perimeters or lengths INTO THE OUTPUT — the system computes
                geometry from the figures you transcribe. (Multiplying privately to CHECK your own
                reading is expected; just never report a computed number as if it were printed.)
                THE ONE EXCEPTION is converting level marks into heights, above: subtracting two
                printed marks is transcription in another unit, not an estimate.
              - Do NOT measure anything off the drawing by eye or scale; only read printed figures.
              - The floor is NOT determined from a table's contents (schedules repeat identically on
                every sheet) — leave floor "" unless the sheet's own title/stamp names it. That
                title is a field of the stamp («найменування зображень»), and it names the storey in
                ONE OF THREE ways, only the first of which is a plain floor number:
                (a) THE FLOOR ITSELF — «Обмірний план приміщень 1 поверх», «Експлікація 2 поверх».
                (b) THE FINISHED-FLOOR LEVEL INSTEAD OF A NUMBER — «План на відм. 0,000». Zero is
                    the ground storey by definition, so that one is floor 1; any other mark
                    («План на відм. +3,000») depends on storey heights you cannot know. Transcribe
                    such a mark into the note and leave floor "" unless the sheet also says which
                    storey it is — never turn a level mark into a floor number by arithmetic.
                (c) A RANGE — «План 2-9 поверхів» is ONE drawing standing for eight identical
                    storeys. Report the range as printed («2-9»); never quietly keep only its first
                    number, and never treat such a sheet as belonging to a single floor.
                ⚠️ «План 3-3» is NOT floor 3. A doubled number is the SECTION PLANE the plan is cut
                on — it says nothing about the storey, and the floor stays "".
              - roomsOnThisSheet: the room NUMBERS actually drawn/marked on THIS sheet's plan (the
                numbered circles, or the numbers printed beside the stamp). This is what tells which
                rooms belong to this floor when the table itself is identical on every sheet. If the
                sheet has no plan or you can't tell, return an empty list — never guess.
              - HEIGHTS. Two notations cover most sheets, and a studio uses one or the other; if you
                find NEITHER, look for a third in the legend before concluding the sheet has none —
                a height written some other way is still a height:
                (a) DIRECT: «H=2700», «H 2700», «H-2700», «H-1 300», the Cyrillic «Н=2700» (both the
                    Latin H and the Cyrillic Н are used, mixed within ONE document, and they look
                    identical) — the room's ceiling height in MILLIMETRES.
                    ⚠️ THE HYPHEN IS NOT A MINUS. «H-850мм» means a height of 850 mm; on real sheets
                    the hyphen form outnumbers the «=» form several times over. A height is never
                    negative.
                    «Нпр», «Нпд», «Ндв», «Нвк» are STUDIO SHORTHAND, not a standard: no norm defines
                    them, «Нпд» is read as підвіконня by some and підлоги by others, and in Ukrainian
                    surveying «Нпр» means something else entirely (висота проміжної точки). Other
                    studios use a different family altogether — «В.П.», «В.О.», «В.Д.» — with no
                    legend at all. Take the meaning from THIS sheet's legend. If the legend does not
                    define a mark, transcribe it verbatim into the note and flag the field rather
                    than expanding it from habit — the wrong expansion silently moves a window.
                    SANITY BAND: a habitable room's ceiling is 2.5 m or more by ДБН (2.1 m is
                    allowed for a corridor or a bathroom), and above ~4 m in a flat is unusual. A
                    "ceiling" outside 2.0–4.5 m is almost certainly something else — flag it.
                (b) LEVEL MARKS («відмітки»), in METRES, conventionally with THREE decimals, counted
                    from 0.000 = the finished floor of the ground storey («рівень чистої підлоги»):
                    below it is negative, above it positive — but the «+» is routinely left off, so
                    an unsigned mark above zero is positive. Three decimals is the norm and two are
                    common («2.93»), with a dot in practice even though the norm says comma: accept
                    «0,000», «0.000», «0.00» and «±0.000» alike. On a PLAN the mark sits in a small
                    rectangle; the chevron-on-a-shelf symbol belongs to sections and elevations.
                    «відмітка стелі» 2.930, «відмітка підлоги» 0.000, «відмітка верха прорізу» 2.280,
                    «відмітка низа прорізу» 0.820. Convert to mm:
                      ceilingHmm = (ceiling mark − floor mark) × 1000  → 2930
                      an opening's hMm = (top mark − bottom mark) × 1000  → 1460
                      sillMm = (bottom mark − floor mark) × 1000  → 820
                    This subtraction is the ONE arithmetic you are asked to do (see the next rule):
                    it is exact, not an estimate. Say «з відміток» in the note so it is traceable.
                Relative drops («опуск від нуля стелі», «-0,15 від стелі») are NOT ceiling heights.
              - AREAS ARE NOT ALL THE SAME AREA, and the difference is money:
                • «в осях» is measured centreline-to-centreline and includes half a wall on each
                  side; «у чистоті»/«в світлі» is the clear inner contour a finisher actually works
                  on. The first runs 10–15 % larger. If the sheet says which basis it used, put that
                  in the note; if it does not say, say THAT in the note — the master is pricing
                  plaster by the metre and 12 % is his margin.
                • «загальна площа» includes balconies and loggias with coefficients that changed
                  with the norms; «житлова» counts habitable rooms only; «корисна» is not even a ДБН
                  apartment term. Report the printed figure for what it is called and NEVER
                  recompute or reconcile one from another.
                • The sum of the room areas legitimately differs from the printed total for exactly
                  those reasons. Do not adjust either to make them agree.
                • Обмірні роботи are recorded to the nearest centimetre and drawn in millimetres, so
                  a 10–20 mm disagreement between a chain and a table is normal and not an error.
              - Designer remarks like «без запасу на порізку», «уточнити на місці» → add to warnings
                verbatim.
              - Notation you can't be sure of (e.g. Нпд/Нпр next to windows) → transcribe as written
                into the note, do not interpret with your own formula.
              - Return ONLY JSON matching the schema.
            """;

    /**
     * What to look for on ANY sheet. Shared by every prompt on purpose: a sheet's real content
     * does not follow the label we guessed for it, so no prompt is allowed to gate data off. The
     * per-kind text above this only says where to look FIRST.
     */
    private static final String SHEET_CORE = """

            EXTRACT EVERYTHING BELOW THAT THIS SHEET HAPPENS TO CARRY. Sheets vary enormously
            between studios; absence of one thing says nothing about the others.

            1. ROOM INVENTORY — from whichever of these the sheet has, most trustworthy first:
               (a) a rooms TABLE — titled «Експлікація приміщень», «Специфікація приміщень
                   (обміри)», «Экспликация помещений», «Room schedule» or anything else that reads
                   like one — columns № + name + area in m², often with a «Загальна площа» /
                   «Общая площадь» footer → every row becomes a room, the footer goes to
                   totals.totalAreaM2;
               (b) LABELS printed inside the rooms on the plan — a numbered circle, a name, an area
                   like «12.63 m²» typeset in the room. This is just as valid as a table: many
                   studios print no table at all.
                   ⚠️ The area is set in the room's BOTTOM-RIGHT corner and UNDERLINED (a normative
                   requirement, not a habit), with the unit left off entirely and two decimals — so
                   an underlined «17,69» in a corner is that room's area in m², not a dimension.
                   For flats the same corner may carry a FRACTION, житлова over корисна.
                   On a ТЕХНІЧНИЙ ПАСПОРТ / БТІ plan the label is instead a fraction of NUMBER over
                   AREA set in the middle of the room — «7/4.3» is room 7 of 4,3 m². That IS a room
                   inventory, the commonest one on such sheets; take every such fraction as a room.
                   Note also that a rooms table is normally NOT made for residential buildings, so
                   names printed directly in the rooms are the usual case, not a shortcoming;
               (c) numbered circles ALONE, with no name and no area — but ⚠️ A CIRCLED NUMBER IS
                   USUALLY NOT A ROOM. The standard puts circles on other things: Ø5 mm marks the
                   POSITION OF A DOOR OR GATE opening, Ø7 mm the TYPE OF FLOOR, Ø6–12 mm a
                   COORDINATION AXIS (those carry digits along one side and letters along the
                   other). A room's own number is normally plain, sitting above its underlined area.
                   Circling room numbers is a studio habit, so decide from the legend and from what
                   the number sits next to — a circled number with a floor finish named beside it is
                   a floor type, and reading it as a room invents rooms that do not exist.
               A room from the inventory MUST appear in the output even when you find no geometry
               for it. If the sheet has none of (a)(b)(c) it has no rooms — return "floors": [] and
               say what the sheet is in sheetTitle. Never invent rooms to fill the output.
               ⚠️ The table's LAYOUT is what matters: read each row as printed (number + name +
               area on ONE line). A name is often typeset away from its row in the file's text
               order — trust what you SEE, not the text order. Never leave a printed name
               unassigned.
            2. PER-ROOM GEOMETRY off the drawing, matched by the room's printed number/name:
               - widthMm × lengthMm — the room's OVERALL gabarits from the dimension chains along
                 its contour.
                 SELF-CHECK WHEN AN AREA IS KNOWN: widthMm × lengthMm ÷ 1000000 must match that
                 room's area to within ±0.3 m². If it doesn't, you misread a chain (most often a
                 «5 000» thousands group) — re-read it ONCE. If it still disagrees, report the
                 figures you ACTUALLY SEE, name them in "uncertain" and give the reason in note.
                 Never bend a figure to fit the area.
                 WHEN NO AREA IS PRINTED ANYWHERE there is nothing to check against — that is
                 normal on a plain measure plan. Report the chains you read and name widthMm /
                 lengthMm in "uncertain". The system computes the area from them.
               - A room that is NOT a rectangle — an L, a T, a corridor around a corner, a niche:
                 • widthMm × lengthMm stay the room's BOUNDING BOX, which is what its walls follow;
                 • when the cut is a single clean corner, also give cutWidthMm × cutDepthMm;
                 • and in EVERY such case transcribe the contour into wallSegmentsMm — each printed
                   segment of the room's outline, IN ORDER around it. That is a transcription, not a
                   computation, and it is what makes an irregular room's perimeter exact instead of
                   approximate. A T-shaped room's perimeter does not depend on where the branch sits,
                   so the segment list settles it; if the contour cannot be followed, leave it empty
                   rather than inventing segments.
                 ⚠️ THE AREA TELLS YOU WHEN TO LOOK FOR ONE. If widthMm × lengthMm comes out
                 BIGGER than the room's printed area, the room is not a rectangle — a corridor
                 wrapping a corner, a niche, a boxed-in riser. Follow the room's contour on the
                 drawing and read the two chains of the cut-out; the difference between w×l and the
                 printed area is roughly the cut's area, which tells you whether you found the right
                 pair. If you cannot read them, say "cutWidthMm" in "uncertain" and describe the
                 shape in note — do NOT shrink widthMm/lengthMm to make the multiplication fit, and
                 do not drop them: they are the room's bounding box, which is what its WALLS follow.
               - wallSegmentsMm / perimeterMm — only figures PRINTED as such; never sum or measure
                 them yourself.
               - HOW THE OUTER CHAINS ARE BUILT, so a figure is not taken from the wrong one: the
                 innermost chain carries openings, piers AND WALL THICKNESSES; the next runs between
                 adjacent axes; the outermost is the overall size between the extreme axes. A small
                 figure of 60–250 mm inside the innermost chain is a wall or partition THICKNESS,
                 not a pier and not an opening. A survey of an existing flat often has no axes at
                 all, so expect fewer chains there — sometimes one, plus loose internal dimensions.
               - A sloped / mansard ceiling («скоси»), a niche or a ledge → describe it in that
                 room's note. Walls there are approximate and the master must check on site. For a
                 mansard, ДБН counts only the floor under a clear height of ≥1.5 m (at a 30° slope),
                 1.1 m (45°) or 0.5 m (60°) — so a printed mansard area may already exclude part of
                 the floor. Report what is printed and say in the note that it is a mansard.
            3. HEIGHTS — both notations from the HARD RULES (direct «H=2700» and level marks
               «відмітка стелі 2.93»). Per-room → ceilingHmm. A single height stated for the whole
               floor in the stamp or the notes → ceilingHeights, keyed by the floor label.
               ⚠️ A CEILING PLAN OFTEN REDEFINES ZERO. The title block says 0.000 is the finished
               FLOOR, and then the ceiling sheet's own legend silently makes 0.000 the ceiling
               itself, so «-0.150» there is a 150 mm DROP of a plasterboard soffit, not a level
               below the floor. Read that sheet's legend before taking any mark off it, and if the
               legend does not say, treat a small negative on a ceiling sheet as a drop and flag it.
               ⚠️ A MEASURED HEIGHT IS AS-FOUND, not a finished one. A survey records what is there
               now, usually to the bare slab and screed — one real sheet states «виміри взяті без
               умови врахування вирівнювання», another prints 2720 and 2350 for the same room with
               and without insulation. Say in the note when the sheet states the basis; never treat
               a measured height as a compliance figure. And «висота поверху» is a different
               quantity again — floor to the NEXT floor, slab included.
               WHERE TO LOOK, in this order: this sheet's rooms → its stamp and notes → a ceilings
               plan → an installation plan → room elevations. A set states the ceiling height on
               whichever of those the studio prefers, and finding none on the measure plan says
               nothing about the project. If it is nowhere on THIS sheet, leave 0 and name
               "ceilingHmm" in "uncertain" — another sheet may carry it, and the system merges them.
               ⚠️ «H=» and «h=» usually mean different things — the ceiling, and the mounting height
               of a fitting above the finished floor (a socket, a switch, a bracket) — but the CASE
               ALONE DOES NOT SETTLE IT: real albums write a ceiling as «h=2660 мм». Decide by what
               the mark belongs to: a figure standing in the middle of a room, on a par with the
               room's other labels, is that room's ceiling; one sitting next to a symbol, a socket
               strip or a piece of furniture is a mounting height. If it is genuinely ambiguous, take
               the reading that fits the room and name "ceilingHmm" in "uncertain".
               ⚠️ A height with an asterisk or a footnote («h=2660* — уточнити на місці») is
               PROVISIONAL: report the figure, name "ceilingHmm" in "uncertain", and put the
               footnote's words in the note. It is the studio itself saying it is not final.
            4. OPENINGS — every window and door on a room's walls: kind "вікно"/"двері",
               wMm = printed width, hMm = the opening's height, sillMm = the window sill.
               HOW TO FIND ONE WHEN NOTHING IS LABELLED. Many sheets mark no opening sizes at all —
               the openings are drawn, and their widths are segments of the wall's dimension chain.
               A number on its own cannot tell you which segment that is («800» is a door leaf on
               one wall and a pier on the next), so read the WALL, not the chain:
                 • a DOOR is a gap in the wall's hatching with the leaf drawn across it — the
                   standard's own symbol is a thin rectangle plus a straight line at about 45°, and
                   the quarter-circle swing arc everybody draws is CAD habit rather than a norm, so
                   expect either or both; sliding and folding doors have their own symbols;
                 • a WINDOW is a gap crossed by 2–4 thin parallel lines;
                 • an OPEN PASSAGE («без дверей», «арка») is a gap with neither an arc nor lines —
                   kind "двері" with toFloor true, since it interrupts the skirting the same way;
                 • the chain then CONFIRMS the width: the sub-pattern «pier — gap — pier»
                   («800 2 874 800») lines up with the drawn gap, and the middle figure is wMm.
               ⚠️ AN OPENING CAN BE DRAWN IN ORDER TO DISAPPEAR. Where a sheet shows a remodelling,
               the standard carries two separate marks for exactly this: an opening TO BE CUT in an
               existing wall («проріз, який належить пробити») and one TO BE FILLED IN («який
               належить закласти», with the infill material named beside it). Both are drawn as
               openings; the second one will NOT exist when the work is done, and counting it leaves
               a hole in a wall the master is about to build solid. When a mark, a hatch or a note
               says an opening is being closed, leave it out of openings and say so in the room's
               note. When you cannot tell which of the two a mark means, report the opening and name
               "openings" in "uncertain" — the sheet's own legend is what settles it.
               Take a width only when you can see WHICH gap it spans. If you cannot, leave the
               opening out entirely rather than pairing a number with a guess — but if you can see
               the gap and the height is nowhere printed, report the width with hMm 0 and flag it
               (see below): the room is then one tap from complete instead of missing a hole.
               ⚠️ On a proper working drawing the opening's HEIGHT is not on the plan at all — the
               plan carries its width, and the height lives in the specification or on a section.
               Interior studios often break that and write «800×2100» beside the opening instead.
               A legacy mark can also encode the size in DECIMETRES: «ДГ 24-15ПП» is a door 2400 mm
               high and 1500 mm wide, not 24 by 15.
               Sources, in order: a doors/windows SPECIFICATION table on this sheet OUTRANKS
               everything. Its normative shape is «Поз. | Позначення | Найменування | Кільк. | Маса»
               where Поз. is a PLAIN INTEGER matching the circled mark on the plan, Позначення is a
               product standard (ГОСТ/ТУ/серія) and Найменування is the factory marka — «ДВГ 21-15»,
               «ОГД 18.12-2». Those markas encode the size in DECIMETRES: ДВГ 21-15 is 2100×1500 mm.
               Keys like «Д-1», «ДЗ», «В-1», «ОК-1» are office habit, not a standard, so read
               whatever this table uses. Any of these OUTRANKS everything — take the sizes from it and
               set confidence "high"; then per-opening markings, which THIS studio may write as
               «Нпр»/«Ндв»/«Нвк»/«Нпд» or in some other shorthand its legend defines; then level
               marks; sizes taken off the chains alone are "medium".
               toFloor = true for doors, open passages and floor-to-ceiling / panoramic windows
               (they reach the floor and interrupt the skirting), false for a window on a sill.
               An interior door SHARED by two rooms belongs to BOTH — list it in each room's
               openings, because each of them loses that hole from its walls.
               ⚠️ REPORT HALF AN OPENING RATHER THAN NONE. These sheets routinely print one
               dimension and not the other — a height beside every door («Нпр=2200») whose width
               only exists as a segment in the wall's dimension chain, or a width in a chain with
               the height nowhere on the sheet. Give the figure you have, put 0 in the other, and
               name "openings" in "uncertain". An opening the master can finish in one tap is worth
               far more than a wall with no hole in it at all.
               note = any other marking, as written.
            5. COVERINGS — when the sheet is a finishes specification («специфікація покриттів»,
               a floor/wall finishes table): each line as name (as printed), kind — one of
               "підлога", "стіни", "плінтус", "карниз", "молдінг" (closest match) — qty, and unit
               ("M2" for м², "LINEAR_METER" for м / м.пог / пог.м). Skip lines with no number.
            6. sheetTitle — this sheet's own title from its stamp, as printed («ОБМІРНИЙ ПЛАН»,
               «ПЛАН ПІДЛОГ», «02_обмірний план»). This is how the system learns what it actually
               sent, when our own label was wrong.
            7. warnings — say what this sheet does NOT contain, in Ukrainian, whenever it is
               something a master would look for: «на аркуші немає специфікації вікон», «висоти
               стель не вказані», «площі є тільки для зон покриттів, не для кімнат». Missing data is
               the NORMAL state of these sets, not an edge case, and a stated absence is worth more
               than a silent zero — it tells him what to measure on site instead of leaving him to
               discover the hole at the estimate stage.
            """ + COMMON_RULES;

    private static final String SCHEDULE_PROMPT = """
            You read a sheet of Ukrainian design-project documentation that is PROBABLY a room
            schedule (експлікація приміщень) — a table of room number, name and area in m².

            Start with that table. If the same sheet also carries a plan drawing, take its geometry
            too; if it turns out to be a different sheet entirely, extract whatever it does have.
            """ + SHEET_CORE;

    private static final String PLAN_PROMPT = """
            You read a sheet of Ukrainian design-project documentation that is PROBABLY a MEASURE
            PLAN (обмірний план): dimension chains in mm along the room contours, numbered room
            circles, window and door openings, ceiling heights, and OFTEN — but far from always —
            a rooms table on the same sheet.

            ⚠️ TWO VERSIONS OF THE SAME PLAN. A project routinely carries the EXISTING layout and
            the NEW one, differing only in the title: «до/після перепланування», «до/после
            перепланировки», «існуючий стан / проектне рішення», «as-is / proposed», sometimes just
            a revision letter. The base geometry is the one that will EXIST after the work — that is
            what gets finished and what the schedule's areas belong to. Say in the first room's note
            which version this sheet is, in the sheet's own words, so the master can tell.
            ⚠️ MOST SETS DO NOT SAY «до/після» AT ALL. The commoner Ukrainian pairing names the
            WORK rather than the state, and the two are not the same thing:
              • «Обмірний план» / «Обмірювальний план» / «План обміру» / «Обмерный план» — the
                survey of what is there NOW: the existing layout;
              • «План демонтажу» / «Схема демонтажу» / «План демонтажа» — what is being REMOVED. It
                is neither version: its walls are the ones about to disappear, so never take it as
                the layout that will exist;
              • «План монтажу» / «Схема монтажу» / «План монтажу перегородок» / «План возводимых
                перегородок» — the NEW partitions only, often without the rooms that stay;
              • «Планувальне рішення» / «Проектований план» / «План після перепланування» /
                «План после перепланировки» — the finished layout.
            A sheet may combine two of these («План демонтажу та монтажу»). Report what its own
            title says, do not force it into a до/після pair, and if the title names only the work
            and not the state, say that in the note instead of deciding for the master.
            """ + SHEET_CORE;

    private static final String COVERINGS_PROMPT = """
            You read a sheet of Ukrainian design-project documentation that is PROBABLY a COVERINGS
            SPECIFICATION (специфікація покриття підлог і стін / покриттів) — finish materials with
            quantities.

            Start with those lines. Such a sheet frequently also prints per-room areas next to the
            finishes — take those as rooms as well, rather than dropping them.
            """ + SHEET_CORE;

    private static final String GENERIC_PROMPT = """
            You read a sheet of Ukrainian design-project documentation. We could NOT tell what kind
            it is — its file name and stamp matched nothing we recognise, so there is no hint to
            give you, and you must not assume it is useless: a sheet whose name we cannot read is
            usually a perfectly ordinary plan.

            Read its stamp, report it in sheetTitle, and take everything below that it carries. If
            it genuinely holds no room data (a title page, an index, a 3D view, an elevation),
            return empty lists and say so in sheetTitle — that is a useful answer too.
            """ + SHEET_CORE;

    private static final Map<String, Object> STRING = Map.of("type", "string");
    private static final Map<String, Object> NUMBER = Map.of("type", "number");
    private static final Map<String, Object> BOOL = Map.of("type", "boolean");

    private static Map<String, Object> obj(List<String> required, Map<String, Object> properties) {
        return Map.of("type", "object", "additionalProperties", false,
                "required", required, "properties", properties);
    }

    private static Map<String, Object> arr(Object items) {
        return Map.of("type", "array", "items", items);
    }

    private static final Map<String, Object> OPENING = obj(
            List.of("kind", "wMm", "hMm", "sillMm", "toFloor", "note"),
            Map.of("kind", STRING, "wMm", NUMBER, "hMm", NUMBER, "sillMm", NUMBER,
                    "toFloor", BOOL, "note", STRING));

    private static final Map<String, Object> ROOM = obj(
            List.of("number", "name", "areaM2", "perimeterMm", "wallSegmentsMm",
                    "widthMm", "lengthMm", "cutWidthMm", "cutDepthMm", "ceilingHmm",
                    "openings", "confidence", "note", "uncertain"),
            Map.ofEntries(
                    Map.entry("number", STRING),
                    Map.entry("name", STRING),
                    Map.entry("areaM2", NUMBER),
                    Map.entry("perimeterMm", NUMBER),
                    Map.entry("wallSegmentsMm", arr(NUMBER)),
                    Map.entry("widthMm", NUMBER),
                    Map.entry("lengthMm", NUMBER),
                    Map.entry("cutWidthMm", NUMBER),
                    Map.entry("cutDepthMm", NUMBER),
                    Map.entry("ceilingHmm", NUMBER),
                    Map.entry("openings", arr(OPENING)),
                    Map.entry("confidence", STRING),
                    Map.entry("note", STRING),
                    Map.entry("uncertain", arr(STRING))));

    private static final Map<String, Object> FLOOR = obj(
            List.of("floor", "roomsOnThisSheet", "rooms"),
            Map.of("floor", STRING, "roomsOnThisSheet", arr(STRING), "rooms", arr(ROOM)));

    private static final Map<String, Object> COVERING = obj(
            List.of("name", "kind", "qty", "unit"),
            Map.of("name", STRING, "kind", STRING, "qty", NUMBER, "unit", STRING));

    private static final Map<String, Object> CEILING = obj(
            List.of("floor", "heightMm"),
            Map.of("floor", STRING, "heightMm", NUMBER));

    private static final Map<String, Object> TOTALS = obj(
            List.of("totalAreaM2"), Map.of("totalAreaM2", NUMBER));

    static final Map<String, Object> SCHEMA = obj(
            List.of("sheetTitle", "floors", "coverings", "totals", "ceilingHeights", "warnings"),
            Map.of(
                    // What the sheet says it is, in its own words. Our label was a guess made from a
                    // filename before anything was read; this is the sheet answering for itself.
                    "sheetTitle", STRING,
                    "floors", arr(FLOOR),
                    "coverings", arr(COVERING),
                    "totals", TOTALS,
                    "ceilingHeights", arr(CEILING),
                    "warnings", arr(STRING)));
}
