package com.example.hms.controller;

import com.example.hms.service.AuthBootstrapService;
import com.example.hms.controller.support.AuthControllerProperties;
import com.example.hms.controller.support.AuthNotificationFacade;
import com.example.hms.payload.dto.LoginRequest;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.JwtTokenProvider;
import com.example.hms.security.LoginAttemptService;
import com.example.hms.security.RefreshTokenCookieService;
import com.example.hms.security.TokenBlacklistService;
import com.example.hms.security.WsTicketService;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.MfaService;
import com.example.hms.service.PasswordHistoryService;
import com.example.hms.service.UserCredentialLifecycleService;
import com.example.hms.service.UserService;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * KC-5 prep — verifies that when {@code app.auth.oidc.required=true} the
 * legacy internal token issuer ({@code POST /auth/login} and
 * {@code POST /auth/token/refresh}) is sealed off with 410 Gone so
 * clients migrate to the Keycloak Auth Code + PKCE flow.
 */
@AutoConfigureMockMvc(addFilters = false)
@WebMvcTest(
    controllers = AuthController.class,
    excludeFilters = @ComponentScan.Filter(
        type = FilterType.REGEX,
        pattern = "com\\.example\\.hms\\.security\\..*"
    )
)
// AuthControllerProperties is a @Component but @WebMvcTest doesn't
// auto-scan components — import it explicitly so the controller's
// constructor dependency resolves.
@org.springframework.context.annotation.Import(AuthControllerProperties.class)
@TestPropertySource(properties = {
    "app.mfa.required-roles=",
    "app.frontend.base-url=https://localhost",
    "app.auth.oidc.required=true",
    // Roadmap row 8 — when the issuer is set the 410 response carries a
    // Link: rel="oauth2-issuer" header (RFC 8414) pointing at the discovery
    // document so clients can self-route to SSO.
    "app.auth.oidc.issuer-uri=https://keycloak.example.com/realms/hms"
})
class AuthControllerOidcRequiredTest {
    private org.springframework.context.MessageSource previousMessageSource;

    @org.junit.jupiter.api.BeforeEach
    void bindApiMessageBundles() {
        // This MVC slice excludes MessageUtil's component; production binds it.
        previousMessageSource = (org.springframework.context.MessageSource)
            org.springframework.test.util.ReflectionTestUtils.getField(com.example.hms.utility.MessageUtil.class, "messageSource");
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
    }

    @org.junit.jupiter.api.AfterEach
    void restoreApiMessageBundles() {
        // Cached application contexts still use the source they installed.
        com.example.hms.utility.MessageUtil.setMessageSource(previousMessageSource);
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;

    @MockitoBean private UserRepository userRepository;
    @MockitoBean private UserRoleHospitalAssignmentRepository assignmentRepository;
    @MockitoBean private com.example.hms.repository.StaffRepository staffRepository;
    @MockitoBean private AuthenticationManager authenticationManager;
    @MockitoBean private JwtTokenProvider jwtTokenProvider;
    @MockitoBean private AuthNotificationFacade authNotificationFacade;
    @MockitoBean private UserService userService;
    @MockitoBean private UserCredentialLifecycleService userCredentialLifecycleService;
    @MockitoBean private TokenBlacklistService tokenBlacklistService;
    @MockitoBean private com.example.hms.security.GlobalSessionRevocationService globalSessionRevocationService;
    @MockitoBean private com.example.hms.security.IdleSessionGate idleSessionGate;
    @MockitoBean private com.example.hms.security.ImpersonationSessionTracker impersonationSessionTracker;
    @MockitoBean private LoginAttemptService loginAttemptService;
    @MockitoBean private AuditEventLogService auditEventLogService;
    @MockitoBean private PasswordHistoryService passwordHistoryService;
    @MockitoBean private MfaService mfaService;
    @MockitoBean private WsTicketService wsTicketService;
    @MockitoBean private RefreshTokenCookieService refreshTokenCookieService;
    @MockitoBean private AuthBootstrapService authBootstrapService;

    private static final String EXPECTED_LINK_HEADER =
        "<https://keycloak.example.com/realms/hms/.well-known/openid-configuration>;"
        + " rel=\"oauth2-issuer\"; type=\"application/json\"";

    @Test
    void login_returns410Gone_whenOidcRequired() throws Exception {
        LoginRequest login = new LoginRequest();
        login.setUsername("alice");
        login.setPassword("irrelevant-because-the-flag-blocks-this");

        mockMvc.perform(post("/auth/login").header("Accept-Language", "en")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(login)))
                .andExpect(status().isGone())
                .andExpect(header().string("Link", EXPECTED_LINK_HEADER))
                .andExpect(jsonPath("$.message")
                        .value("Legacy username/password login is disabled. Sign in via Single Sign-On."));
    }

    @Test
    void refresh_returns410Gone_whenOidcRequired() throws Exception {
        mockMvc.perform(post("/auth/token/refresh").header("Accept-Language", "en")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"anything\"}"))
                .andExpect(status().isGone())
                .andExpect(header().string("Link", EXPECTED_LINK_HEADER))
                .andExpect(jsonPath("$.message")
                        .value("Legacy token refresh is disabled. Sign in via Single Sign-On."));
    }
}
