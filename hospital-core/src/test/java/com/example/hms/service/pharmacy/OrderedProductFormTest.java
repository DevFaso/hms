package com.example.hms.service.pharmacy;

import com.example.hms.model.Prescription;
import com.example.hms.model.medication.MedicationCatalogItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * QA R117-RT-G (review of #1819): the form and the ingredients an order's name says, against a catalogue item
 * ({@link OrderedProductForm}, {@link OrderedDrugIdentity#namesTheSameIngredients}), and what the check before the
 * hand-over makes of a combination named by its amounts alone.
 */
@DisplayName("QA R117-RT-G: the form and the ingredients a name says, against a catalogue item")
class OrderedProductFormTest {

    private static MedicationCatalogItem item(String generic, String nameFr, String form, String strength,
                                              String unit) {
        MedicationCatalogItem item = new MedicationCatalogItem();
        item.setId(UUID.randomUUID());
        item.setGenericName(generic);
        item.setNameFr(nameFr);
        item.setForm(form);
        item.setStrength(strength);
        item.setStrengthUnit(unit);
        return item;
    }

    @ParameterizedTest(name = "\"{0}\" on an item of form \"{1}\": another form = {2}")
    @CsvSource(nullValues = "-", delimiter = '|', value = {
        "Paracétamol sirop                          | TABLET       | true",
        "Paracétamol Sirop                          | Comprimé     | true",
        "Paracétamol 500 mg suppositoire            | Comprimé     | true",
        "Paracétamol 500 mg injectable              | TABLET       | true",
        "Paracetamol 500 mg tablets                 | SUPPOSITORY  | true",
        "Amoxicilline 500 mg gélule                 | TABLET       | true",
        "Amoxicilline 500 mg comprimé               | CAPSULE      | true",
        "Paracétamol 500 mg sachet                  | TABLET       | true",
        "Ceftriaxone 1 g poudre                     | TABLET       | true",
        // A powder is what an injection is made from.
        "Ceftriaxone 1 g injectable                 | POWDER       | false",
        "Ceftriaxone 1 g injectable                 | Poudre       | false",
        "Ceftriaxone 1 g poudre                     | INJECTION    | false",
        "Ceftriaxone 1 g sirop                      | POWDER       | true",
        "Diclofénac gel                             | TABLET       | true",
        "Paracétamol solution injectable            | SYRUP        | true",
        "Paracétamol sirop                          | INJECTION    | true",
        // The same form in another word, another language, or a plural.
        "Paracétamol 500 mg comprimé pelliculé      | TABLET       | false",
        "Paracétamol 500 mg cp                      | Comprimé     | false",
        "Amoxicilline 500 mg capsules               | Gélule       | false",
        "Paracétamol sirop                          | SUSPENSION   | false",
        "Paracétamol solution buvable               | SYRUP        | false",
        "Paracétamol suspension                     | INJECTION    | false",
        "Paracétamol gouttes buvables               | DROPS        | false",
        "Paracétamol solution injectable            | INJECTION    | false",
        // Nothing said, on one side or the other.
        "Paracétamol 500 mg                         | TABLET       | false",
        "Paracétamol sirop                          | -            | false",
        // Words that do not go together say nothing.
        "Amoxicilline comprimé pour suspension buvable | TABLET    | false",
        "Amoxicilline 250 mg                        | Poudre pour suspension buvable | false",
        // A medicine's name is not a word for a form.
        "Dropéridol 2,5 mg                          | TABLET       | false",
        "Gelofusine                                 | TABLET       | false",
        "Solupred 20 mg                             | TABLET       | false",
        "Capsaïcine                                 | TABLET       | false",
    })
    void aWordForAnotherFormContradictsTheItem(String name, String form, boolean contradicts) {
        assertThat(OrderedProductForm.contradicts(name, item("Paracétamol", "Paracétamol", form, "500", "mg")))
            .isEqualTo(contradicts);
    }

    @Test
    void anItemWithNoFormRecordedSaysItInItsName() {
        MedicationCatalogItem tablet = item("Paracétamol", "Paracétamol 500 mg comprimé", null, null, null);

        assertThat(OrderedProductForm.contradicts("Paracétamol sirop", tablet)).isTrue();
        assertThat(OrderedProductForm.contradicts("Paracétamol comprimé", tablet)).isFalse();
        assertThat(OrderedProductForm.contradicts("Paracétamol sirop", null)).isFalse();
        assertThat(OrderedProductForm.contradicts(null, tablet)).isFalse();
    }

    @Test
    void aVeryLongNameIsReadInLinearTime() {
        String name = "Paracétamol " + "comprimé sirop ".repeat(100_000) + "é".repeat(200_000);
        MedicationCatalogItem tablet = item("Paracétamol", "Paracétamol", "TABLET", "500", "mg");

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> OrderedProductForm.contradicts(name, tablet));
    }

    @ParameterizedTest(name = "\"{0}\" on \"{1}\": exactly its ingredients = {2}")
    @CsvSource(delimiter = '|', value = {
        "Paracétamol 500 mg                          | Paracétamol                     | true",
        "Paracetamol sirop 120 mg/5 mL               | Paracétamol                     | true",
        "Paracétamol comprimé boîte de 16 500 mg     | Paracétamol                     | true",
        "Amoxicillin/clavulanic acid 500/125 mg      | Amoxicilline/acide clavulanique | true",
        "Acide clavulanique + amoxicilline 125/500   | Amoxicilline/acide clavulanique | true",
        "Artéméther-luméfantrine 20/120              | Artéméther/luméfantrine         | true",
        "Efferalgan 1 g                              | Paracétamol                     | true",
        // A further ingredient, or one fewer: the item's name is the first part of each.
        "Paracétamol/codéine 500/30 mg               | Paracétamol                     | false",
        "Paracétamol codéine 500 mg                  | Paracétamol                     | false",
        "Amoxicilline/acide clavulanique 500 mg      | Amoxicilline                    | false",
        "Amoxicilline 500 mg                         | Amoxicilline/acide clavulanique | false",
        // Review of #1819: an ingredient written after the strength.
        "Amoxicilline 500 mg Gélule + acide clavulanique | Amoxicilline                | false",
        "Paracétamol 500 mg + codéine                | Paracétamol                     | false",
        "Paracétamol 500 mg/codéine 30 mg            | Paracétamol                     | false",
        "Paracétamol 500 mg et codéine 30 mg         | Paracétamol                     | false",
        "Paracétamol 500 mg avec caféine             | Paracétamol                     | false",
        "Paracétamol 500 mg + 30 mg codéine          | Paracétamol                     | false",
        "Efferalgan 500 mg + codéine                 | Paracétamol                     | false",
        "Amoxicilline 500 mg + acide clavulanique 125 mg | Amoxicilline/acide clavulanique | true",
        // What a strength is per, a second amount and a form are no ingredient.
        "Paracétamol 120 mg/5 ml sirop               | Paracétamol                     | true",
        "Paracétamol 24 mg/ml                        | Paracétamol                     | true",
        "Paracétamol 500 mg comprimé pelliculé       | Paracétamol                     | true",
        "Amoxicilline/acide clavulanique 500 mg/125 mg comprimé | Amoxicilline/acide clavulanique | true",
        "Amoxicilline/acide clavulanique 500 mg + 125 mg | Amoxicilline/acide clavulanique | true",
        // A word that is not known is never set aside.
        "Paracétamol enfant 500 mg                   | Paracétamol                     | false",
        "Ibuprofène 400 mg                           | Paracétamol                     | false",
    })
    void aNameListsExactlyTheIngredientsOfTheItemOrIsNotKnownTo(String name, String generic, boolean same) {
        assertThat(OrderedDrugIdentity.namesTheSameIngredients(name, item(generic, generic, "TABLET", null, null)))
            .isEqualTo(same);
    }

    /**
     * Review of #1819 (H3): an order linked to the 20/120 mg item whose name says « 40/240 » is refused at the
     * hand-over, as it was while such an order stayed without an item: no lot of 20/120 is given for it.
     */
    @ParameterizedTest(name = "a 20/120 mg lot for a linked \"{0}\": {1}")
    @CsvSource(delimiter = '|', value = {
        "Artéméther-luméfantrine 20/120          | PRESCRIBED",
        "Artéméther-luméfantrine 20 mg/120 mg    | PRESCRIBED",
        "Artéméther-luméfantrine 40/240          | OTHER_STRENGTH",
        "Artéméther-luméfantrine 120/20          | OTHER_STRENGTH",
        "Artéméther-luméfantrine 120/20 mg       | OTHER_STRENGTH",
    })
    void aCombinationNamedByItsAmountsAloneIsJudgedBeforeTheHandOver(String name, DispensedProductMatch expected) {
        MedicationCatalogItem lot = item("Artéméther-luméfantrine", "Artéméther-luméfantrine", "TABLET", "20/120", "mg");
        Prescription order = new Prescription();
        order.setId(UUID.randomUUID());
        order.setMedicationCatalogItemId(lot.getId());
        order.setMedicationName(name);

        assertThat(DispenseVerificationService.classify(order, lot, lot)).isEqualTo(expected);
    }

    /** Without an item, a strength that is not understood still matches no lot. */
    @Test
    void anOrderWithoutAnItemWhoseStrengthIsNotUnderstoodStillMatchesNoLot() {
        MedicationCatalogItem lot = item("Artéméther/luméfantrine", "Artéméther/luméfantrine", "TABLET", "20/120", "mg");
        Prescription order = new Prescription();
        order.setId(UUID.randomUUID());
        order.setMedicationName("Artéméther/luméfantrine 40/240");

        assertThat(DispenseVerificationService.classify(order, null, lot).mayBeDispensed(false)).isFalse();
    }
}
