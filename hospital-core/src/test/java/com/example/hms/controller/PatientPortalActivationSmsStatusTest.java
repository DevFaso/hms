package com.example.hms.controller;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.payload.dto.PortalActivationSmsStatusDTO;
import com.example.hms.service.UserRoleHospitalAssignmentService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** QA D4712: the desk reads the activation SMS state at the hospital its request acts at. */
@DisplayName("GET /patients/{id}/portal-activation/sms-status")
class PatientPortalActivationSmsStatusTest {

    private final UserRoleHospitalAssignmentService service = mock(UserRoleHospitalAssignmentService.class);
    private final ControllerAuthUtils authUtils = mock(ControllerAuthUtils.class);
    private final PatientPortalActivationController controller =
        new PatientPortalActivationController(service, authUtils);
    private final Authentication auth = mock(Authentication.class);
    private final UUID patientId = UUID.randomUUID();
    private final UUID hospitalId = UUID.randomUUID();

    @Test
    @DisplayName("answers the state, uncached, for the acting hospital")
    void answersTheState() {
        PortalActivationSmsStatusDTO status = new PortalActivationSmsStatusDTO("ACCEPTED", LocalDateTime.now(),
            "+226*****56", true, false, true);
        when(authUtils.resolveHospitalScope(auth, null, true)).thenReturn(hospitalId);
        when(service.patientActivationSmsStatus(patientId, hospitalId)).thenReturn(Optional.of(status));

        ResponseEntity<PortalActivationSmsStatusDTO> response = controller.smsStatus(patientId, auth);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isEqualTo(status);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
    }

    @Test
    @DisplayName("answers 204 when no SMS was tracked")
    void noContent() {
        when(authUtils.resolveHospitalScope(auth, null, true)).thenReturn(hospitalId);
        when(service.patientActivationSmsStatus(patientId, hospitalId)).thenReturn(Optional.empty());

        assertThat(controller.smsStatus(patientId, auth).getStatusCode().value()).isEqualTo(204);
    }

    @Test
    @DisplayName("QA R108-01: the card's state answers 200, uncached, even with no invitation here")
    void stateAnswersWithoutAnInvitation() {
        when(authUtils.resolveHospitalScope(auth, null, true)).thenReturn(hospitalId);
        when(service.patientActivationState(patientId, hospitalId))
            .thenReturn(com.example.hms.payload.dto.PatientPortalActivationStateDTO.none());

        ResponseEntity<com.example.hms.payload.dto.PatientPortalActivationStateDTO> response =
            controller.state(patientId, auth);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().invitation())
            .isEqualTo(com.example.hms.payload.dto.PatientPortalActivationStateDTO.Invitation.NONE);
        assertThat(response.getBody().availableActions()).isEmpty();
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
    }
}
