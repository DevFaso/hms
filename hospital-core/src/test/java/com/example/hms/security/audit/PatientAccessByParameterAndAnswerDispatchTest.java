package com.example.hms.security.audit;

import com.example.hms.payload.dto.ApiResponseWrapper;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.security.CustomUserDetails;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.BreakGlassService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A read of a patient's record is recorded whichever way the endpoint names
 * the patient: in the path (covered elsewhere), in the {@code patientId}
 * request parameter, or only in the record it returns. Driven through a real
 * dispatch with the interceptor and {@link PatientReadAnswerProbe} wired as
 * the application wires them, and with a break-the-glass service so the read
 * count of an emergency session is checked on the same reads.
 */
@DisplayName("A read is recorded when the patient is named by a request parameter or by the returned record")
class PatientAccessByParameterAndAnswerDispatchTest {

    private static final UUID DOCTOR = UUID.randomUUID();
    private static final UUID PATIENT = UUID.randomUUID();
    private static final UUID OTHER_PATIENT = UUID.randomUUID();

    /** A record that names its patient, as the response DTOs do. */
    public record Prescription(UUID id, UUID patientId, String medicine) { }

    /** A record that names its patient through a nested summary. */
    public record Referral(UUID id, PatientSummary patient) { }

    public record PatientSummary(UUID id, String fullName) { }

    /** A record that names no patient. */
    public record Ward(UUID id, String name) { }

    @RestController
    static class ChartController {
        @GetMapping("/encounters")
        ResponseEntity<Page<String>> encounters(@RequestParam(required = false) UUID patientId) {
            return ResponseEntity.ok(new PageImpl<>(List.of("visit"), PageRequest.of(0, 20), 1));
        }

        @GetMapping("/prescriptions")
        ResponseEntity<List<Prescription>> prescriptions(@RequestParam(required = false) UUID patientId) {
            return ResponseEntity.ok(patientId == null
                ? List.of(rx(PATIENT), rx(OTHER_PATIENT))
                : List.of(rx(patientId)));
        }

        @GetMapping("/lab-orders")
        ResponseEntity<List<String>> noLabOrders(@RequestParam UUID patientId) {
            return ResponseEntity.ok(List.of());
        }

        @GetMapping("/prescriptions/{id}")
        ResponseEntity<Prescription> prescription(@PathVariable UUID id) {
            return ResponseEntity.ok(rx(PATIENT));
        }

        @GetMapping("/lab-results/{id}")
        ResponseEntity<ApiResponseWrapper<Optional<Prescription>>> wrapped(@PathVariable UUID id) {
            return ResponseEntity.ok(ApiResponseWrapper.<Optional<Prescription>>builder()
                .success(true).data(Optional.of(rx(PATIENT))).build());
        }

        @GetMapping("/referrals/{id}")
        Referral referral(@PathVariable UUID id) {
            return new Referral(id, new PatientSummary(PATIENT, "x"));
        }

        @GetMapping("/wards/{id}")
        Ward ward(@PathVariable UUID id) {
            return new Ward(id, "A");
        }

        /** Takes the parameter and answers with another patient's rows. */
        @GetMapping("/consultations")
        List<Prescription> rowsOfAnotherPatient(@RequestParam UUID patientId) {
            return List.of(rx(OTHER_PATIENT), new Prescription(UUID.randomUUID(), null, "x"));
        }

        /** Takes the parameter and answers with rows of two patients. */
        @GetMapping("/admissions")
        List<Prescription> rowsOfTwoPatientsByParameter(@RequestParam UUID patientId) {
            return List.of(rx(patientId), rx(OTHER_PATIENT));
        }

        /** Takes the parameter; its rows name nobody. */
        @GetMapping("/vitals")
        List<String> rowsThatNameNobody(@RequestParam UUID patientId) {
            return List.of("37.2");
        }

        /** Takes the patient in a filter object bound from the query string. */
        @GetMapping("/recalls")
        List<String> byFilterObject(com.example.hms.payload.dto.AuditDispatchPatientFilter filter) {
            return filter.getPatientId() == null ? List.of("everyone") : List.of(filter.getPatientId().toString());
        }

        @GetMapping("/worklist")
        List<Prescription> worklistOfOne() {
            return List.of(rx(PATIENT));
        }

        @PatientAccessAudited(fromAnswer = true)
        @GetMapping("/lab-orders/{id}/specimens")
        List<Prescription> rowsOfOnePatient(@PathVariable UUID id) {
            return List.of(rx(PATIENT), rx(PATIENT));
        }

        @PatientAccessAudited(fromAnswer = true)
        @GetMapping("/mixed/{id}")
        List<Prescription> rowsOfTwoPatients(@PathVariable UUID id) {
            return List.of(rx(PATIENT), rx(OTHER_PATIENT));
        }

        @PatientAccessAudited(skip = true)
        @GetMapping("/break-glass/me")
        ResponseEntity<Prescription> optedOut(@RequestParam UUID patientId) {
            return ResponseEntity.ok(rx(patientId));
        }

        private static Prescription rx(UUID patientId) {
            return new Prescription(UUID.randomUUID(), patientId, "Paracétamol");
        }
    }

    private AuditEventLogService auditService;
    private BreakGlassService breakGlass;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        auditService = mock(AuditEventLogService.class);
        breakGlass = mock(BreakGlassService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<AuditEventLogService> auditProvider = mock(ObjectProvider.class);
        when(auditProvider.getIfAvailable()).thenReturn(auditService);
        @SuppressWarnings("unchecked")
        ObjectProvider<BreakGlassService> breakGlassProvider = mock(ObjectProvider.class);
        when(breakGlassProvider.getIfAvailable()).thenReturn(breakGlass);

        PatientAccessAuditInterceptor interceptor =
            new PatientAccessAuditInterceptor(auditProvider, null, breakGlassProvider, 30, 1000);
        ReflectionTestUtils.setField(interceptor, "enabled", true);

        mockMvc = MockMvcBuilders.standaloneSetup(new ChartController())
            .addInterceptors(interceptor)
            .setControllerAdvice(new PatientReadAnswerProbe())
            .build();

        CustomUserDetails principal = new CustomUserDetails(
            DOCTOR, "dr.kabore", "x", true, List.of(new SimpleGrantedAuthority("ROLE_DOCTOR")));
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("?patientId= on a chart list: recorded against that patient and counted on an emergency session")
    void aListByPatientParameterIsRecordedAndCounted() throws Exception {
        mockMvc.perform(get("/encounters").param("patientId", PATIENT.toString())).andExpect(status().isOk());

        assertThat(emitted().getPatientId()).isEqualTo(PATIENT);
        verify(breakGlass).consumeReadIfLive(eq(PATIENT), eq(DOCTOR), any(), eq("GET /encounters"));
    }

    @Test
    @DisplayName("each read by parameter is counted on the session, also inside the half hour that keeps one access row")
    void everyReadByParameterIsCounted() throws Exception {
        mockMvc.perform(get("/encounters").param("patientId", PATIENT.toString())).andExpect(status().isOk());
        mockMvc.perform(get("/prescriptions").param("patientId", PATIENT.toString())).andExpect(status().isOk());

        verify(breakGlass).consumeReadIfLive(eq(PATIENT), eq(DOCTOR), any(), eq("GET /encounters"));
        verify(breakGlass).consumeReadIfLive(eq(PATIENT), eq(DOCTOR), any(), eq("GET /prescriptions"));
        assertThat(emitted().getPatientId()).isEqualTo(PATIENT);
    }

    @Test
    @DisplayName("a list by parameter that returned nothing, or a parameter that is not an id: nothing")
    void aParameterThatNamesNoReadPatientRecordsNothing() throws Exception {
        mockMvc.perform(get("/lab-orders").param("patientId", PATIENT.toString())).andExpect(status().isOk());
        mockMvc.perform(get("/encounters").param("patientId", "not-an-id")).andExpect(status().isBadRequest());

        verify(auditService, never()).logEvent(any());
        verify(breakGlass, never()).consumeReadIfLive(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a parameter given twice: the patient recorded is the one the handler was given, the first")
    void aParameterGivenTwiceRecordsThePatientTheHandlerRead() throws Exception {
        mockMvc.perform(get("/prescriptions").param("patientId", PATIENT.toString(), OTHER_PATIENT.toString()))
            .andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$[0].patientId").value(PATIENT.toString()));

        assertThat(emitted().getPatientId()).isEqualTo(PATIENT);
    }

    @Test
    @DisplayName("a record read by its own id: recorded against the patient it names, and counted")
    void aRecordIsAttributedToThePatientItNames() throws Exception {
        mockMvc.perform(get("/prescriptions/{id}", UUID.randomUUID())).andExpect(status().isOk());

        assertThat(emitted().getPatientId()).isEqualTo(PATIENT);
        verify(breakGlass).consumeReadIfLive(eq(PATIENT), eq(DOCTOR), any(), eq("GET /prescriptions/{id}"));
    }

    @Test
    @DisplayName("a patientId parameter the handler does not take changes nothing: the record read is the one recorded")
    void aParameterTheHandlerDoesNotTakeIsIgnored() throws Exception {
        mockMvc.perform(get("/prescriptions/{id}", UUID.randomUUID()).param("patientId", OTHER_PATIENT.toString()))
            .andExpect(status().isOk());

        assertThat(emitted().getPatientId()).isEqualTo(PATIENT);
        verify(breakGlass).consumeReadIfLive(eq(PATIENT), eq(DOCTOR), any(), eq("GET /prescriptions/{id}"));
        verify(breakGlass, never()).consumeReadIfLive(eq(OTHER_PATIENT), any(), any(), any());
    }

    @Test
    @DisplayName("an untaken parameter on an endpoint that returns no patient's record records nobody")
    void anUntakenParameterNamesNobody() throws Exception {
        mockMvc.perform(get("/wards/{id}", UUID.randomUUID()).param("patientId", PATIENT.toString()))
            .andExpect(status().isOk());
        mockMvc.perform(get("/worklist").param("patientId", OTHER_PATIENT.toString())).andExpect(status().isOk());

        verify(auditService, never()).logEvent(any());
        verify(breakGlass, never()).consumeReadIfLive(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a taken parameter is checked against the rows: one other patient is the one recorded")
    void theRowsOutrankTheParameter() throws Exception {
        mockMvc.perform(get("/consultations").param("patientId", PATIENT.toString())).andExpect(status().isOk());

        assertThat(emitted().getPatientId()).isEqualTo(OTHER_PATIENT);
        verify(breakGlass).consumeReadIfLive(eq(OTHER_PATIENT), eq(DOCTOR), any(), eq("GET /consultations"));
        verify(breakGlass, never()).consumeReadIfLive(eq(PATIENT), any(), any(), any());
    }

    @Test
    @DisplayName("a taken parameter with rows of two patients records nobody; with rows that name nobody, the parameter")
    void rowsOfSeveralCancelTheParameterAndSilentRowsKeepIt() throws Exception {
        mockMvc.perform(get("/admissions").param("patientId", PATIENT.toString())).andExpect(status().isOk());
        verify(auditService, never()).logEvent(any());
        verify(breakGlass, never()).consumeReadIfLive(any(), any(), any(), any());

        mockMvc.perform(get("/vitals").param("patientId", PATIENT.toString())).andExpect(status().isOk());
        assertThat(emitted().getPatientId()).isEqualTo(PATIENT);
    }

    @Test
    @DisplayName("an id given with surrounding blanks is the id the handler read: recorded and counted")
    void anIdWithSurroundingBlanksIsRecorded() throws Exception {
        mockMvc.perform(get("/vitals").param("patientId", "  " + PATIENT + " ")).andExpect(status().isOk());

        assertThat(emitted().getPatientId()).isEqualTo(PATIENT);
        verify(breakGlass).consumeReadIfLive(eq(PATIENT), eq(DOCTOR), any(), eq("GET /vitals"));
    }

    @Test
    @DisplayName("rows that name their patient are recorded whatever form the taken parameter had")
    void theRowsNameThePatientWhateverTheFormOfTheParameter() throws Exception {
        mockMvc.perform(get("/prescriptions").param("patientId", " " + PATIENT + "  ")).andExpect(status().isOk());

        assertThat(emitted().getPatientId()).isEqualTo(PATIENT);
    }

    @Test
    @DisplayName("a filter object: patientId and its patientId[] form are both the patient the handler read")
    void aFilterObjectBindsThePatient() throws Exception {
        mockMvc.perform(get("/recalls").param("patientId", PATIENT.toString()))
            .andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$[0]").value(PATIENT.toString()));
        assertThat(emitted().getPatientId()).isEqualTo(PATIENT);

        mockMvc.perform(get("/recalls").param("patientId[]", OTHER_PATIENT.toString()))
            .andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$[0]").value(OTHER_PATIENT.toString()));
        verify(breakGlass).consumeReadIfLive(eq(OTHER_PATIENT), eq(DOCTOR), any(), eq("GET /recalls"));
    }

    @Test
    @DisplayName("a @RequestParam is bound from patientId[] too: the patient the handler read is recorded")
    void theArrayFormOfARequestParamIsRecorded() throws Exception {
        // The handler answers that patient's rows only: it was given the id.
        mockMvc.perform(get("/prescriptions").param("patientId[]", PATIENT.toString()))
            .andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$.length()").value(1));
        assertThat(emitted().getPatientId()).isEqualTo(PATIENT);

        mockMvc.perform(get("/encounters").param("patientId[]", OTHER_PATIENT.toString())).andExpect(status().isOk());
        verify(breakGlass).consumeReadIfLive(eq(OTHER_PATIENT), eq(DOCTOR), any(), eq("GET /encounters"));
    }

    @Test
    @DisplayName("a wrapped record, and a record that names its patient through a nested summary")
    void wrappedAndNestedRecordsAreAttributed() throws Exception {
        mockMvc.perform(get("/lab-results/{id}", UUID.randomUUID())).andExpect(status().isOk());
        assertThat(emitted().getPatientId()).isEqualTo(PATIENT);

        mockMvc.perform(get("/referrals/{id}", UUID.randomUUID())).andExpect(status().isOk());
        verify(breakGlass).consumeReadIfLive(eq(PATIENT), eq(DOCTOR), any(), eq("GET /referrals/{id}"));
    }

    @Test
    @DisplayName("a list declared as one patient's rows is recorded against that patient")
    void rowsOfOnePatientAreAttributed() throws Exception {
        mockMvc.perform(get("/lab-orders/{id}/specimens", UUID.randomUUID())).andExpect(status().isOk());

        assertThat(emitted().getPatientId()).isEqualTo(PATIENT);
    }

    @Test
    @DisplayName("a worklist, rows of two patients, a record that names no patient, an opted-out endpoint: nothing")
    void whatIsNotOnePatientsRecordIsNotAttributed() throws Exception {
        mockMvc.perform(get("/worklist")).andExpect(status().isOk());
        mockMvc.perform(get("/prescriptions")).andExpect(status().isOk());
        mockMvc.perform(get("/mixed/{id}", UUID.randomUUID())).andExpect(status().isOk());
        mockMvc.perform(get("/wards/{id}", UUID.randomUUID())).andExpect(status().isOk());
        mockMvc.perform(get("/break-glass/me").param("patientId", PATIENT.toString())).andExpect(status().isOk());

        verify(auditService, never()).logEvent(any());
        verify(breakGlass, never()).consumeReadIfLive(any(), any(), any(), any());
    }

    @Test
    @DisplayName("the patient of an answer: what is read, and what is not")
    void thePatientOfAnAnswer() {
        Prescription mine = new Prescription(UUID.randomUUID(), PATIENT, "x");
        Prescription theirs = new Prescription(UUID.randomUUID(), OTHER_PATIENT, "x");

        assertThat(PatientOfAnswer.of(mine, false)).isEqualTo(PATIENT);
        assertThat(PatientOfAnswer.of(Optional.of(mine), false)).isEqualTo(PATIENT);
        assertThat(PatientOfAnswer.of(new Referral(UUID.randomUUID(), new PatientSummary(PATIENT, "x")), false))
            .isEqualTo(PATIENT);
        assertThat(PatientOfAnswer.of(new PageImpl<>(List.of(mine, mine)), true)).isEqualTo(PATIENT);
        assertThat(PatientOfAnswer.of(new Prescription[] {mine}, true)).isEqualTo(PATIENT);

        assertThat(PatientOfAnswer.of(List.of(mine), false)).as("a list, not declared").isNull();
        assertThat(PatientOfAnswer.of(List.of(mine, theirs), true)).as("two patients").isNull();
        assertThat(PatientOfAnswer.of(List.of(mine, new Ward(UUID.randomUUID(), "A")), true))
            .as("a row that names nobody").isNull();
        assertThat(PatientOfAnswer.of(new Prescription(UUID.randomUUID(), null, "x"), false)).isNull();
        assertThat(PatientOfAnswer.of(new Referral(UUID.randomUUID(), null), false)).isNull();
        assertThat(PatientOfAnswer.of(new Ward(UUID.randomUUID(), "A"), false)).isNull();
        assertThat(PatientOfAnswer.of(java.util.Map.of("patientId", PATIENT), false)).isNull();
        assertThat(PatientOfAnswer.of("text", false)).isNull();
        assertThat(PatientOfAnswer.of(null, true)).isNull();

        assertThat(PatientOfAnswer.ofRows(List.of(mine, mine))).isEqualTo(PATIENT);
        assertThat(PatientOfAnswer.ofRows(List.of(mine, new Prescription(UUID.randomUUID(), null, "x"))))
            .as("a row without a patient is passed over").isEqualTo(PATIENT);
        assertThat(PatientOfAnswer.ofRows(new PageImpl<>(List.of(mine, theirs))))
            .isSameAs(PatientOfAnswer.SEVERAL_PATIENTS);
        assertThat(PatientOfAnswer.ofRows(List.of("x"))).as("rows that name nobody").isNull();
        assertThat(PatientOfAnswer.ofRows(mine)).as("not a list").isNull();

        assertThat(PatientOfAnswer.namesPatient(Prescription.class)).isTrue();
        assertThat(PatientOfAnswer.namesPatient(Referral.class)).isTrue();
        assertThat(PatientOfAnswer.namesPatient(Ward.class)).isFalse();
        assertThat(PatientOfAnswer.namesPatient(String.class)).isFalse();
    }

    private AuditEventRequestDTO emitted() {
        ArgumentCaptor<AuditEventRequestDTO> captor = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditService).logEvent(captor.capture());
        return captor.getValue();
    }
}
