package com.example.hms.service.integration;

import com.example.hms.enums.empi.EmpiAliasType;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.payload.dto.empi.EmpiIdentityResponseDTO;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.service.empi.EmpiService;
import com.example.hms.enums.integration.IntegrationMessageDirection;
import com.example.hms.enums.integration.IntegrationMessageStatus;
import com.example.hms.service.integration.impl.MllpInboundAdtServiceImpl;
import com.example.hms.service.integration.message.IntegrationMessageRecorder;
import com.example.hms.utility.Hl7v2MessageBuilder.ParsedAdtMessage;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MllpInboundAdtServiceImplTest {

    @Mock private EmpiService empiService;
    @Mock private PatientRepository patientRepository;
    @Mock private PatientHospitalRegistrationRepository registrationRepository;
    @Mock private MllpInboundAdtVisitProjectionService visitProjection;
    @Mock private IntegrationMessageRecorder messageRecorder;

    @InjectMocks private MllpInboundAdtServiceImpl service;

    private Hospital hospital;
    private Patient patient;
    private UUID patientId;

    @BeforeEach
    void setUp() {
        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());

        patientId = UUID.randomUUID();
        patient = new Patient();
        patient.setId(patientId);
        patient.setFirstName("Old");
        patient.setLastName("Name");
    }

    private ParsedAdtMessage adt(String mrn, String last, String first, LocalDate dob) {
        return new ParsedAdtMessage(
            "A08", mrn, "AUTH",
            last, first, "",
            dob, "F",
            "1 Main St", "Ouagadougou", "", "01000", "BF",
            "I", "WARD-A", "VISIT-1", null, null);
    }

    private EmpiIdentityResponseDTO empiHit(UUID patientId) {
        return EmpiIdentityResponseDTO.builder()
            .id(UUID.randomUUID())
            .empiNumber("E-1")
            .patientId(patientId)
            .build();
    }

    private void known() {
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-1"))
            .thenReturn(Optional.of(empiHit(patientId)));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalId(patientId, hospital.getId()))
            .thenReturn(Optional.of(new PatientHospitalRegistration()));
    }

    @Test
    @DisplayName("QA D1414: an impossible birth date or a digit name from an interface is dead-lettered, not stored")
    void impossibleIdentityIsRejected() {
        known();
        assertThat(service.processAdt(adt("MRN-1", "Doe", "Jane", LocalDate.of(1800, 1, 1)), hospital, "REG", "HOSP1"))
            .isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
        assertThat(service.processAdt(adt("MRN-1", "Doe", "Jane", LocalDate.of(2999, 1, 1)), hospital, "REG", "HOSP1"))
            .isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
        assertThat(service.processAdt(adt("MRN-1", "12345", "Jane", LocalDate.of(1985, 1, 1)), hospital, "REG", "HOSP1"))
            .isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
        assertThat(patient.getLastName()).isEqualTo("Name");
    }

    @Test
    @DisplayName("QA D1414: a stored impossible value the sender repeats does not block the rest of the message")
    void aRepeatedStoredValueIsNotAChange() {
        known();
        patient.setDateOfBirth(LocalDate.of(1800, 1, 1));
        patient.setLastName("12345");
        assertThat(service.processAdt(adt("MRN-1", "12345", "Jane", LocalDate.of(1800, 1, 1)), hospital, "REG", "HOSP1"))
            .isEqualTo(MllpInboundOutcome.ACCEPTED);
        assertThat(patient.getFirstName()).isEqualTo("Jane");
    }

    @Test
    @DisplayName("ACCEPTED — known MRN, registered patient, demographics applied")
    void acceptedHappyPath() {
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-1"))
            .thenReturn(Optional.of(empiHit(patientId)));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalId(patientId, hospital.getId()))
            .thenReturn(Optional.of(new PatientHospitalRegistration()));

        MllpInboundOutcome outcome = service.processAdt(
            adt("MRN-1", "Doe", "Jane", LocalDate.of(1985, 1, 1)),
            hospital, "REG", "HOSP1");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.ACCEPTED);
        assertThat(patient.getFirstName()).isEqualTo("Jane");
        assertThat(patient.getLastName()).isEqualTo("Doe");
        assertThat(patient.getDateOfBirth()).isEqualTo(LocalDate.of(1985, 1, 1));
        assertThat(patient.getGender()).isEqualTo("F");
        assertThat(patient.getCity()).isEqualTo("Ouagadougou");
        verify(patientRepository).save(patient);
    }

    @Test
    @DisplayName("ACCEPTED — no demographic changes still ACKs and skips save")
    void acceptedNoOpWhenNothingChanged() {
        patient.setFirstName("Jane");
        patient.setLastName("Doe");
        patient.setDateOfBirth(LocalDate.of(1985, 1, 1));
        patient.setGender("F");
        patient.setAddressLine1("1 Main St");
        patient.setCity("Ouagadougou");
        patient.setZipCode("01000");
        patient.setCountry("BF");

        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-1"))
            .thenReturn(Optional.of(empiHit(patientId)));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalId(patientId, hospital.getId()))
            .thenReturn(Optional.of(new PatientHospitalRegistration()));

        assertThat(service.processAdt(
            adt("MRN-1", "Doe", "Jane", LocalDate.of(1985, 1, 1)),
            hospital, "REG", "HOSP1"))
            .isEqualTo(MllpInboundOutcome.ACCEPTED);
        verify(patientRepository, never()).save(any());
    }

    private void knownRegisteredPatient() {
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-1"))
            .thenReturn(Optional.of(empiHit(patientId)));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalId(patientId, hospital.getId()))
            .thenReturn(Optional.of(new PatientHospitalRegistration()));
    }

    @Test
    @DisplayName("An over-width PV1-19 still ACKs AA (demographics landed) but leaves a dead letter naming MSH-10")
    void anOverWidthVisitNumberLeavesADeadLetterButStillAccepts() {
        knownRegisteredPatient();
        when(visitProjection.projectVisit(any(), any(), any(), any(), any(), any()))
            .thenReturn(MllpInboundAdtVisitProjectionService.VisitProjectionResult.SKIPPED_OVER_WIDTH);

        MllpInboundOutcome outcome = service.processAdt(
            adt("MRN-1", "Doe", "Jane", LocalDate.of(1985, 1, 1)), hospital, "REG", "HOSP1", "CTRL-9");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.ACCEPTED);
        verify(patientRepository).save(patient);
        ArgumentCaptor<String> correlation = ArgumentCaptor.forClass(String.class);
        verify(messageRecorder).recordMessage(
            eq("MLLP:REG/HOSP1"), any(),
            eq(IntegrationMessageDirection.INBOUND),
            eq("ADT^A08"), isNull(),
            eq(IntegrationMessageStatus.FAILED),
            eq("visit sync skipped: PV1-19 exceeds 255 characters (MSH-10 \"CTRL-9\")"),
            correlation.capture());
        assertThat(correlation.getValue()).isNotNull();
    }

    @Test
    @DisplayName("QA R117 RT-F-02: a visit step refused for its time still ACKs AA but leaves a dead letter naming MSH-10")
    void aVisitRefusedForItsTimeLeavesADeadLetterButStillAccepts() {
        knownRegisteredPatient();
        when(visitProjection.projectVisit(any(), any(), any(), any(), any(), any()))
            .thenReturn(MllpInboundAdtVisitProjectionService.VisitProjectionResult.SKIPPED_INVALID_TIME);

        MllpInboundOutcome outcome = service.processAdt(
            adt("MRN-1", "Doe", "Jane", LocalDate.of(1985, 1, 1)), hospital, "REG", "HOSP1", "CTRL-9");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.ACCEPTED);
        verify(messageRecorder).recordMessage(
            eq("MLLP:REG/HOSP1"), any(),
            eq(IntegrationMessageDirection.INBOUND),
            eq("ADT^A08"), isNull(),
            eq(IntegrationMessageStatus.FAILED),
            eq("visit sync skipped: admit time in the future, or discharge time before the admission (MSH-10 \"CTRL-9\")"),
            any());
    }

    @Test
    @DisplayName("An ordinary skip (sync off, no PV1-19) records nothing")
    void anOrdinarySkipRecordsNothing() {
        knownRegisteredPatient();
        when(visitProjection.projectVisit(any(), any(), any(), any(), any(), any()))
            .thenReturn(MllpInboundAdtVisitProjectionService.VisitProjectionResult.SKIPPED);

        assertThat(service.processAdt(
            adt("MRN-1", "Doe", "Jane", LocalDate.of(1985, 1, 1)), hospital, "REG", "HOSP1", "CTRL-9"))
            .isEqualTo(MllpInboundOutcome.ACCEPTED);
        verify(messageRecorder, never()).recordMessage(
            any(), any(), any(), any(), any(), any(), any(), any());
    }

    private ParsedAdtMessage adtWith(String last, String sex, String city) {
        return new ParsedAdtMessage(
            "A08", "MRN-1", "AUTH",
            last, "Jane", "",
            LocalDate.of(1985, 1, 1), sex,
            "1 Main St", city, "", "01000", "BF",
            "I", "WARD-A", "VISIT-1", null, null);
    }

    @Test
    @DisplayName("An over-width demographic is refused before any lookup, with a dead letter naming the field, not the value")
    void anOverWidthDemographicIsRefusedWithADeadLetter() {
        String longName = "N".repeat(101);

        MllpInboundOutcome outcome = service.processAdt(
            adtWith(longName, "F", "Ouagadougou"), hospital, "REG", "HOSP1", "CTRL-W");

        assertThat(outcome).isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
        // Decided on the message alone: nothing about any tenant is read.
        org.mockito.Mockito.verifyNoInteractions(empiService, patientRepository, registrationRepository);
        verify(messageRecorder).recordMessage(
            eq("MLLP:REG/HOSP1"), any(),
            eq(IntegrationMessageDirection.INBOUND),
            eq("ADT^A08"), isNull(),
            eq(IntegrationMessageStatus.FAILED),
            eq("PID-5 family name exceeds 100 characters (MSH-10 \"CTRL-W\")"),
            any());
    }

    @Test
    @DisplayName("Every demographic is checked as written: sex against 10, a city against 100")
    void eachDemographicHasItsOwnLimit() {
        String emoji = new String(Character.toChars(0x1F3E5));
        service.processAdt(adtWith("Doe", "X".repeat(11), "City"), hospital, "REG", "HOSP1", null);
        service.processAdt(adtWith("Doe", "F", "C".repeat(101)), hospital, "REG", "HOSP1", null);
        // Counted as @Size counts at flush: 51 emoji are 102 UTF-16 units.
        service.processAdt(adtWith(emoji.repeat(51), "F", "City"), hospital, "REG", "HOSP1", null);

        ArgumentCaptor<String> reasons = ArgumentCaptor.forClass(String.class);
        verify(messageRecorder, times(3)).recordMessage(
            any(), any(), any(), any(), any(), any(), reasons.capture(), any());
        assertThat(reasons.getAllValues()).containsExactly(
            "PID-8 exceeds 10 characters",
            "PID-11 city exceeds 100 characters",
            "PID-5 family name exceeds 100 characters");
        org.mockito.Mockito.verifyNoInteractions(empiService);
    }

    @Test
    @DisplayName("A demographic at its limit, padded, is not refused: it is written trimmed")
    void aDemographicAtTheLimitPaddedPasses() {
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-1")).thenReturn(Optional.empty());

        // Past the width check, to the EMPI lookup (which does not know it).
        assertThat(service.processAdt(adtWith("  " + "N".repeat(100) + "  ", "F", "C".repeat(100)),
            hospital, "REG", "HOSP1", null))
            .isEqualTo(MllpInboundOutcome.REJECTED_NOT_FOUND);
    }

    @Test
    @DisplayName("REJECTED_NOT_FOUND — MRN unknown to EMPI")
    void rejectedWhenMrnUnknown() {
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-X"))
            .thenReturn(Optional.empty());

        assertThat(service.processAdt(
            adt("MRN-X", "Doe", "Jane", null), hospital, "REG", "HOSP1"))
            .isEqualTo(MllpInboundOutcome.REJECTED_NOT_FOUND);
        verify(patientRepository, never()).save(any());
    }

    @Test
    @DisplayName("REJECTED_NOT_FOUND — EMPI alias resolves to a missing Patient row")
    void rejectedWhenPatientRowMissing() {
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-1"))
            .thenReturn(Optional.of(empiHit(patientId)));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.empty());

        assertThat(service.processAdt(
            adt("MRN-1", "Doe", "Jane", null), hospital, "REG", "HOSP1"))
            .isEqualTo(MllpInboundOutcome.REJECTED_NOT_FOUND);
    }

    @Test
    @DisplayName("A cross-tenant patient answers REJECTED_NOT_FOUND, like an MRN nobody has")
    void rejectedWhenNotRegisteredAtHospital() {
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-1"))
            .thenReturn(Optional.of(empiHit(patientId)));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalId(patientId, hospital.getId()))
            .thenReturn(Optional.empty());

        // NOT a cross-tenant outcome of its own: that one mapped to AR while
        // an unknown MRN mapped to AE, and the difference was a read
        // primitive over every MRN in every other hospital. The
        // indistinguishability is asserted on the ACK itself in
        // AdtCrossTenantAckTest; this pins the outcome the ACK is built from.
        assertThat(service.processAdt(
            adt("MRN-1", "Doe", "Jane", null), hospital, "REG", "HOSP1"))
            .isEqualTo(MllpInboundOutcome.REJECTED_NOT_FOUND);
        verify(patientRepository, never()).save(any());
    }

    @Test
    @DisplayName("The cross-tenant reason IS recorded — on the integration message row, without the body")
    void crossTenantReasonIsRecordedOnTheIntegrationRow() {
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-1"))
            .thenReturn(Optional.of(empiHit(patientId)));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalId(patientId, hospital.getId()))
            .thenReturn(Optional.empty());

        service.processAdt(adt("MRN-1", "Doe", "Jane", null), hospital, "REG", "HOSP1", "MSG-1");

        // isNull() on the payload is load-bearing: one probe must not park a
        // full PID in the DLQ.
        verify(messageRecorder).recordMessage(
            eq("MLLP:REG/HOSP1"), any(),
            eq(IntegrationMessageDirection.INBOUND),
            eq("ADT^A08"), isNull(),
            eq(IntegrationMessageStatus.FAILED),
            eq("cross-tenant rejection (MSH-10 \"MSG-1\")"),
            any());
    }

    @Test
    @DisplayName("An unknown MRN records its own, different reason on the same surface")
    void unknownMrnRecordsADifferentReason() {
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-X"))
            .thenReturn(Optional.empty());

        service.processAdt(adt("MRN-X", "Doe", "Jane", null), hospital, "REG", "HOSP1", "MSG-1");

        // The operator can still tell the two apart. The sender cannot.
        verify(messageRecorder).recordMessage(
            eq("MLLP:REG/HOSP1"), any(),
            eq(IntegrationMessageDirection.INBOUND),
            eq("ADT^A08"), isNull(),
            // FAILED, like every refusal here. A refused message is a refused
            // message; the badge is kept honest by the correlation id, not by
            // filing this as healthy inbound traffic.
            eq(IntegrationMessageStatus.FAILED),
            eq("PID-3 not found (MSH-10 \"MSG-1\")"),
            any());
    }

    @Test
    @DisplayName("A retried refusal supersedes its own row instead of stacking a new dead letter")
    void aRetriedRefusalReusesItsCorrelationId() {
        // countUnresolvedDeadLetters counts a FAILED row only when no later
        // row shares its correlationId. The ACK here is AE, which senders
        // retry on a timer, so a per-row random id would put one unresolved
        // dead letter on the badge per retry - thousands a day for one
        // misconfigured feed. Same sender, same reason, different message:
        // same id.
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-X"))
            .thenReturn(Optional.empty());

        service.processAdt(adt("MRN-X", "Doe", "Jane", null), hospital, "REG", "HOSP1", "M1");
        service.processAdt(adt("MRN-X", "Doe", "Jane", null), hospital, "REG", "HOSP1", "M2");

        ArgumentCaptor<String> ids = ArgumentCaptor.forClass(String.class);
        verify(messageRecorder, times(2)).recordMessage(
            any(), any(), any(), any(), any(), any(), any(), ids.capture());
        assertThat(ids.getAllValues().get(0))
            .isNotNull()
            .isEqualTo(ids.getAllValues().get(1));
    }

    @Test
    @DisplayName("A different reason is a different dead letter, so one cannot hide the other")
    void adifferentReasonGetsItsOwnCorrelationId() {
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-X"))
            .thenReturn(Optional.empty());
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-1"))
            .thenReturn(Optional.of(empiHit(patientId)));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalId(patientId, hospital.getId()))
            .thenReturn(Optional.empty());

        service.processAdt(adt("MRN-X", "Doe", "Jane", null), hospital, "REG", "HOSP1", "M1");
        service.processAdt(adt("MRN-1", "Doe", "Jane", null), hospital, "REG", "HOSP1", "M2");

        ArgumentCaptor<String> ids = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<IntegrationMessageStatus> statuses =
            ArgumentCaptor.forClass(IntegrationMessageStatus.class);
        verify(messageRecorder, times(2)).recordMessage(
            any(), any(), any(), any(), any(), statuses.capture(), any(), ids.capture());

        // An unknown identifier and a cross-tenant refusal are both refusals
        // and both actionable; they must not collapse onto one another.
        assertThat(ids.getAllValues().get(0)).isNotEqualTo(ids.getAllValues().get(1));
        assertThat(statuses.getAllValues())
            .containsExactly(IntegrationMessageStatus.FAILED, IntegrationMessageStatus.FAILED);
    }

    @Test
    @DisplayName("An accepted in-tenant update records no rejection row")
    void anAcceptedUpdateRecordsNoRejection() {
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-1"))
            .thenReturn(Optional.of(empiHit(patientId)));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalId(patientId, hospital.getId()))
            .thenReturn(Optional.of(new PatientHospitalRegistration()));

        assertThat(service.processAdt(adt("MRN-1", "Doe", "Jane", LocalDate.of(1985, 1, 1)),
            hospital, "REG", "HOSP1", "MSG-1"))
            .isEqualTo(MllpInboundOutcome.ACCEPTED);

        verify(messageRecorder, never()).recordMessage(
            any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("REJECTED_INVALID — missing PID-3 MRN")
    void rejectedInvalidWhenMrnBlank() {
        ParsedAdtMessage parsed = adt("", "Doe", "Jane", null);
        assertThat(service.processAdt(parsed, hospital, "REG", "HOSP1"))
            .isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
    }

    @Test
    @DisplayName("REJECTED_INVALID — null hospital")
    void rejectedInvalidWhenHospitalNull() {
        assertThat(service.processAdt(adt("MRN-1", "Doe", "Jane", null), null, "REG", "HOSP1"))
            .isEqualTo(MllpInboundOutcome.REJECTED_INVALID);
    }

    @Test
    @DisplayName("Visit projection invoked with MSH-10 control id when supplied")
    void visitProjectionReceivesMessageControlId() {
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-1"))
            .thenReturn(Optional.of(empiHit(patientId)));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalId(patientId, hospital.getId()))
            .thenReturn(Optional.of(new PatientHospitalRegistration()));

        ParsedAdtMessage parsed = adt("MRN-1", "Doe", "Jane", LocalDate.of(1985, 1, 1));
        assertThat(service.processAdt(parsed, hospital, "REG", "HOSP1", "MSG-99"))
            .isEqualTo(MllpInboundOutcome.ACCEPTED);

        ArgumentCaptor<String> ctrl = ArgumentCaptor.forClass(String.class);
        verify(visitProjection).projectVisit(
            org.mockito.ArgumentMatchers.eq(parsed),
            org.mockito.ArgumentMatchers.eq(patient),
            org.mockito.ArgumentMatchers.eq(hospital),
            org.mockito.ArgumentMatchers.eq("REG"),
            org.mockito.ArgumentMatchers.eq("HOSP1"),
            ctrl.capture());
        assertThat(ctrl.getValue()).isEqualTo("MSG-99");
    }

    @Test
    @DisplayName("Projection failure does NOT roll back the demographic ACCEPTED outcome")
    void projectionFailureDoesNotBreakAck() {
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-1"))
            .thenReturn(Optional.of(empiHit(patientId)));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalId(patientId, hospital.getId()))
            .thenReturn(Optional.of(new PatientHospitalRegistration()));
        org.mockito.Mockito.doThrow(new RuntimeException("projection bean failure"))
            .when(visitProjection).projectVisit(any(), any(), any(), any(), any(), any());

        assertThat(service.processAdt(
            adt("MRN-1", "Doe", "Jane", LocalDate.of(1985, 1, 1)),
            hospital, "REG", "HOSP1", null))
            .isEqualTo(MllpInboundOutcome.ACCEPTED);
        verify(patientRepository).save(patient);
    }

    @Test
    @DisplayName("Blank inbound fields do NOT overwrite existing patient data")
    void blankInboundDoesNotWipeExisting() {
        patient.setFirstName("Jane");
        patient.setLastName("Doe");
        patient.setCity("Bobo-Dioulasso");
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-1"))
            .thenReturn(Optional.of(empiHit(patientId)));
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.findByPatientIdAndHospitalId(patientId, hospital.getId()))
            .thenReturn(Optional.of(new PatientHospitalRegistration()));

        ParsedAdtMessage parsed = new ParsedAdtMessage(
            "A08", "MRN-1", "AUTH",
            "", "", "",          // blank name parts
            null, "",            // blank dob/sex
            "", "", "", "", "",  // blank address fields
            "", "", "", null, null);

        assertThat(service.processAdt(parsed, hospital, "REG", "HOSP1"))
            .isEqualTo(MllpInboundOutcome.ACCEPTED);
        assertThat(patient.getFirstName()).isEqualTo("Jane");
        assertThat(patient.getLastName()).isEqualTo("Doe");
        assertThat(patient.getCity()).isEqualTo("Bobo-Dioulasso");
        verify(patientRepository, never()).save(any());
    }

    @Test
    @DisplayName("Two control ids that share twenty characters stay distinct in the recorded reason")
    void theRecordedReasonQuotesTheWholeControlId() {
        // The dead-letter reason exists so an operator can find the message
        // in the sender's queue. A 20-character cap made these two the same
        // row text; MSH-10 is bounded at parse to its 255-character column,
        // and quoted whole here.
        when(empiService.findIdentityByAlias(EmpiAliasType.MRN, "MRN-X"))
            .thenReturn(Optional.empty());
        String first = "20260428-REGISTRATION-000001";
        String second = "20260428-REGISTRATION-000002";

        service.processAdt(adt("MRN-X", "Doe", "Jane", null), hospital, "REG", "HOSP1", first);
        service.processAdt(adt("MRN-X", "Doe", "Jane", null), hospital, "REG", "HOSP1", second);

        verify(messageRecorder).recordMessage(
            eq("MLLP:REG/HOSP1"), any(), eq(IntegrationMessageDirection.INBOUND),
            eq("ADT^A08"), isNull(), eq(IntegrationMessageStatus.FAILED),
            eq("PID-3 not found (MSH-10 \"" + first + "\")"), any());
        verify(messageRecorder).recordMessage(
            eq("MLLP:REG/HOSP1"), any(), eq(IntegrationMessageDirection.INBOUND),
            eq("ADT^A08"), isNull(), eq(IntegrationMessageStatus.FAILED),
            eq("PID-3 not found (MSH-10 \"" + second + "\")"), any());
    }
}
