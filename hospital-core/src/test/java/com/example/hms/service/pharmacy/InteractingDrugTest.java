package com.example.hms.service.pharmacy;

import com.example.hms.enums.InteractionSeverity;
import com.example.hms.model.medication.DrugInteraction;
import com.example.hms.model.medication.MedicationCatalogItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R117-D-01: an ordered medicine is matched to the interaction list by its code or by its name. No medicine
 * registered on the catalogue screen has a code, so warfarin and ibuprofen were ordered together with no word.
 */
class InteractingDrugTest {

    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");

    private static InteractingDrug typed(String name) {
        return InteractingDrug.of(name, null, null, null);
    }

    private static MedicationCatalogItem item(String nameFr, String generic) {
        return MedicationCatalogItem.builder().nameFr(nameFr).genericName(generic).build();
    }

    private static DrugInteraction row(String code1, String name1, String code2, String name2, InteractionSeverity severity) {
        return DrugInteraction.builder().drug1Code(code1).drug1Name(name1).drug2Code(code2).drug2Name(name2)
            .severity(severity).active(true).build();
    }

    @ParameterizedTest(name = "{0} is {1}")
    @CsvSource({
        "Warfarine 5 mg comprimé, warfarin", "Warfarina, warfarin",
        "Ibuprofène 400 mg, ibuprofen", "Ibuprofeno, ibuprofen",
        "Acide acétylsalicylique 100 mg, aspirin", "Ácido acetilsalicílico, aspirin", "Aspirine, aspirin",
        "Acétylsalicylate de lysine, aspirin",
        "Rifampicine 300 mg, rifampicin", "Rifampin, rifampicin",
        "Théophylline LP, theophylline", "Teofilina, theophylline",
        "Lévothyroxine 50 µg, levothyroxine", "Levotiroxina, levothyroxine",
        "Méthotrexate, methotrexate", "Metotrexato, methotrexate",
        "Digoxine, digoxin", "Furosémide 40 mg, furosemide", "Quinine, quinine", "Quinina, quinine",
        "Clarithromycine, clarithromycin", "Claritromicina, clarithromycin",
        "Chlorure de potassium 10 %, potassium chloride", "Cloruro de potasio, potassium chloride",
        "Pénicilline V, penicillin V", "Phénoxyméthylpénicilline, penicillin V",
        "Cotrimoxazole 480 mg, trimethoprim/sulfamethoxazole", "Co-trimoxazole, trimethoprim/sulfamethoxazole",
        "Bactrim forte, trimethoprim/sulfamethoxazole",
        "Sulfaméthoxazole + triméthoprime, trimethoprim/sulfamethoxazole",
        "Éthinylestradiol + lévonorgestrel, ethinylestradiol", "Etinilestradiol, ethinylestradiol"
    })
    void aNameReadsAsTheListedDrug(String ordered, String listed) {
        assertThat(typed(ordered).is("0", listed)).isTrue();
    }

    @ParameterizedTest(name = "{0} is not {1}")
    @CsvSource({
        "Quinidine, quinine", "Triméthoprime, trimethoprim/sulfamethoxazole", "Chlorure de sodium 0.9 %, potassium chloride",
        "Benzylpénicilline, penicillin V", "Losartan potassium, potassium chloride", "Paracétamol 500 mg, ibuprofen"
    })
    void anotherDrugIsNot(String ordered, String listed) {
        assertThat(typed(ordered).is("0", listed)).isFalse();
    }

    @Test
    @DisplayName("the catalogue item says what the drug is when the typed name does not")
    void theItemNamesTheDrug() {
        InteractingDrug drug = InteractingDrug.of("Coumadine 5 mg", null, item("Coumadine", "Warfarine sodique"), null);

        assertThat(drug.is("11289", "warfarin")).isTrue();
        assertThat(typed("Coumadine 5 mg").is("11289", "warfarin")).as("nothing says what this brand is").isFalse();
    }

    @Test
    @DisplayName("a code still names the drug, and a hospital's own number does not")
    void codes() {
        assertThat(InteractingDrug.of("X", "11289", null, null).is("11289", "warfarin")).isTrue();
        assertThat(InteractingDrug.of("X", null, null, "11289").is("11289", "warfarin")).isTrue();
        assertThat(InteractingDrug.of("X", "war-01", null, null).is("WAR-01", null)).isTrue();

        MedicationCatalogItem numbered = item("Vitamine C", "Acide ascorbique");
        numbered.setCode("703");
        assertThat(InteractingDrug.of("Vitamine C", "703", numbered, null).is("703", "amiodarone")).isFalse();
    }

    @Test
    @DisplayName("a row with no name and no matching code is no drug at all")
    void aNamelessRowMatchesNothing() {
        assertThat(typed("Ibuprofène").is("1", null)).isFalse();
        assertThat(typed("Ibuprofène").is(null, " ")).isFalse();
        assertThat(typed("Ibuprofène").is("1", "(retired)")).isFalse();
    }

    @Test
    @DisplayName("one pair of drugs is one warning, the most severe, whichever order wrote it")
    void aPairIsNamedOnce() {
        List<DrugInteraction> list = List.of(
            row("3407", "digoxin", "703", "amiodarone", InteractionSeverity.MODERATE),
            row("733", "amiodarone", "6835", "digoxin", InteractionSeverity.MAJOR),
            row("11289", "warfarin", "703", "amiodarone", InteractionSeverity.MAJOR));

        assertThat(typed("Digoxine").interactionsWith(typed("Amiodarone 200 mg"), list)).singleElement()
            .satisfies(found -> assertThat(found.getSeverity()).isEqualTo(InteractionSeverity.MAJOR));
        assertThat(typed("Amiodarone 200 mg").interactionsWith(typed("Digoxine"), list)).hasSize(1);
        assertThat(typed("Digoxine").interactionsWith(typed("Digoxine"), list)).isEmpty();
    }

    @Test
    @DisplayName("a retired row warns of nothing")
    void aRetiredRow() {
        DrugInteraction retired = row("11289", "warfarin", "5640", "ibuprofen", InteractionSeverity.MAJOR);
        retired.setActive(false);

        assertThat(typed("Warfarine").interactionsWith(typed("Ibuprofène"), List.of(retired))).isEmpty();
    }

    /** Every drug the migrations seed is recognised by its own name: a new seed is read, or this fails. */
    @Test
    void everySeededDrugIsFoundByItsName() throws IOException {
        Map<String, String> seeded = new TreeMap<>();
        Pattern pair = Pattern.compile("'(\\d{3,7})'\\s*,\\s*'([^']{2,60})'");
        try (Stream<Path> files = Files.list(MIGRATIONS)) {
            for (Path file : files.filter(f -> f.getFileName().toString().contains("drug_interaction")).toList()) {
                Matcher m = pair.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (m.find()) {
                    seeded.put(m.group(2), m.group(1));
                }
            }
        }
        assertThat(seeded).hasSizeGreaterThan(20);
        seeded.forEach((name, code) -> assertThat(typed(name).is("0", name)).as(name).isTrue());
    }
}
