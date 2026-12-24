package com.majstr.backend.service.importer;

import com.majstr.backend.exception.AiExtractionException;
import com.majstr.backend.service.ai.AiExtractors;
import com.majstr.backend.service.ai.AiFlow;
import com.majstr.backend.service.ai.AiInput;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * «Розкажи — я заповню» (iteration-assistant-2a): one spoken or typed account of a job → the object's name and
 * address, the room's sizes, and the positions. Same flow (DICTATION) as {@link DictationExtractor}, its own prompt
 * (the shipped dictation prompt stays byte-identical).
 *
 * <p><b>The model reads, code counts.</b> It copies the sizes he SAID (length, width, height) and tags each position
 * with the surface it covers (walls / floor / ceiling); the areas are computed here ({@link Heard#quantity}), the
 * same on every run — a model doing «2 × (2 + 2) × 2,5» in its head gave 20 m² on one run and nothing on the next.
 * It also points each position at the name of HIS catalog row; the price is code's.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssistantExtractor {

    private static final Map<String, Object> STRING = Map.of("type", "string");
    private static final Map<String, Object> NUMBER = Map.of("type", "number");

    private final AiExtractors extractors;
    private final ObjectMapper objectMapper;
    private final DictationExtractor dictation;

    /** The room's sizes as said, metres; each null when not said. */
    public record Room(BigDecimal length, BigDecimal width, BigDecimal height) {
        public static final Room NONE = new Room(null, null, null);

        /** Walls 2 × (L + W) × H; floor and ceiling L × W — null when a size it needs was not said. Openings are not
         *  taken off: the master sees the number and corrects it in the estimate. */
        public BigDecimal area(String surface) {
            if (length == null || width == null) return null;
            BigDecimal area = switch (surface) {
                case "WALLS" -> height == null ? null : length.add(width).multiply(BigDecimal.TWO).multiply(height);
                case "FLOOR", "CEILING" -> length.multiply(width);
                default -> null;
            };
            return area == null ? null : area.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros();
        }
    }

    /**
     * What was heard: the object (each field null when not said), the room, the positions, and per position the name
     * of his catalog row ({@code catalogNames}) and the surface it covers ({@code surfaces}), same order, null = none.
     */
    public record Heard(String objectName, String address, String clientName, List<DictationExtractor.Spoken> items,
                        List<String> catalogNames, List<String> surfaces, Room room) {

        public Heard(String objectName, String address, String clientName, List<DictationExtractor.Spoken> items) {
            this(objectName, address, clientName, items, null, null, Room.NONE);
        }

        public Heard(String objectName, String address, String clientName, List<DictationExtractor.Spoken> items,
                     List<String> catalogNames) {
            this(objectName, address, clientName, items, catalogNames, null, Room.NONE);
        }

        /** The catalog name chosen for item {@code i}, or null. */
        public String catalogName(int i) {
            return catalogNames == null || i >= catalogNames.size() ? null : catalogNames.get(i);
        }

        /** The surface item {@code i} covers (WALLS / FLOOR / CEILING), or null. */
        public String surface(int i) {
            return surfaces == null || i >= surfaces.size() ? null : surfaces.get(i);
        }

        /** Item {@code i}'s quantity: as said; else the area of its surface from the room's sizes; else null. */
        public BigDecimal quantity(int i) {
            BigDecimal said = items.get(i).quantity();
            if (said != null) return said;
            String surface = surfaces == null || i >= surfaces.size() ? null : surfaces.get(i);
            return surface == null || room == null ? null : room.area(surface);
        }
    }

    /**
     * {@code catalog} — the names of his own catalog rows. They go in the user turn, after his words, so the system
     * prompt stays the same for every master (its cache); the model only POINTS at a name, code prices it.
     */
    public Heard extract(String text, List<String> catalog) {
        StringBuilder input = new StringBuilder("Що сказав майстер:\n").append(text);
        if (!catalog.isEmpty()) {
            input.append("\n\nЙого каталог (назви, одна на рядок):\n").append(String.join("\n", catalog));
        }
        String json = extractors.forFlow(AiFlow.DICTATION).requestJson(AiInput.text(input.toString()), PROMPT, schema());
        return parse(json);
    }

    @SuppressWarnings("unchecked")
    Heard parse(String json) {
        try {
            Map<String, Object> root = objectMapper.readValue(json, Map.class);
            Map<?, ?> o = root.get("object") instanceof Map<?, ?> m ? m : Map.of();
            Map<?, ?> r = root.get("room") instanceof Map<?, ?> m ? m : Map.of();
            List<String> chosen = new ArrayList<>();
            List<String> surfaces = new ArrayList<>();
            if (root.get("items") instanceof List<?> list) {
                for (Object raw : list) {
                    // Same skip rule as DictationExtractor.parse: a row with no name is not a position.
                    if (raw instanceof Map<?, ?> m && str(m.get("name")) != null) {
                        chosen.add(str(m.get("catalogName")));
                        surfaces.add(surface(str(m.get("surface"))));
                    }
                }
            }
            return new Heard(str(o.get("name")), str(o.get("address")), str(o.get("clientName")),
                    dictation.parse(json), chosen, surfaces,
                    new Room(metres(r.get("length")), metres(r.get("width")), metres(r.get("height"))));
        } catch (AiExtractionException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Assistant JSON unusable: {}", e.getMessage());
            throw new AiExtractionException("error.ai.unavailable", e);
        }
    }

    private static String surface(String raw) {
        if (raw == null) return null;
        String s = raw.toUpperCase(Locale.ROOT);
        return s.equals("WALLS") || s.equals("FLOOR") || s.equals("CEILING") ? s : null;
    }

    /** A size in metres; 0, negatives and nonsense (over 100 m) are «not said». */
    private static BigDecimal metres(Object value) {
        if (value == null) return null;
        try {
            BigDecimal v = new BigDecimal(value.toString().replace(',', '.').trim());
            return v.signum() > 0 && v.compareTo(BigDecimal.valueOf(100)) <= 0 ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String str(Object value) {
        if (value == null) return null;
        String s = value.toString().trim();
        return s.isEmpty() ? null : s;
    }

    private static final String PROMPT = """
            You read a short Ukrainian text in which a construction contractor describes a job to price: where it
            is and what has to be done. It is usually DICTATED, so expect no punctuation, spoken numerals
            («двадцять пʼять» = 25, «півтора» = 1.5, «два п'ятдесят» = 2.5, «шістдесят сантиметрів» = 0.6),
            filler words and self-corrections — when the speaker corrects himself, keep only the corrected value.

            Return:
              - object.name: a short name for the job as he would call it — the room and the place
                («Ванна, Садова 14», «Кухня, кв. Олени»). Built ONLY from words he said; "" when he named neither
                a room nor a place.
              - object.address: the street and number, the city or the village, exactly as said; "" when none.
              - object.clientName: the client's name when he said one («клієнт Іван»); "" otherwise.
              - room.length, room.width, room.height: the room's sizes in METRES exactly as he said them («ванна два
                на два, висота два п'ятдесят» → 2, 2, 2.5). 0 for a size he did not say. Do NOT compute any area.
              - items: one per position of work or material, in the order said:
                  - name: the work or material itself, WITHOUT the quantity, the unit or the price, in his own
                    words («зняти стару плитку», «плитка на стіни») — do not translate, do not invent a more
                    official wording, do not add a position he did not say.
                    Words that only QUALIFY a job are part of it, not a position of their own: «врахувати зарізки»,
                    «з підрізкою», «з урахуванням запилу», «акуратно», «під ключ» belong to the job they describe —
                    unless he gives them their own quantity («запил під 45 — шість метрів» is a position).
                  - unit: "м2", "м.п.", "м", "шт", "кг", "т", "м3", "год", "компл", "точка", "день", "мішок",
                    "уп", "відро", "каністра", "рулон", "лист"; "" when no unit was said.
                    «квадратів» = "м2", «погонних» = "м.п.", «штук» = "шт".
                  - quantity: how many, ONLY when he said the number for THIS position («фартух 3 на 0,6» → 1.8 is
                    a product of his two numbers — allowed; «двадцять квадратів» → 20). One thing named in the
                    singular is 1 («інсталяція для унітазу», «змішувач» → 1). The SAME area carries over: when he
                    gives an area for one job and then names another job on that same surface without a new number
                    («зняти плитку чотирнадцять квадратів і покласти нову», «стяжка 20 квадратів, потім ламінат»), the
                    second job has that same quantity and unit — he said it once for both. Otherwise 0 — never compute
                    a room's wall or floor area yourself; the surface below lets the program do it.
                  - surface: the room's surface this position covers when it is measured by area — "WALLS"
                    («плитка на стіни», «штукатурка стін», «фарбування стін»), "FLOOR" («плитка на підлогу»,
                    «стяжка», «ламінат»), "CEILING" («стеля», «фарбування стелі») — "" for anything else (a piece,
                    a point, a run of metres, a demolition he did not tie to a surface).
                  - unitPrice: the price PER UNIT in hryvnia, ONLY when he said one. 0 otherwise. Never invent one.
                  - type: "WORK" for a job done, "MATERIAL" for goods bought; when unclear, "WORK".
                  - catalogName: when his catalog is given below his words — the name of the ONE row of it that is
                    this same work, copied EXACTLY as written there («зняти стару плитку» → «Демонтаж плитки»). Pick a
                    row only when it is the same job; a similar-sounding different job is not it. Tradesmen's words for
                    the SAME job are the same job: монтаж = укладання = покласти = постелити (плитка, ламінат,
                    лінолеум: «монтаж нової плитки» → «Укладання плитки …»); зняти = демонтаж = збити = демонтувати;
                    шпаклівка = шпаклювання; фарбування = покраска. When the catalog
                    holds the same work in several sizes or variants and his words do not say which, still pick one
                    of THOSE rows (any — the program settles the size) — never "" just because the size was not said.
                    "" when no row is this work — never the closest guess; an unmatched position is asked about.

            Use the sentinels ("" / 0) for whatever was not said — a value you invent becomes a number the client
            signs. If the text names no position at all, return an empty items list.""";

    private static Map<String, Object> schema() {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", STRING);
        item.put("unit", STRING);
        item.put("quantity", NUMBER);
        item.put("surface", STRING);
        item.put("unitPrice", NUMBER);
        item.put("type", STRING);
        item.put("catalogName", STRING);
        Map<String, Object> itemSchema = Map.of("type", "object", "additionalProperties", false,
                "required", List.of("name", "unit", "quantity", "surface", "unitPrice", "type", "catalogName"),
                "properties", item);
        Map<String, Object> object = Map.of("type", "object", "additionalProperties", false,
                "required", List.of("name", "address", "clientName"),
                "properties", Map.of("name", STRING, "address", STRING, "clientName", STRING));
        Map<String, Object> room = Map.of("type", "object", "additionalProperties", false,
                "required", List.of("length", "width", "height"),
                "properties", Map.of("length", NUMBER, "width", NUMBER, "height", NUMBER));
        return Map.of("type", "object", "additionalProperties", false, "required", List.of("object", "room", "items"),
                "properties", Map.of("object", object, "room", room, "items", Map.of("type", "array", "items", itemSchema)));
    }
}
