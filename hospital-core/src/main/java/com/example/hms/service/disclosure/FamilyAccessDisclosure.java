package com.example.hms.service.disclosure;

import com.example.hms.enums.ProxyStatus;
import com.example.hms.model.AuditEventLog;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientProxy;
import com.example.hms.payload.dto.portal.AccessLogEntryDTO;
import com.example.hms.repository.PatientProxyRepository;
import com.example.hms.service.recordaccess.MinorPortalRights;
import com.example.hms.service.recordaccess.ProxyReadAudit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * QA D3451 (proxy-read part): what a patient is told of a read made through family access. The row's actor is
 * the holder of the grant and its time is the read's; this adds, from the row's own details, how that person is
 * related to the patient and which part of the record they opened. Nothing else: the row holds no content.
 *
 * <p>QA D6405 (r94): and the grant the read was made under ({@link #attachGrants}): when it was given, whether it
 * is still open, withdrawn or ended, whether the desk gave it and whether the parent was verified. The patient's
 * own grants only: a grant of another patient is never described.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FamilyAccessDisclosure {

    private final ObjectMapper objectMapper;
    private final PatientProxyRepository proxyRepository;

    /** Adds the relationship and the section read to the entry of a family-access row. */
    public void describe(AuditEventLog event, AccessLogEntryDTO entry) {
        String details = event.getDetails();
        if (details == null || details.isBlank()) {
            return;
        }
        try {
            JsonNode node = objectMapper.readTree(details);
            entry.setRecipientRelationship(text(node, ProxyReadAudit.DETAIL_RELATIONSHIP));
            entry.setAccessedSection(text(node, ProxyReadAudit.DETAIL_SECTION));
            entry.setGrantId(uuid(text(node, ProxyReadAudit.DETAIL_GRANT)));
        } catch (JacksonException unreadable) {
            log.warn("[DISCLOSURE] family-access row {} has unreadable details: {}", event.getId(),
                unreadable.getClass().getSimpleName());
        }
    }

    /**
     * QA D6405 (r94): describes, on the rows of the page the patient reads, the grant each family-access read was
     * made under. One query for the page. A grant that is not this patient's own is left undescribed and its id
     * removed from the row.
     */
    public void attachGrants(UUID patientId, List<AccessLogEntryDTO> entries) {
        if (patientId == null || entries == null || entries.isEmpty()) {
            return;
        }
        Set<UUID> ids = new LinkedHashSet<>();
        for (AccessLogEntryDTO entry : entries) {
            if (entry.getGrantId() != null) {
                ids.add(entry.getGrantId());
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        Map<UUID, PatientProxy> own = new HashMap<>();
        for (PatientProxy grant : proxyRepository.findAllById(ids)) {
            if (grant.getGrantorPatient() != null && patientId.equals(grant.getGrantorPatient().getId())) {
                own.put(grant.getId(), grant);
            }
        }
        for (AccessLogEntryDTO entry : entries) {
            PatientProxy grant = entry.getGrantId() == null ? null : own.get(entry.getGrantId());
            if (grant != null) {
                describeGrant(entry, grant);
            } else {
                entry.setGrantId(null);
            }
        }
    }

    private static void describeGrant(AccessLogEntryDTO entry, PatientProxy grant) {
        ProxyStatus status = effectiveStatus(grant);
        entry.setGrantStatus(status.name());
        entry.setGrantGivenAt(grant.getCreatedAt());
        entry.setGrantEndedAt(endedAt(grant, status));
        entry.setGrantVerifiedParentOrGuardian(grant.isVerifiedParentOrGuardian());
        entry.setGrantGivenAtDesk(grant.getGrantedByStaffUserId() != null);
    }

    /**
     * An active grant past its end date, or given during minority to a patient now 18, is said ended, as the
     * patient's list of accesses says it.
     */
    private static ProxyStatus effectiveStatus(PatientProxy grant) {
        if (grant.getStatus() == ProxyStatus.ACTIVE && (pastEndDate(grant) || majorityOf(grant) != null)) {
            return ProxyStatus.EXPIRED;
        }
        return grant.getStatus() == null ? ProxyStatus.ACTIVE : grant.getStatus();
    }

    private static boolean pastEndDate(PatientProxy grant) {
        return grant.getExpiresAt() != null && grant.getExpiresAt().isBefore(LocalDateTime.now(ZoneId.systemDefault()));
    }

    /** The 18th birthday that ended a grant given during minority; null when it did not end that way. */
    private static LocalDateTime majorityOf(PatientProxy grant) {
        Patient grantor = grant.getGrantorPatient();
        LocalDate dateOfBirth = grantor == null ? null : grantor.getDateOfBirth();
        if (dateOfBirth == null
            || !MinorPortalRights.lapsedAtMajority(dateOfBirth, grant.getCreatedAt(), LocalDate.now(ZoneId.systemDefault()))) {
            return null;
        }
        return dateOfBirth.plusYears(MinorPortalRights.AGE_OF_MAJORITY).atStartOfDay();
    }

    private static LocalDateTime endedAt(PatientProxy grant, ProxyStatus status) {
        return switch (status) {
            case REVOKED -> grant.getRevokedAt();
            case EXPIRED -> {
                LocalDateTime majority = pastEndDate(grant) ? null : majorityOf(grant);
                yield majority != null ? majority : grant.getExpiresAt();
            }
            case ACTIVE -> null;
        };
    }

    private static UUID uuid(String value) {
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException notAnId) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isString() && !value.asString().isBlank() ? value.asString() : null;
    }
}
