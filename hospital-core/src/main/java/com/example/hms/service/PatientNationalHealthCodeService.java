package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.repository.PatientRepository;
import com.example.hms.security.NationalHealthCode;
import com.example.hms.utility.RoleValidator;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The national health code of a patient record: who writes it, who finds a patient by it, and what
 * happens when two records hold the same one.
 *
 * <ul>
 *   <li><b>Never a link.</b> A code that another record holds is shown to the person at the desk, who
 *       compares the other identity details and decides. Nothing here merges, links or registers a
 *       patient, and the code is not unique in the database.</li>
 *   <li><b>The caller's scope only.</b> Every read goes through the scoped patient queries (an active
 *       registration at a hospital of the caller) and through the rule of the patient search
 *       ({@code isFindableByPatientSearch}). A record of another tenant is neither shown nor counted:
 *       there is no "held elsewhere" answer, so the code cannot be used to ask whether a person is known
 *       to another organisation.</li>
 *   <li><b>Masked.</b> Ordinary answers carry the end of the code; the whole code is read through
 *       {@link #reveal}, which is audited.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class PatientNationalHealthCodeService {
    /** Who writes the code and reads it whole: the roles that edit a patient's identity. */
    private static final Set<String> EDITORS = Set.of("ROLE_RECEPTIONIST", "ROLE_NURSE", "ROLE_MIDWIFE",
        "ROLE_DOCTOR", "ROLE_HOSPITAL_ADMIN", "ROLE_SUPER_ADMIN");
    /** Who finds a patient by the code: the roles of the patient search, which this adds a term to. */
    static final Set<String> SEARCHERS = PatientNationalUniqueIdService.SEARCHERS;
    private static final int PAGE = 200;
    private static final int MAX_REASON = 1000;

    private final PatientRepository patients;
    private final RoleValidator roles;
    private final EntityManager entityManager;
    private final ObjectProvider<RequiredAuditEventLogPort> audit;

    /**
     * A record of the caller's scope that already holds the code: what the desk compares with the patient
     * in front of them, and nothing else (no contact detail, no clinical field, not the code).
     */
    public record Match(UUID id, String firstName, String middleName, String lastName, java.time.LocalDate dateOfBirth,
                        String gender, String mrn) {
    }

    /** The records of the caller's scope that already hold the code. */
    public record DuplicateWarning(List<Match> matches) {
        public boolean duplicate() { return !matches.isEmpty(); }
    }

    /** Does not carry the code or its lookup entry, including in its generated toString. */
    public record Change(boolean changed, String operation, String reason) {
        public static Change unchanged() { return new Change(false, "", null); }
    }

    /** Whether another record of the caller's scope holds the code, before it is saved. Reads only. */
    @Transactional(readOnly = true)
    public DuplicateWarning check(String input, UUID excludePatientId) {
        requireEditor();
        UUID hospitalId = roles.requireActiveHospitalId();
        if (excludePatientId != null) requirePatient(excludePatientId);
        String canonical = NationalHealthCode.normalize(input);
        if (canonical == null) return new DuplicateWarning(List.of());
        return new DuplicateWarning(holders(canonical, excludePatientId).stream()
            .map(patient -> new Match(patient.getId(), patient.getFirstName(), patient.getMiddleName(),
                patient.getLastName(), patient.getDateOfBirth(), patient.getGender(),
                hospitalId == null ? null : patient.getMrnForHospital(hospitalId))).toList());
    }

    /**
     * The patients of the caller's scope whose code is exactly the one typed: identity only, for the person
     * who searched to compare with the patient in front of them. A list that filters its rows in the
     * browser asks this, as it cannot match a code its rows do not carry.
     */
    @Transactional(readOnly = true)
    public List<PatientResponseDTO> search(String input) {
        if (!NationalHealthCode.isCandidate(input) || !callerHolds(SEARCHERS)) return List.of();
        UUID hospitalId = roles.requireActiveHospitalId();
        return holders(NationalHealthCode.normalize(input), null).stream()
            .map(patient -> identityMatch(patient, hospitalId)).toList();
    }

    /**
     * The patients of the caller's scope whose code is exactly {@code term}, for the free patient search
     * (the desk types the code of a referral into the one search box). Empty, never an error, when the
     * term cannot be a code or the caller is not one of the roles of the patient search. The code itself
     * never leaves this method; the caller lists the patients, under the filters of its own search.
     */
    @Transactional(readOnly = true)
    public List<Patient> matchesForSearch(String term) {
        if (!NationalHealthCode.isCandidate(term) || !callerHolds(SEARCHERS)) return List.of();
        return holders(NationalHealthCode.normalize(term), null);
    }

    /** The whole code of one patient, for a role that edits identity. Audited, or not answered. */
    @Transactional
    public String reveal(UUID patientId) {
        requireEditor();
        UUID hospitalId = roles.requireActiveHospitalId();
        Patient patient = requirePatient(patientId);
        recordAudit(patient, hospitalId, "SHOW_FULL", null);
        return patient.getNationalHealthCode();
    }

    /**
     * Called inside the create/replace/patch transaction, before the save. {@code null} keeps what is
     * stored; blank clears it. A code another record of the caller's scope holds is saved only on an
     * explicit decision with a reason, which the audit keeps.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Change prepare(Patient patient, String input, boolean allowDuplicate, String reason) {
        if (input == null) return Change.unchanged();
        requireEditor();
        roles.requireActiveHospitalId();
        if (patient.getId() != null) requirePatient(patient.getId());
        String canonical = NationalHealthCode.normalize(input);
        String stored = blankToNull(patient.getNationalHealthCode());
        if (Objects.equals(canonical, stored)) return Change.unchanged();
        String safeReason = null;
        if (canonical != null) {
            // One fixed, transaction-scoped lock: two desks saving the same code at once see each other.
            // Neither the code nor its lookup entry becomes a lock key or an SQL literal.
            boolean postgres = entityManager.unwrap(org.hibernate.Session.class).doReturningWork(connection ->
                connection.getMetaData().getDatabaseProductName().equals("PostgreSQL"));
            if (postgres) entityManager.createNativeQuery("SELECT pg_advisory_xact_lock(732104323)").getSingleResult();
            if (!holders(canonical, patient.getId()).isEmpty()) {
                if (!allowDuplicate) throw field("patient.healthCode.duplicateOverrideRequired");
                if (reason == null || reason.isBlank()) throw field("patient.healthCode.reasonRequired");
                if (reason.length() > MAX_REASON) throw field("patient.healthCode.reasonTooLong");
                safeReason = NationalHealthCode.auditReason(reason, canonical);
            }
        }
        String operation;
        if (canonical == null) operation = "CLEAR";
        else operation = stored == null ? "CREATE" : "UPDATE";
        // The lookup entry follows the value on the write (PatientIdentifierIndexListener).
        patient.setNationalHealthCode(canonical);
        return new Change(true, operation, safeReason);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void complete(Patient patient, Change change, UUID hospitalId) {
        if (!change.changed()) return;
        recordAudit(patient, hospitalId, change.operation(), change.reason());
    }

    /** Every record of the caller's scope, findable by its patient search, that holds exactly this code. */
    private List<Patient> holders(String canonical, UUID exclude) {
        Map<UUID, Patient> matches = new LinkedHashMap<>();
        for (String entry : NationalHealthCode.candidates(canonical)) {
            patients.findByNationalHealthCodeBidxInScope(entry).forEach(patient -> keep(matches, patient, canonical));
        }
        // Codes with no lookup entry yet (no index key, or a row the index has not reached): the stored
        // values are read a page a query and compared here; only a record that matches is loaded.
        Set<UUID> unindexed = new java.util.LinkedHashSet<>();
        UUID after = new UUID(0, 0);
        boolean firstPage = true;
        while (true) {
            List<Object[]> page = patients.findUnindexedNationalHealthCodeCandidatesInScope(after, firstPage);
            for (Object[] row : page) {
                if (NationalHealthCode.matches(canonical, readStored((String) row[1]))) {
                    unindexed.add(UUID.fromString((String) row[0]));
                }
            }
            if (page.size() < PAGE) break;
            after = UUID.fromString((String) page.getLast()[0]);
            firstPage = false;
        }
        unindexed.removeAll(matches.keySet());
        for (UUID id : unindexed) {
            patients.findNationalIdPatientInScope(id).forEach(patient -> keep(matches, patient, canonical));
        }
        if (exclude != null) matches.remove(exclude);
        matches.values().removeIf(patient -> !patients.isFindableByPatientSearch(patient.getId()));
        return List.copyOf(matches.values());
    }

    /** A stored value as the record would give it; one that cannot be read matches nothing and stops no other row. */
    private static String readStored(String column) {
        try {
            return STORED.convertToEntityAttribute(column);
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    private static final com.example.hms.security.EncryptedStringConverter STORED =
        new com.example.hms.security.EncryptedStringConverter();

    private static void keep(Map<UUID, Patient> matches, Patient patient, String canonical) {
        String stored;
        try {
            stored = patient.getNationalHealthCode();
        } catch (RuntimeException unreadable) {
            return; // a value that cannot be decrypted matches nothing, and stops no other row
        }
        if (NationalHealthCode.matches(canonical, stored)) matches.put(patient.getId(), patient);
    }

    /** A match is identity only; it must not become another clinical-record read surface. */
    private static PatientResponseDTO identityMatch(Patient patient, UUID hospitalId) {
        return com.example.hms.mapper.PatientMapper.withIdentityStatus(PatientResponseDTO.builder(), patient)
            .id(patient.getId()).firstName(patient.getFirstName())
            .lastName(patient.getLastName()).middleName(patient.getMiddleName()).dateOfBirth(patient.getDateOfBirth())
            .gender(patient.getGender())
            .mrn(hospitalId == null ? null : patient.getMrnForHospital(hospitalId))
            .nationalHealthCodeMasked(NationalHealthCode.masked(patient.getNationalHealthCode())).build();
    }

    private Patient requirePatient(UUID id) {
        roles.requireActiveHospitalId();
        if (!patients.isFindableByPatientSearch(id)) throw new ResourceNotFoundException("patient.notFound", id);
        return patients.findByIdUnscoped(id).orElseThrow(() -> new ResourceNotFoundException("patient.notFound", id));
    }

    private void recordAudit(Patient patient, UUID hospitalId, String operation, String reason) {
        UUID actorId = com.example.hms.security.PrincipalUserIds.of(SecurityContextHolder.getContext().getAuthentication())
            .orElseThrow(() -> new AccessDeniedException("Access denied"));
        audit.getObject().logRequiredEvent(AuditEventRequestDTO.builder()
            .userId(actorId)
            .eventType("SHOW_FULL".equals(operation) ? AuditEventType.PATIENT_ACCESS : AuditEventType.PATIENT_UPDATE)
            .status(AuditStatus.SUCCESS)
            .entityType("PATIENT").patientId(patient.getId()).resourceId(patient.getId().toString())
            .hospitalId(hospitalId).eventDescription("Patient national health code: " + operation)
            .details(reason == null ? null : Map.of("overrideReason", reason)).build());
    }

    private static boolean callerHolds(Set<String> roles) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.isAuthenticated() && authentication.getAuthorities().stream()
            .anyMatch(authority -> roles.contains(authority.getAuthority()));
    }

    private static void requireEditor() {
        if (!callerHolds(EDITORS)) throw new AccessDeniedException("Access denied");
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static FieldBusinessException field(String key) {
        return new FieldBusinessException(NationalHealthCode.FIELD, key);
    }
}
