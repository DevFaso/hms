package com.example.hms.architecture;

import com.example.hms.enums.MedicationDispensingClass;
import com.example.hms.model.medication.ApprovedContent;
import com.example.hms.model.medication.MedicationCatalogItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r117: the counter sale offered prescription-only medicines with no prescription; only controlled ones were
 * refused. The class: a path that lets a medicine leave the pharmacy to a customer with neither a prescription
 * of the system nor the paper prescription recorded on the sale.
 *
 * <p>This guard keeps the class closed:
 * <ul>
 *   <li>a SALE stock movement is written by the counter sale alone, so no second sale path can skip the rule;</li>
 *   <li>the counter sale judges every priced line before it saves, and its idempotent answer comes before
 *       anything is priced (a retry records nothing new);</li>
 *   <li>the dispensing class is approved content, defaults to unclassified, and nothing classifies medicines
 *       in a migration.</li>
 * </ul>
 */
@DisplayName("QA r117: a prescription-only medicine leaves the counter only against a recorded paper prescription")
class CounterSalePrescriptionOnlyGuardTest {

    private static final Path MAIN = Path.of("src/main/java");
    private static final Path SALE_SERVICE =
        MAIN.resolve("com/example/hms/service/pharmacy/PharmacySaleServiceImpl.java");

    @Test
    @DisplayName("only the counter sale writes a SALE stock movement")
    void onlyTheCounterSaleWritesASaleMovement() throws IOException {
        List<String> writers = new ArrayList<>();
        try (var paths = Files.walk(MAIN)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(path);
                if (source.contains(".transactionType(StockTransactionType.SALE)")
                        || source.contains("setTransactionType(StockTransactionType.SALE)")) {
                    writers.add(path.getFileName().toString());
                }
            }
        }
        assertThat(writers)
            .as("a new path that sells stock must apply the prescription-only rule of the counter sale "
                + "(CounterSalePaperPrescription) and be added to this guard")
            .containsExactly("PharmacySaleServiceImpl.java");
    }

    @Test
    @DisplayName("the sale is judged after pricing and before the save; a keyed retry answers before both")
    void theRuleSitsBetweenPricingAndTheSave() throws IOException {
        String source = Files.readString(SALE_SERVICE);
        String create = source.substring(source.indexOf("public PharmacySaleResponseDTO createSale("));
        create = create.substring(0, create.indexOf("\n    }\n"));

        int keyedAnswer = create.indexOf("findKeyedSale(");
        int priced = create.indexOf("priced.add(price(");
        int rule = create.indexOf("requirePaperPrescription(priced, paper)");
        int save = create.indexOf("saveKeyed(sale)");
        assertThat(keyedAnswer).isPositive();
        assertThat(priced).isGreaterThan(keyedAnswer);
        assertThat(rule).as("the prescription-only rule reads the priced lines").isGreaterThan(priced);
        assertThat(save).as("nothing is saved before the rule").isGreaterThan(rule);
        assertThat(source)
            .as("a controlled substance stays refused at the counter whatever its class")
            .contains("pharmacy.sale.controlledNeedsPrescription");
    }

    @Test
    @DisplayName("the dispensing class is approved content and starts unclassified")
    void theClassIsApprovedContentAndStartsUnclassified() throws Exception {
        var field = MedicationCatalogItem.class.getDeclaredField("dispensingClass");
        assertThat(field.getAnnotation(ApprovedContent.class))
            .as("set through the approval circuit, as the controlled flag").isNotNull();
        assertThat(new MedicationCatalogItem().getDispensingClass()).isEqualTo(MedicationDispensingClass.UNCLASSIFIED);
        assertThat(MedicationCatalogItem.builder().build().getDispensingClass())
            .isEqualTo(MedicationDispensingClass.UNCLASSIFIED);

        String migration = Files.readString(Path.of(
            "src/main/resources/db/migration/V779__medication_dispensing_class_and_paper_prescription.sql"));
        assertThat(migration).contains("DEFAULT 'UNCLASSIFIED'");
        assertThat(migration.toUpperCase(java.util.Locale.ROOT))
            .as("no medicine is classified by a migration: that is a pharmacist's decision")
            .doesNotContain("UPDATE ").doesNotContain("'PRESCRIPTION_ONLY'").doesNotContain("'OVER_THE_COUNTER'");
    }
}
