package com.example.hms.service.impl;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.OrganizationRegion;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.AuditEventLog;
import com.example.hms.model.Organization;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.superadmin.OrganizationRegionChangeDTO;
import com.example.hms.payload.dto.superadmin.OrganizationRegionResponseDTO;
import com.example.hms.payload.dto.superadmin.OrganizationRegionUpdateRequestDTO;
import com.example.hms.repository.AuditEventLogRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.OrganizationRegionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional
public class OrganizationRegionServiceImpl implements OrganizationRegionService {

    private static final String ENTITY_TYPE_ORGANIZATION = "ORGANIZATION";

    private final OrganizationRepository organizationRepository;
    private final AuditEventLogService auditEventLogService;
    private final AuditEventLogRepository auditEventLogRepository;

    /**
     * The description {@link #recordAudit} writes, read back for the history:
     * "Organization region changed from BF to CI: reason" or
     * "Organization region reaffirmed at BF: reason" (the reason may be absent
     * on rows written before it was required).
     */
    private static final Pattern REGION_AUDIT = Pattern.compile(
        "^Organization region (?:changed from (\\w+) to (\\w+)|reaffirmed at (\\w+))(?:: (.*))?$", Pattern.DOTALL);

    @Override
    @Transactional(readOnly = true)
    public List<OrganizationRegion> listAvailableRegions() {
        return List.of(OrganizationRegion.values());
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrganizationRegionResponseDTO> listOrganizationRegions() {
        return organizationRepository.findAll().stream()
            .sorted(Comparator.comparing(Organization::getName, Comparator.nullsLast(String::compareToIgnoreCase)))
            .map(this::toResponse)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public OrganizationRegionResponseDTO getOrganizationRegion(UUID organizationId) {
        return toResponse(loadOrThrow(organizationId));
    }

    @Override
    public OrganizationRegionResponseDTO updateOrganizationRegion(
        UUID organizationId, OrganizationRegionUpdateRequestDTO request
    ) {
        // QA r82 D4709: the reason is required, on its field (the request DTO
        // says so too; this holds for every caller of the service).
        if (request.getReason() == null || request.getReason().isBlank()) {
            throw new FieldBusinessException("reason", "organizationRegion.reason.required");
        }
        if (!request.isRegionConfirmed()) {
            throw new FieldBusinessException("regionConfirmed", "organizationRegion.confirmation.required");
        }
        Organization org = loadOrThrow(organizationId);
        OrganizationRegion previous = org.getRegion();
        OrganizationRegion next = request.getRegion();

        // Idempotent — a noop update still emits an audit event so the
        // operator's intent is recorded but does not bump updated_at.
        if (previous != next) {
            org.setRegion(next);
            organizationRepository.save(org);
        }

        recordAudit(org, previous, next, request.getReason());
        return toResponse(org);
    }

    /**
     * QA r82 D4709: an organization's region changes, newest first, from the
     * audit rows {@link #updateOrganizationRegion} writes. Read-only; every row
     * is answered (an organization's region changes a handful of times).
     */
    @Override
    @Transactional(readOnly = true)
    public List<OrganizationRegionChangeDTO> getRegionHistory(UUID organizationId) {
        Organization org = loadOrThrow(organizationId);
        return auditEventLogRepository
            .findByEntityTypeAndResourceIdAndEventTypeOrderByEventTimestampDesc(
                ENTITY_TYPE_ORGANIZATION, org.getId().toString(), AuditEventType.ORGANIZATION_REGION_UPDATED)
            .stream()
            .map(OrganizationRegionServiceImpl::toChange)
            .filter(java.util.Objects::nonNull)
            .toList();
    }

    private static OrganizationRegionChangeDTO toChange(AuditEventLog row) {
        String description = row.getEventDescription();
        Matcher m = description == null ? null : REGION_AUDIT.matcher(description);
        if (m == null || !m.matches()) {
            return null;
        }
        OrganizationRegion previous = m.group(1) != null ? regionOrNull(m.group(1)) : null;
        OrganizationRegion next = regionOrNull(m.group(1) != null ? m.group(2) : m.group(3));
        if (next == null) {
            return null;
        }
        String reason = m.group(4);
        return OrganizationRegionChangeDTO.builder()
            .changedAt(row.getEventTimestamp())
            .changedBy(row.getUserName())
            .previousRegion(previous)
            .newRegion(next)
            .reason(reason == null || reason.isBlank() ? null : reason)
            .build();
    }

    private static OrganizationRegion regionOrNull(String code) {
        try {
            return OrganizationRegion.valueOf(code);
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    private Organization loadOrThrow(UUID organizationId) {
        return organizationRepository.findById(organizationId)
            .orElseThrow(() -> new ResourceNotFoundException("organization.notFound", organizationId));
    }

    private OrganizationRegionResponseDTO toResponse(Organization org) {
        return OrganizationRegionResponseDTO.builder()
            .organizationId(org.getId())
            .organizationName(org.getName())
            .organizationCode(org.getCode())
            .region(org.getRegion())
            .build();
    }

    private void recordAudit(Organization org, OrganizationRegion previous,
                             OrganizationRegion next, String reason) {
        try {
            HospitalContext context = HospitalContextHolder.getContextOrEmpty();
            String description = "Organization region "
                + (previous == next ? "reaffirmed at " : "changed from " + previous + " to ") + next
                + (reason != null && !reason.isBlank() ? ": " + reason.trim() : "");
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .userId(context.getPrincipalUserId())
                .userName(context.getPrincipalUsername())
                .eventType(AuditEventType.ORGANIZATION_REGION_UPDATED)
                .eventDescription(description)
                .details(java.util.Map.of("oldRegion", String.valueOf(previous), "newRegion", String.valueOf(next),
                    "reason", reason.strip()))
                .resourceId(org.getId().toString())
                .resourceName(org.getName())
                .entityType(ENTITY_TYPE_ORGANIZATION)
                .status(AuditStatus.SUCCESS)
                .build());
        } catch (RuntimeException ex) {
            // Audit failure must not roll back the region update — match
            // the pattern in OrganizationLifecycleServiceImpl.recordAudit.
            log.error("[ORG-REGION] Failed to record audit event for org {}",
                org.getId(), ex);
        }
    }
}
