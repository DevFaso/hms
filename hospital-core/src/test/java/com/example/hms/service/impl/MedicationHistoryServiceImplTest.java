package com.example.hms.service.impl;

import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.PharmacyFillMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.Staff;
import com.example.hms.model.medication.DrugInteraction;
import com.example.hms.model.medication.PharmacyFill;
import com.example.hms.payload.dto.medication.MedicationTimelineEntryDTO;
import com.example.hms.payload.dto.medication.MedicationTimelineResponseDTO;
import com.example.hms.payload.dto.medication.PharmacyFillRequestDTO;
import com.example.hms.payload.dto.medication.PharmacyFillResponseDTO;
import com.example.hms.repository.DrugInteractionRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.service.support.PatientChartAccess;
import com.example.hms.repository.PharmacyFillRepository;
import com.example.hms.repository.PrescriptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import java.util.Map;
import java.util.Set;

@ExtendWith(MockitoExtension.class)
class MedicationHistoryServiceImplTest {

    @Mock private PharmacyFillRepository pharmacyFillRepository;
    @Mock private PrescriptionRepository prescriptionRepository;
    @Mock private DrugInteractionRepository drugInteractionRepository;
    @Mock private com.example.hms.repository.MedicationCatalogItemRepository medicationCatalogItemRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private PatientChartAccess patientChartAccess;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private PharmacyFillMapper pharmacyFillMapper;
    @Mock private com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;
    @Mock private com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;

    @org.mockito.Mock
    private com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;

    @InjectMocks private MedicationHistoryServiceImpl service;

    private UUID patientId, hospitalId;
    private Patient patient;
    private Hospital hospital;

    private org.springframework.context.MessageSource previousMessages;

    @org.junit.jupiter.api.AfterEach
    void restoreMessages() {
        com.example.hms.utility.MessageUtil.setMessageSource(previousMessages);
    }

    @BeforeEach
    void setUp() {
        previousMessages = (org.springframework.context.MessageSource)
            org.springframework.test.util.ReflectionTestUtils.getField(com.example.hms.utility.MessageUtil.class, "messageSource");
        com.example.hms.utility.MessageUtil.setMessageSource(new com.example.hms.config.LocaleConfig().messageSource());
        patientId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        patient = new Patient(); patient.setId(patientId);
        hospital = new Hospital(); hospital.setId(hospitalId);
        // E9 #59c — the read spans the readable set; by default just the acting hospital.
        lenient().when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId)))
            .thenReturn(Set.of(hospitalId));
    }

    @Test void getMedicationTimeline_success_emptyLists() {
        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of());
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result).isNotNull();
        assertThat(result.getTotalMedications()).isZero();
        assertThat(result.getActiveMedications()).isZero();
        assertThat(result.isPolypharmacyDetected()).isFalse();
    }

    @Test void getMedicationTimeline_withPrescriptions() {
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setMedicationName("Aspirin");
        rx.setMedicationCode("ASP001");
        rx.setCreatedAt(LocalDateTime.now().minusDays(5));
        rx.setDuration("10 days");

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(rx));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getTotalMedications()).isEqualTo(1);
        assertThat(result.getTimeline()).hasSize(1);
        assertThat(result.getTimeline().get(0).getMedicationName()).isEqualTo("Aspirin");
    }

    @Test void getMedicationTimeline_prescriptionCarriesSigningDate() {
        // D1573: a signed order names when it was signed, so a foreign row can say so.
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setMedicationName("Aspirin");
        rx.setCreatedAt(LocalDateTime.now().minusDays(5));
        LocalDateTime signed = LocalDateTime.now().minusDays(4);
        rx.setSignedAt(signed);
        rx.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(rx));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getTimeline().get(0).getSignedAt()).isEqualTo(signed);
    }

    @Test void getMedicationTimeline_patientNotFound() {
        when(patientChartAccess.require(patientId, hospitalId))
            .thenThrow(new ResourceNotFoundException("patient.notFound", patientId));
        assertThatThrownBy(() -> service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void getMedicationTimeline_withDateRange() {
        LocalDate start = LocalDate.now().minusDays(30);
        LocalDate end = LocalDate.now();
        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of());
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInAndFillDateBetweenOrderByFillDateDesc(patientId, Set.of(hospitalId), start, end)).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, start, end, Locale.ENGLISH);
        assertThat(result).isNotNull();
    }

    @Test void createPharmacyFill_success() {
        PharmacyFillRequestDTO req = new PharmacyFillRequestDTO();
        req.setPatientId(patientId);
        req.setHospitalId(hospitalId);
        PharmacyFill fill = new PharmacyFill(); fill.setId(UUID.randomUUID());
        PharmacyFillResponseDTO expected = PharmacyFillResponseDTO.builder().id(fill.getId()).build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(pharmacyFillMapper.toEntity(eq(req), eq(patient), eq(hospital), any())).thenReturn(fill);
        when(pharmacyFillRepository.save(fill)).thenReturn(fill);
        when(pharmacyFillMapper.toResponseDTO(fill)).thenReturn(expected);

        PharmacyFillResponseDTO result = service.createPharmacyFill(req, Locale.ENGLISH);
        assertThat(result.getId()).isEqualTo(fill.getId());
    }

    @Test void createPharmacyFill_patientNotFound() {
        PharmacyFillRequestDTO req = new PharmacyFillRequestDTO();
        req.setPatientId(patientId); req.setHospitalId(hospitalId);
        when(patientRepository.findById(patientId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.createPharmacyFill(req, Locale.ENGLISH)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void getPharmacyFillById_success() {
        UUID fillId = UUID.randomUUID();
        PharmacyFill fill = new PharmacyFill(); fill.setId(fillId);
        PharmacyFillResponseDTO expected = PharmacyFillResponseDTO.builder().id(fillId).build();
        when(pharmacyFillRepository.findById(fillId)).thenReturn(Optional.of(fill));
        when(pharmacyFillMapper.toResponseDTO(fill)).thenReturn(expected);
        assertThat(service.getPharmacyFillById(fillId, Locale.ENGLISH).getId()).isEqualTo(fillId);
    }

    @Test void getPharmacyFillById_notFound() {
        UUID fillId = UUID.randomUUID();
        when(pharmacyFillRepository.findById(fillId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getPharmacyFillById(fillId, Locale.ENGLISH)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void getPharmacyFillsByPatient() {
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        assertThat(service.getPharmacyFillsByPatient(patientId, hospitalId, Locale.ENGLISH)).isEmpty();
    }

    @Test void updatePharmacyFill_success() {
        UUID fillId = UUID.randomUUID();
        PharmacyFill fill = new PharmacyFill(); fill.setId(fillId);
        PharmacyFillRequestDTO req = new PharmacyFillRequestDTO();
        PharmacyFillResponseDTO expected = PharmacyFillResponseDTO.builder().id(fillId).build();
        when(pharmacyFillRepository.findById(fillId)).thenReturn(Optional.of(fill));
        when(pharmacyFillRepository.save(fill)).thenReturn(fill);
        when(pharmacyFillMapper.toResponseDTO(fill)).thenReturn(expected);
        assertThat(service.updatePharmacyFill(fillId, req, Locale.ENGLISH).getId()).isEqualTo(fillId);
    }

    @Test void deletePharmacyFill_success() {
        UUID fillId = UUID.randomUUID();
        PharmacyFill fill = new PharmacyFill();
        when(pharmacyFillRepository.findById(fillId)).thenReturn(Optional.of(fill));
        service.deletePharmacyFill(fillId, Locale.ENGLISH);
        verify(pharmacyFillRepository).delete(fill);
    }

    @Test void deletePharmacyFill_notFound() {
        UUID fillId = UUID.randomUUID();
        when(pharmacyFillRepository.findById(fillId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.deletePharmacyFill(fillId, Locale.ENGLISH)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void getMedicationTimeline_hospitalNotFound() {
        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void getMedicationTimeline_withPharmacyFills() {
        PharmacyFill fill = PharmacyFill.builder()
            .patient(patient).hospital(hospital)
            .medicationName("Metformin")
            .ndcCode("NDC001")
            .fillDate(LocalDate.now().minusDays(5))
            .daysSupply(30)
            .quantityDispensed(BigDecimal.valueOf(90))
            .quantityUnit("tablets")
            .strength("500mg")
            .dosageForm("tablet")
            .controlledSubstance(false)
            .build();
        fill.setId(UUID.randomUUID());
        fill.setCreatedAt(LocalDateTime.now());

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of());
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of(fill));
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getTotalMedications()).isEqualTo(1);
        assertThat(result.getTimeline()).hasSize(1);
        MedicationTimelineEntryDTO entry = result.getTimeline().get(0);
        assertThat(entry.getMedicationName()).isEqualTo("Metformin");
        assertThat(entry.getEntryType()).isEqualTo("PHARMACY_FILL");
        assertThat(entry.getEndDate()).isNotNull();
    }

    @Test void getMedicationTimeline_fillWithSourceSystem() {
        PharmacyFill fill = PharmacyFill.builder()
            .patient(patient).hospital(hospital)
            .medicationName("Aspirin")
            .fillDate(LocalDate.now())
            .sourceSystem("CVS Pharmacy")
            .controlledSubstance(true)
            .build();
        fill.setId(UUID.randomUUID());
        fill.setCreatedAt(LocalDateTime.now());

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of());
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of(fill));
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getControlledSubstances()).isEqualTo(1);
    }

    @Test void getMedicationTimeline_withOverlappingPrescriptions() {
        Prescription rx1 = new Prescription();
        rx1.setId(UUID.randomUUID());
        rx1.setMedicationName("Aspirin");
        rx1.setMedicationCode("ASP001");
        rx1.setCreatedAt(LocalDateTime.now().minusDays(10));
        rx1.setDuration("30 days");

        Prescription rx2 = new Prescription();
        rx2.setId(UUID.randomUUID());
        rx2.setMedicationName("Aspirin");
        rx2.setMedicationCode("ASP001");
        rx2.setCreatedAt(LocalDateTime.now().minusDays(5));
        rx2.setDuration("30 days");

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(rx1, rx2));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getMedicationsWithOverlaps()).isEqualTo(2);
    }

    @Test void getMedicationTimeline_withDrugInteractions() {
        Prescription rx1 = new Prescription();
        rx1.setId(UUID.randomUUID());
        rx1.setMedicationName("Warfarin");
        rx1.setMedicationCode("WAR001");
        rx1.setCreatedAt(LocalDateTime.now().minusDays(5));

        Prescription rx2 = new Prescription();
        rx2.setId(UUID.randomUUID());
        rx2.setMedicationName("Aspirin");
        rx2.setMedicationCode("ASP001");
        rx2.setCreatedAt(LocalDateTime.now().minusDays(3));

        DrugInteraction interaction = DrugInteraction.builder()
            .drug1Code("WAR001").drug1Name("Warfarin")
            .drug2Code("ASP001").drug2Name("Aspirin")
            .severity(com.example.hms.enums.InteractionSeverity.MAJOR)
            .description("Increased bleeding risk")
            .recommendation("Monitor closely")
            .mechanism("Additive anticoagulant effect")
            .clinicalEffects("Hemorrhage")
            .requiresAvoidance(false)
            .requiresDoseAdjustment(true)
            .requiresMonitoring(true)
            .monitoringParameters("INR")
            .monitoringIntervalHours(24)
            .sourceDatabase("FDA")
            .evidenceLevel("HIGH")
            .literatureReferences("PMID123")
            .active(true)
            .build();
        interaction.setId(UUID.randomUUID());

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(rx1, rx2));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of(interaction));

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getMedicationsWithInteractions()).isEqualTo(2);
        assertThat(result.getDetectedInteractions()).hasSize(1);
        assertThat(result.getWarnings()).anyMatch(w -> w.contains("interaction"));
    }

    @Test void getMedicationTimeline_polypharmacyDetected() {
        // Create 5+ concurrent medications
        List<Prescription> rxList = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Prescription rx = new Prescription();
            rx.setId(UUID.randomUUID());
            rx.setMedicationName("Drug" + i);
            rx.setMedicationCode("D" + i);
            rx.setCreatedAt(LocalDateTime.now().minusDays(2));
            rx.setDuration("30 days");
            rxList.add(rx);
        }

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(rxList);
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.isPolypharmacyDetected()).isTrue();
        assertThat(result.getConcurrentMedicationsCount()).isGreaterThanOrEqualTo(5);
        assertThat(result.getWarnings()).anyMatch(w -> w.contains("Polypharmacy"));
    }

    @Test void qaD678CatalogControlledMorphineWithoutTheTickIsControlledInTheHistory() {
        com.example.hms.repository.MedicationCatalogItemRepository catalog =
            mock(com.example.hms.repository.MedicationCatalogItemRepository.class);
        UUID item = UUID.randomUUID();
        com.example.hms.model.medication.MedicationCatalogItem morphine =
            new com.example.hms.model.medication.MedicationCatalogItem();
        morphine.setControlled(true);
        when(catalog.findByIdAndHospital_Id(item, hospitalId)).thenReturn(Optional.of(morphine));
        service.setControlledResolver(new com.example.hms.service.pharmacy.PrescriptionControlledResolver(catalog));
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setMedicationName("Morphine");
        rx.setCreatedAt(LocalDateTime.now().minusDays(1));
        rx.setHospital(hospital);
        rx.setMedicationCatalogItemId(item);
        rx.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(rx));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getTimeline()).singleElement()
            .extracting(MedicationTimelineEntryDTO::isControlledSubstance).isEqualTo(true);
        assertThat(result.getControlledSubstances()).isEqualTo(1);
    }

    @Test void getMedicationTimeline_prescriptionWithDisplayName() {
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setMedicationName("generic_name");
        rx.setMedicationDisplayName("Brand Name Drug");
        rx.setDosage("500mg");
        rx.setFrequency("twice daily");
        rx.setRoute("oral");
        rx.setQuantity(BigDecimal.valueOf(60));
        rx.setQuantityUnit("tablets");
        rx.setCreatedAt(LocalDateTime.now().minusDays(5));
        rx.setDuration("2 weeks");
        rx.setPharmacyName("Test Pharmacy");
        rx.setControlledSubstance(true);
        rx.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);

        Staff staff = new Staff();
        staff.setUser(new com.example.hms.model.User());
        staff.getUser().setFirstName("Dr");
        staff.getUser().setLastName("Smith");
        rx.setStaff(staff);

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(rx));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getTimeline()).hasSize(1);
        MedicationTimelineEntryDTO entry = result.getTimeline().get(0);
        assertThat(entry.getMedicationName()).isEqualTo("Brand Name Drug");
        assertThat(entry.getDosage()).isEqualTo("500mg");
        assertThat(entry.isControlledSubstance()).isTrue();
    }

    @Test void getMedicationTimeline_durationMonths() {
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setMedicationName("Long Med");
        rx.setCreatedAt(LocalDateTime.now().minusDays(5));
        rx.setDuration("3 months");

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(rx));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getTimeline()).hasSize(1);
        assertThat(result.getTimeline().get(0).getEndDate()).isNotNull();
    }

    /**
     * Review of #1711: a dated course ends on the calendar. Before #1711 the history read « N months » with
     * plusMonths; #1711 counted 30 days a month, so a one-month course started on 31 January moved from
     * 28 February to 2 March without any edit of the prescription.
     */
    @org.junit.jupiter.params.ParameterizedTest(name = "{1} from {0} ends {2}")
    @org.junit.jupiter.params.provider.CsvSource({
        "2025-01-31, 1 month, 2025-02-28",
        "2024-01-31, 1 month, 2024-02-29",
        "2025-12-31, pendant 2 mois, 2026-02-28",
        "2024-02-29, 1 year, 2025-02-28",
        "2025-01-31, 10 days, 2025-02-10",
        "2025-01-31, 2 weeks, 2025-02-14"
    })
    void getMedicationTimeline_endsOnTheCalendar(LocalDate start, String duration, LocalDate end) {
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setMedicationName("Fictional Med");
        rx.setCreatedAt(start.atTime(9, 0));
        rx.setDuration(duration);

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(rx));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getTimeline()).hasSize(1);
        assertThat(result.getTimeline().get(0).getStartDate()).isEqualTo(start);
        assertThat(result.getTimeline().get(0).getEndDate()).isEqualTo(end);
    }

    @Test void getMedicationTimeline_durationWeeks() {
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setMedicationName("Short Med");
        rx.setCreatedAt(LocalDateTime.now().minusDays(5));
        rx.setDuration("2 weeks");

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(rx));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getTimeline()).hasSize(1);
        assertThat(result.getTimeline().get(0).getEndDate()).isNotNull();
    }

    @Test void getMedicationTimeline_unparsableDuration_endDateNull() {
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setMedicationName("Med");
        rx.setCreatedAt(LocalDateTime.now().minusDays(5));
        rx.setDuration("as needed");

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(rx));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getTimeline().get(0).getEndDate()).isNull();
    }

    @Test void getMedicationTimeline_nameBasedOverlap() {
        Prescription rx1 = new Prescription();
        rx1.setId(UUID.randomUUID());
        rx1.setMedicationName("Aspirin 100mg");
        // No medication code
        rx1.setCreatedAt(LocalDateTime.now().minusDays(10));
        rx1.setDuration("30 days");

        Prescription rx2 = new Prescription();
        rx2.setId(UUID.randomUUID());
        rx2.setMedicationName("Aspirin 100mg Tablets");
        rx2.setCreatedAt(LocalDateTime.now().minusDays(5));
        rx2.setDuration("30 days");

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(rx1, rx2));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getMedicationsWithOverlaps()).isEqualTo(2);
    }

    @Test void getMedicationTimeline_withStartDateOnly() {
        LocalDate start = LocalDate.now().minusDays(30);
        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of());
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, start, null, Locale.ENGLISH);
        assertThat(result).isNotNull();
    }

    @Test void getMedicationTimeline_prescriptionWithNullCreatedAt_sortsSafely() {
        Prescription rx1 = new Prescription();
        rx1.setId(UUID.randomUUID());
        rx1.setMedicationName("Med1");
        rx1.setCreatedAt(null); // null created at

        Prescription rx2 = new Prescription();
        rx2.setId(UUID.randomUUID());
        rx2.setMedicationName("Med2");
        rx2.setCreatedAt(LocalDateTime.now());

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(rx1, rx2));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);
        assertThat(result.getTimeline()).hasSize(2);
    }

    @Test void createPharmacyFill_withPrescription() {
        UUID rxId = UUID.randomUUID();
        Prescription rx = new Prescription();
        rx.setId(rxId);
        rx.setHospital(hospital);

        PharmacyFillRequestDTO req = new PharmacyFillRequestDTO();
        req.setPatientId(patientId);
        req.setHospitalId(hospitalId);
        req.setPrescriptionId(rxId);

        PharmacyFill fill = new PharmacyFill();
        fill.setId(UUID.randomUUID());
        PharmacyFillResponseDTO expected = PharmacyFillResponseDTO.builder().id(fill.getId()).build();

        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findById(rxId)).thenReturn(Optional.of(rx));
        when(pharmacyFillMapper.toEntity(req, patient, hospital, rx)).thenReturn(fill);
        when(pharmacyFillRepository.save(fill)).thenReturn(fill);
        when(pharmacyFillMapper.toResponseDTO(fill)).thenReturn(expected);

        PharmacyFillResponseDTO result = service.createPharmacyFill(req, Locale.ENGLISH);
        assertThat(result.getId()).isEqualTo(fill.getId());
    }

    @Test void createPharmacyFill_hospitalNotFound() {
        PharmacyFillRequestDTO req = new PharmacyFillRequestDTO();
        req.setPatientId(patientId);
        req.setHospitalId(hospitalId);
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.createPharmacyFill(req, Locale.ENGLISH)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void updatePharmacyFill_notFound() {
        UUID fillId = UUID.randomUUID();
        when(pharmacyFillRepository.findById(fillId)).thenReturn(Optional.empty());
        PharmacyFillRequestDTO request = new PharmacyFillRequestDTO();
        assertThatThrownBy(() -> service.updatePharmacyFill(fillId, request, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void getMedicationTimeline_overlappingWarning() {
        Prescription rx1 = new Prescription();
        rx1.setId(UUID.randomUUID());
        rx1.setMedicationName("Drug");
        rx1.setMedicationCode("D001");
        rx1.setCreatedAt(LocalDateTime.now().minusDays(10));
        rx1.setDuration("30 days");

        Prescription rx2 = new Prescription();
        rx2.setId(UUID.randomUUID());
        rx2.setMedicationName("Drug");
        rx2.setMedicationCode("D001");
        rx2.setCreatedAt(LocalDateTime.now().minusDays(5));
        rx2.setDuration("30 days");

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(rx1, rx2));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of());
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getWarnings()).anyMatch(w -> w.contains("overlapping"));
    }

    @Test void getMedicationTimeline_fillWithRxnormCode() {
        PharmacyFill fill = PharmacyFill.builder()
            .patient(patient).hospital(hospital)
            .medicationName("Ibuprofen")
            .rxnormCode("RX001")
            .fillDate(LocalDate.now().minusDays(5))
            .prescriberName("Dr. Jones")
            .pharmacyName("CVS Pharmacy")
            .controlledSubstance(false)
            .build();
        fill.setId(UUID.randomUUID());
        fill.setCreatedAt(LocalDateTime.now());

        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of());
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of(fill));
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        MedicationTimelineEntryDTO entry = result.getTimeline().get(0);
        assertThat(entry.getMedicationCode()).isEqualTo("RX001");
    }

    @Test void getMedicationTimeline_followsThePatientWithProvenanceAndAccountsTheReach() {
        // E9 #59c — a prescription from Hôpital B and a fill dispensed there
        // are on the timeline at Hôpital A, each entry naming its hospital,
        // and the reach of the whole timeline is accounted once per source.
        UUID otherHospitalId = UUID.randomUUID();
        Hospital other = new Hospital(); other.setId(otherHospitalId); other.setName("Hôpital B");
        Prescription rx = new Prescription(); rx.setId(UUID.randomUUID()); rx.setHospital(other);
        rx.setStatus(com.example.hms.enums.PrescriptionStatus.SIGNED);
        rx.setMedicationName("Metformin"); rx.setCreatedAt(LocalDateTime.now().minusDays(3));
        PharmacyFill fill = PharmacyFill.builder().patient(patient).hospital(other)
            .medicationName("Metformin").fillDate(LocalDate.now().minusDays(2)).daysSupply(30).build();
        fill.setId(UUID.randomUUID());
        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId)))
            .thenReturn(Set.of(hospitalId, otherHospitalId));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId, otherHospitalId))).thenReturn(List.of(rx));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId, otherHospitalId))).thenReturn(List.of(fill));
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getTimeline()).hasSize(2)
            .allSatisfy(e -> {
                assertThat(e.getHospitalId()).isEqualTo(otherHospitalId);
                assertThat(e.getHospitalName()).isEqualTo("Hôpital B");
            });
        verify(reachRecorder).recordReach(eq(patientId), eq(hospitalId), any(), isNull(),
            eq(Map.of(otherHospitalId.toString(), 2L)), anyString());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "en,Internal Prescription,Pharmacy Fill,3 days",
        "fr,Prescription interne,Délivrance en pharmacie,3 jours",
        "es,Prescripción interna,Dispensación en farmacia,3 días"
    })
    void timelineGeneratedTextUsesExplicitReaderLocale(String language, String prescriptionSource,
                                                       String fillSource, String duration) {
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setMedicationName("Unmodified medication name");
        rx.setCreatedAt(LocalDateTime.now());
        rx.setDuration("30 days");
        PharmacyFill generated = PharmacyFill.builder().patient(patient).hospital(hospital)
            .medicationName("Other medication").fillDate(LocalDate.now()).daysSupply(3).build();
        PharmacyFill authored = PharmacyFill.builder().patient(patient).hospital(hospital)
            .medicationName("Third medication").fillDate(LocalDate.now()).daysSupply(3)
            .sourceSystem("Internal Prescription").build();
        generated.setId(UUID.randomUUID());
        authored.setId(UUID.randomUUID());
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(rx));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId)))
            .thenReturn(List.of(generated, authored));
        lenient().when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of());
        var previousLocaleContext = org.springframework.context.i18n.LocaleContextHolder.getLocaleContext();
        try {
            // The explicit API locale wins over another request/thread locale.
            org.springframework.context.i18n.LocaleContextHolder.setLocale(Locale.GERMAN);
            var result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.forLanguageTag(language));
            assertThat(result.getTimeline()).extracting(MedicationTimelineEntryDTO::getSource)
                .containsExactly(prescriptionSource, fillSource, "Internal Prescription");
            assertThat(result.getTimeline().get(0).getMedicationName()).isEqualTo("Unmodified medication name");
            assertThat(result.getTimeline().get(0).getDuration()).isEqualTo("30 days");
            assertThat(result.getTimeline().get(1).getDuration()).isEqualTo(duration);
            assertThat(generated.getSourceSystem()).isNull();
            assertThat(authored.getSourceSystem()).isEqualTo("Internal Prescription");
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.setLocaleContext(previousLocaleContext);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "en,interaction,overlapping,Polypharmacy",
        "fr,Interactions,chevauchement,Polymédication",
        "es,Interacciones,superpuesto,Polimedicación"
    })
    void everyGeneratedWarningUsesReaderLocale(String language, String interaction, String overlap, String polypharmacy) {
        List<String> warnings = org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,
            "buildWarnings", 2, 4, true, 6, Locale.forLanguageTag(language));
        assertThat(warnings).hasSize(3);
        assertThat(warnings.get(0)).contains("2", interaction);
        assertThat(warnings.get(1)).contains("4", overlap);
        assertThat(warnings.get(2)).contains("6", polypharmacy);
        assertThat(warnings).noneMatch(w -> w.contains("Missing translation") || w.contains("medication.timeline."));
        List<String> none = org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,
            "buildWarnings", 0, 0, false, 0, Locale.forLanguageTag(language));
        assertThat(none).isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "en,1 day,2 days", "fr,1 jour,2 jours", "es,1 día,2 días"
    })
    void generatedFillDurationUsesLocalizedSingularAndPlural(String language, String singular, String plural) {
        PharmacyFill fill = PharmacyFill.builder().fillDate(LocalDate.of(2026, 11, 15)).daysSupply(1).build();
        MedicationTimelineEntryDTO one = org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,
            "fillToTimelineEntry", fill, Locale.forLanguageTag(language));
        assertThat(one.getDuration()).isEqualTo(singular);
        fill.setDaysSupply(2);
        MedicationTimelineEntryDTO two = org.springframework.test.util.ReflectionTestUtils.invokeMethod(service,
            "fillToTimelineEntry", fill, Locale.forLanguageTag(language));
        assertThat(two.getDuration()).isEqualTo(plural);
    }

    /** QA R117-D-01: the timeline marks two medicines with no code by their names. */
    @Test void getMedicationTimeline_medicinesWithNoCodeInteractByTheirNames() {
        Prescription warfarin = new Prescription();
        warfarin.setId(UUID.randomUUID());
        warfarin.setMedicationName("Warfarine 5 mg");
        warfarin.setCreatedAt(LocalDateTime.now().minusDays(3));
        PharmacyFill ibuprofen = new PharmacyFill();
        ibuprofen.setId(UUID.randomUUID());
        ibuprofen.setMedicationName("Ibuprofène 400 mg");
        ibuprofen.setFillDate(LocalDate.now().minusDays(1));
        when(patientChartAccess.require(patientId, hospitalId)).thenReturn(patient);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, Set.of(hospitalId))).thenReturn(List.of(warfarin));
        when(pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, Set.of(hospitalId))).thenReturn(List.of(ibuprofen));
        when(drugInteractionRepository.findByActiveTrue()).thenReturn(List.of(DrugInteraction.builder()
            .drug1Code("11289").drug1Name("warfarin").drug2Code("5640").drug2Name("ibuprofen")
            .severity(com.example.hms.enums.InteractionSeverity.MAJOR).active(true).build()));

        MedicationTimelineResponseDTO result = service.getMedicationTimeline(patientId, hospitalId, null, null, Locale.ENGLISH);

        assertThat(result.getDetectedInteractions()).hasSize(1);
        assertThat(result.getMedicationsWithInteractions()).isEqualTo(2);
        assertThat(result.getTimeline().get(0).getInteractingWith()).containsExactly("Ibuprofène 400 mg");
    }
}
