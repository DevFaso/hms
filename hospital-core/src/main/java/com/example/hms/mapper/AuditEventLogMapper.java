package com.example.hms.mapper;

import com.example.hms.enums.AuditEventType;
import com.example.hms.model.AuditEventLog;
import com.example.hms.repository.EncounterRepository;
import java.util.UUID;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AuditEventLogResponseDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import com.example.hms.security.audit.AuditSubjectNames;
import com.example.hms.utility.RoleNames;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.regex.Matcher;
import org.springframework.data.domain.Page;

@Component
@RequiredArgsConstructor
public class AuditEventLogMapper {
    private final AuditSubjectNames subjectNames;
    private final EncounterRepository encounters;
    private static final java.util.regex.Pattern LEGACY_FEE = java.util.regex.Pattern.compile(
        "^Consultation fee not repeated on admission [0-9a-f-]{36}: (billing pending|already billed) on visit "
            + "([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$");

    private enum View { STANDARD, LITE, CSV }
    private record VisitKey(UUID visit, UUID hospital, UUID patient) {}

    private static Matcher legacyFee(AuditEventLog event) {
        if (event.getDisplayEventType() != AuditEventType.CONSULTATION_FEE_NOT_REPEATED
                || event.getEventType() != AuditEventType.ENCOUNTER_UPDATE || event.getEventDescription() == null) {
            return null;
        }
        var old = LEGACY_FEE.matcher(event.getEventDescription());
        return old.matches() ? old : null;
    }

    private static VisitKey key(AuditEventLog event, Matcher old) {
        return new VisitKey(UUID.fromString(old.group(2)), event.getHospitalId(), event.getPatientId());
    }

    private Map<VisitKey, String> visitCodes(List<AuditEventLog> events) {
        var keys = new HashSet<VisitKey>();
        for (var event : events) {
            var old = legacyFee(event);
            if (old != null && event.getHospitalId() != null && event.getPatientId() != null) {
                keys.add(key(event, old));
            }
        }
        if (keys.isEmpty()) {
            return Map.of();
        }
        var codes = new HashMap<VisitKey, String>();
        for (var row : encounters.auditVisitCodes(keys.stream().map(VisitKey::visit).distinct().toList(),
                keys.stream().map(VisitKey::hospital).distinct().toList(),
                keys.stream().map(VisitKey::patient).distinct().toList())) {
            // The IN predicates restrict each column independently. Require the exact original tuple.
            var tuple = new VisitKey(row.getVisitId(), row.getHospitalId(), row.getPatientId());
            if (keys.contains(tuple) && row.getCode() != null && !row.getCode().isBlank()) {
                codes.put(tuple, row.getCode());
            }
        }
        return codes;
    }

    private String description(AuditEventLog event, AuditSubjectNames.Names names, Map<VisitKey, String> codes) {
        var old = legacyFee(event);
        if (old == null) {
            return names.text(event, event.getEventDescription());
        }
        String code = codes.getOrDefault(key(event, old), "—");
        return "billing pending".equals(old.group(1))
            ? "Consultation fee not repeated: billing pending on visit " + code
            : "Consultation fee not repeated: already billed on visit " + code;
    }

    public AuditEventLogResponseDTO toDto(AuditEventLog event) {
        return event == null ? null : toDtoInternal(event, View.STANDARD, subjectNames.of(event), visitCodes(List.of(event)));
    }

    /**
     * MVP-8: per-row mapping for cross-tenant audit search. The resource name
     * is the one the row keeps (or its id when it keeps none), where
     * {@link #toDto} shows the id for anything but a patient.
     */
    public AuditEventLogResponseDTO toDtoLite(AuditEventLog event) {
        return event == null ? null : toDtoInternal(event, View.LITE, subjectNames.of(event), visitCodes(List.of(event)));
    }

    /**
     * {@link #toDtoLite} for a whole page. The names the rows refer to are
     * looked up once for the page (one query for patients, one for accounts),
     * not once per row (PR #228 review).
     */
    public List<AuditEventLogResponseDTO> toDtosLite(List<AuditEventLog> events) {
        var names = subjectNames.of(events);
        var codes = visitCodes(events);
        return events.stream().map(event -> toDtoInternal(event, View.LITE, names, codes)).toList();
    }

    public Page<AuditEventLogResponseDTO> toPage(Page<AuditEventLog> page) {
        var names = subjectNames.of(page.getContent());
        var codes = visitCodes(page.getContent());
        return page.map(event -> toDtoInternal(event, View.STANDARD, names, codes));
    }

    public List<AuditEventLogResponseDTO> toCsvRows(List<AuditEventLog> events) {
        var names = subjectNames.of(events);
        return events.stream().map(event -> toDtoInternal(event, View.CSV, names, Map.of())).toList();
    }

    private AuditEventLogResponseDTO toDtoInternal(AuditEventLog event, View view,
                                                   AuditSubjectNames.Names names, Map<VisitKey, String> codes) {
        User user = event.getUser();
        UserRoleHospitalAssignment assignment = event.getAssignment();

        String resourceName = view == View.STANDARD
            ? resolveResourceName(event, names)
            : resolveResourceNameFromColumns(event, names);
        String hospitalName = resolveHospitalName(event, assignment);
        String roleName = resolveRoleName(event, assignment);

        return AuditEventLogResponseDTO.builder()
            .id(event.getId())
            .userName(getUserFullName(user))
            .hospitalName(hospitalName)
            .roleName(roleName)
            .eventType(event.getDisplayEventType() != null ? event.getDisplayEventType().name() : null)
            .eventDescription(view == View.CSV ? null : description(event, names, codes))
            .details(view == View.CSV ? null : names.details(event,
                com.example.hms.security.audit.LabAuditDetails.safe(event.getEventType(), event.getDetails())))
            .eventTimestamp(event.getEventTimestamp())
            .ipAddress(event.getIpAddress())
            .status(event.getStatus() != null ? event.getStatus().name() : null)
            .resourceId(shownResourceId(event.getResourceId()))
            .resourceName(resourceName)
            .entityType(event.getEntityType())
            .entityName(entityName(event))
            .actorType(event.getActorType() != null ? event.getActorType().name() : null)
            .actorLabel(event.getActorLabel())
            .impersonatorUserId(event.getImpersonatorUserId())
            .impersonatorUsername(event.getImpersonatorUsername())
            .build();
    }

    private String resolveResourceName(AuditEventLog event, AuditSubjectNames.Names names) {
        if (event.getEntityType() == null || event.getResourceId() == null) {
            return null;
        }
        if ("PATIENT".equalsIgnoreCase(event.getEntityType())) {
            String name = names.patientName(event);
            return name != null ? name : event.getResourceId();
        }
        return shownResourceId(event.getResourceId());
    }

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

    /**
     * The name the row keeps, with the patient or account it refers to read as
     * a name; a row that keeps none shows its resource id.
     */
    private String resolveResourceNameFromColumns(AuditEventLog event, AuditSubjectNames.Names names) {
        String stored = shownResourceName(names.text(event, event.getResourceName()));
        return stored != null ? stored : shownResourceId(event.getResourceId());
    }

    /**
     * QA D4808: the writer's placeholder for a missing name is not a name; a
     * reader gets none (the portal then labels the row by its entity).
     */
    public static String shownResourceName(String stored) {
        return stored == null || stored.isBlank() || UNKNOWN_RESOURCE.equals(stored) ? null : stored;
    }

    /**
     * The entities whose writers keep the record's own name on the row (a hospital's, an
     * organisation's, a release window's, an instrument's code). The list is closed on purpose:
     * a row about a person keeps a reference, never a name, and many other writers keep an id,
     * a path or the entity type itself where a name would go.
     */
    private static final java.util.Set<String> NAMED_ENTITIES =
        java.util.Set.of("HOSPITAL", "ORGANIZATION", "PLATFORM_RELEASE_WINDOW", "PRO_INSTRUMENT");

    private static final java.util.regex.Pattern RECORD_ID = java.util.regex.Pattern.compile(
        "[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

    /**
     * Which record the row is about, by name: read from the row's own column, so a page costs no
     * query and shows the name as it was when the event happened. Null when the row keeps no
     * name: the writer's placeholder, the entity type itself, an id, a reference to a person, or
     * the route a read was served from (the cross-tenant read audit keeps its view there).
     */
    static String entityName(AuditEventLog event) {
        String type = event.getEntityType();
        if (type == null || !NAMED_ENTITIES.contains(type.toUpperCase(java.util.Locale.ROOT))) {
            return null;
        }
        String stored = shownResourceName(event.getResourceName());
        if (stored == null) {
            return null;
        }
        String name = stored.trim();
        if (name.equalsIgnoreCase(type) || name.equals(event.getResourceId())
                || name.startsWith("/") || name.indexOf('?') >= 0
                || RECORD_ID.matcher(name).find()
                || com.example.hms.security.audit.AuditSubjectRef.hasReference(name)) {
            return null;
        }
        return name;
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
