package com.example.hms.controller;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.payload.dto.PatientHospitalRegistrationResponseDTO;
import com.example.hms.service.PatientHospitalRegistrationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * POST /registrations: every refusal of the link step reaches the desk as the service decided it. The patient
 * the step does not link (unknown, another organisation's without a matching identity, sharing closed) is one
 * 404 with one body whatever identifier was sent; an incomplete identity is a 400 on its field; a desk out of
 * refusals is told so. The rules themselves are {@code PatientHospitalRegistrationServiceImplTest} and
 * {@code CrossOrganisationPatientLinkPostgresIT}.
 */
@AutoConfigureMockMvc(addFilters = false)
@WebMvcTest(
    controllers = PatientHospitalRegistrationController.class,
    excludeFilters = @ComponentScan.Filter(
        type = FilterType.REGEX,
        pattern = "com\\.example\\.hms\\.security\\..*"
    )
)
@DisplayName("POST /registrations: the link step's answers")
class PatientHospitalRegistrationLinkWebMvcTest {

    private static final String NOT_LINKED = "registration.link.notLinked";

    @Autowired private MockMvc mockMvc;
    @MockitoBean private PatientHospitalRegistrationService registrationService;

    private MvcResult postBody(String body) throws Exception {
        return mockMvc.perform(post("/registrations").contentType(MediaType.APPLICATION_JSON).content(body))
            .andReturn();
    }

    @Test
    @DisplayName("not linked, by id, by username or by e-mail: one status and one body")
    void notLinkedIsOneAnswer() throws Exception {
        when(registrationService.registerPatient(any())).thenThrow(new ResourceNotFoundException(NOT_LINKED));
        String hospital = UUID.randomUUID().toString();

        MvcResult byId = postBody("{\"patientId\":\"" + UUID.randomUUID() + "\",\"hospitalId\":\"" + hospital + "\"}");
        MvcResult byUsername = postBody("{\"patientUsername\":\"someone\",\"hospitalId\":\"" + hospital + "\"}");
        MvcResult byEmail = postBody("{\"patientUsername\":\"someone@example.org\",\"hospitalId\":\"" + hospital + "\"}");

        assertThat(byId.getResponse().getStatus()).isEqualTo(404);
        for (MvcResult other : new MvcResult[] {byUsername, byEmail}) {
            assertThat(other.getResponse().getStatus()).isEqualTo(byId.getResponse().getStatus());
            assertThat(withoutVolatile(other.getResponse().getContentAsString()))
                .isEqualTo(withoutVolatile(byId.getResponse().getContentAsString()));
        }
        assertThat(byId.getResponse().getContentAsString()).doesNotContain("someone");
    }

    @Test
    @DisplayName("an identity without the attestation is a 400 on its field")
    void attestationMissing() throws Exception {
        when(registrationService.registerPatient(any()))
            .thenThrow(new FieldBusinessException("patientPresentAttested", "registration.link.attestationRequired"));

        mockMvc.perform(post("/registrations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"patientId\":\"" + UUID.randomUUID() + "\",\"firstName\":\"A\",\"lastName\":\"B\","
                    + "\"dateOfBirth\":\"1990-01-01\",\"phone\":\"70001234\"}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("a desk out of refusals is told so")
    void limitReached() throws Exception {
        when(registrationService.registerPatient(any()))
            .thenThrow(new BusinessException("registration.link.limitReached"));

        mockMvc.perform(post("/registrations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"patientId\":\"" + UUID.randomUUID() + "\"}"))
            .andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("a link the service makes is a 201 with the registration")
    void linked() throws Exception {
        UUID id = UUID.randomUUID();
        when(registrationService.registerPatient(any()))
            .thenReturn(PatientHospitalRegistrationResponseDTO.builder().id(id).build());

        mockMvc.perform(post("/registrations").contentType(MediaType.APPLICATION_JSON)
                .content("{\"patientId\":\"" + UUID.randomUUID() + "\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.id").value(id.toString()));
    }

    /** The timestamp and the request path differ between two answers by construction. */
    private static String withoutVolatile(String body) {
        return body.replaceAll("\"timestamp\"\\s*:\\s*\"[^\"]*\"", "")
            .replaceAll("\"(path|traceId|correlationId|requestId)\"\\s*:\\s*\"[^\"]*\"", "");
    }
}
