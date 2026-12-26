package com.example.hms.cdshooks.bpa;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

/**
 * How an advisory finds a word on the chart, whatever its case or accents: the record is written in French or
 * Spanish. QA R117-J-10: « Artéméther-luméfantrine » was not "artemether", so the malaria advice went on after the
 * treatment was given (the consciousness words had the same defect, QA D953). Every rule reads through here.
 */
final class ChartWords {

    private ChartWords() {
    }

    static boolean anyIn(String value, List<String> words) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String plain = folded(value);
        return words.stream().anyMatch(word -> plain.contains(folded(word)));
    }

    private static String folded(String value) {
        return Normalizer.normalize(value.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
    }
}
