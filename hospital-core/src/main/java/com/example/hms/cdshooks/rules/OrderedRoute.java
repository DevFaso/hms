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
 */
public record OrderedRoute(String written, String code, String formulation) {

    /** The route the numeric paracetamol limits in this codebase are written for. */
    public static final String ORAL = "PO";

    public static final OrderedRoute NOT_STATED = new OrderedRoute(null, null, null);

    private static final Set<String> SWALLOWED = Set.of(ORAL, "SL");
    private static final Set<String> INJECTED = Set.of("IV", "IM", "SC");
    private static final Set<String> RECTAL = Set.of("PR");
    private static final List<String> SWALLOWED_FORMS = List.of("tablet", "comprim", "capsule", "capsula", "gelule",
        "syrup", "sirop", "jarabe", "sachet", "buvable");
    private static final List<String> INJECTED_FORMS =
        List.of("inject", "inyec", "perfus", "infus", "ampoule", "ampule");
    private static final List<String> RECTAL_FORMS = List.of("suppos", "suposit");

    /** QA R101-02: how a product's form is given, where its name says so plainly. */
    public enum FormFamily {
        /** Tablets, capsules, syrups, sachets: by mouth (PO) or under the tongue (SL). */
        SWALLOWED(SWALLOWED_FORMS, OrderedRoute.SWALLOWED),
        /** Injections, infusions, ampoules: IV, IM or SC. */
        INJECTED(INJECTED_FORMS, OrderedRoute.INJECTED),
        /** Suppositories: PR. */
        RECTAL(RECTAL_FORMS, OrderedRoute.RECTAL);

        private final List<String> words;
        private final Set<String> routes;

        FormFamily(List<String> words, Set<String> routes) {
            this.words = words;
            this.routes = routes;
        }

        /** The folded words that name this family in a catalogue form. */
        public List<String> words() {
            return words;
        }

        /** The route codes this family is given by. */
        public Set<String> routes() {
            return routes;
        }

        /**
         * The family {@code form} (a catalogue form, any case or accents) plainly names, or {@code null}: a form
         * that names none (a cream, drops, a powder) or more than one (« ampoule buvable ») is not judged.
         */
        public static FormFamily of(String form) {
            String folded = normalized(form);
            if (folded == null) {
                return null;
            }
            FormFamily found = null;
            for (FormFamily family : values()) {
                if (family.words.stream().anyMatch(folded::contains)) {
                    if (found != null) {
                        return null;
                    }
                    found = family;
                }
            }
            return found;
        }
    }

    public static OrderedRoute of(String route, String formulation) {
        String written = route == null || route.isBlank() ? null : route.trim();
        return new OrderedRoute(written, MedicationRoutes.canonical(written), normalized(formulation));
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
