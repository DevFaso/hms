package com.example.hms.integration;

import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.enums.ProxyStatus;
import com.example.hms.enums.SensitivityCategory;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientProxy;
import com.example.hms.model.Prescription;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.PatientProxyRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.integration.IkoddiGateway;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Cross-hospital guards, patient portal: a patient registered at A and then seen at B reads, on their own portal,
 * the records of both hospitals, each labelled with its hospital; and a 16-year-old's parent, linked through the
 * desk's guardian-access flow (code to the parent's own phone, read back, in-person check), reads what the minors'
 * rules allow at EACH hospital: a sensitive row follows the adolescent confidentiality age of the hospital that
 * recorded it ({@code ProxySensitivityPolicy}), whichever hospital's desk made the link.
 *
 * <p>The world: A raises its adolescent confidentiality age to 18 (so a 16-year-old's STI visit stays visible to a
 * verified parent there); B keeps the provisional default, 12 (so it is hidden at 16). Violence is never shown to a
 * parent, at either hospital.
 *
 * <p>The SMS gateway is the only thing replaced: the code the desk sends is read off the message, as the parent
 * would read it off their phone.
 */
class CrossHospitalPatientPortalPostgresIT extends CrossHospitalPostgresSupport {

    private static final String ROLE_PATIENT = "ROLE_PATIENT";
    private static final Pattern SIX_DIGITS = Pattern.compile("\\b(\\d{6})\\b");

    @MockitoBean private IkoddiGateway smsGateway;

    @Autowired private StaffRepository clinicalStaff;
    @Autowired private EncounterRepository encounters;
    @Autowired private PrescriptionRepository prescriptions;
    @Autowired private PatientProxyRepository proxies;

    @BeforeEach
    void smsIsDelivered() {
        when(smsGateway.sendSms(anyList(), anyString(), anyString()))
            .thenReturn(new IkoddiGateway.SmsDispatch(true, "{}", List.of("msg-" + tag)));
        when(smsGateway.providerName()).thenReturn("test");
    }

    // ── The patient sees both hospitals ────────────────────────────────────

    @Test
    @DisplayName("Seen at A then at B, the patient's portal lists the visits, prescriptions and medications of both "
        + "hospitals, each labelled with the hospital that recorded it")
    void thePatientSeesBothHospitalsEachLabelled() throws Exception {
        registerAtB();
        assign(patient.getUser(), hospitalA, ROLE_PATIENT);
        assign(patient.getUser(), hospitalB, ROLE_PATIENT);
        Encounter visitA = visit(patient, hospitalA, null);
        Encounter visitB = visit(patient, hospitalB, null);
        Prescription rxA = prescribe(visitA, "XhOrdinaryA" + tag);
        Prescription rxB = prescribe(visitB, "XhOrdinaryB" + tag);

        Map<String, Map<String, Object>> visits = byKey(read("/me/patient/encounters", asPatient(patient)), "id");
        assertLabelled(visits, visitA.getId().toString(), hospitalA);
        assertLabelled(visits, visitB.getId().toString(), hospitalB);

        Map<String, Map<String, Object>> orders = byKey(read("/me/patient/prescriptions", asPatient(patient)), "id");
        assertLabelled(orders, rxA.getId().toString(), hospitalA);
        assertLabelled(orders, rxB.getId().toString(), hospitalB);

        Map<String, Map<String, Object>> meds =
            byKey(read("/me/patient/medications?limit=100", asPatient(patient)), "medicationName");
        assertLabelled(meds, "XhOrdinaryA" + tag, hospitalA);
        assertLabelled(meds, "XhOrdinaryB" + tag, hospitalB);
    }

    // ── A 16-year-old and their parent ─────────────────────────────────────

    @Test
    @DisplayName("A 16-year-old reads their own record from both hospitals, sensitive rows included and each "
        + "labelled, but cannot give a parent access alone, whichever hospital they name")
    void theMinorReadsTheirOwnRecordButCannotGrantAlone() throws Exception {
        Patient teen = minorAtBothHospitals();
        Patient parent = adultParentAt(hospitalA);

        Map<String, Map<String, Object>> meds =
            byKey(read("/me/patient/medications?limit=100", asPatient(teen)), "medicationName");
        for (Hospital at : List.of(hospitalA, hospitalB)) {
            String letter = letterOf(at);
            assertLabelled(meds, "XhOrdinary" + letter + tag, at);
            assertLabelled(meds, "XhSti" + letter + tag, at);
            assertLabelled(meds, "XhViolence" + letter + tag, at);
        }

        String body = json.writeValueAsString(Map.of("proxyUsername", parent.getUser().getUsername(),
            "relationship", "PARENT", "permissions", "ALL"));
        mvc.perform(post("/me/patient/proxies").with(asPatient(teen))
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isForbidden());
        for (Hospital at : List.of(hospitalA, hospitalB)) {
            mvc.perform(post("/me/patient/proxies").with(asPatientNaming(teen, at))
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        }
        assertThat(proxies.findByGrantorPatient_IdAndStatus(teen.getId(), ProxyStatus.ACTIVE)).isEmpty();
    }

    @Test
    @DisplayName("A parent linked at the desk of the minor's home hospital reads the 16-year-old's ordinary rows from "
        + "both hospitals; a sensitive row follows the rule of the hospital that recorded it, never the linking "
        + "hospital's")
    void theParentReadsWhatEachHospitalsRuleAllows() throws Exception {
        Patient teen = minorAtBothHospitals();
        Patient parent = adultParentAt(hospitalA);
        Hospital desk = hospitalA;

        linkParentAtDesk(teen, parent, atA.get(StaffRole.RECEPTIONIST));

        PatientProxy grant = proxies.findByGrantorPatient_IdAndStatus(teen.getId(), ProxyStatus.ACTIVE).stream()
            .findFirst().orElseThrow();
        assertThat(grant.isVerifiedParentOrGuardian()).isTrue();
        assertThat(grant.getGrantedAtHospitalId()).isEqualTo(desk.getId());

        Map<String, Map<String, Object>> meds = byKey(
            read("/me/patient/proxy-access/" + teen.getId() + "/medications?limit=100", asPatient(parent)),
            "medicationName");
        // Ordinary rows: both hospitals, each labelled.
        assertLabelled(meds, "XhOrdinaryA" + tag, hospitalA);
        assertLabelled(meds, "XhOrdinaryB" + tag, hospitalB);
        // STI at 16: A (adolescent age 18) shows it to a verified parent; B (default 12) hides it.
        assertLabelled(meds, "XhStiA" + tag, hospitalA);
        assertThat(meds).as("B's STI row, hidden by B's adolescent age though A's desk linked the parent")
            .doesNotContainKey("XhStiB" + tag);
        // Violence: never a parent's, at either hospital.
        assertThat(meds).doesNotContainKeys("XhViolenceA" + tag, "XhViolenceB" + tag);
        assertThat(meds).hasSize(3);

        // The minor (15 to 17) cannot withdraw a verified parent's access alone.
        mvc.perform(delete("/me/patient/proxies/{id}", grant.getId()).with(asPatient(teen)))
            .andExpect(status().isForbidden());
        assertThat(proxies.findById(grant.getId()).orElseThrow().getStatus()).isEqualTo(ProxyStatus.ACTIVE);
    }

    @Test
    @DisplayName("Each hospital's adolescent age governs only its own rows: when B raises its age to 18 and A goes "
        + "back to the default, the parent sees B's STI row and no longer A's")
    void eachHospitalsAgeGovernsOnlyItsOwnRows() throws Exception {
        Patient teen = minorAtBothHospitals();
        Patient parent = adultParentAt(hospitalA);
        linkParentAtDesk(teen, parent, atA.get(StaffRole.RECEPTIONIST));

        setAdolescentAge(atB.get(StaffRole.ADMIN), 18);
        setAdolescentAge(atA.get(StaffRole.ADMIN), null);

        Map<String, Map<String, Object>> meds = byKey(
            read("/me/patient/proxy-access/" + teen.getId() + "/medications?limit=100", asPatient(parent)),
            "medicationName");
        assertLabelled(meds, "XhStiB" + tag, hospitalB);
        assertThat(meds).doesNotContainKeys("XhStiA" + tag, "XhViolenceA" + tag, "XhViolenceB" + tag);
        assertLabelled(meds, "XhOrdinaryA" + tag, hospitalA);
        assertLabelled(meds, "XhOrdinaryB" + tag, hospitalB);
    }

    @Test
    @DisplayName("B's desk cannot link a parent to a minor registered only at A: no such patient, no code sent, "
        + "no access, and the parent reads nothing of the minor")
    void aDeskWhereTheMinorIsNotRegisteredCannotLinkAParent() throws Exception {
        Patient teen = minor("Salimata");
        register(teen, hospitalA, "XHTA" + tag);
        Patient parent = adultParentAt(hospitalB);

        mvc.perform(post("/patients/{id}/guardian-access/holder-code", teen.getId())
                .with(as(atB.get(StaffRole.RECEPTIONIST)))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("holderIdentifier", parent.getUser().getUsername(),
                    "relationship", "FATHER"))))
            .andExpect(status().isNotFound());
        verify(smsGateway, never()).sendSms(anyList(), anyString(), anyString());
        assertThat(proxies.findByGrantorPatient_IdAndStatus(teen.getId(), ProxyStatus.ACTIVE)).isEmpty();

        mvc.perform(get("/me/patient/proxy-access/{id}/medications", teen.getId()).with(asPatient(parent)))
            .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("B's desk, of another organisation than the minor's home, cannot link a parent though the minor is "
        + "registered there too: answered as an unknown patient, no code sent, no access; A's desk still can")
    void aDeskOfAnotherOrganisationCannotLinkAParent() throws Exception {
        Patient teen = minorAtBothHospitals();
        Patient parent = adultParentAt(hospitalB);
        String holder = parent.getUser().getUsername();

        UUID nobody = UUID.randomUUID();
        String unknown = mvc.perform(post("/patients/{id}/guardian-access/holder-code", nobody)
                .with(as(atB.get(StaffRole.RECEPTIONIST))).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("holderIdentifier", holder, "relationship", "MOTHER"))))
            .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        String refused = mvc.perform(post("/patients/{id}/guardian-access/holder-code", teen.getId())
                .with(as(atB.get(StaffRole.RECEPTIONIST))).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("holderIdentifier", holder, "relationship", "MOTHER"))))
            .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        // The same answer as for a patient that does not exist: the message, not only the status.
        String refusedMessage = JsonPath.read(refused, "$.message");
        String unknownMessage = JsonPath.read(unknown, "$.message");
        assertThat(refusedMessage.replace(teen.getId().toString(), "(id)"))
            .isEqualTo(unknownMessage.replace(nobody.toString(), "(id)"));
        verify(smsGateway, never()).sendSms(anyList(), anyString(), anyString());

        Map<String, Object> grant = new HashMap<>();
        grant.put("holderIdentifier", holder);
        grant.put("relationship", "MOTHER");
        grant.put("documentType", "NATIONAL_ID_CARD");
        grant.put("documentReference", "CNIB-" + tag);
        grant.put("inPersonChecked", true);
        grant.put("phoneVerificationId", UUID.randomUUID().toString());
        mvc.perform(post("/patients/{id}/guardian-access/grants", teen.getId())
                .with(as(atB.get(StaffRole.RECEPTIONIST)))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(grant)))
            .andExpect(status().isNotFound());
        assertThat(proxies.findByGrantorPatient_IdAndStatus(teen.getId(), ProxyStatus.ACTIVE)).isEmpty();
        mvc.perform(get("/me/patient/proxy-access/{id}/medications", teen.getId()).with(asPatient(parent)))
            .andExpect(status().isForbidden());

        // B's desk reads who holds an access, and that giving one is the home hospital's.
        mvc.perform(get("/patients/{id}/guardian-access", teen.getId()).with(as(atB.get(StaffRole.RECEPTIONIST))))
            .andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$.homeOrganisation").value(false));

        // The home hospital's desk links the same parent, as before.
        linkParentAtDesk(teen, parent, atA.get(StaffRole.RECEPTIONIST));
        assertThat(proxies.findByGrantorPatient_IdAndStatus(teen.getId(), ProxyStatus.ACTIVE)).hasSize(1);
    }

    // ── the desk flow ──────────────────────────────────────────────────────

    /** The desk's guardian-access flow: a code to the parent's own phone, read back, then the in-person grant. */
    private void linkParentAtDesk(Patient minor, Patient parent, Staff desk) throws Exception {
        String holder = parent.getUser().getUsername();
        String sent = mvc.perform(post("/patients/{id}/guardian-access/holder-code", minor.getId())
                .with(as(desk)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("holderIdentifier", holder, "relationship", "MOTHER"))))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String challengeId = JsonPath.read(sent, "$.challengeId");

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(smsGateway).sendSms(any(), message.capture(), anyString());
        Matcher code = SIX_DIGITS.matcher(message.getValue());
        assertThat(code.find()).as("a six-digit code in « %s »", message.getValue()).isTrue();

        mvc.perform(post("/patients/phone-verification/confirm").with(as(desk))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("challengeId", challengeId, "code", code.group(1)))))
            .andExpect(status().isOk());

        Map<String, Object> grant = new HashMap<>();
        grant.put("holderIdentifier", holder);
        grant.put("relationship", "MOTHER");
        grant.put("documentType", "NATIONAL_ID_CARD");
        grant.put("documentReference", "CNIB-" + tag);
        grant.put("inPersonChecked", true);
        grant.put("phoneVerificationId", challengeId);
        mvc.perform(post("/patients/{id}/guardian-access/grants", minor.getId()).with(as(desk))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(grant)))
            .andExpect(status().isOk());
    }

    private void setAdolescentAge(Staff admin, Integer age) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("age", age);
        mvc.perform(put("/hospitals/{id}/adolescent-confidentiality-age", admin.hospital().getId())
                .with(as(admin)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
            .andExpect(status().isOk());
    }

    // ── the world of the minor ─────────────────────────────────────────────

    /**
     * A 16-year-old registered at A and B, with a portal account, and at each hospital an ordinary visit, an STI
     * visit and a violence visit, each with a prescription. A's admin raises A's adolescent age to 18; B keeps 12.
     */
    private Patient minorAtBothHospitals() throws Exception {
        Patient teen = minor("Fatimata");
        register(teen, hospitalA, "XHTA" + tag);
        register(teen, hospitalB, "XHTB" + tag);
        assign(teen.getUser(), hospitalA, ROLE_PATIENT);
        assign(teen.getUser(), hospitalB, ROLE_PATIENT);
        for (Hospital at : List.of(hospitalA, hospitalB)) {
            String letter = letterOf(at);
            prescribe(visit(teen, at, null), "XhOrdinary" + letter + tag);
            prescribe(visit(teen, at, SensitivityCategory.STI), "XhSti" + letter + tag);
            prescribe(visit(teen, at, SensitivityCategory.SEXUAL_DOMESTIC_VIOLENCE), "XhViolence" + letter + tag);
        }
        setAdolescentAge(atA.get(StaffRole.ADMIN), 18);
        return teen;
    }

    private Patient minor(String firstName) {
        return patients.save(Patient.builder()
            .firstName(firstName).lastName("Teen" + tag).dateOfBirth(LocalDate.now().minusYears(16).minusMonths(2))
            .gender("F").address("Secteur 15").city("Ouagadougou").country("Burkina Faso")
            .phoneNumberPrimary(phone()).email(firstName.toLowerCase() + ".teen." + tag.toLowerCase() + "@patient.test")
            .hospitalId(hospitalA.getId()).organizationId(organisationA.getId())
            .user(user("xh.teen", firstName))
            .build());
    }

    /** An adult with a patient-portal account, registered at {@code at}: who the desk may give access to. */
    private Patient adultParentAt(Hospital at) {
        Patient parent = patientOnlyAt(at, "Mariam");
        assign(parent.getUser(), at, ROLE_PATIENT);
        idleSessions.touch(parent.getUser().getId());
        return parent;
    }

    private Encounter visit(Patient who, Hospital at, SensitivityCategory category) {
        Staff doctor = at.getId().equals(hospitalA.getId()) ? atA.get(StaffRole.DOCTOR) : atB.get(StaffRole.DOCTOR);
        UserRoleHospitalAssignment assignment = assignmentOf(doctor);
        com.example.hms.model.Staff clinician = clinicalStaffOf(doctor, assignment);
        return encounters.save(Encounter.builder()
            .patient(who).staff(clinician).hospital(at).assignment(assignment)
            .encounterType(EncounterType.CONSULTATION).encounterDate(LocalDateTime.now().minusDays(2))
            .sensitivityCategory(category)
            .code("XHE-" + UUID.randomUUID().toString().substring(0, 8))
            .build());
    }

    private Prescription prescribe(Encounter visit, String medicationName) {
        return prescriptions.save(Prescription.builder()
            .patient(visit.getPatient()).staff(visit.getStaff()).encounter(visit).hospital(visit.getHospital())
            .assignment(visit.getAssignment()).medicationName(medicationName).quantity(BigDecimal.TEN)
            .status(PrescriptionStatus.SIGNED)
            .build());
    }

    private final Map<UUID, com.example.hms.model.Staff> clinicians = new HashMap<>();

    private com.example.hms.model.Staff clinicalStaffOf(Staff doctor, UserRoleHospitalAssignment assignment) {
        return clinicians.computeIfAbsent(doctor.user().getId(), id -> clinicalStaff.save(
            com.example.hms.model.Staff.builder()
                .user(doctor.user()).hospital(doctor.hospital()).assignment(assignment)
                .jobTitle(JobTitle.PHYSICIAN).employmentType(EmploymentType.FULL_TIME)
                .licenseNumber("LIC-XH-" + UUID.randomUUID().toString().substring(0, 8))
                .name("Dr. " + doctor.user().getFirstName()).active(true)
                .build()));
    }

    private UserRoleHospitalAssignment assignmentOf(Staff who) {
        return assignments.findByUser(who.user()).stream()
            .filter(a -> a.getHospital() != null && a.getHospital().getId().equals(who.hospital().getId()))
            .findFirst().orElseThrow();
    }

    private String letterOf(Hospital at) {
        return at.getId().equals(hospitalA.getId()) ? "A" : "B";
    }

    // ── requests and reading ───────────────────────────────────────────────

    /** The patient's own account, naming one of its hospitals in X-Hospital-Id. */
    private RequestPostProcessor asPatientNaming(Patient who, Hospital at) {
        RequestPostProcessor own = asPatient(who);
        return request -> {
            request.addHeader("X-Hospital-Id", at.getId().toString());
            return own.postProcessRequest(request);
        };
    }

    private List<Map<String, Object>> read(String path, RequestPostProcessor who) throws Exception {
        String body = mvc.perform(get(path).with(who).header(HttpHeaders.ACCEPT_LANGUAGE, "fr"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.data");
    }

    private static Map<String, Map<String, Object>> byKey(List<Map<String, Object>> rows, String key) {
        Map<String, Map<String, Object>> out = new HashMap<>();
        rows.forEach(row -> out.put(String.valueOf(row.get(key)), row));
        return out;
    }

    private static void assertLabelled(Map<String, Map<String, Object>> rows, String key, Hospital at) {
        assertThat(rows).as("row %s", key).containsKey(key);
        Map<String, Object> row = rows.get(key);
        assertThat(row.get("hospitalId")).as("hospitalId of %s", key).isEqualTo(at.getId().toString());
        assertThat(row.get("hospitalName")).as("hospitalName of %s", key).isEqualTo(at.getName());
    }
}
