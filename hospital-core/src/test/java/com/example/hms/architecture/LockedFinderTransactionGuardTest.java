package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D6900 (r95, regression of D6504) class guard: a {@code @Lock} finder called outside a transaction.
 *
 * <p>PR #1565 locked the lab order ({@code findWithLockById}, {@code PESSIMISTIC_WRITE}) before a result was
 * deleted, in a service method that had no {@code @Transactional}. A locking query needs a transaction, so every
 * delete answered 500 ({@code TransactionRequiredException}) and deleted nothing — and the Mockito tests, which
 * have no transaction, stayed green.
 *
 * <p>The scan: every repository method annotated {@code @Lock(...)} is collected by name. In every main class,
 * a method "takes a lock" when its body calls one of those names, or calls (unqualified or {@code this.}) a method
 * of the same class that takes one — a self-call never crosses the proxy, so the callee's own annotation does not
 * help. Every public method that takes a lock must then be {@code @Transactional} itself, or sit in a class that
 * is. A {@code readOnly = true} transaction does not count (the database refuses {@code FOR UPDATE}/{@code FOR
 * SHARE} in a read-only transaction), nor does {@code SUPPORTS}, {@code NOT_SUPPORTED} or {@code NEVER} (no
 * transaction when none is open). A method that opens its own with a {@code TransactionTemplate} passes.
 *
 * <p>A helper that must join its caller's transaction (it takes a lock the caller relies on until commit) says so
 * with {@code @Transactional(propagation = MANDATORY)}: a caller without one fails at once, by name.
 *
 * <p>Known limits: methods of nested types are not scanned, and a lock reached through another bean is that bean's
 * method's own obligation (it is scanned in its own file).
 */
@DisplayName("Every public method that takes a @Lock row lock runs in a transaction")
class LockedFinderTransactionGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");

    /**
     * {@code @Transactional} (Spring's or Jakarta's, qualified or not), not {@code @TransactionalEventListener}.
     * Possessive quantifiers only, so the match is linear (Sonar S8786).
     */
    private static final Pattern TRANSACTIONAL = Pattern.compile("@(?:\\w++\\.)*+Transactional(?!\\w)");
    /** What does not give the locking query a writable transaction. */
    private static final Pattern NO_WRITABLE_TX = Pattern.compile(
        "readOnly\\s*+=\\s*+true|(?:Propagation|TxType)\\.(?:SUPPORTS|NOT_SUPPORTED|NEVER)\\b");
    /** A body that opens its own transaction: a lock inside it is held there, not owed by its callers. */
    private static final Pattern PROGRAMMATIC_TX = Pattern.compile(
        "\\b(?:transactionTemplate|TransactionTemplate)\\b|\\.executeWithoutResult\\s*+\\(");

    @Test
    @DisplayName("no public method takes a row lock without a transaction")
    void lockedFindersRunInATransaction() throws IOException {
        List<Path> files = javaFiles();
        Map<String, Set<String>> locked = new TreeMap<>();
        for (Path file : files) {
            String repository = file.getFileName().toString().replace(".java", "");
            for (String name : lockedFinders(read(file))) {
                locked.computeIfAbsent(name, k -> new TreeSet<>()).add(repository);
            }
        }
        assertThat(locked)
            .as("the scan finds the @Lock finders (the guard is not vacuous)")
            .containsKey("findWithLockById");

        List<String> offenders = new ArrayList<>();
        for (Path file : files) {
            String code = read(file);
            if (code.contains("interface ") && !code.contains(" class ")) {
                continue;
            }
            offenders.addAll(offendersIn(MAIN.relativize(file).toString().replace('\\', '/'), code, locked));
        }
        assertThat(offenders)
            .as("public methods that take a @Lock row lock outside a transaction: add @Transactional to the method"
                + " (or its class). Without one the locking query throws TransactionRequiredException at run time,"
                + " and a Mockito test cannot see it" + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    @DisplayName("the scan flags a lock in a public method without a transaction, directly and through a helper")
    void scanFlagsTheShape() {
        Map<String, Set<String>> locked = Map.of("findWithLockById", Set.of("LabOrderRepository"));
        String bad = """
            @Service
            public class S {
                private final LabOrderRepository repo;
                private final StaffRepository staff;
                @Override
                public void delete(UUID id) {
                    repo.findWithLockById(id);
                }
                public void viaHelper(UUID id) { lockIt(id); }
                @Transactional(readOnly = true)
                public void readOnly(UUID id) { repo.findWithLockById(id); }
                private void lockIt(UUID id) { repo.findWithLockById(id); }
                public void sameNameOtherRepository(UUID id) { staff.findWithLockById(id); }
                public static void parameterOfOtherType(StaffRepository staffs, UUID id) { staffs.findWithLockById(id); }
                public void ownTransaction(UUID id) { lockedInOwn(id); }
                private void lockedInOwn(UUID id) { template.executeWithoutResult(s -> repo.findWithLockById(id)); }
            }
            """;
        assertThat(offendersIn("S.java", bad, locked))
            .containsExactlyInAnyOrder("S.java#delete", "S.java#viaHelper", "S.java#readOnly");

        String good = """
            @Service
            public class S {
                @Override
                @Transactional
                public void delete(UUID id) {
                    repo.findWithLockById(id);
                }
                @Transactional
                public void viaHelper(UUID id) { lockIt(id); }
                private void lockIt(UUID id) { repo.findWithLockById(id); }
                @Transactional(propagation = Propagation.MANDATORY)
                public void inTheCallersTransaction(UUID id) { repo.findWithLockById(id); }
                @jakarta.transaction.Transactional
                public void jakartaAnnotated(UUID id) { repo.findWithLockById(id); }
            }
            """;
        assertThat(offendersIn("S.java", good, locked)).isEmpty();

        String classLevel = """
            @Service
            @Transactional
            public class S {
                public void delete(UUID id) { repo.findWithLockById(id); }
            }
            """;
        assertThat(offendersIn("S.java", classLevel, locked)).isEmpty();

        String classLevelOverridden = """
            @Service
            @Transactional
            public class S {
                public void delete(UUID id) { repo.findWithLockById(id); }
                @Transactional(readOnly = true)
                public void readOnlyOverride(UUID id) { repo.findWithLockById(id); }
                @Transactional(propagation = Propagation.SUPPORTS)
                public void supportsOverride(UUID id) { repo.findWithLockById(id); }
            }
            """;
        assertThat(offendersIn("S.java", classLevelOverridden, locked))
            .as("a method's own non-writable @Transactional overrides the class's")
            .containsExactlyInAnyOrder("S.java#readOnlyOverride", "S.java#supportsOverride");
    }

    @Test
    @DisplayName("the finder scan reads the locked name past its @Query")
    void finderScanReadsTheName() {
        String repo = """
            public interface R extends JpaRepository<X, UUID> {
                @Lock(LockModeType.PESSIMISTIC_WRITE)
                @Query("SELECT o FROM X o WHERE o.id = :id")
                Optional<X> findWithLockById(@Param("id") UUID id);

                Optional<X> findByName(String name);
            }
            """;
        assertThat(lockedFinders(repo)).containsExactly("findWithLockById");
    }

    // ---------------------------------------------------------------- scan

    private static List<Path> javaFiles() throws IOException {
        try (Stream<Path> walk = Files.walk(MAIN)) {
            return walk.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
    }

    /** UTF-8, CRLF folded to LF, comments blanked. */
    private static String read(Path file) throws IOException {
        String raw = Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
        return SourceScan.stripComments(raw);
    }

    /** The names of the methods annotated {@code @Lock(...)} in {@code code}. */
    static Set<String> lockedFinders(String code) {
        Set<String> names = new HashSet<>();
        int at = code.indexOf("@Lock(");
        while (at >= 0) {
            int signature = SourceScan.skipAnnotations(code, at);
            int paren = SourceScan.indexOfOutsideLiterals(code, '(', signature);
            if (paren > 0) {
                String name = identifierBefore(code, paren);
                if (!name.isEmpty()) {
                    names.add(name);
                }
            }
            at = code.indexOf("@Lock(", at + 1);
        }
        return names;
    }

    /** One method of the scanned class: its annotations, signature and body. */
    private record Method(String name, boolean isPublic, boolean ownTransactional, boolean writable, String body,
                          Map<String, String> parameterTypes) {
    }

    /** {@code file#method} for each public method of the class in {@code code} that takes a lock untransacted. */
    static List<String> offendersIn(String file, String code, Map<String, Set<String>> locked) {
        int classKeyword = classKeyword(code);
        if (classKeyword < 0) {
            return List.of();
        }
        int bodyOpen = SourceScan.indexOfOutsideLiterals(code, '{', classKeyword);
        if (bodyOpen < 0) {
            return List.of();
        }
        boolean classTransactional = writableTransaction(code.substring(0, classKeyword));
        Map<String, String> fieldTypes = new HashMap<>();
        List<Method> methods = methods(code, bodyOpen, fieldTypes);
        LockCalls lockCalls = new LockCalls(locked, fieldTypes);

        Set<String> own = new HashSet<>();
        for (Method m : methods) {
            own.add(m.name());
        }
        Set<String> takesLock = takesLock(methods, lockCalls, own);
        List<String> out = new ArrayList<>();
        for (Method m : methods) {
            // The method's own @Transactional overrides the class's: a readOnly or SUPPORTS method in a
            // @Transactional class gets no writable transaction from the class.
            boolean covered = m.ownTransactional() ? m.writable() : classTransactional;
            if (m.isPublic() && !covered && takesLock.contains(m.name())
                && !PROGRAMMATIC_TX.matcher(m.body()).find()) {
                out.add(file + "#" + m.name());
            }
        }
        return out;
    }

    /**
     * The names of the methods that take a lock: directly, or through a self-call to one that does (to a fixed
     * point). A method that opens its own transaction holds its lock there and passes nothing to its callers.
     */
    private static Set<String> takesLock(List<Method> methods, LockCalls lockCalls, Set<String> own) {
        Set<String> taking = new HashSet<>();
        List<Method> open = new ArrayList<>();
        for (Method m : methods) {
            if (PROGRAMMATIC_TX.matcher(m.body()).find()) {
                continue;
            }
            if (lockCalls.in(m)) {
                taking.add(m.name());
            } else {
                open.add(m);
            }
        }
        boolean changed = true;
        while (changed) {
            int before = taking.size();
            open.removeIf(m -> !taking.contains(m.name()) && selfCalls(m.body(), own).stream().anyMatch(taking::contains)
                && taking.add(m.name()));
            changed = taking.size() > before;
        }
        return taking;
    }

    /** Index of the {@code class} keyword of the first top-level class, or -1. */
    private static int classKeyword(String code) {
        int i = code.indexOf("class ");
        while (i >= 0) {
            boolean wordStart = i == 0 || !Character.isJavaIdentifierPart(code.charAt(i - 1));
            if (wordStart && (i == 0 || code.charAt(i - 1) != '.')) {
                return i;
            }
            i = code.indexOf("class ", i + 1);
        }
        return -1;
    }

    private static boolean writableTransaction(String annotations) {
        var m = TRANSACTIONAL.matcher(annotations);
        while (m.find()) {
            int end = m.end();
            String args = "";
            int k = end;
            while (k < annotations.length() && Character.isWhitespace(annotations.charAt(k))) {
                k++;
            }
            if (k < annotations.length() && annotations.charAt(k) == '(') {
                args = annotations.substring(k, SourceScan.closingParen(annotations, k) + 1);
            }
            if (!NO_WRITABLE_TX.matcher(args).find()) {
                return true;
            }
        }
        return false;
    }

    /** The methods declared directly in the class body opened at {@code bodyOpen} (nested types skipped). */
    private static List<Method> methods(String code, int bodyOpen, Map<String, String> fieldTypes) {
        int bodyClose = SourceScan.closingBrace(code, bodyOpen);
        List<Method> out = new ArrayList<>();
        int memberStart = bodyOpen + 1;
        for (int i = bodyOpen + 1; i < bodyClose; i++) {
            int skipped = SourceScan.endOfLiteralOrComment(code, i);
            if (skipped >= 0) {
                i = skipped;
                continue;
            }
            char ch = code.charAt(i);
            if (ch == ';') {
                recordField(code.substring(SourceScan.skipAnnotations(code, memberStart), i), fieldTypes);
                memberStart = i + 1;
            } else if (ch == '{') {
                int close = SourceScan.closingBrace(code, i);
                Method m = method(code, memberStart, i, close);
                if (m != null) {
                    out.add(m);
                }
                i = close;
                memberStart = close + 1;
            }
        }
        return out;
    }

    /** The member whose header runs {@code [start, open)} and body {@code [open, close]}, if it is a method. */
    private static Method method(String code, int start, int open, int close) {
        int signature = SourceScan.skipAnnotations(code, start);
        if (signature >= open) {
            return null;
        }
        String header = code.substring(signature, open);
        int paren = header.indexOf('(');
        if (paren < 0 || header.indexOf('=') >= 0 || isTypeDeclaration(header.substring(0, paren))) {
            return null;
        }
        String name = identifierBefore(header, paren);
        if (name.isEmpty()) {
            return null;
        }
        String modifiers = header.substring(0, paren);
        boolean isPublic = containsWord(modifiers, "public");
        String annotations = code.substring(start, signature);
        boolean ownTransactional = TRANSACTIONAL.matcher(annotations).find();
        boolean writable = writableTransaction(annotations);
        Map<String, String> parameterTypes = new HashMap<>();
        int parenInCode = signature + paren;
        String parameters = code.substring(parenInCode + 1, SourceScan.closingParen(code, parenInCode));
        for (String parameter : splitTopLevel(parameters)) {
            recordField(parameter.replace("final ", "").trim(), parameterTypes);
        }
        return new Method(name, isPublic, ownTransactional, writable, code.substring(open, close + 1),
            parameterTypes);
    }

    /** The comma-separated parts of a parameter list, commas inside {@code <>} or {@code ()} kept. */
    private static List<String> splitTopLevel(String parameters) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int from = 0;
        for (int i = 0; i < parameters.length(); i++) {
            char ch = parameters.charAt(i);
            if (ch == '<' || ch == '(') {
                depth++;
            } else if (ch == '>' || ch == ')') {
                depth--;
            } else if (ch == ',' && depth == 0) {
                parts.add(parameters.substring(from, i));
                from = i + 1;
            }
        }
        parts.add(parameters.substring(from));
        return parts;
    }

    private static boolean isTypeDeclaration(String head) {
        return containsWord(head, "class") || containsWord(head, "interface") || containsWord(head, "enum")
            || containsWord(head, "record") || containsWord(head, "new");
    }

    private static boolean containsWord(String text, String word) {
        int i = text.indexOf(word);
        while (i >= 0) {
            boolean before = i == 0 || !Character.isJavaIdentifierPart(text.charAt(i - 1));
            int after = i + word.length();
            boolean afterOk = after >= text.length() || !Character.isJavaIdentifierPart(text.charAt(after));
            if (before && afterOk) {
                return true;
            }
            i = text.indexOf(word, i + 1);
        }
        return false;
    }

    /** The identifier that ends just before {@code index} (whitespace skipped), or "". */
    private static String identifierBefore(String text, int index) {
        int end = index;
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        int begin = end;
        while (begin > 0 && Character.isJavaIdentifierPart(text.charAt(begin - 1))) {
            begin--;
        }
        return text.substring(begin, end);
    }

    /** {@code private final FooRepository fooRepository} (or {@code = ...}): the field's simple type by name. */
    private static void recordField(String declaration, Map<String, String> fieldTypes) {
        String unannotated = declaration.substring(SourceScan.skipAnnotations(declaration, 0));
        int equals = unannotated.indexOf('=');
        String head = (equals >= 0 ? unannotated.substring(0, equals) : unannotated).stripTrailing();
        if (head.indexOf('(') >= 0) {
            return;
        }
        String name = identifierBefore(head, head.length());
        int typeEnd = head.length() - name.length();
        while (typeEnd > 0 && Character.isWhitespace(head.charAt(typeEnd - 1))) {
            typeEnd--;
        }
        if (typeEnd > 0 && head.charAt(typeEnd - 1) == '>') {
            typeEnd = head.lastIndexOf('<', typeEnd);
        }
        String type = typeEnd > 0 ? identifierBefore(head, typeEnd) : "";
        if (!name.isEmpty() && !type.isEmpty()) {
            fieldTypes.put(name, type);
        }
    }

    /**
     * A call {@code receiver.name(...)} (or {@code receiver::name}) takes a lock when {@code name} is a
     * {@code @Lock} finder and the receiver is a field of a repository that declares it locked. A receiver whose
     * type the scan cannot see (a parameter, a local, a chain) counts as locking: the guard errs towards asking
     * for a transaction, which costs nothing.
     */
    private record LockCalls(Map<String, Set<String>> locked, Map<String, String> fieldTypes) {
        boolean in(Method method) {
            for (Call call : calls(method.body())) {
                Set<String> repositories = locked.get(call.name());
                if (repositories == null || !call.qualified() || call.onThis()) {
                    continue;
                }
                String type = method.parameterTypes().getOrDefault(call.receiver(), fieldTypes.get(call.receiver()));
                if (type == null || repositories.contains(type)) {
                    return true;
                }
            }
            return false;
        }
    }

    /** The names of {@code own} methods {@code body} calls on this instance (unqualified or {@code this.}). */
    private static Set<String> selfCalls(String body, Set<String> own) {
        Set<String> out = new HashSet<>();
        for (Call call : calls(body)) {
            if (own.contains(call.name()) && (!call.qualified() || call.onThis())) {
                out.add(call.name());
            }
        }
        return out;
    }

    private record Call(String name, boolean qualified, boolean onThis, String receiver) {
    }

    /** Every {@code name(} and {@code ::name} in {@code body}, outside literals; one linear pass. */
    private static List<Call> calls(String body) {
        List<Call> out = new ArrayList<>();
        int i = 0;
        while (i < body.length()) {
            int skipped = SourceScan.endOfLiteralOrComment(body, i);
            boolean identifier = skipped < 0 && Character.isJavaIdentifierStart(body.charAt(i))
                && (i == 0 || !Character.isJavaIdentifierPart(body.charAt(i - 1)));
            if (skipped >= 0) {
                i = skipped + 1;
            } else if (identifier) {
                int end = identifierEnd(body, i);
                Call call = callAt(body, i, end);
                if (call != null) {
                    out.add(call);
                }
                i = end;
            } else {
                i++;
            }
        }
        return out;
    }

    private static int identifierEnd(String body, int start) {
        int end = start;
        while (end < body.length() && Character.isJavaIdentifierPart(body.charAt(end))) {
            end++;
        }
        return end;
    }

    /** The identifier {@code [start, end)} as a call or method reference, or null when it is neither. */
    private static Call callAt(String body, int start, int end) {
        int next = end;
        while (next < body.length() && Character.isWhitespace(body.charAt(next))) {
            next++;
        }
        int prev = start - 1;
        while (prev >= 0 && Character.isWhitespace(body.charAt(prev))) {
            prev--;
        }
        boolean methodRef = prev >= 1 && body.charAt(prev) == ':' && body.charAt(prev - 1) == ':';
        boolean invoked = next < body.length() && body.charAt(next) == '(';
        if (!invoked && !methodRef) {
            return null;
        }
        boolean qualified = methodRef || (prev >= 0 && body.charAt(prev) == '.');
        int receiverEnd = methodRef ? prev - 1 : prev;
        String receiver = qualified ? identifierBefore(body, receiverEnd) : "";
        return new Call(body.substring(start, end), qualified, receiver.equals("this"), receiver);
    }
}
