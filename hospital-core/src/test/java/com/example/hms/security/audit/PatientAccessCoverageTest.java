package com.example.hms.security.audit;

import com.example.hms.payload.dto.ApiResponseWrapper;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Keeps {@link PatientAccessAuditInterceptor}'s convention true as controllers
 * are added.
 *
 * <p>The interceptor finds the patient by convention — a {@code {patientId}}
 * path variable, or {@code {id}} under {@code /patients/**} — with
 * {@link PatientAccessAudited} as the override. An endpoint that matches
 * neither is not audited, and nothing about that is visible: the endpoint
 * works, the tests pass, and the patient's disclosure page simply never
 * mentions it. That is precisely how the gap this closes came to exist, so
 * the convention is enforced here rather than left to memory.
 *
 * <p><b>Three checks, one per way an endpoint can say whose record it reads.</b>
 *
 * <ol>
 *   <li>The route: every GET whose route mentions a patient resolves to one.</li>
 *   <li>The request parameters: a parameter that holds a patient id is named
 *       {@code patientId}, the name the interceptor reads, or the endpoint
 *       says which name it uses.</li>
 *   <li>The answer: every GET whose answer type names a patient, and whose
 *       request does not, is either a single record (read at run time by
 *       {@link PatientOfAnswer}) or declared: a list of one patient's rows
 *       ({@link PatientAccessAudited#fromAnswer()}), an opt-out with its
 *       reason, or a line of {@code patient-read-worklists.txt}, the register
 *       of the lists that show many patients.</li>
 * </ol>
 *
 * <p>So a new endpoint that returns a prescription, an encounter or a list
 * of them is audited, or fails here until someone says what it is.
 *
 * <p><b>What this cannot prove.</b> An answer typed {@code Object}, a
 * {@code Map} or a file names no patient a compiler can see; such an endpoint
 * is covered only when its route or its request names the patient. That limit
 * is real and is why this file does not claim more.
 */
@DisplayName("Patient-access audit coverage")
class PatientAccessCoverageTest {

    private static final String CONTROLLER_PACKAGE = "com.example.hms.controller";

    private record Endpoint(String controller, String method, String route) {
        @Override
        public String toString() {
            return route + "  (" + controller + "#" + method + ")";
        }
    }

    @Test
    @DisplayName("every patient-scoped GET resolves to a patient, or says why it does not")
    void everyPatientScopedGetIsAttributable() {
        List<Endpoint> unattributable = new ArrayList<>();

        for (Class<?> controller : controllers()) {
            String prefix = classPrefix(controller);
            for (Method method : controller.getDeclaredMethods()) {
                GetMapping get = AnnotatedElementUtils.findMergedAnnotation(method, GetMapping.class);
                if (get == null) {
                    continue;
                }
                for (String route : routes(prefix, get)) {
                    if (mentionsAPatient(route) && !isAttributable(route, method)) {
                        unattributable.add(
                            new Endpoint(controller.getSimpleName(), method.getName(), route));
                    }
                }
            }
        }

        Set<String> sorted = new TreeSet<>(unattributable.stream().map(Endpoint::toString).toList());
        assertThat(sorted)
            .withFailMessage("""
                These GET endpoints are about a patient but the access auditor cannot tell \
                which one, so reads of them will never appear on that patient's disclosure \
                page:

                %s

                Fix by naming the path variable {patientId}, or by annotating the method \
                @PatientAccessAudited("<the variable that holds it>"). If the endpoint \
                genuinely should not be recorded, say so with \
                @PatientAccessAudited(skip = true) and a comment giving the reason.""",
                String.join("\n", sorted))
            .isEmpty();
    }

    /**
     * A route identifies <em>one</em> patient when a {@code patient} or
     * {@code patients} segment appears before a path variable.
     *
     * <p>The first attempt at this simply looked for "patient" anywhere in the
     * route, which flagged 77 endpoints and was wrong about most of them.
     * {@code /patient-education/resources/{id}} is a content library.
     * {@code /patients/search}, {@code /patients} and {@code /patient-tracker}
     * return many patients, and an audit row attributes an access to one
     * person — there is nothing to write for a list. Widening the rule to
     * catch those would only teach people to bulk-annotate their way past it.
     *
     * <p>{@code /me/**} is excluded: those are patients reading their own
     * records, which the interceptor skips by role because self-access is not
     * a disclosure.
     */
    private static boolean mentionsAPatient(String route) {
        if (route.startsWith("/me/")) {
            return false;
        }
        String[] segments = route.split("/");
        boolean afterPatientSegment = false;
        for (String segment : segments) {
            if (segment.startsWith("{") && afterPatientSegment) {
                return true;
            }
            if ("patient".equals(segment) || "patients".equals(segment)) {
                afterPatientSegment = true;
            }
        }
        return false;
    }

    private static boolean isAttributable(String route, Method method) {
        if (isDeclared(method)) {
            return true;
        }
        if (route.contains("{patientId}")) {
            return true;
        }
        return route.startsWith("/patients/") && route.contains("{id}");
    }

    private static boolean isDeclared(Method method) {
        PatientAccessAudited annotation =
            AnnotatedElementUtils.findMergedAnnotation(method, PatientAccessAudited.class);
        return annotation != null
            && (annotation.skip() || annotation.fromAnswer() || !annotation.value().isBlank());
    }

    // ------------------------------------------------------------------ request parameters

    @Test
    @DisplayName("a request parameter that holds a patient id is named patientId, or the endpoint says which name it uses")
    void everyPatientParameterIsRead() {
        Set<String> unread = new TreeSet<>();
        for (Class<?> controller : controllers()) {
            String prefix = classPrefix(controller);
            for (Method method : controller.getDeclaredMethods()) {
                GetMapping get = AnnotatedElementUtils.findMergedAnnotation(method, GetMapping.class);
                if (get == null || isDeclared(method)) {
                    continue;
                }
                List<String> names = requestParameterNames(method);
                if (names.contains(PATIENT_ID)) {
                    continue;
                }
                for (String name : names) {
                    if (holdsAPatientId(name)) {
                        unread.add(routes(prefix, get) + "  (" + controller.getSimpleName() + "#"
                            + method.getName() + ", parameter " + name + ")");
                    }
                }
            }
        }
        assertThat(unread)
            .withFailMessage("""
                These GET endpoints take a patient id in a request parameter the access auditor \
                does not read, so the read is recorded against nobody:

                %s

                Name the parameter patientId, or annotate the method \
                @PatientAccessAudited("<the parameter>"). If the endpoint is not a read of that \
                patient's record, say so with @PatientAccessAudited(skip = true) and the reason.""",
                String.join("\n", unread))
            .isEmpty();
    }

    /** {@code patientId}, {@code motherPatientId}, {@code patientUuid}, {@code patient}: an id, not a name or a count. */
    private static boolean holdsAPatientId(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.equals("patient") || lower.endsWith("patientid") || lower.endsWith("patientuuid");
    }

    /** The names a request can carry: {@code @RequestParam}s, and the fields of a bound filter object. */
    private static List<String> requestParameterNames(Method method) {
        List<String> names = new ArrayList<>();
        for (Parameter parameter : method.getParameters()) {
            RequestParam requestParam = parameter.getAnnotation(RequestParam.class);
            if (requestParam != null) {
                String declared = !requestParam.name().isEmpty() ? requestParam.name() : requestParam.value();
                names.add(declared.isEmpty() ? parameter.getName() : declared);
            } else if (parameter.getAnnotation(PathVariable.class) == null
                    && parameter.getAnnotation(RequestHeader.class) == null
                    && parameter.getType().getName().startsWith("com.example.hms.payload")) {
                for (Class<?> type = parameter.getType(); type != null && type != Object.class;
                        type = type.getSuperclass()) {
                    for (Field field : type.getDeclaredFields()) {
                        if (!Modifier.isStatic(field.getModifiers())) {
                            names.add(field.getName());
                        }
                    }
                }
            }
        }
        return names;
    }

    // ------------------------------------------------------------------ answers

    private static final String PATIENT_ID = "patientId";
    private static final String WORKLISTS = "/security/patient-read-worklists.txt";

    /** Properties that make a row about one identified patient, whatever else it holds. */
    private static final List<String> PATIENT_IDENTITY = List.of(
        "getPatientId", PATIENT_ID, "getPatient", "patient", "getPatientName", "patientName",
        "getPatientFullName", "patientFullName", "getPatientMrn", "patientMrn");

    private record Answer(boolean rows, Class<?> type) { }

    @Test
    @DisplayName("every answer that names a patient is attributed to them, or declared for what it is")
    void everyAnswerThatNamesAPatientIsAttributedOrDeclared() throws IOException {
        Set<String> worklists = worklists();
        Set<String> undeclared = new TreeSet<>();
        Set<String> seen = new TreeSet<>();

        for (Class<?> controller : controllers()) {
            String prefix = classPrefix(controller);
            for (Method method : controller.getDeclaredMethods()) {
                GetMapping get = AnnotatedElementUtils.findMergedAnnotation(method, GetMapping.class);
                if (get == null) {
                    continue;
                }
                String name = controller.getSimpleName() + "#" + method.getName();
                List<String> routes = routes(prefix, get);
                if (!answerNeedsADeclaration(routes, method)) {
                    continue;
                }
                seen.add(name);
                if (!worklists.contains(name)) {
                    undeclared.add(name + "  " + routes);
                }
            }
        }

        assertThat(undeclared)
            .withFailMessage("""
                These GET endpoints return records that name a patient, and the access auditor \
                cannot tell whose record was read: the request names no patient, and the answer \
                is a list (or names the patient without an id).

                %s

                Say what the endpoint is:
                  - the rows of ONE patient (the specimens of an order): \
                @PatientAccessAudited(fromAnswer = true);
                  - the patient is named by a request parameter: call it patientId;
                  - a worklist of MANY patients: add "Controller#method" to \
                src/test/resources%s;
                  - not a read of a patient's record: @PatientAccessAudited(skip = true), with the reason.""",
                String.join("\n", undeclared), WORKLISTS)
            .isEmpty();

        Set<String> stale = new TreeSet<>(worklists);
        stale.removeAll(seen);
        assertThat(stale)
            .withFailMessage("%s lists endpoints that no longer need a line (removed, renamed, or now "
                + "attributed): %s", WORKLISTS, stale)
            .isEmpty();
    }

    /**
     * True for a read the auditor attributes to nobody although its answer
     * names a patient. A single record with a readable patient id is
     * attributed at run time, so it needs nothing.
     */
    private static boolean answerNeedsADeclaration(List<String> routes, Method method) {
        if (isDeclared(method) || requestParameterNames(method).contains(PATIENT_ID)) {
            return false;
        }
        // /me/**: a person's own lists (a patient's own record, a clinician's own worklists).
        if (routes.stream().allMatch(route -> route.startsWith("/me/") || isAttributable(route, method))) {
            return false;
        }
        Optional<Answer> answer = answerOf(method.getGenericReturnType());
        if (answer.isEmpty()) {
            return false;
        }
        boolean readable = PatientOfAnswer.namesPatient(answer.get().type());
        if (!answer.get().rows() && readable) {
            return false;
        }
        return readable || carriesPatientIdentity(answer.get().type());
    }

    private static boolean carriesPatientIdentity(Class<?> type) {
        if (type.getName().startsWith("java.")) {
            return false;
        }
        for (Method accessor : type.getMethods()) {
            if (accessor.getParameterCount() == 0 && PATIENT_IDENTITY.contains(accessor.getName())) {
                return true;
            }
        }
        return false;
    }

    /** The record type an endpoint answers with, and whether it answers with rows of it. */
    private static Optional<Answer> answerOf(Type declared) {
        Type type = declared;
        boolean rows = false;
        for (int depth = 0; depth < 6; depth++) {
            if (type instanceof WildcardType wildcard && wildcard.getUpperBounds().length == 1) {
                type = wildcard.getUpperBounds()[0];
            } else if (type instanceof GenericArrayType array) {
                rows = true;
                type = array.getGenericComponentType();
            } else if (type instanceof Class<?> raw && raw.isArray()) {
                rows = true;
                type = raw.getComponentType();
            } else if (type instanceof ParameterizedType parameterized
                    && parameterized.getRawType() instanceof Class<?> raw
                    && parameterized.getActualTypeArguments().length == 1) {
                if (Iterable.class.isAssignableFrom(raw)) {
                    rows = true;
                } else if (raw != ResponseEntity.class && raw != ApiResponseWrapper.class && raw != Optional.class) {
                    return Optional.empty();
                }
                type = parameterized.getActualTypeArguments()[0];
            } else {
                break;
            }
        }
        return type instanceof Class<?> record && !record.isPrimitive()
            ? Optional.of(new Answer(rows, record)) : Optional.empty();
    }

    private static Set<String> worklists() throws IOException {
        Set<String> names = new TreeSet<>();
        try (InputStream in = PatientAccessCoverageTest.class.getResourceAsStream(WORKLISTS)) {
            assertThat(in).withFailMessage("%s is missing from the test resources", WORKLISTS).isNotNull();
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                String entry = line.strip();
                if (!entry.isEmpty() && !entry.startsWith("#")) {
                    names.add(entry);
                }
            }
        }
        return names;
    }

    private static List<Class<?>> controllers() {
        ClassPathScanningCandidateComponentProvider scanner =
            new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));

        List<Class<?>> found = new ArrayList<>();
        for (BeanDefinition definition : scanner.findCandidateComponents(CONTROLLER_PACKAGE)) {
            String name = definition.getBeanClassName();
            if (name == null) {
                continue;
            }
            try {
                found.add(Class.forName(name));
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException("Scanned a controller that will not load: " + name, e);
            }
        }
        assertThat(found)
            .withFailMessage("Found no controllers under %s — the scan is broken, not the code",
                CONTROLLER_PACKAGE)
            .isNotEmpty();
        return found;
    }

    private static String classPrefix(Class<?> controller) {
        RequestMapping mapping =
            AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class);
        if (mapping == null || mapping.value().length == 0) {
            return "";
        }
        return normalise(mapping.value()[0]);
    }

    private static List<String> routes(String prefix, GetMapping get) {
        String[] paths = get.value().length > 0 ? get.value() : get.path();
        if (paths.length == 0) {
            return List.of(prefix.isEmpty() ? "/" : prefix);
        }
        List<String> routes = new ArrayList<>();
        for (String path : paths) {
            routes.add(prefix + normalise(path));
        }
        return routes;
    }

    private static String normalise(String path) {
        if (path.isBlank()) {
            return "";
        }
        return path.startsWith("/") ? path : "/" + path;
    }
}
