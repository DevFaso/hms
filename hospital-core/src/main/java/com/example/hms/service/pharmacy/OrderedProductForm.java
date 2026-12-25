package com.example.hms.service.pharmacy;

import com.example.hms.model.medication.MedicationCatalogItem;

import java.text.Normalizer;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * QA R117-RT-G (review of #1819): the form an order's name says, against the form of a catalogue item. A name
 * edited to « Paracétamol 500 mg suppositoire » after the 500 mg tablet was picked states the tablet's strength
 * and is another product; « Paracétamol sirop » states no strength at all. Neither is found by comparing
 * strengths.
 *
 * <p>A closed list of words for a form, in French, English and Spanish, each read as the kinds of product it may
 * be (« solution » is any liquid, « sirop » one taken by mouth). A text says the kinds every one of its form
 * words allows; words that allow nothing together (« comprimé pour suspension buvable », « poudre pour solution
 * injectable ») say nothing. Two texts contradict each other only when both say something and share no kind.
 * Read word by word with no pattern: linear in the length of the text. Pure functions.
 */
public final class OrderedProductForm {

    private OrderedProductForm() {
    }

    private enum Kind { TABLET, CAPSULE, SUPPOSITORY, ORAL_LIQUID, INJECTABLE, DROPS, ON_THE_SKIN, POWDER, INHALED }

    private static final Set<Kind> ANY_LIQUID = EnumSet.of(Kind.ORAL_LIQUID, Kind.INJECTABLE, Kind.DROPS);
    private static final Set<Kind> DROPS_OR_BY_MOUTH = EnumSet.of(Kind.DROPS, Kind.ORAL_LIQUID);
    /** A powder is also what an injection is made from: « Ceftriaxone 1 g injectable » on a « Poudre » item. */
    private static final Set<Kind> POWDER_OR_INJECTED = EnumSet.of(Kind.POWDER, Kind.INJECTABLE);

    /** A word that begins this way is a word for a form. Long stems only: a short one begins medicine names. */
    private static final List<Map.Entry<String, Set<Kind>>> STEMS = List.of(
        Map.entry("comprim", EnumSet.of(Kind.TABLET)),
        Map.entry("tablet", EnumSet.of(Kind.TABLET)),
        Map.entry("gelule", EnumSet.of(Kind.CAPSULE)),
        Map.entry("capsul", EnumSet.of(Kind.CAPSULE)),
        Map.entry("supposit", EnumSet.of(Kind.SUPPOSITORY)),
        Map.entry("suposit", EnumSet.of(Kind.SUPPOSITORY)),
        Map.entry("sirop", EnumSet.of(Kind.ORAL_LIQUID)),
        Map.entry("syrup", EnumSet.of(Kind.ORAL_LIQUID)),
        Map.entry("jarabe", EnumSet.of(Kind.ORAL_LIQUID)),
        Map.entry("buvable", EnumSet.of(Kind.ORAL_LIQUID)),
        Map.entry("elixir", EnumSet.of(Kind.ORAL_LIQUID)),
        Map.entry("inject", EnumSet.of(Kind.INJECTABLE)),
        Map.entry("inyect", EnumSet.of(Kind.INJECTABLE)),
        Map.entry("perfus", EnumSet.of(Kind.INJECTABLE)),
        Map.entry("infus", EnumSet.of(Kind.INJECTABLE)),
        Map.entry("ampoul", EnumSet.of(Kind.INJECTABLE)),
        Map.entry("collyr", EnumSet.of(Kind.DROPS)),
        Map.entry("suspens", ANY_LIQUID),
        Map.entry("pommad", EnumSet.of(Kind.ON_THE_SKIN)),
        Map.entry("ointment", EnumSet.of(Kind.ON_THE_SKIN)),
        Map.entry("inhal", EnumSet.of(Kind.INHALED)));

    /** A whole word for a form. */
    private static final Map<String, Set<Kind>> WORDS = Map.ofEntries(
        Map.entry("cp", EnumSet.of(Kind.TABLET)),
        Map.entry("cps", EnumSet.of(Kind.TABLET)),
        Map.entry("cpr", EnumSet.of(Kind.TABLET)),
        Map.entry("tab", EnumSet.of(Kind.TABLET)),
        Map.entry("tabs", EnumSet.of(Kind.TABLET)),
        Map.entry("caps", EnumSet.of(Kind.CAPSULE)),
        Map.entry("suppo", EnumSet.of(Kind.SUPPOSITORY)),
        Map.entry("inj", EnumSet.of(Kind.INJECTABLE)),
        // The way it is given says the injectable: « Morphine IV 10 mg » is not the tablet.
        Map.entry("im", EnumSet.of(Kind.INJECTABLE)),
        Map.entry("iv", EnumSet.of(Kind.INJECTABLE)),
        Map.entry("ivd", EnumSet.of(Kind.INJECTABLE)),
        Map.entry("sc", EnumSet.of(Kind.INJECTABLE)),
        Map.entry("ampul", EnumSet.of(Kind.INJECTABLE)),
        Map.entry("ampule", EnumSet.of(Kind.INJECTABLE)),
        Map.entry("goutte", DROPS_OR_BY_MOUTH),
        Map.entry("gouttes", DROPS_OR_BY_MOUTH),
        Map.entry("drop", DROPS_OR_BY_MOUTH),
        Map.entry("drops", DROPS_OR_BY_MOUTH),
        Map.entry("gota", DROPS_OR_BY_MOUTH),
        Map.entry("gotas", DROPS_OR_BY_MOUTH),
        Map.entry("solution", ANY_LIQUID),
        Map.entry("solutions", ANY_LIQUID),
        Map.entry("solute", ANY_LIQUID),
        Map.entry("solucion", ANY_LIQUID),
        Map.entry("soluciones", ANY_LIQUID),
        Map.entry("liquide", ANY_LIQUID),
        Map.entry("liquid", ANY_LIQUID),
        Map.entry("creme", EnumSet.of(Kind.ON_THE_SKIN)),
        Map.entry("cremes", EnumSet.of(Kind.ON_THE_SKIN)),
        Map.entry("cream", EnumSet.of(Kind.ON_THE_SKIN)),
        Map.entry("creams", EnumSet.of(Kind.ON_THE_SKIN)),
        Map.entry("crema", EnumSet.of(Kind.ON_THE_SKIN)),
        Map.entry("cremas", EnumSet.of(Kind.ON_THE_SKIN)),
        Map.entry("pomada", EnumSet.of(Kind.ON_THE_SKIN)),
        Map.entry("pomadas", EnumSet.of(Kind.ON_THE_SKIN)),
        Map.entry("gel", EnumSet.of(Kind.ON_THE_SKIN)),
        Map.entry("lotion", EnumSet.of(Kind.ON_THE_SKIN)),
        Map.entry("sachet", EnumSet.of(Kind.POWDER)),
        Map.entry("sachets", EnumSet.of(Kind.POWDER)),
        Map.entry("poudre", POWDER_OR_INJECTED),
        Map.entry("poudres", POWDER_OR_INJECTED),
        Map.entry("powder", POWDER_OR_INJECTED),
        Map.entry("powders", POWDER_OR_INJECTED),
        Map.entry("polvo", POWDER_OR_INJECTED),
        Map.entry("polvos", POWDER_OR_INJECTED));

    /**
     * Whether the name says a form the item is not: both say one, and no kind of product is both. The item's
     * form is its recorded one, else, with none recorded, what its names say. An item or a name that says no
     * form, or says two that do not go together, contradicts nothing.
     */
    public static boolean contradicts(String orderName, MedicationCatalogItem item) {
        if (item == null) {
            return false;
        }
        Set<Kind> named = kindsSaid(orderName);
        if (named.isEmpty()) {
            return false;
        }
        boolean formRecorded = item.getForm() != null && !item.getForm().isBlank();
        Set<Kind> ofItem = kindsSaid(formRecorded ? item.getForm()
            : String.join(" ", java.util.Objects.toString(item.getNameFr(), ""),
                java.util.Objects.toString(item.getGenericName(), ""),
                java.util.Objects.toString(item.getBrandName(), "")));
        return !ofItem.isEmpty() && named.stream().noneMatch(ofItem::contains);
    }

    /**
     * Tenth review of #1819, for a pick kept through a name edit: whether this one word for a form is a form the
     * item is. Word by word, so that words for forms that do not go together (« poudre pour suspension buvable »
     * over a tablet) are each found against the item, instead of saying nothing between them. False when the
     * word is no form word, when the item says no form, and when no kind of product is both.
     */
    static boolean formWordAgrees(String word, MedicationCatalogItem item) {
        Set<Kind> said = kindsOf(word);
        if (said.isEmpty() || item == null) {
            return false;
        }
        boolean formRecorded = item.getForm() != null && !item.getForm().isBlank();
        Set<Kind> ofItem = kindsSaid(formRecorded ? item.getForm()
            : String.join(" ", java.util.Objects.toString(item.getNameFr(), ""),
                java.util.Objects.toString(item.getGenericName(), ""),
                java.util.Objects.toString(item.getBrandName(), "")));
        return said.stream().anyMatch(ofItem::contains);
    }

    /** Whether a word, lower case and without accents, is a word for a form. */
    static boolean isFormWord(String word) {
        return !kindsOf(word).isEmpty();
    }

    /** The kinds every form word of the text allows; empty when it holds none, or they allow nothing together. */
    private static Set<Kind> kindsSaid(String text) {
        if (text == null) {
            return Set.of();
        }
        String folded = Normalizer.normalize(text, Normalizer.Form.NFD).toLowerCase(Locale.ROOT);
        Set<Kind> said = null;
        StringBuilder word = new StringBuilder();
        for (int i = 0; i <= folded.length(); i++) {
            char c = i < folded.length() ? folded.charAt(i) : ' ';
            if (Character.getType(c) == Character.NON_SPACING_MARK) {
                continue;
            }
            if (Character.isLetter(c)) {
                word.append(c);
                continue;
            }
            if (word.length() > 0) {
                Set<Kind> kinds = kindsOf(word.toString());
                word.setLength(0);
                if (!kinds.isEmpty()) {
                    if (said == null) {
                        said = EnumSet.copyOf(kinds);
                    } else {
                        said.retainAll(kinds);
                    }
                }
            }
        }
        return said == null ? Set.of() : said;
    }

    /** The kinds of product a word for a form may be; empty when the word is none. */
    private static Set<Kind> kindsOf(String word) {
        Set<Kind> whole = WORDS.get(word);
        if (whole != null) {
            return whole;
        }
        for (Map.Entry<String, Set<Kind>> stem : STEMS) {
            if (word.startsWith(stem.getKey())) {
                return stem.getValue();
            }
        }
        return Set.of();
    }
}
