package com.example.hms.security.audit;

import com.example.hms.model.AuditEventLog;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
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
 * this class adds nothing to that and takes nothing away. It reads references
 * only from rows it is handed, and a reference exists only where the audit
 * service wrote one.
 *
 * <p>One call resolves a whole page: one query for the patients, one for the
 * accounts, whatever the number of rows.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuditSubjectNames {

    private static final String PATIENT_ENTITY = "PATIENT";
    private static final int LOOKUP_BATCH = 500;

    private final PatientRepository patientRepository;
    private final UserRepository userRepository;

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
        Set<UUID> patientIds = new LinkedHashSet<>();
        Set<UUID> userIds = new LinkedHashSet<>();
        for (AuditEventLog row : rows) {
            if (row == null) {
                continue;
            }
            collect(row.getResourceName(), patientIds, userIds);
            collect(row.getEventDescription(), patientIds, userIds);
            collect(row.getDetails(), patientIds, userIds);
            UUID patientResource = patientRows ? patientResourceId(row) : null;
            if (patientResource != null) {
                patientIds.add(patientResource);
            }
        }
        if (patientIds.isEmpty() && userIds.isEmpty()) {
            return Names.NONE;
        }
        Map<UUID, String> patients = new HashMap<>();
        for (List<UUID> batch : batches(patientIds)) {
            for (Patient patient : patients(batch)) {
                String name = patient.getFullName();
                if (name != null && !name.isBlank()) {
                    patients.put(patient.getId(), name);
                }
            }
        }
        Map<UUID, String> people = new HashMap<>();
        Map<UUID, String> signInNames = new HashMap<>();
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
        return new Names(patients, people, signInNames);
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
        if (row.getEntityType() == null || !PATIENT_ENTITY.equalsIgnoreCase(row.getEntityType())) {
            return null;
        }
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

    private static void collect(String text, Set<UUID> patientIds, Set<UUID> userIds) {
        if (!AuditSubjectRef.hasReference(text)) {
            return;
        }
        Matcher reference = AuditSubjectRef.STORED.matcher(text);
        while (reference.find()) {
            if ("patient".equals(reference.group(1))) {
                patientIds.add(AuditSubjectRef.idOf(reference));
            } else {
                userIds.add(AuditSubjectRef.idOf(reference));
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

        static final Names NONE = new Names(Map.of(), Map.of(), Map.of());

        private final Map<UUID, String> patients;
        private final Map<UUID, String> people;
        private final Map<UUID, String> signInNames;

        private Names(Map<UUID, String> patients, Map<UUID, String> people, Map<UUID, String> signInNames) {
            this.patients = patients;
            this.people = people;
            this.signInNames = signInNames;
        }

        /**
         * A sentence or a resource name as the reader sees it: each reference
         * replaced by the name. A record that no longer exists reads as its id,
         * which is what a PATIENT row has always shown in that case.
         */
        public String text(String stored) {
            return read(stored, false);
        }

        /** The details column: a name going into a JSON document is escaped for it. */
        public String details(String stored) {
            if (stored == null) {
                return null;
            }
            String start = stored.stripLeading();
            return read(stored, start.startsWith("{\"") || start.startsWith("[") || start.startsWith("{}"));
        }

        /**
         * The patient's name for a PATIENT row whose resource id is that
         * patient, or null when the row is not one or the patient is gone.
         */
        public String patientName(AuditEventLog row) {
            UUID id = patientResourceId(row);
            return id == null ? null : patients.get(id);
        }

        private String read(String stored, boolean json) {
            if (!AuditSubjectRef.hasReference(stored)) {
                return stored;
            }
            Matcher reference = AuditSubjectRef.STORED.matcher(stored);
            StringBuilder out = new StringBuilder(stored.length() + 32);
            while (reference.find()) {
                UUID id = AuditSubjectRef.idOf(reference);
                String name = switch (reference.group(1)) {
                    case "patient" -> patients.get(id);
                    case "user" -> people.get(id);
                    default -> signInNames.get(id);
                };
                String shown = name == null ? id.toString() : name;
                reference.appendReplacement(out, Matcher.quoteReplacement(json ? jsonEscaped(shown) : shown));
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
