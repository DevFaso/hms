package com.example.hms.service;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.DischargeDisposition;
import com.example.hms.enums.IsolationPrecautionType;
import com.example.hms.model.Admission;
import com.example.hms.model.Hospital;
import com.example.hms.model.IsolationPrecaution;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.repository.IsolationPrecautionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("QA r126 A-04: a closing stay ends the isolation precautions it leaves behind")
class IsolationAtStayEndTest {

    private final IsolationPrecautionRepository precautions = mock(IsolationPrecautionRepository.class);
    private final IsolationAtStayEnd atStayEnd = new IsolationAtStayEnd(precautions);
    private final UUID patientId = UUID.randomUUID();
    private final UUID hospitalId = UUID.randomUUID();
    private Patient patient;
    private Admission stay;

    @BeforeEach
    void setUp() {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
        patient = new Patient();
        patient.setId(patientId);
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        stay = new Admission();
        stay.setId(UUID.randomUUID());
        stay.setPatient(patient);
        stay.setHospital(hospital);
    }

    @AfterEach
    void tearDown() {
        com.example.hms.utility.MessageUtil.setMessageSource(null);
        org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
    }

    private IsolationPrecaution inForce(Admission raisedOn) {
        IsolationPrecaution precaution = IsolationPrecaution.builder()
            .precautionType(IsolationPrecautionType.DROPLET)
            .admission(raisedOn)
            .startedAt(LocalDateTime.now().minusDays(1))
            .build();
        precaution.setId(UUID.randomUUID());
        return precaution;
    }

    @Test
    void aDischargeEndsEveryPrecautionInForceHereWithItsReasonAndWhoDischarged() {
        Staff doctor = new Staff();
        stay.setStatus(AdmissionStatus.DISCHARGED);
        stay.setDischargingProvider(doctor);
        IsolationPrecaution onTheStay = inForce(stay);
        IsolationPrecaution beforeTheStay = inForce(null);
        when(precautions.findActiveForPatientAtHospitalForUpdate(patientId, hospitalId))
            .thenReturn(List.of(onTheStay, beforeTheStay));

        assertThat(atStayEnd.end(stay)).isEqualTo(2);

        for (IsolationPrecaution precaution : List.of(onTheStay, beforeTheStay)) {
            assertThat(precaution.isActive()).isFalse();
            assertThat(precaution.getEndedAt()).isAfterOrEqualTo(precaution.getStartedAt());
            assertThat(precaution.getDiscontinuationReason()).isEqualTo("Ended automatically: the stay was closed.");
            assertThat(precaution.getDiscontinuedBy()).isSameAs(doctor);
            verify(precautions).save(precaution);
        }
    }

    @Test
    void aCancelledStayEndsOnlyThePrecautionsRaisedOnIt() {
        stay.setStatus(AdmissionStatus.CANCELLED);
        Admission another = new Admission();
        another.setId(UUID.randomUUID());
        IsolationPrecaution onTheStay = inForce(stay);
        IsolationPrecaution outside = inForce(null);
        IsolationPrecaution onAnother = inForce(another);
        when(precautions.findActiveForPatientAtHospitalForUpdate(patientId, hospitalId))
            .thenReturn(List.of(onTheStay, outside, onAnother));

        assertThat(atStayEnd.end(stay)).isEqualTo(1);

        assertThat(onTheStay.isActive()).isFalse();
        assertThat(outside.isActive()).isTrue();
        assertThat(onAnother.isActive()).isTrue();
        verify(precautions, never()).save(outside);
    }

    @ParameterizedTest
    @EnumSource(value = AdmissionStatus.class, mode = EnumSource.Mode.EXCLUDE, names = {"DISCHARGED", "CANCELLED"})
    void aStayThatIsOpenOrClosedByADeathKeepsItsPrecautions(AdmissionStatus status) {
        stay.setStatus(status);
        assertThat(atStayEnd.end(stay)).isZero();
        verifyNoInteractions(precautions);
    }

    @Test
    void anApprovedDischargeEndsThePrecautionsOfAPatientWithNoStay() {
        Staff doctor = new Staff();
        IsolationPrecaution atTheDesk = inForce(null);
        when(precautions.findActiveForPatientAtHospitalForUpdate(patientId, hospitalId)).thenReturn(List.of(atTheDesk));

        assertThat(atStayEnd.endForPatientLeaving(patient, hospitalId, doctor)).isEqualTo(1);
        assertThat(atTheDesk.isActive()).isFalse();
        assertThat(atTheDesk.getDiscontinuedBy()).isSameAs(doctor);

        // Already lifted by hand: its own reason and time are kept.
        IsolationPrecaution lifted = inForce(null);
        LocalDateTime liftedAt = LocalDateTime.now().minusHours(3);
        lifted.setEndedAt(liftedAt);
        lifted.setDiscontinuationReason("Negative result");
        when(precautions.findActiveForPatientAtHospitalForUpdate(patientId, hospitalId)).thenReturn(List.of(lifted));
        assertThat(atStayEnd.endForPatientLeaving(patient, hospitalId, doctor)).isZero();
        assertThat(lifted.getEndedAt()).isEqualTo(liftedAt);
        assertThat(lifted.getDiscontinuationReason()).isEqualTo("Negative result");
        verify(precautions, never()).save(lifted);

        assertThat(atStayEnd.endForPatientLeaving(null, hospitalId, doctor)).isZero();
        assertThat(atStayEnd.end(null)).isZero();
    }

    @Test
    @DisplayName("review of #1944: a direct discharge with the disposition EXPIRED is a death, and ends nothing")
    void aDischargeWhoseDispositionIsADeathKeepsThePrecautions() {
        stay.setAdmissionDateTime(LocalDateTime.now().minusDays(2));
        // As the direct discharge does it: the stay is closed DISCHARGED, whatever the disposition.
        stay.discharge(DischargeDisposition.EXPIRED, "summary", "instructions", new Staff());
        assertThat(stay.getStatus()).isEqualTo(AdmissionStatus.DISCHARGED);

        assertThat(atStayEnd.end(stay)).isZero();

        verifyNoInteractions(precautions);
    }

    @ParameterizedTest
    @EnumSource(value = DischargeDisposition.class, mode = EnumSource.Mode.EXCLUDE, names = "EXPIRED")
    void aDischargeWithAnyOtherDispositionStillEndsThem(DischargeDisposition disposition) {
        stay.setAdmissionDateTime(LocalDateTime.now().minusDays(2));
        stay.discharge(disposition, "summary", "instructions", new Staff());
        IsolationPrecaution onTheStay = inForce(stay);
        when(precautions.findActiveForPatientAtHospitalForUpdate(patientId, hospitalId)).thenReturn(List.of(onTheStay));

        assertThat(atStayEnd.end(stay)).isEqualTo(1);
        assertThat(onTheStay.isActive()).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = AdmissionStatus.class, names = {"DISCHARGED", "CANCELLED"})
    @DisplayName("review of #1944: a stay of a patient recorded as deceased ends nothing, however it is closed")
    void aStayOfADeceasedPatientKeepsThePrecautions(AdmissionStatus status) {
        patient.setDeceasedAt(LocalDateTime.now().minusHours(1));
        stay.setStatus(status);

        assertThat(atStayEnd.end(stay)).isZero();

        verifyNoInteractions(precautions);
    }

    @Test
    @DisplayName("review of #1944: a discharge approved after the death ends nothing")
    void anApprovedDischargeOfADeceasedPatientKeepsThePrecautions() {
        patient.setDeceasedAt(LocalDateTime.now().minusHours(1));

        assertThat(atStayEnd.endForPatientLeaving(patient, hospitalId, new Staff())).isZero();

        verifyNoInteractions(precautions);
    }

    @Test
    @DisplayName("review of #1944: the rows are read under their row locks, never by the unlocked finder")
    void theRowsAreReadUnderTheirLocks() throws NoSuchMethodException {
        stay.setStatus(AdmissionStatus.DISCHARGED);
        when(precautions.findActiveForPatientAtHospitalForUpdate(patientId, hospitalId)).thenReturn(List.of());

        atStayEnd.end(stay);

        verify(precautions).findActiveForPatientAtHospitalForUpdate(patientId, hospitalId);
        org.mockito.Mockito.verifyNoMoreInteractions(precautions);
        org.springframework.data.jpa.repository.Lock lock = IsolationPrecautionRepository.class
            .getMethod("findActiveForPatientAtHospitalForUpdate", UUID.class, UUID.class)
            .getAnnotation(org.springframework.data.jpa.repository.Lock.class);
        assertThat(lock).isNotNull();
        assertThat(lock.value()).isEqualTo(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
    }
}
