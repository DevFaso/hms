package com.example.hms.service.allergy;

import java.util.Map;
import java.util.Set;

/**
 * QA R117-D-01: one substance under two names, for the checks that compare medicines by their words. Kept beside
 * {@link DrugClassAllergy}: the names of the penicillins and of co-trimoxazole are written in this package only.
 */
public final class SameSubstance {

    private static final Set<String> COTRIMOXAZOLE = Set.of("trimetoprim", "sulfametoxazol");

    /**
     * One substance under two names, in the spelling {@code OrderedDrugIdentity.ingredientsOf} gives: the INN beside
     * the United States name or the chemical one, and the words of the salts the list names.
     */
    private static final Map<String, Set<String>> SAME_SUBSTANCE = Map.ofEntries(
        Map.entry("acetilsalicilic", Set.of("aspirin")),
        Map.entry("acetilsalicilat", Set.of("aspirin")),
        Map.entry("rifampin", Set.of("rifampicin")),
        Map.entry("acetaminofen", Set.of("paracetamol")),
        Map.entry("albuterol", Set.of("salbutamol")),
        Map.entry("gliburid", Set.of("glibenclamid")),
        Map.entry("epinefrin", Set.of("adrenalin")),
        Map.entry("chlorur", Set.of("clorid")),
        Map.entry("clorur", Set.of("clorid")),
        Map.entry("chlorid", Set.of("clorid")),
        Map.entry("potasic", Set.of("potasium")),
        Map.entry("potasi", Set.of("potasium")),
        Map.entry("fenoximetilpenicilin", Set.of("penicilin", "v")),
        Map.entry("cotrimoxazol", COTRIMOXAZOLE),
        Map.entry("trimoxazol", COTRIMOXAZOLE));

    private SameSubstance() {
    }

    /** The names this word is read under: itself when it has one name only. */
    public static Set<String> namesOf(String word) {
        return SAME_SUBSTANCE.getOrDefault(word, Set.of(word));
    }
}
