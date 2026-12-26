package com.example.hms.service.integration;

import com.example.hms.utility.Hl7FieldBounds;
import com.example.hms.enums.AcuityLevel;
import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.AdmissionType;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.EncounterType;
import com.example.hms.hl7.mllp.AdtVisitSyncProperties;
import com.example.hms.model.Admission;
import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.platform.AdtIntakeProviderConfig;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.repository.platform.AdtIntakeProviderConfigRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.integration.MllpInboundAdtVisitProjectionService.VisitProjectionResult;
import com.example.hms.service.integration.impl.MllpInboundAdtVisitProjectionServiceImpl;
import com.example.hms.utility.Hl7v2MessageBuilder.ParsedAdtMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MllpInboundAdtVisitProjectionServiceImplTest {

    @Mock private AdmissionRepository admissionRepository;
    @Mock private com.example.hms.repository.PatientRepository patientRepository;
    @Mock private EncounterRepository encounterRepository;
    @Mock private AdtIntakeProviderConfigRepository intakeConfigRepository;
    @Mock private PatientHospitalRegistrationRepository registrationRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private com.example.hms.service.BedAssignmentService bedAssignmentService;
    @Mock private org.springframework.beans.factory.ObjectProvider<com.example.hms.service.AdmissionStayEncounterService>
        stayEncounters;

    @Spy private AdtVisitSyncProperties properties = new AdtVisitSyncProperties();

    @InjectMocks private MllpInboundAdtVisitProjectionServiceImpl service;

    private Hospital hospital;
    private Patient patient;

    @BeforeEach
    void setUp() {
        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());

        patient = new Patient();
        patient.setId(UUID.randomUUID());

        // Flag ON unless a specific test flips it off.
        properties.setEnabled(true);

        // QA D852: the configured provider is a physician at the receiving
        // hospital unless a test says otherwise.
        lenient().when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
            any(), eq(hospital.getId()), anySet())).thenReturn(true);
    }

    private ParsedAdtMessage adt(String trigger, String visit) {
        return adt(trigger, visit, "WARD-A", null, null);
    }

    private ParsedAdtMessage adt(
        String trigger,
        String visit,
        String assignedLocation,
        LocalDateTime admit,
        LocalDateTime discharge
    ) {
        return new ParsedAdtMessage(
            trigger, "MRN-1", "AUTH",
            "Doe", "Jane", "",
            LocalDate.of(1985, 1, 1), "F",
            "1 Main St", "Ouagadougou", "", "01000", "BF",
            "I", assignedLocation, visit, admit, discharge);
    }

    @Test
    @DisplayName("SKIPPED when projection flag is off — neither repo is queried")
    void skippedWhenFlagOff() {
        properties.setEnabled(false);

        VisitProjectionResult result = service.projectVisit(
            adt("A01", "V-1"), patient, hospital, "REG", "HOSP1", "MSG-1");

        assertThat(result).isEqualTo(VisitProjectionResult.SKIPPED);
        verify(admissionRepository, never())
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any());
        verify(encounterRepository, never())
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospital_Id(
                any(), any(), any(), any());
    }

    @Test
    @DisplayName("SKIPPED, not truncated, when PV1-19 is wider than external_visit_number")
    void skippedWhenVisitNumberIsOverWidth() {
        VisitProjectionResult result = service.projectVisit(
            adt("A01", "V".repeat(Hl7FieldBounds.VISIT_NUMBER_MAX + 1)),
            patient, hospital, "REG", "HOSP1", "MSG-1");

        assertThat(result).isEqualTo(VisitProjectionResult.SKIPPED_OVER_WIDTH);
        verifyNoInteractions(admissionRepository, encounterRepository, auditEventLogService);
    }

    @Test
    @DisplayName("An over-width PV1-3 does not stop an A03 discharge - only A02 reads PV1-3")
    void anOverWidthLocationDoesNotSkipADischarge() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));

        VisitProjectionResult result = service.projectVisit(
            adt("A03", "V-1", "W".repeat(Hl7FieldBounds.ASSIGNED_LOCATION_MAX + 1), null,
                LocalDateTime.of(2026, 5, 19, 10, 0)),
            patient, hospital, "REG", "HOSP1", "MSG-1");

        assertThat(result).isEqualTo(VisitProjectionResult.ADMISSION_DISCHARGED);
    }

    @Test
    @DisplayName("A02 with an over-width point of care is an unresolvable destination: reconciled, audited without the value")
    void anOverWidthTransferDestinationIsAuditedAsOverWidth() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        Department existing = department(UUID.randomUUID(), hospital);
        row.setDepartment(existing);
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));

        VisitProjectionResult result = service.projectVisit(
            adt("A02", "V-1", "W".repeat(Hl7FieldBounds.ASSIGNED_LOCATION_MAX + 1) + "^ROOM-1", null, null),
            patient, hospital, "REG", "HOSP1", "MSG-1");

        assertThat(result).isEqualTo(VisitProjectionResult.ADMISSION_TRANSFERRED);
        verifyNoInteractions(departmentRepository);
        ArgumentCaptor<Admission> saved = ArgumentCaptor.forClass(Admission.class);
        verify(admissionRepository).save(saved.capture());
        assertThat(saved.getValue().getDepartment()).isSameAs(existing);
        ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
            ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventDescription())
            .contains("destination=(over " + Hl7FieldBounds.ASSIGNED_LOCATION_MAX + " characters)")
            .doesNotContain("WWWW");
    }

    @Test
    @DisplayName("A02: a sender cannot write the over-width marker itself - its destination is always quoted")
    void theOverWidthMarkerCannotBeForged() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));
        String marker = "(over " + Hl7FieldBounds.ASSIGNED_LOCATION_MAX + " characters)";

        service.projectVisit(adt("A02", "V-1", marker + "^ROOM-1", null, null),
            patient, hospital, "REG", "HOSP1", "MSG-1");

        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventDescription())
            .contains("destination=\"" + marker + "\"")
            .doesNotContain("destination=" + marker);
    }

    @Test
    @DisplayName("A02 with no PV1-3 records our absent marker, unquoted")
    void aMissingDestinationIsOurMarker() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));

        service.projectVisit(adt("A02", "V-1", "", null, null), patient, hospital, "REG", "HOSP1", "MSG-1");

        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventDescription()).contains(" destination=(none) ");
    }

    @Test
    @DisplayName("The A03 audit description quotes MSH-10, the visit and the sender pair, escaping line breaks and ANSI")
    void theDischargeAuditQuotesTheSendersText() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));
        String esc = String.valueOf((char) 0x1B);
        String rlo = String.valueOf((char) 0x202E);
        String forged = "M1\nADT^A03 discharge — visit=V-9 msgCtrlId=" + esc + "[2J";

        service.projectVisit(adt("A03", "V\"-1", "WARD-A", null, LocalDateTime.of(2026, 5, 19, 10, 0)),
            patient, hospital, "REG", "HO" + rlo + "SP1", forged);

        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventDescription())
            .startsWith("ADT^A03 discharge — visit=\"V\\\"-1\" sender=\"REG\"/\"HO\\u202eSP1\" hospital=")
            .endsWith(" msgCtrlId=\"M1\\u000aADT^A03 discharge — visit=V-9 msgCtrlId=\\u001b[2J\"")
            .doesNotContain("\n").doesNotContain(esc).doesNotContain(rlo);
    }

    @Test
    @DisplayName("The stored MSH-10 is the ORU key's form: spaces stripped, a control character kept")
    void theStoredControlIdKeepsAControlCharacter() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));
        String bel = String.valueOf((char) 7);

        service.projectVisit(adt("A08", "V-1"), patient, hospital, "REG", "HOSP1", "  M1" + bel + "  ");

        assertThat(row.getExternalMessageControlId()).isEqualTo("M1" + bel);
    }

    @Test
    @DisplayName("A visit number at the column width, padded, is still reconciled - bounded as matched")
    void aVisitNumberAtTheWidthIsReconciledTrimmed() {
        String visit = "V".repeat(Hl7FieldBounds.VISIT_NUMBER_MAX);
        String longLocation = "WARD-A^ROOM-12^BED-3^" + "D".repeat(300);

        service.projectVisit(adt("A08", visit + "   ", longLocation, null, null),
            patient, hospital, "REG", "HOSP1", "MSG-1");

        verify(admissionRepository)
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                eq("REG"), eq("HOSP1"), eq(visit), eq(hospital.getId()));
    }

    @Test
    @DisplayName("SKIPPED when PV1-19 visit number is blank")
    void skippedWhenVisitNumberBlank() {
        VisitProjectionResult result = service.projectVisit(
            adt("A04", ""), patient, hospital, "REG", "HOSP1", "MSG-1");
        assertThat(result).isEqualTo(VisitProjectionResult.SKIPPED);
    }

    @Test
    @DisplayName("ADMISSION_RECONCILED — existing admission matched and stamped")
    void admissionMatched() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                eq("REG"), eq("HOSP1"), eq("V-1"), eq(hospital.getId())))
            .thenReturn(Optional.of(row));

        VisitProjectionResult result = service.projectVisit(
            adt("A08", "V-1"), patient, hospital, "REG", "HOSP1", "MSG-42");

        assertThat(result).isEqualTo(VisitProjectionResult.ADMISSION_RECONCILED);
        ArgumentCaptor<Admission> saved = ArgumentCaptor.forClass(Admission.class);
        verify(admissionRepository).save(saved.capture());
        assertThat(saved.getValue().getExternalMessageControlId()).isEqualTo("MSG-42");
        // Encounter lookup is skipped once admission matches.
        verify(encounterRepository, never())
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospital_Id(
                any(), any(), any(), any());
    }

    @Test
    @DisplayName("ENCOUNTER_RECONCILED — falls through to encounter when no admission match")
    void encounterMatched() {
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.empty());
        Encounter row = new Encounter();
        row.setId(UUID.randomUUID());
        when(encounterRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospital_Id(
                eq("REG"), eq("HOSP1"), eq("V-2"), eq(hospital.getId())))
            .thenReturn(Optional.of(row));

        VisitProjectionResult result = service.projectVisit(
            adt("A04", "V-2"), patient, hospital, "REG", "HOSP1", "MSG-7");

        assertThat(result).isEqualTo(VisitProjectionResult.ENCOUNTER_RECONCILED);
        ArgumentCaptor<Encounter> saved = ArgumentCaptor.forClass(Encounter.class);
        verify(encounterRepository).save(saved.capture());
        assertThat(saved.getValue().getExternalMessageControlId()).isEqualTo("MSG-7");
    }

    @Test
    @DisplayName("NO_MATCH when neither repo finds a row for the visit number")
    void noMatch() {
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.empty());
        when(encounterRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospital_Id(
                any(), any(), any(), any()))
            .thenReturn(Optional.empty());

        VisitProjectionResult result = service.projectVisit(
            adt("A01", "V-X"), patient, hospital, "REG", "HOSP1", "MSG-1");

        assertThat(result).isEqualTo(VisitProjectionResult.NO_MATCH);
        verify(admissionRepository, never()).save(any());
        verify(encounterRepository, never()).save(any());
    }

    @Test
    @DisplayName("Blank sender or hospital fields → reconciliation key uses null sender (still proceeds)")
    void blankSenderProceedsWithNullScope() {
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                eq(null), eq(null), eq("V-3"), eq(hospital.getId())))
            .thenReturn(Optional.empty());
        when(encounterRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospital_Id(
                eq(null), eq(null), eq("V-3"), eq(hospital.getId())))
            .thenReturn(Optional.empty());

        VisitProjectionResult result = service.projectVisit(
            adt("A01", "V-3"), patient, hospital, " ", "", "MSG-3");

        assertThat(result).isEqualTo(VisitProjectionResult.NO_MATCH);
    }

    // ── Row-24 follow-on: auto-create gates + happy path ─────────────────

    @Test
    @DisplayName("Auto-create skipped when cluster-wide auto-create flag is off — no extra queries")
    void autoCreateSkippedWhenSubFlagOff() {
        // properties.enabled is on (master), but autoCreate.enabled is off (default).
        stubNoMatchOnReconciliation();

        VisitProjectionResult result = service.projectVisit(
            adt("A01", "V-AC-1"), patient, hospital, "REG", "HOSP1", "MSG-AC-1");

        assertThat(result).isEqualTo(VisitProjectionResult.NO_MATCH);
        verifyNoInteractions(intakeConfigRepository);
        verifyNoInteractions(registrationRepository);
        verify(admissionRepository, never()).save(any());
    }

    @Test
    @DisplayName("Auto-create on A04 hits the Encounter branch and only NO_MATCHes when config is absent")
    void a04ReachesEncounterBranchAndShortCircuitsWithoutConfig() {
        // A04 no longer terminates at the trigger check — it falls
        // through to tryAutoCreateEncounter. Without a config row, the
        // Encounter branch still NO_MATCHes (just via the config-absent
        // gate instead of the trigger-mismatch gate).
        properties.getAutoCreate().setEnabled(true);
        stubNoMatchOnReconciliation();
        // Explicit stub rather than relying on Mockito's default Optional
        // handling. Mockito 2.x+ returns Optional.empty() for Optional
        // return types via RETURNS_DEFAULTS, but a future Mockito
        // strictness change or a Spy-default switch could break that
        // assumption silently — be explicit. Caught on PR A04 round 1
        // Copilot review (High).
        when(intakeConfigRepository.findByHospital_IdAndEnabledTrue(hospital.getId()))
            .thenReturn(Optional.empty());

        VisitProjectionResult result = service.projectVisit(
            adt("A04", "V-AC-2"), patient, hospital, "REG", "HOSP1", "MSG-AC-2");

        assertThat(result).isEqualTo(VisitProjectionResult.NO_MATCH);
        verify(intakeConfigRepository).findByHospital_IdAndEnabledTrue(hospital.getId());
        verify(admissionRepository, never()).save(any());
        verify(encounterRepository, never()).save(any());
    }

    @Test
    @DisplayName("Auto-create skipped when per-hospital intake config row is absent")
    void autoCreateSkippedWhenIntakeConfigMissing() {
        properties.getAutoCreate().setEnabled(true);
        stubNoMatchOnReconciliation();
        when(intakeConfigRepository.findByHospital_IdAndEnabledTrue(hospital.getId()))
            .thenReturn(Optional.empty());

        VisitProjectionResult result = service.projectVisit(
            adt("A01", "V-AC-3"), patient, hospital, "REG", "HOSP1", "MSG-AC-3");

        assertThat(result).isEqualTo(VisitProjectionResult.NO_MATCH);
        verifyNoInteractions(registrationRepository);
        verify(admissionRepository, never()).save(any());
    }

    @Test
    @DisplayName("Auto-create rejected when patient is not actively registered at receiving hospital (cross-tenant gate)")
    void autoCreateRejectedOnCrossTenantGate() {
        properties.getAutoCreate().setEnabled(true);
        stubNoMatchOnReconciliation();
        when(intakeConfigRepository.findByHospital_IdAndEnabledTrue(hospital.getId()))
            .thenReturn(Optional.of(intakeConfig()));
        when(registrationRepository.isPatientRegisteredInHospitalFixed(
            patient.getId(), hospital.getId())).thenReturn(false);

        VisitProjectionResult result = service.projectVisit(
            adt("A01", "V-AC-4"), patient, hospital, "REG", "HOSP1", "MSG-AC-4");

        assertThat(result).isEqualTo(VisitProjectionResult.NO_MATCH);
        verify(admissionRepository, never()).save(any());
        verifyNoInteractions(auditEventLogService);
    }

    @Test
    @DisplayName("Auto-create writes Admission + stamps reconciliation key + emits audit on the A01 happy path")
    void autoCreateHappyPath() {
        properties.getAutoCreate().setEnabled(true);
        stubNoMatchOnReconciliation();

        AdtIntakeProviderConfig config = intakeConfig();
        Staff provider = staff(config.getAdmittingProviderId());
        Department department = department(config.getDepartmentId());

        when(intakeConfigRepository.findByHospital_IdAndEnabledTrue(hospital.getId()))
            .thenReturn(Optional.of(config));
        when(registrationRepository.isPatientRegisteredInHospitalFixed(
            patient.getId(), hospital.getId())).thenReturn(true);
        when(staffRepository.findById(config.getAdmittingProviderId()))
            .thenReturn(Optional.of(provider));
        when(departmentRepository.findById(config.getDepartmentId()))
            .thenReturn(Optional.of(department));
        when(admissionRepository.save(any(Admission.class)))
            .thenAnswer(invocation -> {
                Admission a = invocation.getArgument(0);
                a.setId(UUID.randomUUID());
                return a;
            });

        VisitProjectionResult result = service.projectVisit(
            adt("A01", "V-AC-5"), patient, hospital, "REG", "HOSP1", "MSG-AC-5");

        assertThat(result).isEqualTo(VisitProjectionResult.ADMISSION_AUTOCREATED);
        ArgumentCaptor<Admission> saved = ArgumentCaptor.forClass(Admission.class);
        verify(admissionRepository).save(saved.capture());
        Admission row = saved.getValue();
        assertThat(row.getPatient()).isEqualTo(patient);
        assertThat(row.getAdmittingProvider()).isEqualTo(provider);
        assertThat(row.getDepartment()).isEqualTo(department);
        assertThat(row.getAdmissionType()).isEqualTo(config.getDefaultAdmissionType());
        assertThat(row.getAcuityLevel()).isEqualTo(config.getDefaultAcuityLevel());
        assertThat(row.getChiefComplaint()).isEqualTo(config.getDefaultChiefComplaint());
        // ADT^A01 is an admit notification; auto-created Admissions must
        // land ACTIVE, not PENDING (pre-registration placeholder). Caught
        // on PR #358 Copilot review (Medium).
        assertThat(row.getStatus()).isEqualTo(AdmissionStatus.ACTIVE);
        // Hospital is stamped from the receivingHospital reference, not
        // dereferenced via provider.getHospital() — defence-in-depth
        // against a wrong-tenant provider UUID in the intake config. Caught
        // on PR #358 Copilot review (High).
        assertThat(row.getHospital()).isSameAs(hospital);
        // Reconciliation key — required so the next A08 routes back here.
        assertThat(row.getExternalVisitNumber()).isEqualTo("V-AC-5");
        assertThat(row.getExternalSendingApplication()).isEqualTo("REG");
        assertThat(row.getExternalSendingFacility()).isEqualTo("HOSP1");
        assertThat(row.getExternalMessageControlId()).isEqualTo("MSG-AC-5");

        ArgumentCaptor<AuditEventRequestDTO> auditCaptor =
            ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(auditCaptor.capture());
        AuditEventRequestDTO audit = auditCaptor.getValue();
        assertThat(audit.getEventType()).isEqualTo(AuditEventType.ADMISSION_AUTOCREATED);
        assertThat(audit.getEntityType()).isEqualTo("ADMISSION");
        assertThat(audit.getResourceId()).isEqualTo(row.getId().toString());
    }

    @Test
    @DisplayName("QA R117 RT-F-02: an A01 whose admit time is in the future opens no stay and is reported as refused for its time")
    void autoCreateRefusedWhenTheAdmitTimeIsInTheFuture() {
        properties.getAutoCreate().setEnabled(true);

        VisitProjectionResult result = service.projectVisit(
            adt("A01", "V-RTF02", "WARD-A", LocalDateTime.now().plusDays(1), null),
            patient, hospital, "REG", "HOSP1", "MSG-RTF02");

        // Refused on its time before any visit is looked up: nothing is read, nothing written.
        assertThat(result).isEqualTo(VisitProjectionResult.SKIPPED_INVALID_TIME);
        verifyNoInteractions(admissionRepository, intakeConfigRepository);
        verifyNoInteractions(auditEventLogService);
    }

    @Test
    @DisplayName("QA R117 RT-F-02: an A03 dated before the stay's admission closes nothing and is reported as refused for its time")
    void a03BeforeTheAdmissionTimeLeavesTheStayOpen() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        row.setAdmissionDateTime(LocalDateTime.of(2026, 5, 17, 14, 30));
        // The trace of the last update that was applied to the stay.
        row.setExternalMessageControlId("MSG-ACCEPTED");
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));

        VisitProjectionResult result = service.projectVisit(
            adt("A03", "V-RTF02B", "WARD-A", null, LocalDateTime.of(2026, 5, 16, 9, 0)),
            patient, hospital, "REG", "HOSP1", "MSG-RTF02B");

        assertThat(result).isEqualTo(VisitProjectionResult.SKIPPED_INVALID_TIME);
        assertThat(row.getStatus()).isEqualTo(AdmissionStatus.ACTIVE);
        assertThat(row.getActualDischargeDateTime()).isNull();
        // Review of #1802: the row is a managed entity; a refused message leaves no trace on it and is not saved.
        assertThat(row.getExternalMessageControlId()).isEqualTo("MSG-ACCEPTED");
        verify(admissionRepository, never()).save(any());
        verifyNoInteractions(bedAssignmentService, auditEventLogService);

        // The same stay, a discharge time after its admission: closed at the time the sender gave.
        VisitProjectionResult closed = service.projectVisit(
            adt("A03", "V-RTF02B", "WARD-A", null, LocalDateTime.of(2026, 5, 18, 9, 0)),
            patient, hospital, "REG", "HOSP1", "MSG-RTF02C");
        assertThat(closed).isEqualTo(VisitProjectionResult.ADMISSION_DISCHARGED);
        assertThat(row.getExternalMessageControlId()).isEqualTo("MSG-RTF02C");
        assertThat(row.getActualDischargeDateTime()).isEqualTo(LocalDateTime.of(2026, 5, 18, 9, 0));
    }

    @Test
    @DisplayName("Review of #1802: an A03 stating a discharge five minutes before the admission is refused, never moved to the admission time")
    void a03FiveMinutesBeforeTheAdmissionIsRefusedNotClamped() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        row.setAdmissionDateTime(LocalDateTime.of(2026, 5, 17, 14, 30));
        row.setExternalMessageControlId("MSG-ACCEPTED");
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));

        VisitProjectionResult result = service.projectVisit(
            adt("A03", "V-CLAMP", "WARD-A", null, LocalDateTime.of(2026, 5, 17, 14, 25)),
            patient, hospital, "REG", "HOSP1", "MSG-CLAMP");

        assertThat(result).isEqualTo(VisitProjectionResult.SKIPPED_INVALID_TIME);
        assertThat(row.getStatus()).isEqualTo(AdmissionStatus.ACTIVE);
        assertThat(row.getActualDischargeDateTime()).isNull();
        assertThat(row.getExternalMessageControlId()).isEqualTo("MSG-ACCEPTED");
        verify(admissionRepository, never()).save(any());
        verifyNoInteractions(bedAssignmentService, auditEventLogService);
    }

    @Test
    @DisplayName("Review of #1802: an A03 with no discharge time ends a stay admitted from a clock a few minutes ahead at its admission time")
    void a03WithoutATimeKeepsTheClockTolerance() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        LocalDateTime admittedAt = LocalDateTime.now().plusMinutes(5);
        row.setAdmissionDateTime(admittedAt);
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));

        VisitProjectionResult result = service.projectVisit(
            adt("A03", "V-NOW", "WARD-A", null, null), patient, hospital, "REG", "HOSP1", "MSG-NOW");

        assertThat(result).isEqualTo(VisitProjectionResult.ADMISSION_DISCHARGED);
        assertThat(row.getActualDischargeDateTime()).isEqualTo(admittedAt);
    }

    @Test
    @DisplayName("Review of #1802: a future-dated A01 whose visit is already known is refused before it is reconciled")
    void aFutureA01ForAKnownVisitIsRefusedBeforeReconciliation() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        row.setExternalMessageControlId("MSG-ACCEPTED");
        lenient().when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));

        VisitProjectionResult result = service.projectVisit(
            adt("A01", "V-KNOWN", "WARD-A", LocalDateTime.now().plusDays(1), null),
            patient, hospital, "REG", "HOSP1", "MSG-FUTURE");

        assertThat(result).isEqualTo(VisitProjectionResult.SKIPPED_INVALID_TIME);
        assertThat(row.getExternalMessageControlId()).isEqualTo("MSG-ACCEPTED");
        verify(admissionRepository, never()).save(any());
        verifyNoInteractions(encounterRepository, auditEventLogService);

        // The same visit, an admit time that is not in the future: reconciled, and its control id kept.
        VisitProjectionResult known = service.projectVisit(
            adt("A01", "V-KNOWN", "WARD-A", LocalDateTime.now().minusHours(1), null),
            patient, hospital, "REG", "HOSP1", "MSG-PAST");
        assertThat(known).isEqualTo(VisitProjectionResult.ADMISSION_RECONCILED);
        assertThat(row.getExternalMessageControlId()).isEqualTo("MSG-PAST");
    }

    @Test
    @DisplayName("QA D304: an A01 for a patient already in an open stay does not open a second one")
    void autoCreateSkippedWhenPatientAlreadyAdmitted() {
        properties.getAutoCreate().setEnabled(true);
        stubNoMatchOnReconciliation();
        AdtIntakeProviderConfig config = intakeConfig();
        when(intakeConfigRepository.findByHospital_IdAndEnabledTrue(hospital.getId()))
            .thenReturn(Optional.of(config));
        when(registrationRepository.isPatientRegisteredInHospitalFixed(
            patient.getId(), hospital.getId())).thenReturn(true);
        when(staffRepository.findById(config.getAdmittingProviderId()))
            .thenReturn(Optional.of(staff(config.getAdmittingProviderId())));
        when(departmentRepository.findById(config.getDepartmentId()))
            .thenReturn(Optional.of(department(config.getDepartmentId())));
        when(admissionRepository.findOpenStayRowsOfPatient(patient.getId())).thenReturn(java.util.List.of(
            new com.example.hms.payload.dto.OpenStayRow(UUID.randomUUID(), patient.getId(), hospital.getId(),
                java.time.LocalDateTime.now().minusDays(1), false)));

        VisitProjectionResult result = service.projectVisit(
            adt("A01", "V-AC-9"), patient, hospital, "REG", "HOSP1", "MSG-AC-9");

        assertThat(result).isNotEqualTo(VisitProjectionResult.ADMISSION_AUTOCREATED);
        verify(admissionRepository, never()).save(any());
        verifyNoInteractions(auditEventLogService);
        // QA R117-I-01: the check runs under the patient row lock on this path too.
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(patientRepository, admissionRepository);
        order.verify(patientRepository).lockByIdUnscoped(patient.getId());
        order.verify(admissionRepository).findOpenStayRowsOfPatient(patient.getId());
    }

    @Test
    @DisplayName("Auto-create rejected when configured provider belongs to a different hospital (PR #358 Copilot High)")
    void autoCreateRejectedOnWrongTenantProvider() {
        properties.getAutoCreate().setEnabled(true);
        stubNoMatchOnReconciliation();

        AdtIntakeProviderConfig config = intakeConfig();
        when(intakeConfigRepository.findByHospital_IdAndEnabledTrue(hospital.getId()))
            .thenReturn(Optional.of(config));
        when(registrationRepository.isPatientRegisteredInHospitalFixed(
            patient.getId(), hospital.getId())).thenReturn(true);
        // The intake-config table stores raw UUIDs (no FK to hospital.staff),
        // so a misconfigured row can point at a Staff member from another
        // tenant. The service must catch this BEFORE saving the Admission.
        when(staffRepository.findById(config.getAdmittingProviderId()))
            .thenReturn(Optional.of(staffAtOtherHospital(config.getAdmittingProviderId())));

        VisitProjectionResult result = service.projectVisit(
            adt("A01", "V-AC-XT-P"), patient, hospital, "REG", "HOSP1", "MSG-AC-XT-P");

        assertThat(result).isEqualTo(VisitProjectionResult.NO_MATCH);
        verify(admissionRepository, never()).save(any());
        verifyNoInteractions(auditEventLogService);
    }

    @Test
    @DisplayName("QA D852: a config naming a non-physician (saved before the rule) admits nobody")
    void autoCreateRejectedWhenProviderIsNotAPhysician() {
        properties.getAutoCreate().setEnabled(true);
        stubNoMatchOnReconciliation();

        AdtIntakeProviderConfig config = intakeConfig();
        Staff hospitalAdmin = staff(config.getAdmittingProviderId());
        when(intakeConfigRepository.findByHospital_IdAndEnabledTrue(hospital.getId()))
            .thenReturn(Optional.of(config));
        when(registrationRepository.isPatientRegisteredInHospitalFixed(
            patient.getId(), hospital.getId())).thenReturn(true);
        when(staffRepository.findById(config.getAdmittingProviderId()))
            .thenReturn(Optional.of(hospitalAdmin));
        when(assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
            hospitalAdmin.getUser().getId(), hospital.getId(),
            com.example.hms.service.platform.AdtIntakeProviderConfigService.ADMITTING_ROLE_CODES))
            .thenReturn(false);

        VisitProjectionResult result = service.projectVisit(
            adt("A01", "V-AC-NP"), patient, hospital, "REG", "HOSP1", "MSG-AC-NP");

        assertThat(result).isEqualTo(VisitProjectionResult.NO_MATCH);
        verify(admissionRepository, never()).save(any());
        verifyNoInteractions(auditEventLogService);
    }

    // ── Row-24 A04 follow-on: Encounter auto-create ─────────────────────

    @Test
    @DisplayName("A04 auto-create writes Encounter + emits audit when config has default_assignment_id and all hospital invariants hold")
    void a04HappyPath() {
        properties.getAutoCreate().setEnabled(true);
        stubNoMatchOnReconciliation();

        AdtIntakeProviderConfig config = intakeConfig();
        config.setDefaultAssignmentId(UUID.randomUUID());
        Staff provider = staff(config.getAdmittingProviderId());
        Department department = department(config.getDepartmentId());
        UserRoleHospitalAssignment assignment =
            assignment(config.getDefaultAssignmentId(), hospital, provider.getUser(), "ROLE_DOCTOR");

        when(intakeConfigRepository.findByHospital_IdAndEnabledTrue(hospital.getId()))
            .thenReturn(Optional.of(config));
        when(registrationRepository.isPatientRegisteredInHospitalFixed(
            patient.getId(), hospital.getId())).thenReturn(true);
        when(staffRepository.findById(config.getAdmittingProviderId()))
            .thenReturn(Optional.of(provider));
        when(departmentRepository.findById(config.getDepartmentId()))
            .thenReturn(Optional.of(department));
        when(assignmentRepository.findById(config.getDefaultAssignmentId()))
            .thenReturn(Optional.of(assignment));
        when(encounterRepository.save(any(Encounter.class)))
            .thenAnswer(invocation -> {
                Encounter e = invocation.getArgument(0);
                e.setId(UUID.randomUUID());
                return e;
            });

        VisitProjectionResult result = service.projectVisit(
            adt("A04", "V-A04-OK"), patient, hospital, "REG", "HOSP1", "MSG-A04-OK");

        assertThat(result).isEqualTo(VisitProjectionResult.ENCOUNTER_AUTOCREATED);
        ArgumentCaptor<Encounter> saved = ArgumentCaptor.forClass(Encounter.class);
        verify(encounterRepository).save(saved.capture());
        Encounter row = saved.getValue();
        assertThat(row.getPatient()).isEqualTo(patient);
        assertThat(row.getStaff()).isEqualTo(provider);
        assertThat(row.getAssignment()).isEqualTo(assignment);
        assertThat(row.getDepartment()).isEqualTo(department);
        assertThat(row.getEncounterType()).isEqualTo(config.getDefaultEncounterType());
        // Hospital stamped from receivingHospital, not from staff or assignment.
        assertThat(row.getHospital()).isSameAs(hospital);
        // Reconciliation key — same shape as the Admission path.
        assertThat(row.getExternalVisitNumber()).isEqualTo("V-A04-OK");
        assertThat(row.getExternalSendingApplication()).isEqualTo("REG");
        assertThat(row.getExternalSendingFacility()).isEqualTo("HOSP1");
        assertThat(row.getExternalMessageControlId()).isEqualTo("MSG-A04-OK");

        ArgumentCaptor<AuditEventRequestDTO> auditCaptor =
            ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(auditCaptor.capture());
        AuditEventRequestDTO audit = auditCaptor.getValue();
        assertThat(audit.getEventType()).isEqualTo(AuditEventType.ENCOUNTER_AUTOCREATED);
        assertThat(audit.getEntityType()).isEqualTo("ENCOUNTER");
        assertThat(audit.getResourceId()).isEqualTo(row.getId().toString());

        // Admission path was reached (A01 trigger check failed for A04)
        // but never wrote a row.
        verify(admissionRepository, never()).save(any());
    }

    @Test
    @DisplayName("A04 auto-create skipped when intake config has no default_assignment_id (Encounter requires non-null assignment)")
    void a04SkippedWhenAssignmentIdMissing() {
        properties.getAutoCreate().setEnabled(true);
        stubNoMatchOnReconciliation();

        AdtIntakeProviderConfig config = intakeConfig();
        // defaultAssignmentId left null — config is otherwise A01-ready.
        Staff provider = staff(config.getAdmittingProviderId());
        Department department = department(config.getDepartmentId());
        when(intakeConfigRepository.findByHospital_IdAndEnabledTrue(hospital.getId()))
            .thenReturn(Optional.of(config));
        when(registrationRepository.isPatientRegisteredInHospitalFixed(
            patient.getId(), hospital.getId())).thenReturn(true);
        when(staffRepository.findById(config.getAdmittingProviderId()))
            .thenReturn(Optional.of(provider));
        when(departmentRepository.findById(config.getDepartmentId()))
            .thenReturn(Optional.of(department));

        VisitProjectionResult result = service.projectVisit(
            adt("A04", "V-A04-NOASS"), patient, hospital, "REG", "HOSP1", "MSG-A04-NOASS");

        assertThat(result).isEqualTo(VisitProjectionResult.NO_MATCH);
        // Shared resolveAutoCreateContext runs first (config/registration/
        // staff/dept), THEN the A04-specific default_assignment_id gate
        // fires. Earlier revision short-circuited at the assignment-id
        // gate before the shared resolve; that ordering was lost when
        // the duplicate code path was extracted to satisfy SonarQube's
        // 3% duplication cap on new code. The load-bearing assertions —
        // assignment lookup not performed, no Encounter saved, no audit —
        // still hold.
        // (The physician check of QA D852 reads assignments by role; the A04
        // default-assignment lookup is what must not run.)
        verify(assignmentRepository, never()).findById(any());
        verify(encounterRepository, never()).save(any());
        verifyNoInteractions(auditEventLogService);
    }

    @Test
    @DisplayName("QA D852/D872: an A04 is not recorded as Dr B under Dr A's, a receptionist's or an inactive assignment")
    void a04RejectedWhenAssignmentIsNotTheProvidersPhysicianRole() {
        properties.getAutoCreate().setEnabled(true);
        stubNoMatchOnReconciliation();

        AdtIntakeProviderConfig config = intakeConfig();
        config.setDefaultAssignmentId(UUID.randomUUID());
        Staff provider = staff(config.getAdmittingProviderId());
        Department department = department(config.getDepartmentId());
        User drA = new User();
        drA.setId(UUID.randomUUID());
        UserRoleHospitalAssignment inactiveOwn =
            assignment(config.getDefaultAssignmentId(), hospital, provider.getUser(), "ROLE_DOCTOR");
        inactiveOwn.setActive(false);

        when(intakeConfigRepository.findByHospital_IdAndEnabledTrue(hospital.getId()))
            .thenReturn(Optional.of(config));
        when(registrationRepository.isPatientRegisteredInHospitalFixed(
            patient.getId(), hospital.getId())).thenReturn(true);
        when(staffRepository.findById(config.getAdmittingProviderId()))
            .thenReturn(Optional.of(provider));
        when(departmentRepository.findById(config.getDepartmentId()))
            .thenReturn(Optional.of(department));
        when(assignmentRepository.findById(config.getDefaultAssignmentId())).thenReturn(
            Optional.of(assignment(config.getDefaultAssignmentId(), hospital, drA, "ROLE_DOCTOR")),
            Optional.of(assignment(config.getDefaultAssignmentId(), hospital, provider.getUser(), "ROLE_RECEPTIONIST")),
            Optional.of(inactiveOwn));

        for (int i = 0; i < 3; i++) {
            VisitProjectionResult result = service.projectVisit(
                adt("A04", "V-A04-PAIR-" + i), patient, hospital, "REG", "HOSP1", "MSG-A04-PAIR-" + i);
            assertThat(result).isEqualTo(VisitProjectionResult.NO_MATCH);
        }
        verify(assignmentRepository, times(3)).findById(config.getDefaultAssignmentId());
        verify(encounterRepository, never()).save(any());
        verifyNoInteractions(auditEventLogService);
    }

    @Test
    @DisplayName("A04 auto-create rejected when assignment belongs to a different hospital (defence in depth on Encounter#validate)")
    void a04RejectedOnWrongTenantAssignment() {
        properties.getAutoCreate().setEnabled(true);
        stubNoMatchOnReconciliation();

        AdtIntakeProviderConfig config = intakeConfig();
        config.setDefaultAssignmentId(UUID.randomUUID());
        Staff provider = staff(config.getAdmittingProviderId());
        Department department = department(config.getDepartmentId());
        Hospital otherHospital = new Hospital();
        otherHospital.setId(UUID.randomUUID());
        UserRoleHospitalAssignment crossTenantAssignment =
            assignment(config.getDefaultAssignmentId(), otherHospital);

        when(intakeConfigRepository.findByHospital_IdAndEnabledTrue(hospital.getId()))
            .thenReturn(Optional.of(config));
        when(registrationRepository.isPatientRegisteredInHospitalFixed(
            patient.getId(), hospital.getId())).thenReturn(true);
        when(staffRepository.findById(config.getAdmittingProviderId()))
            .thenReturn(Optional.of(provider));
        when(departmentRepository.findById(config.getDepartmentId()))
            .thenReturn(Optional.of(department));
        when(assignmentRepository.findById(config.getDefaultAssignmentId()))
            .thenReturn(Optional.of(crossTenantAssignment));

        VisitProjectionResult result = service.projectVisit(
            adt("A04", "V-A04-XT"), patient, hospital, "REG", "HOSP1", "MSG-A04-XT");

        assertThat(result).isEqualTo(VisitProjectionResult.NO_MATCH);
        verify(encounterRepository, never()).save(any());
        verifyNoInteractions(auditEventLogService);
    }

    @Test
    @DisplayName("Auto-create rejected when configured department belongs to a different hospital (PR #358 Copilot High)")
    void autoCreateRejectedOnWrongTenantDepartment() {
        properties.getAutoCreate().setEnabled(true);
        stubNoMatchOnReconciliation();

        AdtIntakeProviderConfig config = intakeConfig();
        Staff provider = staff(config.getAdmittingProviderId());
        // Department UUID points at a department belonging to a different
        // tenant — same class of bug as the provider one above.
        Hospital otherHospital = new Hospital();
        otherHospital.setId(UUID.randomUUID());
        Department crossTenantDept = department(config.getDepartmentId(), otherHospital);

        when(intakeConfigRepository.findByHospital_IdAndEnabledTrue(hospital.getId()))
            .thenReturn(Optional.of(config));
        when(registrationRepository.isPatientRegisteredInHospitalFixed(
            patient.getId(), hospital.getId())).thenReturn(true);
        when(staffRepository.findById(config.getAdmittingProviderId()))
            .thenReturn(Optional.of(provider));
        when(departmentRepository.findById(config.getDepartmentId()))
            .thenReturn(Optional.of(crossTenantDept));

        VisitProjectionResult result = service.projectVisit(
            adt("A01", "V-AC-XT-D"), patient, hospital, "REG", "HOSP1", "MSG-AC-XT-D");

        assertThat(result).isEqualTo(VisitProjectionResult.NO_MATCH);
        verify(admissionRepository, never()).save(any());
        verifyNoInteractions(auditEventLogService);
    }

    // ── A02 / A03 lifecycle triggers (discharge + transfer) ─────────────

    @Test
    @DisplayName("A03 discharge transitions matched Admission to DISCHARGED and stamps actualDischargeDateTime from PV1-45")
    void a03DischargesMatchedAdmission() {
        LocalDateTime dischargeAt = LocalDateTime.of(2026, 5, 17, 14, 30);
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                "REG", "HOSP1", "V-A03", hospital.getId()))
            .thenReturn(Optional.of(row));

        VisitProjectionResult result = service.projectVisit(
            adt("A03", "V-A03", "WARD-A", null, dischargeAt),
            patient, hospital, "REG", "HOSP1", "MSG-A03");

        assertThat(result).isEqualTo(VisitProjectionResult.ADMISSION_DISCHARGED);
        ArgumentCaptor<Admission> saved = ArgumentCaptor.forClass(Admission.class);
        verify(admissionRepository).save(saved.capture());
        Admission updated = saved.getValue();
        assertThat(updated.getStatus()).isEqualTo(AdmissionStatus.DISCHARGED);
        assertThat(updated.getActualDischargeDateTime()).isEqualTo(dischargeAt);
        assertThat(updated.getExternalMessageControlId()).isEqualTo("MSG-A03");

        ArgumentCaptor<AuditEventRequestDTO> audit =
            ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType()).isEqualTo(AuditEventType.ADMISSION_DISCHARGED);
        assertThat(audit.getValue().getEntityType()).isEqualTo("ADMISSION");
    }

    @Test
    @DisplayName("QA D515: an A03 discharge frees the bed and cancels the stay's pending transfer")
    void d515_anA03DischargeCancelsThePendingTransfer() {
        com.example.hms.repository.TransferOrderRepository transfers =
            mock(com.example.hms.repository.TransferOrderRepository.class);
        com.example.hms.service.BedAssignmentService realBeds = new com.example.hms.service.BedAssignmentService(
            mock(com.example.hms.repository.BedRepository.class), admissionRepository, transfers,
            mock(com.example.hms.repository.AdmissionBedStayRepository.class));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "bedAssignmentService", realBeds);
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        com.example.hms.model.TransferOrder pending = new com.example.hms.model.TransferOrder();
        pending.setStatus(com.example.hms.enums.TransferOrderStatus.REQUESTED);
        when(transfers.findPendingForAdmission(row.getId())).thenReturn(Optional.of(pending));
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));

        service.projectVisit(adt("A03", "V-D515", "WARD-A", null, LocalDateTime.of(2026, 5, 17, 14, 30)),
            patient, hospital, "REG", "HOSP1", "MSG-D515");

        assertThat(pending.getStatus()).isEqualTo(com.example.hms.enums.TransferOrderStatus.CANCELLED);
        verify(transfers).save(pending);
    }

    @Test
    @DisplayName("QA D515: a re-sent A03 for a stay already discharged releases nothing again")
    void d515_aResentA03ReleasesNothing() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.DISCHARGED);
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));

        service.projectVisit(adt("A03", "V-D515B", "WARD-A", null, null),
            patient, hospital, "REG", "HOSP1", "MSG-D515B");

        verifyNoInteractions(bedAssignmentService);
    }

    @Test
    @DisplayName("Review of #1753: an A03 arriving during an on-screen discharge reads the stay after it committed, and writes no second discharge row")
    void a03TakesTheDischargeLockBeforeReadingTheStay() {
        UUID stayId = UUID.randomUUID();
        Admission stillOpen = new Admission();
        stillOpen.setId(stayId);
        stillOpen.setStatus(AdmissionStatus.ACTIVE);
        Admission closedOnScreen = new Admission();
        closedOnScreen.setId(stayId);
        closedOnScreen.setStatus(AdmissionStatus.DISCHARGED);
        // The on-screen discharge holds the stay's lock and commits when it lets go: a read made
        // before the lock is granted sees the stay open, a read made after it sees it closed.
        java.util.concurrent.atomic.AtomicBoolean lockGranted = new java.util.concurrent.atomic.AtomicBoolean();
        when(admissionRepository.findIdsByExternalVisit("REG", "HOSP1", "V-RACE", hospital.getId()))
            .thenReturn(java.util.List.of(stayId));
        when(admissionRepository.lockStatusById(stayId)).thenAnswer(call -> {
            lockGranted.set(true);
            return Optional.of("DISCHARGED");
        });
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                "REG", "HOSP1", "V-RACE", hospital.getId()))
            .thenAnswer(call -> Optional.of(lockGranted.get() ? closedOnScreen : stillOpen));

        VisitProjectionResult result = service.projectVisit(
            adt("A03", "V-RACE", "WARD-A", null, LocalDateTime.of(2026, 5, 17, 14, 30)),
            patient, hospital, "REG", "HOSP1", "MSG-RACE");

        assertThat(result).isEqualTo(VisitProjectionResult.ADMISSION_DISCHARGED);
        org.mockito.InOrder order = inOrder(admissionRepository);
        order.verify(admissionRepository).lockStatusById(stayId);
        order.verify(admissionRepository)
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                "REG", "HOSP1", "V-RACE", hospital.getId());
        // The stay was closed on screen, with its own discharge row: none here, and no bed released twice.
        verify(auditEventLogService, never()).logEvent(any());
        verifyNoInteractions(bedAssignmentService);
        verify(admissionRepository, never()).save(stillOpen);
    }

    @Test
    @DisplayName("A03 discharge falls back to now() when PV1-45 is absent and still emits the audit")
    void a03FallsBackToNowWhenDischargeTimestampMissing() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));

        VisitProjectionResult result = service.projectVisit(
            adt("A03", "V-A03B", "WARD-A", null, null),
            patient, hospital, "REG", "HOSP1", "MSG-A03B");

        assertThat(result).isEqualTo(VisitProjectionResult.ADMISSION_DISCHARGED);
        ArgumentCaptor<Admission> saved = ArgumentCaptor.forClass(Admission.class);
        verify(admissionRepository).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(AdmissionStatus.DISCHARGED);
        assertThat(saved.getValue().getActualDischargeDateTime()).isNotNull();
        verify(auditEventLogService).logEvent(any());
    }

    @Test
    @DisplayName("A03 idempotent re-send skips the audit when admission is already DISCHARGED")
    void a03IdempotentReSendSkipsAudit() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.DISCHARGED);
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));

        VisitProjectionResult result = service.projectVisit(
            adt("A03", "V-A03C", "WARD-A", null, LocalDateTime.of(2026, 5, 18, 8, 0)),
            patient, hospital, "REG", "HOSP1", "MSG-A03C");

        assertThat(result).isEqualTo(VisitProjectionResult.ADMISSION_DISCHARGED);
        // Discharge timestamp still updated — idempotent re-stamp is fine.
        ArgumentCaptor<Admission> saved = ArgumentCaptor.forClass(Admission.class);
        verify(admissionRepository).save(saved.capture());
        assertThat(saved.getValue().getActualDischargeDateTime()).isNotNull();
        // But the audit DOES NOT re-fire — the transition already happened
        // on the first message and re-emitting would double-count the event.
        verifyNoInteractions(auditEventLogService);
    }

    @Test
    @DisplayName("A03 with no matched admission returns NO_MATCH (auto-create stays off for lifecycle triggers)")
    void a03WithoutMatchReturnsNoMatch() {
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.empty());
        when(encounterRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospital_Id(
                any(), any(), any(), any()))
            .thenReturn(Optional.empty());

        VisitProjectionResult result = service.projectVisit(
            adt("A03", "V-A03D", "WARD-A", null, LocalDateTime.now()),
            patient, hospital, "REG", "HOSP1", "MSG-A03D");

        assertThat(result).isEqualTo(VisitProjectionResult.NO_MATCH);
        verify(admissionRepository, never()).save(any());
        verifyNoInteractions(auditEventLogService);
    }

    @Test
    @DisplayName("A02 transfer resolves PV1-3 to Department (by code), updates Admission, emits audit")
    void a02TransferResolvesDepartmentByCode() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        Department destination = department(UUID.randomUUID(), hospital);

        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));
        when(departmentRepository
            .findByHospitalIdAndCodeIgnoreCase(hospital.getId(), "WARD-B"))
            .thenReturn(Optional.of(destination));

        VisitProjectionResult result = service.projectVisit(
            adt("A02", "V-A02", "WARD-B^ROOM-3^BED-1", null, null),
            patient, hospital, "REG", "HOSP1", "MSG-A02");

        assertThat(result).isEqualTo(VisitProjectionResult.ADMISSION_TRANSFERRED);
        ArgumentCaptor<Admission> saved = ArgumentCaptor.forClass(Admission.class);
        verify(admissionRepository).save(saved.capture());
        Admission updated = saved.getValue();
        assertThat(updated.getDepartment()).isSameAs(destination);
        // Status NOT changed — transfer is a department move, not a
        // lifecycle transition.
        assertThat(updated.getStatus()).isEqualTo(AdmissionStatus.ACTIVE);
        assertThat(updated.getExternalMessageControlId()).isEqualTo("MSG-A02");

        ArgumentCaptor<AuditEventRequestDTO> audit =
            ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType()).isEqualTo(AuditEventType.ADMISSION_TRANSFERRED);
    }

    @Test
    @DisplayName("QA D804: an A02 transfer moves the stay's open encounter to the destination department")
    void d804_anA02TransferMovesTheStayEncounter() {
        Department admitting = department(UUID.randomUUID(), hospital);
        Department destination = department(UUID.randomUUID(), hospital);
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        row.setDepartment(admitting);
        row.setHospital(hospital);
        // The stay encounter a ward order opened, still in the admitting department.
        Encounter stay = new Encounter();
        stay.setId(UUID.randomUUID());
        stay.setAdmissionId(row.getId());
        stay.setDepartment(admitting);
        stay.setStatus(com.example.hms.enums.EncounterStatus.IN_PROGRESS);

        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));
        when(departmentRepository
            .findByHospitalIdAndCodeIgnoreCase(hospital.getId(), "WARD-B"))
            .thenReturn(Optional.of(destination));
        when(encounterRepository.findFirstByAdmissionIdOrderByEncounterDateDesc(row.getId()))
            .thenReturn(Optional.of(stay));
        // The real stay service: only its encounter repository is reached here.
        com.example.hms.service.AdmissionStayEncounterService stayService =
            new com.example.hms.service.AdmissionStayEncounterService(
                encounterRepository, null, null, null, null, null, null, null, null);
        when(stayEncounters.getIfAvailable()).thenReturn(stayService);

        VisitProjectionResult result = service.projectVisit(
            adt("A02", "V-A02", "WARD-B^ROOM-3^BED-1", null, null),
            patient, hospital, "REG", "HOSP1", "MSG-A02");

        assertThat(result).isEqualTo(VisitProjectionResult.ADMISSION_TRANSFERRED);
        ArgumentCaptor<Encounter> savedEncounter = ArgumentCaptor.forClass(Encounter.class);
        verify(encounterRepository).save(savedEncounter.capture());
        assertThat(savedEncounter.getValue()).isSameAs(stay);
        assertThat(stay.getDepartment()).isSameAs(destination);
    }

    @Test
    @DisplayName("QA D804: an unresolvable A02 destination leaves the stay encounter where it is")
    void d804_anUnresolvedA02DoesNotTouchTheStayEncounter() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));

        service.projectVisit(adt("A02", "V-A02", "", null, null),
            patient, hospital, "REG", "HOSP1", "MSG-A02");

        verifyNoInteractions(stayEncounters);
        verify(encounterRepository, never()).save(any());
    }

    @Test
    @DisplayName("A02 transfer falls back to name lookup when code lookup misses")
    void a02TransferFallsBackToNameLookup() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        Department destination = department(UUID.randomUUID(), hospital);

        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));
        when(departmentRepository
            .findByHospitalIdAndCodeIgnoreCase(hospital.getId(), "Cardiology"))
            .thenReturn(Optional.empty());
        when(departmentRepository
            .findByHospitalIdAndNameIgnoreCase(hospital.getId(), "Cardiology"))
            .thenReturn(Optional.of(destination));

        VisitProjectionResult result = service.projectVisit(
            adt("A02", "V-A02B", "Cardiology", null, null),
            patient, hospital, "REG", "HOSP1", "MSG-A02B");

        assertThat(result).isEqualTo(VisitProjectionResult.ADMISSION_TRANSFERRED);
        ArgumentCaptor<Admission> saved = ArgumentCaptor.forClass(Admission.class);
        verify(admissionRepository).save(saved.capture());
        assertThat(saved.getValue().getDepartment()).isSameAs(destination);
    }

    @Test
    @DisplayName("A02 transfer still reconciles and emits audit when destination cannot be resolved (operator visibility)")
    void a02TransferAuditedWhenDestinationUnresolved() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        Department existing = department(UUID.randomUUID(), hospital);
        row.setDepartment(existing);

        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));
        when(departmentRepository
            .findByHospitalIdAndCodeIgnoreCase(hospital.getId(), "WARD-UNKNOWN"))
            .thenReturn(Optional.empty());
        when(departmentRepository
            .findByHospitalIdAndNameIgnoreCase(hospital.getId(), "WARD-UNKNOWN"))
            .thenReturn(Optional.empty());

        VisitProjectionResult result = service.projectVisit(
            adt("A02", "V-A02C", "WARD-UNKNOWN", null, null),
            patient, hospital, "REG", "HOSP1", "MSG-A02C");

        assertThat(result).isEqualTo(VisitProjectionResult.ADMISSION_TRANSFERRED);
        ArgumentCaptor<Admission> saved = ArgumentCaptor.forClass(Admission.class);
        verify(admissionRepository).save(saved.capture());
        // Department reference unchanged — unresolved destinations
        // preserve the existing in-app link rather than nulling it.
        assertThat(saved.getValue().getDepartment()).isSameAs(existing);
        verify(auditEventLogService).logEvent(any());
    }

    @Test
    @DisplayName("A03 discharge tolerates an audit-emit RuntimeException — clinical write is not rolled back")
    void a03TolerantOfAuditEmitFailure() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));
        org.mockito.Mockito.doThrow(new RuntimeException("splunk down"))
            .when(auditEventLogService).logEvent(any());

        VisitProjectionResult result = service.projectVisit(
            adt("A03", "V-A03E", "WARD-A", null, LocalDateTime.of(2026, 5, 19, 10, 0)),
            patient, hospital, "REG", "HOSP1", "MSG-A03E");

        // Audit emitter swallowed the exception per the hl7-mllp-integration
        // skill rule; the discharge result still propagates and the
        // admission save still happens.
        assertThat(result).isEqualTo(VisitProjectionResult.ADMISSION_DISCHARGED);
        verify(admissionRepository).save(any(Admission.class));
        verify(auditEventLogService).logEvent(any());
    }

    @Test
    @DisplayName("A02 transfer with blank assignedLocation skips the department lookup but still emits the audit")
    void a02TransferSkipsLookupOnBlankLocation() {
        Admission row = new Admission();
        row.setId(UUID.randomUUID());
        row.setStatus(AdmissionStatus.ACTIVE);
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.of(row));

        VisitProjectionResult result = service.projectVisit(
            adt("A02", "V-A02D", "", null, null),
            patient, hospital, "REG", "HOSP1", "MSG-A02D");

        assertThat(result).isEqualTo(VisitProjectionResult.ADMISSION_TRANSFERRED);
        verifyNoInteractions(departmentRepository);
        verify(auditEventLogService).logEvent(any());
    }

    // ── Helpers ──────────────────────────────────────────────────────────

    private void stubNoMatchOnReconciliation() {
        when(admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                any(), any(), any(), any()))
            .thenReturn(Optional.empty());
        when(encounterRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospital_Id(
                any(), any(), any(), any()))
            .thenReturn(Optional.empty());
    }

    private AdtIntakeProviderConfig intakeConfig() {
        AdtIntakeProviderConfig c = new AdtIntakeProviderConfig();
        c.setHospital(hospital);
        c.setAdmittingProviderId(UUID.randomUUID());
        c.setDepartmentId(UUID.randomUUID());
        c.setDefaultAdmissionType(AdmissionType.EMERGENCY);
        c.setDefaultAcuityLevel(AcuityLevel.LEVEL_2_MODERATE);
        c.setDefaultEncounterType(EncounterType.INPATIENT);
        c.setDefaultChiefComplaint("Auto-created from ADT^A01");
        c.setEnabled(true);
        return c;
    }

    private Staff staff(UUID id) {
        Staff s = new Staff();
        s.setId(id);
        s.setHospital(hospital);
        User user = new User();
        user.setId(UUID.randomUUID());
        s.setUser(user);
        return s;
    }

    private Department department(UUID id) {
        return department(id, hospital);
    }

    private Department department(UUID id, Hospital h) {
        Department d = new Department();
        d.setId(id);
        d.setHospital(h);
        return d;
    }

    private UserRoleHospitalAssignment assignment(UUID id, Hospital h) {
        UserRoleHospitalAssignment a = new UserRoleHospitalAssignment();
        a.setId(id);
        a.setHospital(h);
        return a;
    }

    private UserRoleHospitalAssignment assignment(UUID id, Hospital h, User user, String roleCode) {
        UserRoleHospitalAssignment a = assignment(id, h);
        a.setUser(user);
        com.example.hms.model.Role role = new com.example.hms.model.Role();
        role.setCode(roleCode);
        role.setName(roleCode);
        a.setRole(role);
        return a;
    }

    private Staff staffAtOtherHospital(UUID id) {
        Staff s = new Staff();
        s.setId(id);
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        s.setHospital(other);
        return s;
    }
}
