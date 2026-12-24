package com.majstr.backend.service;

import java.util.List;
import java.util.Locale;

/**
 * What a line's name says about tile (iteration-assistant-2b fixes, owner 2026-12-23): ONE predicate for «Схоже, забув»,
 * the tile area and «Не сходиться», so the three can never disagree about which lines are the tile being laid.
 *
 * <p>Laying = a laying verb («Укладання», «Укладка», «Облицювання», «Монтаж») AND a tile noun (плитка, керамограніт,
 * мозаїка) AND none of the words of a job that only prepares, repairs, protects or is another material — «Підготовка
 * старої плитки під укладання плитки на плитку», «Ремонт…», «Сортування…», «Захисне укриття…», сайдинг, цегляна кладка,
 * тротуарна плитка, ґрунтування / стяжка під плитку, демонтаж, затирка, герметик, гідроізоляція, a «(плюс % до м.кв.)»
 * surcharge on tile already counted, a decorative gypsum tile. Brick masonry is «кладка» — a «кабанчик, «цегла»» tile is
 * still tile.</p>
 */
public final class TileWork {

    private TileWork() {}

    private static final List<String> LAYING_VERBS = List.of("укладання", "укладка", "облицювання", "монтаж");
    private static final List<String> TILE_NOUNS = List.of("плитк", "керамограніт", "мозаїк");
    private static final List<String> NOT_LAYING = List.of(
            "підготов", "ремонт", "сортуван", "укриття", "укритт", "захисн", "сайдинг", "тротуарн",
            "ґрунт", "грунт", "стяжк", "демонтаж", "зняття", "затир", "заповнення швів", "миття", "герметик",
            "гідроізол", "очищ", "різання", "виріз", "свердл", "підрізк", "профіл", "кутник", "куточ", "плінтус",
            "гіпсов",
            // «(плюс % до м.кв.)» is a surcharge on tile already counted, not more tile.
            "плюс %");

    /**
     * Brick masonry («Кладка цегли», «Цегляна кладка») — matched only where a WORD starts with it: «кладк» sits inside
     * «уКЛАДКа» and once dropped every «Укладка плитки…».
     */
    private static final java.util.regex.Pattern MASONRY =
            java.util.regex.Pattern.compile("(?<!\\p{L})кладк", java.util.regex.Pattern.UNICODE_CHARACTER_CLASS);

    private static String lower(String name) {
        return name == null ? "" : name.toLowerCase(Locale.ROOT).replace('’', 'ʼ').replace('\'', 'ʼ');
    }

    /** The tile being laid. */
    public static boolean laying(String name) {
        String n = lower(name);
        return LAYING_VERBS.stream().anyMatch(n::contains)
                && TILE_NOUNS.stream().anyMatch(n::contains)
                && NOT_LAYING.stream().noneMatch(n::contains)
                && !MASONRY.matcher(n).find();
    }

    /**
     * Grout: «Затирання швів…» or «Заповнення швів…» — the joints themselves; a sealant («герметиком») is not grout, nor
     * «затирання машиною» of a concrete floor, nor washing «після затирання».
     */
    public static boolean grout(String name) {
        String n = lower(name);
        boolean joints = ((n.contains("затир") || n.contains("затір")) && n.contains("шв")) || n.contains("заповнення швів");
        return joints && !n.contains("герметик") && !n.contains("миття");
    }

    /** Washing the tile after grouting. */
    public static boolean washing(String name) {
        return lower(name).contains("миття плитк");
    }
}
