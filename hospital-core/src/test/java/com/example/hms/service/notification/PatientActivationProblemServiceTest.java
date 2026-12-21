package com.example.hms.service.notification;

import com.example.hms.controller.PatientActivationProblemController;
import com.example.hms.exception.HospitalScopeRefusedException;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.notification.PatientActivationProblemPageDTO;
import com.example.hms.repository.ActivationDeliveryStateRepository;
import com.example.hms.repository.ActivationDeliveryStateRepository.PatientActivationProblem;
import com.example.hms.repository.PatientRepository;
import com.example.hms.security.tenant.ActingScopeResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * QA R115-P3-02: the hospital's undelivered patient activation messages, read for the patient notifications page.
 * The caller's pinned hospital and nothing else; the answer never carries the activation code or a contact.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("undelivered patient activation messages: the administrators' list (R115-P3-02)")
class PatientActivationProblemServiceTest {

    @Mock private ActivationDeliveryStateRepository deliveries;
    @Mock private PatientRepository patientRepository;
    @Mock private ActingScopeResolver actingScopeResolver;

    private PatientActivationProblemService service;
    private final UUID hospitalId = UUID.randomUUID();
    private final UUID patientId = UUID.randomUUID();
    private final UUID deliveryId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new PatientActivationProblemService(deliveries, patientRepository, actingScopeResolver);
    }

    private PatientActivationProblem row() {
        PatientActivationProblem row = mock(PatientActivationProblem.class);
        when(row.getDeliveryId()).thenReturn(deliveryId);
        when(row.getPatientId()).thenReturn(patientId);
        when(row.getChannel()).thenReturn("SMS");
        when(row.getOutcome()).thenReturn("FAILED");
        when(row.getReasonCode()).thenReturn("PROVIDER_UNREACHABLE");
        when(row.getAttemptedAt()).thenReturn(LocalDateTime.of(2026, 12, 21, 18, 50));
        when(row.getAttemptCount()).thenReturn(2);
        return row;
    }

    private void oneProblem() {
        when(actingScopeResolver.requirePinned()).thenReturn(hospitalId);
        List<PatientActivationProblem> rows = List.of(row());
        when(deliveries.findPatientActivationProblems(eq(hospitalId), any(Pageable.class)))
            // A full first page of one row, seven in all (PageImpl trusts the total only of a full page).
            .thenReturn(new PageImpl<>(rows, PageRequest.of(0, 1), 7));
        Patient patient = new Patient();
        patient.setId(patientId);
        patient.setFirstName("Fictional");
        patient.setLastName("Patient");
        when(patientRepository.findAllById(any())).thenReturn(List.of(patient));
    }

    @Test
    @DisplayName("lists the pinned hospital's rows with the patient, the channel, the reason and the time")
    void listsThePinnedHospital() {
        oneProblem();

        PatientActivationProblemPageDTO page = service.list();

        assertThat(page.getTotalElements()).isEqualTo(7);
        assertThat(page.getContent()).singleElement().satisfies(dto -> {
            assertThat(dto.getId()).isEqualTo(deliveryId);
            assertThat(dto.getPatientId()).isEqualTo(patientId);
            assertThat(dto.getPatientName()).contains("Fictional");
            assertThat(dto.getChannel()).isEqualTo("SMS");
            assertThat(dto.getOutcome()).isEqualTo("FAILED");
            assertThat(dto.getReasonCode()).isEqualTo("PROVIDER_UNREACHABLE");
            assertThat(dto.getAttemptedAt()).isEqualTo(LocalDateTime.of(2026, 12, 21, 18, 50));
            assertThat(dto.getAttemptCount()).isEqualTo(2);
        });
        // The hospital comes from the request's scope, never from a parameter.
        verify(deliveries).findPatientActivationProblems(eq(hospitalId), any(Pageable.class));
    }

    @Test
    @DisplayName("a caller with no single hospital (global view, or one refused) reads nothing")
    void needsOneHospital() {
        when(actingScopeResolver.requirePinned())
            .thenThrow(new HospitalScopeRefusedException("Select a hospital"));

        assertThatThrownBy(() -> service.list()).isInstanceOf(HospitalScopeRefusedException.class);

        verifyNoInteractions(deliveries, patientRepository);
    }

    @Test
    @DisplayName("review of #1752: a super-admin who selected another hospital reads that one, never this hospital's rows")
    void aSuperAdminPinnedElsewhereReadsOnlyTheirSelection() {
        UUID selected = UUID.randomUUID();
        when(actingScopeResolver.requirePinned()).thenReturn(selected);
        when(deliveries.findPatientActivationProblems(eq(selected), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of()));

        assertThat(service.list().getContent()).isEmpty();
        verify(deliveries, never()).findPatientActivationProblems(eq(hospitalId), any(Pageable.class));
    }

    @Test
    @DisplayName("an empty list reads no patient")
    void emptyList() {
        when(actingScopeResolver.requirePinned()).thenReturn(hospitalId);
        when(deliveries.findPatientActivationProblems(eq(hospitalId), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, PatientActivationProblemService.MAX_ROWS), 0));

        assertThat(service.list().getContent()).isEmpty();

        verify(patientRepository, never()).findAllById(any());
    }

    @Test
    @DisplayName("over HTTP: only the listed fields, no code, no contact, not cached")
    void theAnswerCarriesNoCodeAndNoContact() throws Exception {
        oneProblem();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new PatientActivationProblemController(service)).build();

        mvc.perform(get("/patient-notification-deliveries/activation-problems"))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
            .andExpect(jsonPath("$.data.totalElements").value(7))
            .andExpect(jsonPath("$.data.content[0].patientId").value(patientId.toString()))
            .andExpect(jsonPath("$.data.content[0].reasonCode").value("PROVIDER_UNREACHABLE"))
            .andExpect(jsonPath("$.data.content[0].*", org.hamcrest.Matchers.hasSize(8)))
            .andExpect(jsonPath("$.data.content[0].target").doesNotExist())
            .andExpect(jsonPath("$.data.content[0].confirmationCode").doesNotExist())
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("+226"))));
    }

    @Test
    @DisplayName("the endpoint answers the same administrators as the patient notifications page")
    void sameRolesAsThePage() throws Exception {
        PreAuthorize rule = PatientActivationProblemController.class.getMethod("list")
            .getAnnotation(PreAuthorize.class);

        assertThat(rule).isNotNull();
        assertThat(rule.value()).isEqualTo("hasAnyRole('HOSPITAL_ADMIN', 'SUPER_ADMIN')");
    }
}
