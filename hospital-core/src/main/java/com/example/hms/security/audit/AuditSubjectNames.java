package com.example.hms.security.audit;

import com.example.hms.enums.AuditEventType;
import com.example.hms.model.AuditEventLog;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientProxy;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.PatientProxyRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;

/**
 * The names an audit row refers to, looked up when the row is read.
 *
 * <p>A new audit row keeps a reference to the patient or the account it is
 * about ({@link AuditSubjectRef}), not the name. Every surface that shows audit
 * text to a reader passes it through here, so the reader sees the same
 * sentence as before, with the name as the record holds it today.
 *
 * <p>Who may read a row is decided where the rows are selected, as before:
 * this class adds nothing to that and takes nothing away.
 *
 * <h2>A reference is read only where the row itself vouches for it</h2>
 * The text of a row is never trusted on its own, whenever the row was written.
 * A reference is replaced by a name only when it points at the record the
 * row's own typed columns say the row is about:
 * <ul>
 *   <li>a patient reference: the row's {@code patient_id}, or the resource id
 *       of a PATIENT row;</li>
 *   <li>an account reference: the resource id of a USER row; for a row about a
 *       role assignment, the account that assignment belongs to; for the row
 *       of a family grant, the account the grant was given to.</li>
 * </ul>
 * Any other reference-shaped text stays exactly as it is stored and nothing is
 * looked up for it. So a row can only ever show the name of the patient or
 * the account it is already about.
 *
 * <p>An assignment or a grant that no longer exists cannot vouch for its
 * history rows any more: their references then stay as stored (the id).
 *
 * <p>One call resolves a whole page: one query for the patients, one for the
 * accounts, whatever the number of rows.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuditSubjectNames {

    private static final String PATIENT_ENTITY = "PATIENT";
    private static final String USER_ENTITY = "USER";
    private static final String ASSIGNMENT_ENTITY = "USER_ROLE_ASSIGNMENT";
    private static final String PATIENT_KIND = "patient";
    private static final int LOOKUP_BATCH = 500;

    private final PatientRepository patientRepository;
    private final UserRepository userRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final PatientProxyRepository patientProxyRepository;

    /** The names one row refers to. */
    public Names of(AuditEventLog row) {
        return row == null ? Names.NONE : of(List.of(row));
    }

    /** The names a page of rows refers to, and the patient of each PATIENT row. */
    public Names of(Collection<AuditEventLog> rows) {
        return lookUp(rows, true);
    }

    /**
     * The names the text of a page of rows refers to, for a surface that shows
     * the sentences and no resource name (a dashboard feed, a patient's own
     * list of who read their record).
     */
    public Names referredIn(Collection<AuditEventLog> rows) {
        return lookUp(rows, false);
    }

    private Names lookUp(Collection<AuditEventLog> rows, boolean patientRows) {
        Set<UUID> assignmentIds = new LinkedHashSet<>();
        Set<UUID> grantIds = new LinkedHashSet<>();
        for (AuditEventLog row : rows) {
            noteRecordToAsk(row, assignmentIds, grantIds);
        }
        Map<UUID, UUID> assignmentAccounts = assignmentAccounts(assignmentIds);
        Map<UUID, UUID> grantAccounts = grantAccounts(grantIds);

        Set<UUID> patientIds = new LinkedHashSet<>();
        Set<UUID> userIds = new LinkedHashSet<>();
        for (AuditEventLog row : rows) {
            if (row == null) {
                continue;
            }
            UUID account = subjectAccount(row, assignmentAccounts, grantAccounts);
            collect(row, row.getResourceName(), account, patientIds, userIds);
            collect(row, row.getEventDescription(), account, patientIds, userIds);
            collect(row, row.getDetails(), account, patientIds, userIds);
            UUID patientResource = patientRows ? patientResourceId(row) : null;
            if (patientResource != null) {
                patientIds.add(patientResource);
            }
        }
        if (patientIds.isEmpty() && userIds.isEmpty()) {
            return Names.NONE;
        }
        Map<UUID, String> people = new HashMap<>();
        Map<UUID, String> signInNames = new HashMap<>();
        readAccounts(userIds, people, signInNames);
        return new Names(patientNames(patientIds), people, signInNames, assignmentAccounts, grantAccounts);
    }

    /** A row about an assignment or a family grant that names an account: that record is asked whose it is. */
    private static void noteRecordToAsk(AuditEventLog row, Set<UUID> assignmentIds, Set<UUID> grantIds) {
        if (row == null || !namesAnAccount(row)) {
            return;
        }
        UUID record = resourceUuid(row);
        if (record == null) {
            return;
        }
        if (isAssignmentRow(row)) {
            assignmentIds.add(record);
        } else if (isGrantRow(row)) {
            grantIds.add(record);
        }
    }

    private Map<UUID, String> patientNames(Set<UUID> patientIds) {
        Map<UUID, String> names = new HashMap<>();
        for (List<UUID> batch : batches(patientIds)) {
            for (Patient patient : patients(batch)) {
                String name = patient.getFullName();
                if (name != null && !name.isBlank()) {
                    names.put(patient.getId(), name);
                }
            }
        }
        return names;
    }

    private void readAccounts(Set<UUID> userIds, Map<UUID, String> people, Map<UUID, String> signInNames) {
        for (List<UUID> batch : batches(userIds)) {
            for (User user : users(batch)) {
                String name = personName(user);
                if (name != null) {
                    people.put(user.getId(), name);
                }
                if (user.getUsername() != null && !user.getUsername().isBlank()) {
                    signInNames.put(user.getId(), user.getUsername());
                }
            }
        }
    }

    /** The account each assignment belongs to. One id is read by its key (no query), as a patient is. */
    private Map<UUID, UUID> assignmentAccounts(Set<UUID> assignmentIds) {
        Map<UUID, UUID> accounts = new HashMap<>();
        try {
            if (assignmentIds.size() == 1) {
                UUID id = assignmentIds.iterator().next();
                User owner = assignmentRepository.findById(id).map(UserRoleHospitalAssignment::getUser).orElse(null);
                if (owner != null && owner.getId() != null) {
                    accounts.put(id, owner.getId());
                }
                return accounts;
            }
            for (List<UUID> batch : batches(assignmentIds)) {
                for (Object[] pair : assignmentRepository.findUserIdsByIdIn(batch)) {
                    putPair(accounts, pair);
                }
            }
        } catch (RuntimeException unreadable) {
            log.debug("[AUDIT] assignment accounts not read for {} audit row(s): {}", assignmentIds.size(),
                unreadable.getMessage());
        }
        return accounts;
    }

    /** The account each family grant was given to. */
    private Map<UUID, UUID> grantAccounts(Set<UUID> grantIds) {
        Map<UUID, UUID> accounts = new HashMap<>();
        try {
            if (grantIds.size() == 1) {
                UUID id = grantIds.iterator().next();
                User beneficiary = patientProxyRepository.findById(id).map(PatientProxy::getProxyUser).orElse(null);
                if (beneficiary != null && beneficiary.getId() != null) {
                    accounts.put(id, beneficiary.getId());
                }
                return accounts;
            }
            for (List<UUID> batch : batches(grantIds)) {
                for (Object[] pair : patientProxyRepository.findProxyUserIdsByIdIn(batch)) {
                    putPair(accounts, pair);
                }
            }
        } catch (RuntimeException unreadable) {
            log.debug("[AUDIT] grant accounts not read for {} audit row(s): {}", grantIds.size(),
                unreadable.getMessage());
        }
        return accounts;
    }

    private static void putPair(Map<UUID, UUID> accounts, Object[] pair) {
        if (pair != null && pair.length == 2 && pair[0] instanceof UUID record && pair[1] instanceof UUID account) {
            accounts.put(record, account);
        }
    }

    /**
     * One id is read by its key, as the audit screens always read a patient:
     * no query, so mapping the row an emitter has just written inside its own
     * transaction does not flush that transaction early.
     */
    private List<Patient> patients(List<UUID> ids) {
        try {
            if (ids.size() == 1) {
                return patientRepository.findById(ids.get(0)).map(List::of).orElseGet(List::of);
            }
            return patientRepository.findAllById(ids);
        } catch (RuntimeException unreadable) {
            // As before for a patient's name: a row is shown with the id, never lost to a failed lookup.
            log.debug("[AUDIT] patient names not read for {} audit row reference(s): {}", ids.size(),
                unreadable.getMessage());
            return List.of();
        }
    }

    private List<User> users(List<UUID> ids) {
        try {
            if (ids.size() == 1) {
                return userRepository.findById(ids.get(0)).map(List::of).orElseGet(List::of);
            }
            return userRepository.findAllById(ids);
        } catch (RuntimeException unreadable) {
            log.debug("[AUDIT] account names not read for {} audit row reference(s): {}", ids.size(),
                unreadable.getMessage());
            return List.of();
        }
    }

    /** An export can hold tens of thousands of rows: the ids go to the database a bounded number at a time. */
    private static List<List<UUID>> batches(Set<UUID> ids) {
        List<UUID> all = new ArrayList<>(ids);
        List<List<UUID>> batches = new ArrayList<>();
        for (int from = 0; from < all.size(); from += LOOKUP_BATCH) {
            batches.add(all.subList(from, Math.min(from + LOOKUP_BATCH, all.size())));
        }
        return batches;
    }

    /** The patient a PATIENT row is about, when its resource id is one. */
    static UUID patientResourceId(AuditEventLog row) {
        return isEntity(row, PATIENT_ENTITY) ? resourceUuid(row) : null;
    }

    private static boolean isEntity(AuditEventLog row, String entity) {
        return row.getEntityType() != null && entity.equalsIgnoreCase(row.getEntityType().trim());
    }

    private static boolean isAssignmentRow(AuditEventLog row) {
        return isEntity(row, ASSIGNMENT_ENTITY);
    }

    /** The row of a family grant: its resource is the grant, whatever entity the route filed it under. */
    private static boolean isGrantRow(AuditEventLog row) {
        return row.getEventType() == AuditEventType.CONSENT_GRANTED;
    }

    private static UUID resourceUuid(AuditEventLog row) {
        String id = row.getResourceId();
        if (id == null || id.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(id.trim());
        } catch (IllegalArgumentException notAnId) {
            return null;
        }
    }

    /** Whether the row is about this patient, by its own typed columns. */
    private static boolean isPatientOf(AuditEventLog row, UUID patientId) {
        return patientId.equals(row.getPatientId()) || patientId.equals(patientResourceId(row));
    }

    /**
     * The one account the row is about, by its own typed columns: the resource
     * of a USER row, else the account of the assignment or of the family grant
     * the row is about. Null when the row vouches for none.
     */
    private static UUID subjectAccount(AuditEventLog row, Map<UUID, UUID> assignmentAccounts,
                                       Map<UUID, UUID> grantAccounts) {
        UUID record = resourceUuid(row);
        if (record == null) {
            return null;
        }
        if (isEntity(row, USER_ENTITY)) {
            return record;
        }
        if (isAssignmentRow(row)) {
            return assignmentAccounts.get(record);
        }
        return isGrantRow(row) ? grantAccounts.get(record) : null;
    }

    /** Whether any text of the row holds an account reference: only then is its assignment or grant read. */
    private static boolean namesAnAccount(AuditEventLog row) {
        return holdsAccountReference(row.getResourceName()) || holdsAccountReference(row.getEventDescription())
            || holdsAccountReference(row.getDetails());
    }

    private static boolean holdsAccountReference(String text) {
        if (!AuditSubjectRef.hasReference(text)) {
            return false;
        }
        Matcher reference = AuditSubjectRef.STORED.matcher(text);
        while (reference.find()) {
            if (!PATIENT_KIND.equals(reference.group(1))) {
                return true;
            }
        }
        return false;
    }

    /** Only the references the row vouches for are looked up. */
    private static void collect(AuditEventLog row, String text, UUID account, Set<UUID> patientIds,
                                Set<UUID> userIds) {
        if (!AuditSubjectRef.hasReference(text)) {
            return;
        }
        Matcher reference = AuditSubjectRef.STORED.matcher(text);
        while (reference.find()) {
            UUID id = AuditSubjectRef.idOf(reference);
            if (PATIENT_KIND.equals(reference.group(1))) {
                if (isPatientOf(row, id)) {
                    patientIds.add(id);
                }
            } else if (id.equals(account)) {
                userIds.add(id);
            }
        }
    }

    /** First and last name, else the sign-in name: what the audit rows used to store. */
    private static String personName(User user) {
        String first = user.getFirstName() != null ? user.getFirstName().trim() : "";
        String last = user.getLastName() != null ? user.getLastName().trim() : "";
        String full = (first + " " + last).trim();
        if (!full.isEmpty()) {
            return full;
        }
        String username = user.getUsername();
        return username == null || username.isBlank() ? null : username;
    }

    /** The names of one lookup. Immutable; safe to use for every row of the page it was built for. */
    public static final class Names {

        static final Names NONE = new Names(Map.of(), Map.of(), Map.of(), Map.of(), Map.of());

        private final Map<UUID, String> patients;
        private final Map<UUID, String> people;
        private final Map<UUID, String> signInNames;
        private final Map<UUID, UUID> assignmentAccounts;
        private final Map<UUID, UUID> grantAccounts;

        private Names(Map<UUID, String> patients, Map<UUID, String> people, Map<UUID, String> signInNames,
                      Map<UUID, UUID> assignmentAccounts, Map<UUID, UUID> grantAccounts) {
            this.patients = patients;
            this.people = people;
            this.signInNames = signInNames;
            this.assignmentAccounts = assignmentAccounts;
            this.grantAccounts = grantAccounts;
        }

        /**
         * A sentence or a resource name of this row as the reader sees it:
         * each reference the row vouches for replaced by the name, any other
         * left as stored. A record that no longer exists reads as its id,
         * which is what a PATIENT row has always shown in that case.
         */
        public String text(AuditEventLog row, String stored) {
            return read(row, stored, false);
        }

        /** The details column of this row: a name going into a JSON document is escaped for it. */
        public String details(AuditEventLog row, String stored) {
            if (stored == null) {
                return null;
            }
            String start = stored.stripLeading();
            return read(row, stored, start.startsWith("{\"") || start.startsWith("[") || start.startsWith("{}"));
        }

        /**
         * The patient's name for a PATIENT row whose resource id is that
         * patient, or null when the row is not one or the patient is gone.
         */
        public String patientName(AuditEventLog row) {
            UUID id = patientResourceId(row);
            return id == null ? null : patients.get(id);
        }

        private String read(AuditEventLog row, String stored, boolean json) {
            if (row == null || !AuditSubjectRef.hasReference(stored)) {
                return stored;
            }
            UUID account = subjectAccount(row, assignmentAccounts, grantAccounts);
            Matcher reference = AuditSubjectRef.STORED.matcher(stored);
            StringBuilder out = new StringBuilder(stored.length() + 32);
            while (reference.find()) {
                UUID id = AuditSubjectRef.idOf(reference);
                String kind = reference.group(1);
                boolean vouchedFor = PATIENT_KIND.equals(kind) ? isPatientOf(row, id) : id.equals(account);
                String shown;
                if (!vouchedFor) {
                    shown = reference.group();
                } else {
                    String name = switch (kind) {
                        case PATIENT_KIND -> patients.get(id);
                        case "user" -> people.get(id);
                        default -> signInNames.get(id);
                    };
                    shown = name == null ? id.toString() : (json ? jsonEscaped(name) : name);
                }
                reference.appendReplacement(out, Matcher.quoteReplacement(shown));
            }
            reference.appendTail(out);
            return out.toString();
        }

        private static String jsonEscaped(String value) {
            StringBuilder out = new StringBuilder(value.length() + 8);
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c == '"' || c == '\\') {
                    out.append('\\').append(c);
                } else if (c < 0x20) {
                    out.append(' ');
                } else {
                    out.append(c);
                }
            }
            return out.toString();
        }
    }
}
