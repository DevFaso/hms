package com.example.hms.mapper;

import com.example.hms.model.AuditEventLog;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AuditEventLogResponseDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import com.example.hms.repository.PatientRepository;
import com.example.hms.utility.RoleNames;
import java.util.Locale;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class AuditEventLogMapper {
    private final PatientRepository patientRepository;

    public AuditEventLogResponseDTO toDto(AuditEventLog event) {
        return toDtoInternal(event, true);
    }

    /**
     * MVP-8: per-row mapping for cross-tenant audit search.
     * <p>Skips the {@link PatientRepository#findById} lookup that
     * {@link #resolveResourceName} performs for {@code PATIENT} events,
     * eliminating the N+1 query on a multi-page result set. Falls back
     * to the {@code resourceName} column already denormalised on the
     * entity (or {@code resourceId} when blank) — sufficient for the
     * search-results table where each row links into the patient detail
     * page anyway. (PR #228 review).
     */
    public AuditEventLogResponseDTO toDtoLite(AuditEventLog event) {
        return toDtoInternal(event, false);
    }

    private AuditEventLogResponseDTO toDtoInternal(AuditEventLog event, boolean resolvePatientName) {
        if (event == null) {
            return null;
        }

        User user = event.getUser();
        UserRoleHospitalAssignment assignment = event.getAssignment();

        String resourceName = resolvePatientName
            ? resolveResourceName(event)
            : resolveResourceNameFromColumns(event);
        String hospitalName = resolveHospitalName(event, assignment);
        String roleName = resolveRoleName(event, assignment);

        return AuditEventLogResponseDTO.builder()
            .id(event.getId())
            .userName(getUserFullName(user))
            .hospitalName(hospitalName)
            .roleName(roleName)
            .eventType(event.getEventType() != null ? event.getEventType().name() : null)
            .eventDescription(event.getEventDescription())
            .details(event.getDetails())
            .eventTimestamp(event.getEventTimestamp())
            .ipAddress(event.getIpAddress())
            .status(event.getStatus() != null ? event.getStatus().name() : null)
            .resourceId(shownResourceId(event.getResourceId()))
            .resourceName(resourceName)
            .entityType(event.getEntityType())
            .actorType(event.getActorType() != null ? event.getActorType().name() : null)
            .actorLabel(event.getActorLabel())
            .impersonatorUserId(event.getImpersonatorUserId())
            .impersonatorUsername(event.getImpersonatorUsername())
            .build();
    }

    private String resolveResourceName(AuditEventLog event) {
        if (event.getEntityType() == null || event.getResourceId() == null) {
            return null;
        }
        if ("PATIENT".equals(event.getEntityType().toUpperCase(Locale.ROOT))) {
            try {
                return patientRepository.findById(UUID.fromString(event.getResourceId()))
                    .map(Patient::getFullName).orElse(event.getResourceId());
            } catch (RuntimeException e) {
                return event.getResourceId();
            }
        }
        return shownResourceId(event.getResourceId());
    }

    /** MVP-8 fast path — same fallback chain as {@link #resolveResourceName}
     *  but never hits PatientRepository. */
    /**
     * QA r81: a row written without a resource id stores the writer's
     * placeholder, and the audit search showed it as if it were an id
     * ("Unknown Resource"). A reader gets no id rather than a made-up one.
     */
    static String shownResourceId(String stored) {
        return stored == null || stored.isBlank() || UNKNOWN_RESOURCE.equals(stored) ? null : stored;
    }

    /** The placeholder {@code AuditEventLogServiceImpl} stores for a missing resource id or name. */
    static final String UNKNOWN_RESOURCE = "Unknown Resource";

    private String resolveResourceNameFromColumns(AuditEventLog event) {
        String stored = shownResourceName(event.getResourceName());
        return stored != null ? stored : shownResourceId(event.getResourceId());
    }

    /**
     * QA D4808: the writer's placeholder for a missing name is not a name; a
     * reader gets none (the portal then labels the row by its entity).
     */
    public static String shownResourceName(String stored) {
        return stored == null || stored.isBlank() || UNKNOWN_RESOURCE.equals(stored) ? null : stored;
    }

    private String resolveHospitalName(AuditEventLog event, UserRoleHospitalAssignment assignment) {
        String hospitalName = event.getHospitalName();
        if ((hospitalName == null || hospitalName.isBlank()) && assignment != null && assignment.getHospital() != null) {
            hospitalName = assignment.getHospital().getName();
        }
        return hospitalName;
    }

    private String resolveRoleName(AuditEventLog event, UserRoleHospitalAssignment assignment) {
        String roleName = event.getRoleName();
        if ((roleName == null || roleName.isBlank()) && assignment != null && assignment.getRole() != null) {
            roleName = assignment.getRole().getName();
        }
        // No fallback to the account's raw user_roles links: the first such
        // link is arbitrary and may be a leftover ROLE_PATIENT (QA D132), so a
        // row with no recorded role shows none rather than a wrong one.
        // Bare token or null: a legacy row's "ROLE_X" and "Unknown Role" are
        // normalised here, on the way out, since no write can reach them.
        return RoleNames.bareRole(roleName);
    }

    private String getUserFullName(User user) {
        if (user == null) {
            return null;
        }
        String first = user.getFirstName() != null ? user.getFirstName() : "";
        String last = user.getLastName() != null ? user.getLastName() : "";
        return (first + " " + last).trim();
    }
}
