package com.example.hms.service.emar;

import com.example.hms.BaseIT;
import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.MedicationAdministrationStatus;
import com.example.hms.enums.OrganizationType;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.MedicationAdministrationRecord;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.Prescription;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.nurse.NurseMedicationAdministrationRequestDTO;
import com.example.hms.payload.dto.pharmacy.WitnessConfirmationResponseDTO;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.MedicationAdministrationRecordRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.NurseTaskService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * QA R97-28 through the real service bean and the real transaction manager. {@code NurseTaskServiceImpl}
 * is read-only by default: the witness's confirmation has to be written all the same, and the controlled
 * dose that follows has to find it. A mocked repository cannot see a save that was never flushed.
 */
@DisplayName("R97-28: a witness confirmed at the bedside lets the controlled dose be recorded")
class ControlledDoseWitnessConfirmationIT extends BaseIT {

    private static final String WITNESS_PASSWORD = "Witness-Bedside-1";

    private final AtomicInteger sequence = new AtomicInteger();

    @Autowired private NurseTaskService nurseTasks;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private OrganizationRepository organizations;
    @Autowired private HospitalRepository hospitals;
    @Autowired private RoleRepository roles;
    @Autowired private UserRepository users;
    @Autowired private UserRoleHospitalAssignmentRepository assignments;
    @Autowired private StaffRepository staffRows;
    @Autowired private PatientRepository patients;
    @Autowired private PatientHospitalRegistrationRepository registrations;
    @Autowired private EncounterRepository encounters;
    @Autowired private PrescriptionRepository prescriptions;
    @Autowired private MedicationAdministrationRecordRepository mar;

    private Hospital hospital;
    private User nurseUser;
    private User witnessUser;
    private UserRoleHospitalAssignment assignment;
    private Staff staff;
    private Patient patient;
    private Encounter encounter;

    private String unique() {
        return UUID.randomUUID().toString().substring(0, 8) + sequence.incrementAndGet();
    }

    private User user(String tag, String password) {
        String id = unique();
        return users.save(User.builder().username(tag + id).passwordHash(passwordEncoder.encode(password))
            .email(tag + id + "@test.local").firstName("Bedside").lastName(tag).phoneNumber("+22670" + id)
            .isActive(true).build());
    }

    private UserRoleHospitalAssignment assigned(User user, Role role) {
        return assignments.save(UserRoleHospitalAssignment.builder().user(user).hospital(hospital)
            .role(role).active(true).assignmentCode("A" + unique()).description("Ward assignment")
            .startDate(LocalDate.now()).assignedAt(LocalDateTime.now()).build());
    }

    @BeforeEach
    void setUp() {
        Organization organization = organizations.save(Organization.builder().name("Bedside Network")
            .code("ORG-BED-" + unique()).type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        hospital = hospitals.save(Hospital.builder().name("Bedside Hospital").code("HBD" + unique())
            .city("Ville").country("Pays").address("1 Main St")
            .phoneNumber("+226558" + unique()).email("bed" + unique() + "@hospital.test")
            .organization(organization).build());
        Role nurse = roles.findByCode("ROLE_NURSE").orElseGet(() -> roles.save(
            Role.builder().name("Nurse").code("ROLE_NURSE").description("Nurse role").build()));
        nurseUser = user("nurse", "Nurse-Own-1");
        witnessUser = user("witness", WITNESS_PASSWORD);
        User patientUser = user("patient", "Patient-Own-1");
        assignment = assigned(nurseUser, nurse);
        assigned(witnessUser, nurse);
        staff = staffRows.save(Staff.builder().user(nurseUser).hospital(hospital).assignment(assignment)
            .employmentType(EmploymentType.FULL_TIME).jobTitle(com.example.hms.enums.JobTitle.NURSE)
            .licenseNumber("LIC-" + unique()).name("Bedside Nurse").active(true).build());
        patient = patients.save(Patient.builder().firstName("Awa").lastName("Bedside")
            .dateOfBirth(LocalDate.now().minusYears(35)).gender("F").address("Patient address")
            .city("Ville").country("Pays").phoneNumberPrimary("+22678" + unique())
            .email("ab" + unique() + "@patient.test").organizationId(organization.getId())
            .hospitalId(hospital.getId()).user(patientUser).build());
        registrations.save(PatientHospitalRegistration.builder().patient(patient).hospital(hospital)
            .mrn("BED" + unique()).registrationDate(LocalDate.now()).active(true).build());
        encounter = encounters.save(Encounter.builder().patient(patient).staff(staff).hospital(hospital)
            .assignment(assignment).encounterType(EncounterType.CONSULTATION).encounterDate(LocalDateTime.now())
            .code("ENC-" + unique()).build());
    }

    private Prescription signedMorphine() {
        return prescriptions.save(Prescription.builder().patient(patient).staff(staff)
            .encounter(encounter).hospital(hospital).assignment(assignment)
            .medicationName("Morphine").medicationDisplayName("Morphine").route("IV")
            .dosage("5 mg").frequency("si besoin").asNeeded(true).prnMinIntervalHours(4)
            .quantity(BigDecimal.TEN).quantityUnit("ampoule").controlledSubstance(true)
            .pharmacistVerifiedAt(LocalDateTime.now())
            .status(PrescriptionStatus.SIGNED).build());
    }

    private NurseMedicationAdministrationRequestDTO givenWith(UUID witnessUserId) {
        NurseMedicationAdministrationRequestDTO request = new NurseMedicationAdministrationRequestDTO();
        request.setStatus("GIVEN");
        request.setOverrideReason("Scanner en panne");
        request.setWitnessUserId(witnessUserId);
        request.setQuantityDrawn(BigDecimal.ONE);
        request.setWasteQuantity(new BigDecimal("0.5"));
        return request;
    }

    @Test
    void theConfirmationIsWrittenAndTheDoseThatFollowsFindsIt() {
        Prescription order = signedMorphine();

        WitnessConfirmationResponseDTO confirmed = nurseTasks.confirmAdministrationWitness(
            nurseUser.getId(), hospital.getId(), witnessUser.getId(), WITNESS_PASSWORD);
        nurseTasks.recordMedicationAdministration(
            order.getId(), nurseUser.getId(), hospital.getId(), givenWith(witnessUser.getId()));

        assertThat(confirmed.witnessedBy()).isEqualTo(witnessUser.getId());
        List<MedicationAdministrationRecord> doses = mar.findByPrescription_IdOrderByScheduledTimeDesc(order.getId());
        assertThat(doses).singleElement().satisfies(dose -> {
            assertThat(dose.getStatus()).isEqualTo(MedicationAdministrationStatus.GIVEN);
            assertThat(dose.getWitnessUser().getId()).isEqualTo(witnessUser.getId());
            assertThat(dose.getQuantityDrawn()).isEqualByComparingTo("1");
            assertThat(dose.getWasteQuantity()).isEqualByComparingTo("0.5");
        });
    }

    @Test
    void aWitnessOnlyPickedInTheListIsRefusedAndNoDoseIsKept() {
        Prescription order = signedMorphine();

        UUID orderId = order.getId();
        UUID nurseId = nurseUser.getId();
        UUID hospitalId = hospital.getId();
        NurseMedicationAdministrationRequestDTO request = givenWith(witnessUser.getId());

        assertThatThrownBy(() -> nurseTasks.recordMedicationAdministration(orderId, nurseId, hospitalId, request))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "nurse.mar.witness.notConfirmed");

        assertThat(mar.findByPrescription_IdOrderByScheduledTimeDesc(order.getId())).isEmpty();
    }
}
