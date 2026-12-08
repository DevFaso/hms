package com.example.hms.architecture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Data minimisation in audit text: the free-text fields of an audit row
 * ({@code resourceName}, {@code eventDescription}, {@code details}) refer to a
 * patient or an account by id, never by name, phone, e-mail or MRN. The audit
 * log is append-only, so what is written there stays; the reader's screen
 * looks the name up when the row is shown ({@code AuditSubjectNames}).
 *
 * <p>The guard reads every place that builds an {@code AuditEventRequestDTO}
 * (and every {@code WriteAuditDetail.describe} that states details) and follows
 * what goes into those three fields: the expression itself, the local
 * variables it uses, the arguments its helper method was called with (in the
 * same file, and across files for a helper other classes call), and what a
 * helper it calls returns. A getter or a variable that names a person
 * anywhere on that path fails the build.
 *
 * <p>To name the person an event is about, an emitter sets
 * {@code patientId} or {@code subjectUserId} and writes
 * {@code AuditSubjectRef.PATIENT}, {@code USER} or {@code USERNAME} in its
 * text. The actor's own columns ({@code userName}, {@code actorLabel},
 * {@code impersonatorUsername}) are accountability data and are not text
 * fields: this guard does not read them.
 */
@DisplayName("Audit text refers to a patient or an account by id, never by name, phone, e-mail or MRN")
class AuditTextIdentifierGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");

    private static final List<String> TEXT_FIELDS = List.of("resourceName", "eventDescription", "details");

    /** What names a person: getters, helpers and the variables such values are usually kept in. */
    private static final Pattern IDENTIFIER = Pattern.compile(
        "\\bget(?:First|Last|Middle|Full|Display|Preferred|Maiden|Given|Family)Name\\b"
            + "|\\b\\w*(?:FullName|DisplayName)\\b"
            + "|\\bget(?:Patient|Staff|Doctor|Nurse|User|Proxy|Guardian|Requester|Recipient|Subscriber|Guarantor"
            + "|Witness|Mother|Father|Holder|Assignee)\\w*(?:Name|Username)\\b"
            + "|\\bgetUsername\\b|\\bgetEmail\\w*\\b|\\bget\\w*Phone\\w*\\b|\\bgetMobile\\w*\\b|\\bget\\w*Mrn\\b"
            + "|\\bgetNationalId\\w*\\b|\\bgetEmergencyContact\\w*\\b"
            + "|(?<![\\w.])(?:(?:patient|staff|doctor|nurse|assignee|target|user|proxy|holder|guardian|recipient)"
            + "(?:Name|Username|Email|Phone|PhoneNumber|Display|Mrn)"
            + "|username|email|phone|phoneNumber|mrn|fullName|firstName|lastName)\\b(?!\\s*\\()");

    /**
     * Sites the vocabulary catches that put no person's identifier in the row,
     * each with why ({@code File.java :: field :: word}). Shrinks only: an
     * entry that no longer matches fails.
     */
    private static final Map<String, String> NOT_AN_IDENTIFIER = Map.ofEntries(
        Map.entry("PacsSettingsService.java :: details :: username",
            "the list of the NAMES of the settings that changed (\"authUsername\"); the PACS account name the"
                + " hospital typed is compared, never written to the row"));

    /** Declared types whose value can end up as audit text; anything else is an object, read where it is read. */
    private static final Set<String> CARRIES_TEXT = Set.of(
        "String", "CharSequence", "Object", "var", "StringBuilder", "StringJoiner", "Optional",
        "Map", "HashMap", "LinkedHashMap", "TreeMap", "List", "ArrayList", "Set", "Collection");

    private static final int MAX_DEPTH = 5;

    private static final Set<String> NOT_A_METHOD = Set.of(
        "if", "for", "while", "switch", "catch", "try", "synchronized", "return", "new", "else", "throw", "do");

    private static final Pattern METHOD_HEADER = Pattern.compile(
        "(?m)^[ \\t]+((?:(?:public|private|protected|static|final|synchronized|default|abstract)\\s+)*)"
            + "(?:<[^>]+>\\s+)?([\\w<>\\[\\],.?]+(?:\\s+[\\w<>\\[\\],.?]+)*?)\\s+(\\w+)\\s*\\(([^)]*)\\)"
            + "\\s*(?:throws\\s+[\\w.,\\s]+?)?\\s*\\{");

    @Test
    @DisplayName("no audit call site puts a name, a phone number, an e-mail address or an MRN in the row's text")
    void auditTextCarriesNoPersonIdentifier() throws IOException {
        Map<String, String> sources = mainSources();
        Set<String> found = violations(sources);

        Set<String> excused = new TreeSet<>();
        Set<String> offending = new TreeSet<>();
        for (String violation : found) {
            String key = violation.substring(0, violation.indexOf("  <-"));
            if (NOT_AN_IDENTIFIER.containsKey(key)) {
                excused.add(key);
            } else {
                offending.add(violation);
            }
        }

        assertThat(offending)
            .as("an audit row's resourceName, eventDescription and details refer to a person by id: set patientId or"
                + " subjectUserId and write AuditSubjectRef.PATIENT / USER / USERNAME in the text")
            .isEmpty();
        assertThat(NOT_AN_IDENTIFIER.keySet())
            .as("every excused site still exists (remove the stale entry)")
            .containsExactlyInAnyOrderElementsOf(excused);
    }

    @Test
    @DisplayName("the audit service is the only writer of audit rows, so its handling of references cannot be bypassed")
    void onlyTheAuditServiceWritesRows() throws IOException {
        List<String> writers = new ArrayList<>();
        for (Map.Entry<String, String> source : mainSources().entrySet()) {
            String code = code(source.getValue());
            if (code.contains("AuditEventLog.builder()") || code.contains("new AuditEventLog(")) {
                writers.add(source.getKey());
            }
        }
        assertThat(writers).containsExactly("AuditEventLogServiceImpl.java");
    }

    // ── the scanner finds what it is meant to find ─────────────────────────

    @Test
    @DisplayName("the scanner catches a name written directly, through a variable, a helper's argument, a helper's"
        + " return value and a details map; and passes a call site that uses a reference")
    void scannerCatchesEachRoute() {
        assertThat(violations(Map.of("Direct.java", """
            class Direct {
                void emit(Patient patient) {
                    audit.logEvent(AuditEventRequestDTO.builder()
                        .eventDescription("Chart opened for " + patient.getFullName())
                        .build());
                }
            }
            """))).hasSize(1).first().asString().contains("eventDescription").contains("getFullName");

        assertThat(violations(Map.of("Variable.java", """
            class Variable {
                void emit(User target) {
                    String description = "Reset for " + target.getEmail();
                    audit.logEvent(AuditEventRequestDTO.builder()
                        .eventDescription(description)
                        .build());
                }
            }
            """))).hasSize(1).first().asString().contains("getEmail");

        assertThat(violations(Map.of("HelperArgument.java", """
            class HelperArgument {
                void act(Patient patient) {
                    emit("Linked " + patient.getMrn());
                }
                private void emit(String description) {
                    audit.logEvent(AuditEventRequestDTO.builder()
                        .eventDescription(description)
                        .build());
                }
            }
            """))).hasSize(1).first().asString().contains("getMrn");

        assertThat(violations(Map.of("HelperReturn.java", """
            class HelperReturn {
                void emit(User user) {
                    audit.logEvent(AuditEventRequestDTO.builder()
                        .resourceName(label(user))
                        .build());
                }
                private String label(User user) {
                    return user.getFirstName() + " " + user.getLastName();
                }
            }
            """))).hasSize(1).first().asString().contains("resourceName").contains("getFirstName");

        assertThat(violations(Map.of("DetailsMap.java", """
            class DetailsMap {
                void emit(Patient patient) {
                    Map<String, Object> details = new HashMap<>();
                    details.put("phone", patient.getPhoneNumberPrimary());
                    audit.logEvent(AuditEventRequestDTO.builder()
                        .details(details)
                        .build());
                }
            }
            """))).hasSize(1).first().asString().contains("details").contains("getPhoneNumberPrimary");

        assertThat(violations(Map.of(
            "Shared.java", """
                class Shared {
                    public void record(UUID id, String description) {
                        audit.logEvent(AuditEventRequestDTO.builder()
                            .eventDescription(description)
                            .build());
                    }
                }
                """,
            "Caller.java", """
                class Caller {
                    void act(User user) {
                        shared.record(user.getId(), "Unlocked " + user.getUsername());
                    }
                }
                """))).hasSize(1).first().asString().contains("getUsername");

        assertThat(violations(Map.of("WriteDetail.java", """
            class WriteDetail {
                void grant(ProxyResponseDTO result) {
                    Map<String, Object> grant = new LinkedHashMap<>();
                    grant.put("beneficiary", result.getProxyUsername());
                    WriteAuditDetail.describe(AuditEventType.CONSENT_GRANTED, result.getId(), null, grant);
                }
            }
            """))).hasSize(1).first().asString().contains("details").contains("getProxyUsername");

        assertThat(violations(Map.of("Clean.java", """
            class Clean {
                void emit(User actor, User assignee, String role) {
                    log.info("assigned by {}", actor.getUsername());
                    audit.logEvent(AuditEventRequestDTO.builder()
                        .userName(actor.getUsername())
                        .subjectUserId(assignee.getId())
                        .resourceName(AuditSubjectRef.USER)
                        .eventDescription("Assigned role '" + role + "' to " + AuditSubjectRef.USER)
                        .details(Map.of("assigneeId", assignee.getId(), "email", "not a value"))
                        .build());
                }
            }
            """))).isEmpty();
    }

    // ── scanner ────────────────────────────────────────────────────────────

    private static Map<String, String> mainSources() throws IOException {
        Map<String, String> sources = new LinkedHashMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
                sources.put(file.getFileName().toString(), text);
            }
        }
        return sources;
    }

    /** A method of a file: where its header, its name and its body are. */
    private record Method(int nameStart, int bodyStart, int bodyEnd, boolean isPrivate, String name,
                          List<String> parameterTypes, List<String> parameterNames) {
    }

    /** One parsed file: its name, its code with string contents and comments blanked (positions kept), its methods. */
    private record Unit(String file, String code, List<Method> methods) {

        static Unit of(String file, String source) {
            String code = AuditTextIdentifierGuardTest.code(source.replace("\r\n", "\n"));
            List<Method> methods = new ArrayList<>();
            Matcher header = METHOD_HEADER.matcher(code);
            while (header.find()) {
                if (NOT_A_METHOD.contains(header.group(3)) || NOT_A_METHOD.contains(lastWord(header.group(2)))) {
                    continue;
                }
                int bodyStart = header.end() - 1;
                methods.add(new Method(header.start(3), bodyStart, closingBrace(code, bodyStart),
                    header.group(1).contains("private"), header.group(3),
                    parameterTypes(header.group(4)), parameterNames(header.group(4))));
            }
            return new Unit(file, code, methods);
        }

        /** The innermost method whose body holds the position, or null at class level. */
        Method enclosing(int position) {
            Method best = null;
            for (Method method : methods) {
                if (method.bodyStart() < position && position < method.bodyEnd()
                        && (best == null || method.bodyStart() > best.bodyStart())) {
                    best = method;
                }
            }
            return best;
        }
    }

    /** What is being followed: the field it reaches, and what has been visited on the way. */
    private record Trace(List<Unit> units, String field, Set<String> seen, Set<String> found) {
    }

    /** {@code File.java :: field :: word  <- how it gets there}, for every person identifier reaching audit text. */
    static Set<String> violations(Map<String, String> sources) {
        List<Unit> units = new ArrayList<>();
        for (Map.Entry<String, String> source : sources.entrySet()) {
            units.add(Unit.of(source.getKey(), source.getValue()));
        }
        Set<String> found = new TreeSet<>();
        for (Unit unit : units) {
            String code = unit.code();
            if (code.contains("AuditEventRequestDTO")) {
                Matcher builder = AUDIT_BUILDER.matcher(code);
                while (builder.find()) {
                    int end = code.indexOf(".build()", builder.end());
                    if (end < 0) {
                        continue;
                    }
                    for (String field : TEXT_FIELDS) {
                        Matcher setter = Pattern.compile("\\.\\s*" + field + "\\s*\\(").matcher(code)
                            .region(builder.end(), end);
                        while (setter.find()) {
                            int open = setter.end() - 1;
                            trace(new Trace(units, field, new HashSet<>(), found), unit,
                                code.substring(open + 1, closing(code, open)), open, MAX_DEPTH, "");
                        }
                    }
                }
            }
            if (code.contains("WriteAuditDetail")) {
                Matcher describe = WRITE_DETAIL.matcher(code);
                while (describe.find()) {
                    int open = describe.end() - 1;
                    List<String> arguments = arguments(code.substring(open + 1, closing(code, open)));
                    if (arguments.size() >= 4) {
                        trace(new Trace(units, "details", new HashSet<>(), found), unit, arguments.get(3), open,
                            MAX_DEPTH, "");
                    }
                }
            }
        }
        return found;
    }

    private static final Pattern AUDIT_BUILDER = Pattern.compile("AuditEventRequestDTO\\s*\\.\\s*builder\\(\\)");
    private static final Pattern WRITE_DETAIL = Pattern.compile("WriteAuditDetail\\s*\\.\\s*describe\\s*\\(");
    private static final Pattern CALL_ON_A_RECEIVER = Pattern.compile("\\.\\s*(\\w+)\\s*\\(");
    private static final Pattern HELPER_CALL = Pattern.compile("(?<![\\w.])([a-z_]\\w*)\\s*\\(");
    private static final Pattern RETURN = Pattern.compile("\\breturn\\b([^;]*);");
    /** A value used as text: a bare name, or one a String method is called on. */
    private static final Pattern TEXT_VALUE = Pattern.compile(
        "(?<![\\w.])([a-z_]\\w*)\\b(?!\\s*\\()(?!\\s*\\.(?!\\s*(?:trim|strip|toString|concat|formatted"
            + "|toLowerCase|toUpperCase|substring|values|entrySet|keySet)\\b))");

    /**
     * Calls whose arguments become part of the text they return or build. The
     * arguments of any other call on a receiver ({@code repository.find(...)},
     * {@code tokens.generate(...)}, another builder) are not text of this row
     * and are not read.
     */
    private static final Set<String> BUILDS_TEXT = Set.of(
        "format", "formatted", "join", "valueOf", "toString", "of", "ofEntries", "entry", "ofNullable", "orElse",
        "orElseGet", "requireNonNullElse", "put", "putAll", "putIfAbsent", "append", "add", "addAll", "concat",
        "copyOf", "asList", "trim", "strip", "substring", "toLowerCase", "toUpperCase", "replace", "replaceAll",
        "resolve", "map", "collect", "joining");

    /** The expression with the arguments of calls that do not build text blanked. */
    private static String textOf(String expression) {
        StringBuilder out = new StringBuilder(expression);
        Matcher call = CALL_ON_A_RECEIVER.matcher(expression);
        int from = 0;
        while (from < expression.length() && call.find(from)) {
            int open = call.end() - 1;
            if (BUILDS_TEXT.contains(call.group(1))) {
                from = call.end();
                continue;
            }
            int close = closing(expression, open);
            blank(out, open + 1, close);
            from = Math.min(expression.length(), close + 1);
        }
        return out.toString();
    }

    private static void trace(Trace path, Unit unit, String expression, int position, int depth, String trail) {
        String text = textOf(expression);
        Matcher identifier = IDENTIFIER.matcher(text);
        if (identifier.find()) {
            path.found().add(unit.file() + " :: " + path.field() + " :: " + identifier.group()
                + "  <- " + (trail + " " + expression.strip().replaceAll("\\s+", " ")).strip());
        }
        if (depth == 0) {
            return;
        }
        Method enclosing = unit.enclosing(position);
        String methodName = enclosing == null ? "" : enclosing.name();

        Matcher name = TEXT_VALUE.matcher(text);
        while (name.find()) {
            String variable = name.group(1);
            if (!path.seen().add(unit.file() + "#" + methodName + "#" + variable)) {
                continue;
            }
            String next = trail + " " + variable + " <-";
            int parameterIndex = enclosing == null ? -1 : enclosing.parameterNames().indexOf(variable);
            if (parameterIndex >= 0) {
                if (CARRIES_TEXT.contains(enclosing.parameterTypes().get(parameterIndex))) {
                    traceCallers(path, unit, enclosing, parameterIndex, depth, next);
                }
                continue;
            }
            // A Patient, a User, an id, an enum is read where it is read; a name declared nowhere here is not ours.
            String local = enclosing == null ? null
                : localType(unit.code(), variable, enclosing.bodyStart(), enclosing.bodyEnd());
            if (local != null) {
                if (CARRIES_TEXT.contains(local)) {
                    traceAssignments(path, unit, variable, enclosing.bodyStart(), enclosing.bodyEnd(), depth, next);
                }
                continue;
            }
            // A constant or a field of the class.
            if (CARRIES_TEXT.contains(String.valueOf(fieldType(unit, variable)))) {
                traceAssignments(path, unit, variable, 0, unit.code().length(), depth, next);
            }
        }

        // What a helper of the same class returns.
        Matcher call = HELPER_CALL.matcher(text);
        while (call.find()) {
            String helper = call.group(1);
            if (NOT_A_METHOD.contains(helper) || !path.seen().add(unit.file() + "#returns#" + helper)) {
                continue;
            }
            for (Method method : unit.methods()) {
                if (!method.name().equals(helper)) {
                    continue;
                }
                Matcher returned = RETURN.matcher(unit.code()).region(method.bodyStart(), method.bodyEnd());
                while (returned.find()) {
                    trace(path, unit, returned.group(1), returned.start(1), depth - 1, trail + " " + helper + "() <-");
                }
            }
        }
    }

    /** What the callers of a helper pass for one of its parameters: in its file, and in any file when it is shared. */
    private static void traceCallers(Trace path, Unit unit, Method method, int parameterIndex, int depth,
                                     String trail) {
        Pattern call = Pattern.compile("(?<![\\w])" + Pattern.quote(method.name()) + "\\s*\\(");
        for (Unit caller : method.isPrivate() ? List.of(unit) : path.units()) {
            if (!caller.code().contains(method.name())) {
                continue;
            }
            Matcher called = call.matcher(caller.code());
            while (called.find()) {
                if (caller == unit && called.start() == method.nameStart()) {
                    continue;
                }
                int open = called.end() - 1;
                List<String> arguments = arguments(caller.code().substring(open + 1, closing(caller.code(), open)));
                if (arguments.size() == method.parameterNames().size()) {
                    trace(path, caller, arguments.get(parameterIndex), open, depth - 1, trail);
                }
            }
        }
    }

    private static void traceAssignments(Trace path, Unit unit, String variable, int from, int to, int depth,
                                         String trail) {
        Matcher assignment = Pattern.compile("(?<![\\w.])" + Pattern.quote(variable)
            + "\\s*(?:\\+?=(?!=)|\\.\\s*(?:put|putAll|putIfAbsent|append|add|addAll)\\s*\\()")
            .matcher(unit.code()).region(from, to);
        while (assignment.find()) {
            int end = unit.code().indexOf(';', assignment.end());
            if (end < 0 || end > to) {
                continue;
            }
            trace(path, unit, unit.code().substring(assignment.end(), end), assignment.end(), depth - 1, trail);
        }
    }

    private static Matcher declarations(String code, String variable, int from, int to) {
        return Pattern.compile("(?<![\\w.])([A-Za-z_][\\w.]*)(?:<[^;=()]*>)?(?:\\[\\])?\\s+"
            + Pattern.quote(variable) + "\\s*(?:=(?!=)|;|:)").matcher(code).region(from, to);
    }

    /** The declared type of a variable in a region (generics and package dropped), or null when not declared. */
    private static String localType(String code, String variable, int from, int to) {
        Matcher declaration = declarations(code, variable, from, to);
        while (declaration.find()) {
            String type = declaration.group(1);
            if (!NOT_A_METHOD.contains(type)) {
                return type.substring(type.lastIndexOf('.') + 1);
            }
        }
        return null;
    }

    /** The declared type of a field or constant of the class (a declaration outside every method), or null. */
    private static String fieldType(Unit unit, String variable) {
        Matcher declaration = declarations(unit.code(), variable, 0, unit.code().length());
        while (declaration.find()) {
            String type = declaration.group(1);
            if (!NOT_A_METHOD.contains(type) && unit.enclosing(declaration.start()) == null) {
                return type.substring(type.lastIndexOf('.') + 1);
            }
        }
        return null;
    }

    private static List<String> parameterTypes(String parameters) {
        List<String> types = new ArrayList<>();
        for (String parameter : arguments(parameters)) {
            String declared = parameter.trim().replaceAll("@\\w+(?:\\([^)]*\\))?\\s*", "").replaceAll("\\bfinal\\s+", "");
            String type = declared.trim().split("[\\s<\\[]+")[0];
            types.add(type.substring(type.lastIndexOf('.') + 1));
        }
        return types;
    }

    private static String lastWord(String type) {
        String[] words = type.trim().split("\\s+");
        return words[words.length - 1];
    }

    private static List<String> parameterNames(String parameters) {
        List<String> names = new ArrayList<>();
        for (String parameter : arguments(parameters)) {
            String[] words = parameter.trim().split("\\s+");
            names.add(words[words.length - 1]);
        }
        return names;
    }

    /** Top-level, comma-separated parts of an argument or parameter list. */
    private static List<String> arguments(String list) {
        List<String> parts = new ArrayList<>();
        if (list.isBlank()) {
            return parts;
        }
        int depth = 0;
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < list.length(); i++) {
            char c = list.charAt(i);
            if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                depth--;
            } else if (c == '<' && i > 0 && Character.isLetterOrDigit(list.charAt(i - 1))) {
                // The opening of a generic type (Map<String, Object>), not a comparison (a < b).
                int close = list.indexOf('>', i);
                int stop = list.indexOf(';', i);
                if (close > 0 && (stop < 0 || close < stop) && list.substring(i, close).matches("<[\\w\\s,.?<\\[\\]]*")) {
                    current.append(list, i, close + 1);
                    i = close;
                    continue;
                }
            }
            if (c == ',' && depth <= 0) {
                parts.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        parts.add(current.toString());
        return parts;
    }

    /** Index of the parenthesis closing the one at {@code open}. */
    private static int closing(String code, int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return i;
            }
        }
        return code.length();
    }

    private static int closingBrace(String code, int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return i;
            }
        }
        return code.length();
    }

    /**
     * The source with the contents of string literals, text blocks, character
     * literals and comments replaced by spaces: same length, same line breaks,
     * so a position in one is a position in the other, and nothing written in
     * a sentence or a comment is read as code.
     */
    static String code(String source) {
        StringBuilder out = new StringBuilder(source);
        int i = 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            if (source.startsWith("//", i)) {
                int end = source.indexOf('\n', i);
                end = end < 0 ? n : end;
                blank(out, i, end);
                i = end;
            } else if (source.startsWith("/*", i)) {
                int end = source.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
                blank(out, i, end);
                i = end;
            } else if (source.startsWith("\"\"\"", i)) {
                int end = source.indexOf("\"\"\"", i + 3);
                end = end < 0 ? n : end;
                blank(out, i + 3, end);
                i = Math.min(n, end + 3);
            } else if (c == '"' || c == '\'') {
                int end = i + 1;
                while (end < n && source.charAt(end) != c && source.charAt(end) != '\n') {
                    end += source.charAt(end) == '\\' ? 2 : 1;
                }
                blank(out, i + 1, Math.min(end, n));
                i = Math.min(n, end + 1);
            } else {
                i++;
            }
        }
        return out.toString();
    }

    private static void blank(StringBuilder out, int from, int to) {
        for (int i = from; i < to; i++) {
            if (out.charAt(i) != '\n') {
                out.setCharAt(i, ' ');
            }
        }
    }
}
