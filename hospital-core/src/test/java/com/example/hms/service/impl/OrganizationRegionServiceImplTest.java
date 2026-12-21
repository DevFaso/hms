package com.example.hms.service.impl;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.OrganizationRegion;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Organization;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.superadmin.OrganizationRegionResponseDTO;
import com.example.hms.payload.dto.superadmin.OrganizationRegionUpdateRequestDTO;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.service.AuditEventLogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("OrganizationRegionServiceImpl (MVP-9)")
class OrganizationRegionServiceImplTest {

    private OrganizationRepository organizationRepository;
    private AuditEventLogService auditEventLogService;
    private com.example.hms.repository.AuditEventLogRepository auditEventLogRepository;
    private OrganizationRegionServiceImpl service;

    @BeforeEach
    void setUp() {
        organizationRepository = mock(OrganizationRepository.class);
        auditEventLogService = mock(AuditEventLogService.class);
        auditEventLogRepository = mock(com.example.hms.repository.AuditEventLogRepository.class);
        service = new OrganizationRegionServiceImpl(organizationRepository, auditEventLogService, auditEventLogRepository);
    }

    private Organization org(String name, String code, OrganizationRegion region) {
        Organization o = new Organization();
        o.setId(UUID.randomUUID());
        o.setName(name);
        o.setCode(code);
        o.setRegion(region);
        return o;
    }

    @Test
    @DisplayName("listAvailableRegions returns the full enum catalogue")
    void listAvailableRegions_returnsCatalogue() {
        List<OrganizationRegion> regions = service.listAvailableRegions();
        assertThat(regions)
            .containsExactly(OrganizationRegion.values())
            .contains(OrganizationRegion.BF, OrganizationRegion.EU, OrganizationRegion.OTHER);
    }

    @Test
    @DisplayName("listOrganizationRegions returns rows sorted by name")
    void listOrganizationRegions_sortedByName() {
        when(organizationRepository.findAll()).thenReturn(List.of(
            org("Zeta Hospital", "ZHO", OrganizationRegion.US),
            org("Alpha Clinic", "ACL", OrganizationRegion.BF),
            org("midcap Health", "MHL", OrganizationRegion.SN)));

        List<OrganizationRegionResponseDTO> rows = service.listOrganizationRegions();

        assertThat(rows).extracting(OrganizationRegionResponseDTO::getOrganizationName)
            .containsExactly("Alpha Clinic", "midcap Health", "Zeta Hospital");
    }

    @Test
    @DisplayName("getOrganizationRegion throws ResourceNotFoundException when org missing")
    void getOrganizationRegion_unknown_throws() {
        UUID id = UUID.randomUUID();
        when(organizationRepository.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getOrganizationRegion(id))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("updateOrganizationRegion changes the region, persists, and emits audit")
    void updateOrganizationRegion_changesAndAudits() {
        Organization existing = org("Beta Clinic", "BCL", OrganizationRegion.BF);
        when(organizationRepository.findById(existing.getId())).thenReturn(Optional.of(existing));

        OrganizationRegionResponseDTO result = service.updateOrganizationRegion(
            existing.getId(),
            OrganizationRegionUpdateRequestDTO.builder().regionConfirmed(true)
                .region(OrganizationRegion.SN)
                .reason("Tenant relocated to Senegal jurisdiction")
                .build());

        assertThat(result.getRegion()).isEqualTo(OrganizationRegion.SN);
        verify(organizationRepository, times(1)).save(existing);

        ArgumentCaptor<AuditEventRequestDTO> auditCaptor =
            ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(auditCaptor.capture());
        AuditEventRequestDTO audit = auditCaptor.getValue();
        assertThat(audit.getEventType()).isEqualTo(AuditEventType.ORGANIZATION_REGION_UPDATED);
        assertThat(audit.getResourceId()).isEqualTo(existing.getId().toString());
        assertThat(audit.getEventDescription())
            .contains("BF").contains("SN").contains("Senegal jurisdiction");
    }

    @Test
    @DisplayName("updateOrganizationRegion is a noop save when region is unchanged but still audits")
    void updateOrganizationRegion_unchanged_skipsSaveButAudits() {
        Organization existing = org("Gamma Hospital", "GHL", OrganizationRegion.BF);
        when(organizationRepository.findById(existing.getId())).thenReturn(Optional.of(existing));

        service.updateOrganizationRegion(
            existing.getId(),
            OrganizationRegionUpdateRequestDTO.builder().regionConfirmed(true)
                .region(OrganizationRegion.BF)
                .reason("Annual residency review")
                .build());

        verify(organizationRepository, never()).save(any(Organization.class));
        ArgumentCaptor<AuditEventRequestDTO> auditCaptor =
            ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(auditCaptor.capture());
        assertThat(auditCaptor.getValue().getEventDescription()).contains("reaffirmed");
    }

    @Test
    @DisplayName("updateOrganizationRegion swallows audit failures so the update succeeds")
    void updateOrganizationRegion_auditFailure_doesNotPropagate() {
        Organization existing = org("Delta Hospital", "DHL", OrganizationRegion.BF);
        when(organizationRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        when(auditEventLogService.logEvent(any(AuditEventRequestDTO.class)))
            .thenThrow(new RuntimeException("audit-store-down"));

        OrganizationRegionResponseDTO result = service.updateOrganizationRegion(
            existing.getId(),
            OrganizationRegionUpdateRequestDTO.builder().regionConfirmed(true)
                .region(OrganizationRegion.EU)
                .reason("GDPR migration")
                .build());

        assertThat(result.getRegion()).isEqualTo(OrganizationRegion.EU);
        verify(organizationRepository, times(1)).save(existing);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.NullAndEmptySource
    @org.junit.jupiter.params.provider.ValueSource(strings = {"   "})
    @DisplayName("QA r82 D4709: a region change without a reason is refused on reason; nothing is saved or audited")
    void updateOrganizationRegion_withoutReason_isRefused(String reason) {
        Organization existing = org("R82PLAT", "R82PLAT", OrganizationRegion.BF);
        when(organizationRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        UUID id = existing.getId();
        OrganizationRegionUpdateRequestDTO request = OrganizationRegionUpdateRequestDTO.builder().regionConfirmed(true)
            .region(OrganizationRegion.CI).reason(reason).build();

        assertThatThrownBy(() -> service.updateOrganizationRegion(id, request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("field").isEqualTo("reason");
        assertThat(existing.getRegion()).isEqualTo(OrganizationRegion.BF);
        verify(organizationRepository, never()).save(any(Organization.class));
        verify(auditEventLogService, never()).logEvent(any(AuditEventRequestDTO.class));
    }

    @Test
    @DisplayName("QA r82 D4709: the region history reads the audit rows back, newest first, with who, from, to and why")
    void getRegionHistory_readsTheAuditRows() {
        Organization existing = org("R82PLAT", "R82PLAT", OrganizationRegion.CI);
        when(organizationRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        java.time.LocalDateTime now = java.time.LocalDateTime.of(2026, 11, 28, 10, 0);
        when(auditEventLogRepository.findByEntityTypeAndResourceIdAndEventTypeOrderByEventTimestampDesc(
                "ORGANIZATION", existing.getId().toString(), AuditEventType.ORGANIZATION_REGION_UPDATED))
            .thenReturn(List.of(
                auditRow("Organization region changed from BF to CI: Siège transféré à Abidjan: bail signé", now, "superadmin"),
                auditRow("Organization region reaffirmed at BF", now.minusDays(1), "qa.super"),
                auditRow("something else entirely", now.minusDays(2), "x")));

        var history = service.getRegionHistory(existing.getId());

        assertThat(history).hasSize(2);
        assertThat(history.get(0).getPreviousRegion()).isEqualTo(OrganizationRegion.BF);
        assertThat(history.get(0).getNewRegion()).isEqualTo(OrganizationRegion.CI);
        assertThat(history.get(0).getReason()).isEqualTo("Siège transféré à Abidjan: bail signé");
        assertThat(history.get(0).getChangedBy()).isEqualTo("superadmin");
        assertThat(history.get(0).getChangedAt()).isEqualTo(now);
        assertThat(history.get(1).getPreviousRegion()).isNull();
        assertThat(history.get(1).getNewRegion()).isEqualTo(OrganizationRegion.BF);
        assertThat(history.get(1).getReason()).isNull();
    }

    @Test
    @DisplayName("QA r82 D4709: what updateOrganizationRegion writes is what the history reads")
    void getRegionHistory_roundTripsTheWrittenDescription() {
        Organization existing = org("R82PLAT", "R82PLAT", OrganizationRegion.BF);
        when(organizationRepository.findById(existing.getId())).thenReturn(Optional.of(existing));
        service.updateOrganizationRegion(existing.getId(), OrganizationRegionUpdateRequestDTO.builder().regionConfirmed(true)
            .region(OrganizationRegion.CI).reason("  Relocalisation  ").build());
        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        when(auditEventLogRepository.findByEntityTypeAndResourceIdAndEventTypeOrderByEventTimestampDesc(
                any(), any(), any()))
            .thenReturn(List.of(auditRow(audit.getValue().getEventDescription(), java.time.LocalDateTime.now(), "u")));

        var history = service.getRegionHistory(existing.getId());

        assertThat(history).singleElement().satisfies(change -> {
            assertThat(change.getPreviousRegion()).isEqualTo(OrganizationRegion.BF);
            assertThat(change.getNewRegion()).isEqualTo(OrganizationRegion.CI);
            assertThat(change.getReason()).isEqualTo("Relocalisation");
        });
    }

    private static com.example.hms.model.AuditEventLog auditRow(String description, java.time.LocalDateTime at, String user) {
        com.example.hms.model.AuditEventLog row = new com.example.hms.model.AuditEventLog();
        row.setEventType(AuditEventType.ORGANIZATION_REGION_UPDATED);
        row.setEventDescription(description);
        row.setEventTimestamp(at);
        row.setUserName(user);
        return row;
    }

    @Test
    void refusesUnconfirmedRegionChange() {
        var request = OrganizationRegionUpdateRequestDTO.builder().region(OrganizationRegion.CI).reason("Review").build();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.updateOrganizationRegion(UUID.randomUUID(), request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "regionConfirmed");
    }
}
