package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Owner decision 2026-12-24 (class: two statements of one fact on an order, and a check that reads only one).
 * The name of an order states one strength and its catalogue item another: the order is refused on the server,
 * at the save and at the signature, by the hard stop the engine already had, whatever the client sends; the
 * card and its ways out exist in the three languages; an order signed earlier is stopped at the pharmacist's
 * verification and at dispensing. The way out without a catalogue item unlinks only a real contradiction, and
 * never a controlled item.
 */
@DisplayName("A name and a catalogue item that state two strengths: refused on the server, in three languages")
class OrderedStrengthAgreementGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Path RULE = MAIN.resolve("cdshooks/rules/OrderedStrengthAgreementRule.java");
    private static final Path SERVICE = MAIN.resolve("service/PrescriptionServiceImpl.java");
    private static final Path DISPENSE_CHECK = MAIN.resolve("service/pharmacy/DispenseVerificationService.java");
    private static final Path VERIFICATION = MAIN.resolve("service/pharmacy/PharmacistVerificationService.java");
    private static final Path ENGINE = MAIN.resolve("cdshooks/rules/CdsRuleEngine.java");

    private static String code(Path file) throws IOException {
        return SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8)).replace("\r\n", "\n");
    }

    private static String body(String code, String signature) {
        int start = code.indexOf(signature);
        assertThat(start).as(signature).isNotNegative();
        int next = code.indexOf("\n    }\n", start);
        assertThat(next).as("end of " + signature).isPositive();
        return code.substring(start, next);
    }

    @Test
    void theCardIsAHardStopAndCarriesItsWaysOut() throws IOException {
        String rule = code(RULE);
        assertThat(rule)
            .contains("CdsCard.Indicator.CRITICAL")
            .contains("CARD_UUID_PREFIX + UUID.randomUUID(), Boolean.TRUE)")
            .contains("ProductStrength.disagreement(typed, item)")
            .contains("!context.productIdentified()")
            .contains("USE_ITEM_STRENGTH").contains("CHOOSE_OTHER_ITEM").contains("WITHOUT_CATALOGUE_ITEM");
        // No card of this rule is ever passed with a reason: it never asks for one.
        assertThat(rule).doesNotContain("heldAtSignature").doesNotContain("reviewRequired");
    }

    @Test
    void theSaveRefusesAHardStopBeforeItReadsAnyOverride() throws IOException {
        String run = body(code(SERVICE), "private List<CdsCard> runCdsRuleEngine(");
        int refused = run.indexOf("refuseHardStop(advisories);");
        int override = run.indexOf("request.getForceOverride()");
        assertThat(refused).isPositive();
        assertThat(override).isGreaterThan(refused);
        assertThat(body(code(SERVICE), "private void refuseHardStop(List<CdsCard> advisories)"))
            .contains("card.blocksOverride()").contains("String refusal = hardStopRefusal(card);").contains("throw new CdsCriticalBlockException(refusal, advisories)");
    }

    @Test
    void theSignatureRunsTheChecksAgainAndRefusesAHardStop() throws IOException {
        String service = code(SERVICE);
        assertThat(service).contains("refuseHardStopAtSigning(prescription)");
        String atSigning = body(service, "private List<CdsCard> refuseHardStopAtSigning(Prescription prescription)");
        assertThat(atSigning).contains("evaluateSavedOrder(prescription)").contains("card.blocksOverride()")
            .contains("String refusal = hardStopRefusal(card);").contains("throw new CdsCriticalBlockException(refusal, cards)");
        // The refusal says its own reason, not the absolute maximum's.
        assertThat(body(service, "private static String hardStopRefusal(CdsCard card)"))
            .contains("OrderedStrengthAgreementRule.isCard(card)").contains("\"prescription.cds.strengthConflict\"");
    }

    @Test
    void theWayOutUnlinksOnlyARealContradictionAndNeverAControlledItem() throws IOException {
        assertThat(body(code(SERVICE), "private static boolean declinesLinkTo("))
            .contains("asksNoCatalogItem(request)").contains("!item.isControlled()")
            .contains("ProductStrength.nameContradictsItem(request.getMedicationName(), item)");
    }

    @Test
    void theDoseIsNotReadFromACountWhileTheContradictionStands() throws IOException {
        assertThat(code(ENGINE)).contains("ProductStrength.nameContradictsItem(medicationName, item)");
    }

    @Test
    void anOrderSignedEarlierIsStoppedAtThePharmacy() throws IOException {
        String classify = body(code(DISPENSE_CHECK), "public static DispensedProductMatch classify(Prescription rx, MedicationCatalogItem prescribed,");
        int conflict = classify.indexOf("ProductStrength.nameContradictsItem(rx.getMedicationName(), own)");
        int linkedPasses = classify.indexOf("if (linked) {");
        assertThat(conflict).isPositive();
        assertThat(linkedPasses).as("the link passes only after the strength is read").isGreaterThan(conflict);

        String verify = body(code(VERIFICATION), "private Prescription verifyInTransaction(UUID prescriptionId, String note)");
        int refused = verify.indexOf("refuseStrengthConflict(prescription);");
        int stamped = verify.indexOf("setPharmacistVerifiedAt(");
        assertThat(refused).isPositive();
        assertThat(stamped).isGreaterThan(refused);
    }

    private static Properties bundle(String name) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = OrderedStrengthAgreementGuardTest.class.getResourceAsStream("/i18n/" + name + ".properties")) {
            assertThat(in).as(name).isNotNull();
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return properties;
    }

    @Test
    void theCardItsWaysOutAndItsRefusalsExistInTheThreeLanguages() throws IOException {
        List<String> pharmacy = List.of("cds.orderedStrength.summary", "cds.orderedStrength.detail",
            "cds.orderedStrength.action.useItem", "cds.orderedStrength.action.chooseItem",
            "cds.orderedStrength.action.noItem", "pharmacy.check.nameStrengthConflict",
            "pharmacy.r7.nameStrengthConflict");
        List<String> clinical = List.of("cds.source.orderedStrength", "prescription.cds.strengthConflict");
        for (String language : List.of("", "_en", "_fr", "_es")) {
            Properties texts = bundle("messages-pharmacy" + language);
            for (String key : pharmacy) {
                assertThat(texts.getProperty(key)).as(key + language).isNotBlank();
            }
            // Both strengths, side by side.
            assertThat(texts.getProperty("cds.orderedStrength.summary")).contains("{0}").contains("{1}");
            assertThat(texts.getProperty("pharmacy.r7.nameStrengthConflict")).contains("{0}").contains("{1}");
            Properties clinicalTexts = bundle("messages-clinical" + language);
            for (String key : clinical) {
                assertThat(clinicalTexts.getProperty(key)).as(key + language).isNotBlank();
            }
        }
        for (String key : pharmacy) {
            String english = bundle("messages-pharmacy_en").getProperty(key);
            assertThat(bundle("messages-pharmacy_fr").getProperty(key)).as(key + " in French").isNotEqualTo(english);
            assertThat(bundle("messages-pharmacy_es").getProperty(key)).as(key + " in Spanish").isNotEqualTo(english);
        }
        assertThat(bundle("messages-pharmacy_fr").getProperty("cds.orderedStrength.summary"))
            .isEqualTo("Le nom indique {0}, l’article du catalogue {1}");
    }
}
