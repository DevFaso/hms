package com.example.hms.controller;

import com.example.hms.payload.dto.StaffResponseDTO;
import com.example.hms.service.StaffService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.TestingAuthenticationToken;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA D5003/D5004 (r82): ROLE_STAFF could not choose the clinician of an appointment and the
 * physiotherapist's new treatment plan had no author, because both staff lists answered 403. They
 * read the list now, with the directory fields only; every role that read it before keeps the full row.
 */
@DisplayName("The staff directory for the booking desk and the physiotherapist")
class StaffControllerDirectoryTest {

    private final StaffService service = mock(StaffService.class);
    private final StaffController controller = new StaffController(service);

    private static StaffResponseDTO fullRow() {
        return StaffResponseDTO.builder()
            .id("s1").userId("u1").name("Test Médecin A").hospitalId("h1").hospitalName("Hôpital A")
            .roleCode("ROLE_DOCTOR").roleName("Médecin").active(true)
            .email("medecin@example.test").phoneNumber("+22600000000").licenseNumber("LIC-1")
            .username("medecin.a").build();
    }

    @Test
    @DisplayName("the booking desk and the physiotherapist get the directory fields, no contact or licence")
    void directoryReadersGetTheDirectoryFields() {
        UUID hospitalId = UUID.randomUUID();
        PageRequest page = PageRequest.of(0, 20);
        when(service.getStaffByHospitalIdAndActiveTrue(eq(hospitalId), any())).thenReturn(new PageImpl<>(List.of(fullRow())));
        when(service.getAllStaff(any(Locale.class))).thenReturn(List.of(fullRow()));

        for (String role : List.of("ROLE_STAFF", "ROLE_PHYSIOTHERAPIST")) {
            var auth = new TestingAuthenticationToken("u", "p", role);
            StaffResponseDTO paged = controller.pageByHospitalActive(hospitalId, page, auth).getBody().getContent().get(0);
            StaffResponseDTO listed = controller.getAllStaff("fr", auth).getBody().get(0);
            for (StaffResponseDTO row : List.of(paged, listed)) {
                assertThat(row.getId()).isEqualTo("s1");
                assertThat(row.getName()).isEqualTo("Test Médecin A");
                assertThat(row.getRoleCode()).isEqualTo("ROLE_DOCTOR");
                assertThat(row.getHospitalId()).isEqualTo("h1");
                assertThat(row.getUserId()).isEqualTo("u1");
                assertThat(row.getEmail()).as(role).isNull();
                assertThat(row.getPhoneNumber()).as(role).isNull();
                assertThat(row.getLicenseNumber()).as(role).isNull();
                assertThat(row.getUsername()).as(role).isNull();
            }
        }
    }

    @Test
    @DisplayName("a role that read the full row keeps it (a physician reads as the doctor he is)")
    void fullReadersKeepTheFullRow() {
        when(service.getAllStaff(any(Locale.class))).thenReturn(List.of(fullRow()));
        var receptionist = new TestingAuthenticationToken("u", "p", "ROLE_RECEPTIONIST");
        var physicianAsDoctor = new TestingAuthenticationToken("u", "p", "ROLE_PHYSICIAN", "ROLE_DOCTOR");
        var staffAndNurse = new TestingAuthenticationToken("u", "p", "ROLE_STAFF", "ROLE_NURSE");
        for (var auth : List.of(receptionist, physicianAsDoctor, staffAndNurse)) {
            assertThat(controller.getAllStaff("fr", auth).getBody().get(0).getEmail()).isEqualTo("medecin@example.test");
        }
    }

    @Test
    @DisplayName("both lists admit the booking desk and the physiotherapist, at the annotation and the matcher")
    void bothListsAdmitTheNewReaders() throws NoSuchMethodException, IOException {
        for (String method : List.of("getAllStaff", "pageByHospitalActive")) {
            var found = java.util.Arrays.stream(StaffController.class.getDeclaredMethods())
                .filter(m -> m.getName().equals(method)).findFirst().orElseThrow();
            String rule = found.getAnnotation(PreAuthorize.class).value();
            assertThat(rule).isEqualTo(StaffController.DIRECTORY_READERS);
        }
        assertThat(StaffController.DIRECTORY_READERS).contains("'ROLE_STAFF'", "'ROLE_PHYSIOTHERAPIST'");
        String config = Files.readString(Path.of("src/main/java/com/example/hms/config/SecurityConfig.java"),
            StandardCharsets.UTF_8);
        int at = config.indexOf(".requestMatchers(HttpMethod.GET, API_STAFF, API_STAFF + \"/hospital/*/active\")");
        assertThat(at).isPositive();
        String roles = config.substring(at, config.indexOf(")", config.indexOf(".hasAnyAuthority(", at)));
        assertThat(roles).contains("ROLE_STAFF", "ROLE_PHYSIOTHERAPIST");
        assertThat(at).as("the narrow matcher comes before the blanket GET /staff/** one")
            .isLessThan(config.indexOf(".requestMatchers(HttpMethod.GET, API_STAFF, API_STAFF_PATTERN)"));
    }
}
