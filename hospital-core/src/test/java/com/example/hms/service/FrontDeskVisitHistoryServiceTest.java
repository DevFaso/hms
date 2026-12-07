package com.example.hms.service;

import com.example.hms.exception.HospitalScopeRefusedException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.payload.dto.FrontDeskVisitDTO;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.security.tenant.ActingScopeResolver;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.SliceImpl;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FrontDeskVisitHistoryServiceTest {
    @Mock ActingScopeResolver scopes;
    @Mock PatientHospitalRegistrationRepository registrations;
    @Mock EncounterRepository encounters;
    @Mock com.example.hms.repository.PatientRepository patients;
    @Mock com.example.hms.security.chart.RestrictedChartGate chartGate;
    @org.mockito.Spy com.example.hms.service.recordaccess.SensitivityClassifierImpl classifier;
    @InjectMocks FrontDeskVisitHistoryService history;
    private final UUID patientId = UUID.randomUUID();
    private final UUID hospitalId = UUID.randomUUID();

    @Test
    void selectedHospitalAndRegistrationBoundTheMetadataQuery() {
        when(scopes.requirePinned()).thenReturn(hospitalId);
        when(registrations.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
        var page = PageRequest.of(2, 25);
        var row = new FrontDeskVisitDTO(UUID.randomUUID(), null, null, null, "Service A");
        when(encounters.findFrontDeskVisitHistory(patientId, hospitalId, page))
            .thenReturn(new SliceImpl<>(List.of(row), page, true));
        var answer = history.read(patientId, 2);
        assertThat(answer.items()).containsExactly(row);
        assertThat(answer.hasNext()).isTrue();
        verify(encounters).findFrontDeskVisitHistory(patientId, hospitalId, page);
    }

    @Test
    void anUnregisteredOrForeignPatientIsRefusedBeforeAnyVisitQuery() {
        when(scopes.requirePinned()).thenReturn(hospitalId);
        assertThatThrownBy(() -> history.read(patientId, 0)).isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(encounters);
    }

    @Test
    void aGlobalOrRefusedScopeCannotBecomeAnUnscopedPatientRead() {
        when(scopes.requirePinned()).thenThrow(new HospitalScopeRefusedException("Select a hospital"));
        assertThatThrownBy(() -> history.read(patientId, 0)).isInstanceOf(HospitalScopeRefusedException.class);
        verifyNoInteractions(registrations, encounters);
    }

    @Test
    void metadataShapeAndControllerGateExcludeClinicalContentAndPatientAccess() throws Exception {
        assertThat(java.util.Arrays.stream(FrontDeskVisitDTO.class.getRecordComponents()).map(c -> c.getName()))
            .containsExactly("id", "occurredAt", "encounterType", "status", "departmentName");
        var method = com.example.hms.controller.FrontDeskVisitHistoryController.class.getMethod("read", UUID.class, int.class);
        assertThat(method.getAnnotation(org.springframework.security.access.prepost.PreAuthorize.class).value())
            .isEqualTo("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST')");
        assertThat(method.getAnnotation(com.example.hms.security.chart.RestrictedChartPolicy.class).value())
            .isEqualTo(com.example.hms.security.chart.RestrictedChartPolicy.Mode.MASK);
    }

    private FrontDeskVisitDTO visit(String department) {
        return new FrontDeskVisitDTO(UUID.randomUUID(), java.time.LocalDateTime.of(2026, 12, 1, 9, 0),
            com.example.hms.enums.EncounterType.CONSULTATION, com.example.hms.enums.EncounterStatus.COMPLETED,
            department);
    }

    private void pageOf(FrontDeskVisitDTO... rows) {
        when(scopes.requirePinned()).thenReturn(hospitalId);
        when(registrations.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
        var page = PageRequest.of(0, 25);
        when(encounters.findFrontDeskVisitHistory(patientId, hospitalId, page))
            .thenReturn(new SliceImpl<>(List.of(rows), page, false));
    }

    private static void assertNeutral(FrontDeskVisitDTO original, FrontDeskVisitDTO shown) {
        assertThat(shown.id()).isEqualTo(original.id());
        assertThat(shown.occurredAt()).isEqualTo(original.occurredAt());
        assertThat(shown.status()).isEqualTo(original.status());
        assertThat(shown.encounterType()).isNull();
        assertThat(shown.departmentName()).isNull();
    }

    @Test
    void aRestrictedChartReadAtTheDeskShowsOnlyWhenAndStatus() {
        var row = visit("Service A");
        pageOf(row);
        when(patients.findChartRestrictedById(patientId)).thenReturn(java.util.Optional.of(true));
        when(chartGate.isSubject()).thenReturn(false); // the receptionist is outside the restriction
        var answer = history.read(patientId, 0);
        assertThat(answer.items()).hasSize(1);
        assertNeutral(row, answer.items().get(0));
    }

    @Test
    void aRestrictedChartReadByAnAdministratorWithoutSessionIsNeutral() {
        var row = visit("Service A");
        pageOf(row);
        when(patients.findChartRestrictedById(patientId)).thenReturn(java.util.Optional.of(true));
        when(chartGate.isSubject()).thenReturn(true);
        when(chartGate.isBlocked(patientId)).thenReturn(true);
        assertNeutral(row, history.read(patientId, 0).items().get(0));
    }

    @Test
    void aRestrictedChartUnderALiveSessionKeepsTheAdministrativeRow() {
        var row = visit("Service A");
        pageOf(row);
        when(patients.findChartRestrictedById(patientId)).thenReturn(java.util.Optional.of(true));
        when(chartGate.isSubject()).thenReturn(true);
        when(chartGate.isBlocked(patientId)).thenReturn(false);
        assertThat(history.read(patientId, 0).items()).containsExactly(row);
    }

    @Test
    void aSensitiveVisitIsNeutralAndAnOrdinaryVisitIsUnchanged() {
        var hiv = visit("Service A");
        var byDepartment = visit("Service B");
        var ordinary = visit("Service C");
        pageOf(hiv, byDepartment, ordinary);
        var sensitiveDepartment = new com.example.hms.model.Department();
        sensitiveDepartment.setDefaultSensitivityCategory(com.example.hms.enums.SensitivityCategory.BEHAVIOURAL_HEALTH);
        when(encounters.findSensitivityInputsByIdIn(List.of(hiv.id(), byDepartment.id(), ordinary.id())))
            .thenReturn(List.of(
                new Object[] {hiv.id(), com.example.hms.enums.SensitivityCategory.HIV, null},
                new Object[] {byDepartment.id(), null, sensitiveDepartment},
                new Object[] {ordinary.id(), null, new com.example.hms.model.Department()}));
        var items = history.read(patientId, 0).items();
        assertNeutral(hiv, items.get(0));
        assertNeutral(byDepartment, items.get(1));
        assertThat(items.get(2)).isEqualTo(ordinary);
    }
}
