package com.example.hms.cdshooks.rules;

import com.example.hms.service.emar.MedicationRoutes;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * CR-01: the route and formulation of the order being judged, as the order states them. A catalogue
 * item's route says what that product is for and nothing about what was ordered, so it never stands
 * in here. Route words go through the one reading ({@link MedicationRoutes}); a route that reading
 * does not know stays unknown.
 *
 * @param written     the route as written; {@code null} when the order states none
 * @param code        the route's code (PO, IV, PR, ...); {@code null} when none is stated or it is unknown
 * @param formulation the ordered product's form, lower-cased without accents; {@code null} when unknown
 * @param formIdentified whether {@code formulation} is the form of the product the order names (linked, or
 *                    resolved to one product); {@code false} when it is the form of one of several products
 *                    a typed name matches, which says nothing about the product that will be given
 */
public record OrderedRoute(String written, String code, String formulation, boolean formIdentified) {

    /** The route the numeric paracetamol limits in this codebase are written for. */
    public static final String ORAL = "PO";

    public static final OrderedRoute NOT_STATED = new OrderedRoute(null, null, null, true);

    private static final Set<String> SWALLOWED = Set.of(ORAL, "SL");
    private static final Set<String> INJECTED = Set.of("IV", "IM", "SC");
    private static final Set<String> RECTAL = Set.of("PR");
    private static final List<String> SWALLOWED_FORMS = List.of("tablet", "comprim", "capsule", "capsula", "gelule",
        "syrup", "sirop", "jarabe", "sachet");
    private static final List<String> INJECTED_FORMS = List.of("ampoule", "ampule");
    private static final List<String> RECTAL_FORMS = List.of("suppos", "suposit");
    private static final List<String> SWALLOWED_QUALIFIERS = List.of("oral", "buvable");
    private static final List<String> INJECTED_QUALIFIERS = List.of("inject", "inyec", "perfus", "infus",
        "sous-cut", "sous cut", "subcut", "sub-cut");
    /** The subcutaneous words, read as injected before the skin word « cutan » is looked for. */
    private static final java.util.regex.Pattern SUBCUTANEOUS =
        java.util.regex.Pattern.compile("sous[- ]?cut|sub-?cut");
    private static final List<String> RECTAL_QUALIFIERS = List.of("rectal");

    /**
     * Words that say a form is given by a route none of the families covers (inhaled, vaginal, in the eye,
     * the nose or the ear, on the skin). A form that carries one is not judged, whatever else it says: a
     * « capsule for inhalation » is not swallowed and a « vaginal tablet » is not taken by mouth.
     */
    public static final List<String> OTHER_ROUTE_QUALIFIERS = List.of("inhal", "nebul", "vagin", "ophtalm",
        "ophthalm", "oftalm", "nasal", "auricul", "cutan", "topi", "derm");

    /** QA R101-02: how a product's form is given, where its name says so plainly. */
    public enum FormFamily {
        /** Tablets, capsules, syrups, sachets: by mouth (PO) or under the tongue (SL). */
        SWALLOWED(SWALLOWED_FORMS, SWALLOWED_QUALIFIERS, OrderedRoute.SWALLOWED),
        /** Injections, infusions, ampoules: IV, IM or SC. */
        INJECTED(INJECTED_FORMS, INJECTED_QUALIFIERS, OrderedRoute.INJECTED),
        /** Suppositories: PR. */
        RECTAL(RECTAL_FORMS, RECTAL_QUALIFIERS, OrderedRoute.RECTAL);

        private final List<String> words;
        private final List<String> qualifiers;
        private final Set<String> routes;

        FormFamily(List<String> words, List<String> qualifiers, Set<String> routes) {
            this.words = words;
            this.qualifiers = qualifiers;
            this.routes = routes;
        }

        /** The folded words that name this family's kind of product (a tablet, an ampoule, a suppository). */
        public List<String> words() {
            return words;
        }

        /** The folded words that state this family's route outright (« injectable », « buvable », « rectal »). */
        public List<String> qualifiers() {
            return qualifiers;
        }

        /** The route codes this family is given by. */
        public Set<String> routes() {
            return routes;
        }

        /**
         * The family {@code form} (a catalogue form, any case or accents) plainly names, or {@code null}.
         * What the form says about its route wins over the kind of product: a route outside the families
         * (« capsule for inhalation ») is not judged, and a stated route decides (« ampoule buvable » is
         * taken by mouth, « comprimé pour solution injectable » is injected). With no such word the kind
         * of product decides. A form that names no family (a cream, drops, a powder), or two at the same
         * level, is not judged.
         */
        public static FormFamily of(String form) {
            String folded = normalized(form);
            if (folded == null) {
                return null;
            }
            // Review of #1671: « sous-cutanée » is an injected route, not a form applied to the skin
            // (« cutan »); only those words are set aside before the words of other routes are read.
            String otherWords = SUBCUTANEOUS.matcher(folded).replaceAll(" ");
            if (OTHER_ROUTE_QUALIFIERS.stream().anyMatch(otherWords::contains)) {
                return null;
            }
            List<FormFamily> stated = java.util.Arrays.stream(values())
                .filter(family -> family.qualifiers.stream().anyMatch(folded::contains)).toList();
            if (!stated.isEmpty()) {
                return stated.size() == 1 ? stated.get(0) : null;
            }
            List<FormFamily> named = java.util.Arrays.stream(values())
                .filter(family -> family.words.stream().anyMatch(folded::contains)).toList();
            return named.size() == 1 ? named.get(0) : null;
        }
    }

    public static OrderedRoute of(String route, String formulation) {
        String written = route == null || route.isBlank() ? null : route.trim();
        return new OrderedRoute(written, MedicationRoutes.canonical(written), normalized(formulation), true);
    }

    /**
     * This route with a form that is only one of several products' a typed name matches (the order links
     * none of them): the dose rules still read it, the route check does not.
     */
    public OrderedRoute withFormOfAnUnidentifiedProduct() {
        return new OrderedRoute(written, code, formulation, false);
    }

    public boolean stated() {
        return written != null;
    }

    /**
     * Whether the product's form cannot be given by the ordered route: a suppository ordered by mouth,
     * a tablet ordered IV. Only names a form plainly fits; any other form is not judged.
     */
    public boolean contradictsFormulation() {
        return contradictedFamily() != null;
    }

    /**
     * QA R101-02: the family of the product's form when the ordered route is not one of its routes (an
     * injectable ordered by mouth), else {@code null}. An unknown route or form is not judged.
     */
    public FormFamily contradictedFamily() {
        if (code == null || formulation == null) {
            return null;
        }
        FormFamily family = FormFamily.of(formulation);
        return family == null || family.routes().contains(code) ? null : family;
    }

    private static String normalized(String formulation) {
        if (formulation == null || formulation.isBlank()) {
            return null;
        }
        return Normalizer.normalize(formulation.trim(), Normalizer.Form.NFD)
            .replaceAll("\\p{M}+", "")
            .toLowerCase(Locale.ROOT);
    }
}
