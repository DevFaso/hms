package com.example.hms.mapper;

import java.math.BigDecimal;
import java.math.MathContext;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * QA D1092: the conversions a laboratory can make between two units of a
 * result WITHOUT knowing the analyte.
 *
 * <p>A glucose entered as 510 mg/dL on a test whose ranges are configured in
 * g/L and mmol/L was released "not graded: units differ", so a value past the
 * critical limit (5.0 g/L = 500 mg/dL) paged nobody. mg/dL and g/L measure the
 * same thing (a mass per volume), so one is the other times a power of ten:
 * 510 mg/dL is 5.10 g/L, whatever the analyte. The same holds between molar
 * concentrations (mmol/L and µmol/L).
 *
 * <p>Nothing else is converted. Mass to molar (mg/dL to mmol/L) needs the
 * analyte's molar mass, and mEq/L needs its valence: neither is in the test
 * definition, and no clinical constant is invented here. A unit that is not a
 * mass or molar concentration ({@code 10^9/L}, {@code G/L}, {@code %},
 * {@code UI/L}) is never parsed, so it is never converted.
 *
 * <p>Case matters where it changes the meaning: {@code G/L} (giga per litre, a
 * cell count in French laboratories) is not {@code g/L} (grams per litre), so
 * only a lower-case {@code g} is a gram. Litres are accepted as {@code L} or
 * {@code l}.
 *
 * <p>QA D1394: {@link #gradingFactor} is what grading asks. It adds two things
 * and invents nothing: another spelling's case (MG/DL, MMOL/L; {@code G/L} on its
 * own stays giga), and mEq/L as mmol/L for a monovalent ion (potassium, sodium,
 * chloride, bicarbonate), which the test definition's name or code identifies. A
 * divalent ion (calcium, magnesium: 2 mEq = 1 mmol) is never converted, and no
 * other analyte is either: its value stays ungraded and flagged.
 *
 * <p>QA D6100 (r94): a fasting glucose configured in g/L received a value in
 * mmol/L and was shown « Non évalué : unités différentes », so a dangerous
 * glycaemia was never flagged. Mass to molar is now converted for the analytes
 * of {@link Analyte} - one table, each molar mass with its source - which the
 * test definition's name or code identifies the same way it identifies a
 * monovalent ion. Two further families convert by an exact power of ten
 * whatever the analyte: cell counts ({@code G/L} = {@code 10^9/L},
 * {@code T/L} = {@code 10^12/L}, {@code /mm3} = {@code 10^6/L}) and
 * international units of activity ({@code UI/L} = {@code U/L} = {@code IU/L},
 * {@code mUI/mL} = {@code UI/L}). Nothing crosses families: {@code G/L} is
 * still never grams.
 */
public final class LabUnitConversion {

    /**
     * What a unit measures. MASS and MOLAR convert into each other only for an
     * {@link Analyte} with a molar mass; COUNT (cells per volume) and ACTIVITY
     * (international units per volume) only within themselves.
     */
    enum Dimension { MASS, MOLAR, COUNT, ACTIVITY }

    /**
     * QA D6100: the analytes whose results convert between a mass and a molar
     * concentration, and the monovalent ions whose mEq/L is their mmol/L. The
     * ONE table of analyte constants used by grading; the portal's result chart
     * mirrors it (hospital-portal lab/shared/lab-unit-conversion.ts).
     *
     * <p>Molar masses (g/mol) from the formula and the IUPAC/CIAAW standard
     * atomic weights, as listed by PubChem; each gives the conversion factor
     * of the SI-unit tables (AMA Manual of Style, "SI conversion calculator";
     * Young DS, Ann Intern Med 1987;106:114-129), which the tests pin:
     * <ul>
     *   <li>GLUCOSE, C6H12O6, 180.16 g/mol (PubChem CID 5793): 1 mmol/L = 18.016
     *       mg/dL = 0.18016 g/L (1 g/L = 5.551 mmol/L). The same constant as the
     *       portal's GLUCOSE_MG_DL_PER_MMOL_L used by the vitals forms.</li>
     *   <li>CREATININE, C4H7N3O, 113.12 g/mol (PubChem CID 588): 1 mg/dL = 88.40
     *       µmol/L (the 88.4 of KDIGO 2012), 1 mg/L = 8.840 µmol/L.</li>
     *   <li>UREA, CH4N2O, 60.06 g/mol (PubChem CID 1176): 1 g/L = 16.65 mmol/L,
     *       1 mmol/L = 6.006 mg/dL. Urea itself, never blood urea NITROGEN
     *       (BUN, 28.01 g/mol of N per urea): a test named for its nitrogen is not
     *       identified, so it stays ungraded rather than mis-converted.</li>
     *   <li>MONOVALENT_ION (K+, Na+, Cl-, HCO3-): no molar mass; 1 mEq = 1 mmol
     *       (valence 1, QA D1394).</li>
     * </ul>
     * Haemoglobin needs no entry: g/dL and g/L are both masses (a power of ten).
     */
    public enum Analyte {
        GLUCOSE(new BigDecimal("180.16")),
        CREATININE(new BigDecimal("113.12")),
        UREA(new BigDecimal("60.06")),
        MONOVALENT_ION(null);

        private final BigDecimal molarMassGramsPerMole;

        Analyte(BigDecimal molarMassGramsPerMole) {
            this.molarMassGramsPerMole = molarMassGramsPerMole;
        }

        /** Grams per mole, or null when the analyte is converted by valence only. */
        public BigDecimal molarMass() {
            return molarMassGramsPerMole;
        }
    }

    /** A parsed unit: its dimension and its power of ten against g/L or mol/L. */
    record Unit(Dimension dimension, int exponent) {}

    /** {@code <prefix><g|mol>/<prefix>L}, nothing else. */
    private static final Pattern CONCENTRATION =
        Pattern.compile("^([munpµμ]?)(g|mol)\\s*/\\s*([dcmµμ]?)[lL]$");

    private static final Map<String, Integer> NUMERATOR_PREFIX = Map.of(
        "", 0, "m", -3, "µ", -6, "μ", -6, "u", -6, "n", -9, "p", -12);

    private static final Map<String, Integer> VOLUME_PREFIX = Map.of(
        "", 0, "d", -1, "c", -2, "m", -3, "µ", -6, "μ", -6);

    /** The one spelling whose case carries meaning: a cell count, not grams. */
    private static final Pattern GIGA_PER_LITRE = Pattern.compile("^G\\s*/\\s*[lL]$");

    private static final Pattern MILLI_EQUIVALENT = Pattern.compile("^meq\\s*/\\s*l$");

    /** Cells per litre written as a power of ten: 10^9/L, x10^9/L, 10*9/L, 10E9/L, 10^3/µL. */
    private static final Pattern COUNT_POWER =
        Pattern.compile("^(?:[x×]\\s*)?10\\s*[\\^*eE]\\s*(\\d{1,2})\\s*/\\s*([µμum]?)[lL]$");

    /** Cells per litre written with an SI prefix: G/L (giga), T/L (tera). Upper case only. */
    private static final Pattern COUNT_PREFIX = Pattern.compile("^([GT])\\s*/\\s*[lL]$");

    /** Cells per cubic millimetre (= per microlitre): /mm3, /mm³, /µL. */
    private static final Pattern COUNT_PER_MICROLITRE = Pattern.compile("^/\\s*(?:mm3|mm³|[µμu][lL])$");

    /** International units of activity: UI/L, U/L, IU/L, mUI/mL, µUI/mL. */
    private static final Pattern ACTIVITY =
        Pattern.compile("^([mµμu]?)(?:UI|IU|U)\\s*/\\s*([dcmµμ]?)L$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Map<String, Integer> COUNT_VOLUME_PREFIX = Map.of(
        "", 0, "m", -3, "µ", -6, "μ", -6, "u", -6);

    /** The unit of a monovalent ion's mEq/L: 1 mEq is 1 mmol. */
    private static final Unit MILLIMOLAR = new Unit(Dimension.MOLAR, -3);

    /** Words of a test's name (EN, FR, ES, accents folded) that name a monovalent ion. */
    private static final Set<String> MONOVALENT_NAME_WORDS = Set.of(
        "POTASSIUM", "POTASIO", "KALIEMIE", "KALEMIE", "KALEMIA", "KALIEMIA",
        "SODIUM", "SODIO", "NATREMIE", "NATREMIA",
        "CHLORIDE", "CHLORE", "CHLORURE", "CHLORURES", "CHLOREMIE", "CLORO", "CLORURO", "CLOREMIA",
        "BICARBONATE", "BICARBONATES", "BICARBONATO", "BICARBONATOS", "HCO3");

    /** Words that rule a test out: a divalent ion, whatever else its name says. */
    private static final Set<String> DIVALENT_NAME_WORDS = Set.of(
        "CALCIUM", "CALCIO", "CALCEMIE", "CALCEMIA", "MAGNESIUM", "MAGNESIO", "MAGNESEMIE", "MAGNESEMIA");

    /** A whole test code (or short name), sign aside. Whole only: "VIT-K" and "CL-CREAT" are not ions. */
    private static final Set<String> MONOVALENT_CODES = Set.of("K", "NA", "CL", "HCO3");

    /** QA D6100: words (EN, FR, ES, accents folded) and whole codes naming each molar-mass analyte. */
    private static final Map<Analyte, Set<String>> ANALYTE_NAME_WORDS = Map.of(
        Analyte.GLUCOSE, Set.of("GLUCOSE", "GLUCOSA", "GLYCEMIE", "GLYCEMIA", "GLYCAEMIA", "GLICEMIA", "GLUCEMIA"),
        Analyte.CREATININE, Set.of("CREATININE", "CREATININA", "CREATININEMIE", "CREATINEMIE", "CREATININEMIA"),
        Analyte.UREA, Set.of("UREE", "UREA", "UREMIE", "UREMIA"));

    private static final Map<Analyte, Set<String>> ANALYTE_CODES = Map.of(
        Analyte.GLUCOSE, Set.of("GLU", "GLUC", "GLC", "GLUCOSE"),
        Analyte.CREATININE, Set.of("CREA", "CREAT", "CRE", "CREATININE"),
        Analyte.UREA, Set.of("UREE", "UREA", "URE"));

    /**
     * Words that rule a name out: another quantity that merely mentions the
     * analyte - glycated haemoglobin (a %), an enzyme, a clearance or ratio,
     * urea's nitrogen (BUN). Such a test is never converted between mass and
     * molar, so its values stay ungraded instead of being mis-converted.
     */
    private static final Set<String> NOT_THE_ANALYTE_WORDS = Set.of(
        "HBA1C", "A1C", "GLYQUEE", "GLYCATED", "GLICADA", "GLICOSILADA", "GLYCOSYLATED",
        "HEMOGLOBINE", "HEMOGLOBIN", "HEMOGLOBINA", "FRUCTOSAMINE", "FRUCTOSAMINA",
        "PHOSPHATE", "FOSFATO", "DESHYDROGENASE", "DEHYDROGENASE", "DESHIDROGENASA", "G6PD",
        "KINASE", "KINASA", "CLAIRANCE", "CLEARANCE", "ACLARAMIENTO", "DFG", "GFR", "TFG",
        "RATIO", "RAPPORT", "INDICE", "INDEX", "ALBUMINE", "ALBUMIN", "ALBUMINA", "MICROALBUMINE",
        "PROTEINE", "PROTEIN", "PROTEINA", "PROTEINES", "PROTEINS",
        "AZOTE", "NITROGEN", "NITROGENO", "BUN", "UREIQUE", "UREASE", "UREASA");

    private static final Pattern NOT_A_WORD = Pattern.compile("[^A-Z0-9]+");
    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}");

    private LabUnitConversion() {
    }

    /** The unit as a concentration, or empty when it is not one this class understands. */
    static Optional<Unit> parse(String unit) {
        if (unit == null || unit.isBlank()) {
            return Optional.empty();
        }
        Matcher m = CONCENTRATION.matcher(unit.trim());
        if (!m.matches()) {
            return Optional.empty();
        }
        Dimension dimension = "g".equals(m.group(2)) ? Dimension.MASS : Dimension.MOLAR;
        int exponent = NUMERATOR_PREFIX.get(m.group(1)) - VOLUME_PREFIX.get(m.group(3));
        return Optional.of(new Unit(dimension, exponent));
    }

    /**
     * The factor that turns a value in {@code from} into the same quantity in
     * {@code to} (a power of ten), or empty when the two cannot be converted
     * without knowing the analyte. Two spellings of one unit give
     * {@code BigDecimal.ONE}.
     */
    public static Optional<BigDecimal> factor(String from, String to) {
        Optional<Unit> source = parse(from);
        Optional<Unit> target = parse(to);
        if (source.isEmpty() || target.isEmpty() || source.get().dimension() != target.get().dimension()) {
            return Optional.empty();
        }
        return Optional.of(BigDecimal.ONE.scaleByPowerOfTen(source.get().exponent() - target.get().exponent()));
    }

    /**
     * QA D1394: the factor grading uses from a range's unit to a result's. Exactly
     * {@link #factor} when that answers; else the same power of ten read without
     * regard to case, and mEq/L as mmol/L when {@code monovalentIon}.
     */
    static Optional<BigDecimal> gradingFactor(String from, String to, boolean monovalentIon) {
        return gradingFactor(from, to, monovalentIon ? Analyte.MONOVALENT_ION : null);
    }

    /**
     * QA D6100: the factor grading uses from a range's unit to a result's,
     * knowing the analyte (null when the test is none of {@link Analyte}). A
     * power of ten within one dimension, mEq/L as mmol/L for a monovalent ion,
     * and mass to molar (or back) through the analyte's molar mass.
     */
    public static Optional<BigDecimal> gradingFactor(String from, String to, Analyte analyte) {
        Optional<BigDecimal> exact = factor(from, to);
        if (exact.isPresent()) {
            return exact;
        }
        boolean monovalentIon = analyte == Analyte.MONOVALENT_ION;
        Optional<Unit> source = parseForGrading(from, monovalentIon);
        Optional<Unit> target = parseForGrading(to, monovalentIon);
        if (source.isEmpty() || target.isEmpty()) {
            return Optional.empty();
        }
        BigDecimal power = BigDecimal.ONE.scaleByPowerOfTen(source.get().exponent() - target.get().exponent());
        Dimension sourceDimension = source.get().dimension();
        Dimension targetDimension = target.get().dimension();
        if (sourceDimension == targetDimension) {
            return Optional.of(power);
        }
        BigDecimal molarMass = analyte != null ? analyte.molarMass() : null;
        if (molarMass == null) {
            return Optional.empty();
        }
        // g/L divided by g/mol is mol/L; mol/L times g/mol is g/L.
        if (sourceDimension == Dimension.MASS && targetDimension == Dimension.MOLAR) {
            return Optional.of(power.divide(molarMass, MathContext.DECIMAL64));
        }
        if (sourceDimension == Dimension.MOLAR && targetDimension == Dimension.MASS) {
            return Optional.of(power.multiply(molarMass, MathContext.DECIMAL64));
        }
        return Optional.empty();
    }

    /** Whether grading can express a value in {@code from} as {@code to} for this analyte. */
    public static boolean gradingConvertible(String from, String to, Analyte analyte) {
        return gradingFactor(from, to, analyte).isPresent();
    }

    /**
     * QA D6100: the analyte a test measures, from its definition's name or code:
     * a monovalent ion (QA D1394), one of the molar-mass analytes, or null. A
     * name that names two analytes, or that names another quantity of one
     * (HbA1c, a clearance, a ratio, urea nitrogen), is none.
     */
    public static Analyte analyteOf(String testName, String testCode) {
        if (isMonovalentIon(testName, testCode)) {
            return Analyte.MONOVALENT_ION;
        }
        java.util.List<String> words = wordsOf(testName, testCode);
        if (words.stream().anyMatch(NOT_THE_ANALYTE_WORDS::contains)) {
            return null;
        }
        String code = testCode == null || testCode.isBlank() ? "" : fold(testCode);
        java.util.List<Analyte> named = Arrays.stream(Analyte.values())
            .filter(analyte -> analyte.molarMass() != null)
            .filter(analyte -> ANALYTE_CODES.get(analyte).contains(code)
                || words.stream().anyMatch(ANALYTE_NAME_WORDS.get(analyte)::contains))
            .toList();
        // A name that names two analytes (urea / creatinine) is neither.
        return named.size() == 1 ? named.get(0) : null;
    }

    /** The folded words of a test's name and code, together. */
    private static java.util.List<String> wordsOf(String testName, String testCode) {
        java.util.List<String> words = new java.util.ArrayList<>();
        for (String text : new String[] {testName, testCode}) {
            if (text != null && !text.isBlank()) {
                words.addAll(Arrays.asList(NOT_A_WORD.split(fold(text))));
            }
        }
        return words;
    }

    private static Optional<Unit> parseForGrading(String unit, boolean monovalentIon) {
        if (unit == null || unit.isBlank()) {
            return Optional.empty();
        }
        Optional<Unit> count = parseCount(unit.trim());
        if (count.isPresent()) {
            return count;
        }
        Optional<Unit> activity = parseActivity(unit.trim());
        if (activity.isPresent()) {
            return activity;
        }
        if (GIGA_PER_LITRE.matcher(unit.trim()).matches()) {
            return Optional.empty();
        }
        String folded = unit.trim().toLowerCase(Locale.ROOT);
        if (MILLI_EQUIVALENT.matcher(folded).matches()) {
            return monovalentIon ? Optional.of(MILLIMOLAR) : Optional.empty();
        }
        return parse(folded);
    }

    /** QA D6100: a cell count per volume, as a power of ten per litre; case kept (G is giga). */
    static Optional<Unit> parseCount(String unit) {
        Matcher power = COUNT_POWER.matcher(unit);
        if (power.matches()) {
            int exponent = Integer.parseInt(power.group(1)) - COUNT_VOLUME_PREFIX.get(power.group(2));
            return Optional.of(new Unit(Dimension.COUNT, exponent));
        }
        Matcher prefix = COUNT_PREFIX.matcher(unit);
        if (prefix.matches()) {
            return Optional.of(new Unit(Dimension.COUNT, "G".equals(prefix.group(1)) ? 9 : 12));
        }
        if (COUNT_PER_MICROLITRE.matcher(unit).matches()) {
            return Optional.of(new Unit(Dimension.COUNT, 6));
        }
        return Optional.empty();
    }

    /** QA D6100: international units of activity per volume; UI, IU and U are one unit. */
    static Optional<Unit> parseActivity(String unit) {
        Matcher m = ACTIVITY.matcher(unit);
        if (!m.matches()) {
            return Optional.empty();
        }
        String numerator = m.group(1).toLowerCase(Locale.ROOT);
        String volume = m.group(2).toLowerCase(Locale.ROOT);
        Integer top = NUMERATOR_PREFIX.get(numerator);
        Integer bottom = VOLUME_PREFIX.get(volume);
        if (top == null || bottom == null) {
            return Optional.empty();
        }
        return Optional.of(new Unit(Dimension.ACTIVITY, top - bottom));
    }

    /**
     * Whether a test measures a monovalent ion, from its definition's code or name.
     * A name that also names a divalent ion is not one; an unknown test is not one.
     */
    static boolean isMonovalentIon(String testName, String testCode) {
        if (isIonCode(testCode) || isIonCode(testName)) {
            return true;
        }
        if (testName == null || testName.isBlank()) {
            return false;
        }
        String[] words = NOT_A_WORD.split(fold(testName));
        return Arrays.stream(words).noneMatch(DIVALENT_NAME_WORDS::contains)
            && Arrays.stream(words).anyMatch(MONOVALENT_NAME_WORDS::contains);
    }

    private static boolean isIonCode(String code) {
        if (code == null || code.isBlank()) {
            return false;
        }
        String folded = fold(code);
        // "K+" and "Na+" are the ion; the sign is notation.
        return MONOVALENT_CODES.contains(folded.endsWith("+") || folded.endsWith("-")
            ? folded.substring(0, folded.length() - 1) : folded);
    }

    private static String fold(String text) {
        return COMBINING_MARKS.matcher(Normalizer.normalize(text.trim(), Normalizer.Form.NFD))
            .replaceAll("").toUpperCase(Locale.ROOT);
    }

    /** Whether a value in {@code from} can be expressed in {@code to}. */
    public static boolean convertible(String from, String to) {
        return factor(from, to).isPresent();
    }

    /** Four significant digits: a limit restated through a molar mass (0.70 g/L is 3.885 mmol/L). */
    private static final MathContext MOLAR_MASS_PRECISION = new MathContext(4);

    /**
     * {@code value} multiplied by {@code factor}, exactly, then back to a
     * double: 0.99 g/L is 99 mg/dL, not 98.99999999999999. QA D6100: a factor
     * that went through a molar mass is not exact, so the restated limit keeps
     * four significant digits (at most 0.05 % off, far inside any assay's
     * imprecision) instead of sixteen meaningless ones.
     */
    static Double scale(Double value, BigDecimal factor) {
        if (value == null) {
            return null;
        }
        BigDecimal scaled = new BigDecimal(Double.toString(value)).multiply(factor, MathContext.DECIMAL64);
        if (!isPowerOfTen(factor)) {
            scaled = scaled.round(MOLAR_MASS_PRECISION);
        }
        return scaled.stripTrailingZeros().doubleValue();
    }

    private static boolean isPowerOfTen(BigDecimal factor) {
        return factor.signum() > 0 && factor.stripTrailingZeros().unscaledValue().equals(java.math.BigInteger.ONE);
    }
}
