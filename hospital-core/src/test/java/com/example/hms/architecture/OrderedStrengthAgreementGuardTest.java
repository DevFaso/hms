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

    // ── Review: one question, asked before every path that hands a product over, verifies or routes an order ──

    private static final Path DISPENSE = MAIN.resolve("service/pharmacy/DispenseServiceImpl.java");
    private static final Path ROUTING = MAIN.resolve("service/pharmacy/StockOutRoutingServiceImpl.java");
    private static final String GATE = "refuseStrengthConflict(prescription);";

    /** What marks a file as writing a fill, completing a hand-over, stamping a verification or routing an order. */
    private static final java.util.regex.Pattern HAND_OVER_WRITE = java.util.regex.Pattern.compile(
        "dispenseMapper\\.toEntity\\(|\\.completePreparedFill\\(|setPharmacistVerifiedAt\\(LocalDateTime|routingMapper\\.toEntity\\(");

    /** The files that do, each asking the one question. */
    private static final java.util.Set<String> ASKS_THE_QUESTION = java.util.Set.of(
        "service/pharmacy/DispenseServiceImpl.java",
        "service/pharmacy/PharmacistVerificationService.java",
        "service/pharmacy/StockOutRoutingServiceImpl.java");

    /** The public writes of the dispensing service and of the routing service, and why each is or is not gated. */
    private static final java.util.Map<String, String> DISPENSE_WRITES = java.util.Map.of(
        "createDispense", "delegates to createDispenseTransactionally",
        "markReadyForCollection", "delegates to markReadyForCollectionTransactionally",
        "createDispenseTransactionally", "GATED through validateFill",
        "markReadyForCollectionTransactionally", "GATED through validateFill",
        "handOver", "GATED",
        "cancelReady", "takes a prepared fill back: nothing leaves",
        "cancelDispense", "reverses a fill: nothing leaves",
        "getDispense", "a read");
    private static final java.util.Map<String, String> ROUTING_WRITES = java.util.Map.of(
        "routeToPartner", "GATED",
        "printForPatient", "the paper carries the prescriber's own words, the name; no catalogue item is read",
        "backOrder", "the order waits for stock; the fill that follows is gated",
        "partnerRespond", "the partner's answer to an offer that was gated when it was sent",
        "confirmPartnerDispense", "records what a partner already handed over; refusing would lose the record",
        "partnerNoShow", "closes an offer; nothing leaves");

    private static java.util.Set<String> publicMethodsReturning(String code, String type) {
        java.util.Set<String> names = new java.util.TreeSet<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\n    public " + type + " (\\w+)\\(").matcher(code);
        while (m.find()) {
            names.add(m.group(1));
        }
        return names;
    }

    @Test
    void everyFileThatHandsOverVerifiesOrRoutesAsksTheOneQuestion() throws IOException {
        java.util.Set<String> writers = new java.util.TreeSet<>();
        try (java.util.stream.Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String rel = MAIN.relativize(file).toString().replace('\\', '/');
                if (!rel.startsWith("repository/") && !rel.startsWith("mapper/")
                        && HAND_OVER_WRITE.matcher(code(file)).find()) {
                    writers.add(rel);
                }
            }
        }
        assertThat(writers)
            .as("a file writes a fill, completes a hand-over, stamps a verification or routes an order: it asks"
                + " DispenseVerificationService.refuseStrengthConflict before, and is listed here%s", SourceScan.MANDATE)
            .isEqualTo(new java.util.TreeSet<>(ASKS_THE_QUESTION));
        for (String file : ASKS_THE_QUESTION) {
            assertThat(code(MAIN.resolve(file))).as(file).contains(GATE);
        }
        // One function decides: the refusal is thrown in one place.
        assertThat(code(DISPENSE_CHECK)).containsOnlyOnce("\"pharmacy.r7.nameStrengthConflict\"");
        assertThat(code(VERIFICATION)).doesNotContain("\"pharmacy.r7.nameStrengthConflict\"")
            .contains("productCheck.refuseStrengthConflict(prescription);");
    }

    @Test
    void everyFillOneStepOrPreparedWithALotOrNonePassesTheQuestionFirst() throws IOException {
        String dispense = code(DISPENSE);
        assertThat(publicMethodsReturning(dispense, "DispenseResponseDTO"))
            .as("a new public write of the dispensing service is classified here: gated, or why not")
            .isEqualTo(new java.util.TreeSet<>(DISPENSE_WRITES.keySet()));
        // Every fill is built from validateFill, which asks before the verification at the counter and the stock.
        String validate = body(dispense, "private FillContext validateFill(DispenseRequestDTO dto, String openPreparationKey)");
        int asked = validate.indexOf("dispenseVerificationService." + GATE);
        assertThat(asked).isPositive();
        assertThat(validate.indexOf("requirePharmacistVerification(")).isGreaterThan(asked);
        assertThat(validate.indexOf("loadStockLotIfPresent(")).isGreaterThan(asked);
        assertThat(dispense.split("dispenseMapper\\.toEntity\\(", -1).length - 1)
            .as("every fill written comes from validateFill")
            .isEqualTo(dispense.split("= validateFill\\(dto", -1).length - 1);
        String handOver = body(dispense, "public DispenseResponseDTO handOver(UUID dispenseId, HandOverRequestDTO request)");
        int askedAtHandOver = handOver.indexOf("dispenseVerificationService." + GATE);
        assertThat(askedAtHandOver).isPositive();
        assertThat(handOver.indexOf("dispenseVerificationService.verify(")).isGreaterThan(askedAtHandOver);
    }

    @Test
    void everyVerificationStampAndThePartnerRouteAskFirst() throws IOException {
        String verification = code(VERIFICATION);
        String[] beforeEachStamp = verification.split("setPharmacistVerifiedAt\\(LocalDateTime", -1);
        assertThat(beforeEachStamp.length).as("the separate step and the attestation at the counter").isEqualTo(3);
        for (int i = 0; i < beforeEachStamp.length - 1; i++) {
            String method = beforeEachStamp[i].substring(beforeEachStamp[i].lastIndexOf("\n    p"));
            assertThat(method).as("a verification stamp asks first").contains(GATE);
        }
        String routing = code(ROUTING);
        assertThat(publicMethodsReturning(routing, "RoutingDecisionResponseDTO"))
            .as("a new public write of the routing service is classified here: gated, or why not")
            .isEqualTo(new java.util.TreeSet<>(ROUTING_WRITES.keySet()));
        String partner = body(routing, "public RoutingDecisionResponseDTO routeToPartner(UUID prescriptionId, RoutingDecisionRequestDTO dto)");
        int asked = partner.indexOf("dispenseVerificationService." + GATE);
        assertThat(asked).isPositive();
        assertThat(partner.indexOf("pharmacyRepository.findById(")).isGreaterThan(asked);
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

    /* -- The bedside (owner decision 2026-12-24) ---------------------------------------------------- */

    private static final Path NURSE = MAIN.resolve("service/impl/NurseTaskServiceImpl.java");
    private static final Path BEDSIDE = MAIN.resolve("service/emar/StrengthConflictAtBedside.java");
    private static final java.util.regex.Pattern ADMINISTRATION_WRITE =
        java.util.regex.Pattern.compile("\\.(?:setAdministeredAt|administeredAt)\\(");
    private static final java.util.regex.Pattern BEDSIDE_GATE_CALL =
        java.util.regex.Pattern.compile("\\brequireStrengthConflictAcknowledged\\(");
    private static final java.util.regex.Pattern BEDSIDE_GATE_DEFINITION = java.util.regex.Pattern.compile(
        "private [\\w.]+Acknowledgement requireStrengthConflictAcknowledged\\(");

    /** Files that write the fields of a dose without recording an administration, and why. */
    private static final java.util.Map<String, String> NOT_ADMINISTRATIONS = java.util.Map.of(
        "model/MedicationAdministrationRecord.java", "the entity itself (its builder and setters)");

    /**
     * The nurse's write entry points and what each does with the conflict. A new public method of the nurse
     * service that takes an administration or a verification request is classified here or fails.
     */
    private static final java.util.Map<String, String> NURSE_WRITES = java.util.Map.of(
        "recordMedicationAdministration", "gated with the nurse's acknowledgement (reason and strength given)",
        "verifyMedicationAdministration", "the bedside check: answers with the conflict, records no dose",
        "confirmAdministrationWitness", "confirms a witness's password: records no dose");

    private static int count(java.util.regex.Pattern pattern, String text) {
        java.util.regex.Matcher matcher = pattern.matcher(text);
        int found = 0;
        while (matcher.find()) {
            found++;
        }
        return found;
    }

    @Test
    void everyWriteThatRecordsAnAdministrationAsksTheBedsideQuestion() throws IOException {
        java.util.Map<String, String> missing = new java.util.TreeMap<>();
        int scanned = 0;
        try (java.util.stream.Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String name = MAIN.relativize(file).toString().replace('\\', '/');
                String src = code(file);
                int writes = count(ADMINISTRATION_WRITE, src);
                if (!src.contains("MedicationAdministrationRecord") || writes == 0 || NOT_ADMINISTRATIONS.containsKey(name)) {
                    continue;
                }
                scanned++;
                int calls = count(BEDSIDE_GATE_CALL, src) - count(BEDSIDE_GATE_DEFINITION, src);
                if (calls < writes) {
                    missing.put(name, writes + " administration write(s), " + calls + " strength question(s)");
                }
            }
        }
        assertThat(scanned).as("files that record an administration").isPositive();
        assertThat(missing).as("an administration recorded without the strength question").isEmpty();
    }

    @Test
    void theNurseWriteEntryPointsAreClassified() throws IOException {
        String nurse = code(NURSE);
        java.util.Set<String> taking = new java.util.TreeSet<>();
        java.util.regex.Matcher method = java.util.regex.Pattern.compile(
            "\n    public [\\w.<>]+ (\\w+)\\(([^)]*)\\)").matcher(nurse);
        while (method.find()) {
            String parameters = method.group(2);
            if (parameters.contains("NurseMedicationAdministrationRequestDTO") || parameters.contains("MarVerificationRequestDTO")
                    || method.group(1).toLowerCase(java.util.Locale.ROOT).contains("administrationwitness")
                        && !method.group(1).startsWith("list")) {
                taking.add(method.group(1));
            }
        }
        assertThat(taking).containsExactlyInAnyOrderElementsOf(NURSE_WRITES.keySet());
        // The witness confirmation writes no dose, so it cannot pass one the gate would refuse.
        String witness = body(nurse, "confirmAdministrationWitness(");
        assertThat(witness).doesNotContain("marRepository.save(").doesNotContain("AdministeredAt(");
        // The bedside check answers with the conflict, and the list reads it for every row at once.
        assertThat(body(nurse, "public MarVerificationResponseDTO verifyMedicationAdministration("))
            .contains("strengthConflict.conflictOf(");
        assertThat(body(nurse, "public List<NurseMedicationTaskResponseDTO> getMedicationTasks("))
            .contains("withStrengthConflicts(tasks, ward);");
        assertThat(body(nurse, "private void withStrengthConflicts(")).contains("strengthConflict.conflictsOf(")
            .doesNotContain("conflictOf(");
    }

    @Test
    void theBedsideAsksTheGatesOwnComparisonAndOnlyForAGivenDose() throws IOException {
        String bedside = code(BEDSIDE);
        String rule = body(bedside, "public Acknowledgement requireAcknowledged(");
        assertThat(rule).contains("status != MedicationAdministrationStatus.GIVEN")
            .contains("productCheck.strengthConflictDetailOf(rx)")
            .contains("ClinicalOverrideReason.isSufficient(reason)");
        // Owner decision 2026-12-24: a controlled medicine is not blocked; it only words the missing reason's
        // refusal, so the flag is read after the reason is found missing and throws nothing of its own.
        assertThat(rule.indexOf("conflict.controlled()")).isGreaterThan(rule.indexOf("reason == null"));
        assertThat(rule).doesNotContain("if (conflict.controlled())");
        // Review: the answer is to the pair the nurse was shown. One the order no longer states is refused,
        // and an answer with no conflict left is refused too, never dropped.
        assertThat(rule).contains("answer.saw(conflict.strengths())")
            .contains("nurse.mar.strengthConflict.noLongerStated")
            .contains("nurse.mar.strengthConflict.changed");
        // The audit keeps ids and strengths: never the nurse's free text.
        assertThat(body(bedside, "public void recordAfterCommit(")).doesNotContain("ack.reason()")
            // One notice per dose: the notice's reference is the dose given, never the order alone.
            .contains("noticeFor(rx, ack, plain, hospitalId, administrationId)");
        assertThat(bedside).contains("item.setReferenceId(administrationId != null ? administrationId : rx.getId())");
        // The strength given is kept as it is read, never as it was typed.
        assertThat(rule).contains("DispenseVerificationService.strengthStated(given)");
        // The nurse's acknowledgement replaces no pharmacist: the verification gate stands before it, and only
        // its words change when the cause is the conflict.
        String gate = body(code(NURSE), "private void requirePharmacistVerification(");
        assertThat(gate).contains("pharmacistVerificationService.blocksAdministration(rx)")
            .contains("nurse.mar.strengthConflict.pharmacistVerification")
            .contains("nurse.mar.pharmacistVerificationRequired").doesNotContain("requireAcknowledged");
        // No second comparison: the bedside never reads a strength itself to decide.
        assertThat(rule).doesNotContain("ProductStrength.");
        assertThat(bedside).doesNotContain("OrderedDrugIdentity").doesNotContain("nameContradictsItem");
        // The list's batch reads no item one order at a time, and shares the single read's comparison.
        String check = code(DISPENSE_CHECK);
        String batch = body(check, "public java.util.Map<UUID, ProductStrength.Disagreement> strengthConflictsOf(");
        assertThat(batch).contains("findByHospital_IdAndIdIn(hospitalId, ids)")
            .contains("findByHospitalIdAndCodeIn(hospitalId, codes)").contains("conflictBetween(rx, own)")
            .doesNotContain("findByIdAndHospital_Id(").doesNotContain("findByHospitalIdAndCode(")
            .doesNotContain("findAllById(").doesNotContain("ownItemOf(");
        assertThat(body(check, "public java.util.Optional<OrderStrengthConflict> strengthConflictDetailOf("))
            .contains("conflictBetween(rx, ownItemOf(rx))");
    }

    @Test
    void theBedsideTextsExistInTheThreeLanguages() throws IOException {
        List<String> keys = List.of("nurse.mar.strengthConflict.reasonRequired", "nurse.mar.strengthConflict.controlled",
            "nurse.mar.strengthConflict.givenRequired", "nurse.mar.strengthConflict.givenTooLong",
            "nurse.mar.strengthConflict.recordLine", "nurse.mar.strengthConflict.noteTooLong",
            "nurse.mar.strengthConflict.notice.title", "nurse.mar.strengthConflict.notice.body",
            "nurse.mar.strengthConflict.pharmacistVerification", "nurse.mar.strengthConflict.givenUnreadable");
        for (String language : List.of("", "_en", "_fr", "_es")) {
            Properties texts = bundle("messages-clinical" + language);
            for (String key : keys) {
                assertThat(texts.getProperty(key)).as(key + language).isNotBlank();
            }
            assertThat(texts.getProperty("nurse.mar.strengthConflict.reasonRequired")).contains("{0}").contains("{1}");
            assertThat(texts.getProperty("nurse.mar.strengthConflict.recordLine")).contains("{2}").contains("{3}");
        }
        for (String key : keys) {
            String english = bundle("messages-clinical_en").getProperty(key);
            assertThat(bundle("messages-clinical_fr").getProperty(key)).as(key + " in French").isNotEqualTo(english);
            assertThat(bundle("messages-clinical_es").getProperty(key)).as(key + " in Spanish").isNotEqualTo(english);
        }
    }
}
