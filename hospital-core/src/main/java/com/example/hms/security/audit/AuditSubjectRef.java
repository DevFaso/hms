package com.example.hms.security.audit;

import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How an audit row says who it is about without writing that person's name.
 *
 * <p>Data minimisation in audit text: the free-text columns of a new audit row
 * ({@code resource_name}, {@code event_description}, {@code details}) carry a
 * reference to the patient or the account, and the reader's screen gets the
 * name looked up when the row is read ({@code AuditSubjectNames}). The audit
 * log is append-only, so a name written there could never be corrected or
 * removed; a reference follows the record it points at.
 *
 * <p>An emitter writes one of the three placeholders in its text and gives the
 * id in a typed field of the request:
 * <pre>
 *   .subjectUserId(assignee.getId())
 *   .eventDescription("Assigned role '" + role + "' to " + AuditSubjectRef.USER)
 * </pre>
 * The audit service turns the placeholder into a stored reference
 * ({@code {user:<id>}}). Only the service does: a reference that arrives
 * already written in a caller's text is defused first, so text a person typed
 * (a reason, a note) can never make a reader's screen look a name up.
 *
 * <p>The reader's side does not rely on that alone: a reference is read only
 * when it points at the patient or the account the row's own typed columns
 * say the row is about ({@code AuditSubjectNames}), so text in a row written
 * before references existed is shown as it was stored.
 */
public final class AuditSubjectRef {

    /** The row's patient ({@code patientId}, or the resource of a PATIENT row): shown as the full name. */
    public static final String PATIENT = "{patient}";

    /** The account the row is about ({@code subjectUserId}): shown as the person's name. */
    public static final String USER = "{subject-user}";

    /** The account the row is about ({@code subjectUserId}): shown as its sign-in name. */
    public static final String USERNAME = "{subject-username}";

    /** A stored reference: the kind, then the id. */
    public static final Pattern STORED = Pattern.compile(
        "[{](patient|user|username):([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})[}]");

    private static final Pattern STORED_OPENING = Pattern.compile("[{](?=(?:patient|user|username):)");

    private static final String UNKNOWN_PATIENT = "unknown patient";
    private static final String UNKNOWN_USER = "unknown user";

    private AuditSubjectRef() {
    }

    /**
     * The text as the row stores it: references a caller wrote itself are
     * defused, then each placeholder becomes the reference to the id given. A
     * placeholder with no id to point at reads as an unknown patient or user.
     */
    public static String stored(String text, UUID patientId, UUID subjectUserId) {
        if (text == null || text.indexOf('{') < 0) {
            return text;
        }
        String result = STORED_OPENING.matcher(text).replaceAll("(");
        if (patientId != null) {
            result = result.replace(PATIENT, reference("patient", patientId));
        }
        if (subjectUserId != null) {
            result = result.replace(USER, reference("user", subjectUserId))
                .replace(USERNAME, reference("username", subjectUserId));
        }
        return result.replace(PATIENT, UNKNOWN_PATIENT).replace(USER, UNKNOWN_USER).replace(USERNAME, UNKNOWN_USER);
    }

    /** Whether the text holds at least one stored reference. */
    public static boolean hasReference(String text) {
        return text != null && text.indexOf('{') >= 0 && STORED.matcher(text).find();
    }

    /** The id of a stored reference the matcher is on. */
    public static UUID idOf(Matcher storedMatch) {
        return UUID.fromString(storedMatch.group(2));
    }

    private static String reference(String kind, UUID id) {
        return "{" + kind + ":" + id + "}";
    }
}
