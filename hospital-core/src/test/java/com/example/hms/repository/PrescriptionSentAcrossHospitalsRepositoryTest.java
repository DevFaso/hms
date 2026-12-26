package com.example.hms.repository;

import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.OrganizationType;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D652 on H2: the paged prescription list read across hospitals leaves out
 * another hospital's never-sent rows (DRAFT, PENDING_SIGNATURE) - the rows its
 * by-id read answers 404 for - and keeps the acting hospital's whatever their
 * status. The count query agrees.
 */
@DataJpaTest
@ActiveProfiles("test")
@org.springframework.context.annotation.Import(com.example.hms.security.EncryptionKeyHolder.class)
@DisplayName("Prescription list across hospitals hides foreign never-sent rows (QA D652)")
class PrescriptionSentAcrossHospitalsRepositoryTest {

    private static final List<PrescriptionStatus> NEVER_SENT =
        List.of(PrescriptionStatus.DRAFT, PrescriptionStatus.PENDING_SIGNATURE);

    @Autowired private PrescriptionRepository prescriptionRepository;
    @Autowired private TestEntityManager em;

    private Hospital hospital;
    private Hospital otherHospital;
    private Patient patient;
    private Staff doctorStaff;
    private Encounter encounter;
    private UserRoleHospitalAssignment doctorAssignment;
    private Staff doctorStaffB;
    private Encounter encounterB;
    private UserRoleHospitalAssignment doctorAssignmentB;

    private Prescription draftAtA;
    private Prescription pendingAtA;
    private Prescription signedAtA;
    private Prescription draftAtB;

    @BeforeEach
    void setUp() {
        Organization organization = em.persist(Organization.builder()
                .name("Sent Network").code("ORG-NS").type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        hospital = em.persist(hospital("HNS1", organization));
        otherHospital = em.persist(hospital("HNS2", organization));

        Role doctorRole = em.persist(Role.builder().name("Doctor").code("ROLE_DOCTOR").description("Doctor role").build());
        User doctor = em.persist(user("doctor"));
        doctorAssignment = em.persist(UserRoleHospitalAssignment.builder()
                .assignmentCode("ASSIGN-NS").description("Doctor assignment")
                .user(doctor).hospital(hospital).role(doctorRole)
                .startDate(LocalDate.now()).assignedAt(LocalDateTime.now()).active(true).build());
        doctorStaff = em.persist(Staff.builder()
                .user(doctor).hospital(hospital).assignment(doctorAssignment)
                .jobTitle(JobTitle.PHYSICIAN).employmentType(EmploymentType.FULL_TIME)
                .licenseNumber("LIC-NS").name("Dr. Doctor").active(true).build());
        User patientUser = em.persist(user("patient"));
        patient = em.persist(Patient.builder()
                .firstName("Aminata").lastName("Diallo").dateOfBirth(LocalDate.of(1992, 3, 10)).gender("F")
                .address("Patient address").city("Bobo-Dioulasso").country("Burkina Faso")
                .phoneNumberPrimary("+22678000001").email("aminata@patient.test")
                .organizationId(organization.getId()).hospitalId(hospital.getId()).user(patientUser).build());
        encounter = em.persist(Encounter.builder()
                .patient(patient).staff(doctorStaff).hospital(hospital).assignment(doctorAssignment)
                .encounterType(EncounterType.CONSULTATION).encounterDate(LocalDateTime.now())
                .code("ENC-NS").build());

        // Hospital B's own doctor and encounter: a prescription's staff, assignment
        // and encounter must belong to its hospital.
        User doctorB = em.persist(user("doctorb"));
        doctorAssignmentB = em.persist(UserRoleHospitalAssignment.builder()
                .assignmentCode("ASSIGN-NS-B").description("Doctor assignment B")
                .user(doctorB).hospital(otherHospital).role(doctorRole)
                .startDate(LocalDate.now()).assignedAt(LocalDateTime.now()).active(true).build());
        doctorStaffB = em.persist(Staff.builder()
                .user(doctorB).hospital(otherHospital).assignment(doctorAssignmentB)
                .jobTitle(JobTitle.PHYSICIAN).employmentType(EmploymentType.FULL_TIME)
                .licenseNumber("LIC-NS-B").name("Dr. Doctor B").active(true).build());
        encounterB = em.persist(Encounter.builder()
                .patient(patient).staff(doctorStaffB).hospital(otherHospital).assignment(doctorAssignmentB)
                .encounterType(EncounterType.CONSULTATION).encounterDate(LocalDateTime.now())
                .code("ENC-NS-B").build());

        draftAtA = rx(PrescriptionStatus.DRAFT, hospital);
        pendingAtA = rx(PrescriptionStatus.PENDING_SIGNATURE, hospital);
        signedAtA = rx(PrescriptionStatus.SIGNED, hospital);
        draftAtB = rx(PrescriptionStatus.DRAFT, otherHospital);
        em.flush();
        em.clear();
    }

    private static Hospital hospital(String code, Organization organization) {
        return Hospital.builder()
                .name("Sent Hospital " + code).code(code)
                .city("Ouagadougou").country("Burkina Faso").address("1 Main St")
                .phoneNumber("+226555" + code.hashCode()).email(code + "@hospital.test")
                .organization(organization).build();
    }

    private static User user(String prefix) {
        return User.builder()
                .username(prefix + "-ns").passwordHash("hashed-password")
                .email(prefix + "@never-sent.test").firstName(prefix + "FN").lastName("User")
                .phoneNumber("+22677" + Math.abs(prefix.hashCode() % 1000000)).isActive(true).build();
    }

    private Prescription rx(PrescriptionStatus status, Hospital at) {
        boolean atA = at == hospital;
        return em.persist(Prescription.builder()
                .patient(patient).staff(atA ? doctorStaff : doctorStaffB).encounter(atA ? encounter : encounterB)
                .hospital(at).assignment(atA ? doctorAssignment : doctorAssignmentB).medicationName("Amoxicillin")
                .quantity(BigDecimal.TEN).status(status).build());
    }

    private static List<UUID> ids(Page<Prescription> page) {
        return page.getContent().stream().map(Prescription::getId).toList();
    }

    @Test
    @DisplayName("acting at B: A's DRAFT and PENDING_SIGNATURE are left out, A's SIGNED and B's own DRAFT stay")
    void foreignNeverSentRowsAreLeftOut() {
        Page<Prescription> page = prescriptionRepository.findSentAcrossHospitals(patient.getId(),
            Set.of(hospital.getId(), otherHospital.getId()), otherHospital.getId(), NEVER_SENT, PageRequest.of(0, 1));

        assertThat(page.getTotalElements()).isEqualTo(2);
        Page<Prescription> all = prescriptionRepository.findSentAcrossHospitals(patient.getId(),
            Set.of(hospital.getId(), otherHospital.getId()), otherHospital.getId(), NEVER_SENT, PageRequest.of(0, 20));
        assertThat(ids(all)).containsExactlyInAnyOrder(signedAtA.getId(), draftAtB.getId())
            .doesNotContain(draftAtA.getId(), pendingAtA.getId());
    }

    @Test
    @DisplayName("the status-filtered variant applies the same rule")
    void statusFilteredVariant() {
        Page<Prescription> page = prescriptionRepository.findSentAcrossHospitalsAndStatusIn(patient.getId(),
            Set.of(hospital.getId(), otherHospital.getId()), otherHospital.getId(), NEVER_SENT,
            List.of(PrescriptionStatus.DRAFT), PageRequest.of(0, 20));

        assertThat(ids(page)).containsExactly(draftAtB.getId());
        assertThat(page.getTotalElements()).isEqualTo(1);
    }

    /** A row moved through the status setter, as every withdrawal path moves it (QA D1537). */
    private Prescription withdrawn(PrescriptionStatus before, PrescriptionStatus to, Hospital at) {
        boolean atA = at == hospital;
        Prescription p = Prescription.builder()
                .patient(patient).staff(atA ? doctorStaff : doctorStaffB).encounter(atA ? encounter : encounterB)
                .hospital(at).assignment(atA ? doctorAssignment : doctorAssignmentB).medicationName("Paracetamol")
                .quantity(BigDecimal.TEN).build();
        p.setStatus(before);
        p.setStatus(to);
        return em.persist(p);
    }

    /**
     * QA D1537 review (round 4): Prescription's update callback overrode BaseEntity.onUpdate (same name,
     * same package), so updatedAt stopped moving on an update and the FHIR _since exports missed changes.
     */
    @Test
    @DisplayName("QA D1537 review: an update moves updatedAt (BaseEntity's callback still runs)")
    void anUpdateMovesUpdatedAt() {
        java.time.LocalDateTime before = em.find(Prescription.class, signedAtA.getId()).getUpdatedAt();
        em.getEntityManager().createQuery("UPDATE Prescription p SET p.updatedAt = :past WHERE p.id = :id")
            .setParameter("past", java.time.LocalDateTime.now().minusDays(3)).setParameter("id", signedAtA.getId())
            .executeUpdate();
        em.clear();
        Prescription loaded = em.find(Prescription.class, signedAtA.getId());
        java.time.LocalDateTime stale = loaded.getUpdatedAt();
        loaded.setNotes("edited");
        em.flush();
        em.clear();
        assertThat(before).isNotNull();
        assertThat(em.find(Prescription.class, signedAtA.getId()).getUpdatedAt()).isAfter(stale);
    }

    @Test
    @DisplayName("QA D1537 review: a builder-made CANCELLED draft is flagged when it is inserted")
    void aBuilderMadeWithdrawnDraftIsFlaggedOnInsert() {
        Prescription built = em.persist(Prescription.builder()
                .patient(patient).staff(doctorStaff).encounter(encounter).hospital(hospital).assignment(doctorAssignment)
                .medicationName("Paracetamol").quantity(BigDecimal.TEN).status(PrescriptionStatus.CANCELLED).build());
        em.flush();
        em.clear();
        assertThat(prescriptionRepository.findById(built.getId())).get()
            .extracting(Prescription::isWithdrawnBeforeSigning).isEqualTo(true);
    }

    @Test
    @DisplayName("QA D1537: acting at B, A's draft withdrawn before signing is left out; A's signed order stopped stays")
    void aForeignDiscardedDraftIsLeftOut() {
        Prescription discardedAtA = withdrawn(PrescriptionStatus.DRAFT, PrescriptionStatus.CANCELLED, hospital);
        Prescription stoppedAtA = withdrawn(PrescriptionStatus.SIGNED, PrescriptionStatus.DISCONTINUED, hospital);
        em.flush();
        em.clear();

        Page<Prescription> atB = prescriptionRepository.findSentAcrossHospitals(patient.getId(),
            Set.of(hospital.getId(), otherHospital.getId()), otherHospital.getId(), NEVER_SENT, PageRequest.of(0, 20));
        assertThat(ids(atB)).contains(stoppedAtA.getId()).doesNotContain(discardedAtA.getId());
        assertThat(atB.getTotalElements()).isEqualTo(3);

        Page<Prescription> atA = prescriptionRepository.findSentAcrossHospitals(patient.getId(),
            Set.of(hospital.getId(), otherHospital.getId()), hospital.getId(), NEVER_SENT, PageRequest.of(0, 20));
        // QA D1537 review (round 4): the acting hospital's own discarded draft is no longer listed either.
        assertThat(ids(atA)).contains(stoppedAtA.getId()).doesNotContain(discardedAtA.getId());
    }

    @Test
    @DisplayName("QA D1537: the issued-orders page is chosen in the query, so a capped page is never thinned")
    void theIssuedPageIsChosenInTheQuery() {
        Prescription discardedAtA = withdrawn(PrescriptionStatus.PENDING_SIGNATURE, PrescriptionStatus.DISCONTINUED, hospital);
        Prescription stoppedAtA = withdrawn(PrescriptionStatus.SIGNED, PrescriptionStatus.CANCELLED, hospital);
        em.flush();
        em.clear();

        Page<Prescription> issued = prescriptionRepository.findIssuedByPatientId(patient.getId(),
            com.example.hms.service.support.PrescriptionIssuance.PROPOSALS, PageRequest.of(0, 1));
        assertThat(issued.getTotalElements()).isEqualTo(2);
        assertThat(issued.getContent()).hasSize(1);
        assertThat(prescriptionRepository.countIssuedByPatientId(patient.getId(),
            com.example.hms.service.support.PrescriptionIssuance.PROPOSALS)).isEqualTo(2);
        Page<Prescription> all = prescriptionRepository.findIssuedByPatientId(patient.getId(),
            com.example.hms.service.support.PrescriptionIssuance.PROPOSALS, PageRequest.of(0, 20));
        assertThat(ids(all)).containsExactlyInAnyOrder(signedAtA.getId(), stoppedAtA.getId())
            .doesNotContain(draftAtA.getId(), pendingAtA.getId(), draftAtB.getId(), discardedAtA.getId());

        Page<Prescription> atA = prescriptionRepository.findIssuedByPatientIdAndHospitalIdIn(patient.getId(),
            Set.of(hospital.getId()), com.example.hms.service.support.PrescriptionIssuance.PROPOSALS, PageRequest.of(0, 20));
        assertThat(ids(atA)).containsExactlyInAnyOrder(signedAtA.getId(), stoppedAtA.getId());
    }

    /** QA R117-J-10 (follow-up): the supply history of several orders, read at once. */
    @Test
    @DisplayName("the last hand-over and the last refill release of each order come back in one read")
    void supplyHistoryOfSeveralOrders() {
        LocalDateTime handedOver = LocalDateTime.now().minusDays(2).withNano(0);
        LocalDateTime released = LocalDateTime.now().minusHours(3).withNano(0);
        com.example.hms.model.pharmacy.Pharmacy dispensary = em.persist(com.example.hms.model.pharmacy.Pharmacy.builder()
                .hospital(hospital).name("Dispensary").build());
        User pharmacist = em.persist(user("pharmacist"));
        Prescription partly = em.find(Prescription.class, signedAtA.getId());
        Prescription untouched = em.find(Prescription.class, pendingAtA.getId());
        fill(partly, dispensary, pharmacist, com.example.hms.enums.DispenseStatus.PARTIAL, handedOver.minusDays(1));
        fill(partly, dispensary, pharmacist, com.example.hms.enums.DispenseStatus.PARTIAL, handedOver);
        // Neither a cancelled fill nor one still waiting for collection put medicine in the patient's hands.
        fill(partly, dispensary, pharmacist, com.example.hms.enums.DispenseStatus.CANCELLED, handedOver.plusDays(1));
        fill(untouched, dispensary, pharmacist, com.example.hms.enums.DispenseStatus.PENDING, null);
        refill(partly, com.example.hms.enums.RefillStatus.DISPENSED, released.minusDays(9));
        refill(partly, com.example.hms.enums.RefillStatus.APPROVED, released);
        refill(untouched, com.example.hms.enums.RefillStatus.DENIED, released);
        em.flush();
        em.clear();

        List<Object[]> rows = prescriptionRepository.findSupplyHistory(
            List.of(partly.getId(), untouched.getId()),
            Set.of(com.example.hms.enums.DispenseStatus.COMPLETED, com.example.hms.enums.DispenseStatus.PARTIAL),
            Set.of(com.example.hms.enums.RefillStatus.APPROVED, com.example.hms.enums.RefillStatus.DISPENSED));

        assertThat(rows).hasSize(2);
        Object[] ofPartly = rows.stream().filter(r -> partly.getId().equals(r[0])).findFirst().orElseThrow();
        Object[] ofUntouched = rows.stream().filter(r -> untouched.getId().equals(r[0])).findFirst().orElseThrow();
        assertThat(ofPartly[1]).isEqualTo(handedOver);
        assertThat(ofPartly[2]).isEqualTo(released);
        assertThat(ofUntouched[1]).isNull();
        assertThat(ofUntouched[2]).isNull();
    }

    /**
     * Review: a fill counts for its order wherever it was handed over. The read is not narrowed to one hospital's
     * pharmacies: the question is whether the patient holds medicine for the order (see the query's comment).
     */
    @Test
    @DisplayName("a hand-over at another hospital's pharmacy counts for the order it filled")
    void supplyHistoryCountsAHandOverAtAnotherHospital() {
        LocalDateTime atThePartner = LocalDateTime.now().minusDays(1).withNano(0);
        com.example.hms.model.pharmacy.Pharmacy partner = em.persist(com.example.hms.model.pharmacy.Pharmacy.builder()
                .hospital(otherHospital).name("Partner dispensary").build());
        User pharmacist = em.persist(user("partner-pharmacist"));
        Prescription orderOfA = em.find(Prescription.class, signedAtA.getId());
        Prescription untouchedOfA = em.find(Prescription.class, pendingAtA.getId());
        fill(orderOfA, partner, pharmacist, com.example.hms.enums.DispenseStatus.COMPLETED, atThePartner);
        em.flush();
        em.clear();

        List<Object[]> rows = prescriptionRepository.findSupplyHistory(
            List.of(orderOfA.getId(), untouchedOfA.getId()),
            Set.of(com.example.hms.enums.DispenseStatus.COMPLETED, com.example.hms.enums.DispenseStatus.PARTIAL),
            Set.of(com.example.hms.enums.RefillStatus.APPROVED, com.example.hms.enums.RefillStatus.DISPENSED));

        Object[] ofA = rows.stream().filter(r -> orderOfA.getId().equals(r[0])).findFirst().orElseThrow();
        Object[] ofUntouched = rows.stream().filter(r -> untouchedOfA.getId().equals(r[0])).findFirst().orElseThrow();
        assertThat(ofA[1]).isEqualTo(atThePartner);
        // Only the order that was filled: nothing leaks to another order of the same patient.
        assertThat(ofUntouched[1]).isNull();
    }

    private void fill(Prescription order, com.example.hms.model.pharmacy.Pharmacy dispensary, User by,
                      com.example.hms.enums.DispenseStatus status, LocalDateTime at) {
        em.persist(com.example.hms.model.pharmacy.Dispense.builder()
                .prescription(order).patient(patient).pharmacy(dispensary).dispensedByUser(by)
                .medicationName("Amoxicillin").quantityRequested(BigDecimal.TEN).quantityDispensed(BigDecimal.ONE)
                .status(status).dispensedAt(at).build());
    }

    private void refill(Prescription order, com.example.hms.enums.RefillStatus status, LocalDateTime decidedAt) {
        em.persist(com.example.hms.model.RefillRequest.builder()
                .patient(patient).prescription(order).status(status).decidedAt(decidedAt).build());
    }
}
