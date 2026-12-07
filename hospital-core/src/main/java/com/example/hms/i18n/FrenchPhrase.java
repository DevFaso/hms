package com.example.hms.i18n;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** French prepositions around displayed names; stored names are never rewritten. */
public final class FrenchPhrase {
    private static final Pattern ARTICLE = Pattern.compile("^(le|la|les)\\s+|^(l[’'])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern PLACE = Pattern.compile(
        "^(centre|hôpital|hopital|clinique|laboratoire|pharmacie|service|unité|unite)(?=$|[^\\p{L}])",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern VOWEL = Pattern.compile("^[aeiouàâäéèêëîïôöùûüœæ]", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern VOWEL_Y_NAME = Pattern.compile(
        "^(yves|yvette|yvonne|yvan|yvon)(?=$|[^\\p{L}])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Pattern MUTE_H = Pattern.compile(
        "^(henri|henriette|hélène|hélio|honoré|hugo|hubert|hôpital|hopital)(?=$|[^\\p{L}])",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private FrenchPhrase() { }

    public static String format(String value, String preposition, boolean isPlace, char apostrophe) {
        String name = value.strip();
        boolean at = preposition.equalsIgnoreCase("à");
        String prefix = preposition.equalsIgnoreCase("auprès de") ? "auprès " : "";
        Matcher article = ARTICLE.matcher(name);
        Matcher place = PLACE.matcher(name);
        String result;
        if (isPlace && article.find()) {
            String noun = name.substring(article.end());
            String kind = (article.group(1) == null ? article.group(2) : article.group(1)).toLowerCase(Locale.FRENCH);
            result = prefix + withArticle(noun, kind, at, apostrophe);
        } else if (isPlace && place.find()) {
            String noun = place.group(1).toLowerCase(Locale.FRENCH);
            result = prefix + atPlace(name, noun, at, apostrophe);
        } else if (!at && (VOWEL.matcher(name).find() || VOWEL_Y_NAME.matcher(name).find() || MUTE_H.matcher(name).find())) {
            result = prefix + "d" + apostrophe + name;
        } else {
            result = prefix + (at ? "à " : "de ") + name;
        }
        return Character.isUpperCase(preposition.charAt(0))
            ? Character.toUpperCase(result.charAt(0)) + result.substring(1) : result;
    }

    private static String withArticle(String noun, String kind, boolean at, char apostrophe) {
        return switch (kind) {
            case "le" -> (at ? "au " : "du ") + noun;
            case "les" -> (at ? "aux " : "des ") + noun;
            case "la" -> (at ? "à la " : "de la ") + noun;
            default -> (at ? "à l" : "de l") + apostrophe + noun;
        };
    }

    private static String atPlace(String name, String noun, boolean at, char apostrophe) {
        if (Set.of("hôpital", "hopital", "unité", "unite").contains(noun)) {
            return (at ? "à l" : "de l") + apostrophe + name;
        }
        return withArticle(name, Set.of("clinique", "pharmacie").contains(noun) ? "la" : "le", at, apostrophe);
    }
}
