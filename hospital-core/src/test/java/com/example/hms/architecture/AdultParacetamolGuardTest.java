package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA round 34 (adult paracetamol, class: a dose limit one path does not reach). Every prescribing
 * path, the CDS hooks and the signature run the one engine, and the engine is the one place a rule
 * context is built, so no path can reach the rules without the paracetamol facts. (A CDS hook sends
 * no frequency, so there the daily total counts one dose of its draft: tasklist.md.) The rule stays
 * what the guidance calls it, an alert, with one card above that: the contraindication, which saves
 * only with a reason. CR-02 (provisional, awaiting the named approver): a finding outside the limits
 * stays a warning on the draft and holds the signature for the prescriber's exception. No hard stop
 * or review was asked, and raising another card is a clinician's decision, not a side effect.
 */
@DisplayName("Adult paracetamol: one engine reaches every path, and its cards stay alerts")
class AdultParacetamolGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Path RULE = MAIN.resolve("cdshooks/rules/AdultParacetamolRule.java");
    private static final Path ENGINE = MAIN.resolve("cdshooks/rules/CdsRuleEngine.java");
    /** QA D1515: a read of a patient's prescriptions, the repository's patient finders, whatever the field is called. */
    private static final java.util.regex.Pattern PRESCRIPTION_READ =
        java.util.regex.Pattern.compile("(?i)prescriptions?+(?:Repository)?+\\.(?:findByPatient_Id|findSentAcross)");

    private static List<Path> javaSources() throws IOException {
        try (Stream<Path> walk = Files.walk(MAIN)) {
            return walk.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }

    private static String code(Path file) throws IOException {
        return SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void onlyTheEngineBuildsARuleContext() throws IOException {
        Set<String> builders = new TreeSet<>();
        for (Path source : javaSources()) {
            if (code(source).contains("new CdsRuleContext(")) {
                builders.add(MAIN.relativize(source).toString().replace('\\', '/'));
            }
        }
        // CR-01: the record's own copy with a route is the only other: it keeps every field it was built with.
        assertThat(builders).containsExactlyInAnyOrder("cdshooks/rules/CdsRuleEngine.java",
            "cdshooks/rules/CdsRuleContext.java");
    }

    @Test
    void theEngineReadsTheFactsForEveryContext() throws IOException {
        assertThat(code(ENGINE)).contains("readParacetamolFacts(patient, hospitalId, proposedMedicationName, catalogItem, excludedPrescriptionId, order.takeHome())")
            .contains("return paracetamolFacts.read(patient, hospitalId, name, item, editedOrderId, takeHome);");
    }

    @Test
    void theRuleOnlyEverAlerts() throws IOException {
        assertThat(code(RULE))
            .contains("ALERT = CdsCard.Indicator.WARNING")
            .containsOnlyOnce("Indicator.CRITICAL")
            .contains("contraindication.detail")
            // The contraindication, and the held finding: never a hardStop, never a reviewRequired.
            .contains("null, null, null, UUID.randomUUID().toString(), null, null, Boolean.TRUE);")
            .contains("null, null, null, UUID.randomUUID().toString(), null, null, Boolean.TRUE, key);")
            .contains("null, null, null, UUID.randomUUID().toString());");
    }

    /**
     * CR-03 and the review of this wave: the exposure is read after the dose commits and in a transaction
     * of its own, so a failed read cannot undo a dose, and the MAR takes no patient lock: death recording
     * writes the patient and then its orders, the opposite order of a MAR write.
     */
    @Test
    void theExposureIsReadOutsideTheDoseAndTheMarTakesNoPatientLock() throws IOException {
        assertThat(code(MAIN.resolve("service/emar/ParacetamolExposureCheck.java")))
            .contains("propagation = Propagation.REQUIRES_NEW")
            .doesNotContain("readOnly");
        assertThat(code(MAIN.resolve("service/impl/NurseTaskServiceImpl.java")))
            .contains("TransactionCallbacks.afterCommit(")
            .doesNotContain("lockByIdUnscoped");
    }

    /**
     * QA D1515 (class: an "active" list read with a status set of its own, which counted a draft as an
     * order the patient takes). Every CDS file that reads a patient's prescriptions keeps only the ones
     * {@code CdsRuleEngine.inForce} keeps, the one reading of {@code PrescriptionStatus.isInForce()}, and
     * none holds a status set of its own.
     */
    @Test
    void everyCdsReaderOfOrdersCountsOnlyOrdersInForce() throws IOException {
        Path cds = MAIN.resolve("cdshooks");
        Set<String> readers = new TreeSet<>();
        Set<String> ownSets = new TreeSet<>();
        for (Path source : javaSources()) {
            if (!source.startsWith(cds)) {
                continue;
            }
            String code = code(source);
            String name = MAIN.relativize(source).toString().replace('\\', '/');
            if (code.contains("Set<PrescriptionStatus>") || code.contains("PrescriptionStatus.DRAFT")
                || code.contains("PrescriptionStatus.CANCELLED")) {
                ownSets.add(name);
            }
            if (PRESCRIPTION_READ.matcher(code).find()) {
                readers.add(name);
                // QA D1523: the engine's context also keeps proposals, for the duplicate and interaction
                // warnings only (theContextsOtherOrdersReachOnlyTheDuplicateAndInteractionRules).
                assertThat(java.util.regex.Pattern.compile(name.endsWith("/CdsRuleEngine.java")
                        ? "CdsRuleEngine::inForceOrProposed\\b" : "CdsRuleEngine::inForce\\b").matcher(code).find())
                    .as(name + ": its read of the orders keeps only orders in force (the engine: and proposals)")
                    .isTrue();
            }
        }
        assertThat(ownSets).as("a status set of its own beside PrescriptionStatus.isInForce()").isEmpty();
        // The readers: the engine's context, the paracetamol facts, the BPA engine, and the orders other hospitals
        // wrote (QA R117-J-09), which never hold a proposal. A new one is checked above.
        assertThat(readers).containsExactlyInAnyOrder("cdshooks/rules/CdsRuleEngine.java",
            "cdshooks/rules/ParacetamolFactsReader.java", "cdshooks/bpa/BpaRuleEngine.java",
            "cdshooks/rules/OtherHospitalOrders.java");
        assertThat(code(MAIN.resolve("cdshooks/rules/CdsRuleEngine.java")))
            .contains("return order != null && order.getStatus() != null && order.getStatus().isInForce();")
            .contains("return inForce(order) || (order != null && order.getStatus() != null && order.getStatus().isProposal());");
    }

    /**
     * QA D1523 (class: a warning between two drafts lost because drafts left every list). The engine's
     * context carries the orders in force AND the proposals (drafts, orders waiting for a signature), so
     * the duplicate and interaction warnings name another order the patient may soon be on. Only those
     * two rules read that list: an exposure total or a dose limit that read it would count a draft again
     * (QA D1515), so any other reader fails here.
     */
    @Test
    void theContextsOtherOrdersReachOnlyTheDuplicateAndInteractionRules() throws IOException {
        Set<String> readers = new TreeSet<>();
        for (Path source : javaSources()) {
            String code = code(source);
            String name = MAIN.relativize(source).toString().replace('\\', '/');
            if (!name.endsWith("/CdsRuleContext.java") && code.contains("CdsRuleContext")
                && (code.contains(".activePrescriptions()") || code.contains(".activePrescriptionRxnorms()"))) {
                readers.add(name);
            }
        }
        assertThat(readers).as("a reader of the context's other orders, which include drafts (QA D1523)"
                + SourceScan.MANDATE)
            .containsExactlyInAnyOrder("cdshooks/rules/DuplicateMedicationOrderRule.java",
                "cdshooks/rules/DrugDrugInteractionRule.java");
    }

    @Test
    void childrenStayWithThePaediatricRule() throws IOException {
        assertThat(code(RULE)).contains("PediatricDoseRule.isAdult(context.patient())")
            .contains("PediatricDoseRule.dosesOnADosingDay(")
            .doesNotContain("Period.between");
    }

    /**
     * QA R117-D-16 (class: a dose read in mg without what states the concentration, so a syrup's mL were "not
     * read" and no limit judged them). The engine has no mg reading of a product's dose that leaves out the name
     * the order was written with, and each caller gives the name of the order whose dose it reads.
     */
    @Test
    void everyDoseReadInMgCarriesTheNameThatMayStateTheConcentration() throws IOException {
        String engine = code(ENGINE);
        assertThat(engine)
            .contains("static Double parseDoseMg(String dosage, Double weightKg, MedicationCatalogItem item, String medicationName)")
            .doesNotContain("static Double parseDoseMg(String dosage, Double weightKg, MedicationCatalogItem item)")
            .doesNotContain("static Double parseLabelledDoseMg(String dosage, Double weightKg, MedicationCatalogItem item)")
            .contains("parseDoseMg(proposedDosage, weight, strengthItem, proposedMedicationName)")
            // An item that stands for several products gives its limits, never its strength.
            .contains("strengthItem = strengthUnknown || order.productAmbiguous() ? null : catalogItem;")
            .contains("ProductStrength.milligramsPerMillilitre(item, medicationName)");
        assertThat(code(RULE))
            .contains("CdsRuleEngine.parseLabelledDoseMg(dose.dose(), weightKg(), dose.item(), dose.name())")
            .contains("CdsRuleEngine.parseLabelledDoseMg(rx.getDosage(), weightKg(), other.item(), rx.getMedicationName())");
        // A new reader of a dose in mg goes through the engine's reading: none parses a dose on its own.
        java.util.regex.Pattern ownReading = java.util.regex.Pattern.compile("parse(?:Labelled)?DoseMg\\(");
        Set<String> readers = new TreeSet<>();
        for (Path source : javaSources()) {
            if (ownReading.matcher(code(source)).find()) {
                readers.add(MAIN.relativize(source).toString().replace('\\', '/'));
            }
        }
        assertThat(readers).containsExactlyInAnyOrder("cdshooks/rules/CdsRuleEngine.java",
            "cdshooks/rules/AdultParacetamolRule.java");
    }
}
