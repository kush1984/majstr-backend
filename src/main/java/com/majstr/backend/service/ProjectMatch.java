package com.majstr.backend.service;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Whether what the master said names one of his objects (owner's fixes, 2026-12-23) — code's match, never the
 * model's. An address names an object when every house number said is on it and a street word is too («Садова 14» is
 * «Квартира, вул. Садова 14»); without a number, two words of it must be there. Words that name no place («вул.»,
 * «квартира», «ремонт», «ванна»…) count for nothing, so «Ванна» alone never matches every bathroom he has.
 */
public final class ProjectMatch {

    private ProjectMatch() {}

    private static final Set<String> NOISE = Set.of(
            "вул", "вулиця", "вулиці", "просп", "проспект", "пров", "провулок", "бул", "бульвар", "пл", "площа", "кв",
            "квартира", "квартири", "буд", "будинок", "будинку", "дім", "обʼєкт", "обєкт", "ремонт", "м", "місто", "смт",
            "село", "с", "ванна", "ванни", "кухня", "кухні", "санвузол", "туалет", "кімната", "спальня", "коридор",
            "вітальня", "балкон", "офіс", "дача", "котедж", "під", "ключ", "на", "і", "та", "в", "у");

    record Tokens(Set<String> numbers, Set<String> words) {}

    static Tokens tokens(String text) {
        Set<String> numbers = new HashSet<>();
        Set<String> words = new HashSet<>();
        if (text == null) return new Tokens(numbers, words);
        String n = text.toLowerCase(Locale.ROOT).replace('’', 'ʼ').replace('\'', 'ʼ').replace("ʼ", "");
        for (String t : n.split("[^\\p{L}\\p{N}]+")) {
            if (t.isEmpty() || NOISE.contains(t)) continue;
            if (Character.isDigit(t.charAt(0))) {
                numbers.add(t);
            } else if (t.length() >= 3) {
                words.add(t.length() > 5 ? t.substring(0, 5) : t);
            }
        }
        return new Tokens(numbers, words);
    }

    /** The heard address (else the heard object name) names this object (its name and address together). */
    public static boolean sameObject(String heardAddress, String heardName, String projectName, String projectAddress) {
        Tokens object = tokens((projectName == null ? "" : projectName) + " " + (projectAddress == null ? "" : projectAddress));
        for (String said : new String[] {heardAddress, heardName}) {
            Tokens heard = tokens(said);
            if (heard.words().isEmpty()) continue;
            boolean words = heard.words().stream().anyMatch(object.words()::contains);
            if (!heard.numbers().isEmpty()) {
                if (words && object.numbers().containsAll(heard.numbers())) return true;
            } else if (heard.words().size() >= 2 && object.words().containsAll(heard.words())) {
                return true;
            }
        }
        return false;
    }
}
