package com.example.hms.architecture;

import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.PrescriptionRoutingDecision;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.service.i18n.PatientLocaleResolver;
import com.example.hms.service.notification.PatientMessageGate;
import com.example.hms.service.pharmacy.partner.PartnerOfferLine;
import com.example.hms.service.pharmacy.partner.PartnerPharmacySmsTransport;
import com.example.hms.service.pharmacy.partner.PartnerSmsPrivacyGate;
import com.example.hms.service.pharmacy.partner.PartnerSmsTemplates;
import com.example.hms.service.pharmacy.partner.SmsPartnerNotificationChannel;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * K4-M3 rule (c), for the whole class: an SMS to a third party (today, a partner pharmacy; anybody who is
 * not the patient and not the hospital's own staff) never carries the patient's name or initials, an
 * allergy, a diagnosis or the prescriber's override reason. Those stay on the printed ordonnance.
 * <ul>
 *   <li>every {@code sms.partner.*} template is classified as going to the pharmacy or to the patient: a
 *       new one fails until it is;</li>
 *   <li>no pharmacy-bound template's own words name the patient, an allergy, a diagnosis or an override,
 *       in any locale, and its placeholders are fed by parameters that are none of those;</li>
 *   <li>the code that writes a pharmacy-bound SMS reads none of those facts off the prescription;</li>
 *   <li>only the partner channel reaches the pharmacy transport, and every path that builds or sends an
 *       offer runs the privacy gate (consent, sensitive medicines) first;</li>
 *   <li>an offer built from a prescription stuffed with the patient's identity and clinical notes carries
 *       none of them.</li>
 * </ul>
 */
@DisplayName("A third-party SMS carries no patient identity, allergy, diagnosis or override (K4-M3)")
class ThirdPartySmsMinimisationGuardTest {

    private static final Path BUNDLES = Path.of("src/main/resources/i18n");
    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Path PARTNER = MAIN.resolve("service/pharmacy/partner");

    /** The partner templates that go to the PHARMACY (a third party). */
    private static final Set<String> TO_PHARMACY = Set.of(
        "sms.partner.offer", "sms.partner.offer.partial", "sms.partner.quantity", "sms.partner.reminder",
        "sms.partner.autoRejected", "sms.partner.superseded", "sms.partner.withdrawn",
        "sms.partner.heldForReview", "sms.partner.medicationFallback");

    /** The partner templates that go to the PATIENT (their own pharmacy notices). */
    private static final Set<String> TO_PATIENT = Set.of(
        "sms.partner.patientAccepted", "sms.partner.patientDispensed", "sms.partner.pharmacyFallback");

    /** Words that name the patient, an allergy, a diagnosis or an override, in EN, FR and ES. */
    private static final Pattern FORBIDDEN_WORDS = Pattern.compile("(?iu)patient|pacient|allerg|alerg|diagnos|"
        + "diagnóst|override|despite|malgré|pese a|passage outre|initial|motif|motivo|reason|né le|born|nacid");

    /** Parameter names that would feed one of those facts into a pharmacy-bound placeholder. */
    private static final Pattern FORBIDDEN_PARAMETER = Pattern.compile(
        "(?i)patient|initial|allerg|diagnos|override|reason|rationale|note|instruction");

    /** Reads off a prescription (or its patient) that a pharmacy-bound SMS writer must never make. */
    private static final Pattern FORBIDDEN_READ = Pattern.compile("\\.(?:getPatient|getFirstName|getLastName|"
        + "getMiddleName|getFullName|getDateOfBirth|getOverrideReason|getAllerg\\w*|getNotes|getInstructions|"
        + "getStructuredInstructions|getPatientInstructionJson|getEducationMaterialJson|getClarification\\w*|"
        + "getWithdrawalReason|getPharmacistVerificationNote|getPediatricDoseReviewReason|getDiagnos\\w*|"
        + "getIcdCode|getAlerts|getDecidedForPatient)\\s*+\\(|SmsPatientLabel|PrescriptionAllergyNotice|initials\\(");

    /** The methods that write the pharmacy's offer ({file, method}; {file, null} = the whole file). */
    private static final List<String[]> OFFER_WRITERS = List.of(
        new String[] {"service/pharmacy/partner/PartnerOfferLine.java", null},
        new String[] {"service/pharmacy/partner/PartnerSmsTemplates.java", null},
        new String[] {"service/pharmacy/partner/SmsPartnerNotificationChannel.java", "prescriptionOfferBody"},
        new String[] {"service/pharmacy/partner/SmsPartnerNotificationChannel.java", "sendPrescriptionOffer"},
        new String[] {"service/pharmacy/partner/SmsPartnerNotificationChannel.java", "line"},
        new String[] {"service/pharmacy/partner/SmsPartnerNotificationChannel.java", "remainderLabel"},
        new String[] {"service/impl/PrescriptionSmsDispatchServiceImpl.java", "buildSmsBody"});

    @Test
    @DisplayName("every partner template is classified as going to the pharmacy or to the patient")
    void everyPartnerTemplateIsClassified() throws IOException {
        Set<String> keys = new TreeSet<>();
        for (Path bundle : bundles()) {
            for (String key : load(bundle).stringPropertyNames()) {
                if (key.startsWith("sms.partner.")) {
                    keys.add(key);
                }
            }
        }
        assertThat(keys).as("partner templates found").isNotEmpty();
        List<String> unclassified = keys.stream()
            .filter(k -> !TO_PHARMACY.contains(k) && !TO_PATIENT.contains(k)).toList();
        assertThat(unclassified).as("a new partner SMS template: decide who reads it, and if it is the "
            + "pharmacy it may carry the reference and the line only (K4-M3 rule (c))").isEmpty();
        List<String> stale = Stream.concat(TO_PHARMACY.stream(), TO_PATIENT.stream())
            .filter(k -> !keys.contains(k)).toList();
        assertThat(stale).as("a classified template that no longer exists: remove it here").isEmpty();
    }

    @Test
    @DisplayName("no pharmacy-bound template names the patient, an allergy, a diagnosis or an override")
    void pharmacyTemplatesNameNoProtectedFact() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path bundle : bundles()) {
            Properties properties = load(bundle);
            for (String key : TO_PHARMACY) {
                String text = properties.getProperty(key);
                if (text == null) {
                    continue;
                }
                Matcher m = FORBIDDEN_WORDS.matcher(text);
                if (m.find()) {
                    offenders.add(bundle.getFileName() + " " + key + " (« " + m.group() + " »)");
                }
            }
        }
        assertThat(offenders).as("a pharmacy-bound SMS names the patient, an allergy, a diagnosis or an "
            + "override: the pharmacy reads the reference and the line, the rest is on the ordonnance").isEmpty();
    }

    @Test
    @DisplayName("the parameters that fill a pharmacy-bound template are none of the protected facts")
    void pharmacyTemplateParametersAreMinimal() throws IOException {
        String source = SourceScan.stripComments(read(PARTNER.resolve("PartnerSmsTemplates.java")));
        Pattern method = Pattern.compile("public\\s+String\\s+(\\w+)\\s*\\(([^)]*)\\)");
        Matcher m = method.matcher(source);
        List<String> offenders = new ArrayList<>();
        int pharmacyMethods = 0;
        while (m.find()) {
            String body = SourceScan.methodBody(source, m.group(1));
            boolean toPharmacy = body != null && TO_PHARMACY.stream().anyMatch(k -> body.contains("\"" + k + "\""));
            if (!toPharmacy) {
                continue;
            }
            pharmacyMethods++;
            Matcher bad = FORBIDDEN_PARAMETER.matcher(m.group(2));
            if (bad.find()) {
                offenders.add(m.group(1) + "(" + m.group(2).trim() + ")");
            }
        }
        assertThat(pharmacyMethods).as("PartnerSmsTemplates writes the pharmacy's messages").isGreaterThan(5);
        assertThat(offenders).as("a pharmacy-bound template takes a parameter that carries the patient, an "
            + "allergy, a diagnosis, an override or free text").isEmpty();
    }

    @Test
    @DisplayName("the code that writes a pharmacy's offer reads no patient identity and no clinical note")
    void offerWritersReadNoProtectedFact() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (String[] writer : OFFER_WRITERS) {
            String source = SourceScan.stripComments(read(MAIN.resolve(writer[0])));
            String scanned = writer[1] == null ? source : SourceScan.methodBody(source, writer[1]);
            if (scanned == null) {
                offenders.add(writer[0] + "#" + writer[1] + " is gone (update OFFER_WRITERS)");
                continue;
            }
            Matcher m = FORBIDDEN_READ.matcher(scanned);
            if (m.find()) {
                offenders.add(writer[0] + (writer[1] != null ? "#" + writer[1] : "") + " reads « " + m.group() + " »");
            }
        }
        assertThat(offenders).as("a pharmacy-bound SMS writer reads the patient, an allergy, a diagnosis, an "
            + "override or free text off the prescription (K4-M3 rule (c))").isEmpty();
    }

    @Test
    @DisplayName("only the partner channel reaches the pharmacy, and every offer path runs the privacy gate first")
    void everyOfferPathIsGated() throws IOException {
        List<String> transportUsers = new ArrayList<>();
        List<String> ungated = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                String name = file.getFileName().toString();
                String code = SourceScan.stripComments(read(file));
                if (code.contains("sms.partner.offer") && !name.equals("PartnerSmsTemplates.java")) {
                    ungated.add(name);
                }
                if (code.contains("PartnerPharmacySmsTransport") && !name.equals("PartnerPharmacySmsTransport.java")) {
                    transportUsers.add(name);
                }
                if (name.equals("SmsPartnerNotificationChannel.java") || name.equals("PartnerNotificationChannel.java")) {
                    continue;
                }
                int offer = firstOf(code, ".sendPrescriptionOffer(", ".prescriptionOfferBody(");
                if (offer < 0) {
                    continue;
                }
                int gate = code.indexOf("privacyGate.requireOfferAllowed(");
                if (gate < 0 || gate > offer) {
                    ungated.add(name);
                }
            }
        }
        assertThat(transportUsers).as("the raw pharmacy transport is used outside the partner channel")
            .containsExactly("SmsPartnerNotificationChannel.java");
        assertThat(ungated).as("a path that builds or sends a partner offer without running "
            + "PartnerSmsPrivacyGate.requireOfferAllowed first (consent, sensitive medicines)").isEmpty();
        String channel = SourceScan.stripComments(read(PARTNER.resolve("SmsPartnerNotificationChannel.java")));
        assertThat(SourceScan.methodBody(channel, "sendPrescriptionOffer"))
            .as("the channel checks the gate once more before the offer leaves")
            .contains("privacyGate.offerPermitted(");
    }

    @Test
    @DisplayName("an offer built from a prescription full of patient and clinical detail carries none of it")
    void anOfferCarriesOnlyTheReferenceAndTheLine() {
        PartnerSmsTemplates templates = new PartnerSmsTemplates(TestMessageSources.bundles());
        MedicationCatalogItemRepository catalog = mock(MedicationCatalogItemRepository.class);
        UUID itemId = UUID.randomUUID();
        MedicationCatalogItem item = MedicationCatalogItem.builder().nameFr("Amoxicilline").form("gélule")
            .strength("500").strengthUnit("mg").build();
        when(catalog.findById(itemId)).thenReturn(Optional.of(item));
        PartnerPharmacySmsTransport transport = mock(PartnerPharmacySmsTransport.class);
        PartnerSmsPrivacyGate gate = mock(PartnerSmsPrivacyGate.class);
        when(gate.offerPermitted(any(), any())).thenReturn(true);
        SmsPartnerNotificationChannel channel = new SmsPartnerNotificationChannel(transport,
            mock(PatientMessageGate.class), templates, mock(PatientLocaleResolver.class));
        channel.setOfferLine(new PartnerOfferLine(catalog, templates));
        channel.setPrivacyGate(gate);

        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        patient.setFirstName("Zébulon");
        patient.setLastName("Quartzmarqueur");
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setPatient(patient);
        rx.setHospital(hospital);
        rx.setMedicationName("Amoxicilline");
        rx.setMedicationCatalogItemId(itemId);
        rx.setDosage("1");
        rx.setDoseUnit("gélule");
        rx.setQuantity(new BigDecimal("20.00"));
        rx.setQuantityUnit("gélules");
        rx.setFrequency("3 fois par jour");
        rx.setInstructions("INSTRUCTION-SECRETE");
        rx.setNotes("NOTE-SECRETE");
        rx.setAllergiesReviewed(true);
        rx.setOverrideReason("MOTIF-SECRET");
        rx.setAllergyReviewRationale("RATIONALE-SECRETE");
        rx.setClarificationReason("CLARIFICATION-SECRETE");
        PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder().prescription(rx).build();
        decision.setId(UUID.randomUUID());
        Pharmacy pharmacy = Pharmacy.builder().name("Pharmacie du Marché").phoneNumber("+22670000000").build();
        pharmacy.setId(UUID.randomUUID());

        channel.sendPrescriptionOffer(decision, rx, pharmacy);
        ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
        verify(transport).send(any(), sent.capture());
        String built = channel.prescriptionOfferBody(decision, rx);

        for (String body : List.of(sent.getValue(), built)) {
            assertThat(body)
                .contains(channel.buildRefToken(decision))
                .contains("Amoxicilline 500 mg gélule")
                .contains("qté 20 gélules");
            assertThat(body.toLowerCase(Locale.ROOT))
                .doesNotContain("zébulon", "quartzmarqueur", "z.q", "z. q", "zq", "secret", "allerg", "3 fois");
        }
    }

    @Test
    @DisplayName("a free-text dose or unit travels only when it reads as a strength or a known unit")
    void freeTextDoseAndUnitsAreSentOnlyWhenTheyAreWhatTheyClaim() {
        PartnerSmsTemplates templates = new PartnerSmsTemplates(TestMessageSources.bundles());
        PartnerOfferLine offerLine = new PartnerOfferLine(mock(MedicationCatalogItemRepository.class), templates);
        Prescription rx = new Prescription();
        rx.setMedicationName("Amoxicilline");
        rx.setDosage("500");
        rx.setDoseUnit("mg");
        rx.setQuantity(new BigDecimal("20"));
        rx.setQuantityUnit("gélules");
        assertThat(offerLine.of(rx, true)).isEqualTo("Amoxicilline 500 mg, qté 20 gélules");

        // Anything else typed in those fields stays off the SMS: no catalogue item vouches for it.
        rx.setDosage("500 mg pour son VIH");
        rx.setDoseUnit("mg");
        rx.setQuantityUnit("gélules (Zébulon, voir dossier)");
        String line = offerLine.of(rx, true);
        assertThat(line).isEqualTo("Amoxicilline, qté 20");
        assertThat(line.toLowerCase(Locale.ROOT)).doesNotContain("vih", "zébulon", "dossier");

        rx.setDosage("1");
        rx.setDoseUnit("cp matin et soir, ZQ");
        assertThat(offerLine.of(rx, false)).isEqualTo("Amoxicilline");

        rx.setDosage("2,5 ml");
        rx.setDoseUnit(null);
        assertThat(offerLine.of(rx, false)).isEqualTo("Amoxicilline 2,5 ml");
        assertThat(PartnerOfferLine.safeQuantityUnit(" Flacons ")).isEqualTo("Flacons");
        assertThat(PartnerOfferLine.safeQuantityUnit("flacon de Zébulon")).isNull();
    }

    private static int firstOf(String code, String... needles) {
        int first = -1;
        for (String needle : needles) {
            int i = code.indexOf(needle);
            if (i >= 0 && (first < 0 || i < first)) {
                first = i;
            }
        }
        return first;
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    private static List<Path> bundles() throws IOException {
        try (Stream<Path> files = Files.list(BUNDLES)) {
            return files.filter(f -> f.getFileName().toString().endsWith(".properties")).sorted().toList();
        }
    }

    private static Properties load(Path bundle) throws IOException {
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(bundle, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }
}
