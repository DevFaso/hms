package com.example.hms.security.audit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * QA r111 P3-06: what an administration write keeps on its audit row so the journal can say what was done to
 * what. The route alone read « Création : Modèle de séance » three times, with no day, no practitioner and no
 * department, and a deactivation read « Suppression ».
 *
 * <p>The target is the label of an administration object (a staff member's name, a department's name, a
 * template's hours): never a patient, and never a contact (e-mail, phone) or a credential. A change keeps the
 * field's name and its old and new values, for the same fields only. {@code AdminAuditDetailGuardTest} refuses a
 * contact or credential field passed to {@link #change}.
 */
public final class AdminAuditDetail {

    /** The object written, as the journal names it. */
    public static final String TARGET = "target";
    /** A day of the week (a {@link java.time.DayOfWeek} code), read in the reader's language. */
    public static final String DAY = "day";
    /** The field changes: a list of {field, from, to}. */
    public static final String CHANGES = "changes";

    private AdminAuditDetail() {
    }

    /** The details of a write on {@code target}, with its changes when there are any. */
    public static Map<String, Object> of(String target, List<Map<String, String>> changes) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (target != null && !target.isBlank()) {
            details.put(TARGET, target.trim());
        }
        if (changes != null && !changes.isEmpty()) {
            details.put(CHANGES, List.copyOf(changes));
        }
        return details;
    }

    public static Map<String, Object> of(String target) {
        return of(target, null);
    }

    /** A new, empty list of changes. */
    public static List<Map<String, String>> changes() {
        return new ArrayList<>();
    }

    /** Adds {@code field: before → after} when the two differ. Enum values are kept as their code. */
    public static void change(List<Map<String, String>> changes, String field, Object before, Object after) {
        String from = text(before);
        String to = text(after);
        if (Objects.equals(from, to)) {
            return;
        }
        Map<String, String> change = new LinkedHashMap<>();
        change.put("field", field);
        change.put("from", from);
        change.put("to", to);
        changes.add(change);
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = value instanceof Enum<?> e ? e.name() : value.toString().trim();
        return text.isEmpty() ? null : text;
    }
}
