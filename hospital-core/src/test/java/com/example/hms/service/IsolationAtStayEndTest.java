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
    private final com.example.hms.repository.AdmissionRepository admissions =
        mock(com.example.hms.repository.AdmissionRepository.class);
    private final IsolationAtStayEnd atStayEnd = new IsolationAtStayEnd(precautions, admissions);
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

    /** The stay as the approval path finds it: the patient's most recent here, read by id under its lock. */
    private void theLastStayHereIs(Admission last) {
        when(admissions.findIdsByPatientAtHospitalMostRecentFirst(patientId, hospitalId))
            .thenReturn(List.of(last.getId(), UUID.randomUUID()));
        when(admissions.lockStatusById(last.getId())).thenReturn(java.util.Optional.of(last.getStatus().name()));
        when(admissions.findDischargeDispositionOfStayAtHospital(last.getId(), hospitalId))
            .thenReturn(java.util.Optional.ofNullable(last.getDischargeDisposition()));
    }

    @Test
    @DisplayName("review of #1944: direct discharge EXPIRED, then the pending request approved: nothing is lifted")
    void aDeathByDirectDischargeThenAStaleApprovalKeepsThePrecautions() {
        stay.setAdmissionDateTime(LocalDateTime.now().minusDays(2));
        stay.discharge(DischargeDisposition.EXPIRED, "summary", "instructions", new Staff());
        IsolationPrecaution onTheStay = inForce(stay);
        when(precautions.findActiveForPatientAtHospitalForUpdate(patientId, hospitalId)).thenReturn(List.of(onTheStay));
        // The direct discharge: the stay hands its bed back.
        assertThat(atStayEnd.end(stay)).isZero();
        // The patient is not recorded as deceased: the direct discharge writes no death record.
        assertThat(patient.isDeceased()).isFalse();
        theLastStayHereIs(stay);

        // The request left pending is approved: no stay is named, the last one here is read.
        assertThat(atStayEnd.endForPatientLeaving(patient, hospitalId, new Staff())).isZero();

        assertThat(onTheStay.isActive()).isTrue();
        verify(admissions).lockStatusById(stay.getId());
        verifyNoInteractions(precautions);
    }

    @Test
    @DisplayName("review of #1944: the same sequence with a normal discharge: lifted once, by the discharge")
    void aNormalDirectDischargeThenAStaleApprovalLiftsOnceAndKeepsTheFirstEnd() {
        Staff discharger = new Staff();
        stay.setAdmissionDateTime(LocalDateTime.now().minusDays(2));
        stay.discharge(DischargeDisposition.HOME, "summary", "instructions", discharger);
        IsolationPrecaution onTheStay = inForce(stay);
        when(precautions.findActiveForPatientAtHospitalForUpdate(patientId, hospitalId)).thenReturn(List.of(onTheStay));
        assertThat(atStayEnd.end(stay)).isEqualTo(1);
        LocalDateTime endedAt = onTheStay.getEndedAt();
        theLastStayHereIs(stay);
        // Ended rows are no longer in force, so the locked finder does not return them.
        when(precautions.findActiveForPatientAtHospitalForUpdate(patientId, hospitalId)).thenReturn(List.of());

        assertThat(atStayEnd.endForPatientLeaving(patient, hospitalId, new Staff())).isZero();

        assertThat(onTheStay.getEndedAt()).isEqualTo(endedAt);
        assertThat(onTheStay.getDiscontinuedBy()).isSameAs(discharger);
        verify(precautions, org.mockito.Mockito.times(1)).save(onTheStay);
    }

    @Test
    @DisplayName("review of #1944: a last stay closed DECEASED keeps the precautions; an open one does not")
    void theLastStayDecidesWhenNoStayIsNamed() {
        stay.setStatus(AdmissionStatus.DECEASED);
        theLastStayHereIs(stay);
        assertThat(atStayEnd.endForPatientLeaving(patient, hospitalId, new Staff())).isZero();
        verifyNoInteractions(precautions);

        // Closed by a death since entered in error: there was no death.
        stay.setStatus(AdmissionStatus.CLOSED_IN_ERROR);
        theLastStayHereIs(stay);
        when(precautions.findActiveForPatientAtHospitalForUpdate(patientId, hospitalId)).thenReturn(List.of());
        assertThat(atStayEnd.endForPatientLeaving(patient, hospitalId, new Staff())).isZero();
        verify(precautions).findActiveForPatientAtHospitalForUpdate(patientId, hospitalId);

        // An open stay (the approval closes it just after): the patient leaves alive, and the precautions end.
        stay.setStatus(AdmissionStatus.AWAITING_DISCHARGE);
        theLastStayHereIs(stay);
        IsolationPrecaution onTheStay = inForce(stay);
        when(precautions.findActiveForPatientAtHospitalForUpdate(patientId, hospitalId)).thenReturn(List.of(onTheStay));
        assertThat(atStayEnd.endForPatientLeaving(patient, hospitalId, new Staff())).isEqualTo(1);
        assertThat(onTheStay.isActive()).isFalse();
    }

    @Test
    @DisplayName("review of #1944: a closing stay takes its row lock before it reads the precautions in force")
    void aClosingStayTakesItsRowLockFirst() {
        stay.setStatus(AdmissionStatus.CANCELLED);
        when(precautions.findActiveForPatientAtHospitalForUpdate(patientId, hospitalId)).thenReturn(List.of());

        atStayEnd.end(stay);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(admissions, precautions);
        order.verify(admissions).lockStatusById(stay.getId());
        order.verify(precautions).findActiveForPatientAtHospitalForUpdate(patientId, hospitalId);
    }
}
