package com.example.hms.architecture;

import com.example.hms.controller.AuthController;
import com.example.hms.model.User;
import com.example.hms.security.SecondFactorRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D5204, held for the whole class:
 * <ol>
 *   <li>A request's {@code HospitalContext} is built only from the assignments its session acts
 *       through ({@code ActingHospitalRoles.ofSession}): every {@code liveContext(} call outside the
 *       two places that must see every role (the provider confinement flag of the session bootstrap
 *       and the provider second-factor gate, neither of which becomes a request's context) passes the
 *       session's roles.</li>
 *   <li>A request's authorities are narrowed to the roles held where it acts: both auth filters set
 *       the authentication through {@code SuperAdminAuthorities.reconcile}, that applies
 *       {@code ActingHospitalRoles.authoritiesAt}, and a controller narrowing the hospital
 *       ({@code ActingScopeResolver.narrowTo}) re-applies it.</li>
 *   <li>The second factor is decided from every role the account holds: {@code app.mfa.required-roles}
 *       is read only as the argument of {@code SecondFactorRule.requiredFor}, which takes the account,
 *       and no sign-in method decides it from a role list.</li>
 * </ol>
 */
@DisplayName("D5204: roles and the second factor follow the hospital the request acts at")
class ActingHospitalRolesGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");
    private static final List<String> SIGN_IN_DECIDERS = List.of("mfarequired", "challenged", "lapsedsecondfactor");
    private static final String METHOD_END = "\n    }\n";
    private static final Pattern LIVE_CONTEXT_CALL = Pattern.compile("(?<![\\w])liveContext\\(");
    private static final Pattern DECLARATION = Pattern.compile(
        "(?:public|private|protected|static)[^;{=]*\\bliveContext\\($");

    /** The callers that build a context from every role on purpose, and why. */
    private static final Map<String, String> EVERY_ROLE = Map.of(
        "service/AuthBootstrapServiceImpl.java", "the provider confinement flag: decided from every assignment",
        "security/provider/ProviderMfaGate.java", "the provider second factor: decided from every assignment");

    /** The session-narrowing spellings a producer call may use. */
    private static final List<String> SESSION_NARROWED = List.of("ofSession(", "sessionRoles", "sessionRolesOf(");

    @Test
    @DisplayName("every request context is built from the assignments the session acts through")
    void everyContextProducerNarrowsToTheSession() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path file : javaFiles()) {
            String rel = MAIN.relativize(file).toString().replace('\\', '/');
            if (EVERY_ROLE.containsKey(rel)) {
                continue;
            }
            String src = read(file);
            Matcher call = LIVE_CONTEXT_CALL.matcher(src);
            while (call.find()) {
                if (isComment(src, call.start())) {
                    continue;
                }
                String head = src.substring(lineStart(src, call.start()), call.end());
                if (DECLARATION.matcher(head.trim()).find()) {
                    continue;
                }
                String args = arguments(src, call.end());
                // ProviderCallerResolver.liveContext(principal): the one-argument wrapper narrows itself.
                boolean oneArgument = topLevelCommas(args) == 0;
                if (oneArgument || SESSION_NARROWED.stream().anyMatch(args::contains)) {
                    continue;
                }
                offenders.add(rel + ":" + lineOf(src, call.start()) + " liveContext(" + args + ")");
            }
        }
        assertThat(offenders)
            .as("a request context must be built from the session's assignments (ActingHospitalRoles.ofSession)")
            .isEmpty();
    }

    @Test
    @DisplayName("every producer of a request context builds the session's context")
    void everyProducerBuildsTheSessionsContext() throws IOException {
        assertThat(read(MAIN.resolve("security/JwtTokenProvider.java")))
            .contains("ActingScopeResolver.sessionContext(").contains("ActingHospitalRoles.sessionRolesOf(authentication)");
        assertThat(read(MAIN.resolve("security/provider/ProviderCallerResolver.java")))
            .contains("ActingScopeResolver.sessionContext(").contains("ActingHospitalRoles.sessionRolesOf(");
        assertThat(read(MAIN.resolve("security/oidc/KeycloakHospitalContextResolver.java")))
            .contains("actingScopeResolver.sessionContext(");
        String resolver = read(MAIN.resolve("security/tenant/ActingScopeResolver.java"));
        String ensure = resolver.substring(resolver.indexOf("private HospitalContext ensureContext()"));
        assertThat(ensure.substring(0, ensure.indexOf(METHOD_END)))
            .contains("sessionContext(").contains("ActingHospitalRoles.sessionRolesOf(auth)");
    }

    @Test
    @DisplayName("the bypass list still names real callers")
    void everyRoleCallersStillExist() throws IOException {
        for (String rel : EVERY_ROLE.keySet()) {
            assertThat(read(MAIN.resolve(rel))).as(rel).contains("liveContext(");
        }
    }

    @Test
    @DisplayName("both auth filters and the controller narrowing apply the acting-hospital roles")
    void authoritiesFollowTheActingHospital() throws IOException {
        assertThat(read(MAIN.resolve("security/SuperAdminAuthorities.java")))
            .contains("ActingHospitalRoles.authoritiesAt(");
        assertThat(read(MAIN.resolve("security/JwtAuthenticationFilter.java")))
            .contains("SuperAdminAuthorities.reconcile(authentication, context)");
        assertThat(read(MAIN.resolve("security/oidc/KeycloakHospitalContextFilter.java")))
            .contains("SuperAdminAuthorities.reconcile(jwtAuth, context)")
            .contains("ActingHospitalRoles.sessionRolesOf(jwtAuth)");
        String resolver = read(MAIN.resolve("security/tenant/ActingScopeResolver.java"));
        String narrowTo = resolver.substring(resolver.indexOf("public ActingScope narrowTo("));
        narrowTo = narrowTo.substring(0, narrowTo.indexOf(METHOD_END));
        assertThat(narrowTo).contains("SuperAdminAuthorities.reconcileAt(");
    }

    @Test
    @DisplayName("the second factor is decided from every role the account holds, never a narrowed set")
    void secondFactorIsDecidedFromEveryRoleHeld() throws IOException, NoSuchMethodException {
        List<String> offenders = new ArrayList<>();
        for (Path file : javaFiles()) {
            String rel = MAIN.relativize(file).toString().replace('\\', '/');
            if (rel.equals("controller/support/AuthControllerProperties.java")) {
                continue;
            }
            String src = read(file);
            int at = src.indexOf("mfaRequiredRoles()");
            while (at >= 0) {
                String line = src.substring(lineStart(src, at), src.indexOf('\n', at));
                String before = src.substring(Math.max(0, at - 200), at);
                if (!before.contains("SecondFactorRule.requiredFor(")) {
                    offenders.add(rel + ":" + lineOf(src, at) + " " + line.trim());
                }
                at = src.indexOf("mfaRequiredRoles()", at + 1);
            }
        }
        assertThat(offenders).as("app.mfa.required-roles is read only by SecondFactorRule.requiredFor").isEmpty();

        Method rule = SecondFactorRule.class.getMethod("requiredFor", User.class, Collection.class, List.class);
        assertThat(rule.getParameterTypes()[0]).isEqualTo(User.class);
        assertThat(Stream.of(SecondFactorRule.class.getDeclaredMethods())
            .filter(m -> Modifier.isPublic(m.getModifiers()))
            .map(Method::getName)).containsExactly("requiredFor");

        List<String> roleListDeciders = Stream.of(AuthController.class.getDeclaredMethods())
            .filter(m -> !m.isSynthetic())
            .filter(m -> SIGN_IN_DECIDERS.stream().anyMatch(m.getName().toLowerCase(java.util.Locale.ROOT)::contains))
            .filter(m -> Stream.of(m.getParameterTypes()).anyMatch(Collection.class::isAssignableFrom))
            .map(Method::getName)
            .toList();
        assertThat(roleListDeciders).as("a sign-in decides the second factor from the account, not a role list")
            .isEmpty();
    }

    // ── helpers ────────────────────────────────────────────────────────

    private static List<Path> javaFiles() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            return files.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static String arguments(String src, int open) {
        int depth = 1;
        int i = open;
        while (i < src.length() && depth > 0) {
            char c = src.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            }
            i++;
        }
        return src.substring(open, i - 1);
    }

    private static int topLevelCommas(String args) {
        int depth = 0;
        int commas = 0;
        for (char c : args.toCharArray()) {
            if (c == '(' || c == '<' || c == '{') {
                depth++;
            } else if (c == ')' || c == '>' || c == '}') {
                depth--;
            } else if (c == ',' && depth == 0) {
                commas++;
            }
        }
        return commas;
    }

    private static boolean isComment(String src, int at) {
        String line = src.substring(lineStart(src, at), at).trim();
        return line.startsWith("*") || line.startsWith("//") || line.startsWith("/*");
    }

    private static int lineStart(String src, int at) {
        return src.lastIndexOf('\n', at) + 1;
    }

    private static int lineOf(String src, int at) {
        return (int) src.substring(0, at).chars().filter(c -> c == '\n').count() + 1;
    }
}
