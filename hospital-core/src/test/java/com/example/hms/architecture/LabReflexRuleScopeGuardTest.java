package com.example.hms.architecture;

import com.example.hms.controller.LabReflexRuleController;
import com.example.hms.service.LabReflexRuleService;
import com.example.hms.service.LabReflexRuleServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/**
 * A reflex rule has no hospital column: it is maintained where its trigger
 * test is defined ({@code LabReflexRuleServiceImpl.assertMayMaintain}). This
 * keeps every way of writing one behind that check:
 * <ul>
 *   <li>every write endpoint of the controller hands its work to the service,
 *       never to the repository;</li>
 *   <li>every service method that is not a read checks the trigger test, and
 *       the ordered test, before it saves;</li>
 *   <li>no other production class saves or deletes a rule (a seed, an import
 *       or a bulk path would bypass the check) or writes the table in SQL.</li>
 * </ul>
 */
class LabReflexRuleScopeGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");
    private static final Path SERVICE = MAIN.resolve("service/LabReflexRuleServiceImpl.java");
    private static final Pattern READ = Pattern.compile("^(get|list|find|search|count)");
    private static final Pattern PUBLIC_METHOD = Pattern.compile("(?m)^    public [\\w<>,.? ]+ (\\w+)\\(");
    private static final Pattern SQL_WRITE = Pattern.compile(
        "(insert\\s+into|update|delete\\s+from)\\s+lab\\.reflex_rules", Pattern.CASE_INSENSITIVE);
    private static final Pattern REPOSITORY_FIELD = Pattern.compile("LabReflexRuleRepository\\s+(\\w+)\\s*[;,)]");

    @Test
    void everyWriteEndpointGoesThroughTheService() throws IOException {
        String controller = Files.readString(MAIN.resolve("controller/LabReflexRuleController.java"), StandardCharsets.UTF_8);
        assertThat(controller).as("the controller never holds the repository").doesNotContain("LabReflexRuleRepository");

        List<String> writes = new ArrayList<>();
        for (Method handler : LabReflexRuleController.class.getDeclaredMethods()) {
            if (handler.isAnnotationPresent(PostMapping.class) || handler.isAnnotationPresent(PutMapping.class)
                || handler.isAnnotationPresent(PatchMapping.class) || handler.isAnnotationPresent(DeleteMapping.class)) {
                writes.add(handler.getName());
                assertThat(bodyOf(controller, handler.getName())).as(handler.getName())
                    .contains("labReflexRuleService.");
            }
        }
        assertThat(writes).as("the write endpoints this guard knows").contains("createRule", "updateRule");
    }

    @Test
    void everyServiceWriteChecksTheTriggerAndTheOrderedTest() throws IOException {
        String service = Files.readString(SERVICE, StandardCharsets.UTF_8);
        List<String> writes = new ArrayList<>();
        Matcher m = PUBLIC_METHOD.matcher(service);
        while (m.find()) {
            String name = m.group(1);
            if (READ.matcher(name).find()) {
                continue;
            }
            writes.add(name);
            String body = bodyOf(service, name);
            assertThat(body).as(name + " checks who may maintain the rule").contains("assertMayMaintain(");
            assertThat(body).as(name + " checks the test the rule orders").contains("assertOrderedTestWithinScope(");
            assertThat(body.indexOf("assertMayMaintain(")).as(name + " checks before it saves")
                .isLessThan(body.indexOf(".save("));
        }
        // Every write the interface declares is one this guard scanned.
        List<String> declared = Arrays.stream(LabReflexRuleService.class.getDeclaredMethods())
            .map(Method::getName).filter(name -> !READ.matcher(name).find()).toList();
        assertThat(writes).containsAll(declared).isNotEmpty();
    }

    @Test
    void noOtherProductionCodeWritesARule() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                if (SQL_WRITE.matcher(source).find()) {
                    offenders.add(file + " writes lab.reflex_rules in SQL");
                }
                if (file.equals(SERVICE)) {
                    continue;
                }
                Matcher field = REPOSITORY_FIELD.matcher(source);
                while (field.find()) {
                    Pattern write = Pattern.compile("\\b" + Pattern.quote(field.group(1))
                        + "\\s*\\.\\s*(save\\w*|delete\\w*|flush\\w*)\\s*\\(");
                    if (write.matcher(source).find()) {
                        offenders.add(file + " writes reflex rules through " + field.group(1));
                    }
                }
            }
        }
        assertThat(offenders).isEmpty();
    }

    /**
     * Reading rules: the hospital list names both tests of a rule, so the
     * scoped finder filters on the trigger test's hospital AND the ordered
     * test's; the only other reader is the reflex engine, which checks both
     * tests against the parent order's hospital before it orders anything.
     */
    @Test
    void everyReadOfRulesScopesBothTests() throws IOException {
        String repository = Files.readString(MAIN.resolve("repository/LabReflexRuleRepository.java"), StandardCharsets.UTF_8);
        String visibleAt = repository.substring(repository.indexOf("@Query"), repository.indexOf("findVisibleAt("));
        assertThat(visibleAt).as("the scoped list filters on the trigger test")
            .contains("r.triggerTestDefinition").containsPattern("th\\.id = :hospitalId");
        assertThat(visibleAt).as("the scoped list filters on the ordered test")
            .contains("r.reflexTestDefinition").containsPattern("oh\\.id = :hospitalId");

        String engine = Files.readString(MAIN.resolve("service/LabResultServiceImpl.java"), StandardCharsets.UTF_8);
        String declared = engine.substring(engine.indexOf("private void createReflexChildOrder("));
        assertThat(bodyOf(declared, "createReflexChildOrder")).as("the engine checks both tests against the order's hospital")
            .contains("definedHereOrShared(triggerHospitalId, orderHospitalId)")
            .contains("definedHereOrShared(orderedHospitalId, orderHospitalId)");

        List<String> readers = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                if (!file.equals(SERVICE) && REPOSITORY_FIELD.matcher(source).find()) {
                    readers.add(file.getFileName().toString());
                }
            }
        }
        assertThat(readers).as("the classes that read reflex rules, each checked above").containsExactly("LabResultServiceImpl.java");
    }

    /** The body of the first method named {@code name} in {@code source}, by brace count. */
    /**
     * R117-D-15: the URL rules admitted the lab director and the quality manager, the
     * annotations did not, so both got 403. The two lists and the service's roles agree.
     */
    @Test
    void theAnnotationsTheUrlRulesAndTheServiceNameTheSameRoles() throws IOException {
        String security = Files.readString(MAIN.resolve("config/SecurityConfig.java"), StandardCharsets.UTF_8);
        Set<String> reads = urlRoles(security, "GET");
        Set<String> writes = urlRoles(security, "POST");

        assertThat(reads).contains("LAB_DIRECTOR", "QUALITY_MANAGER");
        assertThat(urlRoles(security, "PUT")).isEqualTo(writes);
        for (Method handler : LabReflexRuleController.class.getDeclaredMethods()) {
            PreAuthorize allowed = handler.getAnnotation(PreAuthorize.class);
            if (allowed == null) {
                continue;
            }
            assertThat(quoted(allowed.value())).as(handler.getName())
                .isEqualTo(handler.isAnnotationPresent(GetMapping.class) ? reads : writes);
        }

        Field field = assertDoesNotThrow(() -> LabReflexRuleServiceImpl.class.getDeclaredField("MAINTAIN_ROLES"));
        field.setAccessible(true);
        Set<?> maintain = (Set<?>) assertDoesNotThrow(() -> field.get(null));
        assertThat(maintain.stream().map(role -> role.toString().substring("ROLE_".length())).collect(Collectors.toSet()))
            .as("every role that may write, checked at the hospital (a super-admin passes before it)")
            .isEqualTo(writes.stream().filter(role -> !"SUPER_ADMIN".equals(role)).collect(Collectors.toSet()));
    }

    private static Set<String> urlRoles(String security, String method) {
        Matcher block = Pattern.compile(
            "requestMatchers\\(HttpMethod\\." + method + ",\\s+API_LAB_REFLEX_RULES[^)]*\\)\\s*\\.hasAnyAuthority\\(([^)]*)\\)")
            .matcher(security);
        assertThat(block.find()).as("the URL rule for " + method).isTrue();
        return Arrays.stream(block.group(1).split(","))
            .map(name -> name.trim().substring("ROLE_".length()))
            .collect(Collectors.toSet());
    }

    private static Set<String> quoted(String expression) {
        return Pattern.compile("'([A-Z_]+)'").matcher(expression).results()
            .map(match -> match.group(1))
            .collect(Collectors.toSet());
    }

    private static String bodyOf(String source, String name) {
        Matcher m = Pattern.compile("\\s" + Pattern.quote(name) + "\\(").matcher(source);
        assertThat(m.find()).as("method " + name).isTrue();
        // Past the parameter list (whose annotations may hold braces), to the body's brace.
        int close = m.end();
        for (int parens = 1; parens > 0; close++) {
            char c = source.charAt(close);
            parens += c == '(' ? 1 : c == ')' ? -1 : 0;
        }
        int open = source.indexOf('{', close);
        int depth = 0;
        for (int i = open; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return source.substring(open, i + 1);
            }
        }
        throw new AssertionError("unbalanced body of " + name);
    }
}
