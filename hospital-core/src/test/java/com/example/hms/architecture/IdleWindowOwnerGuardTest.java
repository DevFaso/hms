package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * R115: whose idle window a session is held to is decided in one place for
 * each path, and a support session never reads, extends or clears the target
 * account's window. This guard holds the call sites of the idle gate to the
 * shape that was reviewed, so a new one cannot quietly key the window on the
 * wrong account.
 */
class IdleWindowOwnerGuardTest {

    private static final Path ROOT = Path.of("src/main/java/com/example/hms");

    private static String source(String relative) throws Exception {
        return SourceScan.stripComments(Files.readString(ROOT.resolve(relative)));
    }

    private static List<String> filesMatching(Pattern pattern) throws Exception {
        List<String> files = new ArrayList<>();
        try (var paths = Files.walk(ROOT)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (pattern.matcher(SourceScan.stripComments(Files.readString(path))).find()) {
                    files.add(path.getFileName().toString());
                }
            }
        }
        return files;
    }

    @Test
    void theIdleGateIsCalledOnlyFromTheReviewedCallSites() throws Exception {
        assertThat(filesMatching(Pattern.compile("idleSessionGate\\s*\\.\\s*\\w+\\(")))
            .containsExactlyInAnyOrder("JwtAuthenticationFilter.java", "KeycloakHospitalContextFilter.java",
                "AuthController.java", "MfaController.java");
        // The tracker itself is reached through the gate and nothing else.
        assertThat(filesMatching(Pattern.compile("IdleSessionTracker\\s+\\w+\\s*[;,)]")))
            .containsExactlyInAnyOrder("IdleSessionGate.java");
    }

    @Test
    void onlyTheBearerFilterMeetsASupportSession_andItUsesTheImpersonatorOfTheVerifiedToken() throws Exception {
        assertThat(filesMatching(Pattern.compile("(shouldRejectSupportSession|touchSupportSession)\\(")))
            .containsExactlyInAnyOrder("IdleSessionGate.java", "JwtAuthenticationFilter.java");

        String filter = source("security/JwtAuthenticationFilter.java");
        // The impersonator comes from the token the filter verified, set once by applyAuthentication.
        assertThat(filter).contains("tokenProvider.extractImpersonationContext(jwt)");
        assertThat(filter).contains("idleSessionGate.shouldRejectSupportSession(supportSession.impersonatorUserId())");
        assertThat(filter).contains("idleSessionGate.touchSupportSession(supportSession.impersonatorUserId())");
        // Never from the request.
        assertThat(Pattern.compile("request\\.get(Header|Parameter)\\(\\s*\"[^\"]*[Ii]mpersonat").matcher(filter).find())
            .isFalse();
        // In a support session the target's own window is in the other branch only.
        int touch = filter.indexOf("if (supportSession != null) {\n                idleSessionGate.touchSupportSession");
        if (touch < 0) {
            touch = filter.indexOf("if (supportSession != null) {\r\n                idleSessionGate.touchSupportSession");
        }
        assertThat(touch).as("the touch chooses one window: the impersonator's, else the caller's own").isPositive();
        assertThat(filter.substring(touch, filter.indexOf("return true;", touch)))
            .contains("} else {")
            .contains("idleSessionGate.touchIfHuman(context.getPrincipalUserId()");
    }

    @Test
    void theOtherCallSitesAreNeverASupportSession_andUseTheCallersOwnAccount() throws Exception {
        // A Keycloak token is never a support session: the filter knows no impersonator at all.
        String keycloak = source("security/oidc/KeycloakHospitalContextFilter.java");
        assertThat(keycloak).doesNotContain("Impersonat", "impersonat");
        assertThat(keycloak).contains("idleSessionGate.shouldReject(context.getPrincipalUserId(), jwtAuth.getAuthorities())",
            "idleSessionGate.touchIfHuman(context.getPrincipalUserId(), jwtAuth.getAuthorities())");

        // Sign-in, the second factor and the refresh act on the account that authenticated.
        String auth = source("controller/AuthController.java");
        assertThat(Pattern.compile("idleSessionGate\\.(shouldReject|touchIfHuman)\\((?!user\\.getId\\(\\))").matcher(auth).find())
            .as("AuthController keys the idle window on the authenticated user only").isFalse();
        String mfa = source("controller/MfaController.java");
        assertThat(Pattern.compile("idleSessionGate\\.(shouldReject|touchIfHuman)\\((?!user\\.getId\\(\\))").matcher(mfa).find())
            .isFalse();
    }

    @Test
    void nothingClearsAnIdleWindow_soEndingASessionNeverClearsTheTargets() throws Exception {
        assertThat(filesMatching(Pattern.compile("idleSessionGate\\s*\\.\\s*clear\\(")))
            .as("no caller clears a window today; a sign-out or the end of a support session that starts to "
                + "must clear the signing-out account's own window and never a support session's target")
            .isEmpty();
        // Starting, stopping and ending a support session touch no idle window at all.
        String support = source("service/impl/SupportImpersonationServiceImpl.java");
        assertThat(support).doesNotContain("IdleSession");
    }
}
