package com.example.hms.service.allergy;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * QA D1149 (round 21): a documented allergy to a drug CLASS covers the drugs
 * of that class, whatever their names. Before this, the penicillin rule was
 * the only class the allergy check knew, so a "Sulfamides" allergy let
 * co-trimoxazole be prescribed and signed with no alert. Every allergy check
 * (the prescription's block, the CDS medication-prescribe card) asks here.
 *
 * <p>Class membership comes only from data the repository already holds:
 * <ul>
 *   <li>penicillins: the existing rule (the "-cillin" drug names);</li>
 *   <li>sulfonamide antibacterials: the drug's name carrying the sulfonamide
 *       stem ("sulfa-": sulfamethoxazole, sulfadiazine, sulfadoxine, not
 *       "sulfate"), co-trimoxazole, which the drug-interaction knowledge base
 *       (V63, V120) records as trimethoprim/sulfamethoxazole, and a catalogue
 *       item whose WHO ATC code is in the sulfonamide groups J01EB, J01EC,
 *       J01ED or J01EE (ATC J01EA, trimethoprim alone, is not a sulfonamide);</li>
 *   <li>QA R117-D-08, NSAIDs and aspirin: the WHO INN stems and ATC groups
 *       ("AINS" on the list let ibuprofen through).</li>
 * </ul>
 * Text is compared lower-case and accent-free, as the allergy list is kept in
 * French, English and Spanish words rather than codes. Pure functions.
 *
 * <p>QA D1183 (round 22): clinicians type BRAND names. Bactrim passed a
 * "Sulfamides" allergy and Augmentin was signed for a penicillin-allergic
 * patient. The repository holds no brand data, so a medication name carrying
 * one of these standard brand equivalences is read with its generic names
 * ({@link #withGenericNames}) before any class rule:
 * <ul>
 *   <li>Bactrim (Bactrim Forte), Septra -&gt; sulfamethoxazole + trimethoprim
 *       (co-trimoxazole);</li>
 *   <li>Augmentin -&gt; amoxicillin + clavulanic acid.</li>
 * </ul>
 * Nothing else is added. A catalogue item's own generic name is the other
 * source (the prescription check reads it with the typed name).
 *
 * <p>QA D1183 / D1149 (round 23, sixth round): a short brand list always
 * misses the next brand (Septrin, Fansidar, Eusaprim, Totapen, Orbénine and
 * Ospen passed). The rule is now the active ingredient (INN):
 * <ul>
 *   <li>class membership by the WHO INN stems the repository already used
 *       ("-cillin" for the penicillins, "sulfa-" for the sulfonamides,
 *       "cef-"/"ceph-" and "-penem" for the other beta-lactams) and by the
 *       WHO ATC groups (J01C penicillins, J01EB to J01EE sulfonamides) of a
 *       catalogue item;</li>
 *   <li>a brand -&gt; INN map limited to brands registered in West Africa,
 *       each a standard brand equivalence (see {@link #BRAND_GENERICS});</li>
 *   <li>the safety net: a name that resolves to no INN at all
 *       ({@code AllergyDrugIdentity.resolved}) while the patient carries a drug-class
 *       allergy ({@link #namesDrugClass}) is never passed in silence - the
 *       prescriber must acknowledge "allergy check impossible"
 *       ({@code AllergyDrugIdentity}).</li>
 * </ul>
 */
public final class DrugClassAllergy {

    /** "penicillin" / "pénicilline" / "penicilina". */
    private static final String PENICIL_STEM = "penicil";

    /** The sulfonamide class named by an allergy: sulfamides, sulfonamides, sulphonamides, sulfamidas, "sulfa". */
    private static final Pattern SULFONAMIDE_CLASS =
        Pattern.compile("sul(?:f|ph)(?:on)?amid|\\bsul(?:f|ph)a\\b");

    /** A sulfonamide drug name: the "sulfa-" stem, never "sulfate". */
    private static final Pattern SULFONAMIDE_DRUG = Pattern.compile("\\bsul(?:f|ph)a(?!t)");

    /** Co-trimoxazole, recorded by the interaction base as trimethoprim/sulfamethoxazole. */
    private static final Pattern COTRIMOXAZOLE = Pattern.compile("co-?trimoxazol");

    /** WHO ATC sulfonamide groups (J01EA, trimethoprim alone, is left out). */
    private static final Pattern SULFONAMIDE_ATC = Pattern.compile("^J01E[BCDE]");

    /** WHO ATC group J01C: beta-lactam antibacterials, penicillins. */
    private static final Pattern PENICILLIN_ATC = Pattern.compile("^J01C");

    /** The NSAID class named by an allergy: AINS, AINE, NSAID, "anti-inflammatoires" (steroids are another class). */
    private static final Pattern NSAID_CLASS = Pattern.compile("\\b(?:ains|aines?|nsaids?)\\b");
    private static final Pattern ANTI_INFLAMMATORY = Pattern.compile("anti-?\\s?inflam");
    private static final Pattern STEROID = Pattern.compile("(?<!non[ -])(?<!no )\\be?steroid");

    /** An NSAID by its name: the WHO INN stems -profen, -fenac, -oxicam and -coxib, and those without a stem. */
    private static final Pattern NSAID_DRUG = Pattern.compile(
        "profen|fenac|oxicam|coxib|\\baspirin|acet[iy]l-?\\s?salic[iy]l|naprox|indomet|ketorolac|mefenami|niflumi|"
        + "tiaprofeni|nimesulid|etodolac|nabumeton|sulindac|fen[iy]lbutazon|phen[iy]lbutazon");

    /** WHO ATC: M01A anti-inflammatory non-steroids (M01AX05 glucosamine and the like left out), and aspirin. */
    private static final Pattern NSAID_ATC = Pattern.compile("^(?:M01A[ABCEGH]|N02BA|B01AC06)");

    private static final Pattern PARACETAMOL = Pattern.compile("\\bparacetamol|\\bacetamino(?:ph|f)en");

    private static final String COTRIMOXAZOLE_INN = "sulfamethoxazole trimethoprim co-trimoxazole";

    /** QA D1462: the names {@code ParacetamolIdentity} reads as the drug. */
    private static final String PARACETAMOL_INN = "paracetamol acetaminophen acetaminophene acetaminofen";

    private static final String PENICILLIN_V_INN =
        "phenoxymethylpenicillin phenoxymethylpenicilline fenoximetilpenicilina penicillin v";

    /**
     * QA D1183: brand -&gt; INN, ONLY standard brand equivalences of brands
     * registered and prescribed in West Africa (round 23 decision; no other
     * brand is added). The INN is written in the three languages the allergy
     * list is kept in, so an allergy to "ampicilline" meets Totapen.
     * <ul>
     *   <li>Bactrim, Bactrim Forte, Septrin, Septrin Forte, Eusaprim (and the
     *       existing Septra) -&gt; sulfamethoxazole + trimethoprim;</li>
     *   <li>Fansidar -&gt; sulfadoxine + pyrimethamine;</li>
     *   <li>Totapen -&gt; ampicillin; Orbénine -&gt; cloxacillin;</li>
     *   <li>Ospen, Oracilline -&gt; phenoxymethylpenicillin (penicillin V);</li>
     *   <li>Augmentin -&gt; amoxicillin + clavulanic acid; Clamoxyl -&gt; amoxicillin;</li>
     *   <li>Extencilline -&gt; benzathine benzylpenicillin.</li>
     * </ul>
     */
    static final Map<Pattern, String> BRAND_GENERICS = Map.ofEntries(
        Map.entry(Pattern.compile("\\bbactrim\\b"), COTRIMOXAZOLE_INN),
        Map.entry(Pattern.compile("\\bseptra\\b"), COTRIMOXAZOLE_INN),
        Map.entry(Pattern.compile("\\bseptrin\\b"), COTRIMOXAZOLE_INN),
        Map.entry(Pattern.compile("\\beusaprim\\b"), COTRIMOXAZOLE_INN),
        Map.entry(Pattern.compile("\\bfansidar\\b"), "sulfadoxine pyrimethamine sulfadoxina pirimetamina"),
        Map.entry(Pattern.compile("\\btotapen\\b"), "ampicillin ampicilline ampicilina"),
        Map.entry(Pattern.compile("\\borbenine\\b"), "cloxacillin cloxacilline cloxacilina"),
        Map.entry(Pattern.compile("\\bospen\\b"), PENICILLIN_V_INN),
        Map.entry(Pattern.compile("\\boracilline\\b"), PENICILLIN_V_INN),
        Map.entry(Pattern.compile("\\baugmentin\\b"), "amoxicillin amoxicilline amoxicilina clavulanic acid"),
        Map.entry(Pattern.compile("\\bclamoxyl\\b"), "amoxicillin amoxicilline amoxicilina"),
        Map.entry(Pattern.compile("\\bextencilline\\b"),
            "benzathine benzylpenicillin benzathine benzylpenicilline penicilina benzatinica"),
        // QA D1462: only what a source in the repository holds. Efferalgan: the EFFERALGANSTIX 1000 mg
        // RCP the user supplied (reference-values-general-2026-10-30.md). Tylenol: the order-set form's
        // own example of a paracetamol synonym (order-set.service.ts). Dafalgan, Panadol and Paralgan
        // have no source here: a hospital names them on its catalogue item, or the card says it could
        // not check them (AdultParacetamolRule).
        Map.entry(Pattern.compile("\\befferalgan(?:stix)?\\b"), PARACETAMOL_INN),
        Map.entry(Pattern.compile("\\btylenol\\b"), PARACETAMOL_INN));

    private DrugClassAllergy() {
    }

    /**
     * The medication's name followed by the generic names of any brand it
     * carries ("bactrim forte" -&gt; "bactrim forte sulfamethoxazole
     * trimethoprim co-trimoxazole"); the name alone when it carries none.
     * Accepts raw or normalized text; returns normalized text.
     */
    public static String withGenericNames(String medication) {
        String med = normalize(medication);
        if (med.isEmpty()) {
            return med;
        }
        StringBuilder out = new StringBuilder(med);
        for (Map.Entry<Pattern, String> brand : BRAND_GENERICS.entrySet()) {
            if (brand.getKey().matcher(med).find()) {
                out.append(' ').append(brand.getValue());
            }
        }
        return out.toString();
    }

    /**
     * QA D1492: what each cited brand of {@link #BRAND_GENERICS} is, as whole ingredient lists,
     * any one of which a lot's generic must equal: the brand's own map holds loose words for the allergy check
     * ("penicillin v" reads "penicillin"), and a lot leaves the shelf on this. Spellings as {@code OrderedDrugIdentity} reads a
     * generic. Only what that map already holds, with no brand added.
     */
    private static final Map<String, List<Set<String>>> BRAND_DRUGS = brandDrugs();

    private static Map<String, List<Set<String>>> brandDrugs() {
        List<Set<String>> cotrimoxazole = List.of(Set.of("cotrimoxazol"), Set.of("co", "trimoxazol"), Set.of("sulfametoxazol", "trimetoprim"));
        List<Set<String>> paracetamol = List.of(Set.of("paracetamol"), Set.of("acetaminofen"));
        List<Set<String>> penicillinV = List.of(Set.of("fenoximetilpenicilin"), Set.of("penicilin", "v"));
        return Map.ofEntries(
            Map.entry("\\bbactrim\\b", cotrimoxazole),
            Map.entry("\\bseptra\\b", cotrimoxazole),
            Map.entry("\\bseptrin\\b", cotrimoxazole),
            Map.entry("\\beusaprim\\b", cotrimoxazole),
            Map.entry("\\bfansidar\\b", List.of(Set.of("sulfadoxin", "pirimetamin"))),
            Map.entry("\\btotapen\\b", List.of(Set.of("ampicilin"))),
            Map.entry("\\borbenine\\b", List.of(Set.of("cloxacilin"))),
            Map.entry("\\bospen\\b", penicillinV),
            Map.entry("\\boracilline\\b", penicillinV),
            Map.entry("\\baugmentin\\b", List.of(Set.of("amoxicilin", "clavulanic"), Set.of("amoxicilin", "clavulanat"))),
            Map.entry("\\bclamoxyl\\b", List.of(Set.of("amoxicilin"))),
            Map.entry("\\bextencilline\\b",
                List.of(Set.of("benzatin", "benzilpenicilin"), Set.of("penicilin", "benzatinic"))),
            Map.entry("\\befferalgan(?:stix)?\\b", paracetamol),
            Map.entry("\\btylenol\\b", paracetamol));
    }

    /** The ingredient lists a lot's generic may be for the cited brands this name carries; none when it carries none. */
    public static List<Set<String>> drugsOfCitedBrands(String medication) {
        String med = normalize(medication);
        return BRAND_DRUGS.entrySet().stream()
            .filter(brand -> Pattern.compile(brand.getKey()).matcher(med).find())
            .flatMap(brand -> brand.getValue().stream())
            .toList();
    }

    /** The brands with a known drug, by pattern: every cited brand, or a guard fails. */
    public static Set<String> brandsWithAKnownDrug() {
        return BRAND_DRUGS.keySet();
    }

    /** QA D1492: the cited brands, by pattern, for the guard that each has a known drug at the pharmacy. */
    public static java.util.Set<String> citedBrandPatterns() {
        return BRAND_GENERICS.keySet().stream().map(Pattern::pattern).collect(java.util.stream.Collectors.toSet());
    }

    /** Whether the name carries one of the cited brands ({@link #BRAND_GENERICS}). */
    public static boolean carriesBrand(String medication) {
        String med = normalize(medication);
        return !med.isEmpty() && BRAND_GENERICS.keySet().stream().anyMatch(p -> p.matcher(med).find());
    }

    /**
     * QA D1183: whether the text (typed name, already read with its generic
     * names) names a member of a drug class the allergy check knows, by its
     * INN stem: a penicillin, a sulfonamide or co-trimoxazole, a
     * cephalosporin, a carbapenem or an NSAID. Such a name is resolved: the
     * class rules can judge it. Paracetamol is resolved too: it is in none of
     * the classes, and is what a patient allergic to NSAIDs is given.
     */
    public static boolean namesClassMember(String medicationText) {
        String med = normalize(medicationText);
        return isPenicillin(med) || isSulfonamide(med, null) || isNsaid(med, null) || PARACETAMOL.matcher(med).find()
            || BetaLactamCrossReactivity.familyOfDrug(med) != BetaLactamCrossReactivity.Family.NONE;
    }

    /**
     * QA D1183: whether an allergy names a drug CLASS (or a member of one) the
     * check reasons about: penicillins, sulfonamides, cephalosporins,
     * carbapenems, beta-lactams, NSAIDs (aspirin included), or one of their
     * members by INN stem. The safety net fires for these allergies only: an
     * allergy to latex is checked by name.
     */
    public static boolean namesDrugClass(String allergen) {
        String a = normalize(allergen);
        if (a.isEmpty()) {
            return false;
        }
        return classOfAllergen(a) != DrugClass.NONE
            || BetaLactamCrossReactivity.familyOfAllergen(BetaLactamCrossReactivity.normalize(allergen))
                != BetaLactamCrossReactivity.Family.NONE;
    }

    /** The drug classes an allergy may name. */
    enum DrugClass { PENICILLIN, SULFONAMIDE, NSAID, NONE }

    /**
     * Whether an allergy (its display text) covers the ordered drug by class.
     *
     * @param allergen the allergy's text, as recorded
     * @param medication the ordered drug's name
     * @param atcCode the catalogue item's ATC code, or {@code null}
     */
    public static boolean covers(String allergen, String medication, String atcCode) {
        String a = normalize(allergen);
        String med = withGenericNames(medication);
        if (a.isEmpty()) {
            return false;
        }
        return switch (classOfAllergen(a)) {
            case PENICILLIN -> isPenicillin(med) || atcIn(PENICILLIN_ATC, atcCode);
            case SULFONAMIDE -> isSulfonamide(med, atcCode);
            case NSAID -> isNsaid(med, atcCode);
            case NONE -> false;
        };
    }

    static DrugClass classOfAllergen(String normalizedAllergen) {
        if (normalizedAllergen.contains(PENICIL_STEM)) {
            return DrugClass.PENICILLIN;
        }
        // An allergy to one sulfonamide antibacterial (sulfamethoxazole) or to
        // co-trimoxazole names the class too: co-trimoxazole contains it.
        if (SULFONAMIDE_CLASS.matcher(normalizedAllergen).find()
                || SULFONAMIDE_DRUG.matcher(normalizedAllergen).find()
                || COTRIMOXAZOLE.matcher(normalizedAllergen).find()) {
            return DrugClass.SULFONAMIDE;
        }
        // QA R117-D-08: an allergy to one NSAID or to aspirin names the class. Their labels say so: ibuprofen is
        // contraindicated after a hypersensitivity reaction to aspirin or another NSAID (SmPC 4.3).
        if (namesNsaidClass(normalizedAllergen) || isNsaid(normalizedAllergen, null)) {
            return DrugClass.NSAID;
        }
        return DrugClass.NONE;
    }

    private static boolean namesNsaidClass(String normalizedAllergen) {
        return NSAID_CLASS.matcher(normalizedAllergen).find()
            || (ANTI_INFLAMMATORY.matcher(normalizedAllergen).find() && !STEROID.matcher(normalizedAllergen).find());
    }

    static boolean isNsaid(String normalizedMedication, String atcCode) {
        return NSAID_DRUG.matcher(normalizedMedication).find() || atcIn(NSAID_ATC, atcCode);
    }

    static boolean isPenicillin(String normalizedMedication) {
        return normalizedMedication.contains("cillin") || normalizedMedication.contains("cilin")
            || normalizedMedication.contains(PENICIL_STEM);
    }

    static boolean isSulfonamide(String normalizedMedication, String atcCode) {
        if (SULFONAMIDE_DRUG.matcher(normalizedMedication).find()
                || COTRIMOXAZOLE.matcher(normalizedMedication).find()) {
            return true;
        }
        return atcIn(SULFONAMIDE_ATC, atcCode);
    }

    private static boolean atcIn(Pattern group, String atcCode) {
        return atcCode != null && group.matcher(atcCode.trim().toUpperCase(Locale.ROOT)).find();
    }

    /** Lower-case, accent-free form: "Sulfaméthoxazole" and "sulfamethoxazole" must meet. */
    public static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "")
            .toLowerCase(Locale.ROOT)
            .trim();
    }
}
