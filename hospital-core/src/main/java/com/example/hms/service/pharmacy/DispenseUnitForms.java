package com.example.hms.service.pharmacy;

import com.example.hms.enums.DosageForm;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.Prescription;
import com.example.hms.model.pharmacy.InventoryItem;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * QA D1163 (round 21): an infant's "1 flacon" order was filled from a 500 mg
 * tablet lot, and an Amoxicilline "1 flacon" from a capsule lot: the fill
 * took the order's unit (QA D1141) and decremented whatever lot was picked.
 * A fill's unit and the lot's unit must name the same kind of thing: a count
 * of solid doses (tablets, capsules), a container (bottle, vial, ampoule,
 * sachet, tube) or a measured amount (ml, g). Units are typed freely in
 * French, English and Spanish, so they are grouped by kind.
 *
 * <p>QA D1192 (round 22): "sirop" and "gouttes" fills were taken from a tablet
 * lot, because no group knew them and an unknown unit was never refused. Now:
 * <ul>
 *   <li>a liquid preparation (sirop, suspension, solution, élixir, jarabe,
 *       syrup) is sold by the bottle: it may come from a container lot
 *       (flacon) or a lot counted in the same preparation, never from solid
 *       doses or a measured amount;</li>
 *   <li>drops and spoonfuls (gouttes, gotas, drops, cuillère, cuchara, spoon)
 *       measure a dose, not stock: only a lot counted in them matches;</li>
 *   <li>a unit no group knows is accepted only when it is the lot's own unit
 *       (the same word); across anything else it is refused - an unknown unit
 *       is never silently compatible.</li>
 * </ul>
 * {@code DispenseUnitFormsTest} walks every pair of groups.
 *
 * <p>QA D3949 (r77): a unit may describe a pack and its contents (« plaquette de
 * 10 comprimés », « boîte de 24 comprimés », « flacon de 100 ml », « box of 20
 * tablets », « blister (10 cp) »). Such a unit is never matched by kind:
 * <ul>
 *   <li>both sides name contents: the same pack and the same contents (count
 *       and what it counts, or volume), case, accents, plurals and spacing
 *       aside. « boîte de 24 » is not « boîte de 12 »;</li>
 *   <li>a bare pack never fits a pack with contents, either way (« plaquette »
 *       against « plaquette de 10 comprimés »): what one bare pack holds is not
 *       known (an item's {@code unitsPerPack} counts its units per pack, not a
 *       unit's contents). The two units must be typed alike;</li>
 *   <li>a pack with contents never fits another pack or another family
 *       (« plaquette de 10 comprimés » is not a « sirop » nor a « flacon »).</li>
 * </ul>
 *
 * <p>R116-P5-03: a blister or a box is an {@link Form#OUTER_PACK}. It counts packs, never what is inside them: 10
 * ampoules are not 10 boxes, and a tablet order is not filled one blister per tablet. Such a lot does not fit, and
 * {@link #isPackOfOrderUnit} says it is the order's unit still counted in packs, so the pharmacist sets the item's
 * pack size once ({@code InventoryService#setPackSize}) and dispenses in units. A single dose of another kind (a
 * sachet for a tablet) is taken one for one, only as a recorded substitution ({@link #isSingleDoseSubstitute}).
 *
 * <p>The dispensing panel does not re-implement this: {@link #fits} decides each
 * lot of the dispensable-lots read on the server ({@code StockLotResponseDTO#unitFits}).
 */
public final class DispenseUnitForms {

    /** The kind of thing a unit counts. */
    enum Form { SOLID_DOSE, LIQUID_PREPARATION, DOSE_MEASURE, CONTAINER, OUTER_PACK, MEASURED }

    private static final Pattern MARKS = Pattern.compile("\\p{M}");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    /** QA D3949: what a pack holds, after the pack's own name: « de 10 comprimés », « of 10 », « x 10 », « (10 cp) ». */
    private static final List<String> CONTENTS_WORDS = List.of("de", "d'", "of", "con", "x");

    /** QA D3949: a unit read as its pack (or the whole unit) and, when it states them, the pack's contents. */
    private record PackUnit(String name, String contents) {
    }

    private static final String TABLET = "comprime";
    private static final String CAPSULE = "gelule";
    private static final String SUPPOSITORY = "suppositoire";
    private static final String OVULE = "ovule";
    private static final String BLISTER = "plaquette";
    private static final String BOX = "boite";
    private static final String PACKET = "paquet";
    private static final String SACHET = "sachet";
    private static final String AMPOULE = "ampoule";
    private static final String BOTTLE = "flacon";
    private static final String TUBE = "tube";
    private static final String BAG = "poche";
    private static final String SYRINGE = "seringue";
    private static final String JAR = "pot";

    /** The catalogue forms counted one by one, whatever they come in. */
    private static final Map<DosageForm, String> DOSE_OF_PRODUCT = Map.of(DosageForm.TABLET, TABLET,
        DosageForm.CAPSULE, CAPSULE, DosageForm.SUPPOSITORY, SUPPOSITORY);
    private static final Set<DosageForm> SOLID_PRODUCTS = DOSE_OF_PRODUCT.keySet();

    private static final Map<String, Form> FORMS = Map.ofEntries(
        Map.entry(TABLET, Form.SOLID_DOSE), Map.entry("cp", Form.SOLID_DOSE),
        Map.entry("cpr", Form.SOLID_DOSE), Map.entry("tablet", Form.SOLID_DOSE),
        Map.entry("tab", Form.SOLID_DOSE), Map.entry("comprimido", Form.SOLID_DOSE),
        Map.entry(CAPSULE, Form.SOLID_DOSE), Map.entry("capsule", Form.SOLID_DOSE),
        Map.entry("caps", Form.SOLID_DOSE), Map.entry("capsula", Form.SOLID_DOSE),
        Map.entry("cachet", Form.SOLID_DOSE), Map.entry(OVULE, Form.SOLID_DOSE),
        Map.entry("ovulo", Form.SOLID_DOSE), Map.entry("pessaire", Form.SOLID_DOSE),
        Map.entry("pessary", Form.SOLID_DOSE), Map.entry("pessarie", Form.SOLID_DOSE),
        Map.entry("pesario", Form.SOLID_DOSE),
        Map.entry(SUPPOSITORY, Form.SOLID_DOSE), Map.entry("suppository", Form.SOLID_DOSE),
        Map.entry("suppositorie", Form.SOLID_DOSE), Map.entry("supositorio", Form.SOLID_DOSE),
        Map.entry(BOTTLE, Form.CONTAINER), Map.entry("bottle", Form.CONTAINER),
        Map.entry("frasco", Form.CONTAINER), Map.entry("vial", Form.CONTAINER),
        Map.entry(AMPOULE, Form.CONTAINER), Map.entry("ampule", Form.CONTAINER),
        Map.entry("ampolla", Form.CONTAINER), Map.entry("amp", Form.CONTAINER),
        Map.entry(SACHET, Form.CONTAINER), Map.entry(TUBE, Form.CONTAINER),
        Map.entry("tubo", Form.CONTAINER), Map.entry(BAG, Form.CONTAINER),
        Map.entry("bag", Form.CONTAINER), Map.entry("bolsa", Form.CONTAINER),
        Map.entry(SYRINGE, Form.CONTAINER), Map.entry("syringe", Form.CONTAINER),
        Map.entry("jeringa", Form.CONTAINER), Map.entry("sobre", Form.CONTAINER),
        Map.entry(JAR, Form.CONTAINER), Map.entry("jar", Form.CONTAINER),
        Map.entry("tarro", Form.CONTAINER),
        Map.entry(BOX, Form.OUTER_PACK), Map.entry("box", Form.OUTER_PACK),
        Map.entry("boxe", Form.OUTER_PACK), Map.entry("caja", Form.OUTER_PACK),
        Map.entry(BLISTER, Form.OUTER_PACK), Map.entry("blister", Form.OUTER_PACK),
        Map.entry("strip", Form.OUTER_PACK), Map.entry("carton", Form.OUTER_PACK),
        Map.entry("etui", Form.OUTER_PACK), Map.entry("estuche", Form.OUTER_PACK),
        Map.entry(PACKET, Form.OUTER_PACK), Map.entry("paquete", Form.OUTER_PACK),
        Map.entry("pack", Form.OUTER_PACK), Map.entry("packet", Form.OUTER_PACK),
        Map.entry("sirop", Form.LIQUID_PREPARATION), Map.entry("syrup", Form.LIQUID_PREPARATION),
        Map.entry("jarabe", Form.LIQUID_PREPARATION), Map.entry("suspension", Form.LIQUID_PREPARATION),
        Map.entry("suspension buvable", Form.LIQUID_PREPARATION), Map.entry("solution", Form.LIQUID_PREPARATION),
        Map.entry("solution buvable", Form.LIQUID_PREPARATION), Map.entry("solucion", Form.LIQUID_PREPARATION),
        Map.entry("elixir", Form.LIQUID_PREPARATION),
        Map.entry("goutte", Form.DOSE_MEASURE), Map.entry("gota", Form.DOSE_MEASURE),
        Map.entry("drop", Form.DOSE_MEASURE), Map.entry("cuillere", Form.DOSE_MEASURE),
        Map.entry("cuillere a cafe", Form.DOSE_MEASURE), Map.entry("cuillere a soupe", Form.DOSE_MEASURE),
        Map.entry("cuchara", Form.DOSE_MEASURE), Map.entry("cucharada", Form.DOSE_MEASURE),
        Map.entry("spoon", Form.DOSE_MEASURE), Map.entry("teaspoon", Form.DOSE_MEASURE),
        Map.entry("ml", Form.MEASURED), Map.entry("l", Form.MEASURED), Map.entry("cl", Form.MEASURED),
        Map.entry("dl", Form.MEASURED), Map.entry("g", Form.MEASURED), Map.entry("mg", Form.MEASURED),
        Map.entry("kg", Form.MEASURED), Map.entry("mcg", Form.MEASURED), Map.entry("ug", Form.MEASURED),
        Map.entry("ui", Form.MEASURED), Map.entry("iu", Form.MEASURED));

    /** R116-P5-03: the same pack or the same dose in another language or as an abbreviation. */
    private static final Map<String, String> SAME_WORD = Map.ofEntries(
        Map.entry("cp", TABLET), Map.entry("cpr", TABLET), Map.entry("tab", TABLET), Map.entry("tablet", TABLET),
        Map.entry("comprimido", TABLET), Map.entry("capsule", CAPSULE), Map.entry("caps", CAPSULE),
        Map.entry("cap", CAPSULE), Map.entry("capsula", CAPSULE), Map.entry("suppository", SUPPOSITORY),
        Map.entry("suppositorie", SUPPOSITORY), Map.entry("supositorio", SUPPOSITORY),
        Map.entry("ovulo", OVULE), Map.entry("pessaire", OVULE), Map.entry("pessary", OVULE),
        Map.entry("pessarie", OVULE), Map.entry("pesario", OVULE), Map.entry("blister", BLISTER),
        Map.entry("strip", BLISTER), Map.entry("box", BOX), Map.entry("boxe", BOX), Map.entry("caja", BOX),
        Map.entry("estuche", "etui"), Map.entry("paquete", PACKET), Map.entry("pack", PACKET),
        Map.entry("packet", PACKET), Map.entry("sobre", SACHET), Map.entry("ampule", AMPOULE),
        Map.entry("ampolla", AMPOULE), Map.entry("amp", AMPOULE), Map.entry("bottle", BOTTLE),
        Map.entry("frasco", BOTTLE), Map.entry("vial", BOTTLE),
        // Review of #1786: a container said in Spanish or English is the same container (« tubo de 10 comprimidos »).
        Map.entry("tubo", TUBE), Map.entry("bag", BAG), Map.entry("bolsa", BAG),
        Map.entry("syringe", SYRINGE), Map.entry("jeringa", SYRINGE), Map.entry("jar", JAR),
        Map.entry("tarro", JAR));

    /** R116-P5-03: how a tablet or capsule is made; it is still counted one by one (« comprimé pelliculé »). */
    private static final Set<String> SOLID_QUALIFIERS = Set.of("pellicule", "secable", "effervescent", "dispersible",
        "orodispersible", "enrobe", "gastroresistant", "film", "coated", "scored", "recubierto", "efervescente",
        "dispersable");

    /**
     * Solid doses given by another route than the mouth, by their one name ({@link #canonical}): a sachet never
     * stands in for one, nor the reverse. S1777-3: nor does a tablet or a capsule. An order in « comprimé » was
     * accepted against stock counted in « suppositoire » or « ovule », because both are solid doses; such a dose
     * fits only the same one ({@link #notSwallowed}). Each with the route it is given by when the unit names none:
     * a suppository is rectal, an ovule or a pessary vaginal.
     */
    private static final Map<String, String> NOT_SWALLOWED = Map.of(SUPPOSITORY, "rectal", OVULE, "vaginal");

    /**
     * S1777-3: the words that say a tablet or a capsule is not swallowed (« comprimé vaginal », « rectal capsule »,
     * « cápsula vaginal »), as their singular reads ({@link #singularWords}), with the route each one names.
     */
    private static final Map<String, String> ROUTE_WORDS = Map.of("vaginal", "vaginal", "vaginale", "vaginal",
        "vaginau", "vaginal", "gynecologique", "vaginal", "rectal", "rectal", "rectale", "rectal",
        "rectau", "rectal");

    /** The most units one pack may hold, as {@code InventoryService#setPackSize} accepts it. */
    private static final int MAX_UNITS_IN_PACK = 10_000;

    private DispenseUnitForms() {
    }

    /**
     * THE unit check of a fill (R116-P5-03): the lot is counted in what the ORDER is written in and in what the fill
     * says it takes. Comparing the fill's typed unit alone let « 10 plaquettes » leave for an order of 10 tablets.
     * The refusal says what to do: set the pack size, record the substitution, or have the order changed.
     */
    public static void requireLotFor(String orderUnit, String fillUnit, InventoryItem item,
                                     boolean recordedSubstitution) {
        for (String unit : new String[] {orderUnit, fillUnit}) {
            requireLotCounts(unit, item, recordedSubstitution);
        }
    }

    private static void requireLotCounts(String unit, InventoryItem item, boolean recordedSubstitution) {
        String lotUnit = item.getUnit();
        if (substitutes(unit, item)) {
            if (!recordedSubstitution) {
                throw new FieldBusinessException("substitutionReason", "pharmacy.dispense.unitSubstitution",
                    unit.trim(), lotUnit.trim());
            }
            return;
        }
        PackStanding pack = packStanding(unit, item);
        if (pack != null) {
            throw new FieldBusinessException("stockLotId", pack == PackStanding.CONTROLLED
                ? "pharmacy.dispense.unitPackControlled" : "pharmacy.dispense.unitPack", unit.trim(), lotUnit.trim());
        }
        requireCompatible(unit, lotUnit);
    }

    /**
     * R116-P5-03: how many of the item's units one pack of the order holds, for an order written in the pack the
     * item was converted from (« 3 plaquettes » once the stock counts tablets); null for any other order. The item's
     * own conversion says it, so the pack must be that one: a box is not a blister, a pack said to hold 14 is not
     * the pack of 10, and an order with no quantity of its own has no packs to count.
     */
    public static Integer unitsPerOrderedPack(Prescription order, InventoryItem item) {
        return order.getQuantity() == null ? null : unitsPerPackNamed(order.getQuantityUnit(), item);
    }

    /** How many of the item's units {@code unit} holds when it names the pack the item was converted from, or null. */
    static Integer unitsPerPackNamed(String unit, InventoryItem item) {
        String converted = item.getPackUnit();
        if (unit == null || unit.isBlank() || converted == null || converted.isBlank()
            || fits(unit, item.getUnit()) || ControlledStockWitness.isControlled(item)) {
            return null;
        }
        Integer perPack = item.getUnitsPerPack();
        if (perPack == null) {
            perPack = isPackOfOne(converted, item.getUnit(), item.getMedicationCatalogItem()) ? 1 : 0;
        }
        if (contradictsLabel(converted, item.getUnit(), perPack)) {
            // A pack recorded with a size its own label denies counts nothing, however the order names it.
            return null;
        }
        PackUnit named = packUnit(unit);
        PackUnit pack = packUnit(converted);
        return perPack > 0 && canonical(named.name()).equals(canonical(pack.name()))
            && holdsAsConverted(unit, named, pack, perPack, item.getUnit()) ? perPack : null;
    }

    /** Whether what the order's pack says it holds, if anything, is what the conversion recorded. */
    private static boolean holdsAsConverted(String unit, PackUnit named, PackUnit pack, int perPack, String itemUnit) {
        if (named.contents() == null) {
            return true;
        }
        // The same label is no proof: « boîte de 10 comprimés » once recorded as 12 would give 12 for 10.
        if (contradictsLabel(unit, itemUnit, perPack)) {
            return false;
        }
        String held = heldBy(named);
        return samePack(named, pack) || (unitsInPack(unit).filter(units -> units == perPack).isPresent()
            && (held.isEmpty() || namesTheUnit(held, itemUnit)));
    }

    /**
     * Whether {@code packUnit} says it holds another number of {@code unit} than {@code perPack}: « boîte de 10
     * comprimés » said to hold 12 tablets. A pack that names something else (« boîte de 5 flacons », counted in
     * tablets) or whose number may count inner packs says nothing about it.
     */
    public static boolean contradictsLabel(String packUnit, String unit, int perPack) {
        PackUnit pack = packUnit(packUnit);
        if (pack.contents() == null) {
            return false;
        }
        String held = heldBy(pack);
        return (held.isEmpty() ? formOf(unit) != Form.OUTER_PACK : namesTheUnit(held, unit))
            && unitsInPack(packUnit).filter(units -> units != perPack).isPresent();
    }

    /**
     * S1777-4: whether two units name the same pack: the same word (« blister » and « plaquette », case, accents and
     * plurals aside) and, when both say what they hold, the same number of the same thing. « plaquette » names « plaquette de 10
     * comprimés »; « boîte » does not, nor does « plaquette de 14 comprimés ».
     */
    public static boolean namesSamePack(String a, String b) {
        PackUnit one = packUnit(a);
        PackUnit other = packUnit(b);
        if (!canonical(one.name()).equals(canonical(other.name()))) {
            return false;
        }
        if (one.contents() == null || other.contents() == null) {
            return true;
        }
        // « plaquette de 10 » and « plaquette de 10 comprimés »: the same number, and the same thing when both say it.
        String held = heldBy(one);
        String otherHeld = heldBy(other);
        String amount = one.contents().split(" ", 2)[0];
        return amount.equals(other.contents().split(" ", 2)[0])
            && (held.isEmpty() || otherHeld.isEmpty() || holdTheSame(held, otherHeld));
    }

    /**
     * Whether two packs hold the same thing. A dose is read as a dose, not word for word: « comprimés pelliculés »
     * and « film-coated tablets » are the same tablet ({@link #sameDose}), a vaginal tablet is not. Anything else
     * by its one name in the three languages.
     */
    private static boolean holdTheSame(String held, String otherHeld) {
        if (formOf(held) == Form.SOLID_DOSE || formOf(otherHeld) == Form.SOLID_DOSE) {
            return sameDose(held, otherHeld);
        }
        return canonicalWords(held).equals(canonicalWords(otherHeld));
    }

    /**
     * S1777-4: whether a unit names a pack: a box, a blister, a bottle or another container, or anything said with
     * its contents (« pot de 30 gélules »). A placeholder (« UNIT », « unité ») or a dose names none.
     */
    public static boolean namesAPack(String unit) {
        if (unit == null || unit.isBlank()) {
            return false;
        }
        PackUnit pack = packUnit(unit);
        Form form = formOf(pack.name());
        return pack.contents() != null || form == Form.OUTER_PACK || form == Form.CONTAINER;
    }

    /**
     * Whether {@code packUnit} says it holds another dose or container than {@code unit}: a « boîte de 10 gélules »
     * is never recounted in tablets, nor 10 ampoules in vials. A « boîte de 5 flacons » may be recounted in the
     * tablets its bottles hold, and a word no group knows says nothing.
     */
    public static boolean holdsSomethingElse(String packUnit, String unit) {
        PackUnit pack = packUnit(packUnit);
        Form counted = formOf(unit);
        if (pack.contents() == null || counted == null) {
            return false;
        }
        Form held = formOf(heldBy(pack));
        return (held == Form.SOLID_DOSE || (held == Form.CONTAINER && counted == Form.CONTAINER))
            && !namesTheUnit(heldBy(pack), unit);
    }

    /** Whether what a pack says it holds is {@code unit} itself: a tablet is no capsule, an ampoule is no vial. */
    private static boolean namesTheUnit(String held, String unit) {
        return formOf(held) == Form.SOLID_DOSE ? sameDose(held, unit)
            : canonical(key(held)).equals(canonical(key(unit)));
    }

    /**
     * Whether {@code packUnit} may hold a single {@code unit}: an outer pack around one ampoule, vial or other
     * container, that does not say it holds several. Never a bare pack of tablets or capsules: a blister taken for
     * one tablet would turn 20 blisters into 20 tablets at the price of a blister. A label that says one (« boîte de
     * 1 ampoule ») is taken at its word.
     */
    public static boolean isPackOfOne(String packUnit, String unit, MedicationCatalogItem product) {
        DosageForm form = product == null ? null : DosageForm.of(product.getForm());
        PackUnit pack = packUnit(packUnit);
        if (pack.contents() != null) {
            return namesTheUnit(heldBy(pack), unit) && unitsInPack(packUnit).filter(units -> units == 1).isPresent();
        }
        return formOf(pack.name()) == Form.OUTER_PACK
            && formOf(unit) == Form.CONTAINER && packUnit(unit).contents() == null
            && !SACHET.equals(canonical(key(unit)))
            && (form == null || !SOLID_PRODUCTS.contains(form));
    }

    /** R116-P5-03: a lot counted in packs of the order's unit: whether its pack size may be set. */
    public enum PackStanding {
        /** The pharmacist sets the item's pack size, once; the stock is then counted in the order's unit. */
        SIZE_NEEDED,
        /** A controlled substance is kept as received: the order is written in the unit the stock is counted in. */
        CONTROLLED
    }

    /** How {@code item}, counted in packs of {@code orderUnit}, is brought to that unit; null when it is no such pack. */
    public static PackStanding packStanding(String orderUnit, InventoryItem item) {
        MedicationCatalogItem product = item.getMedicationCatalogItem();
        if (ControlledStockWitness.isControlled(item) && SACHET.equals(canonical(packUnit(item.getUnit()).name()))
            && isSingleDoseSubstitute(orderUnit, item.getUnit())) {
            // Never a substitute (substitutes()), nor recounted: the order names the sachet itself.
            return PackStanding.CONTROLLED;
        }
        if (item.getUnitsPerPack() != null
            || !isPackOfOrderUnit(orderUnit, item.getUnit(), product == null ? null : product.getForm())) {
            return null;
        }
        return ControlledStockWitness.isControlled(item) ? PackStanding.CONTROLLED : PackStanding.SIZE_NEEDED;
    }

    /**
     * Whether {@code lotUnit} names a pack that holds the order's unit: « plaquette », « boîte de 24 » or « flacon de
     * 100 comprimés » against « comprimé », « boîte de 10 ampoules » against « ampoule ». A bare bottle is one only
     * when the product itself is a tablet or a capsule. Never a pack of something else, nor a measured amount.
     */
    static boolean isPackOfOrderUnit(String orderUnit, String lotUnit, String productForm) {
        if (fits(orderUnit, lotUnit) || packUnit(orderUnit).contents() != null) {
            return false;
        }
        Form order = formOf(orderUnit);
        DosageForm product = DosageForm.of(productForm);
        boolean solidProduct = product != null && SOLID_PRODUCTS.contains(product);
        if ((order != Form.SOLID_DOSE && order != Form.CONTAINER)
            || (order == Form.SOLID_DOSE && product != null && (!solidProduct || namesAnotherDose(orderUnit, product)))) {
            return false;
        }
        PackUnit lot = packUnit(lotUnit);
        Form pack = formOf(lot.name());
        // A bare box of tablets holds no sachet: an order wrongly written in sachets never recounts it as such.
        boolean holdsUnsaid = (pack == Form.OUTER_PACK && (order == Form.SOLID_DOSE || !solidProduct))
            // A bare sachet is one dose (isSingleDoseSubstitute), never also a pack of tablets to recount.
            || (pack == Form.CONTAINER && order == Form.SOLID_DOSE && solidProduct
                && !SACHET.equals(canonical(lot.name())));
        String held = lot.contents() == null ? "" : heldBy(lot);
        if (held.isEmpty()) {
            return holdsUnsaid;
        }
        Form heldForm = formOf(held);
        if (heldForm == Form.OUTER_PACK) {
            // A box of blisters says nothing of what a blister holds: the product decides, as for a bare box.
            return pack == Form.OUTER_PACK && holdsUnsaid;
        }
        return namesTheUnit(held, orderUnit);
    }

    /**
     * Whether two units name the same solid dose (« cp » and « comprimé pelliculé »). A tablet may stand in for a
     * capsule when it is dispensed, with its reason; a pack of capsules is never counted as tablets.
     */
    private static boolean sameDose(String a, String b) {
        String dose = doseWord(a);
        return dose != null && dose.equals(doseWord(b)) && Objects.equals(notSwallowed(a), notSwallowed(b));
    }

    /**
     * S1777-3: what a solid dose that is not swallowed is, or null for one taken by mouth: the dose and its route.
     * The route is the one the unit names (« suppositoire vaginal », « rectal capsule »); a suppository, an ovule or
     * a pessary that names none has its usual one, so « suppositoire » is « suppositoire rectal » and never a
     * « suppositoire vaginal ». Two solid doses fit only when this is the same for both.
     */
    private static String notSwallowed(String unit) {
        String dose = doseWord(unit);
        if (dose == null) {
            return null;
        }
        String route = Arrays.stream(singularWords(key(unit)).split(" ")).map(ROUTE_WORDS::get)
            .filter(Objects::nonNull).findFirst().orElse(NOT_SWALLOWED.get(dose));
        return route == null ? null : dose + " " + route;
    }

    /** The one word of a unit that names a solid dose (« comprime », « gelule »), or null. */
    private static String doseWord(String unit) {
        return Arrays.stream(singularWords(key(unit)).split(" ")).filter(word -> FORMS.get(word) == Form.SOLID_DOSE)
            .map(DispenseUnitForms::canonical).findFirst().orElse(null);
    }

    /** Whether the unit names a tablet, a capsule or a suppository while the product is another of the three. */
    private static boolean namesAnotherDose(String unit, DosageForm product) {
        String dose = doseWord(unit);
        return dose != null && (DOSE_OF_PRODUCT.containsValue(dose) || NOT_SWALLOWED.containsKey(dose))
            && !dose.equals(DOSE_OF_PRODUCT.get(product));
    }

    /** How many units {@code lotUnit} says one pack holds (« plaquette de 10 comprimés » is 10), when it says so. */
    public static Optional<Integer> unitsInPack(String lotUnit) {
        PackUnit lot = packUnit(lotUnit);
        if (lot.contents() == null || formOf(heldBy(lot)) == Form.OUTER_PACK) {
            return Optional.empty();
        }
        String amount = lot.contents().split(" ", 2)[0];
        if (amount.isEmpty() || amount.length() > 5 || !amount.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return Optional.empty();
        }
        int units = Integer.parseInt(amount);
        return units >= 1 && units <= MAX_UNITS_IN_PACK ? Optional.of(units) : Optional.empty();
    }

    /** What a pack's contents name, without how many: « 10 comprime » is « comprime », « 24 » is empty. */
    private static String heldBy(PackUnit pack) {
        String contents = pack.contents();
        int at = 0;
        while (at < contents.length() && (Character.isDigit(contents.charAt(at)) || contents.charAt(at) == '.')) {
            at++;
        }
        return contents.substring(at).trim();
    }

    /**
     * Whether one {@code lotUnit} is one dose of another kind than {@code orderUnit} (a sachet for a tablet): it does
     * not fit, and leaves one for one only as a recorded substitution. A bottle, an ampoule or a pack never is.
     */
    public static boolean isSingleDoseSubstitute(String orderUnit, String lotUnit) {
        return !fits(orderUnit, lotUnit) && isSingleDose(orderUnit) && isSingleDose(lotUnit);
    }

    /** As above for a stock item: a controlled substance never replaces another dose, whatever reason is given. */
    public static boolean substitutes(String orderUnit, InventoryItem item) {
        return isSingleDoseSubstitute(orderUnit, item.getUnit()) && !ControlledStockWitness.isControlled(item);
    }

    private static boolean isSingleDose(String unit) {
        return packUnit(unit).contents() == null
            && ((formOf(unit) == Form.SOLID_DOSE && notSwallowed(unit) == null)
                || SACHET.equals(canonical(singularWords(key(unit)))));
    }

    /** One word for the same thing: « cp » and « tablet » are « comprime », « box » is « boite ». */
    private static String canonical(String word) {
        String one = singularWords(word);
        return SAME_WORD.getOrDefault(one, one);
    }

    /**
     * Refuses a fill whose unit names another kind of thing than the lot's
     * unit, and a unit no group knows unless it is the lot's own unit. A blank
     * unit on either side leaves nothing to compare (the fill's unit is
     * required before this, QA D1141).
     */
    public static void requireCompatible(String fillUnit, String lotUnit) {
        if (!fits(fillUnit, lotUnit)) {
            throw new FieldBusinessException("unit", "pharmacy.dispense.unitMismatch", fillUnit.trim(), lotUnit.trim());
        }
    }

    /**
     * Whether a fill counted in {@code fillUnit} may come from a lot counted in {@code lotUnit}, as the fill decides
     * it: a blank unit on either side leaves nothing to compare. QA D3949: the dispensable-lots read answers this for
     * each lot, so the panel offers exactly the lots the fill accepts.
     */
    public static boolean fits(String fillUnit, String lotUnit) {
        if (fillUnit == null || fillUnit.isBlank() || lotUnit == null || lotUnit.isBlank()) {
            return true;
        }
        return compatible(fillUnit, lotUnit);
    }

    /** Whether a fill counted in {@code fillUnit} may come from a lot counted in {@code lotUnit}. */
    static boolean compatible(String fillUnit, String lotUnit) {
        PackUnit fillPack = packUnit(fillUnit);
        PackUnit lotPack = packUnit(lotUnit);
        if (fillPack.contents() != null || lotPack.contents() != null) {
            return samePack(fillPack, lotPack) || isOneContainerOf(fillPack, lotPack);
        }
        if (key(fillUnit).equals(key(lotUnit))) {
            return true;
        }
        Form fill = formOf(fillUnit);
        Form lot = formOf(lotUnit);
        if (fill == null || lot == null) {
            return false;
        }
        if (fill == Form.OUTER_PACK && lot == Form.OUTER_PACK) {
            // R116-P5-03: a box is not a blister.
            return canonical(key(fillUnit)).equals(canonical(key(lotUnit)));
        }
        if (fill == Form.SOLID_DOSE && lot == Form.SOLID_DOSE) {
            // S1777-3: a suppository, an ovule or a vaginal tablet fits only the same dose; a tablet fits a capsule.
            return Objects.equals(notSwallowed(fillUnit), notSwallowed(lotUnit));
        }
        return fill == lot
            || (fill == Form.LIQUID_PREPARATION && lot == Form.CONTAINER)
            || (fill == Form.CONTAINER && lot == Form.LIQUID_PREPARATION);
    }

    /**
     * R117-D-11: a container that states a measured amount (« flacon de 100 mL », « tube de 30 g ») is one
     * container, not a pack of things to count: an order for the bare container (« 1 flacon ») or for the liquid
     * itself (« sirop ») is filled from it, one for one. A syrup stocked as « flacon de 100 mL » could not be handed
     * over for « 1 flacon ». Never the reverse (an order that states a size against a stock that states none), nor a
     * pack that holds a count (« flacon de 100 comprimés »), nor another container.
     */
    private static boolean isOneContainerOf(PackUnit fill, PackUnit lot) {
        if (fill.contents() != null || !holdsMeasuredAmount(lot)) {
            return false;
        }
        Form ordered = formOf(fill.name());
        return ordered == Form.LIQUID_PREPARATION
            || (ordered == Form.CONTAINER && canonical(fill.name()).equals(canonical(lot.name())));
    }

    /** Whether a unit is a container that states a measured amount: « flacon de 100 mL », never « flacon de 100 ». */
    private static boolean holdsMeasuredAmount(PackUnit pack) {
        return pack.contents() != null && formOf(pack.name()) == Form.CONTAINER
            && formOf(heldBy(pack)) == Form.MEASURED;
    }

    /**
     * R117-D-11: how much of the order's measure one of the item's containers holds, for an order written in a
     * measured amount (« 100 mL ») of stock counted in containers that state it (« flacon de 100 mL »): 100. Null for
     * any other pair, and for another measure than the order's (mL against g, or against L: nothing is converted
     * between measures). The fill is typed in the order's measure and leaves the shelf in whole containers
     * ({@link #containersFor}).
     */
    public static BigDecimal measurePerContainer(String orderUnit, String lotUnit) {
        if (orderUnit == null || orderUnit.isBlank() || lotUnit == null || lotUnit.isBlank()) {
            return null;
        }
        PackUnit order = packUnit(orderUnit);
        PackUnit lot = packUnit(lotUnit);
        if (order.contents() != null || formOf(order.name()) != Form.MEASURED || !holdsMeasuredAmount(lot)
            || !canonical(order.name()).equals(canonical(heldBy(lot)))) {
            return null;
        }
        String amount = lot.contents().split(" ", 2)[0];
        if (amount.isEmpty() || amount.length() > 9) {
            return null;
        }
        try {
            BigDecimal held = new BigDecimal(amount);
            return held.signum() > 0 ? held : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * R117-D-11: the whole containers that give {@code measured} of the order: 150 mL from bottles of 100 mL is 2.
     * A bottle is not opened at the counter, so what is left of the last one leaves with it.
     */
    public static BigDecimal containersFor(BigDecimal measured, BigDecimal perContainer) {
        return measured == null ? null : measured.divide(perContainer, 0, RoundingMode.CEILING);
    }

    /** The whole containers a fill releases, and what they count for on the order, in the order's measure. */
    public record ContainerRelease(BigDecimal containers, BigDecimal credited) {
    }

    /**
     * The one rule of a fill typed in the order's measure from stock counted in containers (review of #1798): a
     * pharmacy sells the bottle as it is, so the whole containers that give {@code measured} leave, and what counts
     * on the order is what leaves the stock: 50 mL typed on an order of 100 mL from bottles of 100 mL is one bottle
     * and the 100 mL of the order (it counted for 50, and a second bottle left for the other 50). The last container
     * may hold more than the order still owes: it completes the order, and counts for what was owed. A controlled
     * substance never leaves above the prescription: empty when its containers would hold more than is owed.
     * {@code owed} null (unknown) counts the fill as typed. The dispense and the stock check both ask here, so
     * « in stock » means « the fill will be accepted ».
     */
    public static java.util.Optional<ContainerRelease> containerRelease(BigDecimal measured, BigDecimal owed,
                                                                         BigDecimal perContainer, boolean controlled) {
        BigDecimal containers = containersFor(measured, perContainer);
        if (containers == null) {
            return java.util.Optional.empty();
        }
        BigDecimal released = containers.multiply(perContainer);
        BigDecimal within = owed != null ? owed : measured;
        if (released.compareTo(within) <= 0) {
            return java.util.Optional.of(new ContainerRelease(containers, released));
        }
        return controlled ? java.util.Optional.empty()
                : java.util.Optional.of(new ContainerRelease(containers, within));
    }

    /** The kind of a unit ("Comprimés" and "comprime" alike), or {@code null} when no group knows it. */
    static Form formOf(String unit) {
        if (unit == null || unit.isBlank()) {
            return null;
        }
        String key = key(unit);
        Form form = FORMS.get(key);
        if (form == null && key.length() > 2 && (key.endsWith("s") || key.endsWith("x"))) {
            form = FORMS.get(key.substring(0, key.length() - 1));
        }
        return form == null && isQualifiedSolid(key) ? Form.SOLID_DOSE : form;
    }

    /** « comprimé pelliculé », « film-coated tablet »: one solid dose and only words saying how it is made. */
    private static boolean isQualifiedSolid(String key) {
        int doses = 0;
        for (String word : singularWords(key).split(" ")) {
            if (FORMS.get(word) == Form.SOLID_DOSE) {
                doses++;
            } else if (!SOLID_QUALIFIERS.contains(word) && !ROUTE_WORDS.containsKey(word)) {
                return false;
            }
        }
        return doses == 1;
    }

    /**
     * QA D3949: a unit with contents fits only the same pack with the same contents. Review F2: a bare pack never
     * fits a pack with contents, either way: what one bare pack holds is not known.
     */
    private static boolean samePack(PackUnit fill, PackUnit lot) {
        return fill.contents() != null && lot.contents() != null
            && canonical(fill.name()).equals(canonical(lot.name()))
            && canonicalWords(fill.contents()).equals(canonicalWords(lot.contents()));
    }

    /** Each word by its one name, so « 10 cp » and « 10 comprime » are the same contents. */
    private static String canonicalWords(String words) {
        return Arrays.stream(words.split(" ")).map(DispenseUnitForms::canonical).collect(Collectors.joining(" "));
    }

    /**
     * Lower-case, accent-free, single-spaced: "Cuillère à café" and "cuillere a cafe" alike. QA D3949: a pack
     * described with its contents is keyed by its pack: "Plaquette de 10 comprimés" is "plaquette" (its contents
     * are compared apart, {@link #samePack}).
     */
    static String key(String unit) {
        String plain = plain(unit);
        String pack = plain.substring(0, packNameEnd(plain)).trim();
        return pack.isEmpty() ? plain : pack;
    }

    /** Lower-case, accent-free, single-spaced; the typographic apostrophe read as « ' ». */
    private static String plain(String unit) {
        String plain = Normalizer.normalize(unit == null ? "" : unit, Normalizer.Form.NFD);
        plain = MARKS.matcher(plain).replaceAll("").toLowerCase(Locale.ROOT).replace("µ", "u").replace('-', ' ')
            .replace('\u2019', '\'').replace("(s)", "s").trim();
        return SPACES.matcher(plain).replaceAll(" ");
    }

    /** The unit's pack name (singular) and, when it states them, its contents (normalised). */
    private static PackUnit packUnit(String unit) {
        String plain = plain(unit);
        int end = packNameEnd(plain);
        String name = plain.substring(0, end).trim();
        if (name.isEmpty() || end >= plain.length()) {
            return new PackUnit(singularWords(plain), null);
        }
        String rest = plain.substring(end).trim();
        if (rest.startsWith("(")) {
            rest = rest.substring(1, rest.endsWith(")") ? rest.length() - 1 : rest.length());
        } else if (rest.startsWith("/")) {
            rest = rest.substring(1);
        } else {
            for (String word : CONTENTS_WORDS) {
                if (rest.startsWith(word)) {
                    rest = rest.substring(word.length());
                    break;
                }
            }
        }
        rest = rest.trim();
        int digits = 0;
        while (digits < rest.length() && (Character.isDigit(rest.charAt(digits))
            || ((rest.charAt(digits) == ',' || rest.charAt(digits) == '.') && digits + 1 < rest.length()
                && Character.isDigit(rest.charAt(digits + 1))))) {
            digits++;
        }
        String amount = rest.substring(0, digits).replace(',', '.');
        String what = singularWords(rest.substring(digits).trim());
        return new PackUnit(singularWords(name), (amount + " " + what).trim());
    }

    /** Each word without a plural « s » or « x » (« boîtes » is « boite »); a known unit (« box ») is kept whole. */
    private static String singularWords(String words) {
        StringBuilder out = new StringBuilder();
        for (String word : words.split(" ")) {
            if (word.isEmpty()) {
                continue;
            }
            String one = word.length() > 2 && !FORMS.containsKey(word) && (word.endsWith("s") || word.endsWith("x"))
                ? word.substring(0, word.length() - 1) : word;
            if (out.length() > 0) {
                out.append(' ');
            }
            out.append(one);
        }
        return out.toString();
    }

    /**
     * QA D3949: where a pack's own name ends in a single-spaced unit, before what it holds: « (10 cp) », « /10 »,
     * or a word « de », « d' », « of », « con », « x » followed by a number. The whole unit when nothing follows the
     * name. One pass over the words (no backtracking pattern on a typed value).
     */
    private static int packNameEnd(String plain) {
        int end = plain.length();
        int paren = plain.indexOf('(');
        if (paren >= 0) {
            end = paren;
        }
        int slash = plain.indexOf('/');
        if (slash >= 0 && slash < end && startsWithDigit(plain, slash + 1)) {
            end = slash;
        }
        int wordStart = plain.indexOf(' ') + 1;
        while (wordStart > 0 && wordStart < end) {
            if (introducesContents(plain, wordStart)) {
                return wordStart - 1;
            }
            wordStart = plain.indexOf(' ', wordStart) + 1;
        }
        return end;
    }

    /** Whether the word at {@code at} is « de », « d' », « of », « con » or « x » followed by a number. */
    private static boolean introducesContents(String plain, int at) {
        for (String word : CONTENTS_WORDS) {
            if (plain.startsWith(word, at) && startsWithDigit(plain, at + word.length())) {
                return true;
            }
        }
        return false;
    }

    /** Whether a digit comes at {@code at}, after at most one space. */
    private static boolean startsWithDigit(String plain, int at) {
        int i = at < plain.length() && plain.charAt(at) == ' ' ? at + 1 : at;
        return i < plain.length() && Character.isDigit(plain.charAt(i));
    }
}
