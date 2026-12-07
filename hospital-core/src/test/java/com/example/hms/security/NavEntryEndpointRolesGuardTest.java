package com.example.hms.security;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D6007, D6300 (r94), class guard: a sidebar entry was offered to a role its page could not load (the
 * register of urgent alerts to every doctor, the tax attachment to a super-admin with no hospital). The portal
 * table {@code shell/nav-entry-endpoints.ts} lists, for every sidebar entry of {@code shell.ts} that names its
 * {@code roles}, the requests its page sends on load. This test holds the three together:
 * <ul>
 *   <li>every such entry is in the table;</li>
 *   <li>every request of the table is served by a controller whose {@code @PreAuthorize} admits every role the
 *       entry is offered to;</li>
 *   <li>an entry whose endpoint narrows a role further in the service (on a fact the token does not carry) is
 *       gated in the shell by the server's answer.</li>
 * </ul>
 */
class NavEntryEndpointRolesGuardTest {

    private static final Path SHELL_DIR = Path.of("..", "hospital-portal", "src", "app", "shell");
    private static final Path SHELL = SHELL_DIR.resolve("shell.ts");
    private static final Path TABLE = SHELL_DIR.resolve("nav-entry-endpoints.ts");

    private static final Pattern ROUTE = Pattern.compile("route:\\s*'([^']+)'");
    private static final Pattern ROLES = Pattern.compile("roles:\\s*\\[([^\\]]*)]");
    private static final Pattern QUOTED_ROLE = Pattern.compile("'(ROLE_[A-Z_]+)'");
    private static final Pattern TABLE_ENTRY = Pattern.compile("'(/[^']*)':\\s*\\[([^\\]]*)]");
    private static final Pattern REQUEST = Pattern.compile("'(GET|POST|PUT|PATCH|DELETE) (/[^']*)'");
    private static final Pattern CONSTANT_ROLE = Pattern.compile("SecurityConstants\\)\\.(ROLE_[A-Z_]+)");
    private static final Pattern NARROWED_ENTRY = Pattern.compile("'(/[^']*)':\\s*'([^']+)'");

    @Test
    void everySidebarEntryOfferedToNamedRolesLoadsOnlyWhatTheServerAdmitsForThem() throws Exception {
        Map<String, Set<String>> entries = navEntriesWithRoles();
        assertThat(entries).as("sidebar entries with roles read from %s", SHELL).hasSizeGreaterThanOrEqualTo(40);
        Map<String, List<PharmacyPageEndpointRolesTest.Endpoint>> table = loadEndpoints();
        Set<String> narrowed = narrowed().keySet();

        Set<String> missing = new TreeSet<>(entries.keySet());
        missing.removeAll(table.keySet());
        assertThat(missing).as("sidebar entries with roles missing from %s", TABLE).isEmpty();

        List<PharmacyPageEndpointRolesTest.Handler> handlers = PharmacyPageEndpointRolesTest.handlers();
        List<String> refused = new ArrayList<>();
        for (Map.Entry<String, List<PharmacyPageEndpointRolesTest.Endpoint>> row : table.entrySet()) {
            Set<String> offered = entries.get(row.getKey());
            assertThat(offered).as("%s is in the table but is no sidebar entry with roles", row.getKey())
                    .isNotNull();
            for (PharmacyPageEndpointRolesTest.Endpoint endpoint : row.getValue()) {
                PharmacyPageEndpointRolesTest.Handler handler = PharmacyPageEndpointRolesTest.resolve(
                        endpoint, handlers);
                assertThat(handler).as("no controller serves %s %s (%s)", endpoint.verb(), endpoint.path(),
                        row.getKey()).isNotNull();
                Set<String> allowed = PharmacyPageEndpointRolesTest.rolesOf(handler.method());
                if (allowed == null) {
                    continue;
                }
                allowed = withConstantRoles(allowed, handler.method());
                Set<String> refusedRoles = new TreeSet<>(offered);
                refusedRoles.removeAll(allowed);
                if (!refusedRoles.isEmpty()) {
                    refused.add(row.getKey() + " -> " + endpoint.verb() + " " + endpoint.path() + " ("
                            + handler.method().getDeclaringClass().getSimpleName() + "#"
                            + handler.method().getName() + ") refuses " + refusedRoles);
                }
            }
        }
        assertThat(refused).as("sidebar entries offered to a role their page cannot load (QA D6007)").isEmpty();
        assertThat(narrowed).as("narrowed entries are sidebar entries").isNotEmpty().allMatch(table::containsKey);
    }

    @Test
    void anEntryTheServiceNarrowsIsGatedByTheServersAnswer() throws Exception {
        String shell = Files.readString(SHELL, StandardCharsets.UTF_8);
        Map<String, String> narrowed = narrowed();
        assertThat(narrowed).containsKey("/urgent-alerts/incidents");
        for (Map.Entry<String, String> row : narrowed.entrySet()) {
            int at = shell.indexOf("route: '" + row.getKey() + "'");
            assertThat(at).as("%s is a sidebar entry", row.getKey()).isPositive();
            // The gate sits in the condition that pushes the entry, just above its literal.
            String before = shell.substring(Math.max(0, at - 1200), at);
            assertThat(before).as("%s must be offered only on the server's answer (%s)", row.getKey(),
                    row.getValue()).contains(row.getValue());
        }
    }

    /** A role named through {@code T(...SecurityConstants).ROLE_X} in the expression counts like a quoted one. */
    private static Set<String> withConstantRoles(Set<String> allowed, java.lang.reflect.Method method) {
        org.springframework.security.access.prepost.PreAuthorize pre =
                org.springframework.core.annotation.AnnotatedElementUtils.findMergedAnnotation(method,
                        org.springframework.security.access.prepost.PreAuthorize.class);
        if (pre == null) {
            pre = org.springframework.core.annotation.AnnotatedElementUtils.findMergedAnnotation(
                    method.getDeclaringClass(), org.springframework.security.access.prepost.PreAuthorize.class);
        }
        Set<String> out = new TreeSet<>(allowed);
        if (pre != null) {
            Matcher constant = CONSTANT_ROLE.matcher(pre.value());
            while (constant.find()) {
                out.add(constant.group(1));
            }
        }
        return out;
    }

    /** Each sidebar route of shell.ts that names its roles, with those roles. */
    static Map<String, Set<String>> navEntriesWithRoles() throws IOException {
        String shell = Files.readString(SHELL, StandardCharsets.UTF_8);
        Map<String, Set<String>> out = new LinkedHashMap<>();
        Matcher route = ROUTE.matcher(shell);
        while (route.find()) {
            String item = enclosingObject(shell, route.start());
            Matcher roles = ROLES.matcher(item);
            if (!roles.find()) {
                continue;
            }
            Set<String> set = out.computeIfAbsent(route.group(1), k -> new TreeSet<>());
            Matcher role = QUOTED_ROLE.matcher(roles.group(1));
            while (role.find()) {
                set.add(role.group(1));
            }
        }
        return out;
    }

    /** The object literal around {@code at}: from its opening brace to its closing one. */
    private static String enclosingObject(String source, int at) {
        int start = at;
        int depth = 0;
        while (start > 0) {
            char c = source.charAt(start);
            if (c == '}') {
                depth++;
            } else if (c == '{') {
                if (depth == 0) {
                    break;
                }
                depth--;
            }
            start--;
        }
        int end = at;
        depth = 0;
        while (end < source.length()) {
            char c = source.charAt(end);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                if (depth == 0) {
                    break;
                }
                depth--;
            }
            end++;
        }
        return source.substring(start, Math.min(source.length(), end + 1));
    }

    private static Map<String, List<PharmacyPageEndpointRolesTest.Endpoint>> loadEndpoints() throws IOException {
        String table = section("NAV_ENTRY_LOAD_ENDPOINTS");
        Map<String, List<PharmacyPageEndpointRolesTest.Endpoint>> out = new LinkedHashMap<>();
        Matcher entry = TABLE_ENTRY.matcher(table);
        while (entry.find()) {
            List<PharmacyPageEndpointRolesTest.Endpoint> requests = new ArrayList<>();
            Matcher request = REQUEST.matcher(entry.group(2));
            while (request.find()) {
                requests.add(new PharmacyPageEndpointRolesTest.Endpoint(request.group(1), request.group(2)));
            }
            out.put(entry.group(1), requests);
        }
        return out;
    }

    private static Map<String, String> narrowed() throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        Matcher entry = NARROWED_ENTRY.matcher(section("NAV_ENTRY_SERVER_NARROWED"));
        while (entry.find()) {
            out.put(entry.group(1), entry.group(2));
        }
        return out;
    }

    private static String section(String name) throws IOException {
        String table = Files.readString(TABLE, StandardCharsets.UTF_8);
        int start = table.indexOf("export const " + name);
        assertThat(start).as("%s declares %s", TABLE, name).isNotNegative();
        return table.substring(start, table.indexOf("};", start));
    }
}
