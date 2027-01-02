package com.example.hms.controller;

import com.example.hms.payload.dto.AppointmentFilterDTO;
import com.example.hms.payload.dto.AppointmentRequestDTO;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.payload.dto.AppointmentSummaryDTO;
import com.example.hms.service.AppointmentService;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.MessageSource;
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
import java.time.LocalTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(
    controllers = AppointmentController.class,
    excludeFilters = @ComponentScan.Filter(
        type = FilterType.REGEX,
        pattern = "com\\.example\\.hms\\.security\\..*"
    )
)
@AutoConfigureMockMvc(addFilters = false)
@Import(AppointmentControllerTest.TestConfig.class)
@SuppressWarnings("java:S5976") // Individual tests preferred over parameterized for clarity
class AppointmentControllerTest {

    @TestConfiguration
    static class TestConfig {
        @Bean
        public AppointmentService appointmentService() {
            return mock(AppointmentService.class);
        }

        @Bean
        public MessageSource messageSource() {
            return mock(MessageSource.class);
        }

        @Bean
        public com.example.hms.service.AppointmentReminderService appointmentReminderService() {
            return mock(com.example.hms.service.AppointmentReminderService.class);
        }

        /**
         * The day {@code @FutureOrPresent} measures the appointment date against.
         * The requests below carry 15 March 2027; on the real calendar they would
         * be refused (400) from 16 March 2027 on, with nothing changed in the code.
         */
        @Bean
        public org.springframework.boot.validation.autoconfigure.ValidationConfigurationCustomizer validationClock() {
            java.time.Clock fixed = java.time.Clock.fixed(
                java.time.Instant.parse("2027-03-01T08:00:00Z"), java.time.ZoneOffset.UTC);
            return configuration -> configuration.clockProvider(() -> fixed);
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private AppointmentService appointmentService;
    @Autowired private MessageSource messageSource;
    @Autowired private com.example.hms.service.AppointmentReminderService appointmentReminderService;

    private ObjectMapper objectMapper;
    private UUID appointmentId;
    private UUID patientId;
    private UUID staffId;
    private UUID hospitalId;
    private AppointmentResponseDTO responseDTO;
    private AppointmentSummaryDTO summaryDTO;
    private AppointmentRequestDTO requestDTO;
    private Authentication auth;

    @BeforeEach
    void setUp() {
        reset(appointmentService, messageSource, appointmentReminderService);
        objectMapper = new ObjectMapper();

        appointmentId = UUID.randomUUID();
        patientId = UUID.randomUUID();
        staffId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();

        responseDTO = AppointmentResponseDTO.builder()
                .id(appointmentId)
                .patientId(patientId)
                .staffId(staffId)
                .hospitalId(hospitalId)
                .appointmentDate(LocalDate.of(2027, 3, 15))
                .startTime(LocalTime.of(9, 0))
                .endTime(LocalTime.of(10, 0))
                .reason("Checkup")
                .build();

        summaryDTO = AppointmentSummaryDTO.builder()
                .id(appointmentId)
                .patientId(patientId)
                .staffId(staffId)
                .appointmentDate(LocalDate.of(2027, 3, 15))
                .build();

        requestDTO = AppointmentRequestDTO.builder()
                .appointmentDate(LocalDate.of(2027, 3, 15))
                .startTime(LocalTime.of(9, 0))
                .endTime(LocalTime.of(10, 0))
                .patientId(patientId)
                .staffId(staffId)
                .hospitalId(hospitalId)
                .status(com.example.hms.enums.AppointmentStatus.SCHEDULED)
                .reason("Checkup")
                .build();

        auth = new UsernamePasswordAuthenticationToken(
                "testuser", "password",
                List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN")));
    }
    @Test
    void getAppointmentsByPatientUsername_shouldReturnList() throws Exception {
        when(appointmentService.getAppointmentsByPatientUsername(eq("john"), any(Locale.class), eq("testuser")))
                .thenReturn(List.of(responseDTO));

        mockMvc.perform(post("/appointments/patients/by-username")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"john\"}")
                        .header("Accept-Language", "en-US")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(appointmentId.toString()));
    }

    @Test
    void getAppointmentsByPatientUsername_theUsernameNeverTravelsInTheUrl() throws Exception {
        // Identifiers left the URL: the old GET path is gone and a body without one is refused.
        mockMvc.perform(get("/appointments/patients/username/john").principal(auth))
                .andExpect(result -> org.assertj.core.api.Assertions.assertThat(result.getResponse().getStatus())
                        .isIn(404, 405));
        mockMvc.perform(post("/appointments/patients/by-username")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .principal(auth))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getAppointmentsByPatientUsername_noLangHeader_shouldUseDefaultLocale() throws Exception {
        when(appointmentService.getAppointmentsByPatientUsername(eq("john"), any(Locale.class), eq("testuser")))
                .thenReturn(List.of());

        mockMvc.perform(post("/appointments/patients/by-username")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"john\"}")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }
    @Test
    void createAppointment_shouldReturn201() throws Exception {
        when(appointmentService.createAppointment(any(AppointmentRequestDTO.class), any(Locale.class), eq("testuser")))
                .thenReturn(summaryDTO);

        mockMvc.perform(post("/appointments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(requestDTO))
                        .header("Accept-Language", "fr")
                        .principal(auth))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(appointmentId.toString()));
    }
    /**
     * The validation clock above is the one in use: 28 February 2027 is the day
     * before it, and is refused whatever day the suite runs (it was still in
     * the future when this was written, so a real clock would have let it in).
     */
    @Test
    void createAppointment_refusesADayBeforeThePinnedToday() throws Exception {
        requestDTO.setAppointmentDate(LocalDate.of(2027, 2, 28));

        mockMvc.perform(post("/appointments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(requestDTO))
                        .header("Accept-Language", "fr")
                        .principal(auth))
                .andExpect(status().isBadRequest());
        verify(appointmentService, never()).createAppointment(any(), any(), any());
    }

    @Test
    void updateAppointment_shouldReturnOk() throws Exception {
        when(appointmentService.updateAppointment(eq(appointmentId), any(AppointmentRequestDTO.class), any(Locale.class), eq("testuser")))
                .thenReturn(responseDTO);

        mockMvc.perform(put("/appointments/{id}", appointmentId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(requestDTO))
                        .header("Accept-Language", "en")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(appointmentId.toString()));
    }
    @Test
    void updateAppointmentStatus_shouldReturnOk() throws Exception {
        // QA D1126: the status action now passes the (optional) body reason; none for a confirm.
        when(appointmentService.confirmOrCancelAppointment(eq(appointmentId), eq("confirm"),
                org.mockito.ArgumentMatchers.isNull(), any(Locale.class), eq("testuser")))
                .thenReturn(responseDTO);

        mockMvc.perform(put("/appointments/{id}/status", appointmentId)
                        .param("action", "confirm")
                        .header("Accept-Language", "en-US")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(appointmentId.toString()));
    }

    /** QA D1126 / D1132: a cancel's reason travels in the body to the service. */
    @Test
    void updateAppointmentStatus_passesTheCancelReasonFromTheBody() throws Exception {
        when(appointmentService.confirmOrCancelAppointment(eq(appointmentId), eq("CANCEL"),
                eq("Patient called to cancel"), any(Locale.class), eq("testuser")))
                .thenReturn(responseDTO);

        mockMvc.perform(put("/appointments/{id}/status", appointmentId)
                        .param("action", "CANCEL")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Patient called to cancel\"}")
                        .header("Accept-Language", "en-US")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(appointmentId.toString()));
    }
    /**
     * Review of #1789: a patient reading their own visit by id must never get needsReassignment: false when
     * the practitioner can no longer take it. The key is absent from the patient's JSON; staff keep the flag.
     */
    @Test
    void getAppointmentById_aPatientNeverReadsAWrongReassignmentFlag() throws Exception {
        responseDTO.setNeedsReassignment(true);
        responseDTO.setNotes("note de l'accueil");
        when(appointmentService.getAppointmentById(eq(appointmentId), any(Locale.class), eq("testuser")))
                .thenReturn(responseDTO);
        when(appointmentService.getAppointmentsByPatientId(eq(patientId), any(Locale.class), eq("testuser")))
                .thenReturn(List.of(responseDTO));
        Authentication patient = new UsernamePasswordAuthenticationToken("testuser", "password",
                List.of(new SimpleGrantedAuthority("ROLE_PATIENT")));
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(patient);
        try {
            mockMvc.perform(get("/appointments/{id}", appointmentId).principal(patient))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.reason").value("Checkup"))
                    .andExpect(jsonPath("$.startTime").exists())
                    .andExpect(jsonPath("$.needsReassignment").doesNotExist())
                    .andExpect(jsonPath("$.notes").doesNotExist());
            mockMvc.perform(get("/appointments/patients/{patientId}", patientId).principal(patient))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].reason").value("Checkup"))
                    .andExpect(jsonPath("$[0].needsReassignment").doesNotExist())
                    .andExpect(jsonPath("$[0].notes").doesNotExist());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
        // Staff read the flag the mapper computed.
        mockMvc.perform(get("/appointments/{id}", appointmentId).principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.needsReassignment").value(true))
                .andExpect(jsonPath("$.notes").value("note de l'accueil"));
    }

    @Test
    void getAppointmentById_shouldReturnOk() throws Exception {
        when(appointmentService.getAppointmentById(eq(appointmentId), any(Locale.class), eq("testuser")))
                .thenReturn(responseDTO);

        mockMvc.perform(get("/appointments/{id}", appointmentId)
                        .header("Accept-Language", "en")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reason").value("Checkup"));
    }
    @Test
    void searchAppointments_defaultSort_shouldReturnPage() throws Exception {
        Page<AppointmentResponseDTO> page = new PageImpl<>(List.of(responseDTO));
        when(appointmentService.searchAppointments(any(), any(Pageable.class), any(Locale.class), eq("testuser")))
                .thenReturn(page);

        AppointmentFilterDTO filter = AppointmentFilterDTO.builder().patientId(patientId).build();

        mockMvc.perform(post("/appointments/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(filter))
                        .header("Accept-Language", "en")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)));
    }

    @Test
    void searchAppointments_customSortAsc_shouldReturnPage() throws Exception {
        Page<AppointmentResponseDTO> page = new PageImpl<>(List.of(responseDTO));
        when(appointmentService.searchAppointments(any(), any(Pageable.class), any(Locale.class), eq("testuser")))
                .thenReturn(page);

        mockMvc.perform(post("/appointments/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .param("page", "1")
                        .param("size", "5")
                        .param("sort", "reason,asc")
                        .header("Accept-Language", "en")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)));
    }

    @Test
    void searchAppointments_negativePage_shouldClampToZero() throws Exception {
        Page<AppointmentResponseDTO> page = new PageImpl<>(List.of());
        when(appointmentService.searchAppointments(any(), any(Pageable.class), any(Locale.class), eq("testuser")))
                .thenReturn(page);

        mockMvc.perform(post("/appointments/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .param("page", "-1")
                        .param("size", "0")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    @Test
    void searchAppointments_nullFilter_shouldReturnPage() throws Exception {
        Page<AppointmentResponseDTO> page = new PageImpl<>(List.of());
        when(appointmentService.searchAppointments(any(), any(Pageable.class), any(Locale.class), eq("testuser")))
                .thenReturn(page);

        mockMvc.perform(post("/appointments/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .principal(auth))
                .andExpect(status().isOk());
    }
    // ---- QA D3750 / D3753: the list's typed term travels in the body ----

    @Test
    void termSearch_sendsTheBodysTermAndTheQueryFiltersToTheService() throws Exception {
        when(appointmentService.searchAppointments(any(), any(Pageable.class), any(Locale.class), eq("testuser")))
                .thenReturn(new PageImpl<>(List.of(responseDTO)));

        mockMvc.perform(post("/appointments/term-search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"search\":\"  Patient Test 02 \"}")
                        .param("hospitalId", hospitalId.toString())
                        .param("size", "50")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(header().string("X-Total-Count", "1"));

        org.mockito.ArgumentCaptor<AppointmentFilterDTO> filter = org.mockito.ArgumentCaptor.forClass(AppointmentFilterDTO.class);
        verify(appointmentService).searchAppointments(filter.capture(), any(Pageable.class), any(Locale.class), eq("testuser"));
        org.assertj.core.api.Assertions.assertThat(filter.getValue().getSearch()).isEqualTo("Patient Test 02");
        org.assertj.core.api.Assertions.assertThat(filter.getValue().getHospitalId()).isEqualTo(hospitalId);
    }

    @Test
    void termSearch_refusesAMisspeltField_neverEveryRow() throws Exception {
        mockMvc.perform(post("/appointments/term-search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"serch\":\"Awa\"}")
                        .principal(auth))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.field").value("serch"));

        verify(appointmentService, never()).searchAppointments(any(), any(), any(), any());
        verify(appointmentService, never()).getAppointmentsForUser(any(), any());
    }

    @Test
    void termSearch_refusesABlankOrMissingTerm() throws Exception {
        for (String body : List.of("{}", "{\"search\":\"   \"}")) {
            mockMvc.perform(post("/appointments/term-search")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body)
                            .principal(auth))
                    .andExpect(status().isBadRequest());
        }
        verify(appointmentService, never()).searchAppointments(any(), any(), any(), any());
    }

    @Test
    void searchFilter_refusesAMisspeltCriterion() throws Exception {
        mockMvc.perform(post("/appointments/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"patientNam\":\"Awa\"}")
                        .principal(auth))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.field").value("patientNam"));

        verify(appointmentService, never()).searchAppointments(any(), any(), any(), any());
    }

    @Test
    void getAllAppointments_shouldReturnList() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of(responseDTO));

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "en")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));
    }
    @Test
    void deleteAppointment_shouldReturnOkWithMessage() throws Exception {
        doNothing().when(appointmentService).deleteAppointment(eq(appointmentId), any(Locale.class), eq("testuser"));
        when(messageSource.getMessage(eq("appointment.deleted"), any(Object[].class), any(Locale.class)))
                .thenReturn("Appointment " + appointmentId + " deleted");

        mockMvc.perform(delete("/appointments/{id}", appointmentId)
                        .header("Accept-Language", "en")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(content().string("Appointment " + appointmentId + " deleted"));
    }
    @Test
    void getAppointmentsByPatientId_shouldReturnList() throws Exception {
        when(appointmentService.getAppointmentsByPatientId(eq(patientId), any(Locale.class), eq("testuser")))
                .thenReturn(List.of(responseDTO));

        mockMvc.perform(get("/appointments/patients/{patientId}", patientId)
                        .header("Accept-Language", "en")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));
    }
    @Test
    void getAppointmentsByStaffId_shouldReturnList() throws Exception {
        when(appointmentService.getAppointmentsByStaffId(eq(staffId), any(Locale.class), eq("testuser")))
                .thenReturn(List.of(responseDTO));

        mockMvc.perform(get("/appointments/staff/{staffId}", staffId)
                        .header("Accept-Language", "en")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));
    }
    @Test
    void getAppointmentsByNurseId_shouldReturnFilteredList() throws Exception {
        when(appointmentService.getAppointmentsByStaffId(eq(staffId), any(Locale.class), eq("testuser")))
                .thenReturn(List.of(responseDTO));

        mockMvc.perform(get("/appointments/nurse/{staffId}", staffId)
                        .header("Accept-Language", "en")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));
    }

    @Test
    void getAppointmentsByNurseId_nullList_shouldReturnEmptyList() throws Exception {
        when(appointmentService.getAppointmentsByStaffId(eq(staffId), any(Locale.class), eq("testuser")))
                .thenReturn(null);

        mockMvc.perform(get("/appointments/nurse/{staffId}", staffId)
                        .header("Accept-Language", "en")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void getAppointmentsByNurseId_emptyList_shouldReturnEmptyList() throws Exception {
        when(appointmentService.getAppointmentsByStaffId(eq(staffId), any(Locale.class), eq("testuser")))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments/nurse/{staffId}", staffId)
                        .header("Accept-Language", "en")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void getAppointmentsByNurseId_listWithNulls_shouldFilterThem() throws Exception {
        when(appointmentService.getAppointmentsByStaffId(eq(staffId), any(Locale.class), eq("testuser")))
                .thenReturn(Arrays.asList(responseDTO, null, responseDTO));

        mockMvc.perform(get("/appointments/nurse/{staffId}", staffId)
                        .header("Accept-Language", "en")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)));
    }
    @Test
    void getAppointmentsByDoctorId_shouldReturnList() throws Exception {
        when(appointmentService.getAppointmentsByDoctorId(eq(staffId), any(Locale.class), eq("testuser")))
                .thenReturn(List.of(responseDTO));

        mockMvc.perform(get("/appointments/doctor/{staffId}", staffId)
                        .header("Accept-Language", "en")
                        .principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));
    }

    // header == null (no Accept-Language sent)
    @Test
    void parseLocale_nullHeader_shouldUseDefault() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // header.isBlank() — spaces only
    @Test
    void parseLocale_blankHeader_shouldUseDefault() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "   ")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // comma-separated list → takes first value before comma
    @Test
    void parseLocale_commaList_shouldTakeFirstValue() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "fr,en")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // underscore → converted to dash
    @Test
    void parseLocale_withUnderscore_shouldConvertToDash() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "en_US")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // lang + region + variant → parts.length >= 3
    @Test
    void parseLocale_withRegionAndVariant_shouldParse() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "en-US-posix")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // lang + region → parts.length == 2
    @Test
    void parseLocale_validLangRegion_shouldParse() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "en-GB")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // digits only → isAlphaSegment false
    @Test
    void parseLocale_invalidTag_digitsOnly_shouldUseDefault() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "1234")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // isAlphaSegment: single char (length < 2)
    @Test
    void parseLocale_tooShortLanguage_shouldUseDefault() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "a")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // isAlphaSegment: too long (> 8)
    @Test
    void parseLocale_tooLongLanguage_shouldUseDefault() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "abcdefghi")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // isAlphaSegment: contains digit
    @Test
    void parseLocale_letterWithDigit_shouldUseDefault() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "en1")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // isAlphanumericSegment: second segment too short (< 2)
    @Test
    void parseLocale_tooShortSecondSegment_shouldUseDefault() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "en-X")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // isAlphanumericSegment: second segment too long (> 8)
    @Test
    void parseLocale_tooLongSecondSegment_shouldUseDefault() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "en-ABCDEFGHI")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // isAlphanumericSegment: second segment has special chars
    @Test
    void parseLocale_invalidSecondSegment_shouldUseDefault() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "en-!!")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // isAlphanumericSegment: blank second segment
    @Test
    void parseLocale_blankSecondSegment_shouldUseDefault() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "en- ")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    /**
     * Region "ABCD" passes isAlphanumericSegment but Locale.Builder.setRegion
     * throws IllformedLocaleException because region must be 2 alpha or 3 digits.
     */
    @Test
    void parseLocale_validTagButIllformedLocale_shouldFallbackToDefault() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "en-ABCD")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    /** Variant "!!!" passes length check but Locale.Builder.setVariant throws. */
    @Test
    void parseLocale_validTagButIllformedVariant_shouldFallbackToDefault() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", "en-US-AB")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // isValidLocaleTag receives blank string when first comma-segment is empty → ",en" → first = ""
    @Test
    void parseLocale_emptyFirstSegmentBeforeComma_shouldUseDefault() throws Exception {
        when(appointmentService.getAppointmentsForUser(eq("testuser"), any(Locale.class)))
                .thenReturn(List.of());

        mockMvc.perform(get("/appointments")
                        .header("Accept-Language", ",en")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // sort is blank → default sort
    @Test
    void parseSort_blankSort_shouldUseDefault() throws Exception {
        Page<AppointmentResponseDTO> page = new PageImpl<>(List.of());
        when(appointmentService.searchAppointments(any(), any(Pageable.class), any(Locale.class), eq("testuser")))
                .thenReturn(page);

        mockMvc.perform(post("/appointments/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .param("sort", "  ")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // empty property → fallback to "appointmentDate"
    @Test
    void parseSort_emptyProperty_shouldFallbackToDefault() throws Exception {
        Page<AppointmentResponseDTO> page = new PageImpl<>(List.of());
        when(appointmentService.searchAppointments(any(), any(Pageable.class), any(Locale.class), eq("testuser")))
                .thenReturn(page);

        mockMvc.perform(post("/appointments/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .param("sort", ",asc")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // direction = desc
    @Test
    void parseSort_descDirection_shouldSortDesc() throws Exception {
        Page<AppointmentResponseDTO> page = new PageImpl<>(List.of());
        when(appointmentService.searchAppointments(any(), any(Pageable.class), any(Locale.class), eq("testuser")))
                .thenReturn(page);

        mockMvc.perform(post("/appointments/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .param("sort", "reason,desc")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // no direction part → default DESC
    @Test
    void parseSort_noDirection_shouldDefaultToDesc() throws Exception {
        Page<AppointmentResponseDTO> page = new PageImpl<>(List.of());
        when(appointmentService.searchAppointments(any(), any(Pageable.class), any(Locale.class), eq("testuser")))
                .thenReturn(page);

        mockMvc.perform(post("/appointments/search")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .param("sort", "reason")
                        .principal(auth))
                .andExpect(status().isOk());
    }

    // ─── /appointments/calendar (P1 #7 Cadence calendar) ──────────────────────

    @Test
    void getCalendarEvents_happyPath_returnsEvents() throws Exception {
        UUID hid = UUID.randomUUID();
        com.example.hms.payload.dto.appointment.AppointmentCalendarEventDTO ev =
            new com.example.hms.payload.dto.appointment.AppointmentCalendarEventDTO(
                appointmentId, patientId, "Alice Patient",
                staffId, "Dr Provider", "Alice Patient",
                LocalDate.of(2026, 5, 3).atTime(9, 0),
                LocalDate.of(2026, 5, 3).atTime(9, 30),
                "SCHEDULED", "Follow-up");
        when(appointmentService.getCalendarEvents(
            eq(hid), eq(LocalDate.of(2026, 5, 1)), eq(LocalDate.of(2026, 5, 7)),
            eq(null), eq("testuser"), any(Locale.class)))
            .thenReturn(List.of(ev));

        mockMvc.perform(get("/appointments/calendar")
                .param("hospitalId", hid.toString())
                .param("from", "2026-05-01")
                .param("to", "2026-05-07")
                .principal(auth))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(1)))
            .andExpect(jsonPath("$[0].title").value("Alice Patient"))
            .andExpect(jsonPath("$[0].status").value("SCHEDULED"));
    }

    @Test
    void getCalendarEvents_invertedRange_returns400() throws Exception {
        mockMvc.perform(get("/appointments/calendar")
                .param("hospitalId", UUID.randomUUID().toString())
                .param("from", "2026-05-10")
                .param("to", "2026-05-01")
                .principal(auth))
            .andExpect(status().isBadRequest());
    }

    @Test
    void getCalendarEvents_sixWeekMonthGrid_isAccepted() throws Exception {
        // The longest view the portal has: FullCalendar's month grid is always
        // six weeks. October 2026 runs Mon 2026-09-28 .. Sun 2026-11-08, which
        // is 42 days inclusive (from = first cell, to = last cell).
        UUID hid = UUID.randomUUID();
        when(appointmentService.getCalendarEvents(
            eq(hid), eq(LocalDate.of(2026, 9, 28)), eq(LocalDate.of(2026, 11, 8)),
            eq(null), eq("testuser"), any(Locale.class)))
            .thenReturn(List.of());

        mockMvc.perform(get("/appointments/calendar")
                .param("hospitalId", hid.toString())
                .param("from", "2026-09-28")
                .param("to", "2026-11-08")
                .principal(auth))
            .andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertEquals(
            AppointmentController.CALENDAR_MAX_RANGE_DAYS,
            java.time.temporal.ChronoUnit.DAYS.between(
                LocalDate.of(2026, 9, 28), LocalDate.of(2026, 11, 8)) + 1);
    }

    @Test
    void getCalendarEvents_oneDayOverSixWeeks_returns400() throws Exception {
        // 43 days inclusive: not a view the portal can ask for.
        mockMvc.perform(get("/appointments/calendar")
                .param("hospitalId", UUID.randomUUID().toString())
                .param("from", "2026-09-28")
                .param("to", "2026-11-09")
                .principal(auth))
            .andExpect(status().isBadRequest());
        verify(appointmentService, never()).getCalendarEvents(
            any(), any(), any(), any(), any(), any());
    }

    @Test
    void getCalendarEvents_withStaffFilter_passesThroughToService() throws Exception {
        UUID hid = UUID.randomUUID();
        UUID provider = UUID.randomUUID();
        when(appointmentService.getCalendarEvents(
            eq(hid), eq(LocalDate.of(2026, 5, 1)), eq(LocalDate.of(2026, 5, 7)),
            eq(provider), eq("testuser"), any(Locale.class)))
            .thenReturn(List.of());

        mockMvc.perform(get("/appointments/calendar")
                .param("hospitalId", hid.toString())
                .param("from", "2026-05-01")
                .param("to", "2026-05-07")
                .param("staffId", provider.toString())
                .principal(auth))
            .andExpect(status().isOk());
    }

    // ---- P1 #7: manual reminder-sweep trigger ----

    @Test
    void runReminderSweepReturnsCount() throws Exception {
        when(appointmentReminderService.sendDueReminders()).thenReturn(4);

        mockMvc.perform(post("/appointments/reminders/run").principal(auth))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.reminded").value(4));
    }
}
