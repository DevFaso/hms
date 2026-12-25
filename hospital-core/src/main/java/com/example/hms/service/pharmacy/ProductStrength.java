package com.example.hms.service.pharmacy;

import com.example.hms.model.medication.MedicationCatalogItem;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * QA D3940 (r77): the strength of a medicine, read the same way from a catalogue item ({@code strength} +
 * {@code strengthUnit}, else the strength written in its name) and from the free text of an order
 * ("Amoxicilline 500 mg"). A 250 mg lot was dispensed against a 500 mg order because the dispense check compared
 * the molecule and never the strength.
 *
 * <p>Two strengths are compared on every amount and their unit, the unit including what a concentration is per
 * ("250 mg/5 ml" is not "250 mg", « 500/15 mg » is not « 500/30 mg »). Grams and micrograms are read in milligrams,
 * so "1 g" is "1000 mg".
 *
 * <p>Review of #1336 (three rounds of parse holes), the class rule: a text is normalised first (NFKC, every Unicode
 * space to a plain space), and it states NO strength only when it holds no digit at all. A text with a digit is
 * either read in full as one strength, every number in it taken in (a number glued to letters, « P77 », « B12 », is
 * part of a name), or it is UNREADABLE, and an unreadable strength never matches anything (fail closed). A number
 * that reads two ways (« 1.000 mg »: one milligram, or a thousand) is unreadable too. Pure functions.
 */
public final class ProductStrength {

    /**
     * How two strengths relate. UNKNOWN when either side states no strength at all; UNREADABLE when either side
     * states one (a number and a unit) that is not fully understood, which never counts as the same (fail closed).
     */
    public enum Relation { SAME, DIFFERENT, UNKNOWN, UNREADABLE }

    /** Review of #1336: what a text says about strength: nothing, a strength read in full, or one not understood. */
    enum Kind { NONE, READ, UNREADABLE }

    /** A text's strength: {@code value} is set only when {@code kind} is READ. */
    record Reading(Kind kind, Value value) {
        static final Reading NONE = new Reading(Kind.NONE, null);
        static final Reading UNREADABLE = new Reading(Kind.UNREADABLE, null);

        static Reading of(Value value) {
            return new Reading(Kind.READ, value);
        }
    }

    /** Case-insensitive, Unicode-aware classes ({@code \\s}, {@code \\w}, {@code \\d}) in every strength pattern. */
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;
    /** Every space a text may carry (no-break, narrow no-break, figure, tab, line breaks): read as one plain space. */
    private static final Pattern SPACES = Pattern.compile("[\\p{Z}\\s\\u00A0\\u2007\\u202F]+", FLAGS);
    /** Characters with no width, which split a number from its unit without showing. */
    private static final Pattern NO_WIDTH = Pattern.compile("[\\u200B-\\u200D\\u2060\\uFEFF]");
    /** A number as written, bounded so no input makes the match backtrack ("500", "62,5"). */
    private static final String NUMBER = "\\d{1,7}+(?:[.,]\\d{1,6}+)?+";
    /** The micro sign and the Greek mu (NFKC turns the first into the second). */
    private static final String MICRO = "[\\u00B5\\u03BC]g";
    /** The units an amount of active ingredient is written in. */
    private static final String UNIT = "(mg|g|mcg|" + MICRO + "|ug|ui|iu|meq|mmol|%)(?!\\p{L})";
    /** A run of digits (with its decimal part), to check every number of a text is taken in. */
    private static final Pattern DIGITS = Pattern.compile(NUMBER, FLAGS);
    /** A number read two ways: « 1.000 » or « 2,500 », a thousands separator or three decimals. */
    private static final Pattern AMBIGUOUS = Pattern.compile("[1-9]\\d{0,2}+[.,]\\d{3}+", FLAGS);
    /** The amount and its unit, every amount of a combination written before the unit ("250/125 mg"). */
    private static final Pattern AMOUNT = Pattern.compile(
        "(?<![\\w.,])(" + NUMBER + "(?:\\s{0,3}+/\\s{0,3}+" + NUMBER + "){0,4}+)\\s{0,3}+" + UNIT,
        FLAGS);
    /** A further amount of a combination written with its own unit, right after ("500 mg/30 mg", "+ 125 mg"). */
    private static final Pattern FURTHER = Pattern.compile(
        "\\G\\s{0,3}+[/+]\\s{0,3}+(" + NUMBER + ")\\s{0,3}+" + UNIT,
        FLAGS);
    /** The most amounts a combination is read with (a fixed-dose combination has two to four). */
    private static final int MAX_COMPONENTS = 5;
    /** What a concentration is per, read right after the amount ("/5 ml", "/ml"). */
    private static final Pattern PER = Pattern.compile(
        "\\G\\s{0,3}+/\\s{0,3}+(" + NUMBER + ")?+\\s{0,3}+(ml|l|g|dose|h)(?!\\p{L})",
        FLAGS);

    private static final BigDecimal ONE_THOUSANDTH = new BigDecimal("0.001");

    /** Milligrams in one unit of each mass unit a strength may be written in. */
    private static final java.util.Map<String, BigDecimal> MILLIGRAMS = java.util.Map.of(
        "g", BigDecimal.valueOf(1000),
        "mcg", ONE_THOUSANDTH,
        "ug", ONE_THOUSANDTH,
        "\u00b5g", ONE_THOUSANDTH,
        "\u03bcg", ONE_THOUSANDTH);

    /**
     * A read strength: every amount in the base unit (one for a single drug, one per ingredient of a combination,
     * in the order written), the unit, and for a concentration what it is per ({@code per} null for « 10 mg/ml »,
     * 5 for « 250 mg/5 ml »; {@code perUnit} null for an amount).
     */
    record Value(java.util.List<BigDecimal> amounts, String unit, BigDecimal per, String perUnit) {

        /**
         * Review of #1336: EVERY amount is compared. « 500/15 mg » is not « 500/30 mg », and a combination is
         * not its first ingredient alone.
         */
        boolean sameAs(Value other) {
            if (!unit.equals(other.unit) || amounts.size() != other.amounts.size()
                    || !java.util.Objects.equals(perUnit, other.perUnit)) {
                return false;
            }
            for (int i = 0; i < amounts.size(); i++) {
                if (amounts.get(i).compareTo(other.amounts.get(i)) != 0) {
                    return false;
                }
            }
            return per == null ? other.per == null : other.per != null && per.compareTo(other.per) == 0;
        }

        /** The strength as people write it in {@code locale}, "500 mg", "0,5 mg", "500/125 mg", "250 mg/5 ml". */
        String label(Locale locale) {
            String text = amounts.stream()
                .map(a -> com.example.hms.utility.DisplayNumbers.quantity(a, locale))
                .collect(java.util.stream.Collectors.joining("/")) + " " + unit;
            if (perUnit == null) {
                return text;
            }
            return text + "/" + (per == null ? "" : com.example.hms.utility.DisplayNumbers.quantity(per, locale) + " ")
                + perUnit;
        }
    }

    private ProductStrength() {
    }

    /** The relation between the strengths of two catalogue items. */
    public static Relation compare(MedicationCatalogItem a, MedicationCatalogItem b) {
        return compare(readItem(a), readItem(b));
    }

    /** The relation between the strength an order's text states and a catalogue item's. */
    public static Relation compare(String orderText, MedicationCatalogItem item) {
        // Review of #1819: an order's text is read less its named pack, as everywhere else: « Paracétamol enfant
        // 250 mg boîte de 16 », written without an item, matched no lot of 250 mg.
        return compare(read(withoutItsPack(orderText)), readItem(item));
    }

    private static Relation compare(Reading a, Reading b) {
        if (a.kind() == Kind.UNREADABLE || b.kind() == Kind.UNREADABLE) {
            return Relation.UNREADABLE;
        }
        if (a.kind() == Kind.NONE || b.kind() == Kind.NONE) {
            return Relation.UNKNOWN;
        }
        return a.value().sameAs(b.value()) ? Relation.SAME : Relation.DIFFERENT;
    }

    /** Whether a text states a strength read in full (a name that already says it needs no strength added). */
    public static boolean readsAStrength(String text) {
        return read(text).kind() == Kind.READ;
    }

    /** Whether a text states a strength at all (one read in full, or one not understood). */
    public static boolean statesStrength(String text) {
        return read(text).kind() != Kind.NONE;
    }

    /** The item's strength as the reader writes it ("500 mg"), or empty when it states none it can be read as. */
    public static Optional<String> labelOf(MedicationCatalogItem item) {
        return labelOf(item, com.example.hms.utility.DisplayNumbers.requestLocale());
    }

    /** The item's strength as a reader of {@code locale} writes it, or empty when none is read in full. */
    public static Optional<String> labelOf(MedicationCatalogItem item, Locale locale) {
        return Optional.ofNullable(readItem(item).value()).map(v -> v.label(locale));
    }

    /**
     * The strength of a catalogue item: its strength fields, else the strength written in its names. A strength
     * field that states a strength not understood is unreadable; the names do not stand in for it.
     */
    static Reading readItem(MedicationCatalogItem item) {
        return readItemAndItsSource(item).reading();
    }

    /**
     * An item's strength with where it was read: {@code name} is the name that states it, null when its strength
     * fields do (or when the item states none).
     */
    private record ItemReading(Reading reading, String name) {
    }

    private static ItemReading readItemAndItsSource(MedicationCatalogItem item) {
        if (item == null) {
            return new ItemReading(Reading.NONE, null);
        }
        String strength = item.getStrength();
        if (strength != null && !strength.isBlank()) {
            String unit = item.getStrengthUnit() == null ? "" : item.getStrengthUnit().trim();
            Reading stated = read(strength.trim() + " " + unit);
            if (stated.kind() != Kind.NONE) {
                return new ItemReading(stated, null);
            }
        }
        // Review of #1805: a name of the item is read as an order's name is, less its named pack and with a whole
        // thousand joined. « Paracétamol 1 g B/16 » read as it stands was not understood, so a linked order for
        // « Paracétamol 500 mg » contradicted nothing and passed the check before the hand-over.
        Reading named = read(withoutItsPack(item.getNameFr()));
        return named.kind() != Kind.NONE ? new ItemReading(named, item.getNameFr())
            : new ItemReading(read(withoutItsPack(item.getBrandName())), item.getBrandName());
    }

    /**
     * QA R117-D-16: the milligrams in one millilitre of a liquid, for a dose written in mL: « 120 mg/5 ml » is 24,
     * « 24 mg/ml » is 24, « 1 g/100 ml » is 10. From the catalogue item (its strength fields, else its names), else
     * from the name the order was written with.
     *
     * <p>Fail closed, as every reading here: empty when neither states a concentration of one ingredient in a mass
     * unit per volume, when a strength stated by either is not understood, and when the order's name states a
     * concentration its item does not have: the order was written for another product, and nothing says which. The
     * size of the pack (« (100 mL) ») is no strength.
     *
     * <p>QA R117-RT-G-3: an item that states the plain amount of one ingredient (a 500 mg tablet, a 1 g vial) holds
     * no concentration to contradict. A volume of « Paracétamol 120 mg/5 mL sirop » is then a volume of the liquid
     * the name describes, read at the name's own concentration: left unread, 50 mL (1200 mg) passed every limit.
     * With a name that states no concentration, such an item still gives none.
     *
     * <p>Review of #1819: not when the item is itself a liquid recorded with a plain amount (a syrup whose
     * strength field says « 250 mg »). Nothing says what that amount is per: « Amoxicilline 125 mg/5 ml » on it
     * may be a bottle of 250 mg/5 ml, and 10 ml read at the name's concentration is half the dose. It stays
     * unread, as it was, and the order is told its dose could not be checked.
     */
    public static Optional<BigDecimal> milligramsPerMillilitre(MedicationCatalogItem item, String orderName) {
        Reading named = read(withoutItsPack(orderName));
        // Review of R117-D-16: a name that states a strength is read, or nothing is. It never falls back to the
        // item: « 250 mg/5 mL » not understood and counted as the item's 120 mg/5 mL halves the dose.
        if (named.kind() == Kind.UNREADABLE) {
            return Optional.empty();
        }
        Reading ofItem = readItem(item);
        if (ofItem.kind() == Kind.NONE) {
            return perMillilitre(named);
        }
        if (ofItem.kind() == Kind.UNREADABLE) {
            return Optional.empty();
        }
        Optional<BigDecimal> stated = perMillilitre(ofItem);
        if (named.kind() == Kind.NONE) {
            return stated;
        }
        if (ofItem.value().perUnit() == null && ofItem.value().amounts().size() == 1 && !aLiquid(item)) {
            return perMillilitre(named);
        }
        // Both state a strength: the same one, or the same concentration written another way (24 mg/ml, or
        // 33,3 mg/ml for 100 mg/3 ml). Review: the comparison is the one the strength alert makes, so an order the
        // alert lets through is never one whose dose is then left unread, nor the reverse.
        return agreementOf(named.value(), ofItem.value(), false) == Agreement.SAME ? stated : Optional.empty();
    }

    /**
     * Two strengths that contradict each other, each as a reader of the request's language writes it: the one the
     * order's name states and the one of its catalogue item. {@code namedPlain} and {@code ofItemPlain} are the
     * same two strengths written for no particular reader: they say which pair a reader was shown, whatever the
     * language it was shown in.
     */
    public record Disagreement(String named, String ofItem, String namedPlain, String ofItemPlain) {

        /** A pair with no other writing than the one given. */
        public Disagreement(String named, String ofItem) {
            this(named, ofItem, named, ofItem);
        }
    }

    /**
     * The milligrams in one unit of the product an order's name states: « Paracétamol 500 mg » is 500, « 1 g »
     * is 1000. Fail closed: empty when the name states no strength, one that is not understood, more than one
     * ingredient, a concentration, or a unit that is not a mass.
     */
    public static Optional<BigDecimal> milligramsInName(String orderName) {
        Reading named = read(withoutItsPack(orderName));
        Value value = named.value();
        if (named.kind() != Kind.READ || value == null || value.amounts().size() != 1 || !"mg".equals(value.unit())
                || value.perUnit() != null || value.amounts().get(0).signum() <= 0) {
            return Optional.empty();
        }
        return Optional.of(value.amounts().get(0));
    }

    /** {@link #disagreement(String, MedicationCatalogItem, Locale)} for a reader of the request's language. */
    public static Optional<Disagreement> disagreement(String orderName, MedicationCatalogItem item) {
        return disagreement(orderName, item, com.example.hms.utility.DisplayNumbers.requestLocale());
    }

    /**
     * Owner decision 2026-12-24 (ISMP, conflicting instructions on a prescription): the name an order was written
     * with states one strength and its catalogue item another (« Paracétamol 1 g » on the 500 mg tablet,
     * « 250 mg/5 mL » on the 120 mg/5 mL syrup). Neither wins: the prescriber corrects the name or picks the right
     * item. This is not « no strength read »: both are read in full, and they are shown.
     *
     * <p>A contradiction refuses a signature, so it is found only where nothing else explains the difference. Empty
     * when either side states no strength or one that is not understood (a bare « Doliprane 1000 », a pack
     * count; review of #1819: the amounts of a combination written alone, « Coartem 20/120 », are read in the
     * unit of an item that states as many, {@link #amountsWrittenWithoutTheirUnit}), when the two are the same strength written another way (g and mg, a decimal comma,
     * « 24 mg/mL » and « 120 mg/5 mL », the amounts of a combination in another order), when they are not in the
     * same unit, when one is an amount and the other a concentration (« 250 mg » of a syrup may be what one
     * spoonful holds), and when one names a combination by a single figure that is one of its amounts or their
     * total (« 480 mg » and « 400/80 mg »). The size of the pack (« (100 mL) ») is no strength.
     *
     * <p>QA R117-RT-G-3: one amount against one concentration IS a contradiction where the forms plainly differ
     * ({@link NameRelation#OTHER_FORM}): « Paracétamol 120 mg/5 mL sirop » on the 500 mg tablet item. The name is
     * never linked to such an item on its own (the prescription service leaves the order without an item); this
     * is found only on an item the prescriber picked.
     */
    public static Optional<Disagreement> disagreement(String orderName, MedicationCatalogItem item, Locale locale) {
        Compared compared = compared(orderName, item);
        if (compared.relation() != NameRelation.OTHER_STRENGTH && compared.relation() != NameRelation.OTHER_FORM) {
            return Optional.empty();
        }
        // Shown in the item's ingredient order when that is known, so the two labels read amount against amount.
        return Optional.of(new Disagreement(compared.named().label(locale), compared.ofItem().label(locale),
            compared.named().label(Locale.ROOT), compared.ofItem().label(Locale.ROOT)));
    }

    /**
     * QA R117-RT-G: what the strength in an order's name says of one catalogue item.
     *
     * <ul>
     *   <li>{@code SAME}: both state a strength read in full, and it is the same one (written another way or
     *       not).</li>
     *   <li>{@code OTHER_STRENGTH}: both read in full, comparable, and nothing reconciles them.</li>
     *   <li>{@code OTHER_FORM}: both read in full, one a concentration per volume and the other a plain amount,
     *       and the side with the plain amount is plainly a tablet, a capsule or a suppository: a syrup named on
     *       a tablet item, or a tablet named on a syrup item. Another product than the item.</li>
     *   <li>{@code UNKNOWN}: anything else. A strength missing or not understood on either side, two readings
     *       that do not compare, a combination named by one of its figures. Nothing is concluded.</li>
     * </ul>
     */
    public enum NameRelation { SAME, OTHER_STRENGTH, OTHER_FORM, UNKNOWN }

    /** {@link NameRelation} of an order's name and a catalogue item. */
    public static NameRelation relationOf(String orderName, MedicationCatalogItem item) {
        return compared(orderName, item).relation();
    }

    /** The two strengths as they were compared (the name's amounts in the item's order when known), and the verdict. */
    private record Compared(Value named, Value ofItem, NameRelation relation) {
    }

    private static Compared compared(String orderName, MedicationCatalogItem item) {
        String lessPack = withoutItsPack(orderName);
        Value named = read(lessPack).value();
        Value ofItem = readItem(item).value();
        boolean lentTheItemsUnit = false;
        if (named == null && ofItem != null) {
            named = amountsWrittenWithoutTheirUnit(lessPack, ofItem);
            lentTheItemsUnit = named != null;
        }
        if (named == null || ofItem == null) {
            return new Compared(named, ofItem, NameRelation.UNKNOWN);
        }
        java.util.List<BigDecimal> inItemOrder = amountsInTheItemsOrder(named, orderName, item, ofItem);
        Value inOrder = inItemOrder == null ? named
            : new Value(inItemOrder, named.unit(), named.per(), named.perUnit());
        NameRelation relation = switch (agreementOf(inOrder, ofItem, inItemOrder != null)) {
            case SAME -> NameRelation.SAME;
            case DIFFERENT -> NameRelation.OTHER_STRENGTH;
            case UNKNOWN -> ofAnotherForm(inOrder, orderName, ofItem, item)
                ? NameRelation.OTHER_FORM : NameRelation.UNKNOWN;
        };
        // The item's unit is not lent to its own figures when the name writes a unit in quotation marks
        // (« 20/120 'mcg' »): nothing says the strength is the item's. Only ever SAME made not compared: other
        // figures stay the contradiction they are, and no alert is added.
        if (lentTheItemsUnit && relation == NameRelation.SAME && A_QUOTED_UNIT.matcher(normalize(lessPack)).find()) {
            relation = NameRelation.UNKNOWN;
        }
        return new Compared(inOrder, ofItem, relation);
    }

    /**
     * The amounts of a combination written with no unit, « 20/120 »: two to five numbers and nothing after.
     * Tenth review of #1819: nor a unit or a measure after a space (« 20/120 mL » has its unit, and it is not
     * the item's: nothing is lent to it), a bracket or other punctuation (« 20/120 (mcg) »).
     */
    private static final Pattern WITHOUT_UNIT = Pattern.compile(
        "(?<![\\w.,/])(" + NUMBER + "(?:\\s{0,3}+/\\s{0,3}+" + NUMBER + "){1,4}+)(?![\\w.,/%])"
            + "(?![\\s(\\[{;:\\-]{0,4}+(?:" + UNIT + "|(?:ml|cl|l|kg|mui|doses?|gouttes?|puffs?|bouff\\p{L}{0,3}+)(?!\\p{L})))", FLAGS);

    /**
     * A unit or a measure written anywhere in a name. The amounts written without their unit are read in the
     * item's only when the name has none at all: « 20/120 (en mcg) », « 20/120 = mcg », « 20/120 – mL » state
     * a unit of their own, however it is tied to the amounts, and nothing is lent to them. (A unit right
     * before an apostrophe is not counted here; see {@link #A_QUOTED_UNIT}.)
     */
    private static final Pattern A_UNIT_SOMEWHERE = Pattern.compile(
        "%|(?<!\\p{L})(?:mg|g|mcg|" + MICRO + "|ug|ui|iu|meq|mmol|ml|cl|l|kg|mui|doses?|gouttes?|puffs?"
            + "|bouff\\p{L}{0,3}+)(?![\\p{L}'\u2019])", FLAGS);

    /**
     * A unit or a measure closed by a quotation mark, « 20/120 'mcg' », « ‘µg’ », « 'l' »: a unit of the
     * name's own. Not the French elision, « l'adulte », where a letter follows the apostrophe.
     */
    private static final Pattern A_QUOTED_UNIT = Pattern.compile(
        "(?<!\\p{L})(?:(?:mg|g|mcg|" + MICRO + "|ug|ui|iu|meq|mmol|ml|cl|kg|mui|doses?|gouttes?|puffs?"
            + "|bouff\\p{L}{0,3}+)['\u2019]|l['\u2019](?!\\p{L}))", FLAGS);

    /**
     * Review of #1819: a combination named by its amounts alone, « Artéméther-luméfantrine 20/120 », as boxes
     * and prescribers write it. Against an item that states as many plain amounts, they are read in the item's
     * unit, so « 40/240 » on the 20/120 mg item is the contradiction it is and « 20/120 » is the item's own
     * strength. Only for the comparison with an item: a text alone is read as before ({@link #read}), and no
     * dose is counted with a unit nobody wrote. Null when the text is anything else: a number besides the
     * group, a number that reads two ways, another count of amounts, an item that states a concentration.
     */
    private static Value amountsWrittenWithoutTheirUnit(String lessPack, Value ofItem) {
        if (lessPack == null || ofItem.perUnit() != null || ofItem.amounts().size() < 2) {
            return null;
        }
        String text = normalize(lessPack);
        Matcher group = WITHOUT_UNIT.matcher(text);
        if (A_UNIT_SOMEWHERE.matcher(text).find() || !group.find() || !everyNumberTakenIn(text, group.start(), group.end())
                || AMBIGUOUS.matcher(group.group(1)).find()) {
            return null;
        }
        java.util.List<BigDecimal> amounts = new java.util.ArrayList<>();
        for (String written : group.group(1).split("/")) {
            amounts.add(number(written.trim()));
        }
        return amounts.size() == ofItem.amounts().size()
            ? new Value(java.util.List.copyOf(amounts), ofItem.unit(), null, null) : null;
    }

    /**
     * Review of #1819: what the strength in a name edited after an item was picked says of that item, for the
     * prescription service: whether the pick can stay on the order, and whether the strength alert will be
     * raised on it.
     *
     * <ul>
     *   <li>{@code NOTHING_STATED}: the name states no strength, or the item records none (it cannot contradict
     *       the name). Nothing to compare.</li>
     *   <li>{@code SAME}: the item's strength.</li>
     *   <li>{@code CONTRADICTS}: another strength or another form, both read in full: {@link #disagreement} finds
     *       it, and the alert shows both.</li>
     *   <li>{@code NOT_COMPARED}: the name states a strength and nothing says it is the item's: it is not
     *       understood (« 1.000 mg », « 40/240/5 », « 1 g 16 cp » on the 500 mg item), the item's is not, or the
     *       two do not compare. Never taken for agreement.</li>
     * </ul>
     *
     * <p>Seventh review of #1819: nothing is read into a name here. A strength the alert does not compare (a
     * count after it, a bare number, one figure of a combination) is {@code NOT_COMPARED}, and so is any
     * strength in the name when the item records none.
     */
    public enum EditedName { NOTHING_STATED, SAME, CONTRADICTS, NOT_COMPARED }

    /** {@link EditedName} of an order's name and the item picked before the name was edited. */
    public static EditedName editedNameOf(String orderName, MedicationCatalogItem item) {
        if (read(withoutItsPack(orderName)).kind() == Kind.NONE) {
            return EditedName.NOTHING_STATED;
        }
        if (readItem(item).kind() == Kind.NONE) {
            return EditedName.NOT_COMPARED;
        }
        return switch (compared(orderName, item).relation()) {
            case SAME -> EditedName.SAME;
            case OTHER_STRENGTH, OTHER_FORM -> EditedName.CONTRADICTS;
            case UNKNOWN -> EditedName.NOT_COMPARED;
        };
    }

    /** Whether the item's recorded form (else, with none recorded, its name) says a liquid. */
    private static boolean aLiquid(MedicationCatalogItem item) {
        if (item == null) {
            return false;
        }
        String itemForm = item.getForm() == null || item.getForm().isBlank() ? item.getNameFr() : item.getForm();
        return FormWords.of(itemForm) == FormWords.LIQUID;
    }

    /**
     * QA R117-RT-G-3: a liquid named on a solid item, or the reverse. Only where it is plain: one side states a
     * concentration per volume, the other a plain amount, and the plain amount is a counted solid's - the item's
     * recorded form (else, with none recorded, its name) says tablet, capsule or suppository, or the order's name
     * does. « Ceftriaxone 1 g/10 ml » on a 500 mg item with no such form (a vial of powder), « 250 mg » on a syrup
     * (what one spoonful may hold) and a form that also says a liquid (« comprimé pour suspension buvable ») are
     * left as they were: not comparable, nothing concluded.
     */
    private static boolean ofAnotherForm(Value named, String orderName, Value ofItem, MedicationCatalogItem item) {
        boolean liquidName = volume(named.perUnit());
        boolean liquidItem = volume(ofItem.perUnit());
        if (liquidName == liquidItem || item == null) {
            return false;
        }
        String itemForm = item.getForm() == null || item.getForm().isBlank() ? item.getNameFr() : item.getForm();
        if (liquidName) {
            return ofItem.perUnit() == null && FormWords.of(itemForm) == FormWords.SOLID
                && FormWords.of(orderName) != FormWords.SOLID;
        }
        return named.perUnit() == null && FormWords.of(orderName) == FormWords.SOLID
            && FormWords.of(itemForm) != FormWords.SOLID;
    }

    /**
     * What the words of a form, or of a name, plainly say: a solid counted one by one, a liquid, or neither. A
     * closed list read word by word with no pattern (linear in the length of the text). A text that holds a word
     * for a liquid is a liquid, whatever else it holds (« comprimé pour solution injectable », « capsule
     * buvable »): never a counted solid.
     */
    private enum FormWords {
        SOLID, LIQUID, NOT_SAID;

        private static final java.util.List<String> SOLID_STEMS =
            java.util.List.of("comprim", "tablet", "gelule", "capsul", "supposit", "suposit");
        private static final java.util.Set<String> SOLID_WORDS = java.util.Set.of("cp", "cps", "cpr", "tab", "tabs", "caps");
        private static final java.util.List<String> LIQUID_STEMS = java.util.List.of("sirop", "syrup", "jarabe",
            "suspens", "solut", "soluc", "buvable", "inject", "inyect", "perfus", "infus", "goutte", "drop", "gota",
            "elixir", "ampoul", "ampul", "liquid");

        static FormWords of(String text) {
            if (text == null) {
                return NOT_SAID;
            }
            String folded = Normalizer.normalize(text, Normalizer.Form.NFD).toLowerCase(Locale.ROOT);
            boolean solid = false;
            int start = -1;
            for (int i = 0; i <= folded.length(); i++) {
                char c = i < folded.length() ? folded.charAt(i) : ' ';
                if (Character.getType(c) == Character.NON_SPACING_MARK) {
                    continue;
                }
                if (Character.isLetter(c)) {
                    if (start < 0) {
                        start = i;
                    }
                    continue;
                }
                if (start >= 0) {
                    String word = withoutMarks(folded, start, i);
                    start = -1;
                    if (LIQUID_STEMS.stream().anyMatch(word::startsWith)) {
                        return LIQUID;
                    }
                    solid = solid || SOLID_WORDS.contains(word) || SOLID_STEMS.stream().anyMatch(word::startsWith);
                }
            }
            return solid ? SOLID : NOT_SAID;
        }

        private static String withoutMarks(String folded, int from, int to) {
            StringBuilder word = new StringBuilder(to - from);
            for (int i = from; i < to; i++) {
                if (Character.getType(folded.charAt(i)) != Character.NON_SPACING_MARK) {
                    word.append(folded.charAt(i));
                }
            }
            return word.toString();
        }
    }

    /** Whether {@link #disagreement} finds one. */
    public static boolean nameContradictsItem(String orderName, MedicationCatalogItem item) {
        return disagreement(orderName, item, Locale.ROOT).isPresent();
    }

    /** Two concentrations are the same within this share of the larger: « 33,3 mg/mL » is « 100 mg/3 mL ». */
    private static final BigDecimal ROUNDING = new BigDecimal("0.01");

    /** How two strengths read in full relate: the same, different, or not comparable (nothing is concluded). */
    private enum Agreement { SAME, DIFFERENT, UNKNOWN }

    /**
     * The one comparison of two strengths, for the strength alert and for the conversion of a volume alike.
     *
     * @param byIngredient the amounts of a combination are in the same ingredient order on both sides, so each is
     *                     compared with its own; false when nothing says which amount is which ingredient's, and
     *                     the amounts then only have to be the same ones in any order
     */
    private static Agreement agreementOf(Value named, Value ofItem, boolean byIngredient) {
        if (named.sameAs(ofItem)) {
            return Agreement.SAME;
        }
        if (!named.unit().equals(ofItem.unit()) || (named.perUnit() == null) != (ofItem.perUnit() == null)) {
            return Agreement.UNKNOWN;
        }
        java.util.List<BigDecimal> a = named.amounts();
        java.util.List<BigDecimal> b = ofItem.amounts();
        // Review: a rounding tolerance belongs to a conversion only. Two strengths stated per the same measure
        // (« 99 mg/ml » and « 100 mg/ml ») are compared exactly.
        boolean converted = false;
        if (named.perUnit() != null) {
            BigDecimal perA = perInOneMeasure(named);
            BigDecimal perB = perInOneMeasure(ofItem);
            if (perA == null || perB == null || a.size() != b.size()
                    || volume(named.perUnit()) != volume(ofItem.perUnit())
                    || (!volume(named.perUnit()) && !named.perUnit().equals(ofItem.perUnit()))) {
                return Agreement.UNKNOWN;
            }
            converted = perA.compareTo(perB) != 0;
            a = a.stream().map(x -> x.divide(perA, java.math.MathContext.DECIMAL64)).toList();
            b = b.stream().map(x -> x.divide(perB, java.math.MathContext.DECIMAL64)).toList();
        }
        if (a.size() == b.size()) {
            java.util.List<BigDecimal> inOrderA = byIngredient ? a : a.stream().sorted().toList();
            java.util.List<BigDecimal> inOrderB = byIngredient ? b : b.stream().sorted().toList();
            for (int i = 0; i < inOrderA.size(); i++) {
                if (!sameWithinRounding(inOrderA.get(i), inOrderB.get(i), converted)) {
                    return Agreement.DIFFERENT;
                }
            }
            // The same amounts in another order, and nothing says which is which ingredient's: not known to
            // agree. (Written in the same order, the two were found the same above or are the same here.)
            return byIngredient || sameInTheOrderWritten(a, b, converted) ? Agreement.SAME : Agreement.UNKNOWN;
        }
        // A combination named by one figure: one of its amounts, or their total, is no contradiction.
        java.util.List<BigDecimal> one = a.size() == 1 ? a : b;
        java.util.List<BigDecimal> several = a.size() == 1 ? b : a;
        if (one.size() != 1) {
            return Agreement.UNKNOWN;
        }
        BigDecimal figure = one.get(0);
        BigDecimal total = several.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return total.compareTo(figure) != 0 && several.stream().noneMatch(x -> x.compareTo(figure) == 0)
            ? Agreement.DIFFERENT : Agreement.UNKNOWN;
    }

    /**
     * What stands between two ingredients, in a text already {@link #normalize normalised} (one plain space at
     * most between two words). A linear-time pattern: no repetition, so no run of spaces is read twice.
     *
     * <p>Review of #1819: a hyphen joins two ingredients too (« Artéméther-luméfantrine 120/20 mg »), between
     * two words of four letters or more. It also stands inside one name (« co-trimoxazole », « L-thyroxine »):
     * a short part is no ingredient, the name stays whole, and « Co-trimoxazole 80/400 mg » on the 400/80 mg
     * item is not said to be in another order. Where a longer prefix is split, the parts are not as many as the
     * amounts, or are not the item's, and no order is claimed ({@link #amountsInTheItemsOrder}).
     */
    private static final Pattern BETWEEN_INGREDIENTS = Pattern.compile(
        " ?[/+] ?| (?:et|and|y) |(?<=\\p{L}{4}) ?- ?(?=\\p{L}{4})", FLAGS);
    private static final Pattern FIRST_DIGIT = Pattern.compile("\\d");

    /**
     * Review: the amounts of a combination the order's name states, put in the order the item lists its
     * ingredients, when both name the same ingredients (« Acide clavulanique/amoxicilline 125 mg/500 mg » on an
     * amoxicilline/acide clavulanique item is 500/125). Null when nothing says which amount is which
     * ingredient's: a brand name, an ingredient written another way, a number of ingredients that is not the
     * number of amounts. The amounts are then compared in any order, as they were: a tolerance, kept because a
     * false stop on a real order is worse here than a permutation nobody can prove.
     *
     * <p>Review: the item's ingredient order is taken where its amounts were. Amounts read in one of its names
     * follow that name's ingredients and no other's: an item called « Amoxicilline/acide clavulanique » whose
     * French name is « Acide clavulanique/amoxicilline 125/500 mg » is 125 of acide clavulanique. Amounts in the
     * strength fields follow the item's names only when every name that lists the ingredients lists the same
     * ones in the same order; otherwise nothing says which the fields follow, and no order is claimed.</p>
     */
    private static java.util.List<BigDecimal> amountsInTheItemsOrder(Value named, String orderName,
                                                                    MedicationCatalogItem item, Value ofItem) {
        int count = named.amounts().size();
        if (count < 2 || count != ofItem.amounts().size() || orderName == null || item == null) {
            return null;
        }
        // Review: the ingredients are read from the same text the amounts were, the name less its pack: read
        // from the name as written, « boîte de 16 » before the amounts was taken for part of an ingredient.
        java.util.List<String> ofName = ingredientsOf(withoutItsPack(orderName));
        java.util.List<String> ofTheItem = ingredientsWhereTheAmountsWere(item, count);
        if (ofName.size() != count || ofTheItem.size() != count
                || new java.util.HashSet<>(ofName).size() != count
                || !new java.util.HashSet<>(ofName).equals(new java.util.HashSet<>(ofTheItem))) {
            return null;
        }
        java.util.List<BigDecimal> ordered = new java.util.ArrayList<>();
        for (String ingredient : ofTheItem) {
            ordered.add(named.amounts().get(ofName.indexOf(ingredient)));
        }
        return ordered;
    }

    /**
     * The item's ingredients in the order its amounts are stated: those of the name the amounts were read in,
     * or, for amounts in the strength fields, those every name of the item agrees on. Empty when no order is
     * established.
     */
    private static java.util.List<String> ingredientsWhereTheAmountsWere(MedicationCatalogItem item, int count) {
        String source = readItemAndItsSource(item).name();
        if (source != null) {
            return ingredientsOf(withoutItsPack(source));
        }
        java.util.List<String> agreed = null;
        for (String name : new String[] {item.getGenericName(), item.getNameFr(), item.getBrandName()}) {
            java.util.List<String> listed = ingredientsOf(withoutItsPack(name));
            if (listed.size() != count) {
                // A name that does not list the ingredients (a brand, the first of them alone) says nothing.
                continue;
            }
            if (agreed != null && !agreed.equals(listed)) {
                return java.util.List.of();
            }
            agreed = listed;
        }
        return agreed == null ? java.util.List.of() : agreed;
    }

    /** The ingredients a text names before its first number, each in its spelling form; empty when it names none. */
    private static java.util.List<String> ingredientsOf(String text) {
        if (text == null) {
            return java.util.List.of();
        }
        String normalized = normalize(text);
        Matcher digit = FIRST_DIGIT.matcher(normalized);
        String names = digit.find() ? normalized.substring(0, digit.start()) : normalized;
        java.util.List<String> ingredients = new java.util.ArrayList<>();
        for (String name : BETWEEN_INGREDIENTS.split(names)) {
            String spelt = OrderedDrugIdentity.spellingForm(name);
            if (!spelt.isEmpty()) {
                ingredients.add(spelt);
            }
        }
        return ingredients;
    }

    private static boolean volume(String perUnit) {
        return "ml".equals(perUnit) || "l".equals(perUnit);
    }

    /** What a concentration is per, in millilitres for a volume, else in its own unit; null when it is not positive. */
    private static BigDecimal perInOneMeasure(Value value) {
        BigDecimal per = value.per() == null ? BigDecimal.ONE : value.per();
        if ("l".equals(value.perUnit())) {
            per = per.multiply(BigDecimal.valueOf(1000));
        }
        return per.signum() > 0 ? per : null;
    }

    private static boolean sameInTheOrderWritten(java.util.List<BigDecimal> a, java.util.List<BigDecimal> b,
                                                 boolean divided) {
        for (int i = 0; i < a.size(); i++) {
            if (!sameWithinRounding(a.get(i), b.get(i), divided)) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameWithinRounding(BigDecimal a, BigDecimal b, boolean divided) {
        // divided: the two were stated per different measures, and one of them may have been rounded.
        if (a.compareTo(b) == 0) {
            return true;
        }
        if (!divided) {
            return false;
        }
        return a.subtract(b).abs().compareTo(a.max(b).multiply(ROUNDING)) <= 0;
    }

    private static final String CONTAINER =
        "(?:flacon|fl|bouteille|bottle|frasco|botella|sachet|sobre|ampoule|amp|poche)[s.]?+";
    private static final String PACK_SIZE = "(?:(?:de|of)\\s{1,3}+)?+" + NUMBER + "\\s{0,3}+(?:ml|cl|l)";
    /**
     * The size of the pack, which is no strength: a volume alone between brackets, « (100 mL) », « (flacon de
     * 100 ml) », or after the word for its container, « flacon de 100 ml ». A volume with neither stays in the
     * text, and the strength is then not understood.
     */
    private static final Pattern PACK_IN_BRACKETS = Pattern.compile(
        "\\(\\s{0,3}+(?:" + CONTAINER + "\\s{0,3}+)?+" + PACK_SIZE + "\\s{0,3}+\\)", FLAGS);
    private static final Pattern PACK_AFTER_ITS_CONTAINER = Pattern.compile(
        "(?<!\\p{L})" + CONTAINER + "\\s{0,3}+" + PACK_SIZE + "(?!\\p{L})", FLAGS);

    /** The text less the size of its pack; unchanged when it states none. */
    static String withoutPackVolume(String text) {
        if (text == null) {
            return null;
        }
        String withoutBrackets = PACK_IN_BRACKETS.matcher(normalize(text)).replaceAll(" ");
        return PACK_AFTER_ITS_CONTAINER.matcher(withoutBrackets).replaceAll(" ");
    }

    /**
     * The tablets a pack counts, after the word for the pack. The longer spelling first: inside a possessive
     * group the first alternative that matches is kept, and « tab » kept for « tablets » left the count unread.
     */
    private static final String COUNTED = "(?:comprim\\p{L}{1,2}|cps|cpr|cp|tablets?|tabs?|g\\p{L}lules?|capsules?|caps|sachets?)";
    /**
     * The count of a pack after the word for the pack: « boîte de 16 », « boîte de 16 cp », « B/16 », « box of
     * 20 ». Never a number with a unit after it, which is an amount.
     */
    private static final Pattern PACK_COUNT_AFTER_ITS_BOX = Pattern.compile(
        "(?<![\\p{L}\\d])(?:(?:bo\\p{L}tes?|btes?|box|caja|pack)\\s{0,3}+(?:(?:de|of)\\s{1,3}+)?+|b\\s{0,3}+/\\s{0,3}+)"
            + "\\d{1,4}+(?:\\s{0,3}+" + COUNTED + ")?+(?![\\p{L}\\d.,/%])(?!\\s{0,3}+(?:" + UNIT + "|ml|l(?!\\p{L})))",
        FLAGS);
    /** A thousand written with a space before its unit: « 1 000 mg », « 100 000 UI ». Only whole thousands. */
    private static final Pattern SPACED_THOUSANDS = Pattern.compile(
        "(?<![\\d.,])([1-9]\\d{0,2}+) (000)(?: (000))?+(?=\\s{0,3}+" + UNIT + ")", FLAGS);

    /**
     * An order's name less what says nothing of its strength, so the strength beside it is read: the size of the
     * pack when the word for the pack says it (« (100 mL) », « boîte de 16 », « B/16 »), and the space in a whole
     * thousand (« 1 000 mg »). A number that is none of these stays, and the strength is then not understood.
     *
     * <p>Review: a bare count of tablets (« 500 mg 16 cp », « 1 g 2 cp », « 1000 mg / 2 tablets ») is left as it
     * is. Nothing in the name says whether it is the pack, the take, or what the amount is per, and every rule
     * tried for it lost a dose that was read before. The name is then not understood, as it always was, and
     * the dose of a linked order is counted with its item's strength.</p>
     */
    static String withoutItsPack(String orderName) {
        if (orderName == null) {
            return null;
        }
        return withSpacedThousandsJoined(
            PACK_COUNT_AFTER_ITS_BOX.matcher(withoutPackVolume(orderName)).replaceAll(" "));
    }

    /** The text with each whole thousand written with a space joined (« 1 000 mg » is « 1000 mg »). */
    private static String withSpacedThousandsJoined(String text) {
        Matcher thousands = SPACED_THOUSANDS.matcher(text);
        StringBuilder joined = new StringBuilder();
        while (thousands.find()) {
            thousands.appendReplacement(joined,
                thousands.group(1) + thousands.group(2) + (thousands.group(3) == null ? "" : thousands.group(3)));
        }
        thousands.appendTail(joined);
        return joined.toString();
    }

    private static Optional<BigDecimal> perMillilitre(Reading reading) {
        Value value = reading.value();
        if (value == null || value.amounts().size() != 1 || !"mg".equals(value.unit()) || value.perUnit() == null) {
            return Optional.empty();
        }
        BigDecimal millilitres;
        if ("ml".equals(value.perUnit())) {
            millilitres = value.per() == null ? BigDecimal.ONE : value.per();
        } else if ("l".equals(value.perUnit())) {
            millilitres = (value.per() == null ? BigDecimal.ONE : value.per()).multiply(BigDecimal.valueOf(1000));
        } else {
            return Optional.empty();
        }
        if (millilitres.signum() <= 0 || value.amounts().get(0).signum() <= 0) {
            return Optional.empty();
        }
        return Optional.of(value.amounts().get(0).divide(millilitres, java.math.MathContext.DECIMAL64));
    }

    /** {@link #readItem}, the strength read in full or empty. */
    static Optional<Value> of(MedicationCatalogItem item) {
        return Optional.ofNullable(readItem(item).value());
    }

    /**
     * A text that is one strength from its first character to its last: its amounts and their unit, then at most
     * what a concentration is per. Anything else, a word, a second strength, a measure the reader does not know
     * (« /drop »), is not part of a strength.
     */
    private static final Pattern ALONE = Pattern.compile(
        "^" + NUMBER + "(?:\\s{0,3}+/\\s{0,3}+" + NUMBER + "){0,4}+\\s{0,3}+" + UNIT
            + "(?:\\s{0,3}+[/+]\\s{0,3}+" + NUMBER + "\\s{0,3}+" + UNIT + "){0,4}+"
            + "(?:\\s{0,3}+/\\s{0,3}+(?:" + NUMBER + ")?+\\s{0,3}+(?:ml|l|g|dose|h)(?!\\p{L}))?+$",
        FLAGS);

    /** An amount written with its own unit, and the « / » before it when there is one. */
    private static final Pattern WITH_ITS_OWN_UNIT = Pattern.compile(
        "(/)?+\\s{0,3}+" + NUMBER + "\\s{0,3}+" + UNIT, FLAGS);

    /**
     * Whether an amount after a « / » is written in a larger mass unit than the amount before it (« 5 mg/1 g »,
     * « 5 µg/1 mg »). Such a text reads two ways, a concentration or two ingredients, and reading it as the
     * second writes « 5/1000 mg » for what a person stated as 5 mg in 1 g.
     */
    private static boolean statesAnAmountPerALargerMass(String plain) {
        Matcher written = WITH_ITS_OWN_UNIT.matcher(plain);
        BigDecimal before = null;
        while (written.find()) {
            BigDecimal milligrams = MILLIGRAMS.getOrDefault(written.group(2).toLowerCase(Locale.ROOT), BigDecimal.ONE);
            if (written.group(1) != null && before != null && milligrams.compareTo(before) > 0) {
                return true;
            }
            before = milligrams;
        }
        return false;
    }

    /**
     * The strength a person states on its own: the whole text is one strength, read in full, and no amount of
     * it is zero, nor what a concentration is per. A text that reads two ways (« 5 mg/1 g ») is not taken: the
     * person states it again, and nothing is recorded that was not said. A thousand written with a space is read as in an order's name (« 1 000 mg », « 100 000 UI »).
     * Empty for anything else: a name read here would drop what the reader does not know and keep the rest
     * (« 5 mg/drop » kept as 5 mg).
     */
    static Optional<Value> aloneInText(String text) {
        String plain = withSpacedThousandsJoined(normalize(text));
        if (!ALONE.matcher(plain).matches() || statesAnAmountPerALargerMass(plain)) {
            return Optional.empty();
        }
        Value value = read(plain).value();
        if (value == null || value.amounts().stream().anyMatch(amount -> amount.signum() <= 0)
                || (value.per() != null && value.per().signum() <= 0)) {
            return Optional.empty();
        }
        return Optional.of(value);
    }

    /** {@link #read}, the strength read in full or empty (none stated, or not understood). */
    static Optional<Value> inText(String text) {
        return Optional.ofNullable(read(text).value());
    }

    /**
     * The strength a text states ("Amoxicilline 500 mg gélule" is 500 mg, "Amoxicilline/acide clavulanique
     * 500 mg/62,5 mg" is 500/62.5 mg). Review of #1336, fail closed: a text with an amount and a unit that is not
     * all read as one strength is UNREADABLE, never « no strength »: amounts in different units (« 500 mg/400 UI »),
     * or an amount the strength does not take in (« Amoxicilline 500 mg + acide clavulanique 125 mg », where the
     * ingredient name stops the combination).
     */
    static Reading read(String text) {
        String normalized = normalize(text);
        if (normalized.chars().noneMatch(Character::isDigit)) {
            return Reading.NONE;
        }
        Matcher m = AMOUNT.matcher(normalized);
        if (!m.find()) {
            return Reading.UNREADABLE;
        }
        int start = m.start();
        String unit = baseUnit(m.group(2));
        java.util.List<BigDecimal> amounts = new java.util.ArrayList<>();
        for (String written : m.group(1).split("/")) {
            amounts.add(inBaseUnit(number(written.trim()), m.group(2)));
        }
        int end = m.end();
        Matcher further = FURTHER.matcher(normalized);
        while (amounts.size() < MAX_COMPONENTS && further.find(end)) {
            if (!unit.equals(baseUnit(further.group(2)))) {
                return Reading.UNREADABLE;
            }
            amounts.add(inBaseUnit(number(further.group(1)), further.group(2)));
            end = further.end();
        }
        BigDecimal per = null;
        String perUnit = null;
        Matcher concentration = PER.matcher(normalized);
        if (concentration.find(end)) {
            per = concentration.group(1) == null ? null : number(concentration.group(1));
            perUnit = concentration.group(2).toLowerCase(Locale.ROOT);
            end = concentration.end();
        }
        if (!everyNumberTakenIn(normalized, start, end)
                || AMBIGUOUS.matcher(normalized.substring(start, end)).find()) {
            return Reading.UNREADABLE;
        }
        return Reading.of(new Value(java.util.List.copyOf(amounts), unit, per, perUnit));
    }

    /**
     * The name less its pack and less the strength read in it (amounts, their units, what a concentration is
     * per), for the words that remain: a unit left there is no part of the strength. The whole name less its
     * pack when no amount with a unit is found.
     */
    static String withoutItsStrength(String orderName) {
        String normalized = normalize(withoutItsPack(orderName));
        Matcher m = AMOUNT.matcher(normalized);
        if (!m.find()) {
            return normalized;
        }
        int end = m.end();
        Matcher further = FURTHER.matcher(normalized);
        for (int more = 1; more < MAX_COMPONENTS && further.find(end); more++) {
            end = further.end();
        }
        Matcher concentration = PER.matcher(normalized);
        if (concentration.find(end)) {
            end = concentration.end();
        }
        return normalized.substring(0, m.start()) + " " + normalized.substring(end);
    }

    /** NFKC, then every kind of space as one plain space. */
    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String visible = NO_WIDTH.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).replaceAll("");
        return SPACES.matcher(visible).replaceAll(" ").trim();
    }

    /**
     * Whether every number of the text belongs to the strength read ({@code [start, end)}), or is glued to letters
     * after letters, as part of a name (« P77 », « B12 », « D3 »). Any other number (a second amount the strength did not take in,
     * a count, a bare « 500 ») leaves the strength unreadable.
     */
    private static boolean everyNumberTakenIn(String text, int start, int end) {
        Matcher digits = DIGITS.matcher(text);
        while (digits.find()) {
            boolean inStrength = digits.start() >= start && digits.end() <= end;
            boolean glued = digits.start() > 0 && Character.isLetter(text.charAt(digits.start() - 1));
            if (!inStrength && !glued) {
                return false;
            }
        }
        return true;
    }

    /** A written number, a decimal comma read as a point. */
    private static BigDecimal number(String written) {
        return new BigDecimal(written.replace(',', '.'));
    }

    /** The unit an amount is compared in: milligrams for every mass unit, « ui » for « iu ». */
    private static String baseUnit(String written) {
        String unit = written.toLowerCase(Locale.ROOT);
        if (MILLIGRAMS.containsKey(unit)) {
            return "mg";
        }
        return "iu".equals(unit) ? "ui" : unit;
    }

    private static BigDecimal inBaseUnit(BigDecimal amount, String writtenUnit) {
        BigDecimal milligrams = MILLIGRAMS.get(writtenUnit.toLowerCase(Locale.ROOT));
        return milligrams == null ? amount : amount.multiply(milligrams);
    }
}
