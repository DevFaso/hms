package com.example.hms.controller.support;

import com.example.hms.payload.dto.ApiResponseWrapper;
import com.example.hms.payload.dto.PatientHospitalRegistrationResponseDTO;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.service.support.PatientOrganisationBoundary;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.lang.reflect.Field;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("ForeignOrganisationDemographics: what another organisation's staff read of a patient")
class ForeignOrganisationDemographicsTest {

    private static final UUID PATIENT = UUID.randomUUID();
    private static final UUID ACTING = UUID.randomUUID();
    private static final UUID OTHER_HOSPITAL = UUID.randomUUID();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        com.example.hms.security.context.HospitalContextHolder.clear();
    }

    @Test
    @DisplayName("every field SHAPED names is masked or left out on a foreign patient's record, for every type")
    void everyShapedFieldChanges() throws Exception {
        for (Map.Entry<Class<?>, Set<String>> entry : ForeignOrganisationDemographics.SHAPED.entrySet()) {
            Object dto = filled(entry.getKey(), entry.getValue());
            Map<String, Object> before = values(dto, entry.getValue());

            ForeignOrganisationDemographics.shape(List.of(dto), Set.of(PATIENT), ACTING);

            for (String field : entry.getValue()) {
                assertThat(read(dto, field)).as(entry.getKey().getSimpleName() + "#" + field)
                    .isNotEqualTo(before.get(field));
            }
        }
    }

    @Test
    @DisplayName("a patient of the hospital's own organisation is read unchanged")
    void ownOrganisationUnchanged() throws Exception {
        for (Map.Entry<Class<?>, Set<String>> entry : ForeignOrganisationDemographics.SHAPED.entrySet()) {
            Object dto = filled(entry.getKey(), entry.getValue());
            Map<String, Object> before = values(dto, entry.getValue());

            ForeignOrganisationDemographics.shape(List.of(dto), Set.of(UUID.randomUUID()), ACTING);

            assertThat(values(dto, entry.getValue())).as(entry.getKey().getSimpleName()).isEqualTo(before);
        }
    }

    @Test
    @DisplayName("the phone and e-mail are masked as in the registration match, the name and birth date stay")
    void maskedAsTheMatch() {
        PatientResponseDTO patient = PatientResponseDTO.builder().id(PATIENT).firstName("Awa").lastName("Test")
            .dateOfBirth(LocalDate.of(1990, 1, 2)).gender("F").phoneNumberPrimary("+22670001234")
            .email("awa@example.org").username("awa.t").emergencyContactName("Contact").mrn("OWN01")
            .hospitalId(ACTING).primaryHospitalId(ACTING).registrationDate(LocalDate.of(2026, 12, 16)).build();

        ForeignOrganisationDemographics.shape(wrapper(patient), Set.of(PATIENT), ACTING);

        assertThat(patient.getPhoneNumberPrimary()).isEqualTo("+•••••••••34");
        assertThat(patient.getEmail()).isEqualTo("a•••@example.org");
        assertThat(patient.getUsername()).isNull();
        assertThat(patient.getEmergencyContactName()).isNull();
        assertThat(patient.getFirstName()).isEqualTo("Awa");
        assertThat(patient.getDateOfBirth()).isEqualTo(LocalDate.of(1990, 1, 2));
        // The hospital's own number and registration stay.
        assertThat(patient.getMrn()).isEqualTo("OWN01");
        assertThat(patient.getRegistrationDate()).isEqualTo(LocalDate.of(2026, 12, 16));
    }

    @Test
    @DisplayName("the answer is shaped for staff acting at a hospital, through the boundary")
    void adviceShapesForStaff() {
        PatientOrganisationBoundary boundary = mock(PatientOrganisationBoundary.class);
        when(boundary.foreignAmong(anyCollection(), any())).thenReturn(Set.of(PATIENT));
        PatientHospitalRegistrationResponseDTO registration = PatientHospitalRegistrationResponseDTO.builder()
            .patientId(PATIENT).hospitalId(ACTING).patientUsername("awa.t").patientPhone("+22670001234").build();
        actAs("ROLE_RECEPTIONIST");

        advice(boundary).beforeBodyWrite(registration, returnType(), MediaType.APPLICATION_JSON,
            MappingJackson2HttpMessageConverter.class, request("/api/registrations"), null);

        assertThat(registration.getPatientUsername()).isNull();
        assertThat(registration.getPatientPhone()).isEqualTo("+•••••••••34");
    }

    @Test
    @DisplayName("not for the caller's own record, a patient-only caller, or a record the boundary confirms is of the "
        + "acting hospital's organisation")
    void adviceLeavesOwnRecordsAlone() {
        PatientOrganisationBoundary boundary = mock(PatientOrganisationBoundary.class);
        PatientHospitalRegistrationResponseDTO registration = PatientHospitalRegistrationResponseDTO.builder()
            .patientId(PATIENT).patientUsername("awa.t").build();

        actAs("ROLE_RECEPTIONIST");
        advice(boundary).beforeBodyWrite(registration, returnType(), MediaType.APPLICATION_JSON,
            MappingJackson2HttpMessageConverter.class, request("/api/me/patient/profile"), null);
        actAs("ROLE_PATIENT");
        advice(boundary).beforeBodyWrite(registration, returnType(), MediaType.APPLICATION_JSON,
            MappingJackson2HttpMessageConverter.class, request("/api/registrations"), null);
        actAs("ROLE_RECEPTIONIST");
        when(boundary.foreignAmong(anyCollection(), any())).thenReturn(Set.of());
        advice(boundary).beforeBodyWrite(registration, returnType(), MediaType.APPLICATION_JSON,
            MappingJackson2HttpMessageConverter.class, request("/api/registrations"), null);

        assertThat(registration.getPatientUsername()).isEqualTo("awa.t");
        verify(boundary).foreignAmong(Set.of(PATIENT), ACTING);
    }

    @Test
    @DisplayName("a record of another organisation reads as not editable by the caller; its own stays editable")
    void theCallerIsToldWhetherItMayChangeTheRecord() {
        PatientOrganisationBoundary boundary = mock(PatientOrganisationBoundary.class);
        PatientResponseDTO foreign = PatientResponseDTO.builder().id(PATIENT).firstName("Awa").build();
        UUID ownId = UUID.randomUUID();
        PatientResponseDTO own = PatientResponseDTO.builder().id(ownId).firstName("Ina").build();
        when(boundary.foreignAmong(anyCollection(), any())).thenReturn(Set.of(PATIENT));
        actAs("ROLE_RECEPTIONIST");

        advice(boundary).beforeBodyWrite(List.of(foreign, own), returnType(), MediaType.APPLICATION_JSON,
            MappingJackson2HttpMessageConverter.class, request("/api/patients"), null);

        assertThat(foreign.isDemographicsEditable()).isFalse();
        assertThat(own.isDemographicsEditable()).isTrue();
        // QA R109-03: the emergency contact left out of the foreign answer is said to be withheld, not absent.
        assertThat(foreign.isContactsWithheld()).isTrue();
        assertThat(foreign.getEmergencyContactName()).isNull();
        assertThat(own.isContactsWithheld()).isFalse();
    }

    @Test
    @DisplayName("fails closed: a record whose patient is not told, and a caller with no hospital, get the shaped view")
    void adviceShapesWhatItCannotConfirm() {
        PatientOrganisationBoundary boundary = mock(PatientOrganisationBoundary.class);
        when(boundary.foreignAmong(anyCollection(), any())).thenReturn(Set.of());
        PatientHospitalRegistrationResponseDTO noPatient = PatientHospitalRegistrationResponseDTO.builder()
            .hospitalId(ACTING).patientUsername("awa.t").patientPhone("+22670001234").build();
        actAs("ROLE_RECEPTIONIST");
        advice(boundary).beforeBodyWrite(noPatient, returnType(), MediaType.APPLICATION_JSON,
            MappingJackson2HttpMessageConverter.class, request("/api/registrations"), null);
        assertThat(noPatient.getPatientUsername()).isNull();
        assertThat(noPatient.getPatientPhone()).isEqualTo("+•••••••••34");

        PatientHospitalRegistrationResponseDTO noHospital = PatientHospitalRegistrationResponseDTO.builder()
            .patientId(PATIENT).patientUsername("awa.t").build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("someone", "n/a",
            List.of(new SimpleGrantedAuthority("ROLE_RECEPTIONIST"))));
        com.example.hms.security.context.HospitalContextHolder.clear();
        advice(boundary).beforeBodyWrite(noHospital, returnType(), MediaType.APPLICATION_JSON,
            MappingJackson2HttpMessageConverter.class, request("/api/registrations"), null);
        assertThat(noHospital.getPatientUsername()).isNull();

        PatientHospitalRegistrationResponseDTO anonymous = PatientHospitalRegistrationResponseDTO.builder()
            .patientId(PATIENT).patientUsername("awa.t").build();
        SecurityContextHolder.clearContext();
        advice(boundary).beforeBodyWrite(anonymous, returnType(), MediaType.APPLICATION_JSON,
            MappingJackson2HttpMessageConverter.class, request("/api/registrations"), null);
        assertThat(anonymous.getPatientUsername()).isNull();
    }

    @Test
    @DisplayName("a slice without the boundary does nothing")
    void sliceWithoutBoundary() {
        @SuppressWarnings("unchecked")
        ObjectProvider<PatientOrganisationBoundary> none = mock(ObjectProvider.class);
        PatientHospitalRegistrationResponseDTO registration = PatientHospitalRegistrationResponseDTO.builder()
            .patientId(PATIENT).patientUsername("awa.t").build();
        actAs("ROLE_RECEPTIONIST");

        new ForeignOrganisationDemographics(none).beforeBodyWrite(registration, returnType(),
            MediaType.APPLICATION_JSON, MappingJackson2HttpMessageConverter.class, request("/api/registrations"), null);

        assertThat(registration.getPatientUsername()).isEqualTo("awa.t");
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static ApiResponseWrapper<PatientResponseDTO> wrapper(PatientResponseDTO patient) {
        ApiResponseWrapper<PatientResponseDTO> wrapper = new ApiResponseWrapper<>();
        wrapper.setData(patient);
        return wrapper;
    }

    private static ForeignOrganisationDemographics advice(PatientOrganisationBoundary boundary) {
        @SuppressWarnings("unchecked")
        ObjectProvider<PatientOrganisationBoundary> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(boundary);
        return new ForeignOrganisationDemographics(provider);
    }

    private static void actAs(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("someone", "n/a",
            List.of(new SimpleGrantedAuthority(role))));
        com.example.hms.security.tenant.ActingScopeTestSupport.actingAt(UUID.randomUUID(), ACTING);
    }

    private static MethodParameter returnType() {
        try {
            return new MethodParameter(Object.class.getMethod("toString"), -1);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ServletServerHttpRequest request(String path) {
        MockHttpServletRequest servlet = new MockHttpServletRequest("GET", path);
        servlet.setRequestURI(path);
        return new ServletServerHttpRequest(servlet);
    }

    /** An instance with the patient set, every shaped field filled, and its hospital another one. */
    private static Object filled(Class<?> type, Set<String> fields) throws Exception {
        Object dto = type.getDeclaredConstructor().newInstance();
        // A record names its patient in patientId; a patient's own record in its id (and its patientId).
        for (String idField : List.of("patientId", "id")) {
            if (declares(type, idField)) {
                write(dto, idField, PATIENT);
            }
        }
        if (declares(type, "hospitalId")) {
            write(dto, "hospitalId", OTHER_HOSPITAL);
        }
        for (String field : fields) {
            write(dto, field, sample(field));
        }
        return dto;
    }

    private static Object sample(String field) {
        String name = field.toLowerCase(java.util.Locale.ROOT);
        if (name.contains("phone")) {
            return "+22670001234";
        }
        if (name.contains("email")) {
            return "someone@example.org";
        }
        if (name.equals("primaryhospitalid")) {
            return OTHER_HOSPITAL;
        }
        return "value-" + field;
    }

    private static void write(Object dto, String fieldName, Object value) throws Exception {
        Field field = field(dto.getClass(), fieldName);
        field.setAccessible(true);
        Class<?> type = field.getType();
        Object converted = value;
        if (type == String.class && !(value instanceof String)) {
            converted = String.valueOf(value);
        } else if (type == UUID.class && value instanceof String) {
            converted = UUID.randomUUID();
        } else if (type == LocalDate.class) {
            converted = LocalDate.of(2020, 1, 1);
        } else if (type == LocalDateTime.class) {
            converted = LocalDateTime.of(2020, 1, 1, 0, 0);
        } else if (Set.class.isAssignableFrom(type)) {
            converted = Set.of("OTHER01");
        } else if (Map.class.isAssignableFrom(type)) {
            converted = Map.of(OTHER_HOSPITAL, "OTHER01");
        }
        field.set(dto, converted);
    }

    private static Map<String, Object> values(Object dto, Set<String> fields) throws Exception {
        Map<String, Object> out = new java.util.HashMap<>();
        for (String field : fields) {
            out.put(field, read(dto, field));
        }
        return out;
    }

    private static Object read(Object dto, String fieldName) throws Exception {
        Field field = field(dto.getClass(), fieldName);
        field.setAccessible(true);
        Object value = field.get(dto);
        return value instanceof java.util.Collection<?> c ? new ArrayList<>(c) : value;
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (Objects.equals(field.getName(), name)) {
                    return field;
                }
            }
        }
        throw new NoSuchFieldException(type.getSimpleName() + "#" + name);
    }

    private static boolean declares(Class<?> type, String name) {
        try {
            field(type, name);
            return true;
        } catch (NoSuchFieldException absent) {
            return false;
        }
    }
}
