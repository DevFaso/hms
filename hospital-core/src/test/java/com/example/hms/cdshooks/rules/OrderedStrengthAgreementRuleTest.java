package com.example.hms.cdshooks.rules;

import com.example.hms.cdshooks.CdsCardText;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.cdshooks.dto.CdsHookDtos.CdsSuggestion;
import com.example.hms.model.Patient;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.service.pharmacy.ProductStrength;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.i18n.LocaleContextHolder;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Owner decision 2026-12-24: an order whose name states one strength and whose catalogue item states another is
 * a hard stop that names both, with its three ways out. A false contradiction would block real prescribing, so
 * the tables below hold every way a name and an item differ in writing without differing in strength: each must
 * stay silent.
 */
@DisplayName("The strength in the order's name against its catalogue item")
class OrderedStrengthAgreementRuleTest {

    private static MedicationCatalogItem item(String name, String strength, String unit) {
        MedicationCatalogItem item = MedicationCatalogItem.builder().nameFr(name).genericName(name)
            .strength(strength).strengthUnit(unit).build();
        item.setId(UUID.randomUUID());
        return item;
    }

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    // ── What is a contradiction: both strengths read in full, and nothing reconciles them ──

    @ParameterizedTest(name = "\"{0}\" on \"{1}\" [{2} {3}]: name {4}, item {5}")
    @CsvSource(nullValues = "-", delimiter = '|', value = {
        // Solid forms.
        "Paracétamol 1 g                 | Paracétamol comprimé | 500  | mg       | 1000 mg      | 500 mg",
        "Paracétamol 1 g comprimé        | Paracétamol 500 mg   | -    | -        | 1000 mg      | 500 mg",
        "Amoxicilline 250 mg gélule      | Amoxicilline         | 500  | mg       | 250 mg       | 500 mg",
        "Amoxicilline 0,25 g             | Amoxicilline         | 500  | mg       | 250 mg       | 500 mg",
        "Lévothyroxine 100 µg            | Lévothyroxine        | 50   | mcg      | 0.1 mg       | 0.05 mg",
        "Paracétamol 500 mg (boîte)      | Paracétamol          | 1    | g        | 500 mg       | 1000 mg",
        // Review of #1819: a combination named by its amounts alone is read in the item's unit.
        "Artéméther/luméfantrine 20/120  | Artéméther/luméfantrine | 80/480 | mg  | 20/120 mg    | 80/480 mg",
        "Artéméther-luméfantrine 120/20  | Artéméther-luméfantrine | 20/120 | mg  | 120/20 mg    | 20/120 mg",
        // Review: the count of the pack and the space of a thousand say nothing of the strength beside them.
        "Paracétamol 1 g boîte de 16     | Paracétamol          | 500  | mg       | 1000 mg      | 500 mg",
        "Paracétamol 1 g boîte de 16 cp  | Paracétamol          | 500  | mg       | 1000 mg      | 500 mg",
        "Paracétamol 1 g B/16            | Paracétamol          | 500  | mg       | 1000 mg      | 500 mg",
        "Paracetamol 1 g box of 20 tablets | Paracétamol        | 500  | mg       | 1000 mg      | 500 mg",
        "Paracétamol 1 000 mg            | Paracétamol          | 500  | mg       | 1000 mg      | 500 mg",
        "Paracétamol 500 mg boîte de 16  | Paracétamol          | 1    | g        | 500 mg       | 1000 mg",
        "Vitamine D3 100 000 UI          | Vitamine D3          | 200000 | UI     | 100000 ui    | 200000 ui",
        // Liquids.
        "Paracétamol sirop 250 mg/5 mL   | Paracétamol sirop    | 120  | mg/5 mL  | 250 mg/5 ml  | 120 mg/5 ml",
        "Paracetamol 250 mg/5 mL (100 mL) | Paracétamol sirop   | 120  | mg/5 mL  | 250 mg/5 ml  | 120 mg/5 ml",
        "Paracétamol 50 mg/mL            | Paracétamol sirop    | 120  | mg/5 mL  | 50 mg/ml     | 120 mg/5 ml",
        "Amoxicilline 125 mg/5 ml        | Amoxicilline 250 mg/5 ml sirop | - | -  | 125 mg/5 ml  | 250 mg/5 ml",
        "Gentamicine 80 mg/2 ml          | Gentamicine          | 10   | mg/ml    | 80 mg/2 ml   | 10 mg/ml",
        // Combinations with as many amounts on both sides.
        "Amoxicilline/acide clavulanique 1 g/125 mg | Amoxicilline/acide clavulanique | 500/62,5 | mg | 1000/125 mg | 500/62.5 mg",
        "Artéméther/luméfantrine 20/120 mg | Artéméther/luméfantrine | 80/480 | mg | 20/120 mg  | 80/480 mg",
        // The same ingredients in the same order, the amounts the other way round.
        "Amoxicilline/acide clavulanique 125 mg/500 mg | Amoxicilline/acide clavulanique | 500/125 | mg | 125/500 mg | 500/125 mg",
        "Amoxicilline + acide clavulanique 125 mg/500 mg | Amoxicilline/acide clavulanique | 500/125 | mg | 125/500 mg | 500/125 mg",
        "Artéméther/luméfantrine 120/20 mg | Artéméther/luméfantrine | 20/120 | mg | 120/20 mg  | 20/120 mg",
        // Review: the pack is taken out before the ingredients are read, as it is before the amounts are.
        "Amoxicilline/acide clavulanique boîte de 16 125/500 mg | Amoxicilline/acide clavulanique | 500/125 | mg | 125/500 mg | 500/125 mg",
        "Amoxicilline/acide clavulanique B/16 125 mg/500 mg | Amoxicilline/acide clavulanique | 500/125 | mg | 125/500 mg | 500/125 mg",
        // The ingredients permuted, the amounts not: shown in the item's order.
        "Acide clavulanique/amoxicilline 500 mg/125 mg | Amoxicilline/acide clavulanique | 500/125 | mg | 125/500 mg | 500/125 mg",
        // Stated per the same measure: no conversion, so no rounding.
        "Paracétamol 99 mg/mL            | Paracétamol perfusion | 100 | mg/ml    | 99 mg/ml     | 100 mg/ml",
        "Paracétamol 119 mg/5 mL         | Paracétamol sirop    | 120  | mg/5 mL  | 119 mg/5 ml  | 120 mg/5 ml",
        "Amoxicilline 0,99 g/l           | Amoxicilline         | 1    | g/l      | 990 mg/l     | 1000 mg/l",
        // A combination named by one figure that is neither one of its amounts nor their total.
        "Cotrimoxazole 960 mg            | Cotrimoxazole        | 400/80 | mg     | 960 mg       | 400/80 mg",
    })
    void aStrengthReadOnBothSidesThatNothingReconcilesIsAContradiction(String name, String itemName, String strength,
                                                                      String unit, String named, String ofItem) {
        assertThat(ProductStrength.disagreement(name, item(itemName, strength, unit), Locale.ROOT))
            .get().satisfies(conflict -> {
                assertThat(conflict.named()).isEqualTo(named);
                assertThat(conflict.ofItem()).isEqualTo(ofItem);
            });
        assertThat(ProductStrength.nameContradictsItem(name, item(itemName, strength, unit))).isTrue();
    }

    @ParameterizedTest(name = "\"{0}\" on \"{1}\" [{2} {3}] blocks nothing ({4})")
    @CsvSource(nullValues = "-", delimiter = '|', value = {
        // The same strength written another way.
        "Paracétamol 1 g                 | Paracétamol          | 1000 | mg       | g and mg",
        "Paracétamol 1000 mg             | Paracétamol          | 1    | g        | mg and g",
        "Paracétamol 0,5 g               | Paracétamol          | 500  | mg       | decimal comma",
        "Paracétamol 0.5 g               | Paracétamol          | 500  | mg       | decimal point",
        "Paracétamol 500mg               | Paracétamol          | 500  | mg       | no space",
        "Paracétamol 500 MG comprimé     | Paracétamol          | 500  | mg       | upper case",
        "Lévothyroxine 50 µg             | Lévothyroxine        | 0,05 | mg       | micrograms and mg",
        "Lévothyroxine 50 mcg            | Lévothyroxine        | 50   | µg       | two spellings of micrograms",
        "Paracétamol 24 mg/mL            | Paracétamol sirop    | 120  | mg/5 mL  | the same concentration per 1 mL",
        "Paracétamol 120 mg/5 mL         | Paracétamol sirop    | 24   | mg/ml    | the same concentration per 5 mL",
        "Paracétamol 10 mg/ml            | Paracétamol perfusion | 1   | g/100 ml | g per 100 mL and mg per mL",
        "Amoxicilline 1 g/l              | Amoxicilline         | 1    | mg/ml    | per litre and per mL",
        "Furosémide 33,3 mg/ml           | Furosémide           | 100  | mg/3 ml  | a rounded concentration",
        "Acide clavulanique/amoxicilline 125 mg/500 mg | Amoxicilline/acide clavulanique | 500/125 | mg | ingredients permuted with their amounts",
        "Acide clavulanique + amoxicilline 125 mg/500 mg | Amoxicilline/acide clavulanique | 500/125 | mg | permuted, written with a plus",
        "ACIDE CLAVULANIQUE / AMOXICILLINE 125 mg/500 mg | Amoxicilline/acide clavulanique | 500/125 | mg | permuted, upper case",
        "Luméfantrine/artéméther 120/20 mg | Artéméther/luméfantrine | 20/120 | mg | permuted, one unit for both",
        // Which amount is which ingredient's cannot be known: any order of the same amounts is let through.
        "Augmentin 125 mg/500 mg         | Amoxicilline/acide clavulanique | 500/125 | mg | a brand names no ingredient",
        "Amoxicilline/clavulanate 125 mg/500 mg | Amoxicilline/acide clavulanique | 500/125 | mg | an ingredient written another way",
        "Paracétamol 23,9 mg/mL          | Paracétamol sirop    | 120  | mg/5 mL  | within rounding of a conversion",
        "Augmentin 1 g/125 mg            | Amoxicilline/acide clavulanique | 1000/125 | mg | a combination, g and mg",
        "Paracétamol 120 mg/5 mL (100 mL) | Paracétamol sirop   | 120  | mg/5 mL  | the pack size in brackets",
        "Paracétamol 120 mg/5 mL flacon de 100 ml | Paracétamol sirop | 120 | mg/5 mL | the pack size after its container",
        // A combination named by one figure: one of its amounts, or their total.
        "Augmentin 1 g                   | Amoxicilline/acide clavulanique | 1000/125 | mg | the first amount of a combination",
        "Augmentin 1 g                   | Amoxicilline/acide clavulanique | 875/125  | mg | the total of a combination",
        "Cotrimoxazole 480 mg            | Cotrimoxazole        | 400/80 | mg     | the total of a combination",
        "Coartem 20 mg                   | Artéméther/luméfantrine | 20/120 | mg  | one amount of a combination",
        "Augmentin 1 g/125 mg            | Amoxicilline/acide clavulanique | 1 | g | the item states one amount only",
        // The name states no strength.
        "Paracétamol                     | Paracétamol          | 500  | mg       | no strength in the name",
        "Paracétamol comprimé            | Paracétamol          | 500  | mg       | no strength in the name",
        "Vitamine B12                    | Vitamine B12         | 1000 | µg       | a number that is part of the name",
        "Vitamine B12 1000 µg            | Vitamine B12         | 1    | mg       | a number in the name, then the same strength",
        "Vitamine D3                     | Vitamine D3          | 100000 | UI     | a number that is part of the name",
        // A number the reader is not sure of: never a block.
        "Doliprane 1000                  | Paracétamol          | 500  | mg       | a bare number may be a strength, or not",
        "Efferalgan 500                  | Paracétamol          | 1    | g        | a bare number may be a strength, or not",
        "Oméga 3                         | Oméga 3              | 1000 | mg       | a number of the name",
        "Coartem 20/120                  | Artéméther/luméfantrine | 20/120 | mg  | amounts without a unit, the item's own",
        "Coartem 80/480 6                | Artéméther/luméfantrine | 20/120 | mg  | amounts without a unit and a further number",
        "Paracétamol 120/5               | Paracétamol sirop    | 250  | mg/5 mL  | no unit against a concentration: never read",
        "Paracétamol 500 mg boîte de 16  | Paracétamol          | 500  | mg       | a pack count beside the same strength",
        "Paracétamol 1 g B/8             | Paracétamol          | 1000 | mg       | a pack count beside the same strength",
        "Paracétamol 1 000 mg            | Paracétamol          | 1    | g        | a spaced thousand, the same strength",
        "Paracétamol 500 mg boîte de 16 g | Paracétamol         | 1    | g        | a box of so many grams is no count",
        "Paracétamol 500 250 mg          | Paracétamol          | 1    | g        | two numbers that are no thousand",
        "Héparine 2 500 UI               | Héparine             | 5000 | UI       | not a whole thousand: not joined",

        "Paracétamol 500 mg x 2          | Paracétamol          | 1    | g        | a count beside the strength",
        // Review: a count after a slash is what the amount is per, never the pack; not supported, so not read.
        "Paracetamol 1000 mg / 2 tablets | Paracétamol          | 500  | mg       | an amount per two tablets, spaced",
        "Paracetamol 1000 mg/2 tablets   | Paracétamol          | 500  | mg       | an amount per two tablets",
        "Paracétamol 1 g /2 cp           | Paracétamol          | 500  | mg       | an amount per two tablets, a space before",
        "Paracétamol 1 g/ 2 comprimés    | Paracétamol          | 500  | mg       | an amount per two tablets, a space after",
        "Paracetamol 1000 mg per 2 tablets | Paracétamol        | 500  | mg       | per, in English",
        "Paracetamol 1000 mg each 2 tablets | Paracétamol       | 500  | mg       | each",
        "Paracetamol 1000 mg every 2 tablets | Paracétamol      | 500  | mg       | every",
        "Paracetamol 1000 mg in 2 tablets | Paracétamol         | 500  | mg       | in",
        "Paracetamol 1000 mg for 2 tablets | Paracétamol        | 500  | mg       | for",
        "Paracétamol 1 g par 2 comprimés | Paracétamol          | 500  | mg       | par, in French",
        "Paracétamol 1 g pour 2 comprimés | Paracétamol         | 500  | mg       | pour",
        "Paracétamol 1 g chaque 2 cp     | Paracétamol          | 500  | mg       | chaque",
        "Paracétamol 1 g dans 2 comprimés | Paracétamol         | 500  | mg       | dans",
        "Paracetamol 1 g por 2 comprimidos | Paracétamol        | 500  | mg       | por, in Spanish (a form word not listed)",
        "Paracetamol 1 g por 2 tabs      | Paracétamol          | 500  | mg       | por, in Spanish",
        "Paracetamol 1 g cada 2 capsules | Paracétamol          | 500  | mg       | cada",
        "Paracétamol 1 g pro 2 cp        | Paracétamol          | 500  | mg       | pro",
        "Paracétamol 1 g soit 2 cp       | Paracétamol          | 500  | mg       | a word on no list",
        "Paracétamol 1 g - 2 cp          | Paracétamol          | 500  | mg       | a dash is not on the list",
        // Review: a bare count of tablets is not interpreted, whatever stands before it and whatever its size.
        "Paracétamol 1 g 8 cp            | Paracétamol          | 500  | mg       | a bare count after the strength",
        "Paracétamol 1 g comprimé, 16 comprimés | Paracétamol   | 500  | mg       | a bare count after the form",
        "Paracétamol 500 mg 16 cp        | Paracétamol          | 1    | g        | a bare count, the other way",
        "Paracétamol 1 g (2 cp)          | Paracétamol          | 500  | mg       | a count between brackets",
        "Paracétamol 1 g (8 cp)          | Paracétamol          | 500  | mg       | a larger count between brackets",
        "Paracétamol 1 g = 2 cp          | Paracétamol          | 500  | mg       | equals",
        "Paracétamol 1 g pour 2 cp       | Paracétamol          | 500  | mg       | pour, short form",
        "Paracétamol 1000 mg pour 2 comprimés | Paracétamol     | 500  | mg       | pour, in milligrams",
        "Paracetamol 1 g tablets; 2 tablets | Paracétamol       | 500  | mg       | a semicolon",
        "Paracétamol 1 g 2 cp            | Paracétamol          | 500  | mg       | two tablets may be the take",
        "Paracétamol 1 g, 2 cp           | Paracétamol          | 500  | mg       | two tablets after a comma",
        "Paracétamol 1 g 4 cp            | Paracétamol          | 500  | mg       | four tablets may be the take",
        "Paracétamol 1 g comprimé, 2 comprimés | Paracétamol    | 500  | mg       | two tablets after the form",
        "Paracétamol 2 cp 1 g            | Paracétamol          | 500  | mg       | a count after the name alone",
        "Amoxicilline/acide clavulanique 16 cp 125/500 mg | Amoxicilline/acide clavulanique | 500/125 | mg | a count before the strength",
        "Paracétamol 1.000 mg            | Paracétamol          | 500  | mg       | a number read two ways",
        "Amoxicilline 500 mg + acide clavulanique 125 mg | Amoxicilline | 250 | mg | a strength not read in full",
        "Paracétamol 250 mg/5 mL 100 mL  | Paracétamol sirop    | 120  | mg/5 mL  | a volume that may be the pack",
        // Two readings that do not compare.
        "Paracétamol 250 mg              | Paracétamol sirop    | 120  | mg/5 mL  | an amount against a concentration",
        "Ceftriaxone 1 g/10 ml           | Ceftriaxone          | 500  | mg       | a concentration against an amount",
        "Insuline 100 UI/ml              | Insuline             | 3    | mg/ml    | units against milligrams",
        "Lidocaïne 2 %                   | Lidocaïne            | 10   | mg/ml    | a percentage against mg per mL",
        "Diclofénac 10 mg/g              | Diclofénac           | 20   | mg/ml    | per gram against per mL",
        // The item states nothing readable.
        "Paracétamol 1 g                 | Paracétamol          | -    | -        | the item states no strength",
        "Paracétamol 1 g                 | Paracétamol          | 500/x | mg      | the item's strength is not understood",
    })
    void whatIsNotSurelyAContradictionBlocksNothing(String name, String itemName, String strength, String unit,
                                                    String why) {
        MedicationCatalogItem item = item(itemName, strength, unit);
        assertThat(ProductStrength.disagreement(name, item, Locale.ROOT)).as(why).isEmpty();
        assertThat(cards(name, item, OrderedRoute.NOT_STATED)).as(why).isEmpty();
    }

    // ── QA R117-RT-G-3: a liquid named on a solid item, or the reverse ──

    private static MedicationCatalogItem itemOfForm(String name, String form, String strength, String unit) {
        MedicationCatalogItem item = item(name, strength, unit);
        // The medicine alone, as a catalogue records it: the form is in the item's name or in its form, not here.
        item.setGenericName(name.split(" ")[0]);
        item.setForm(form);
        return item;
    }

    @ParameterizedTest(name = "\"{0}\" on \"{1}\" ({2}) [{3} {4}] is another form")
    @CsvSource(nullValues = "-", delimiter = '|', value = {
        // A liquid named on a tablet, a capsule or a suppository item.
        "Paracétamol 120 mg/5 mL sirop   | Paracétamol          | Comprimé           | 500 | mg      | 120 mg/5 ml | 500 mg",
        "Paracétamol 120 mg/5 mL         | Paracétamol          | Comprimé pelliculé | 500 | mg      | 120 mg/5 ml | 500 mg",
        "Paracetamol 24 mg/ml            | Paracétamol          | TABLET             | 1   | g       | 24 mg/ml    | 1000 mg",
        "Amoxicilline 250 mg/5 ml        | Amoxicilline         | Gélule             | 500 | mg      | 250 mg/5 ml | 500 mg",
        "Paracétamol 10 mg/ml            | Paracétamol          | Suppositoire       | 150 | mg      | 10 mg/ml    | 150 mg",
        // No form recorded: the item's name says it.
        "Paracétamol 120 mg/5 mL sirop   | Paracétamol comprimé | -                  | 500 | mg      | 120 mg/5 ml | 500 mg",
        // A tablet or a capsule named on a liquid item.
        "Paracétamol 500 mg comprimé     | Paracétamol          | Sirop              | 120 | mg/5 mL | 500 mg      | 120 mg/5 ml",
        "Paracétamol 500 mg cp           | Paracétamol sirop    | -                  | 120 | mg/5 mL | 500 mg      | 120 mg/5 ml",
        "Amoxicilline 500 mg gélules     | Amoxicilline         | Suspension buvable | 250 | mg/5 ml | 500 mg      | 250 mg/5 ml",
        "Paracetamol 1 g tablets         | Paracétamol          | Solution injectable | 10 | mg/ml   | 1000 mg     | 10 mg/ml",
    })
    void aLiquidNamedOnASolidItemOrTheReverseIsAContradictionOfForm(String name, String itemName, String form,
            String strength, String unit, String named, String ofItem) {
        MedicationCatalogItem item = itemOfForm(itemName, form, strength, unit);

        assertThat(ProductStrength.relationOf(name, item)).isEqualTo(ProductStrength.NameRelation.OTHER_FORM);
        assertThat(ProductStrength.disagreement(name, item, Locale.ROOT)).get().satisfies(conflict -> {
            assertThat(conflict.named()).isEqualTo(named);
            assertThat(conflict.ofItem()).isEqualTo(ofItem);
        });
        // On an item the prescriber picked: the hard stop, with its ways out.
        assertThat(cards(name, item, OrderedRoute.NOT_STATED)).singleElement()
            .satisfies(card -> assertThat(card.blocksOverride()).isTrue());
        // A count of tablets is not read at the item's strength either.
        assertThat(CdsRuleEngine.parseDoseMg("2 cp", 70d, item, name)).isNull();
    }

    @ParameterizedTest(name = "\"{0}\" on \"{1}\" ({2}) [{3} {4}] is not said to be another form ({5})")
    @CsvSource(nullValues = "-", delimiter = '|', value = {
        "Ceftriaxone 1 g/10 ml           | Ceftriaxone  | -                               | 500 | mg      | no form says the item is a solid",
        "Ceftriaxone 1 g/10 ml           | Ceftriaxone  | Poudre pour solution injectable | 500 | mg      | a powder made into a liquid",
        "Amoxicilline 250 mg/5 ml        | Amoxicilline | Comprimé pour suspension buvable | 250 | mg     | a form that says both",
        "Paracétamol 250 mg              | Paracétamol  | Sirop                           | 120 | mg/5 mL | what one spoonful may hold",
        "Paracétamol 250 mg sachet       | Paracétamol  | Sirop                           | 120 | mg/5 mL | a sachet is not on the list",
        "Paracétamol 500 mg comprimé pour suspension buvable | Paracétamol | Sirop        | 120 | mg/5 mL | the name says both",
        "Paracétamol 500 mg comprimé     | Paracétamol  | Comprimé                        | 120 | mg/5 mL | the item's form says a solid too",
        "Paracétamol 120 mg/5 mL comprimé | Paracétamol | Comprimé                        | 500 | mg      | the name says a solid too",
        "Paracétamol 1.000 mg/5 ml sirop | Paracétamol  | Comprimé                        | 500 | mg      | a strength not understood",
        "Diclofénac 10 mg/g              | Diclofénac   | Comprimé                        | 50  | mg      | per gram is no volume",
    })
    void whatIsNotPlainlyAnotherFormIsLeftAsItWas(String name, String itemName, String form, String strength,
                                                  String unit, String why) {
        MedicationCatalogItem item = itemOfForm(itemName, form, strength, unit);

        assertThat(ProductStrength.relationOf(name, item)).as(why).isEqualTo(ProductStrength.NameRelation.UNKNOWN);
        assertThat(ProductStrength.disagreement(name, item, Locale.ROOT)).as(why).isEmpty();
        assertThat(cards(name, item, OrderedRoute.NOT_STATED)).as(why).isEmpty();
    }

    /**
     * Review of #1819: a form named with no strength is no contradiction of STRENGTH (nothing to show in the
     * alert), and it is another form all the same: found by the words, for a pick and for a name typed alone.
     */
    @Test
    void aFormNamedWithNoStrengthIsFoundByItsWordsNotByTheStrengthAlert() {
        MedicationCatalogItem tablet = itemOfForm("Paracétamol", "Comprimé", "500", "mg");

        assertThat(ProductStrength.relationOf("Paracétamol sirop", tablet)).isEqualTo(ProductStrength.NameRelation.UNKNOWN);
        assertThat(ProductStrength.editedNameOf("Paracétamol sirop", tablet))
            .isEqualTo(ProductStrength.EditedName.NOTHING_STATED);
        assertThat(com.example.hms.service.pharmacy.OrderedProductForm.contradicts("Paracétamol sirop", tablet)).isTrue();
        assertThat(com.example.hms.service.pharmacy.OrderedProductForm.contradicts("Paracétamol 500 mg suppositoire", tablet))
            .isTrue();
        assertThat(com.example.hms.service.pharmacy.OrderedProductForm.contradicts("Paracétamol 500 mg cp", tablet)).isFalse();
    }

    /** Review of #1819 (H3): what a name edited after a pick says of the pick's strength. */
    @ParameterizedTest(name = "\"{0}\" on [{1} {2}]: {3}")
    @CsvSource(nullValues = "-", delimiter = '|', value = {
        "Paracétamol                       | 500    | mg | NOTHING_STATED",
        // Seventh review of #1819: an item that records no strength is not compared with the one a name states.
        "Paracétamol 500 mg                | -      | -  | NOT_COMPARED",
        "Paracétamol                       | -      | -  | NOTHING_STATED",
        "Paracétamol 0,5 g                 | 500    | mg | SAME",
        "Paracétamol 1 g                   | 500    | mg | CONTRADICTS",
        "Paracétamol 1.000 mg              | 500    | mg | NOT_COMPARED",
        // Seventh review of #1819: the item's own strength as it is written every day is not read into the name:
        // it is not compared (a typed name still links its one item; a pick among several is refused once).
        "Paracétamol 500 mg 16 cp          | 500    | mg | NOT_COMPARED",
        "Paracétamol 500 mg (16 cp)        | 500    | mg | NOT_COMPARED",
        "Paracétamol 500 mg, 16 cp         | 500    | mg | NOT_COMPARED",
        "Paracétamol 500 mg 30 comprimés   | 500    | mg | NOT_COMPARED",
        "Paracétamol 500 mg x 30           | 500    | mg | NOT_COMPARED",
        "Paracétamol 500 mg x 16 cp        | 500    | mg | NOT_COMPARED",
        "Paracétamol 500 mg plaquette de 10 | 500   | mg | NOT_COMPARED",
        "Paracétamol 120 mg/5 ml 1 flacon  | 120    | mg/5 mL | NOT_COMPARED",
        "Paracétamol 120 mg/5 ml 60 ml     | 120    | mg/5 mL | NOT_COMPARED",
        "Paracétamol 500                   | 500    | mg | NOT_COMPARED",
        "Paracétamol 1000                  | 1      | g  | NOT_COMPARED",
        "Cotrimoxazole 480 mg              | 400/80 | mg | NOT_COMPARED",
        "Cotrimoxazole 480 mg 20 cp        | 400/80 | mg | NOT_COMPARED",
        "Amoxicilline/acide-clavulanique 1 g | 875/125 | mg | NOT_COMPARED",
        "Amoxicilline/acide-clavulanique 500 mg | 500/125 | mg | NOT_COMPARED",
        "Amoxicilline 250 mg sirop         | 250    | mg/5 mL | NOT_COMPARED",
        // And what is not: another strength beside a count, a count after a slash, a number that is not the item's.
        "Paracétamol 1 g 16 cp             | 500    | mg | NOT_COMPARED",
        "Paracétamol 1000 mg / 2 tablets   | 1      | g  | NOT_COMPARED",
        "Paracétamol 1000 mg/2 cp          | 1      | g  | NOT_COMPARED",
        "Paracétamol 250                   | 500    | mg | NOT_COMPARED",
        "Paracétamol 500 ml                | 500    | mg | NOT_COMPARED",
        // Tenth review of #1819: amounts written with a unit of their own are not lent the item's.
        "Artéméther-luméfantrine 20/120 mL | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20/120 ml | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20/120 (mcg) | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20/120, mL | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20/120 [mg] | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20/120 (en mcg) | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20/120 – mcg | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20/120 = mcg | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20/120 , mcg | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20/120 en mL | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20/120 'mcg' | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20/120 \u2018µg\u2019 | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20/120 'mL' | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20/120 l'adulte | 20/120 | mg | NOT_COMPARED",
        // A unit in quotation marks only takes the item's unit back from the SAME figures: other figures are
        // the contradiction they were, and what was not read is still not read (no alert is added or lost).
        "Artéméther-luméfantrine 40/240 'mg' | 20/120 | mg | CONTRADICTS",
        "Co-trimoxazole 800/160 'mg'         | 400/80 | mg | CONTRADICTS",
        "Artéméther-luméfantrine 20/120 'l'  | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 40/240 (mg) | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 40/240 \"mg\" | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 40/240 - mcg | 20/120 | mg | NOT_COMPARED",
        "Cotrimoxazole 1/2 dose              | 400/80 | mg | NOT_COMPARED",
        "Cotrimoxazole 1/2 comprimé/kg       | 400/80 | mg | NOT_COMPARED",
        "Cotrimoxazole 1/2 cp/kg             | 400/80 | mg | NOT_COMPARED",
        "Cotrimoxazole 3/4 ml                | 400/80 | mg | NOT_COMPARED",
        "Cotrimoxazole 0.4/0.08 (g)          | 400/80 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 80/480 'mg' comprimé | 20/120 | mg | CONTRADICTS",
        "Artéméther-luméfantrine 20/120 'mg' | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 40/240 'mg' 24 | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 40 'mg' | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 40/240/5 'mg' | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20/120 comprimé | 20/120 | mg | SAME",
        // Fourth review of #1819: a bottle is a count of the pack only on an item held in a volume.
        "Diazépam 10 mg 2 ml               | 10     | mg | NOT_COMPARED",
        "Diazépam 10 mg 1 flacon           | 10     | mg | NOT_COMPARED",
        "Diazépam 10 mg x 2 flacons        | 10     | mg | NOT_COMPARED",
        "Chlorhexidine 0,2 % 1 flacon      | 0,2    | %  | NOT_COMPARED",
        "Paracétamol 500 mg 16             | 500    | mg | NOT_COMPARED",
        "Paracétamol 500 mg 16 cp 3        | 500    | mg | NOT_COMPARED",
        "Cotrimoxazole 400 mg 20 cp et 80  | 400/80 | mg | NOT_COMPARED",
        "Amoxicilline 250 mg comprimé      | 250    | mg/5 mL | CONTRADICTS",
        "Amoxicilline 125 mg sirop         | 250    | mg/5 mL | NOT_COMPARED",
        "Paracétamol 250 mg/5 ml           | 500    | mg | NOT_COMPARED",
        // A combination named by its amounts alone is read in the item's unit.
        "Artéméther-luméfantrine 20/120    | 20/120 | mg | SAME",
        "Artéméther-luméfantrine 40/240    | 20/120 | mg | CONTRADICTS",
        "Artéméther-luméfantrine 120/20    | 20/120 | mg | CONTRADICTS",
        "Artéméther-luméfantrine 120/20 mg | 20/120 | mg | CONTRADICTS",
        "Artéméther/luméfantrine 20 mg/120 mg | 20/120 | mg | SAME",
        // Never more than was written: another count of amounts, a further number, a number read two ways.
        "Artéméther-luméfantrine 20/120/5  | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20/120 6  | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 1.000/120 | 20/120 | mg | NOT_COMPARED",
        "Artéméther-luméfantrine 20        | 20/120 | mg | NOT_COMPARED",
        // « co-trimoxazole » is one name: its amounts keep the order written, on either side.
        "Co-trimoxazole 400/80             | 400/80 | mg | SAME",
        "Co-trimoxazole 800/160            | 400/80 | mg | CONTRADICTS",
        "Co-trimoxazole 80/400 mg          | 400/80 | mg | NOT_COMPARED",
    })
    void aNameEditedAfterAPickIsReadAgainstThePicksStrength(String name, String strength, String unit,
                                                            ProductStrength.EditedName expected) {
        MedicationCatalogItem item = item(name.split(" ")[0], strength, unit);

        assertThat(ProductStrength.editedNameOf(name, item)).isEqualTo(expected);
        // What the alert and the check before the hand-over read is the same reading.
        assertThat(ProductStrength.nameContradictsItem(name, item))
            .isEqualTo(expected == ProductStrength.EditedName.CONTRADICTS);
    }

    /** Third review of #1819: under an everyday name, a linked order's tablets are counted with its item, as before. */
    @ParameterizedTest(name = "\"{0}\" on [{1} mg]: {2} is {3} mg")
    @CsvSource(delimiter = '|', value = {
        "Paracétamol 500 mg 16 cp              | 500 | 4 cp | 2000",
        "Paracétamol 500 mg (16 cp)            | 500 | 4 cp | 2000",
        "Paracétamol 500 mg, 16 cp             | 500 | 4 cp | 2000",
        "Paracétamol 500 mg 30 comprimés       | 500 | 4 cp | 2000",
        "Paracétamol 500 mg x 30               | 500 | 4 cp | 2000",
        "Paracétamol 500 mg x 16 cp            | 500 | 4 cp | 2000",
        "Paracétamol 500 mg plaquette de 10    | 500 | 4 cp | 2000",
        "Paracétamol 500                       | 500 | 4 cp | 2000",
        "Paracétamol enfant 250 mg boîte de 16 | 250 | 2 cp | 500",
        "Paracétamol effervescent 500 mg       | 500 | 2 cp | 1000",
        "Paracétamol adulte sécable 500 mg     | 500 | 2 cp | 1000",
    })
    void anEverydayNameOnItsItemIsReadWithTheItem(String name, String strength, String dose, double milligrams) {
        MedicationCatalogItem item = itemOfForm("Paracétamol", "Comprimé", strength, "mg");

        assertThat(ProductStrength.nameContradictsItem(name, item)).isFalse();
        assertThat(CdsRuleEngine.parseDoseMg(dose, 70d, item, name)).isEqualTo(milligrams);
        assertThat(cards(name, item, OrderedRoute.NOT_STATED)).isEmpty();
    }

    /** A text alone is read as it always was: amounts with no unit are no strength of their own. */
    @Test
    void amountsWithoutAUnitAreReadOnlyAgainstAnItem() {
        assertThat(ProductStrength.readsAStrength("Artéméther-luméfantrine 20/120")).isFalse();
        assertThat(ProductStrength.statesStrength("Artéméther-luméfantrine 20/120")).isTrue();
        assertThat(ProductStrength.milligramsInName("Artéméther-luméfantrine 20/120")).isEmpty();
        MedicationCatalogItem item = item("Artéméther/luméfantrine", "20/120", "mg");
        assertThat(ProductStrength.compare("Artéméther-luméfantrine 20/120", item))
            .isEqualTo(ProductStrength.Relation.UNREADABLE);
        // A long run of separators is read in linear time.
        String long1 = "Artéméther" + "-".repeat(200_000) + "luméfantrine " + "1/".repeat(100_000) + "1";
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(5),
            () -> ProductStrength.editedNameOf(long1, item));
    }

    /** Review of #1805: an item with no strength fields states its strength in a name, pack and all. */
    @ParameterizedTest(name = "item \"{0}\" / brand \"{1}\" reads {2}; \"{3}\" on it: {4}")
    @CsvSource(nullValues = "-", delimiter = '|', value = {
        "Paracétamol 1 g B/16              | -                         | 1000 mg | Paracétamol 500 mg | 500 mg against 1000 mg",
        "Paracétamol 1 g B/16              | -                         | 1000 mg | Paracétamol 1 g    | -",
        "Paracétamol 500 mg boîte de 16    | -                         | 500 mg  | Paracétamol 1 g    | 1000 mg against 500 mg",
        "Paracétamol 500 mg boîte de 16    | -                         | 500 mg  | Paracétamol 500 mg | -",
        "Paracétamol 1 000 mg              | -                         | 1000 mg | Paracétamol 500 mg | 500 mg against 1000 mg",
        "Paracétamol sirop 120 mg/5 mL (100 mL) | -                    | 120 mg/5 ml | Paracétamol 250 mg/5 mL | 250 mg/5 ml against 120 mg/5 ml",
        "Paracétamol                       | Doliprane 1 g B/8         | 1000 mg | Paracétamol 500 mg | 500 mg against 1000 mg",
        "Paracétamol                       | Doliprane 1 000 mg        | 1000 mg | Paracétamol 1 g    | -",
        // Still not understood, so still nothing concluded: a bare count, a number read two ways.
        "Paracétamol 1 g 8 cp              | -                         | -       | Paracétamol 500 mg | -",
        "Paracétamol 1.000 mg              | -                         | -       | Paracétamol 500 mg | -",
    })
    void anItemsNameIsReadLessItsPackAsAnOrdersNameIs(String nameFr, String brand, String reads, String order,
                                                     String conflict) {
        MedicationCatalogItem item = MedicationCatalogItem.builder().nameFr(nameFr).genericName("Paracétamol")
            .brandName(brand).build();
        item.setId(UUID.randomUUID());

        assertThat(ProductStrength.labelOf(item, Locale.ROOT).orElse(null)).isEqualTo(reads);
        assertThat(ProductStrength.disagreement(order, item, Locale.ROOT)
            .map(found -> found.named() + " against " + found.ofItem()).orElse(null)).isEqualTo(conflict);
        // The check before the hand-over reads the same item.
        assertThat(ProductStrength.compare(order, item) == ProductStrength.Relation.SAME)
            .isEqualTo(reads != null && conflict == null);
    }

    @Test
    void theRelationOfANameAndAnItemIsTheOneTheAlertReads() {
        MedicationCatalogItem tablet = itemOfForm("Paracétamol", "Comprimé", "500", "mg");

        assertThat(ProductStrength.relationOf("Paracétamol 0,5 g", tablet)).isEqualTo(ProductStrength.NameRelation.SAME);
        assertThat(ProductStrength.relationOf("Paracétamol 1 g", tablet))
            .isEqualTo(ProductStrength.NameRelation.OTHER_STRENGTH);
        assertThat(ProductStrength.relationOf("Paracétamol", tablet)).isEqualTo(ProductStrength.NameRelation.UNKNOWN);
        assertThat(ProductStrength.relationOf("Paracétamol 1 g", null)).isEqualTo(ProductStrength.NameRelation.UNKNOWN);
        assertThat(ProductStrength.relationOf(null, tablet)).isEqualTo(ProductStrength.NameRelation.UNKNOWN);
    }

    /** Defect 3 as reported: 50 mL of the typed syrup, three times a day, at a hospital that holds the tablet. */
    @Test
    void aVolumeOfATypedSyrupIsReadAtTheNamesConcentrationWhateverTheTabletItem() {
        MedicationCatalogItem tablet = itemOfForm("Paracétamol", "Comprimé", "500", "mg");
        String name = "Paracétamol 120 mg/5 mL sirop";

        // The item kept for the limits only (the order is not linked to it), and the item itself.
        assertThat(CdsRuleEngine.parseDoseMg("50 ml", 70d, null, name)).isEqualTo(1200d);
        assertThat(CdsRuleEngine.parseDoseMg("50 ml", 70d, tablet, name)).isEqualTo(1200d);
        String read = summaries(paracetamol(name, tablet, "50 ml", "3 fois par jour"));
        assertThat(read).contains("per administration").contains("1200");
        // A plain amount with no form recorded holds no concentration to contradict either.
        assertThat(CdsRuleEngine.parseDoseMg("5 ml", 70d, item("Ceftriaxone", "500", "mg"), "Ceftriaxone 1 g/10 ml"))
            .isEqualTo(500d);
        // Never guessed: a name that states none, one not understood, and an item of several amounts.
        assertThat(CdsRuleEngine.parseDoseMg("50 ml", 70d, tablet, "Paracétamol sirop")).isNull();
        assertThat(CdsRuleEngine.parseDoseMg("50 ml", 70d, tablet, "Paracétamol 1.000 mg/5 ml")).isNull();
        assertThat(CdsRuleEngine.parseDoseMg("5 ml", 70d, item("Amoxicilline/acide clavulanique", "500/125", "mg"),
            "Amoxicilline 250 mg/5 ml")).isNull();
        // Review of #1819 (M2): a liquid item recorded with a plain amount says nothing of what that amount is
        // per; the name's concentration is not read for it, and the dose stays unread as it was.
        for (String liquid : new String[] {"Sirop", "SYRUP", "SUSPENSION", "Suspension buvable", "DROPS", "INJECTION"}) {
            assertThat(CdsRuleEngine.parseDoseMg("10 ml", 20d, itemOfForm("Amoxicilline", liquid, "250", "mg"),
                "Amoxicilline 125 mg/5 ml")).as(liquid).isNull();
        }
        assertThat(CdsRuleEngine.parseDoseMg("10 ml", 20d, itemOfForm("Amoxicilline", "Gélule", "250", "mg"),
            "Amoxicilline 125 mg/5 ml")).isEqualTo(250d);
        // A concentration the syrup item does not have is still not read (the alert stops that order).
        assertThat(CdsRuleEngine.parseDoseMg("50 ml", 70d, itemOfForm("Paracétamol", "Sirop", "120", "mg/5 mL"),
            "Paracétamol 250 mg/5 mL sirop")).isNull();
    }

    @Test
    void aVeryLongFormOrNameIsReadInLinearTimeForItsForm() {
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> {
            for (String text : List.of("comprim".repeat(20000), "é".repeat(100000), "a ".repeat(50000),
                    "\u0301".repeat(100000), "cp-".repeat(30000))) {
                MedicationCatalogItem item = itemOfForm("Paracétamol", text, "500", "mg");
                ProductStrength.relationOf("Paracétamol 120 mg/5 mL", item);
                ProductStrength.relationOf("Paracétamol 500 mg " + text, itemOfForm("Paracétamol", "Sirop", "120", "mg/5 mL"));
            }
        });
    }

    /**
     * Review: a bare count of tablets beside the strength is the pack (« 500 mg 16 cp »), the take, or what the
     * amount is per (« 1000 mg / 2 tablets »), and the name does not say which. It is not interpreted: the name
     * is not understood, as on the base branch, so no item is refused for it, a linked order's tablets count
     * with the item's strength, and an order with no item is not converted. Row by row:
     * {@link StrengthReadingGoldenTest}.
     */
    @Test
    void aBareCountOfTabletsIsNotInterpreted() {
        MedicationCatalogItem tablet = item("Paracétamol", "500", "mg");
        MedicationCatalogItem oneGram = item("Paracétamol", "1", "g");

        for (String name : List.of("Paracétamol 500 mg 16 cp", "Paracétamol 500 mg 3 cp", "Paracétamol 500 mg (16 cp)",
                "Paracétamol 500 mg comprimé effervescent 16 cp", "Paracétamol 500 mg x 16 cp",
                "Paracétamol 16 cp 500 mg", "Paracétamol 1 g 8 cp", "Paracétamol 1 g 2 cp", "Paracétamol 1 g (2 cp)",
                "Paracétamol 1 g / 2 cp", "Paracétamol 1 g pour 2 cp", "Paracetamol 1000 mg per 2 tablets",
                "Paracétamol 1 g soit 2 cp", "Paracétamol 1 g = 2 cp", "Paracétamol 1 g - 2 cp")) {
            assertThat(ProductStrength.milligramsInName(name)).as(name).isEmpty();
            assertThat(ProductStrength.disagreement(name, tablet, Locale.ROOT)).as(name).isEmpty();
            assertThat(ProductStrength.disagreement(name, oneGram, Locale.ROOT)).as(name).isEmpty();
            assertThat(cards(name, tablet, OrderedRoute.NOT_STATED)).as(name).isEmpty();
            assertThat(CdsRuleEngine.parseDoseMg("2 cp", 70d, tablet, name)).as(name).isEqualTo(1000.0);
            assertThat(CdsRuleEngine.parseDoseMg("2 cp", 70d, null, name)).as(name).isNull();
        }
        // The pack its own word names is read past, also between brackets.
        for (String pack : List.of("Paracétamol 1 g boîte de 16", "Paracétamol 1 g boîte de 16 cp",
                "Paracétamol 1 g B/16", "Paracétamol 1 g (boîte de 16)", "Paracétamol 1 g (B/16)",
                "Paracétamol 1 g boîte de 2", "Paracétamol 1 g B/4", "Paracetamol 1 g box of 20 tablets")) {
            assertThat(ProductStrength.milligramsInName(pack)).as(pack).contains(new java.math.BigDecimal("1000"));
        }
    }

    /**
     * Review: an item's amounts follow the ingredients of the text they were read in. Read in its French name
     * and matched to the order of its generic name, the swapped order was accepted and the right one refused.
     */
    @Test
    void theItemsIngredientOrderIsTakenWhereItsAmountsWere() {
        String amoxFirst = "Amoxicilline/acide clavulanique";
        String clavFirst = "Acide clavulanique/amoxicilline";
        // The strength only in the French name, which lists the ingredients the other way than the generic name.
        MedicationCatalogItem inItsName = MedicationCatalogItem.builder().genericName(amoxFirst)
            .nameFr(clavFirst + " 125/500 mg").build();
        assertThat(ProductStrength.disagreement(amoxFirst + " 500/125 mg", inItsName, Locale.ROOT))
            .as("the same product, written in the generic name's order").isEmpty();
        assertThat(ProductStrength.disagreement(clavFirst + " 125/500 mg", inItsName, Locale.ROOT)).isEmpty();
        assertThat(ProductStrength.disagreement(amoxFirst + " 125/500 mg", inItsName, Locale.ROOT))
            .as("125 mg of amoxicilline is another product").isPresent();
        assertThat(ProductStrength.disagreement(clavFirst + " 500/125 mg", inItsName, Locale.ROOT)).isPresent();

        // Strength fields, and two names that list the ingredients in two orders: nothing says which the fields
        // follow. No order is claimed: the same amounts in any order are no conflict, as on the base branch.
        MedicationCatalogItem twoOrders = MedicationCatalogItem.builder().genericName(amoxFirst).nameFr(clavFirst)
            .strength("500/125").strengthUnit("mg").build();
        for (String order : List.of(amoxFirst + " 500/125 mg", amoxFirst + " 125/500 mg",
                clavFirst + " 125/500 mg", clavFirst + " 500/125 mg")) {
            assertThat(ProductStrength.disagreement(order, twoOrders, Locale.ROOT)).as(order).isEmpty();
        }
        assertThat(ProductStrength.disagreement(amoxFirst + " 1 g/125 mg", twoOrders, Locale.ROOT)).isPresent();

        // A name in another language lists other words: no order is claimed either.
        MedicationCatalogItem twoLanguages = MedicationCatalogItem.builder()
            .genericName("Amoxicillin/clavulanic acid").nameFr(amoxFirst).strength("500/125").strengthUnit("mg").build();
        assertThat(ProductStrength.disagreement(amoxFirst + " 125/500 mg", twoLanguages, Locale.ROOT)).isEmpty();

        // The strength in a brand name that lists no ingredient: the generic name's order is not lent to it.
        MedicationCatalogItem branded = MedicationCatalogItem.builder().genericName(amoxFirst)
            .nameFr("Augmentin 500/125 mg").build();
        assertThat(ProductStrength.disagreement(amoxFirst + " 125/500 mg", branded, Locale.ROOT)).isEmpty();
        assertThat(ProductStrength.disagreement(amoxFirst + " 500/125 mg", branded, Locale.ROOT)).isEmpty();

        // Every name agrees: the order is known, and swapped amounts are still a conflict.
        MedicationCatalogItem agreed = item(amoxFirst, "500/125", "mg");
        assertThat(ProductStrength.disagreement(amoxFirst + " 125/500 mg", agreed, Locale.ROOT)).isPresent();
        assertThat(ProductStrength.disagreement(clavFirst + " 125/500 mg", agreed, Locale.ROOT)).isEmpty();
    }

    @Test
    void aVeryLongNameOrDoseIsReadInLinearTime() {
        MedicationCatalogItem combination = item("Amoxicilline/acide clavulanique", "500/125", "mg");
        List<String> long5000 = List.of(
            "1" + ",".repeat(5000) + "1", ",".repeat(5000), "1" + ".,".repeat(2500), " ".repeat(5000) + "x",
            "a" + " /".repeat(2500), "a" + " + ".repeat(1666) + "b", "1,".repeat(2500), "(".repeat(5000),
            "1 ".repeat(2500), "et ".repeat(1666), "a" + " ".repeat(4998) + "/");
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> {
            for (String text : long5000) {
                CdsRuleEngine.statesARate(text);
                CdsRuleEngine.multipliesByTheWeight(text);
                CdsRuleEngine.isAllOfTheVolume(text);
                CdsRuleEngine.parseDoseMg("5 ml " + text, 20d, combination, text + " 125/500 mg");
                ProductStrength.disagreement(text + " 125/500 mg", combination, Locale.ROOT);
                ProductStrength.disagreement("Amoxicilline" + text + "acide clavulanique 125/500 mg", combination,
                    Locale.ROOT);
                ProductStrength.milligramsInName(text + " 500 mg");
                DoseRange.highEnd(text);
            }
        });
        // What the words are is unchanged: a decimal mark stays in its number, any other point or comma separates.
        assertThat(CdsRuleEngine.statesARate("2,5 ml/h")).isTrue();
        assertThat(CdsRuleEngine.statesARate("5 ml, par heure.")).isTrue();
        assertThat(CdsRuleEngine.isAllOfTheVolume("po, le matin.")).isTrue();
        assertThat(CdsRuleEngine.isAllOfTheVolume("po 2,5")).isFalse();
        assertThat(CdsRuleEngine.isAllOfTheVolume("po 1,,5")).isFalse();
    }

    @Test
    void theWordsAndTheIngredientsAreSplitWithNoUnboundedRepetition() throws ReflectiveOperationException {
        // The words of a dose are split one character at a time, by no pattern at all.
        assertThat(java.util.Arrays.stream(CdsRuleEngine.class.getDeclaredFields()).map(java.lang.reflect.Field::getName))
            .doesNotContain("BETWEEN_WORDS");
        java.lang.reflect.Field between = ProductStrength.class.getDeclaredField("BETWEEN_INGREDIENTS");
        between.setAccessible(true);
        String pattern = ((java.util.regex.Pattern) between.get(null)).pattern().replace("[/+]", "");
        assertThat(pattern).doesNotContain("*").doesNotContain("+");
    }

    @Test
    void noItemOrNoNameIsNoContradiction() {
        assertThat(ProductStrength.disagreement("Paracétamol 1 g", null, Locale.ROOT)).isEmpty();
        assertThat(ProductStrength.disagreement(null, item("Paracétamol", "500", "mg"), Locale.ROOT)).isEmpty();
        assertThat(cards("Paracétamol 1 g", null, OrderedRoute.NOT_STATED)).isEmpty();
    }

    // ── The card ──

    private final OrderedStrengthAgreementRule rule = new OrderedStrengthAgreementRule();

    private static Patient adult() {
        Patient patient = Patient.builder().build();
        patient.setId(UUID.randomUUID());
        patient.setDateOfBirth(LocalDate.now().minusYears(40));
        return patient;
    }

    private static CdsRuleContext context(String name, MedicationCatalogItem item, OrderedRoute route) {
        return new CdsRuleContext(adult(), UUID.randomUUID(), name, null, null, null, item, 70d, List.of(),
            List.of(), "3 fois par jour", null, null, null, ParacetamolFacts.NONE, route);
    }

    private List<CdsCard> cards(String name, MedicationCatalogItem item, OrderedRoute route) {
        return rule.evaluate(context(name, item, route));
    }

    @Test
    void aTabletNamedAtAnotherStrengthIsAHardStopThatNamesBoth() {
        List<CdsCard> cards = cards("Paracétamol 1 g", item("Paracétamol", "500", "mg"), OrderedRoute.NOT_STATED);

        assertThat(cards).singleElement().satisfies(card -> {
            assertThat(card.indicator()).isEqualTo(CdsCard.Indicator.CRITICAL);
            assertThat(card.blocksOverride()).isTrue();
            assertThat(OrderedStrengthAgreementRule.isCard(card)).isTrue();
            assertThat(card.summary()).contains("1000 mg").contains("500 mg");
            assertThat(card.needsReasonAtSignature()).isFalse();
        });
    }

    @Test
    void aSyrupNamedAtAnotherConcentrationIsAHardStopThatNamesBoth() {
        List<CdsCard> cards = cards("Paracétamol sirop 250 mg/5 mL", item("Paracétamol sirop", "120", "mg/5 mL"),
            OrderedRoute.of("PO", "SYRUP"));

        assertThat(cards).singleElement().satisfies(card -> {
            assertThat(card.blocksOverride()).isTrue();
            assertThat(card.summary()).contains("250 mg/5 ml").contains("120 mg/5 ml");
        });
    }

    @Test
    void theCardCarriesItsThreeWaysOut() {
        MedicationCatalogItem tablet = item("Paracétamol", "500", "mg");
        CdsCard card = cards("Paracétamol 1 g", tablet, OrderedRoute.NOT_STATED).get(0);

        assertThat(card.suggestions()).extracting(CdsSuggestion::uuid).containsExactly(
            OrderedStrengthAgreementRule.USE_ITEM_STRENGTH, OrderedStrengthAgreementRule.CHOOSE_OTHER_ITEM,
            OrderedStrengthAgreementRule.WITHOUT_CATALOGUE_ITEM);
        // The first rewrites the order to the item: its id and a name that states the item's own strength.
        Map<?, ?> theItem = (Map<?, ?>) card.suggestions().get(0).actions().get(0).resource();
        assertThat(theItem.get("medicationCatalogItemId")).isEqualTo(tablet.getId().toString());
        String rewritten = (String) theItem.get("medicationName");
        assertThat(ProductStrength.disagreement(rewritten, tablet, Locale.ROOT)).isEmpty();
        assertThat(ProductStrength.readsAStrength(rewritten)).isTrue();
        assertThat(cards(rewritten, tablet, OrderedRoute.NOT_STATED)).isEmpty();
        // The second searches the catalogue on the same medicine.
        Map<?, ?> search = (Map<?, ?>) card.suggestions().get(1).actions().get(0).resource();
        assertThat((String) search.get("search")).isEqualTo("Paracétamol");
    }

    @Test
    void aControlledItemIsNotOfferedTheWayOutWithoutACatalogueItem() {
        MedicationCatalogItem morphine = item("Morphine", "10", "mg");
        morphine.setControlled(true);

        CdsCard card = cards("Morphine 30 mg", morphine, OrderedRoute.NOT_STATED).get(0);

        assertThat(card.blocksOverride()).isTrue();
        assertThat(card.suggestions()).extracting(CdsSuggestion::uuid).containsExactly(
            OrderedStrengthAgreementRule.USE_ITEM_STRENGTH, OrderedStrengthAgreementRule.CHOOSE_OTHER_ITEM);
    }

    @Test
    void anItemThatIsNotTheOrderedProductIsLeftAlone() {
        // Written without a catalogue item, or a name that matches several: the item is kept for the limits only.
        OrderedRoute notTheProduct = OrderedRoute.of("PO", "TABLET").withFormOfAnUnidentifiedProduct();

        assertThat(cards("Paracétamol 1 g", item("Paracétamol", "500", "mg"), notTheProduct)).isEmpty();
    }

    @Test
    void anotherDrugAltogetherIsTheIdentityChecksCard() {
        assertThat(cards("Ibuprofène 400 mg", item("Paracétamol", "500", "mg"), OrderedRoute.NOT_STATED)).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "fr | Le nom indique 250 mg/5 ml, l’article du catalogue 120 mg/5 ml | Utilisez le dosage de l’article du catalogue | Prescrire sans article du catalogue",
        "en | The name states 250 mg/5 ml, the catalogue item 120 mg/5 ml | Use the catalogue item’s strength | Prescribe without a catalogue item",
        "es | El nombre indica 250 mg/5 ml, el artículo del catálogo 120 mg/5 ml | Use la concentración del artículo del catálogo | Prescribir sin artículo del catálogo",
    })
    void theCardIsWrittenInTheReadersLanguage(String language, String summary, String detail, String wayOut) {
        LocaleContextHolder.setLocale(Locale.forLanguageTag(language));
        rule.setCardText(new CdsCardText(com.example.hms.i18n.TestMessageSources.bundles()));

        CdsCard card = cards("Paracétamol sirop 250 mg/5 mL", item("Paracétamol sirop", "120", "mg/5 mL"),
            OrderedRoute.NOT_STATED).get(0);

        assertThat(card.summary()).isEqualTo(summary);
        assertThat(card.detail()).contains(detail);
        assertThat(card.suggestions()).extracting(CdsSuggestion::label).contains(wayOut)
            .allSatisfy(label -> assertThat(label).isNotBlank());
        assertThat(card.suggestions().get(0).label()).contains("120 mg/5 ml");
    }

    // ── The dose checks: silent while the contradiction stands, back once it is gone ──

    @Test
    void aCountOfTabletsIsNotReadWhileTheNameContradictsTheItem() {
        MedicationCatalogItem tablet = item("Paracétamol", "500", "mg");

        // Nothing says whether a tablet is 500 mg or 1 g: read as the item's, the dose would be halved.
        assertThat(CdsRuleEngine.parseDoseMg("3 cp", 70d, tablet, "Paracétamol 1 g")).isNull();
        assertThat(CdsRuleEngine.parseDoseMg("3 cp", 70d, tablet, "Paracétamol 500 mg")).isEqualTo(1500d);
        assertThat(CdsRuleEngine.parseDoseMg("3 cp", 70d, tablet, "Paracétamol")).isEqualTo(1500d);
        // A bare number in the name is no contradiction: the item's strength is used, as before.
        assertThat(CdsRuleEngine.parseDoseMg("3 cp", 70d, tablet, "Doliprane 1000")).isEqualTo(1500d);
    }

    @ParameterizedTest(name = "\"{0}\" on [{1} {2}]: the card and the dose agree")
    @CsvSource(nullValues = "-", delimiter = '|', value = {
        // name                    | strength | unit    | 3 mL in mg (- when the card stops the order)
        "Furosémide 33,3 mg/ml     | 100      | mg/3 ml | 100",
        "Furosémide 33.33 mg/ml    | 100      | mg/3 ml | 100",
        "Furosémide 100 mg/3 ml    | 33,3     | mg/ml   | 99.9",
        "Furosémide 10 mg/ml       | 1        | g/100 ml | 30",
        "Furosémide 100 mg/3 ml    | 100      | mg/3 ml | 100",
        "Furosémide 99 mg/ml       | 100      | mg/ml   | -",
        "Furosémide 32 mg/ml       | 100      | mg/3 ml | -",
        "Furosémide 30 mg/ml       | 100      | mg/3 ml | -",
    })
    void theCardAndTheDoseConversionAreOneComparison(String name, String strength, String unit, Double threeMl) {
        MedicationCatalogItem item = item("Furosémide", strength, unit);

        // Review: an order the card lets through has its volume read at the item's concentration, and an order
        // whose volume is not read is one the card stops. Never one without the other.
        assertThat(ProductStrength.nameContradictsItem(name, item)).isEqualTo(threeMl == null);
        assertThat(ProductStrength.milligramsPerMillilitre(item, name).isPresent()).isEqualTo(threeMl != null);
        Double read = CdsRuleEngine.parseDoseMg("3 ml", 70d, item, name);
        if (threeMl == null) {
            assertThat(read).isNull();
        } else {
            assertThat(read).isCloseTo(threeMl, org.assertj.core.data.Offset.offset(0.0001));
        }
    }

    private static List<CdsCard> paracetamol(String name, MedicationCatalogItem item, String dose, String frequency) {
        Double doseMg = CdsRuleEngine.parseDoseMg(dose, 70d, item, name);
        return new AdultParacetamolRule().evaluate(new CdsRuleContext(adult(), UUID.randomUUID(), name, null, null,
            doseMg, item, 70d, List.of(), List.of(), frequency, CdsRuleEngine.parseDoseUnits(dose), null, null,
            new ParacetamolFacts(true, List.of(), Set.of())).withRoute("PO", null));
    }

    private static String summaries(List<CdsCard> cards) {
        return String.join(" || ", cards.stream().map(CdsCard::summary).toList());
    }

    @Test
    void onceTheNameIsCorrectedThePerDoseAndDailyParacetamolAlertsCompute() {
        MedicationCatalogItem tablet = item("Paracétamol", "500", "mg");

        // The contradiction stands: the hard stop, and the paracetamol check reads no dose.
        assertThat(cards("Paracétamol 1 g", tablet, OrderedRoute.NOT_STATED)).hasSize(1);
        String unread = summaries(paracetamol("Paracétamol 1 g", tablet, "3 cp", "4 fois par jour"));
        assertThat(unread).doesNotContain("per administration").doesNotContain("is above the adult maximum");

        // The name is corrected to the item's strength: no hard stop, and 3 tablets are 1500 mg, 6000 mg a day.
        assertThat(cards("Paracétamol 500 mg", tablet, OrderedRoute.NOT_STATED)).isEmpty();
        String read = summaries(paracetamol("Paracétamol 500 mg", tablet, "3 cp", "4 fois par jour"));
        assertThat(read).contains("per administration").contains("1500")
            .contains("is above the adult maximum").contains("6000");
    }

    @Test
    void onceTheSyrupNameIsCorrectedTheDoseInMillilitresIsRead() {
        MedicationCatalogItem syrup = item("Paracétamol sirop", "120", "mg/5 mL");

        assertThat(CdsRuleEngine.parseDoseMg("50 ml", 70d, syrup, "Paracétamol sirop 250 mg/5 mL")).isNull();
        assertThat(CdsRuleEngine.parseDoseMg("50 ml", 70d, syrup, "Paracétamol sirop 120 mg/5 mL")).isEqualTo(1200d);
        String read = summaries(paracetamol("Paracétamol sirop 120 mg/5 mL", syrup, "50 ml", "4 fois par jour"));
        assertThat(read).contains("per administration").contains("1200").contains("is above the adult maximum");
    }
}
