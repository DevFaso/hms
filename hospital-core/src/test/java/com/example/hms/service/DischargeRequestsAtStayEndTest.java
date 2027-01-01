package com.example.hms.service;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.DischargeStatus;
import com.example.hms.model.Admission;
import com.example.hms.model.DischargeApproval;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.DischargeApprovalRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.service.notification.DischargeNotices;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** QA r127 A-03: a discharge request does not outlive the stay it asked to end. */
@ExtendWith(MockitoExtension.class)
class DischargeRequestsAtStayEndTest {

    @Mock private DischargeApprovalRepository approvals;
    @Mock private AdmissionRepository admissions;
    @Mock private DischargeNotices notices;
    @Mock private PatientHospitalRegistrationRepository registrations;

    private DischargeRequestsAtStayEnd atStayEnd;
    private Patient patient;
    private Hospital hospital;
    private final LocalDateTime requestedAt = LocalDateTime.of(2026, 12, 30, 10, 0);

    @BeforeEach
    void setUp() {
        atStayEnd = new DischargeRequestsAtStayEnd(approvals, admissions, notices, registrations);
        patient = new Patient();
        patient.setId(UUID.randomUUID());
        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
    }

    private Admission stay(AdmissionStatus status, LocalDateTime recordedAt) {
        Admission stay = new Admission();
        stay.setId(UUID.randomUUID());
        stay.setPatient(patient);
        stay.setHospital(hospital);
        stay.setStatus(status);
        ReflectionTestUtils.setField(stay, "createdAt", recordedAt);
        return stay;
    }

    private DischargeApproval pending(Hospital at) {
        DischargeApproval request = new DischargeApproval();
        request.setId(UUID.randomUUID());
        request.setPatient(patient);
        request.setHospital(at);
        request.setStatus(DischargeStatus.PENDING);
        request.setRequestedAt(requestedAt);
        PatientHospitalRegistration registration = new PatientHospitalRegistration();
        registration.setId(UUID.randomUUID());
        registration.markReadyForDischarge(UUID.randomUUID(), "pansement refait, peut sortir");
        request.setRegistration(registration);
        return request;
    }

    @Test
    @DisplayName("a stay closed directly closes its pending request, with a reason, and tells the nurse")
    void aClosedStayClosesItsPendingRequest() {
        Admission closing = stay(AdmissionStatus.DISCHARGED, requestedAt.minusDays(1));
        DischargeApproval request = pending(hospital);
        when(approvals.findActiveForPatient(eq(patient.getId()), any())).thenReturn(List.of(request));
        when(admissions.findByPatient_IdAndHospital_IdAndStatusIn(patient.getId(), hospital.getId(),
            AdmissionStatus.OPEN)).thenReturn(List.of());

        assertThat(atStayEnd.closeOvertaken(closing)).isOne();

        assertThat(request.getStatus()).isEqualTo(DischargeStatus.CANCELLED);
        assertThat(request.getResolvedAt()).isNotNull();
        assertThat(request.getRejectionReason()).isNotBlank();
        verify(approvals).save(request);
        verify(notices).closedWithStay(request);
        // Review of #1948: the nurse who asked and her note do not stay on the registration.
        assertThat(request.getRegistration().getReadyByStaffId()).isNull();
        assertThat(request.getRegistration().getReadyForDischargeNote()).isNull();
        verify(registrations).save(request.getRegistration());
    }

    @Test
    @DisplayName("a cancelled or deceased stay does the same; a stay still open closes nothing")
    void everyClosingStatusCountsAndAnOpenStayDoesNot() {
        for (AdmissionStatus status : List.of(AdmissionStatus.CANCELLED, AdmissionStatus.DECEASED)) {
            DischargeApproval request = pending(hospital);
            when(approvals.findActiveForPatient(eq(patient.getId()), any())).thenReturn(List.of(request));
            lenient().when(admissions.findByPatient_IdAndHospital_IdAndStatusIn(patient.getId(), hospital.getId(),
                AdmissionStatus.OPEN)).thenReturn(List.of());
            assertThat(atStayEnd.closeOvertaken(stay(status, requestedAt.minusDays(1)))).as(status.name()).isOne();
        }
        org.mockito.Mockito.clearInvocations(approvals, notices);

        assertThat(atStayEnd.closeOvertaken(stay(AdmissionStatus.ACTIVE, requestedAt.minusDays(1)))).isZero();
        assertThat(atStayEnd.closeOvertaken(null)).isZero();
        verifyNoInteractions(notices);
        verify(approvals, never()).save(any());
    }

    @Test
    @DisplayName("another stay the request was made for is still open: the request stands")
    void aRequestWithAnotherStayToEndStands() {
        Admission closing = stay(AdmissionStatus.DISCHARGED, requestedAt.minusDays(2));
        Admission other = stay(AdmissionStatus.ACTIVE, requestedAt.minusDays(1));
        DischargeApproval request = pending(hospital);
        when(approvals.findActiveForPatient(eq(patient.getId()), any())).thenReturn(List.of(request));
        when(admissions.findByPatient_IdAndHospital_IdAndStatusIn(patient.getId(), hospital.getId(),
            AdmissionStatus.OPEN)).thenReturn(List.of(other, closing));

        assertThat(atStayEnd.closeOvertaken(closing)).isZero();
        assertThat(request.getStatus()).isEqualTo(DischargeStatus.PENDING);
        assertThat(request.getRegistration().getReadyByStaffId()).isNotNull();
        assertThat(request.getRegistration().getReadyForDischargeNote()).isNotBlank();
        verifyNoInteractions(registrations);
    }

    @Test
    @DisplayName("a readmission recorded after the request is not what it asked to end: the request is closed")
    void aLaterStayDoesNotKeepAnOldRequestAlive() {
        Admission closing = stay(AdmissionStatus.DISCHARGED, requestedAt.minusDays(1));
        Admission readmission = stay(AdmissionStatus.ACTIVE, requestedAt.plusHours(2));
        DischargeApproval request = pending(hospital);
        when(approvals.findActiveForPatient(eq(patient.getId()), any())).thenReturn(List.of(request));
        when(admissions.findByPatient_IdAndHospital_IdAndStatusIn(patient.getId(), hospital.getId(),
            AdmissionStatus.OPEN)).thenReturn(List.of(readmission));

        assertThat(atStayEnd.closeOvertaken(closing)).isOne();
        assertThat(request.getStatus()).isEqualTo(DischargeStatus.CANCELLED);
    }

    @Test
    @DisplayName("a request of the same patient at another hospital is not touched")
    void anotherHospitalsRequestIsLeftAlone() {
        Hospital elsewhere = new Hospital();
        elsewhere.setId(UUID.randomUUID());
        DischargeApproval request = pending(elsewhere);
        when(approvals.findActiveForPatient(eq(patient.getId()), any())).thenReturn(List.of(request));

        assertThat(atStayEnd.closeOvertaken(stay(AdmissionStatus.DISCHARGED, requestedAt.minusDays(1)))).isZero();
        assertThat(request.getStatus()).isEqualTo(DischargeStatus.PENDING);
    }

    @Test
    @DisplayName("nothing to read: no stay, a stay without its patient or hospital, a stay without a status")
    void aStayThatCannotBeReadClosesNothing() {
        Admission noPatient = stay(AdmissionStatus.DISCHARGED, requestedAt);
        noPatient.setPatient(null);
        Admission noHospital = stay(AdmissionStatus.DISCHARGED, requestedAt);
        noHospital.setHospital(null);
        Admission noStatus = stay(null, requestedAt);

        assertThat(atStayEnd.closeOvertaken(null)).isZero();
        assertThat(atStayEnd.closeOvertaken(noPatient)).isZero();
        assertThat(atStayEnd.closeOvertaken(noHospital)).isZero();
        assertThat(atStayEnd.closeOvertaken(noStatus)).isZero();
        verifyNoInteractions(approvals, registrations, notices);
    }

    @Test
    @DisplayName("two requests on one registration: the old one is closed, the nurse's note stays for the one that waits")
    void theNoteStaysWhileAnotherRequestOnTheRegistrationWaits() {
        Admission closing = stay(AdmissionStatus.DISCHARGED, requestedAt.minusDays(1));
        Admission later = stay(AdmissionStatus.ACTIVE, requestedAt.plusDays(1));
        DischargeApproval old = pending(hospital);
        DischargeApproval current = pending(hospital);
        current.setRequestedAt(requestedAt.plusDays(2));
        current.setRegistration(old.getRegistration());
        when(approvals.findActiveForPatient(eq(patient.getId()), any())).thenReturn(List.of(old, current));
        when(admissions.findByPatient_IdAndHospital_IdAndStatusIn(patient.getId(), hospital.getId(),
            AdmissionStatus.OPEN)).thenReturn(List.of(later));

        assertThat(atStayEnd.closeOvertaken(closing)).isOne();

        assertThat(old.getStatus()).isEqualTo(DischargeStatus.CANCELLED);
        assertThat(current.getStatus()).isEqualTo(DischargeStatus.PENDING);
        assertThat(old.getRegistration().getReadyByStaffId()).isNotNull();
        assertThat(old.getRegistration().getReadyForDischargeNote()).isNotBlank();
        verifyNoInteractions(registrations);
    }

    @Test
    @DisplayName("a request that lost its registration is still closed")
    void aRequestWithoutARegistrationIsClosed() {
        Admission closing = stay(AdmissionStatus.CANCELLED, requestedAt.minusDays(1));
        DischargeApproval request = pending(hospital);
        request.setRegistration(null);
        when(approvals.findActiveForPatient(eq(patient.getId()), any())).thenReturn(List.of(request));
        when(admissions.findByPatient_IdAndHospital_IdAndStatusIn(patient.getId(), hospital.getId(),
            AdmissionStatus.OPEN)).thenReturn(List.of());

        assertThat(atStayEnd.closeOvertaken(closing)).isOne();

        assertThat(request.getStatus()).isEqualTo(DischargeStatus.CANCELLED);
        verifyNoInteractions(registrations);
    }
}
