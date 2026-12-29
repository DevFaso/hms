package com.example.hms.controller;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.payload.dto.clinical.labor.LabourBoardResponse;
import com.example.hms.payload.dto.clinical.labor.LabourBoardRowResponse;
import com.example.hms.security.audit.PatientAccessAuditInterceptor;
import com.example.hms.service.LaborService;
import com.example.hms.service.maternity.LabourBoardService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;

import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The labour board's route: who may read it, at which hospital, and whose record it says was read. */
class LabourBoardControllerTest {

    private static final UUID HOSPITAL = UUID.randomUUID();

    private final LaborService laborService = mock(LaborService.class);
    private final ControllerAuthUtils authUtils = mock(ControllerAuthUtils.class);
    private final LabourBoardService boardService = mock(LabourBoardService.class);
    private final Authentication auth = mock(Authentication.class);
    private final LaborWardController controller = new LaborWardController(laborService, authUtils, boardService);

    private static Method route(Class<?> controller, String name) {
        return Arrays.stream(controller.getDeclaredMethods()).filter(m -> m.getName().equals(name)).findFirst()
            .orElseThrow();
    }

    @Test
    @DisplayName("exactly the roles that read labour episodes and partographs: no reception, no administration")
    void theRolesOfEveryLabourRead() {
        String board = route(LaborWardController.class, "board").getAnnotation(PreAuthorize.class).value();

        assertThat(board)
            .isEqualTo(route(LaborWardController.class, "activeEpisodes").getAnnotation(PreAuthorize.class).value())
            .isEqualTo(route(LaborController.class, "getEpisodes").getAnnotation(PreAuthorize.class).value())
            .isEqualTo(route(LaborController.class, "getEntries").getAnnotation(PreAuthorize.class).value())
            .isEqualTo("hasAnyAuthority('ROLE_NURSE','ROLE_MIDWIFE','ROLE_DOCTOR','ROLE_SUPER_ADMIN')");
        assertThat(route(LaborWardController.class, "board").getAnnotation(GetMapping.class).value())
            .containsExactly("/board");
    }

    @Test
    @DisplayName("the board is read at the request's hospital, never one the caller does not act at")
    void readAtTheResolvedHospital() {
        UUID asked = UUID.randomUUID();
        when(authUtils.resolveHospitalScope(auth, asked, true)).thenReturn(HOSPITAL);
        when(boardService.boardAt(HOSPITAL)).thenReturn(board());

        controller.board(asked, auth, new MockHttpServletRequest());

        verify(authUtils).requireAuth(auth);
        verify(boardService).boardAt(HOSPITAL);
    }

    @Test
    @DisplayName("the women shown with their values are named to the access audit; a restricted chart is not")
    void namesTheWomenShownToTheAccessAudit() {
        LabourBoardRowResponse shown = LabourBoardRowResponse.builder().patientId(UUID.randomUUID()).build();
        LabourBoardRowResponse restricted = LabourBoardRowResponse.builder().patientId(UUID.randomUUID()).chartRestricted(true)
            .build();
        when(authUtils.resolveHospitalScope(auth, null, true)).thenReturn(HOSPITAL);
        when(boardService.boardAt(HOSPITAL)).thenReturn(board(shown, restricted));
        MockHttpServletRequest request = new MockHttpServletRequest();

        assertThat(controller.board(null, auth, request).getBody().getRows()).containsExactly(shown, restricted);

        assertThat(request.getAttribute(PatientAccessAuditInterceptor.SHOWN_PATIENTS_ATTRIBUTE))
            .isEqualTo(List.of(shown.getPatientId()));
    }

    private static LabourBoardResponse board(LabourBoardRowResponse... rows) {
        return LabourBoardResponse.builder().generatedAt(LocalDateTime.now()).rows(List.of(rows)).build();
    }
}
