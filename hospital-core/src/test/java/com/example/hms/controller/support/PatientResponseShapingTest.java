package com.example.hms.controller.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.example.hms.payload.dto.ApiResponseWrapper;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.payload.dto.portal.PortalAppointmentDTO;
import com.example.hms.testsupport.ControllerMappingRegistry;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.MethodParameter;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/** QA D1429: why the desk overbooked a visit reaches neither a patient nor a proxy, and staff keep it. */
class PatientResponseShapingTest {

    private static final String REASON = "Urgence signalée par le médecin";

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
        new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();

    private final PatientResponseShaping shaping = new PatientResponseShaping();

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn(String... roles) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("someone", "n/a",
            java.util.Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList()));
    }

    private static AppointmentResponseDTO appointment() {
        AppointmentResponseDTO dto = new AppointmentResponseDTO();
        dto.setOverbookReason(REASON);
        dto.setReason("Consultation");
        return dto;
    }

    @SuppressWarnings("unchecked")
    private Object write(Object body, String path) {
        return shaping.beforeBodyWrite(body, mock(MethodParameter.class), MediaType.APPLICATION_JSON,
            (Class<? extends HttpMessageConverter<?>>) (Class<?>) HttpMessageConverter.class,
            new ServletServerHttpRequest(new MockHttpServletRequest("GET", path)), mock(ServerHttpResponse.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/me/patient/appointments", "/me/patient/appointments",
        "/api/me/patient/proxy-access/patient-1/appointments"})
    @DisplayName("the portal and proxy answers lose it, whoever asks: a staff member can be a proxy")
    void thePortalPathsLoseIt(String path) {
        signIn("ROLE_DOCTOR");
        Object body = write(ApiResponseWrapper.success(List.of(appointment())), path);
        Object one = ((List<?>) ((ApiResponseWrapper<?>) body).getData()).get(0);
        assertThat(one).isInstanceOf(PortalAppointmentDTO.class);
        assertThat(JSON.valueToTree(one).has("overbookReason")).isFalse();
        assertThat(((PortalAppointmentDTO) one).getReason()).as("the visit's own reason stays").isEqualTo("Consultation");
    }

    @Test
    @DisplayName("a patient on the /appointments reads loses it, in a list, a page or alone")
    void aPatientOnTheStaffPathsLosesIt() {
        signIn("ROLE_PATIENT");
        Object alone = write(appointment(), "/api/appointments/1");
        Object listed = ((List<?>) write(List.of(appointment()), "/api/appointments/patients/1")).get(0);
        Object paged = ((org.springframework.data.domain.Page<?>) write(new PageImpl<>(List.of(appointment())),
            "/api/appointments/search")).getContent().get(0);
        assertThat(List.of(alone, listed, paged)).allSatisfy(shown -> {
            assertThat(shown).isInstanceOf(PortalAppointmentDTO.class);
            assertThat(JSON.valueToTree(shown).has("overbookReason")).isFalse();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_RECEPTIONIST", "ROLE_DOCTOR", "ROLE_HOSPITAL_ADMIN", "ROLE_SUPER_ADMIN"})
    @DisplayName("staff keep it on the staff paths, a patient record of their own or not")
    void staffKeepIt(String role) {
        signIn(role, "ROLE_PATIENT");
        AppointmentResponseDTO one = appointment();
        assertThat(write(one, "/api/appointments/1")).isSameAs(one);
        assertThat(one.getOverbookReason()).isEqualTo(REASON);
    }

    /** QA R117-R-02: the desk's working fields on an appointment reach neither a patient nor a proxy. */
    @Test
    @DisplayName("a patient on the /appointments reads gets the visit without the desk's working fields")
    void aPatientLosesTheDesksWorkingFields() {
        signIn("ROLE_PATIENT");
        Object shown = ((List<?>) write(List.of(deskAppointment()), "/api/appointments/patients/1")).get(0);
        com.fasterxml.jackson.databind.JsonNode json = JSON.valueToTree(shown);
        for (String withheld : List.of("notes", "statusReason", "overbookReason", "staffEmail", "staffId",
                "patientPhone", "patientEmail", "createdById", "createdByName", "needsReassignment",
                "reassignmentFlaggedAt", "checkedInAt", "treatmentId", "updatedAt")) {
            assertThat(json.has(withheld)).as(withheld).isFalse();
        }
        assertThat(json.get("staffName").asText()).as("whom the patient sees stays").isEqualTo("Dr Exemple");
        assertThat(json.get("reason").asText()).as("the visit's own reason stays").isEqualTo("Consultation");
    }

    /**
     * Review of #1789: the flag is computed by the mapper. A patient must never read it as {@code false}
     * when it is true: the key is absent from the patient's JSON, and the staff DTO is left as it was.
     */
    @Test
    @DisplayName("a visit that needs reassignment never reaches a patient as needsReassignment: false")
    void theReassignmentFlagIsAbsentNeverFalse() {
        signIn("ROLE_PATIENT");
        AppointmentResponseDTO staff = deskAppointment();
        Object shown = write(staff, "/api/appointments/1");
        assertThat(JSON.valueToTree(shown).has("needsReassignment")).isFalse();
        assertThat(staff.isNeedsReassignment()).as("the mapper's value is not overwritten").isTrue();
    }

    @Test
    @DisplayName("staff keep the desk's working fields on the staff paths")
    void staffKeepTheDesksWorkingFields() {
        signIn("ROLE_RECEPTIONIST");
        AppointmentResponseDTO one = deskAppointment();
        assertThat(write(one, "/api/appointments/1")).isSameAs(one);
        assertThat(one.getNotes()).isEqualTo("note de l'accueil");
        assertThat(one.getStatusReason()).isEqualTo("motif interne");
        assertThat(one.getStaffEmail()).isEqualTo("staff@example.org");
        assertThat(one.getPatientPhone()).isEqualTo("+10000000000");
        assertThat(one.getCreatedByName()).isEqualTo("Agent Exemple");
        assertThat(one.isNeedsReassignment()).isTrue();
    }

    private static AppointmentResponseDTO deskAppointment() {
        AppointmentResponseDTO dto = appointment();
        dto.setNotes("note de l'accueil");
        dto.setStatusReason("motif interne");
        dto.setStaffEmail("staff@example.org");
        dto.setStaffId(java.util.UUID.randomUUID());
        dto.setStaffName("Dr Exemple");
        dto.setPatientPhone("+10000000000");
        dto.setPatientEmail("patient@example.org");
        dto.setCreatedById(java.util.UUID.randomUUID());
        dto.setCreatedByName("Agent Exemple");
        dto.setNeedsReassignment(true);
        return dto;
    }

    /** The shaping walks wrappers, lists and pages only: a DTO that embeds an appointment would go out whole. */
    @Test
    @DisplayName("no response type nests an appointment where the shaping does not walk")
    void noResponseNestsAnAppointment() {
        Set<String> holders = new TreeSet<>();
        Set<Class<?>> seen = new HashSet<>();
        ControllerMappingRegistry.mapping().getHandlerMethods().forEach((info, handler) ->
            walk(handler.getMethod().getGenericReturnType(), seen, holders));
        assertThat(holders).as("teach PatientResponseShaping#shape to walk into the holder").isEmpty();
    }

    private static void walk(Type type, Set<Class<?>> seen, Set<String> holders) {
        if (type instanceof WildcardType wildcard) {
            for (Type bound : wildcard.getUpperBounds()) {
                walk(bound, seen, holders);
            }
        } else if (type instanceof ParameterizedType parameterized) {
            walk(parameterized.getRawType(), seen, holders);
            for (Type argument : parameterized.getActualTypeArguments()) {
                walk(argument, seen, holders);
            }
        } else if (type instanceof Class<?> raw && raw.getName().startsWith("com.example.hms.") && !raw.isEnum()
                && raw != AppointmentResponseDTO.class && seen.add(raw)) {
            for (Field field : raw.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                if (field.getGenericType().getTypeName().contains(AppointmentResponseDTO.class.getName())) {
                    holders.add(raw.getSimpleName() + "#" + field.getName());
                }
                walk(field.getGenericType(), seen, holders);
            }
        }
    }
}
