package com.example.hms.controller;

import com.example.hms.model.Notification;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.payload.dto.PatientVitalSignResponseDTO;
import com.example.hms.payload.dto.discharge.DischargeSummaryResponseDTO;
import com.example.hms.payload.dto.portal.AccessLogEntryDTO;
import com.example.hms.payload.dto.portal.CancelAppointmentRequestDTO;
import com.example.hms.payload.dto.portal.CareTeamDTO;
import com.example.hms.payload.dto.portal.HomeVitalReadingDTO;
import com.example.hms.payload.dto.portal.MedicationRefillRequestDTO;
import com.example.hms.payload.dto.portal.MedicationRefillResponseDTO;
import com.example.hms.payload.dto.portal.PortalBookAppointmentRequestDTO;
import com.example.hms.payload.dto.portal.RescheduleAppointmentRequestDTO;
import com.example.hms.payload.dto.pro.ProInstrumentViewDTO;
import com.example.hms.payload.dto.pro.ProResponseCreateDTO;
import com.example.hms.payload.dto.pro.ProSelfReportDTO;
import com.example.hms.repository.NotificationPreferenceRepository;
import com.example.hms.repository.NotificationRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.provider.ProviderCallerResolver;
import com.example.hms.service.NotificationService.ReadOutcome;
import com.example.hms.service.NotificationService;
import com.example.hms.service.NotificationServiceImpl;
import com.example.hms.service.PatientDocumentService;
import com.example.hms.service.PatientPortalService;
import com.example.hms.service.pharmacy.PharmacyClaimService;
import com.example.hms.service.pharmacy.PharmacyPaymentService;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Controller-level tests for Phase 2 patient portal endpoints.
 * Tests HTTP method, path, status codes, JSON response structure, and service delegation.
 */
@WebMvcTest(
    controllers = PatientPortalController.class,
    excludeFilters = @ComponentScan.Filter(
        type = FilterType.REGEX,
        pattern = "com\\.example\\.hms\\.security\\..*"
    )
)
@AutoConfigureMockMvc(addFilters = false)
@Import(PatientPortalControllerPhase2Test.TestConfig.class)
@SuppressWarnings({"java:S100", "java:S1192"})
class PatientPortalControllerPhase2Test {

    @TestConfiguration
    static class TestConfig {
        @Bean
        public PatientPortalService patientPortalService() {
            return mock(PatientPortalService.class);
        }

        @Bean
        public PatientDocumentService patientDocumentService() {
            return mock(PatientDocumentService.class);
        }

        @Bean
        public NotificationService notificationService() {
            return mock(NotificationService.class);
        }

        @Bean
        public PharmacyPaymentService pharmacyPaymentService() {
            return mock(PharmacyPaymentService.class);
        }

        @Bean
        public PharmacyClaimService pharmacyClaimService() {
            return mock(PharmacyClaimService.class);
        }

        @Bean
        public com.example.hms.service.pharmacy.PrescriptionCopyPdfService prescriptionCopyPdfService() {
            return mock(com.example.hms.service.pharmacy.PrescriptionCopyPdfService.class);
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private PatientPortalService portalService;
    @Autowired private com.example.hms.service.pharmacy.PrescriptionCopyPdfService prescriptionCopyPdfService;

    private ObjectMapper objectMapper;
    private Authentication auth;

    @BeforeEach
    void setUp() {
        reset(portalService);
        objectMapper = new ObjectMapper();

        auth = new UsernamePasswordAuthenticationToken(
                "patient.jane", "password",
                List.of(new SimpleGrantedAuthority("ROLE_PATIENT")));
    }

    @Test
    @DisplayName("QA D966: the patient downloads the printed copy of their own prescription, as a PDF")
    void printedCopyIsServedForTheCallersOwnPatient() throws Exception {
        UUID patientId = UUID.randomUUID();
        UUID prescriptionId = UUID.randomUUID();
        byte[] pdf = "%PDF-1.4 copy".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        when(portalService.resolvePatientId(any(Authentication.class))).thenReturn(patientId);
        when(prescriptionCopyPdfService.copyForPatient(prescriptionId, patientId)).thenReturn(pdf);

        mockMvc.perform(get("/me/patient/prescriptions/" + prescriptionId + "/printed-copy").principal(auth))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .contentType(MediaType.APPLICATION_PDF))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().bytes(pdf))
            // QA D1443: a readable name, with no database id.
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string(
                org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                org.hamcrest.Matchers.allOf(org.hamcrest.Matchers.containsString("ordonnance.pdf"),
                    org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(prescriptionId.toString())))));
    }

    /**
     * Review of #1789: a take-home prescription reaches its patient as takeHome: true, and the workflow flags
     * the patient does not get are absent from the JSON, never sent as a default false.
     */
    @Test
    @DisplayName("GET /me/patient/prescriptions sends the real takeHome and no defaulted workflow flag")
    void myPrescriptions_sendTheRealFlagsAndNoDefaults() throws Exception {
        com.example.hms.payload.dto.PrescriptionResponseDTO staff = com.example.hms.payload.dto.PrescriptionResponseDTO
                .builder()
                .id(UUID.randomUUID())
                .medicationName("Amoxicilline")
                .takeHome(true)
                .controlledSubstance(true)
                .asNeeded(true)
                .requiresCosign(true)
                .awaitingPhysicianSignature(true)
                .requiresPharmacistVerification(true)
                .smsSensitive(true)
                .frequencyUnread(true)
                .routeFormMismatch(true)
                .patientPhone("+10000000000")
                .build();
        when(portalService.getMyPrescriptions(any(Authentication.class), any(Locale.class)))
                .thenReturn(List.of(com.example.hms.service.support.PatientSafeView.prescription(staff)));

        org.springframework.test.web.servlet.ResultActions answer = mockMvc
                .perform(get("/me/patient/prescriptions").principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].medicationName").value("Amoxicilline"))
                .andExpect(jsonPath("$.data[0].takeHome").value(true))
                .andExpect(jsonPath("$.data[0].controlledSubstance").value(true))
                .andExpect(jsonPath("$.data[0].asNeeded").value(true));
        for (String withheld : List.of("requiresCosign", "awaitingPhysicianSignature",
                "requiresPharmacistVerification", "smsSensitive", "frequencyUnread", "routeFormMismatch",
                "patientPhone", "patientEmail", "staffId")) {
            answer.andExpect(jsonPath("$.data[0]." + withheld).doesNotExist());
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // QA R117-R-02: the appointment answers carry only what the patient screens show
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("the patient's and the proxy's appointment answers")
    class PatientAppointmentView {

        private AppointmentResponseDTO staffAppointment(UUID id) {
            return AppointmentResponseDTO.builder()
                    .id(id)
                    .staffName("Dr Exemple")
                    .staffUserId(UUID.randomUUID())
                    .staffId(UUID.randomUUID())
                    .staffEmail("staff@example.org")
                    .patientPhone("+10000000000")
                    .patientEmail("patient@example.org")
                    .createdById(UUID.randomUUID())
                    .createdByName("Agent Exemple")
                    .notes("note de l'accueil")
                    .statusReason("motif interne")
                    .overbookReason("motif de surbooking")
                    .needsReassignment(true)
                    .reason("Consultation")
                    .departmentName("Médecine générale")
                    .hospitalName("Hôpital Exemple")
                    .appointmentDate(java.time.LocalDate.of(2027, 1, 12))
                    .startTime(java.time.LocalTime.of(9, 0))
                    .build();
        }

        private void expectThePatientView(org.springframework.test.web.servlet.ResultActions answer, String row,
                                          UUID id) throws Exception {
            for (String withheld : List.of("notes", "statusReason", "overbookReason", "staffEmail", "staffId",
                    "patientPhone", "patientEmail", "createdById", "createdByName", "needsReassignment",
                    "reassignmentFlaggedAt", "checkedInAt", "treatmentId", "updatedAt")) {
                answer.andExpect(jsonPath(row + "." + withheld).doesNotExist());
            }
            answer.andExpect(jsonPath(row + ".id").value(id.toString()))
                    .andExpect(jsonPath(row + ".staffName").value("Dr Exemple"))
                    .andExpect(jsonPath(row + ".staffUserId").exists())
                    .andExpect(jsonPath(row + ".reason").value("Consultation"))
                    .andExpect(jsonPath(row + ".departmentName").value("Médecine générale"))
                    .andExpect(jsonPath(row + ".hospitalName").value("Hôpital Exemple"))
                    .andExpect(jsonPath(row + ".appointmentDate").value("2027-01-12"))
                    .andExpect(jsonPath(row + ".startTime").exists());
        }

        @Test
        @DisplayName("GET /me/patient/appointments answers with the patient's fields only")
        void myAppointments() throws Exception {
            UUID id = UUID.randomUUID();
            when(portalService.getMyAppointments(any(Authentication.class), any(Locale.class)))
                    .thenReturn(List.of(staffAppointment(id)));

            expectThePatientView(mockMvc.perform(get("/me/patient/appointments").principal(auth))
                    .andExpect(status().isOk()), "$.data[0]", id);
        }

        @Test
        @DisplayName("GET /me/patient/proxy-access/{patientId}/appointments answers with the patient's fields only")
        void proxyAppointments() throws Exception {
            UUID id = UUID.randomUUID();
            UUID patientId = UUID.randomUUID();
            when(portalService.getProxyAppointments(any(Authentication.class), eq(patientId), any(Locale.class)))
                    .thenReturn(List.of(staffAppointment(id)));

            expectThePatientView(mockMvc.perform(get("/me/patient/proxy-access/{patientId}/appointments", patientId)
                    .principal(auth)).andExpect(status().isOk()), "$.data[0]", id);
        }

        @Test
        @DisplayName("PUT /me/patient/appointments/cancel answers with the patient's fields only")
        void cancelledAppointment() throws Exception {
            UUID id = UUID.randomUUID();
            when(portalService.cancelMyAppointment(any(Authentication.class),
                    any(CancelAppointmentRequestDTO.class), any(Locale.class)))
                    .thenReturn(staffAppointment(id));

            expectThePatientView(mockMvc.perform(put("/me/patient/appointments/cancel")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(CancelAppointmentRequestDTO.builder()
                            .appointmentId(id).reason("Empêchement").build()))
                    .principal(auth)).andExpect(status().isOk()), "$.data", id);
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Cancel Appointment
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("PUT /me/patient/appointments/cancel")
    class CancelAppointment {

        @Test
        @DisplayName("should return 200 with cancelled appointment")
        void cancelAppointment_success() throws Exception {
            UUID apptId = UUID.randomUUID();
            CancelAppointmentRequestDTO dto = CancelAppointmentRequestDTO.builder()
                    .appointmentId(apptId)
                    .reason("Schedule conflict")
                    .build();

            AppointmentResponseDTO response = AppointmentResponseDTO.builder()
                    .id(apptId)
                    .build();

            when(portalService.cancelMyAppointment(any(Authentication.class),
                    any(CancelAppointmentRequestDTO.class), any(Locale.class)))
                    .thenReturn(response);

            mockMvc.perform(put("/me/patient/appointments/cancel")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(dto))
                            .principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.id").value(apptId.toString()));

            verify(portalService).cancelMyAppointment(any(), any(CancelAppointmentRequestDTO.class), any());
        }

        @Test
        @DisplayName("should return 400 when appointmentId is missing")
        void cancelAppointment_missingId_returns400() throws Exception {
            CancelAppointmentRequestDTO dto = CancelAppointmentRequestDTO.builder()
                    .reason("Just reason, no ID")
                    .build();

            mockMvc.perform(put("/me/patient/appointments/cancel")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(dto))
                            .principal(auth))
                    .andExpect(status().isBadRequest());
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Reschedule Appointment
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("PUT /me/patient/appointments/reschedule")
    class RescheduleAppointment {

        @Test
        @DisplayName("should return 200 with rescheduled appointment")
        void rescheduleAppointment_success() throws Exception {
            UUID apptId = UUID.randomUUID();
            // Relative date: a fixed "future" date rots into the past and turns
            // the request into a 400 once the calendar catches up.
            LocalDate newDate = LocalDate.now().plusDays(30);
            RescheduleAppointmentRequestDTO dto = RescheduleAppointmentRequestDTO.builder()
                    .appointmentId(apptId)
                    .newDate(newDate)
                    .newStartTime(LocalTime.of(10, 0))
                    .newEndTime(LocalTime.of(10, 30))
                    .reason("Need different time")
                    .build();

            AppointmentResponseDTO response = AppointmentResponseDTO.builder()
                    .id(apptId)
                    .appointmentDate(newDate)
                    .startTime(LocalTime.of(10, 0))
                    .endTime(LocalTime.of(10, 30))
                    .build();

            when(portalService.rescheduleMyAppointment(any(Authentication.class),
                    any(RescheduleAppointmentRequestDTO.class), any(Locale.class)))
                    .thenReturn(response);

            mockMvc.perform(put("/me/patient/appointments/reschedule")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(dto))
                            .principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.id").value(apptId.toString()));
        }

        @Test
        @DisplayName("should return 400 when required fields missing")
        void reschedule_missingFields_returns400() throws Exception {
            // appointmentId and newDate are required
            RescheduleAppointmentRequestDTO dto = RescheduleAppointmentRequestDTO.builder()
                    .reason("No ids")
                    .build();

            mockMvc.perform(put("/me/patient/appointments/reschedule")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(dto))
                            .principal(auth))
                    .andExpect(status().isBadRequest());
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Record Home Vital
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("POST /me/patient/vitals")
    class RecordHomeVital {

        @Test
        @DisplayName("should return 201 with recorded vital")
        void recordVital_success() throws Exception {
            HomeVitalReadingDTO dto = HomeVitalReadingDTO.builder()
                    .systolicBpMmHg(120)
                    .diastolicBpMmHg(80)
                    .heartRateBpm(72)
                    .notes("Morning check")
                    .build();

            PatientVitalSignResponseDTO response = new PatientVitalSignResponseDTO();
            when(portalService.recordHomeVital(any(Authentication.class),
                    any(HomeVitalReadingDTO.class)))
                    .thenReturn(response);

            mockMvc.perform(post("/me/patient/vitals")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(dto))
                            .principal(auth))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.success").value(true));
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Request Medication Refill
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("GET /me/patient/vitals/history (QA D1379)")
    class MyVitalsHistory {

        @Test
        @DisplayName("answers one page of the history with the total of every record")
        void pagesTheHistoryWithTheTotal() throws Exception {
            com.example.hms.payload.dto.PatientVitalSignResponseDTO record =
                com.example.hms.payload.dto.PatientVitalSignResponseDTO.builder().id(UUID.randomUUID()).build();
            when(portalService.getMyVitalsPage(any(Authentication.class), eq(2), eq(10)))
                .thenReturn(new PageImpl<>(List.of(record), org.springframework.data.domain.PageRequest.of(2, 10), 45));

            mockMvc.perform(get("/me/patient/vitals/history").param("page", "2").param("size", "10").principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(45))
                .andExpect(jsonPath("$.data.number").value(2))
                .andExpect(jsonPath("$.data.content", hasSize(1)));
        }
    }

    @Nested
    @DisplayName("POST /me/patient/refills")
    class RequestMedicationRefill {

        @Test
        @DisplayName("should return 201 with refill response")
        void requestRefill_success() throws Exception {
            UUID prescriptionId = UUID.randomUUID();
            MedicationRefillRequestDTO dto = MedicationRefillRequestDTO.builder()
                    .prescriptionId(prescriptionId)
                    .preferredPharmacy("CVS")
                    .notes("Running low")
                    .build();

            MedicationRefillResponseDTO response = MedicationRefillResponseDTO.builder()
                    .id(UUID.randomUUID())
                    .prescriptionId(prescriptionId)
                    .medicationName("Metformin 500mg")
                    .status("REQUESTED")
                    .build();

            when(portalService.requestMedicationRefill(any(Authentication.class),
                    any(MedicationRefillRequestDTO.class)))
                    .thenReturn(response);

            mockMvc.perform(post("/me/patient/refills")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(dto))
                            .principal(auth))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.data.status").value("REQUESTED"))
                    .andExpect(jsonPath("$.data.medicationName").value("Metformin 500mg"));
        }

        @Test
        @DisplayName("should return 400 when prescriptionId missing")
        void requestRefill_missingPrescription_returns400() throws Exception {
            MedicationRefillRequestDTO dto = MedicationRefillRequestDTO.builder()
                    .notes("No prescription ID")
                    .build();

            mockMvc.perform(post("/me/patient/refills")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(dto))
                            .principal(auth))
                    .andExpect(status().isBadRequest());
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Get My Refills
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("GET /me/patient/refills")
    class GetMyRefills {

        @Test
        @DisplayName("should return 200 with paged refills")
        void getRefills_success() throws Exception {
            MedicationRefillResponseDTO refill = MedicationRefillResponseDTO.builder()
                    .id(UUID.randomUUID())
                    .status("REQUESTED")
                    .medicationName("Aspirin")
                    .build();

            Page<MedicationRefillResponseDTO> page =
                    new PageImpl<>(List.of(refill));

            when(portalService.getMyRefills(any(Authentication.class), any(Pageable.class)))
                    .thenReturn(page);

            mockMvc.perform(get("/me/patient/refills")
                            .principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.content", hasSize(1)))
                    .andExpect(jsonPath("$.data.content[0].medicationName").value("Aspirin"));
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Cancel Refill
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("PUT /me/patient/refills/{refillId}/cancel")
    class CancelRefill {

        @Test
        @DisplayName("should return 200 with cancelled refill")
        void cancelRefill_success() throws Exception {
            UUID refillId = UUID.randomUUID();
            MedicationRefillResponseDTO response = MedicationRefillResponseDTO.builder()
                    .id(refillId)
                    .status("CANCELLED")
                    .build();

            when(portalService.cancelMyRefill(any(Authentication.class), eq(refillId)))
                    .thenReturn(response);

            mockMvc.perform(put("/me/patient/refills/{refillId}/cancel", refillId)
                            .principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("CANCELLED"));
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // After-Visit Summaries
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("GET /me/patient/notifications in the reader's language (QA D665)")
    class NotificationsInTheReaderLanguage {

        @Autowired private NotificationService notificationService;

        @org.junit.jupiter.params.ParameterizedTest(name = "Accept-Language {0}")
        @org.junit.jupiter.params.provider.CsvSource({"fr", "es", "en"})
        @DisplayName("a patient notification written once is read in fr, es and en")
        void patientReadsInTheirLanguage(String language) throws Exception {
            org.springframework.context.MessageSource messages = com.example.hms.i18n.TestMessageSources.bundles();
            NotificationRepository repository = mock(NotificationRepository.class);
            when(repository.save(any(Notification.class))).thenAnswer(invocation -> invocation.getArgument(0));
            @SuppressWarnings("unchecked")
            ObjectProvider<ProviderCallerResolver> noResolver = mock(ObjectProvider.class);
            NotificationService real = new NotificationServiceImpl(repository,
                mock(NotificationWebSocketController.class), mock(NotificationPreferenceRepository.class),
                mock(UserRepository.class), noResolver,
                new com.example.hms.service.i18n.NotificationLocalizer(messages),
                new com.example.hms.service.notification.ConsentRecorderLabels(mock(UserRepository.class)),
                mock(com.example.hms.repository.PatientRepository.class), mock(com.example.hms.service.AuditEventLogService.class));
            Notification row = real.createNotification("breakGlass.patient.optOutOverridden",
                new Object[]{"Hôpital B"}, "patient.jane", "BREAK_GLASS_OPT_OUT_OVERRIDE");
            when(notificationService.getNotificationsForUser(eq("patient.jane"), any(), any(), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(row),
                    org.springframework.data.domain.PageRequest.of(0, 20), 1));
            when(notificationService.localize(any(), any()))
                .thenAnswer(invocation -> real.localize(invocation.getArgument(0), invocation.getArgument(1)));
            Locale locale = Locale.of(language);

            mockMvc.perform(get("/me/patient/notifications").header("Accept-Language", language).principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.content[0].message").value(messages.getMessage(
                        "breakGlass.patient.optOutOverridden", new Object[]{"Hôpital B"}, locale)));
            assertThat(row.getMessage()).isEqualTo(messages.getMessage(
                "breakGlass.patient.optOutOverridden", new Object[]{"Hôpital B"}, Locale.FRENCH));
        }
    }

    @Nested
    @DisplayName("PUT /me/patient/notifications/{notificationId}/read")
    class MarkNotificationRead {

        @Autowired private NotificationService notificationService;

        @Test
        @DisplayName("the caller's own notification: 200")
        void ownNotificationIsMarked() throws Exception {
            UUID id = UUID.randomUUID();
            when(notificationService.markAsRead(eq(id), any(), eq(false))).thenReturn(ReadOutcome.MARKED);

            mockMvc.perform(put("/me/patient/notifications/{notificationId}/read", id).principal(auth))
                    .andExpect(status().isOk());
        }

        @Test
        @DisplayName("someone else's or an unknown notification: the same 404")
        void foreignOrUnknownNotificationIsNotFound() throws Exception {
            UUID foreign = UUID.randomUUID();
            UUID unknown = UUID.randomUUID();
            when(notificationService.markAsRead(eq(foreign), any(), eq(false))).thenReturn(ReadOutcome.NOT_FOUND);
            when(notificationService.markAsRead(eq(unknown), any(), eq(false))).thenReturn(ReadOutcome.NOT_FOUND);

            String asForeign = mockMvc.perform(put("/me/patient/notifications/{notificationId}/read", foreign)
                            .principal(auth))
                    .andExpect(status().isNotFound())
                    .andReturn().getResponse().getContentAsString();
            String asUnknown = mockMvc.perform(put("/me/patient/notifications/{notificationId}/read", unknown)
                            .principal(auth))
                    .andExpect(status().isNotFound())
                    .andReturn().getResponse().getContentAsString();
            assertThat(normalise(asForeign, foreign))
                .isEqualTo(normalise(asUnknown, unknown));
        }

        @Test
        @DisplayName("a broadcast (no recipient): 200 as always, and left unread (its one flag is everyone's)")
        void broadcastIsNotMarked() throws Exception {
            UUID id = UUID.randomUUID();
            NotificationRepository repository = mock(NotificationRepository.class);
            Notification broadcast = Notification.builder().id(id).message("announcement").read(false).build();
            when(repository.findById(id)).thenReturn(Optional.of(broadcast));
            @SuppressWarnings("unchecked")
            ObjectProvider<ProviderCallerResolver> noResolver = mock(ObjectProvider.class);
            NotificationService real = new NotificationServiceImpl(repository,
                mock(NotificationWebSocketController.class), mock(NotificationPreferenceRepository.class),
                mock(UserRepository.class), noResolver, new com.example.hms.service.i18n.NotificationLocalizer(com.example.hms.i18n.TestMessageSources.bundles()),
                new com.example.hms.service.notification.ConsentRecorderLabels(mock(UserRepository.class)),
                mock(com.example.hms.repository.PatientRepository.class), mock(com.example.hms.service.AuditEventLogService.class));
            when(notificationService.markAsRead(eq(id), any(), eq(false)))
                .thenAnswer(invocation -> real.markAsRead(id, invocation.getArgument(1), invocation.getArgument(2)));

            mockMvc.perform(put("/me/patient/notifications/{notificationId}/read", id).principal(auth))
                    .andExpect(status().isOk());
            assertThat(broadcast.isRead()).isFalse();
        }

        private String normalise(String body, UUID id) {
            return body.replace(id.toString(), "<id>").replaceAll("\"timestamp\":\"[^\"]*\"", "");
        }
    }

    @Nested
    @DisplayName("GET /me/patient/after-visit-summaries")
    class AfterVisitSummaries {

        @Test
        @DisplayName("should return 200 with summaries list")
        void getAfterVisitSummaries_success() throws Exception {
            DischargeSummaryResponseDTO summary = new DischargeSummaryResponseDTO();

            when(portalService.getMyAfterVisitSummaries(any(Authentication.class), any(Locale.class)))
                    .thenReturn(List.of(summary));

            mockMvc.perform(get("/me/patient/after-visit-summaries")
                            .principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data", hasSize(1)));
        }

        @Test
        @DisplayName("should return 200 with empty list when none exist")
        void getAfterVisitSummaries_empty() throws Exception {
            when(portalService.getMyAfterVisitSummaries(any(Authentication.class), any(Locale.class)))
                    .thenReturn(List.of());

            mockMvc.perform(get("/me/patient/after-visit-summaries")
                            .principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data", hasSize(0)));
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Care Team
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("GET /me/patient/care-team")
    class CareTeam {

        @Test
        @DisplayName("should return 200 with care team")
        void getCareTeam_success() throws Exception {
            CareTeamDTO.PrimaryCareEntry entry = CareTeamDTO.PrimaryCareEntry.builder()
                    .doctorDisplay("Dr. Smith")
                    .current(true)
                    .startDate(LocalDate.of(2025, 1, 1))
                    .build();

            CareTeamDTO careTeam = CareTeamDTO.builder()
                    .primaryCare(entry)
                    .primaryCareHistory(List.of(entry))
                    .build();

            when(portalService.getMyCareTeam(any(Authentication.class)))
                    .thenReturn(careTeam);

            mockMvc.perform(get("/me/patient/care-team")
                            .principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.primaryCare.doctorDisplay").value("Dr. Smith"))
                    .andExpect(jsonPath("$.data.primaryCareHistory", hasSize(1)));
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Access Log
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("GET /me/patient/access-log")
    class AccessLog {

        @Test
        @DisplayName("should return 200 with paged access log entries")
        void getAccessLog_success() throws Exception {
            AccessLogEntryDTO logEntry = AccessLogEntryDTO.builder()
                    .actor("nurse.mary")
                    .eventType("VIEW")
                    .entityType("PATIENT")
                    .description("Viewed vitals")
                    .status("SUCCESS")
                    .timestamp(LocalDateTime.of(2026, 2, 10, 14, 30))
                    .build();

            Page<AccessLogEntryDTO> page = new PageImpl<>(List.of(logEntry));

            when(portalService.getMyAccessLog(any(Authentication.class), any(Pageable.class)))
                    .thenReturn(page);

            mockMvc.perform(get("/me/patient/access-log")
                            .principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.content", hasSize(1)))
                    .andExpect(jsonPath("$.data.content[0].actor").value("nurse.mary"))
                    .andExpect(jsonPath("$.data.content[0].eventType").value("VIEW"));
        }

        @Test
        @DisplayName("should support custom pagination parameters")
        void getAccessLog_withPagination() throws Exception {
            when(portalService.getMyAccessLog(any(Authentication.class), any(Pageable.class)))
                    .thenReturn(Page.empty());

            mockMvc.perform(get("/me/patient/access-log")
                            .param("page", "2")
                            .param("size", "5")
                            .principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.content", hasSize(0)));
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Schedule Own Appointment (Self-Booking)
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("POST /me/patient/appointments")
    class ScheduleAppointment {

        @Test
        @DisplayName("should return 201 when appointment is created")
        void scheduleAppointment_success() throws Exception {
            UUID apptId = UUID.randomUUID();
            AppointmentResponseDTO response = AppointmentResponseDTO.builder()
                    .id(apptId).build();

            when(portalService.scheduleMyAppointment(any(Authentication.class),
                    any(PortalBookAppointmentRequestDTO.class), any(Locale.class)))
                    .thenReturn(response);

            PortalBookAppointmentRequestDTO dto = PortalBookAppointmentRequestDTO.builder()
                    .hospitalId(UUID.randomUUID())
                    .departmentId(UUID.randomUUID())
                    .staffId(UUID.randomUUID())
                    .date(LocalDate.now().plusDays(30))
                    .startTime(LocalTime.of(10, 0))
                    .reason("Annual checkup")
                    .build();

            mockMvc.perform(post("/me/patient/appointments")
                            .principal(auth)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(dto)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.data.id").value(apptId.toString()));
        }

        @Test
        @DisplayName("should return 400 when required fields are missing")
        void scheduleAppointment_missingFields() throws Exception {
            // Empty DTO — missing hospitalId, departmentId, date, startTime
            mockMvc.perform(post("/me/patient/appointments")
                            .principal(auth)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isBadRequest());
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Booking Lookup: My Hospitals
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("GET /me/patient/booking/hospitals")
    class GetMyHospitals {

        @Test
        @DisplayName("should return 200 with list of hospitals")
        void getMyHospitals_success() throws Exception {
            UUID hospitalId = UUID.randomUUID();
            Map<String, Object> hospital = Map.of(
                    "id", hospitalId,
                    "name", "City General",
                    "address", "123 Main St"
            );
            when(portalService.getMyHospitals(any(Authentication.class)))
                    .thenReturn(List.of(hospital));

            mockMvc.perform(get("/me/patient/booking/hospitals")
                            .principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data", hasSize(1)))
                    .andExpect(jsonPath("$.data[0].name").value("City General"));
        }

        @Test
        @DisplayName("should return 200 with empty list when no registrations")
        void getMyHospitals_empty() throws Exception {
            when(portalService.getMyHospitals(any(Authentication.class)))
                    .thenReturn(List.of());

            mockMvc.perform(get("/me/patient/booking/hospitals")
                            .principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data", hasSize(0)));
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Booking Lookup: Departments
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("GET /me/patient/booking/hospitals/{hospitalId}/departments")
    class GetDepartments {

        @Test
        @DisplayName("should return 200 with list of departments")
        void getDepartments_success() throws Exception {
            UUID hospitalId = UUID.randomUUID();
            UUID deptId = UUID.randomUUID();
            Map<String, Object> dept = Map.of("id", deptId, "name", "Cardiology");
            when(portalService.getDepartmentsForHospital(any(), eq(hospitalId)))
                    .thenReturn(List.of(dept));

            mockMvc.perform(get("/me/patient/booking/hospitals/" + hospitalId + "/departments")
                            .principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data", hasSize(1)))
                    .andExpect(jsonPath("$.data[0].name").value("Cardiology"));
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Booking Lookup: Providers
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("GET /me/patient/booking/hospitals/{hospitalId}/departments/{departmentId}/providers")
    class GetProviders {

        @Test
        @DisplayName("should return 200 with list of providers")
        void getProviders_success() throws Exception {
            UUID hospitalId = UUID.randomUUID();
            UUID deptId = UUID.randomUUID();
            UUID staffId = UUID.randomUUID();
            Map<String, Object> provider = Map.of(
                    "id", staffId,
                    "name", "Dr. Doe",
                    "fullName", "Jane Doe",
                    "role", "Doctor"
            );
            when(portalService.getProvidersForDepartment(any(), eq(hospitalId), eq(deptId)))
                    .thenReturn(List.of(provider));

            mockMvc.perform(get("/me/patient/booking/hospitals/" + hospitalId
                            + "/departments/" + deptId + "/providers")
                            .principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data", hasSize(1)))
                    .andExpect(jsonPath("$.data[0].name").value("Dr. Doe"))
                    .andExpect(jsonPath("$.data[0].role").value("Doctor"));
        }

        @Test
        @DisplayName("should return 200 with empty list when no providers")
        void getProviders_empty() throws Exception {
            UUID hospitalId = UUID.randomUUID();
            UUID deptId = UUID.randomUUID();
            when(portalService.getProvidersForDepartment(any(), eq(hospitalId), eq(deptId)))
                    .thenReturn(List.of());

            mockMvc.perform(get("/me/patient/booking/hospitals/" + hospitalId
                            + "/departments/" + deptId + "/providers")
                            .principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data", hasSize(0)));
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Standardized PRO screenings (Tier 2 item 47)
    // ══════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("/me/patient/pro-screenings")
    class ProScreenings {

        @Test
        @DisplayName("GET returns what is open and what was answered, with no score")
        void myScreenings_success() throws Exception {
            UUID entryId = UUID.randomUUID();
            when(portalService.myScreenings(any(Authentication.class)))
                    .thenReturn(ProSelfReportDTO.builder()
                            .available(List.of(ProSelfReportDTO.Available.builder()
                                    .code("EPDS").name("Edinburgh").languages(List.of("en", "fr")).build()))
                            .history(List.of(ProSelfReportDTO.Entry.builder()
                                    .id(entryId).instrumentCode("EPDS")
                                    .administeredAt(LocalDateTime.of(2026, 9, 1, 9, 0))
                                    .followUpPlanned(true).careTeamAlerted(false).build()))
                            .build());

            mockMvc.perform(get("/me/patient/pro-screenings").principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.available", hasSize(1)))
                    .andExpect(jsonPath("$.available[0].code").value("EPDS"))
                    .andExpect(jsonPath("$.history[0].id").value(entryId.toString()))
                    .andExpect(jsonPath("$.history[0].followUpPlanned").value(true))
                    .andExpect(jsonPath("$.history[0].totalScore").doesNotExist());
        }

        @Test
        @DisplayName("GET /pro-instruments/{code}?language= passes the language through")
        void myScreeningInstrument_success() throws Exception {
            when(portalService.myScreeningInstrument(any(Authentication.class), eq("EPDS"), eq("fr")))
                    .thenReturn(ProInstrumentViewDTO.builder().code("EPDS").language("fr").build());

            mockMvc.perform(get("/me/patient/pro-instruments/EPDS").param("language", "fr").principal(auth))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.language").value("fr"));
        }

        @Test
        @DisplayName("POST returns 201 with the patient's own entry")
        void submitScreening_success() throws Exception {
            UUID entryId = UUID.randomUUID();
            when(portalService.submitScreening(any(Authentication.class), any(ProResponseCreateDTO.class)))
                    .thenReturn(ProSelfReportDTO.Entry.builder().id(entryId).instrumentCode("EPDS").build());

            mockMvc.perform(post("/me/patient/pro-screenings")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"instrumentCode\":\"EPDS\",\"language\":\"fr\",\"answers\":{\"1\":2}}")
                            .principal(auth))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.id").value(entryId.toString()));

            verify(portalService).submitScreening(any(), any(ProResponseCreateDTO.class));
        }

        @Test
        @DisplayName("POST without answers → 400")
        void submitScreening_missingAnswers_returns400() throws Exception {
            mockMvc.perform(post("/me/patient/pro-screenings")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"instrumentCode\":\"EPDS\"}")
                            .principal(auth))
                    .andExpect(status().isBadRequest());
        }
    }

    // QA D128: a bad document date or type is a 400 that never names a Java class.
    @Nested
    @DisplayName("POST /me/patient/documents — bad input")
    class DocumentUploadValidation {

        private org.springframework.mock.web.MockMultipartFile file() {
            return new org.springframework.mock.web.MockMultipartFile("file", "scan.pdf", "application/pdf",
                com.example.hms.testsupport.UploadSamples.pdf());
        }

        @Test
        void badCollectionDateIs400() throws Exception {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .multipart("/me/patient/documents")
                            .file(file())
                            .file(new org.springframework.mock.web.MockMultipartFile("documentType", "", "text/plain",
                                    "LAB_RESULT".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                            .param("collectionDate", "31/02/2026")
                            .principal(auth))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void unknownDocumentTypeIs400WithoutTheEnumClass() throws Exception {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .multipart("/me/patient/documents")
                            .file(file())
                            .file(new org.springframework.mock.web.MockMultipartFile("documentType", "", "text/plain",
                                    "NOPE".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                            .principal(auth))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(
                            org.hamcrest.Matchers.containsString("com.example"))));
        }
    }

    /** QA D1399: the pages and totals of the lists that used to stop at their default limit. */
    @Test
    @DisplayName("GET /medications/page answers the server's total")
    void d1399_myMedicationsPage() throws Exception {
        when(portalService.getMyMedicationsPage(any(), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of(
                com.example.hms.payload.dto.medication.PatientMedicationResponseDTO.builder()
                    .medicationName("Paracétamol").asNeeded(true).prnMinIntervalHours(6).build()),
                org.springframework.data.domain.PageRequest.of(0, 20), 249));

        mockMvc.perform(get("/me/patient/medications/page").param("page", "0").param("size", "20").principal(auth))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.totalElements").value(249))
            .andExpect(jsonPath("$.data.content[0].asNeeded").value(true))
            .andExpect(jsonPath("$.data.content[0].prnMinIntervalHours").value(6));
    }

    @Test
    @DisplayName("GET /proxy-access/{id}/medications/page and the lab counts answer the server's total")
    void d1399_proxyMedicationsPageAndLabCounts() throws Exception {
        java.util.UUID grantor = java.util.UUID.randomUUID();
        when(portalService.getProxyMedicationsPage(any(), eq(grantor), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of(),
                org.springframework.data.domain.PageRequest.of(0, 20), 340));
        when(portalService.countProxyLabResults(any(), eq(grantor))).thenReturn(121L);
        when(portalService.countMyLabResults(any())).thenReturn(7L);

        mockMvc.perform(get("/me/patient/proxy-access/" + grantor + "/medications/page").principal(auth))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(340));
        mockMvc.perform(get("/me/patient/proxy-access/" + grantor + "/lab-results/count").principal(auth))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(121));
        mockMvc.perform(get("/me/patient/lab-results/count").principal(auth))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(7));
    }
}
