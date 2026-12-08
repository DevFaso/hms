package com.example.hms.security.audit;

import com.example.hms.controller.PatientPortalController;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.ProxyRelationship;
import com.example.hms.payload.dto.portal.ProxyGrantRequestDTO;
import com.example.hms.payload.dto.portal.ProxyResponseDTO;
import com.example.hms.service.PatientPortalService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA D4283: giving and withdrawing family access was logged as the bare route
 * (« POST /me/patient/proxies »), with neither the person who received the
 * access nor what they may read. The grant's row now names both; the
 * withdrawal names the grant.
 */
class FamilyAccessAuditDetailTest {

    private final PatientPortalService portal = mock(PatientPortalService.class);
    private final PatientPortalController controller =
        new PatientPortalController(portal, null, null, null, null, null);
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @BeforeEach
    void inARequest() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void outOfIt() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void theGrantRowNamesTheBeneficiaryTheRelationshipAndTheSections() {
        UUID grantId = UUID.randomUUID();
        UUID grantor = UUID.randomUUID();
        ProxyResponseDTO granted = new ProxyResponseDTO();
        granted.setId(grantId);
        granted.setGrantorPatientId(grantor);
        UUID beneficiary = UUID.randomUUID();
        granted.setProxyUserId(beneficiary);
        granted.setProxyUsername("moussa.aidant");
        granted.setRelationship(ProxyRelationship.values()[0]);
        granted.setPermissions("MEDICATIONS");
        when(portal.grantProxy(any(), any())).thenReturn(granted);

        controller.grantProxy(null, new ProxyGrantRequestDTO());

        WriteAuditDetail.Detail detail = WriteAuditDetail.of(request);
        assertThat(detail).isNotNull();
        assertThat(detail.eventType()).isEqualTo(AuditEventType.CONSENT_GRANTED);
        assertThat(detail.resourceId()).isEqualTo(grantId);
        assertThat(detail.patientId()).isEqualTo(grantor);
        assertThat(detail.subjectUserId()).isEqualTo(beneficiary);
        assertThat(detail.details())
            // The row refers to the account; the sign-in name is read when the row is shown.
            .containsEntry("beneficiary", AuditSubjectRef.USERNAME)
            .doesNotContainValue("moussa.aidant")
            .containsEntry("relationship", ProxyRelationship.values()[0].name())
            .containsEntry("sections", "MEDICATIONS");
    }

    @Test
    void theWithdrawalRowNamesTheGrant() {
        UUID grantId = UUID.randomUUID();

        controller.revokeProxy(null, grantId);

        WriteAuditDetail.Detail detail = WriteAuditDetail.of(request);
        assertThat(detail.eventType()).isEqualTo(AuditEventType.CONSENT_REVOKED);
        assertThat(detail.resourceId()).isEqualTo(grantId);
    }
}
