package com.example.hms.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1729 (F2): a registration the desk deactivated keeps its row ({@code active = false}), so
 * {@code existsByPatientIdAndHospitalId} answers « yes » for a patient who has left the desk. The desk activation
 * paths (reveal, re-send, SMS status, invitation) used it and still handed a portal code over.
 *
 * <p>Two rules:
 * <ol>
 *   <li>The desk paths that act on the patient's portal account or contact channels decide with
 *       {@code findByPatientIdAndHospitalIdAndActiveTrue}, never the any-state check.</li>
 *   <li>Every other production use of the any-state check is frozen below with the reason it is right. Under QA
 *       D1476 a deactivated registration keeps the record, its history and the care readable and writable
 *       (emergency care is never refused); only new desk visits are refused, by
 *       {@code PatientRegistrationGuard.refuseDeactivatedRegistration}. A new use fails here until it is either
 *       the active check or listed with its reason.</li>
 * </ol>
 */
class RegistrationActiveCheckGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Pattern ANY_STATE_CHECK = Pattern.compile("\\bexistsByPatientIdAndHospitalId\\s*+\\(");
    private static final String ACTIVE_CHECK = "findByPatientIdAndHospitalIdAndActiveTrue(";

    /** Desk paths on the patient's account or contact channels: only an ACTIVE registration lets them act. */
    private static final Map<String, String> ACTIVE_ONLY = Map.of(
        "service/UserRoleHospitalAssignmentServiceImpl.java",
        "desk activation: reveal, re-send, SMS status, invitation state",
        "controller/PatientRecipientVerificationController.java",
        "desk sends / confirms a code to the patient's phone or e-mail",
        "service/notification/PatientChannelPreferenceService.java",
        "desk reads / changes the account's channel choices, which apply at every hospital");

    private static final String RECORD = "the record and its history stay readable after deactivation (QA D1476)";
    private static final String CARE = "care on a deactivated registration is not refused; only new desk visits are"
        + " (QA D1476, PatientRegistrationGuard.refuseDeactivatedRegistration)";

    /** File → number of any-state checks, with why each is right. */
    private static final Map<String, Allowed> ANY_STATE = Map.ofEntries(
        Map.entry("controller/PatientDisclosureController.java", new Allowed(1, "accounting of past disclosures: " + RECORD)),
        Map.entry("security/chart/RestrictedChartGate.java", new Allowed(1, "chart read gate: " + RECORD)),
        Map.entry("service/support/PatientChartAccess.java", new Allowed(2, "chart read: " + RECORD)),
        Map.entry("service/PatientServiceImpl.java", new Allowed(3, "patient read and search at the hospital: " + RECORD)),
        Map.entry("service/PatientRecordPdfService.java", new Allowed(1, "record export: " + RECORD)),
        Map.entry("service/FrontDeskVisitHistoryService.java", new Allowed(1, "visit history: " + RECORD)),
        Map.entry("service/ReceptionServiceImpl.java", new Allowed(3,
            "desk snapshot and open-visit reads show the deactivated state (" + RECORD
                + "); the waitlist call is followed by refuseDeactivatedRegistration")),
        Map.entry("service/support/PatientRegistrationGuard.java", new Allowed(1,
            "the clinical-write choke point (QA D401): " + CARE)),
        Map.entry("service/EncounterServiceImpl.java", new Allowed(1,
            "encounter write; walk-ins refuse a deactivated registration separately, emergencies never: " + CARE)),
        Map.entry("service/LabOrderServiceImpl.java", new Allowed(2, "lab order: " + CARE)),
        Map.entry("service/impl/ImagingOrderServiceImpl.java", new Allowed(2, "imaging order: " + CARE)),
        Map.entry("service/impl/ProcedureOrderServiceImpl.java", new Allowed(1, "procedure order: " + CARE)),
        Map.entry("service/impl/UltrasoundServiceImpl.java", new Allowed(1, "ultrasound order: " + CARE)),
        Map.entry("service/impl/ConsultationServiceImpl.java", new Allowed(1, "consultation request: " + CARE)),
        Map.entry("service/impl/GeneralReferralServiceImpl.java", new Allowed(1, "referral: " + CARE)),
        Map.entry("service/impl/AdmissionServiceImpl.java", new Allowed(1, "admission, emergency ones included: " + CARE)),
        Map.entry("service/BillingInvoiceServiceImpl.java", new Allowed(1,
            "an invoice for care already given is not lost when the registration is deactivated")),
        Map.entry("service/PatientHospitalRegistrationServiceImpl.java", new Allowed(1,
            "duplicate-registration check: a deactivated row is reactivated, never registered twice")),
        Map.entry("service/empi/EmpiServiceImpl.java", new Allowed(1,
            "identity (EMPI) reads within the tenant, not an act on the patient")),
        Map.entry("service/integration/impl/MllpInboundMergeServiceImpl.java", new Allowed(1,
            "HL7 merge from the hospital's own system: identity, not a desk act")),
        Map.entry("service/recordaccess/GuardianAccessService.java", new Allowed(1,
            "paired with findByPatientIdAndHospitalIdAndActiveTrue on the same condition")));

    private record Allowed(int count, String reason) { }

    @Test
    void theDeskAccountPathsRequireAnActiveRegistration() throws IOException {
        for (Map.Entry<String, String> path : ACTIVE_ONLY.entrySet()) {
            String code = code(Files.readString(MAIN.resolve(path.getKey())));
            assertThat(code).as("%s (%s) decides with the ACTIVE registration", path.getKey(), path.getValue())
                .contains(ACTIVE_CHECK);
            assertThat(ANY_STATE_CHECK.matcher(code).find())
                .as("%s (%s): a deactivated registration keeps its row; use %s", path.getKey(), path.getValue(),
                    ACTIVE_CHECK)
                .isFalse();
        }
    }

    @Test
    void everyAnyStateRegistrationCheckIsListedWithItsReason() {
        assertThat(anyStateChecks())
            .as("A new existsByPatientIdAndHospitalId: an access decision on the patient's account or contact uses "
                + ACTIVE_CHECK + "; anything else is listed in ANY_STATE with its reason")
            .isEqualTo(new TreeMap<>(ANY_STATE.entrySet().stream()
                .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, e -> e.getValue().count()))));
        assertThat(ANY_STATE.values()).allSatisfy(allowed -> assertThat(allowed.reason()).isNotBlank());
    }

    @Test
    void theScanSeesACallAndIgnoresComments() {
        assertThat(count(code("if (!repo.existsByPatientIdAndHospitalId (p, h)) {"))).isEqualTo(1);
        assertThat(count(code("// repo.existsByPatientIdAndHospitalId(p, h)\n/* existsByPatientIdAndHospitalId(p) */")))
            .isZero();
        assertThat(count(code("repo.existsByPatientIdAndHospitalIdAndActiveFalse(p, h); existsByPatientIdAndHospitalIdIn(p, hs)")))
            .isZero();
    }

    private static Map<String, Integer> anyStateChecks() {
        Map<String, Integer> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            files.filter(path -> path.toString().endsWith(".java"))
                .filter(path -> !path.getFileName().toString().equals("PatientHospitalRegistrationRepository.java"))
                .forEach(path -> {
                    int n = count(code(read(path)));
                    if (n > 0) {
                        found.put(MAIN.relativize(path).toString().replace('\\', '/'), n);
                    }
                });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return found;
    }

    private static int count(String code) {
        Matcher m = ANY_STATE_CHECK.matcher(code);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }

    /** The source without comments, so a commented-out call is neither coverage nor a violation. */
    private static String code(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("//[^\\n]*+", " ");
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
