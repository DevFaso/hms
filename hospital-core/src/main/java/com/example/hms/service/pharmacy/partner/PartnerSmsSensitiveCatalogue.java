package com.example.hms.service.pharmacy.partner;

import java.text.Normalizer;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * K4-M3 rule (b): the one server-side list of medicines and diagnoses that never travel to a partner
 * pharmacy by SMS (docs/plan/k4-m3-partner-pharmacy-sms-policy-research.md, section 6.3).
 *
 * <p>A text message to a pharmacy is read on a shared shop phone and kept on the handset. The medicine it
 * names can reveal a diagnosis (an antiretroviral reveals HIV), so a prescription with any line in one of
 * these categories is refused the SMS route as a whole; the patient takes the printed ordonnance to a
 * pharmacy of their choice. Consent does not lift the block in v1.
 *
 * <p>Three independent triggers, any one of which is enough:
 * <ul>
 *   <li>the medicine's ATC code starts with one of {@link #ATC_PREFIXES} (WHOCC index);</li>
 *   <li>the patient has an active diagnosis whose ICD-10 code falls in {@link #ICD10_RANGES};</li>
 *   <li>the medicine's name contains one of {@link #SUBSTANCE_STEMS}: a backstop for a line typed as free
 *       text with no catalogue code, so an uncoded antiretroviral is not waved through;</li>
 * </ul>
 * plus the prescriber's own "sensitive" tick on the prescription, read by the caller.
 *
 * <p>Deliberately conservative: an over-block only means the paper ordonnance, an under-block discloses a
 * diagnosis. Whole classes are matched where the research notes a mixed class (J05AE, J05AX): a non-HIV
 * substance there is refused the SMS too, until a reviewed exclusion is added here with its test.
 *
 * <p>Pure data and matching, no Spring and no repository: {@link PartnerSmsPrivacyGate} feeds it.
 */
public final class PartnerSmsSensitiveCatalogue {

    /** Bumped whenever a list below changes; stored on every consent record with the check's result. */
    public static final String VERSION = "2026-12-05.1";

    /** Why an offer was refused; the label is generic on purpose (no category is named to staff or in audit). */
    public enum Trigger { NONE, ATC_CODE, DIAGNOSIS, SUBSTANCE_NAME, PRESCRIBER_FLAG }

    /** ATC prefixes, matched on the start of the code, case-insensitive. Section 6.3 of the research note. */
    static final List<String> ATC_PREFIXES = List.of(
        // HIV treatment and PrEP/PEP (J05AF also holds the HBV agents, sensitive anyway).
        "J05AE", "J05AF", "J05AG", "J05AJ", "J05AR", "J05AX",
        // Hepatitis C, and interferons used for hepatitis B/C.
        "J05AP", "L03AB",
        // Tuberculosis.
        "J04A",
        // Psychiatric.
        "N05A", "N05B", "N05C", "N06A", "N06B", "N06C",
        // Addiction treatment (alcohol, opioid dependence).
        "N07BB", "N07BC",
        // Opioids, and opium-alkaloid antitussives.
        "N02A", "R05DA",
        // Contraception and emergency contraception.
        "G03AA", "G03AB", "G03AC", "G03AD", "G02BA", "G02BB",
        // Abortion-related: mifepristone, misoprostol (both of its codes).
        "G03XB01", "G03XB51", "G02AD06", "A02BB01");

    /** An inclusive ICD-10 range on the three-character category, e.g. B20..B24. */
    record Icd10Range(String from, String to) {
        boolean contains(String category) {
            return category.compareTo(from) >= 0 && category.compareTo(to) <= 0;
        }
    }

    /** ICD-10 categories (three characters) that make every line of the patient's prescription sensitive. */
    static final List<Icd10Range> ICD10_RANGES = List.of(
        new Icd10Range("B20", "B24"),   // HIV disease
        new Icd10Range("Z21", "Z21"),   // asymptomatic HIV infection status
        new Icd10Range("B15", "B19"),   // viral hepatitis
        new Icd10Range("A15", "A19"),   // tuberculosis
        new Icd10Range("A50", "A64"),   // sexually transmitted infections
        new Icd10Range("N70", "N77"),   // female pelvic inflammatory diseases (STI-related)
        new Icd10Range("F00", "F99"),   // mental and behavioural disorders, incl. substance use F10-F19
        new Icd10Range("Z30", "Z30"),   // contraceptive management
        new Icd10Range("O03", "O08"));  // pregnancy with abortive outcome

    /** Full ICD-10 codes (category plus subcode) that are sensitive on their own. */
    static final Set<String> ICD10_CODES = Set.of(
        "Z20.6",  // contact with and exposure to HIV
        "Z33.2"); // encounter for elective termination of pregnancy

    /**
     * International non-proprietary name stems, accent- and case-insensitive, matched at a word start. Only the
     * substances of the categories above; a backstop for free-text lines, never the primary rule.
     */
    static final List<String> SUBSTANCE_STEMS = List.of(
        // HIV / HBV
        "tenofovir", "emtricitabin", "lamivudin", "zidovudin", "abacavir", "efavirenz", "nevirapin",
        "dolutegravir", "raltegravir", "bictegravir", "cabotegravir", "lopinavir", "atazanavir", "darunavir",
        "rilpivirin", "etravirin", "maraviroc", "lenacapavir", "entecavir", "adefovir", "telbivudin",
        // HCV
        "sofosbuvir", "daclatasvir", "velpatasvir", "ledipasvir", "glecaprevir",
        // TB
        "rifampicin", "rifampin", "isoniazid", "pyrazinamid", "ethambutol", "rifapentin", "bedaquilin",
        "delamanid", "pretomanid",
        // Psychiatric
        "haloperidol", "chlorpromazin", "olanzapin", "risperidon", "quetiapin", "aripiprazol", "clozapin",
        "fluphenazin", "lithium", "amitriptylin", "imipramin", "clomipramin", "fluoxetin", "sertralin",
        "paroxetin", "citalopram", "escitalopram", "venlafaxin", "mirtazapin", "diazepam", "lorazepam",
        "alprazolam", "bromazepam", "clonazepam", "methylphenidat",
        // Addiction treatment and opioids
        "methadon", "buprenorphin", "naltrexon", "disulfiram", "acamprosat", "morphin", "tramadol", "codein",
        "pethidin", "fentanyl", "oxycodon", "hydromorphon", "tapentadol",
        // Contraception, emergency contraception, abortion-related
        "levonorgestrel", "ulipristal", "medroxyprogesteron", "etonogestrel", "desogestrel", "norethisteron",
        "ethinylestradiol", "mifepriston", "misoprostol");

    private static final Pattern ATC_SHAPE = Pattern.compile("^[A-Z]\\d{2}[A-Z]{0,2}\\d{0,2}$");
    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");
    private static final Pattern NOT_WORD = Pattern.compile("[^a-z0-9]+");

    private PartnerSmsSensitiveCatalogue() {
    }

    /** The first trigger that fires for one prescription line, or {@link Trigger#NONE}. */
    public static Trigger check(boolean prescriberFlag, Collection<String> atcCodes, String medicationName,
                                Collection<String> activeIcd10Codes) {
        if (prescriberFlag) {
            return Trigger.PRESCRIBER_FLAG;
        }
        if (atcCodes != null && atcCodes.stream().anyMatch(PartnerSmsSensitiveCatalogue::isSensitiveAtc)) {
            return Trigger.ATC_CODE;
        }
        if (activeIcd10Codes != null
            && activeIcd10Codes.stream().anyMatch(PartnerSmsSensitiveCatalogue::isSensitiveIcd10)) {
            return Trigger.DIAGNOSIS;
        }
        if (namesSensitiveSubstance(medicationName)) {
            return Trigger.SUBSTANCE_NAME;
        }
        return Trigger.NONE;
    }

    /** Whether a value has the shape of an ATC code (so a local product code is not read as one). */
    public static boolean looksLikeAtc(String code) {
        return code != null && ATC_SHAPE.matcher(code.trim().toUpperCase(Locale.ROOT)).matches();
    }

    static boolean isSensitiveAtc(String atc) {
        if (atc == null || atc.isBlank()) {
            return false;
        }
        String code = atc.trim().toUpperCase(Locale.ROOT).replace(" ", "");
        return ATC_PREFIXES.stream().anyMatch(code::startsWith);
    }

    static boolean isSensitiveIcd10(String icd) {
        if (icd == null || icd.isBlank()) {
            return false;
        }
        String code = icd.trim().toUpperCase(Locale.ROOT);
        if (ICD10_CODES.stream().anyMatch(code::startsWith)) {
            return true;
        }
        if (code.length() < 3) {
            return false;
        }
        String category = code.substring(0, 3);
        return ICD10_RANGES.stream().anyMatch(r -> r.contains(category));
    }

    static boolean namesSensitiveSubstance(String medicationName) {
        if (medicationName == null || medicationName.isBlank()) {
            return false;
        }
        String folded = DIACRITICS.matcher(Normalizer.normalize(medicationName, Normalizer.Form.NFD))
            .replaceAll("").toLowerCase(Locale.ROOT);
        for (String word : NOT_WORD.split(folded)) {
            for (String stem : SUBSTANCE_STEMS) {
                if (word.startsWith(stem)) {
                    return true;
                }
            }
        }
        return false;
    }
}
