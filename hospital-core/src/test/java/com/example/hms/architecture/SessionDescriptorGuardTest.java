package com.example.hms.architecture;

import com.example.hms.security.WsTicketService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A staff member with several roles opens a session with ONE of them (and acts at one hospital).
 * Whatever describes or extends that session describes the session, never the account: its first
 * staff row, or every role it holds. Held across the codebase:
 * <ul>
 *   <li>a session answer (the session bootstrap, a sign-in answer) that sets a staff id takes it
 *       through {@code SessionStaffRecord}, the one rule for whether the account's staff record is
 *       the session's;</li>
 *   <li>a live-update ticket is issued only with the session's roles and hospital (no account-only
 *       {@code issue}), and the socket it opens acts through those roles
 *       ({@code SessionRoles.stillHeld}), never the account's authorities;</li>
 *   <li>a support session is minted with the ONE role chosen, as at sign-in, never the target's
 *       whole role list.</li>
 * </ul>
 */
@DisplayName("A session's descriptors follow the session, not the account")
class SessionDescriptorGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");
    private static final Pattern SESSION_ANSWER =
        Pattern.compile("\\b(?:SessionBootstrapResponseDTO|JwtResponse)\\.builder\\(\\)");
    private static final Pattern STAFF_ID = Pattern.compile("\\.staffId\\(");
    private static final Pattern IMPERSONATION_MINT = Pattern.compile("\\bgenerateImpersonationAccessToken\\(");
    private static final Pattern DESCRIPTOR =
        Pattern.compile("new\\s+TokenUserDescriptor\\(([^;]*?)\\);", Pattern.DOTALL);

    @Test
    @DisplayName("a session answer that names a staff id takes it through SessionStaffRecord")
    void sessionAnswersUseTheSessionsStaffRecord() throws IOException {
        List<String> offenders = new ArrayList<>();
        List<String> answers = new ArrayList<>();
        for (Path file : javaFiles()) {
            String src = read(file);
            if (SESSION_ANSWER.matcher(src).find() && STAFF_ID.matcher(src).find()) {
                answers.add(MAIN.relativize(file).toString());
                if (!src.contains("SessionStaffRecord.")) {
                    offenders.add(MAIN.relativize(file) + " sets a session answer's staff id from the account's record");
                }
            }
        }
        assertThat(answers).as("the session answers found").contains(
            "service/AuthBootstrapServiceImpl.java", "controller/AuthController.java");
        assertThat(offenders).isEmpty();
    }

    @Test
    @DisplayName("a ws-ticket is issued with the session's roles and hospital, and the socket acts through them")
    void ticketsCarryTheSession() throws IOException {
        for (Method method : WsTicketService.class.getMethods()) {
            if (method.getName().equals("issue")) {
                assertThat(Arrays.asList(method.getParameterTypes()))
                    .as("no ticket is issued for an account alone")
                    .containsExactly(String.class, Set.class, UUID.class);
            }
        }
        String filter = read(MAIN.resolve("security/JwtAuthenticationFilter.java"));
        assertThat(filter)
            .as("the socket acts through the ticket's session roles the account still holds")
            .contains("SessionRoles.stillHeld(session.roles()")
            .doesNotContain("userDetails, null, userDetails.getAuthorities()");
        String controller = read(MAIN.resolve("controller/AuthController.java"));
        assertThat(controller).contains("wsTicketService.issue(authentication.getName(), sessionRoles, hospitalId)");
    }

    @Test
    @DisplayName("a support session is minted with the one role chosen")
    void supportSessionsCarryOneRole() throws IOException {
        List<String> offenders = new ArrayList<>();
        int minted = 0;
        for (Path file : javaFiles()) {
            String src = read(file);
            if (!IMPERSONATION_MINT.matcher(src).find() || file.endsWith("JwtTokenProvider.java")) {
                continue;
            }
            Matcher descriptor = DESCRIPTOR.matcher(src);
            while (descriptor.find()) {
                minted++;
                String args = descriptor.group(1);
                String roles = args.substring(args.lastIndexOf(',') + 1).trim();
                if (!roles.matches("List\\.of\\(\\w+\\)")) {
                    offenders.add(MAIN.relativize(file) + " mints a support session with " + roles);
                }
            }
        }
        assertThat(minted).as("support-session mints found").isPositive();
        assertThat(offenders).isEmpty();
    }

    private static List<Path> javaFiles() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            return files.filter(path -> path.toString().endsWith(".java")).toList();
        }
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
