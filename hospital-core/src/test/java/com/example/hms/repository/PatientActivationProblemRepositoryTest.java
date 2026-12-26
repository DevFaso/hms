package com.example.hms.repository;

import com.example.hms.enums.FacilityType;
import com.example.hms.model.ActivationDeliveryState;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.ActivationDeliveryStateRepository.PatientActivationProblem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R115-P3-02 on a real database: the patients of one hospital whose activation message did not reach them, read
 * from the activation delivery state. Its own hospital only; never staff; and a row leaves the list once the
 * message is delivered, the code is handed over or the account is activated.
 */
@DataJpaTest
@ActiveProfiles("test")
@Import(com.example.hms.security.EncryptionKeyHolder.class)
@DisplayName("undelivered patient activation messages (R115-P3-02)")
class PatientActivationProblemRepositoryTest {

    private static final LocalDateTime ATTEMPT = LocalDateTime.of(2026, 12, 21, 18, 50);

    @Autowired private ActivationDeliveryStateRepository deliveries;
    @Autowired private TestEntityManager em;

    private Hospital hospitalA;
    private Hospital hospitalB;
    private Role patientRole;
    private Role nurse;
    private int seq;

    @BeforeEach
    void setUp() {
        hospitalA = hospital("HPAPA");
        hospitalB = hospital("HPAPB");
        patientRole = em.persist(Role.builder().name("Patient").code("ROLE_PATIENT").description("Patient").build());
        nurse = em.persist(Role.builder().name("Nurse").code("ROLE_NURSE").description("Nurse").build());
        em.flush();
    }

    private Hospital hospital(String code) {
        seq++;
        Hospital hospital = Hospital.builder()
            .name("Facility " + code).code(code)
            .city("Ouagadougou").country("Burkina Faso").address("1 Main St")
            .phoneNumber("+2265557" + seq)
            .email(code.toLowerCase() + "@facility.test").build();
        hospital.setFacilityType(FacilityType.HOSPITAL);
        return em.persist(hospital);
    }

    /** A patient registered at {@code hospital} (active or not) with a pending PATIENT invitation there. */
    private Invited invited(String name, Hospital hospital, boolean registrationActive) {
        return invited(name, hospital, hospital, registrationActive, patientRole);
    }

    private Invited invited(String name, Hospital invitedAt, Hospital registeredAt, boolean registrationActive,
                            Role role) {
        seq++;
        User user = em.persist(User.builder()
            .username(name).passwordHash("hashed-password")
            .email(name + "@delivery.test").firstName(name).lastName("Fictional")
            .phoneNumber("+2267922" + seq).isActive(false).isDeleted(false).build());
        Patient patient = em.persist(Patient.builder()
            .user(user).firstName(name).lastName("Fictional")
            .dateOfBirth(LocalDate.of(1990, 1, 1)).gender("FEMALE")
            .phoneNumberPrimary("+2267933" + seq).email(name + "@patient.test")
            .hospitalId(registeredAt.getId()).build());
        em.persist(PatientHospitalRegistration.builder()
            .patient(patient).hospital(registeredAt).mrn("MRN-PAP-" + seq)
            .registrationDate(LocalDate.of(2026, 12, 21)).active(registrationActive).build());
        UserRoleHospitalAssignment assignment = em.persist(UserRoleHospitalAssignment.builder()
            .assignmentCode("ASSIGN-PAP" + seq).description("assignment")
            .user(user).hospital(invitedAt).role(role).confirmationCode("123456")
            .startDate(LocalDate.now()).assignedAt(LocalDateTime.now()).active(false).build());
        return new Invited(patient, assignment);
    }

    private record Invited(Patient patient, UserRoleHospitalAssignment assignment) {
    }

    private ActivationDeliveryState delivery(Invited invited, String channel, String outcome, String reason,
                                             LocalDateTime at) {
        UserRoleHospitalAssignment a = invited.assignment();
        return em.persist(ActivationDeliveryState.builder()
            .assignmentId(a.getId()).hospitalId(a.getHospital().getId()).userId(a.getUser().getId())
            .channel(channel).outcome(outcome).reasonCode(reason).targetMasked("+226*****12")
            .attemptedAt(at).attemptCount(1).build());
    }

    private List<UUID> patientsListedAt(Hospital hospital) {
        em.flush();
        em.clear();
        return deliveries.findPatientActivationProblems(hospital.getId(), PageRequest.of(0, 50)).getContent()
            .stream().map(PatientActivationProblem::getPatientId).toList();
    }

    @Test
    @DisplayName("a hospital lists its own patients' undelivered activation messages, never another hospital's")
    void ownHospitalOnly() {
        Invited failedA = invited("failed-a", hospitalA, true);
        delivery(failedA, "SMS", "FAILED", "PROVIDER_UNREACHABLE", ATTEMPT);
        Invited skippedA = invited("skipped-a", hospitalA, true);
        delivery(skippedA, "SMS", "SKIPPED", "RECIPIENT_NOT_ALLOWED", ATTEMPT.plusMinutes(1));
        Invited unknownA = invited("unknown-a", hospitalA, true);
        delivery(unknownA, "EMAIL", "UNKNOWN", "PROVIDER_NO_ANSWER", ATTEMPT.plusMinutes(2));
        Invited failedB = invited("failed-b", hospitalB, true);
        delivery(failedB, "SMS", "FAILED", "PROVIDER_UNREACHABLE", ATTEMPT);

        // Newest first.
        assertThat(patientsListedAt(hospitalA)).containsExactly(
            unknownA.patient().getId(), skippedA.patient().getId(), failedA.patient().getId());
        assertThat(patientsListedAt(hospitalB)).containsExactly(failedB.patient().getId());
        assertThat(patientsListedAt(hospital("HPAPC"))).isEmpty();
    }

    @Test
    @DisplayName("the row carries the channel, the outcome, the fixed reason and the time, and the total counts every row")
    void whatARowSays() {
        Invited patient = invited("row", hospitalA, true);
        ActivationDeliveryState sms = delivery(patient, "SMS", "FAILED", "PROVIDER_REJECTED", ATTEMPT);
        delivery(patient, "EMAIL", "SKIPPED", "MOCK_CHANNEL", ATTEMPT.minusMinutes(5));
        em.flush();
        em.clear();

        Page<PatientActivationProblem> page =
            deliveries.findPatientActivationProblems(hospitalA.getId(), PageRequest.of(0, 1));

        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(page.getContent()).singleElement().satisfies(row -> {
            assertThat(row.getDeliveryId()).isEqualTo(sms.getId());
            assertThat(row.getPatientId()).isEqualTo(patient.patient().getId());
            assertThat(row.getChannel()).isEqualTo("SMS");
            assertThat(row.getOutcome()).isEqualTo("FAILED");
            assertThat(row.getReasonCode()).isEqualTo("PROVIDER_REJECTED");
            assertThat(row.getAttemptedAt()).isEqualTo(ATTEMPT);
            assertThat(row.getAttemptCount()).isEqualTo(1);
        });
    }

    @Test
    @DisplayName("staff invitations stay on the assignments page: only PATIENT invitations are listed here")
    void neverStaff() {
        Invited staffMember = invited("nurse", hospitalA, hospitalA, true, nurse);
        delivery(staffMember, "SMS", "FAILED", "PROVIDER_UNREACHABLE", ATTEMPT);

        assertThat(patientsListedAt(hospitalA)).isEmpty();
    }

    @Test
    @DisplayName("a sent message, a queued mail and a channel with no contact are not problems")
    void notProblems() {
        Invited sent = invited("sent", hospitalA, true);
        delivery(sent, "SMS", "SENT", null, ATTEMPT);
        delivery(sent, "EMAIL", "SKIPPED", "NO_CONTACT", ATTEMPT);
        delivery(invited("queued", hospitalA, true), "EMAIL", "QUEUED", null, ATTEMPT);
        invited("never-tried", hospitalA, true);

        assertThat(patientsListedAt(hospitalA)).isEmpty();
    }

    @Test
    @DisplayName("a message delivered later on the other channel clears the row; one delivered earlier does not")
    void aLaterDeliveryClearsIt() {
        Invited reached = invited("reached", hospitalA, true);
        delivery(reached, "SMS", "FAILED", "PROVIDER_UNREACHABLE", ATTEMPT);
        delivery(reached, "EMAIL", "SENT", null, ATTEMPT.plusMinutes(10));
        Invited stillWaiting = invited("still-waiting", hospitalA, true);
        delivery(stillWaiting, "EMAIL", "SENT", null, ATTEMPT.minusDays(1));
        delivery(stillWaiting, "SMS", "FAILED", "PROVIDER_UNREACHABLE", ATTEMPT);

        assertThat(patientsListedAt(hospitalA)).containsExactly(stillWaiting.patient().getId());
    }

    @Test
    @DisplayName("the code handed over in person, or the account activated, takes the patient off the list")
    void resolvedOrActivated() {
        Invited shown = invited("shown", hospitalA, true);
        delivery(shown, "SMS", "FAILED", "PROVIDER_UNREACHABLE", ATTEMPT);
        Invited activated = invited("activated", hospitalA, true);
        delivery(activated, "SMS", "FAILED", "PROVIDER_UNREACHABLE", ATTEMPT);
        assertThat(patientsListedAt(hospitalA))
            .containsExactlyInAnyOrder(shown.patient().getId(), activated.patient().getId());

        assertThat(deliveries.resolveAll(shown.assignment().getId(), ActivationDeliveryState.RESOLUTION_CODE_SHOWN,
            LocalDateTime.now())).isEqualTo(1);
        UserRoleHospitalAssignment verified = em.find(UserRoleHospitalAssignment.class, activated.assignment().getId());
        verified.setActive(true);
        verified.setConfirmationVerifiedAt(LocalDateTime.now());
        em.persistAndFlush(verified);

        assertThat(patientsListedAt(hospitalA)).isEmpty();
    }

    @Test
    @DisplayName("a patient who left the hospital, or is registered only at another one, is not named")
    void registrationDecidesWhoIsNamed() {
        Invited left = invited("left", hospitalA, false);
        delivery(left, "SMS", "FAILED", "PROVIDER_UNREACHABLE", ATTEMPT);
        // Invited at A, but the patient record is registered at B only.
        Invited elsewhere = invited("elsewhere", hospitalA, hospitalB, true, patientRole);
        delivery(elsewhere, "SMS", "FAILED", "PROVIDER_UNREACHABLE", ATTEMPT);

        assertThat(patientsListedAt(hospitalA)).isEmpty();
        assertThat(patientsListedAt(hospitalB)).isEmpty();
    }
}
