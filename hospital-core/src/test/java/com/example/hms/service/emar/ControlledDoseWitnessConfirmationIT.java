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
    @Autowired private com.example.hms.service.pharmacy.ControlledWitnessConfirmation confirmations;
    @Autowired private com.example.hms.repository.pharmacy.StockWitnessConfirmationRepository confirmationRows;
    @Autowired private com.example.hms.service.pharmacy.ControlledDrugRegisterService register;
    @Autowired private com.example.hms.repository.pharmacy.PharmacyRepository pharmacies;
    @Autowired private com.example.hms.repository.MedicationCatalogItemRepository catalog;
    @Autowired private com.example.hms.repository.pharmacy.InventoryItemRepository inventory;
    @Autowired private com.example.hms.repository.pharmacy.StockLotRepository lots;
    @Autowired private com.example.hms.repository.pharmacy.DispenseRepository dispenses;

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
        // The register is read at the caller's acting hospital.
        com.example.hms.security.context.HospitalContextHolder.setContext(
            com.example.hms.security.context.HospitalContext.builder()
                .principalUserId(nurseUser.getId())
                .principalUsername(nurseUser.getUsername())
                .activeHospitalId(hospital.getId())
                .permittedHospitalIds(java.util.Set.of(hospital.getId()))
                .build());
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                nurseUser.getUsername(), "n/a",
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_NURSE"))));
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        com.example.hms.security.context.HospitalContextHolder.clear();
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    private com.example.hms.model.pharmacy.Pharmacy pharmacy() {
        return pharmacies.save(com.example.hms.model.pharmacy.Pharmacy.builder().hospital(hospital)
            .name("Officine " + unique()).build());
    }

    /** A lot of a controlled item of {@code pharmacy}, counted in ampoules. */
    private com.example.hms.model.pharmacy.StockLot lotOf(com.example.hms.model.pharmacy.Pharmacy pharmacy) {
        com.example.hms.model.medication.MedicationCatalogItem item = catalog.save(
            com.example.hms.model.medication.MedicationCatalogItem.builder().nameFr("Morphine 10 mg " + unique())
                .genericName("morphine").hospital(hospital).controlled(true).build());
        com.example.hms.model.pharmacy.InventoryItem stocked = inventory.save(
            com.example.hms.model.pharmacy.InventoryItem.builder().pharmacy(pharmacy).medicationCatalogItem(item)
                .quantityOnHand(new BigDecimal("100")).unitPrice(new BigDecimal("50")).unit("ampoule").build());
        return lots.save(com.example.hms.model.pharmacy.StockLot.builder().inventoryItem(stocked)
            .lotNumber("LOT-" + unique()).expiryDate(LocalDate.now().plusYears(1))
            .initialQuantity(new BigDecimal("100")).remainingQuantity(new BigDecimal("100"))
            .receivedDate(LocalDate.now()).build());
    }

    private com.example.hms.model.pharmacy.Dispense fill(Prescription order, com.example.hms.model.pharmacy.StockLot lot,
                      com.example.hms.enums.DispenseStatus status) {
        return dispenses.save(com.example.hms.model.pharmacy.Dispense.builder().prescription(order).patient(patient)
            .pharmacy(lot.getInventoryItem().getPharmacy()).stockLot(lot).dispensedByUser(nurseUser)
            .medicationName("Morphine").quantityRequested(BigDecimal.ONE).quantityDispensed(BigDecimal.ONE)
            .status(status).build());
    }

    private com.example.hms.payload.dto.pharmacy.ControlledRegisterDTO registerOf(
            com.example.hms.model.pharmacy.Pharmacy pharmacy) {
        return register.register(pharmacy.getId(), null, LocalDate.now().minusDays(1), LocalDate.now().plusDays(1));
    }

    private void confirmAndGive(Prescription order) {
        nurseTasks.confirmAdministrationWitness(
            nurseUser.getId(), hospital.getId(), witnessUser.getId(), WITNESS_PASSWORD);
        nurseTasks.recordMedicationAdministration(
            order.getId(), nurseUser.getId(), hospital.getId(), givenWith(witnessUser.getId()));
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

        assertThat(confirmations.isConfirmedForAdministration(witnessUser.getId(), nurseUser.getId(), hospital.getId()))
            .isFalse();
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

    /** V676: a confirmation given for a stock movement never lets a dose through. */
    @Test
    void aConfirmationGivenForAStockMovementDoesNotConfirmADose() {
        Prescription order = signedMorphine();
        confirmations.confirm(witnessUser, nurseUser, hospital.getId(), WITNESS_PASSWORD);
        assertThat(confirmations.isConfirmed(witnessUser.getId(), nurseUser.getId(), hospital.getId())).isTrue();
        UUID orderId = order.getId();
        UUID nurseId = nurseUser.getId();
        UUID hospitalId = hospital.getId();
        NurseMedicationAdministrationRequestDTO request = givenWith(witnessUser.getId());

        assertThatThrownBy(() -> nurseTasks.recordMedicationAdministration(orderId, nurseId, hospitalId, request))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "nurse.mar.witness.notConfirmed");
    }

    /** V676: a confirmation given at the bedside never stands for a stock movement. */
    @Test
    void aBedsideConfirmationDoesNotConfirmAStockMovement() {
        nurseTasks.confirmAdministrationWitness(
            nurseUser.getId(), hospital.getId(), witnessUser.getId(), WITNESS_PASSWORD);

        assertThat(confirmations.isConfirmedForAdministration(witnessUser.getId(), nurseUser.getId(), hospital.getId()))
            .isTrue();
        assertThat(confirmations.isConfirmed(witnessUser.getId(), nurseUser.getId(), hospital.getId())).isFalse();
        assertThat(confirmationRows.findAll()).filteredOn(row -> witnessUser.getId().equals(row.getWitnessUserId()))
            .singleElement().satisfies(row -> assertThat(row.getPurpose())
                .isEqualTo(com.example.hms.enums.WitnessConfirmationPurpose.ADMINISTRATION));
    }

    /** Review of #1638: with no fill at the hospital no lot is invented, and the register still lists the waste. */
    @Test
    void wasteWithNoFillIsListedOnTheRegisterAsNotAttributed() {
        com.example.hms.model.pharmacy.Pharmacy pharmacy = pharmacy();
        Prescription order = signedMorphine();

        confirmAndGive(order);

        UUID doseId = mar.findByPrescription_IdOrderByScheduledTimeDesc(order.getId()).get(0).getId();
        assertThat(registerOf(pharmacy).unattributedWaste()).singleElement().satisfies(waste -> {
            assertThat(waste.administrationId()).isEqualTo(doseId);
            assertThat(waste.quantityDrawn()).isEqualByComparingTo("1");
            assertThat(waste.quantityGiven()).isEqualByComparingTo("0.5");
            assertThat(waste.quantityDiscarded()).isEqualByComparingTo("0.5");
            assertThat(waste.witnessedBy()).contains("witness");
        });
    }

    /** Review of #1638: one handed-over lot (a cancelled fill of another lot does not count) carries the row. */
    @Test
    void wasteOfAPrescriptionFilledFromOneLotIsALedgerRowOnThatLot() {
        com.example.hms.model.pharmacy.Pharmacy pharmacy = pharmacy();
        com.example.hms.model.pharmacy.StockLot handedOver = lotOf(pharmacy);
        Prescription order = signedMorphine();
        fill(order, handedOver, com.example.hms.enums.DispenseStatus.COMPLETED);
        fill(order, lotOf(pharmacy), com.example.hms.enums.DispenseStatus.CANCELLED);

        confirmAndGive(order);

        com.example.hms.payload.dto.pharmacy.ControlledRegisterDTO read = registerOf(pharmacy);
        assertThat(read.unattributedWaste()).isEmpty();
        assertThat(read.drugs()).flatExtracting(com.example.hms.payload.dto.pharmacy.ControlledRegisterDrugDTO::entries)
            .singleElement().satisfies(entry -> {
                assertThat(entry.movementType()).isEqualTo("ADMINISTRATION_WASTE");
                assertThat(entry.lotNumber()).isEqualTo(handedOver.getLotNumber());
                assertThat(entry.quantity()).isEqualByComparingTo("0.5");
                assertThat(entry.balanceAfter()).isEqualByComparingTo("0");
                assertThat(entry.witnessedBy()).contains("witness");
            });
    }

    @Test
    void laterHandoverCannotSupplyAnEarlierDose() {
        var pharmacy = pharmacy();
        var order = signedMorphine();
        var future = fill(order, lotOf(pharmacy), com.example.hms.enums.DispenseStatus.COMPLETED);
        future.setDispensedAt(LocalDateTime.now().plusHours(1));
        dispenses.saveAndFlush(future);
        confirmAndGive(order);
        assertThat(registerOf(pharmacy).unattributedWaste()).hasSize(1);
    }

    @Test
    void wasteRemainsReportableAfterTheItemLeavesTheControlledList() {
        var pharmacy = pharmacy();
        var lot = lotOf(pharmacy);
        var order = signedMorphine();
        fill(order, lot, com.example.hms.enums.DispenseStatus.COMPLETED);
        confirmAndGive(order);
        var item = lot.getInventoryItem().getMedicationCatalogItem();
        item.setControlled(false);
        catalog.saveAndFlush(item);
        lot.getInventoryItem().setUnit("box");
        inventory.saveAndFlush(lot.getInventoryItem());
        var report = registerOf(pharmacy);
        assertThat(report.unattributedWaste()).isEmpty();
        assertThat(report.drugs()).singleElement().satisfies(drug -> {
            assertThat(drug.openingBalance()).isNull();
            assertThat(drug.entries()).singleElement().satisfies(entry -> {
                assertThat(entry.lotNumber()).isEqualTo(lot.getLotNumber());
                assertThat(entry.unitSnapshot()).isEqualTo("ampoule");
                assertThat(entry.witnessedBy()).contains("witness");
                assertThat(entry.quantity()).isEqualByComparingTo("0.5");
            });
        });
        String csv = new String(register.exportCsv(pharmacy.getId(), null, LocalDate.now().minusDays(1),
            LocalDate.now().plusDays(1)), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(csv).containsOnlyOnce(lot.getLotNumber()).contains("ampoule").contains("witness");
    }

    /** Review of #1638: fills from two lots do not say which one the dose came from; neither is taken. */
    @Test
    void wasteOfAPrescriptionFilledFromTwoLotsIsNotAttributedToEither() {
        com.example.hms.model.pharmacy.Pharmacy pharmacy = pharmacy();
        Prescription order = signedMorphine();
        fill(order, lotOf(pharmacy), com.example.hms.enums.DispenseStatus.COMPLETED);
        fill(order, lotOf(pharmacy), com.example.hms.enums.DispenseStatus.PARTIAL);

        confirmAndGive(order);

        com.example.hms.payload.dto.pharmacy.ControlledRegisterDTO read = registerOf(pharmacy);
        assertThat(read.drugs()).flatExtracting(com.example.hms.payload.dto.pharmacy.ControlledRegisterDrugDTO::entries)
            .isEmpty();
        assertThat(read.unattributedWaste()).singleElement()
            .satisfies(waste -> assertThat(waste.quantityDiscarded()).isEqualByComparingTo("0.5"));
    }

    /**
     * Review of #1638: a register asked for one drug lists the unattributed waste of that drug only; a dose
     * whose prescription names no catalogue entry is listed in the all-drugs view only.
     */
    @Test
    void aRegisterAskedForOneDrugListsOnlyThatDrugsUnattributedWaste() {
        com.example.hms.model.pharmacy.Pharmacy pharmacy = pharmacy();
        com.example.hms.model.pharmacy.InventoryItem morphine = lotOf(pharmacy).getInventoryItem();
        com.example.hms.model.pharmacy.InventoryItem other = lotOf(pharmacy).getInventoryItem();
        Prescription onMorphine = signedMorphine();
        onMorphine.setMedicationCatalogItemId(morphine.getMedicationCatalogItem().getId());
        prescriptions.save(onMorphine);
        Prescription onTheOther = signedMorphine();
        onTheOther.setMedicationCatalogItemId(other.getMedicationCatalogItem().getId());
        prescriptions.save(onTheOther);
        Prescription onNoCatalogueEntry = signedMorphine();

        confirmAndGive(onMorphine);
        confirmAndGive(onTheOther);
        confirmAndGive(onNoCatalogueEntry);

        UUID morphineDose = mar.findByPrescription_IdOrderByScheduledTimeDesc(onMorphine.getId()).get(0).getId();
        UUID otherDose = mar.findByPrescription_IdOrderByScheduledTimeDesc(onTheOther.getId()).get(0).getId();
        LocalDate from = LocalDate.now().minusDays(1);
        LocalDate to = LocalDate.now().plusDays(1);
        assertThat(register.register(pharmacy.getId(), morphine.getId(), from, to).unattributedWaste())
            .extracting(com.example.hms.payload.dto.pharmacy.ControlledRegisterUnattributedWasteDTO::administrationId)
            .containsExactly(morphineDose);
        assertThat(register.register(pharmacy.getId(), other.getId(), from, to).unattributedWaste())
            .extracting(com.example.hms.payload.dto.pharmacy.ControlledRegisterUnattributedWasteDTO::administrationId)
            .containsExactly(otherDose);
        assertThat(registerOf(pharmacy).unattributedWaste()).hasSize(3);
    }
}
