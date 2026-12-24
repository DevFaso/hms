package com.example.hms.service.pharmacy;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.Prescription;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.InventoryItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** QA D1163 / D1192 (rounds 21 and 22): a fill's unit names the same kind of thing as the lot's. */
class DispenseUnitFormsTest {

    @ParameterizedTest(name = "{0} from a {1} lot is refused")
    @CsvSource({"flacon, comprimé", "flacon, gélule", "Flacons, tablet", "ml, comprimés", "comprimé, flacon",
        // QA D1192 (round 22): the liquid forms the re-test typed, from a tablet lot.
        "sirop, comprimé", "gouttes, comprimé", "Sirop, Comprimés", "suspension, gélule", "jarabe, comprimido",
        "gotas, tablet", "cuillère à café, comprimé", "sirop, ml", "gouttes, flacon",
        // An unknown unit is never accepted across another unit (round 21 accepted "boîte" from a tablet lot:
        // changed assertion, the class of D1192).
        "unité, comprimé", "comprimé, unité", "dose, flacon", "boîte, comprimé"})
    void anotherKindOfUnitIsRefused(String fill, String lot) {
        assertThatThrownBy(() -> DispenseUnitForms.requireCompatible(fill, lot))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("pharmacy.dispense.unitMismatch");
    }

    @ParameterizedTest(name = "{0} from a {1} lot is accepted")
    @CsvSource({"comprimé, tablet", "cp, Comprimés", "gélule, comprimé", "flacon, bottle", "ml, mL",
        "'', comprimé", "comprimé, ''", "sirop, flacon", "flacon, sirop", "Sirop, sirops", "gouttes, goutte",
        "unité, Unité", "boîte, boîtes", "Cuillère à café, cuillere-a-cafe"})
    void theSameKindOrTheLotsOwnUnitIsAccepted(String fill, String lot) {
        assertThatCode(() -> DispenseUnitForms.requireCompatible(fill, lot)).doesNotThrowAnyException();
    }

    /**
     * QA D3949 (r77), review F1: a pack with contents fits only the same pack with the same contents, whatever the
     * case, accents, plurals, spacing or typographic apostrophe.
     */
    @ParameterizedTest(name = "{0} from a {1} lot is accepted")
    @CsvSource({"plaquette de 10 comprimés, Plaquettes de 10 comprimés", "boîte de 24 comprimés, Boites de 24 comprimes",
        "flacon de 100 ml, flacon de 100ml", "flacon de 100 ml, Flacons  de 100 mL", "box of 20 tablets, box of 20 tablet",
        "blister (10 cp), blisters (10 cp)", "plaquette x10, plaquette x 10", "plaquette/10, plaquettes / 10",
        "pot d’30 gélules, pot de 30 gélules", "'flacon de 2,5 ml', flacon de 2.5 ml"})
    void theSamePackWithTheSameContentsFits(String fill, String lot) {
        assertThatCode(() -> DispenseUnitForms.requireCompatible(fill, lot)).doesNotThrowAnyException();
        assertThat(DispenseUnitForms.fits(fill, lot)).isTrue();
    }

    /**
     * Review F1: packs of another size, another pack, another family, or a pack against its contents are refused
     * (develop refused all of these).
     */
    @ParameterizedTest(name = "{0} from a {1} lot is refused")
    @CsvSource({"boîte de 24 comprimés, boîte de 12 comprimés", "flacon de 100 ml, flacon de 250 ml",
        "plaquette de 10 comprimés, sirop", "sirop, plaquette de 10 comprimés", "plaquette de 10 comprimés, flacon",
        "flacon, plaquette de 10 comprimés", "plaquette de 10 comprimés, boîte de 10 comprimés",
        "plaquette de 10 comprimés, plaquette de 10 gélules", "comprimé, plaquette de 10 comprimés",
        "plaquette de 10 comprimés, comprimé", "ml, flacon de 100 ml", "gouttes, flacon de 20 ml",
        "dose, pot de 30 gélules", "blister (10 cp), blister (20 cp)"})
    void anotherPackOrAnotherSizeIsRefused(String fill, String lot) {
        assertThat(DispenseUnitForms.fits(fill, lot)).isFalse();
        assertThatThrownBy(() -> DispenseUnitForms.requireCompatible(fill, lot))
            .isInstanceOf(BusinessException.class);
    }

    /**
     * Review F2: a bare pack never fits a pack with contents, either way, whatever the item's units per pack (which
     * counts units per pack, not what one unit holds). A plaquette of 30 took an order for « 1 plaquette de 10 ».
     */
    @ParameterizedTest(name = "{0} from a {1} lot is refused")
    @CsvSource({"plaquette, plaquette de 10 comprimés", "plaquette de 10 comprimés, plaquette",
        "Plaquettes, plaquette de 10 comprimés", "plaquette de 10 comprimés, Plaquettes", "boîte, boîte de 24 comprimés",
        "boîte de 24 comprimés, boîte", "flacon de 100 ml, flacon", "flacon, flacon de 100 comprimés",
        "flacon, flacon de 100", "tube de 30 g, tube", "pot, pot de 30 gélules", "blister, blister (10 cp)"})
    void aBarePackNeverFitsAPackWithContents(String fill, String lot) {
        assertThat(DispenseUnitForms.fits(fill, lot)).isFalse();
        assertThatThrownBy(() -> DispenseUnitForms.requireCompatible(fill, lot))
            .isInstanceOf(BusinessException.class);
    }

    /**
     * R117-D-11 (changed assertion: « flacon » and « sirop » against « flacon de 100 ml » were refused): a container
     * that states a measured amount is one container. The order for the bare container, in any of the three
     * languages, or for the liquid itself is filled from it; another container, a tablet or a dose measure is not.
     */
    @ParameterizedTest(name = "{0} from a {1} lot is accepted")
    @CsvSource({"flacon, flacon de 100 mL", "Flacons, flacon de 100 ml", "bottle, flacon de 100 mL",
        "frasco, flacon de 60 ml", "sirop, flacon de 100 ml", "suspension, flacon de 60 mL", "tube, tube de 30 g",
        "tubo, tube de 30 g", "ampoule, ampoule de 2 ml", "sachet, sachet de 5 g", "poche, poche de 500 ml"})
    void aContainerOfAMeasuredAmountIsOneContainer(String fill, String lot) {
        assertThat(DispenseUnitForms.fits(fill, lot)).isTrue();
        assertThatCode(() -> DispenseUnitForms.requireCompatible(fill, lot)).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0} from a {1} lot is refused")
    @CsvSource({"ampoule, flacon de 100 ml", "tube, flacon de 100 ml", "comprimé, flacon de 100 ml",
        "gouttes, flacon de 20 ml", "plaquette, flacon de 100 ml", "boîte, tube de 30 g", "unité, flacon de 100 ml"})
    void anotherContainerIsNotThatContainer(String fill, String lot) {
        assertThat(DispenseUnitForms.fits(fill, lot)).isFalse();
    }

    /** R117-D-11: an order in mL of stock in bottles that state their volume: how much one bottle gives. */
    @ParameterizedTest(name = "{0} ordered, stock in {1}: {2} per container")
    @CsvSource({"mL, flacon de 100 mL, 100", "ml, Flacons de 60ml, 60", "ML, 'flacon de 2,5 ml', 2.5",
        "g, tube de 30 g, 30", "ml, ampoule (2 ml), 2"})
    void theMeasureOneContainerHolds(String orderUnit, String lotUnit, String held) {
        assertThat(DispenseUnitForms.measurePerContainer(orderUnit, lotUnit)).isEqualByComparingTo(held);
    }

    @ParameterizedTest(name = "{0} ordered, stock in {1}: nothing to convert")
    @CsvSource({"mL, flacon", "mL, flacon de 100 comprimés", "mL, tube de 30 g", "l, flacon de 100 ml",
        "flacon, flacon de 100 ml", "comprimé, flacon de 100 ml", "mL, mL", "mL, boîte de 10 ml", "mL, flacon de 0 ml",
        "'', flacon de 100 ml"})
    void noMeasurePerContainerForAnyOtherPair(String orderUnit, String lotUnit) {
        assertThat(DispenseUnitForms.measurePerContainer(orderUnit, lotUnit)).isNull();
    }

    /** R117-D-11: a bottle is not opened at the counter: 150 mL from bottles of 100 mL is 2 bottles. */
    @ParameterizedTest(name = "{0} from containers of {1}: {2}")
    @CsvSource({"100, 100, 1", "150, 100, 2", "5, 100, 1", "200, 100, 2", "7.5, 2.5, 3", "201, 100, 3"})
    void wholeContainersGiveTheMeasure(String measured, String perContainer, String containers) {
        assertThat(DispenseUnitForms.containersFor(new java.math.BigDecimal(measured),
            new java.math.BigDecimal(perContainer))).isEqualByComparingTo(containers);
    }

    /**
     * Review of #1786: a container said in Spanish or English is the same container, so a pack converted as « tube
     * de 10 comprimés » is found again under « tubo de 10 comprimidos », and a pack names the same pack.
     */
    @ParameterizedTest(name = "{0} is {1}")
    @CsvSource({"tubo de 10 comprimidos, tube de 10 comprimés", "tubos, tube", "bag of 500 ml, poche de 500 ml",
        "bolsa, poche", "syringe, seringue", "jeringas, seringue", "jar of 30 capsules, pot de 30 gélules",
        "tarro, pot", "boîte de 10 seringues, box of 10 syringes", "caja de 5 tubos, boîte de 5 tubes",
        "frasco, flacon", "ampolla, ampoule", "sobre, sachet", "estuche, étui", "paquete, paquet"})
    void aContainerIsTheSameInTheThreeLanguages(String one, String other) {
        assertThat(DispenseUnitForms.namesSamePack(one, other)).isTrue();
        assertThat(DispenseUnitForms.fits(one, other)).isTrue();
    }

    @Test
    void aPackConvertedAsATubeIsFoundUnderItsSpanishName() {
        InventoryItem item = new InventoryItem();
        item.setUnit("comprimé");
        item.setPackUnit("tube de 10 comprimés");
        item.setUnitsPerPack(10);
        assertThat(DispenseUnitForms.unitsPerPackNamed("tubo de 10 comprimidos", item)).isEqualTo(10);
        assertThat(DispenseUnitForms.unitsPerPackNamed("tubo", item)).isEqualTo(10);
        assertThat(DispenseUnitForms.unitsPerPackNamed("frasco", item)).isNull();
    }

    @ParameterizedTest(name = "\"{0}\" reads as \"{1}\"")
    @CsvSource({"Plaquette de 10 comprimés, plaquette", "Cuillère à café, cuillere a cafe", "solution buvable, solution buvable",
        "(10 cp), (10 cp)", "boîte  de 24, boite", "flacon de, flacon de", "pot d’30 gélules, pot"})
    void theKeyOfAUnit(String unit, String key) {
        assertThat(DispenseUnitForms.key(unit)).isEqualTo(key);
    }

    /** A long typed unit is read in one pass (no backtracking pattern on a typed value). */
    @Test
    void aLongTypedUnitIsReadQuickly() {
        String[] longUnits = {"' ".repeat(5000), "' x0".repeat(5000), "de ".repeat(5000) + "x", "(".repeat(5000)};
        long start = System.nanoTime();
        for (String unit : longUnits) {
            DispenseUnitForms.fits(unit, "plaquette de 10 comprimés");
        }
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(500);
    }

    /** R116-P5-03: a count of packs never stands for a count of what is in them: 10 ampoules are not 10 boxes. */
    @Test
    void anOuterPackNeverCountsAsWhatItHolds() {
        List<String> packs = List.of("boîte", "Boîtes", "box", "boxes", "caja", "plaquette", "blister", "strip", "carton",
            "étui", "paquet", "pack", "boîte de 10 ampoules", "plaquette de 10 comprimés");
        List<String> units = List.of("ampoule", "flacon", "vial", "sachet", "tube", "seringue", "poche", "comprimé",
            "gélule", "suppositoire", "sirop", "ml");
        List<String> wrong = new ArrayList<>();
        for (String pack : packs) {
            for (String unit : units) {
                if (DispenseUnitForms.fits(unit, pack) || DispenseUnitForms.fits(pack, unit)
                    || DispenseUnitForms.isSingleDoseSubstitute(unit, pack)) {
                    wrong.add(unit + " / " + pack);
                }
            }
        }
        assertThat(wrong).isEmpty();
        assertThat(DispenseUnitForms.fits("boîte", "plaquette")).as("a box is not a blister").isFalse();
        assertThat(DispenseUnitForms.fits("box", "boîte")).isTrue();
        assertThat(DispenseUnitForms.fits("blister", "plaquette")).isTrue();
    }

    /** R116-P5-03: the same unit written another way is the same unit. */
    @ParameterizedTest(name = "{0} from a {1} lot is accepted")
    @CsvSource({"comprimé, comprimé(s)", "comprimé, comprimé pelliculé", "comprimés sécables, cp", "comprimé, film-coated tablets",
        "blister (10 cp), plaquette de 10 comprimés", "box of 20 tablets, boîte de 20 comprimés"})
    void anEquivalentWordingFits(String fill, String lot) {
        assertThat(DispenseUnitForms.fits(fill, lot)).isTrue();
        assertThat(DispenseUnitForms.fits(lot, fill)).isTrue();
    }

    /** A half tablet is not a tablet, and a box named with its tablets is not one either. */
    @ParameterizedTest(name = "{0} from a {1} lot is refused")
    @CsvSource({"demi comprimé, comprimé", "comprimé, boîte comprimés", "comprimé, 1/2 comprimé"})
    void aWordNobodyKnowsIsNotReadAsOneDose(String fill, String lot) {
        assertThat(DispenseUnitForms.fits(fill, lot)).isFalse();
    }

    /** R116-P5-03: the packs the pharmacist may open, and how many units their own name says they hold. */
    @ParameterizedTest(name = "a {1} lot is a pack of {0} (product form {2}), holding {3}")
    @CsvSource({"comprimé, plaquette, TABLET, ", "comprimé, plaquette de 10 comprimés, TABLET, 10", "Comprimés, blister (10 cp), , 10",
        "gélule, boîte de 24, CAPSULE, 24", "comprimé, boîte de 3 plaquettes de 10, TABLET, ",
        "comprimé, flacon de 100 comprimés, TABLET, 100", "comprimé, flacon, TABLET, ", "gélule, pot de 30 gélules, CAPSULE, 30",
        "ampoule, boîte, INJECTION, ", "ampoule, boîte de 10 ampoules, INJECTION, 10", "flacon, boîte de 10 flacons de 1 g, INJECTION, 10",
        "sachet, boîte de 30 sachets, POWDER, 30"})
    void aPackOfTheOrdersUnitIsSaidSo(String order, String lot, String form, Integer holds) {
        assertThat(DispenseUnitForms.fits(order, lot)).isFalse();
        assertThat(DispenseUnitForms.isPackOfOrderUnit(order, lot, form)).isTrue();
        assertThat(DispenseUnitForms.unitsInPack(lot).orElse(null)).isEqualTo(holds);
    }

    @ParameterizedTest(name = "a {1} lot is no pack of {0} (product form {2})")
    @CsvSource({"comprimé, flacon, SYRUP", "comprimé, flacon, ", "comprimé, flacon de 100 ml, TABLET", "comprimé, boîte, INJECTION",
        "comprimé, boîte de 10 ampoules, TABLET", "ampoule, boîte de 10 flacons, INJECTION", "comprimé, sirop, SYRUP",
        "plaquette de 10 comprimés, boîte, TABLET", "comprimé, boîte de 10 gélules, CAPSULE",
        "comprimé, boîte de 10 gélules, ", "gélule, plaquette de 10 comprimés, TABLET", "comprimé, boîte, CAPSULE",
        "comprimé, plaquette, SUPPOSITORY", "comprimé, flacon de 100 gélules, TABLET", "comprimé, comprimé, TABLET", "ml, boîte, SYRUP", "flacon, comprimé, TABLET",
        "sachet, boîte, TABLET", "ampoule, étui, CAPSULE",
        "ampoule, boîte de 3 plaquettes de 10, TABLET", "comprimé, sachet, TABLET"})
    void anythingElseIsNoPackOfIt(String order, String lot, String form) {
        assertThat(DispenseUnitForms.isPackOfOrderUnit(order, lot, form)).isFalse();
    }

    @ParameterizedTest(name = "one {1} for one {0} as a substitution: {2}")
    @CsvSource({"comprimé, sachet, true", "sachets, gélule, true", "comprimé, sobre, true", "comprimé, gélule, false",
        "comprimé, flacon, false", "comprimé, ampoule, false", "comprimé, plaquette, false", "sirop, sachet, false",
        "comprimé, sachet de 5 g, false", "suppositoire, sachet, false", "ovule, sachet, false",
        "sachet, suppositoire, false"})
    void onlyASingleDoseReplacesASingleDose(String order, String lot, boolean expected) {
        assertThat(DispenseUnitForms.isSingleDoseSubstitute(order, lot)).isEqualTo(expected);
    }

    /**
     * S1777-3: a dose that is not swallowed fits only the same dose. An order in « comprimé » was accepted against
     * stock counted in « suppositoire » or « ovule » because all three are solid doses.
     */
    @ParameterizedTest(name = "{0} from a {1} lot is refused")
    @CsvSource({"comprimé, suppositoire", "comprimé, ovule", "suppositoire, comprimé", "ovule, gélule",
        "gélules, Suppositoires", "tablet, suppository", "tablets, suppositories", "capsule, pessary",
        "tablet, pessaries", "comprimido, supositorio", "cápsula, óvulo", "comprimidos, óvulos", "cp, pessaire",
        "suppositoire, ovule", "ovule, suppositoire", "suppository, pessary", "supositorio, óvulo",
        "comprimé, comprimé vaginal", "comprimé vaginal, comprimé", "comprimés, comprimés vaginaux",
        "gélule, capsule vaginale", "tablet, vaginal tablet", "comprimido, comprimido vaginal",
        "gélule, gélule rectale", "capsule, rectal capsule", "comprimé vaginal, gélule rectale",
        "ovule, comprimé vaginal", "comprimé pelliculé, suppositoire", "comprimé gynécologique, comprimé",
        // Review of #1786: a route the unit names is kept for a suppository or an ovule too.
        "vaginal suppository, rectal suppository", "suppositoire vaginal, suppositoire rectal",
        "supositorio vaginal, supositorio rectal", "suppositoire, suppositoire vaginal",
        "suppositoires vaginaux, Suppositoires", "suppository, vaginal suppository", "ovule, ovule rectal",
        "rectal pessary, pessary", "óvulo rectal, óvulo vaginal", "suppositoire vaginal, ovule"})
    void aDoseThatIsNotSwallowedFitsOnlyTheSameDose(String fill, String lot) {
        assertThat(DispenseUnitForms.fits(fill, lot)).isFalse();
        assertThatThrownBy(() -> DispenseUnitForms.requireCompatible(fill, lot))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("pharmacy.dispense.unitMismatch");
        // Nor is one a substitute for the other, with or without a reason.
        assertThat(DispenseUnitForms.isSingleDoseSubstitute(fill, lot)).isFalse();
    }

    /** S1777-3: the same dose in another language, plural or wording still fits; a tablet still fits a capsule. */
    @ParameterizedTest(name = "{0} from a {1} lot is accepted")
    @CsvSource({"suppositoire, Suppositoires", "suppository, suppositoire", "suppositories, supositorio",
        "ovule, Ovules", "óvulo, ovule", "pessary, ovule", "pessaries, pessaire", "pesario, óvulos",
        "comprimé vaginal, comprimés vaginaux", "vaginal tablet, comprimé vaginal", "comprimido vaginal, vaginal tablets",
        "gélule rectale, rectal capsule", "comprimé, gélule", "comprimé pelliculé, cp", "tablet, cápsula",
        // Review of #1786: a unit that names no route has the dose's usual one.
        "suppositoire, suppositoire rectal", "rectal suppository, suppositoires", "supositorio, supositorios rectales",
        "ovule, ovule vaginal", "ovules vaginaux, óvulo", "vaginal pessary, pessaire",
        "suppositoire vaginal, vaginal suppositories"})
    void theSameDoseStillFits(String fill, String lot) {
        assertThat(DispenseUnitForms.fits(fill, lot)).isTrue();
    }

    /** S1777-3: a box of suppositories is no pack of tablets, nor a box of ovules one of suppositories. */
    @ParameterizedTest(name = "a {1} lot is no pack of {0} (product form {2})")
    @CsvSource({"comprimé, boîte de 10 suppositoires, ", "comprimé, boîte de 6 ovules, ", "ovule, boîte, SUPPOSITORY",
        "ovule, boîte de 10 suppositoires, ", "comprimé, boîte de 6 comprimés vaginaux, ", "pessary, box, TABLET"})
    void aPackOfAnotherDoseIsNoPackOfIt(String order, String lot, String form) {
        assertThat(DispenseUnitForms.isPackOfOrderUnit(order, lot, form)).isFalse();
    }

    /** S1777-3: a box of the same dose still is its pack. */
    @ParameterizedTest(name = "a {1} lot is a pack of {0} (product form {2})")
    @CsvSource({"suppositoire, boîte de 10 suppositoires, SUPPOSITORY", "suppositoire, boîte, SUPPOSITORY",
        "ovule, boîte de 6 ovules, ", "comprimé vaginal, boîte de 6 comprimés vaginaux, "})
    void aPackOfTheSameDoseStillIsItsPack(String order, String lot, String form) {
        assertThat(DispenseUnitForms.isPackOfOrderUnit(order, lot, form)).isTrue();
    }

    /** S1777-4: whether two units name the same pack. */
    @ParameterizedTest(name = "« {0} » names the same pack as « {1} »: {2}")
    @CsvSource({"plaquette, plaquette de 10 comprimés, true", "Blisters, plaquette de 10, true",
        "plaquette de 10 cp, plaquette de 10 comprimés, true", "boîte, plaquette de 10, false",
        "plaquette de 14 comprimés, plaquette de 10 comprimés, false", "box, boîte, true", "boîte, flacon, false",
        "plaquette, comprimé, false",
        // Review of #1786: what a pack holds is read as a dose, in any of the three languages and however it is made.
        "box of 10 film-coated tablets, boîte de 10 comprimés pelliculés, true",
        "caja de 10 comprimidos recubiertos, boîte de 10 comprimés pelliculés, true",
        "boîte de 10 comprimés sécables, box of 10 tablets, true", "blíster de 10 cápsulas, plaquette de 10 gélules, true",
        "blister (10 cp), plaquette de 10 comprimés pelliculés, true", "box of 6 suppositories, boîte de 6 suppositoires, true",
        "bottle of 100 tablets, flacon de 100 comprimés, true", "frasco de 100 comprimidos, flacon de 100 comprimés, true",
        "caja de 10 ampollas, boîte de 10 ampoules, true", "box of 10 sachets, caja de 10 sobres, true",
        // The pack, the number, the dose and the route still decide.
        "box of 10 vaginal tablets, boîte de 10 comprimés, false", "boîte de 10 comprimés vaginaux, box of 10 vaginal tablets, true",
        "box of 10 capsules, boîte de 10 comprimés, false", "blister of 10 film-coated tablets, boîte de 10 comprimés pelliculés, false",
        "box of 14 film-coated tablets, boîte de 10 comprimés pelliculés, false",
        "box of 6 vaginal suppositories, boîte de 6 suppositoires, false", "box of 10 ampoules, boîte de 10 flacons, false",
        "box of 10 tablets, boîte de 10 ampoules, false"})
    void whetherTwoUnitsNameTheSamePack(String a, String b, boolean same) {
        assertThat(DispenseUnitForms.namesSamePack(a, b)).isEqualTo(same);
    }

    private static InventoryItem stock(String unit, boolean controlled) {
        MedicationCatalogItem drug = new MedicationCatalogItem();
        drug.setForm("TABLET");
        drug.setControlled(controlled);
        return InventoryItem.builder().unit(unit).medicationCatalogItem(drug).build();
    }

    private static void assertRefused(String key, String field, String order, String fill, InventoryItem item,
                                      boolean substitution) {
        assertThatThrownBy(() -> DispenseUnitForms.requireLotFor(order, fill, item, substitution))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", key).hasFieldOrPropertyWithValue("field", field);
    }

    /** R116-P5-03: each refusal says what to do next, and a substitution never opens a pack. */
    @Test
    void theFillsRefusalSaysTheNextStep() {
        assertRefused("pharmacy.dispense.unitPack", "stockLotId", "comprimé", "comprimé", stock("plaquette", false), true);
        assertRefused("pharmacy.dispense.unitPackControlled", "stockLotId", "comprimé", "comprimé", stock("plaquette", true), true);
        assertRefused("pharmacy.dispense.unitSubstitution", "substitutionReason", "comprimé", "comprimé",
            stock("sachet", false), false);
        assertRefused("pharmacy.dispense.unitMismatch", "unit", "comprimé", "comprimé", stock("ml", false), true);
        assertThatCode(() -> DispenseUnitForms.requireLotFor("comprimé", "comprimé", stock("sachet", false), true))
            .doesNotThrowAnyException();
        assertThatCode(() -> DispenseUnitForms.requireLotFor(null, "comprimé", stock("cp", false), false))
            .doesNotThrowAnyException();
        InventoryItem sized = stock("plaquette", false);
        sized.setUnitsPerPack(10);
        assertRefused("pharmacy.dispense.unitMismatch", "unit", "comprimé", "comprimé", sized, false);
    }

    /** Review of #1777: a controlled substance never replaces another dose, a reason or not. */
    @Test
    void aControlledDoseIsNeverASubstitute() {
        assertThat(DispenseUnitForms.substitutes("comprimé", stock("sachet", false))).isTrue();
        assertThat(DispenseUnitForms.substitutes("comprimé", stock("sachet", true))).isFalse();
        assertRefused("pharmacy.dispense.unitPackControlled", "stockLotId", "comprimé", "comprimé", stock("sachet", true), true);
        assertRefused("pharmacy.dispense.unitMismatch", "unit", "sachet", "sachet", stock("comprimé", true), true);
    }

    private static InventoryItem converted(String unit, String packUnit, Integer perPack, String form) {
        MedicationCatalogItem drug = new MedicationCatalogItem();
        drug.setForm(form);
        return InventoryItem.builder().unit(unit).packUnit(packUnit).unitsPerPack(perPack)
            .medicationCatalogItem(drug).build();
    }

    /** Review of #1777: an order still written in the pack the stock was converted from is read in units. */
    @ParameterizedTest(name = "an order in {0}, stock in {1} from {2} of {3} ({4}): {5}")
    @CsvSource({"plaquette, comprimé, plaquette, 10, TABLET, 10", "Blisters, comprimé, plaquette, 10, TABLET, 10",
        "plaquette de 10 comprimés, comprimé, plaquette, 10, TABLET, 10", "boîte de 24, gélule, boîte, 24, CAPSULE, 24",
        "boîte, comprimé, boîte de 3 plaquettes de 10, 30, TABLET, 30",
        "boîte de 3 plaquettes de 10, comprimé, boîte de 3 plaquettes de 10, 30, TABLET, 30",
        "flacon de 100 comprimés, comprimé, flacon de 100 comprimés, 100, TABLET, 100",
        "boîte, flacon, boîte, , INJECTION, 1",
        "boîte, comprimé, plaquette, 10, TABLET, ", "plaquette de 14 comprimés, comprimé, plaquette, 10, TABLET, ",
        "boîte de 10 ampoules, comprimé, boîte, 10, TABLET, ", "boîte de 10 gélules, comprimé, boîte, 10, TABLET, ",
        "boîte de 10 ampoules, flacon, boîte, 10, INJECTION, ", "boîte de 10 vials, flacon, boîte, 10, INJECTION, 10",
        "boîte de 10 comprimés, comprimé, boîte de 10 comprimés, 12, TABLET, ", "boîte, comprimé, boîte de 10 comprimés, 12, TABLET, ",
        "boîte, ampoule, boîte de 1 ampoule, , INJECTION, 1", "boîte de 5 flacons, comprimé, boîte de 5 flacons, 500, TABLET, 500",
        "comprimé, comprimé, plaquette, 10, TABLET, ",
        "plaquette, comprimé, , 10, TABLET, ", "plaquette, comprimé, plaquette, , TABLET, ", ", comprimé, plaquette, 10, TABLET, "})
    void anOrderInTheConvertedPackIsReadInUnits(String order, String unit, String pack, Integer perPack, String form,
                                                Integer expected) {
        assertThat(DispenseUnitForms.unitsPerPackNamed(order, converted(unit, pack, perPack, form))).isEqualTo(expected);
    }

    /** Review of #1777: the number typed for a pack is the one its label says, when the label names the unit. */
    @ParameterizedTest(name = "1 {0} = {2} {1} contradicts the label: {3}")
    @CsvSource({"boîte de 10 comprimés, comprimé, 12, true", "boîte de 10 comprimés, cp, 10, false", "boîte de 24, gélule, 12, true",
        "boîte de 24, plaquette, 2, false", "boîte de 5 flacons, comprimé, 500, false", "boîte de 10 ampoules, flacon, 5, false",
        "boîte de 3 plaquettes de 10, comprimé, 30, false", "boîte, comprimé, 12, false",
        "boîte de 1 ampoule, ampoule, 2, true", "boîte de 1 ampoule, ampoule, 1, false"})
    void aSizeIsCheckedAgainstTheLabel(String pack, String unit, int perPack, boolean expected) {
        assertThat(DispenseUnitForms.contradictsLabel(pack, unit, perPack)).isEqualTo(expected);
    }

    /** With no quantity of its own the order has no packs to count: its ceiling is read from the regimen, in doses. */
    /** Review of #1777: stock is recounted in what its label says it holds. */
    @ParameterizedTest(name = "a {0} holds something else than {1}: {2}")
    @CsvSource({"boîte de 10 gélules, comprimé, true", "boîte de 10 ampoules, flacon, true", "boîte de 10 cp, comprimé, false",
        "boîte de 5 flacons, comprimé, false", "boîte de 10 vials, flacon, false", "boîte, comprimé, false",
        "boîte de 24, comprimé, false", "boîte de 3 plaquettes de 10, comprimé, false", "boîte de 10 gélules, dose, false"})
    void whatALabelSaysItHolds(String pack, String unit, boolean expected) {
        assertThat(DispenseUnitForms.holdsSomethingElse(pack, unit)).isEqualTo(expected);
    }

    @Test
    void anOrderWithNoQuantityIsNeverReadInPacks() {
        Prescription order = new Prescription();
        order.setQuantityUnit("plaquette");
        InventoryItem stock = converted("comprimé", "plaquette", 10, "TABLET");
        assertThat(DispenseUnitForms.unitsPerOrderedPack(order, stock)).isNull();
        order.setQuantity(java.math.BigDecimal.ONE);
        assertThat(DispenseUnitForms.unitsPerOrderedPack(order, stock)).isEqualTo(10);
    }

    /** Review of #1777: a pack of one is a box around one ampoule or vial, never a blister of tablets. */
    @ParameterizedTest(name = "1 {0} = 1 {1} on a {2} product: {3}")
    @CsvSource({"boîte, flacon, INJECTION, true", "étui, ampoule, INJECTION, true", "boîte, flacon, , true",
        "plaquette, comprimé, TABLET, false", "boîte, gélule, CAPSULE, false", "plaquette, flacon, TABLET, false", "boîte de 3 plaquettes de 10, comprimé, TABLET, false",
        "boîte de 10, flacon, INJECTION, false", "flacon, flacon, INJECTION, false", "boîte, boîte, INJECTION, false",
        "boîte, sachet, POWDER, false", "flacon, ampoule, INJECTION, false",
        "boîte de 1 ampoule, ampoule, INJECTION, true", "boîte de 1 ampoule, flacon, INJECTION, false"})
    void aPackOfOneIsABoxAroundAContainer(String pack, String unit, String form, boolean expected) {
        MedicationCatalogItem drug = new MedicationCatalogItem();
        drug.setForm(form);
        assertThat(DispenseUnitForms.isPackOfOne(pack, unit, drug)).isEqualTo(expected);
    }

    /** R116-P5-03: retyping the fill's unit as the lot's never releases a lot the order's unit refuses. */
    @Test
    void theOrdersUnitIsCheckedWhateverTheFillSays() {
        assertRefused("pharmacy.dispense.unitPack", "stockLotId", "comprimé", "plaquette", stock("plaquette", false), false);
        assertRefused("pharmacy.dispense.unitPack", "stockLotId", null, "comprimé", stock("plaquette", false), false);
    }

    @Test
    void aBlankUnitFitsAnyLot() {
        assertThat(DispenseUnitForms.fits(null, "comprimé")).isTrue();
        assertThat(DispenseUnitForms.fits("flacon", " ")).isTrue();
    }

    /**
     * The guard: every pair of unit groups is decided here, and only the pairs
     * listed as compatible are. A new group fails until its row is written.
     */
    @Test
    void everyPairOfGroupsIsDecided() {
        Map<DispenseUnitForms.Form, String> sample = new EnumMap<>(DispenseUnitForms.Form.class);
        sample.put(DispenseUnitForms.Form.SOLID_DOSE, "comprimé");
        sample.put(DispenseUnitForms.Form.LIQUID_PREPARATION, "sirop");
        sample.put(DispenseUnitForms.Form.DOSE_MEASURE, "gouttes");
        sample.put(DispenseUnitForms.Form.CONTAINER, "flacon");
        sample.put(DispenseUnitForms.Form.OUTER_PACK, "boîte");
        sample.put(DispenseUnitForms.Form.MEASURED, "ml");
        assertThat(sample).as("a sample unit for every group").hasSize(DispenseUnitForms.Form.values().length);

        List<String> compatiblePairs = new ArrayList<>();
        for (DispenseUnitForms.Form fill : DispenseUnitForms.Form.values()) {
            assertThat(DispenseUnitForms.formOf(sample.get(fill))).isEqualTo(fill);
            for (DispenseUnitForms.Form lot : DispenseUnitForms.Form.values()) {
                if (fill != lot && DispenseUnitForms.compatible(sample.get(fill), sample.get(lot))) {
                    compatiblePairs.add(fill + "<-" + lot);
                }
            }
        }
        assertThat(compatiblePairs).containsExactlyInAnyOrder(
            "LIQUID_PREPARATION<-CONTAINER", "CONTAINER<-LIQUID_PREPARATION");
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0} mL typed, {1} mL owed, bottles of {2} mL, controlled {3}: {4}")
    @org.junit.jupiter.params.provider.CsvSource({
        // typed, owed, per bottle, controlled, "bottles/credited" or "refused"
        "150, 150, 100, false, 2/150",
        " 50, 100, 100, false, 1/100",
        "100, 250, 100, false, 1/100",
        "150, 150, 100, false, 2/150",
        " 50, 250, 100, false, 1/100",
        "150, 250, 100, false, 2/200",
        " 50,  50, 100, false, 1/50",
        "200, 200, 100, false, 2/200",
        "200, 200, 100, true,  2/200",
        "100, 200, 100, true,  1/100",
        " 50, 200, 100, true,  1/100",
        "150, 150, 100, true,  refused",
        " 50,  50, 100, true,  refused",
        "150,    , 100, false, 2/150",
        "150,    , 100, true,  refused",
        "200,    , 100, true,  2/200",
    })
    @org.junit.jupiter.api.DisplayName("review of #1798: whole containers leave, what leaves counts on the order, a controlled one never above it")
    void containerRelease(String typed, String owed, String perContainer, boolean controlled, String expected) {
        java.util.Optional<DispenseUnitForms.ContainerRelease> release = DispenseUnitForms.containerRelease(
                new java.math.BigDecimal(typed), owed == null ? null : new java.math.BigDecimal(owed),
                new java.math.BigDecimal(perContainer), controlled);

        if ("refused".equals(expected)) {
            assertThat(release).isEmpty();
            return;
        }
        String[] parts = expected.split("/");
        assertThat(release).hasValueSatisfying(r -> {
            assertThat(r.containers()).isEqualByComparingTo(parts[0]);
            assertThat(r.credited()).isEqualByComparingTo(parts[1]);
        });
    }
}
