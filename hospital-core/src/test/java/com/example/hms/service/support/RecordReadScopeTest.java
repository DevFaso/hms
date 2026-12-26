package com.example.hms.service.support;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.HospitalScopeRefusedException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The hospital check of a staff read, case by case. */
@ExtendWith(MockitoExtension.class)
@DisplayName("A row is read at its own hospital, or under the sharing rule; never because the caller also works there")
class RecordReadScopeTest {

    private static final UUID HOSPITAL_A = UUID.randomUUID();
    private static final UUID HOSPITAL_B = UUID.randomUUID();
    private static final UUID ACTOR = UUID.randomUUID();
    private static final UUID PATIENT = UUID.randomUUID();
    private static final String REACH = "Cross-hospital read on the treatment relationship";

    @Mock private RecordAccessPolicy recordAccessPolicy;
    @Mock private CrossHospitalReachRecorder reachRecorder;
    @Mock private PatientChartAccess patientChartAccess;

    @InjectMocks private RecordReadScope scope;

    @AfterEach
    void clear() {
        HospitalContextHolder.clear();
        RequestContextHolder.resetRequestAttributes();
    }

    /** A clinician who works at A and at B, acting at {@code acting}. */
    private static void worksAtBothActingAt(UUID acting) {
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(ACTOR)
            .activeHospitalId(acting).permittedHospitalIds(Set.of(HOSPITAL_A, HOSPITAL_B)).build());
    }

    @Test
    void theActingHospitalsOwnRowIsReadWithoutAskingTheSharingRule() {
        worksAtBothActingAt(HOSPITAL_B);

        assertThat(scope.admits(HOSPITAL_B, PATIENT, REACH)).isTrue();
        assertThat(scope.admitsOwn(HOSPITAL_B)).isTrue();
        verifyNoInteractions(recordAccessPolicy, reachRecorder);
    }

    @Test
    void workingAtTheOtherHospitalToo_doesNotOpenItsRowWhileActingElsewhere() {
        worksAtBothActingAt(HOSPITAL_B);
        when(recordAccessPolicy.readableHospitalIds(ACTOR, PATIENT, HOSPITAL_B)).thenReturn(Set.of(HOSPITAL_B));

        assertThat(scope.admits(HOSPITAL_A, PATIENT, REACH)).isFalse();
        assertThat(scope.admitsOwn(HOSPITAL_A)).isFalse();
        verifyNoInteractions(reachRecorder);
    }

    @Test
    void theSharingRuleOpensAnotherHospitalsRow_andTheReadIsAccounted() {
        worksAtBothActingAt(HOSPITAL_B);
        when(recordAccessPolicy.readableHospitalIds(ACTOR, PATIENT, HOSPITAL_B))
            .thenReturn(Set.of(HOSPITAL_B, HOSPITAL_A));

        assertThat(scope.admits(HOSPITAL_A, PATIENT, REACH)).isTrue();
        verify(reachRecorder).recordReach(eq(PATIENT), eq(HOSPITAL_B), eq(ACTOR), isNull(),
            eq(Map.of(HOSPITAL_A.toString(), 1L)), eq(REACH));
        // A hospital's own working record is not shared, whatever the rule says of the chart.
        assertThat(scope.admitsOwn(HOSPITAL_A)).isFalse();
    }

    @Test
    void aRowWithNoHospitalOrNoPatientIsNotReadAtAHospital() {
        worksAtBothActingAt(HOSPITAL_B);

        assertThat(scope.admits(null, PATIENT, REACH)).isFalse();
        assertThat(scope.admits(HOSPITAL_A, null, REACH)).isFalse();
        assertThat(scope.admitsOwn(null)).isFalse();
        verifyNoInteractions(recordAccessPolicy, reachRecorder);
    }

    @Test
    void aSuperAdminInGlobalViewReadsEveryRow() {
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(ACTOR).superAdmin(true).build());

        assertThat(scope.admits(HOSPITAL_A, PATIENT, REACH)).isTrue();
        assertThat(scope.admitsOwn(HOSPITAL_A)).isTrue();
        assertThat(scope.requirePatient(PATIENT)).isNull();
        verify(patientChartAccess).require(PATIENT, null);
        verifyNoInteractions(recordAccessPolicy, reachRecorder);
    }

    @Test
    void aCallerOfSeveralHospitalsWhoNamedNoneIsRefused_notReadAcrossAllOfThem() {
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(ACTOR)
            .permittedHospitalIds(Set.of(HOSPITAL_A, HOSPITAL_B)).build());

        assertThatThrownBy(() -> scope.admits(HOSPITAL_A, PATIENT, REACH)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> scope.admitsOwn(HOSPITAL_A)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> scope.requirePatient(PATIENT)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(recordAccessPolicy, reachRecorder, patientChartAccess);
    }

    @Test
    void aPatientOnlyCallerIsRefusedAStaffRead() {
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(ACTOR).patientOwned(true).build());

        assertThatThrownBy(() -> scope.admits(HOSPITAL_A, PATIENT, REACH))
            .isInstanceOf(HospitalScopeRefusedException.class);
    }

    @Test
    void aPatientReadOpensThePatientAtTheActingHospitalFirst() {
        worksAtBothActingAt(HOSPITAL_B);

        assertThat(scope.requirePatient(PATIENT)).isEqualTo(HOSPITAL_B);
        verify(patientChartAccess).require(PATIENT, HOSPITAL_B);

        when(patientChartAccess.require(any(), eq(HOSPITAL_B)))
            .thenThrow(new ResourceNotFoundException("patient.notFound", PATIENT));
        assertThatThrownBy(() -> scope.requirePatient(PATIENT)).isInstanceOf(ResourceNotFoundException.class);
    }
}
