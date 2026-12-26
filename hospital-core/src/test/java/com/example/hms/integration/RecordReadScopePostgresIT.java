package com.example.hms.integration;

import com.example.hms.enums.EducationCategory;
import com.example.hms.enums.EducationComprehensionStatus;
import com.example.hms.enums.EligibilityCheckType;
import com.example.hms.enums.EligibilityScheme;
import com.example.hms.enums.EligibilityStatus;
import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.ObgynReferralCareContext;
import com.example.hms.enums.ObgynReferralStatus;
import com.example.hms.enums.ObgynReferralUrgency;
import com.example.hms.enums.ObgynTransferType;
import com.example.hms.model.Hospital;
import com.example.hms.model.MaternalHistory;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientFamilyHistory;
import com.example.hms.model.PatientImmunization;
import com.example.hms.model.PatientSocialHistory;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.education.PatientEducationProgress;
import com.example.hms.model.education.PatientEducationQuestion;
import com.example.hms.model.education.VisitEducationDocumentation;
import com.example.hms.model.insurance.EligibilityCheck;
import com.example.hms.model.medication.PharmacyFill;
import com.example.hms.model.referral.ObgynReferral;
import com.example.hms.repository.EligibilityCheckRepository;
import com.example.hms.repository.FamilyHistoryRepository;
import com.example.hms.repository.ImmunizationRepository;
import com.example.hms.repository.MaternalHistoryRepository;
import com.example.hms.repository.ObgynReferralRepository;
import com.example.hms.repository.PatientEducationProgressRepository;
import com.example.hms.repository.PatientEducationQuestionRepository;
import com.example.hms.repository.PharmacyFillRepository;
import com.example.hms.repository.SocialHistoryRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.VisitEducationDocumentationRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Cross-hospital guards, the patient-record reads that {@code CrossHospitalIsolationPostgresIT} lists without a
 * row of their kind: here hospital A holds one of each for the patient only A registers, and the reads are driven
 * through the real filter chain.
 *
 * <p>Three callers are held to the same answer as an unknown id (same status, same body once ids are masked):
 * hospital B's doctor, B's nurse, and a doctor who works at A <em>and</em> at B and is acting at B. Acting at A,
 * that same doctor reads every row: the refusal at B is the hospital they act at, not a lookup miss. Once the
 * patient is registered at B as well, the reads the sharing rule opens answer there, and a hospital's own working
 * record still does not.
 */
@DisplayName("Record reads by id and by patient are held to the hospital the caller acts at")
class RecordReadScopePostgresIT extends CrossHospitalPostgresSupport {

    @Autowired private StaffRepository staffRows;
    @Autowired private MaternalHistoryRepository maternalHistories;
    @Autowired private SocialHistoryRepository socialHistories;
    @Autowired private FamilyHistoryRepository familyHistories;
    @Autowired private ImmunizationRepository immunizations;
    @Autowired private PharmacyFillRepository fills;
    @Autowired private EligibilityCheckRepository eligibilityChecks;
    @Autowired private PatientEducationProgressRepository educationProgress;
    @Autowired private VisitEducationDocumentationRepository educationNotes;
    @Autowired private PatientEducationQuestionRepository educationQuestions;
    @Autowired private ObgynReferralRepository obgynReferrals;

    /** A doctor who works at A and at B, acting at each. */
    private Staff bothAtA;
    private Staff bothAtB;
    /** Each read of a row A holds, by the path that names it: the row's own id, or the A-only patient's. */
    private final Map<String, String> readsOfA = new LinkedHashMap<>();
    /** The same paths with an id nobody holds. */
    private final Map<String, String> unknownTwin = new LinkedHashMap<>();
    /** The text A wrote in its rows: none of it may reach a caller acting at B. */
    private String marker;
    private UUID referralOfA;
    private UUID maternalHistoryOfA;
    private UUID progressOfA;

    @BeforeEach
    void hospitalAHoldsOneOfEach() {
        marker = "XREAD" + tag;
        readsOfA.clear();
        unknownTwin.clear();
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        try {
            User both = user("xh.both", "Both");
            assign(both, hospitalA, StaffRole.DOCTOR.code);
            assign(both, hospitalB, StaffRole.DOCTOR.code);
            idleSessions.touch(both.getId());
            String token = token(both.getUsername(), both.getId(), null, "DOCTOR");
            bothAtA = new Staff(StaffRole.DOCTOR, both, hospitalA, token);
            bothAtB = new Staff(StaffRole.DOCTOR, both, hospitalB, token);
            staffRow(both, hospitalA);
            staffRow(both, hospitalB);
            staffRow(atA.get(StaffRole.DOCTOR).user(), hospitalA);
            staffRow(atB.get(StaffRole.DOCTOR).user(), hospitalB);

            MaternalHistory maternal = maternalHistories.saveAndFlush(MaternalHistory.builder().patient(patient)
                .hospital(hospitalA).recordedDate(LocalDateTime.now()).versionNumber(1).clinicalNotes(marker).build());
            PatientSocialHistory social = socialHistories.saveAndFlush(PatientSocialHistory.builder().patient(patient)
                .hospital(hospitalA).recordedDate(LocalDate.now()).occupation(marker).active(true).build());
            PatientFamilyHistory family = familyHistories.saveAndFlush(PatientFamilyHistory.builder().patient(patient)
                .hospital(hospitalA).recordedDate(LocalDate.now()).relationship("Mother")
                .conditionDisplay("Hypertension").notes(marker).build());
            PatientImmunization dose = immunizations.saveAndFlush(PatientImmunization.builder().patient(patient)
                .hospital(hospitalA).vaccineDisplay("Tetanus toxoid").administrationDate(LocalDate.now().minusDays(3))
                .status("COMPLETED").notes(marker).build());
            PharmacyFill fill = fills.saveAndFlush(PharmacyFill.builder().patient(patient).hospital(hospitalA)
                .medicationName("Amoxicilline " + marker).fillDate(LocalDate.now()).quantityDispensed(BigDecimal.TEN)
                .build());
            EligibilityCheck check = eligibilityChecks.saveAndFlush(EligibilityCheck.builder().patient(patient)
                .hospital(hospitalA).scheme(EligibilityScheme.GENERIC).checkType(EligibilityCheckType.COVERAGE)
                .requestedAt(LocalDateTime.now()).status(EligibilityStatus.ELIGIBLE).payerResponseText(marker).build());
            PatientEducationProgress progress = educationProgress.saveAndFlush(PatientEducationProgress.builder()
                .patientId(patient.getId()).resourceId(UUID.randomUUID()).hospitalId(hospitalA.getId())
                .comprehensionStatus(EducationComprehensionStatus.COMPLETED).feedback(marker).build());
            VisitEducationDocumentation note = educationNotes.saveAndFlush(VisitEducationDocumentation.builder()
                .encounterId(UUID.randomUUID()).patientId(patient.getId()).staffId(both.getId())
                .hospitalId(hospitalA.getId()).category(EducationCategory.NUTRITION).topicDiscussed(marker).build());
            PatientEducationQuestion question = educationQuestions.saveAndFlush(PatientEducationQuestion.builder()
                .patientId(patient.getId()).hospitalId(hospitalA.getId()).question(marker).build());
            ObgynReferral referral = obgynReferrals.saveAndFlush(ObgynReferral.builder().patient(patient)
                .hospital(hospitalA).midwife(atA.get(StaffRole.NURSE).user()).obgyn(both)
                .careContext(ObgynReferralCareContext.ANTENATAL).referralReason(marker)
                .urgency(ObgynReferralUrgency.ROUTINE).transferType(ObgynTransferType.CONSULTATION)
                .status(ObgynReferralStatus.ACKNOWLEDGED).build());
            referralOfA = referral.getId();
            maternalHistoryOfA = maternal.getId();
            progressOfA = progress.getId();

            byId("/maternal-history/{id}", maternal.getId());
            byId("/medical-history/social/{id}", social.getId());
            byId("/medical-history/family/{id}", family.getId());
            byId("/medical-history/immunizations/{id}", dose.getId());
            byId("/medication-history/pharmacy-fills/{id}", fill.getId());
            byId("/eligibility/{id}", check.getId());
            byId("/patient-education/progress/{id}", progress.getId());
            byId("/patient-education/visit-documentation/{id}", note.getId());
            byId("/patient-education/questions/{id}", question.getId());
            for (String ofPatient : List.of("/maternal-history/patient/{id}/version/1",
                    "/patient-education/progress/patient/{id}", "/patient-education/progress/patient/{id}/in-progress",
                    "/patient-education/progress/patient/{id}/completed", "/patient-education/progress/patient/{id}/count",
                    "/patient-education/visit-documentation/patient/{id}",
                    "/patient-education/visit-documentation/patient/{id}/has-discussed/NUTRITION",
                    "/patient-education/questions/patient/{id}", "/medical-history/patient/{id}/social",
                    "/medical-history/patient/{id}/social/current")) {
                byId(ofPatient, patient.getId());
            }
        } finally {
            HospitalContextHolder.clear();
        }
    }

    private void byId(String template, UUID id) {
        readsOfA.put(template, template.replace("{id}", id.toString()));
        unknownTwin.put(template, template.replace("{id}", UUID.randomUUID().toString()));
    }

    private void staffRow(User account, Hospital at) {
        UserRoleHospitalAssignment assignment = assignments
            .findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(account.getId(), at.getId(),
                StaffRole.DOCTOR.code).orElseThrow();
        staffRows.saveAndFlush(com.example.hms.model.Staff.builder().user(account).hospital(at)
            .assignment(assignment).jobTitle(JobTitle.SURGEON).employmentType(EmploymentType.FULL_TIME)
            .licenseNumber("LIC-RR" + UUID.randomUUID().toString().substring(0, 8)).name("Dr Read " + tag)
            .active(true).build());
    }

    private record Answer(int status, String body) { }

    private Answer read(String path, Staff who) throws Exception {
        MvcResult result = mvc.perform(get(path).with(as(who))).andReturn();
        return new Answer(result.getResponse().getStatus(),
            result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    /** Ids, timestamps and the request path are the only things an answer to another id may differ by. */
    private static String masked(String body) {
        return body
            .replaceAll("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}", "<id>")
            .replaceAll("\\d{4}-\\d{2}-\\d{2}T[0-9:.]+(?:Z|[+-]\\d{2}:\\d{2})?", "<time>")
            .replaceAll("\"timestamp\":[^,}]+", "\"timestamp\":<time>");
    }

    @Test
    @DisplayName("positive control: acting at A, the two-hospital doctor reads every row A holds")
    void actingAtAEveryRowIsRead() throws Exception {
        List<String> missed = new ArrayList<>();
        for (Map.Entry<String, String> row : readsOfA.entrySet()) {
            Answer answer = read(row.getValue(), bothAtA);
            // The count and the yes/no answers carry no text of the row; they answer, and differ from an unknown id's.
            boolean carriesNoText = row.getKey().endsWith("/count") || row.getKey().contains("/has-discussed/")
                || row.getKey().endsWith("/in-progress");
            if (answer.status() != 200 || (!carriesNoText && !answer.body().contains(marker))) {
                missed.add(row.getKey() + " -> " + answer.status());
            }
        }
        assertThat(missed).as("reads that do not show A's row to A's own doctor").isEmpty();
        assertThat(read("/patient-education/progress/patient/" + patient.getId() + "/count", bothAtA).body())
            .isEqualTo("1");
        assertThat(read("/patient-education/visit-documentation/patient/" + patient.getId()
            + "/has-discussed/NUTRITION", bothAtA).body()).isEqualTo("true");
        assertThat(read("/referrals/obgyn/assigned/" + bothAtA.user().getId(), bothAtA).body())
            .contains(referralOfA.toString());
    }

    @Test
    @DisplayName("acting at B, nobody reads A's rows: B's doctor, B's nurse and the doctor who also works at A "
        + "get the unknown id's answer")
    void actingAtBEveryRowAnswersAsAnUnknownId() throws Exception {
        List<String> told = new ArrayList<>();
        for (Staff caller : List.of(atB.get(StaffRole.DOCTOR), atB.get(StaffRole.NURSE), bothAtB)) {
            String who = caller == bothAtB ? "doctor of A and B, acting at B" : "B's " + caller.role();
            for (Map.Entry<String, String> row : readsOfA.entrySet()) {
                Answer forA = read(row.getValue(), caller);
                Answer forUnknown = read(unknownTwin.get(row.getKey()), caller);
                if (forA.body().contains(marker)) {
                    told.add(who + " reads A's row: GET " + row.getKey());
                } else if (forA.status() != forUnknown.status()
                        || !masked(forA.body()).equals(masked(forUnknown.body()))) {
                    told.add(who + " can tell A's row from an unknown id: GET " + row.getKey() + " -> "
                        + forA.status() + " " + masked(forA.body()) + " / " + forUnknown.status() + " "
                        + masked(forUnknown.body()));
                } else if (forA.status() != 404 && forA.status() != 403) {
                    told.add(who + " is not refused: GET " + row.getKey() + " -> " + forA.status());
                }
            }
        }
        assertThat(told).isEmpty();
    }

    @Test
    @DisplayName("an obstetrician's assigned referrals are the acting hospital's: A's referral is not listed at B")
    void assignedReferralsStayAtTheirHospital() throws Exception {
        String assigned = "/referrals/obgyn/assigned/" + bothAtB.user().getId();
        for (Staff caller : List.of(bothAtB, atB.get(StaffRole.DOCTOR))) {
            Answer answer = read(assigned, caller);
            assertThat(answer.status()).isEqualTo(200);
            assertThat(answer.body()).doesNotContain(referralOfA.toString()).doesNotContain(marker)
                .doesNotContain(patient.getId().toString());
        }
    }

    @Test
    @DisplayName("the referral summary counts the acting hospital's referrals: A's referral is counted at A, "
        + "and at B nobody's summary counts it")
    void referralSummaryCountsTheActingHospitalOnly() throws Exception {
        String summary = "/referrals/obgyn/reports/summary";
        for (Staff caller : List.of(bothAtA, atA.get(StaffRole.DOCTOR), atA.get(StaffRole.ADMIN))) {
            Answer answer = read(summary, caller);
            assertThat(answer.status()).isEqualTo(200);
            assertThat(answer.body()).as("the summary at A for " + caller.user().getUsername())
                .contains("\"acknowledged\":1");
        }
        for (Staff caller : List.of(bothAtB, atB.get(StaffRole.DOCTOR), atB.get(StaffRole.NURSE),
                atB.get(StaffRole.ADMIN))) {
            Answer answer = read(summary, caller);
            assertThat(answer.status()).isEqualTo(200);
            assertThat(answer.body()).as("the summary at B for " + caller.user().getUsername())
                .contains("\"submitted\":0", "\"acknowledged\":0", "\"inProgress\":0", "\"completed\":0",
                    "\"cancelled\":0", "\"overdue\":0");
        }
    }

    @Test
    @DisplayName("the multi-hospital summary names a caller's own patients, and of their other hospitals only "
        + "those the sharing rule opens")
    void multiHospitalSummaryIsTheActingHospitalsOwn() throws Exception {
        Hospital hospitalC;
        Patient seenAtAAndC;
        com.example.hms.model.PatientHospitalRegistration atC;
        Staff superAdminAtA;
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        try {
            hospitalC = hospitals.save(Hospital.builder().name("Cross hospital C " + tag).code("XHC" + tag)
                .city("Ouagadougou").country("Burkina Faso").address("3 Main St").phoneNumber(phone())
                .email("xhc" + tag.toLowerCase() + "@hospital.test").organization(organisationA).active(true).build());
            seenAtAAndC = patientOnlyAt(hospitalA, "Salif");
            atC = register(seenAtAAndC, hospitalC, "XHC" + tag);
            User platform = user("xh.super", "Super");
            assign(platform, null, "ROLE_SUPER_ADMIN");
            idleSessions.touch(platform.getId());
            superAdminAtA = new Staff(StaffRole.ADMIN, platform, hospitalA,
                token(platform.getUsername(), platform.getId(), null, "SUPER_ADMIN"));
        } finally {
            HospitalContextHolder.clear();
        }
        // A's doctor treats the patient at A: the summary names them, with A and with C.
        Answer atHospitalA = read("/registrations/multi-hospital", bothAtA);
        assertThat(atHospitalA.status()).isEqualTo(200);
        assertThat(atHospitalA.body()).contains(seenAtAAndC.getId().toString(), hospitalA.getId().toString(),
            hospitalC.getId().toString());
        // Naming C to a reader at A is a disclosure of C's registration: it is accounted.
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10)).untilAsserted(() ->
            assertThat(jdbc.queryForObject("select count(*) from support.audit_event_logs"
                + " where event_type = 'RECORD_SHARE' and patient_id = ?", Integer.class,
                seenAtAAndC.getId())).isPositive());
        // The list is the hospital's own: its administrator, who holds no staff record there, and a
        // super-admin who selected the hospital read it as the clinician does.
        for (Staff caller : List.of(atA.get(StaffRole.ADMIN), superAdminAtA)) {
            Answer own = read("/registrations/multi-hospital", caller);
            assertThat(own.status()).isEqualTo(200);
            assertThat(own.body()).as("the summary at A for " + caller.user().getUsername())
                .contains(seenAtAAndC.getId().toString(), hospitalA.getId().toString(), hospitalC.getId().toString());
        }
        // Nobody acting at B learns of a patient B does not register, nor where they are registered.
        for (Staff caller : List.of(atB.get(StaffRole.DOCTOR), atB.get(StaffRole.NURSE), atB.get(StaffRole.ADMIN),
                bothAtB)) {
            Answer atHospitalB = read("/registrations/multi-hospital", caller);
            assertThat(atHospitalB.status()).isEqualTo(200);
            assertThat(atHospitalB.body()).doesNotContain(seenAtAAndC.getId().toString())
                .doesNotContain(hospitalC.getId().toString()).doesNotContain("Only" + tag);
        }
        // A registration that was deactivated is neither counted nor named: one active hospital is not several.
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        try {
            atC.setActive(false);
            registrations.save(atC);
        } finally {
            HospitalContextHolder.clear();
        }
        Answer afterDeactivation = read("/registrations/multi-hospital", bothAtA);
        assertThat(afterDeactivation.status()).isEqualTo(200);
        assertThat(afterDeactivation.body()).doesNotContain(seenAtAAndC.getId().toString())
            .doesNotContain(hospitalC.getId().toString());
    }

    @Test
    @DisplayName("once B registers the patient, the shared reads answer at B and a hospital's own working record "
        + "still does not")
    void theSharingRuleStillOpensWhatItOpened() throws Exception {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        try {
            registerAtB();
        } finally {
            HospitalContextHolder.clear();
        }
        Staff doctorB = atB.get(StaffRole.DOCTOR);
        for (String shared : List.of("/maternal-history/{id}", "/maternal-history/patient/{id}/version/1",
                "/medical-history/social/{id}", "/medical-history/patient/{id}/social", "/medical-history/family/{id}",
                "/medical-history/immunizations/{id}", "/medication-history/pharmacy-fills/{id}")) {
            Answer answer = read(readsOfA.get(shared), doctorB);
            assertThat(answer.status()).as("GET " + shared + " at B, for a patient B registers").isEqualTo(200);
            assertThat(answer.body()).as("GET " + shared).contains(marker);
        }
        assertThat(read("/maternal-history/" + maternalHistoryOfA, bothAtB).status()).isEqualTo(200);
        // Not shared: the hospital's own working records.
        for (String own : List.of("/eligibility/{id}", "/patient-education/progress/{id}",
                "/patient-education/visit-documentation/{id}", "/patient-education/questions/{id}")) {
            assertThat(read(readsOfA.get(own), doctorB).status()).as("GET " + own + " at B").isEqualTo(404);
        }
        // The patient opens at B now; A's education rows are still A's.
        Answer progressAtB = read("/patient-education/progress/patient/" + patient.getId(), doctorB);
        assertThat(progressAtB.status()).isEqualTo(200);
        assertThat(progressAtB.body()).doesNotContain(progressOfA.toString()).doesNotContain(marker);
        assertThat(read("/patient-education/progress/patient/" + patient.getId() + "/count", doctorB).body())
            .isEqualTo("0");
    }
}
