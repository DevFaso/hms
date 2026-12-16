package com.example.hms.security.oidc;

import com.example.hms.controller.support.AuthControllerProperties;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRole;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.JwtTokenProvider;
import com.example.hms.security.SecondFactorRule;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.example.hms.config.SecurityConstants.CLAIM_AMR;

/**
 * The second-factor rule of the password path, applied to a Keycloak token.
 *
 * <p>A password sign-in by an account that holds a role in
 * {@code app.mfa.required-roles} is completed with a code
 * ({@link SecondFactorRule}). The identity provider's sign-in must give the same
 * assurance: a token for such an account is accepted only when its {@code amr}
 * claim holds {@code otp} (the realm's AMR mapper stamps it after the OTP form;
 * the same proof {@code ProviderMfaGate} reads). The realm decides who is ASKED
 * for a code; this decides whose token is ACCEPTED without one.
 *
 * <p>Two role sets are checked, and either one requiring the factor is enough:
 * <ul>
 *   <li>the roles the token itself claims (they become the request's
 *       authorities, whether or not a local account is linked);</li>
 *   <li>every role the linked local account holds, as on the password path
 *       (QA D5204: never only the role of the session).</li>
 * </ul>
 *
 * <p>The refusal is the step-up challenge of RFC 9470: 401 with
 * {@code WWW-Authenticate: Bearer error="insufficient_user_authentication"}.
 * The remedy is at the identity provider (set up an authenticator there and
 * sign in again), so the token opens nothing here. One request is still
 * answered, as an anonymous one: the public sign-out ({@link #admits}), so the
 * client can end its session before it sends its holder to the provider. The
 * realm must ask every such role for a code (the {@code hms browser} flow of
 * {@code keycloak/realm-export.json}; {@code DeployedSecondFactorDefaultsGuardTest}
 * holds the two together), or its holder could never present one.
 *
 * <p>Created only with the rest of the Keycloak stack
 * ({@code app.auth.oidc.issuer-uri} set).
 */
@Component
@ConditionalOnExpression("'${app.auth.oidc.issuer-uri:}' != ''")
public class OidcSecondFactorGate {

    /** RFC 9470 section 3: the token's authentication does not meet the resource's requirement. */
    public static final String WWW_AUTHENTICATE_CHALLENGE =
        "Bearer error=\"insufficient_user_authentication\", "
            + "error_description=\"A second authentication factor is required\"";

    /**
     * What a refused token's holder may still call. Every entry is a public
     * endpoint: the request goes on WITHOUT the token's identity, so the list
     * grants nothing a caller with no token does not have.
     */
    private static final Set<String> ADMITTED = Set.of("POST /auth/logout");

    private final UserRepository userRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final AuthControllerProperties authProps;

    public OidcSecondFactorGate(UserRepository userRepository,
                                UserRoleHospitalAssignmentRepository assignmentRepository,
                                AuthControllerProperties authProps) {
        this.userRepository = userRepository;
        this.assignmentRepository = assignmentRepository;
        this.authProps = authProps;
    }

    /**
     * Whether the token must be refused: it carries no second factor, and the
     * roles it claims or the linked account's roles require one.
     *
     * @param localUserId the linked local account, or {@code null} for a
     *                    principal with none
     */
    public boolean refuses(JwtAuthenticationToken authentication, UUID localUserId) {
        if (JwtTokenProvider.amrHoldsOtp(authentication.getToken().getClaims().get(CLAIM_AMR))) {
            return false;
        }
        return claimedRolesRequireIt(authentication) || accountRequiresIt(localUserId);
    }

    /**
     * Whether the request is one the holder of a refused token (no second
     * factor, or a sign-in the kill switch ended) may still make: the sign-out.
     * The filter lets it through with the security context cleared.
     */
    public static boolean admits(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String method = request.getMethod();
        if (uri == null || method == null) {
            return false;
        }
        String contextPath = request.getContextPath() == null ? "" : request.getContextPath();
        if (!uri.startsWith(contextPath)) {
            return false;
        }
        return ADMITTED.contains(method + " " + uri.substring(contextPath.length()));
    }

    /** Answers the step-up challenge. Names no account and no role. */
    public static void writeRefusal(HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader("WWW-Authenticate", WWW_AUTHENTICATE_CHALLENGE);
    }

    /** The token's own roles, read by the one rule as the roles of an account with no assignment. */
    private boolean claimedRolesRequireIt(JwtAuthenticationToken authentication) {
        User claimed = new User();
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            claimed.getUserRoles().add(UserRole.builder()
                .role(Role.builder().code(authority.getAuthority()).build())
                .build());
        }
        return SecondFactorRule.requiredFor(claimed, List.of(), authProps.mfaRequiredRoles());
    }

    /** Every role the linked account holds (two reads, only for a token without the factor). */
    private boolean accountRequiresIt(UUID localUserId) {
        if (localUserId == null) {
            return false;
        }
        return userRepository.findById(localUserId)
            .map(user -> SecondFactorRule.requiredFor(user,
                assignmentRepository.findByUser(user), authProps.mfaRequiredRoles()))
            .orElse(false);
    }
}
