package com.example.hms.controller;

import static com.example.hms.config.SecurityConstants.ROLE_PREFIX;
import com.example.hms.security.audit.WriteAudited;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.BootstrapSignupRequest;
import com.example.hms.payload.dto.SessionBootstrapResponseDTO;
import com.example.hms.payload.dto.EmailVerificationRequestDTO;
import com.example.hms.payload.dto.EmailVerificationResponseDTO;
import com.example.hms.payload.dto.JwtResponse;
import com.example.hms.payload.dto.LoginRequest;
import com.example.hms.payload.dto.MessageResponse;
import com.example.hms.payload.dto.PasswordResetConfirmDTO;
import com.example.hms.payload.dto.PasswordResetRequestDTO;
import com.example.hms.payload.dto.credential.UserCredentialHealthDTO;
import com.example.hms.payload.dto.credential.UserMfaEnrollmentDTO;
import com.example.hms.payload.dto.credential.UserMfaEnrollmentRequestDTO;
import com.example.hms.payload.dto.credential.UserRecoveryContactDTO;
import com.example.hms.payload.dto.credential.UserRecoveryContactRequestDTO;
import com.example.hms.payload.dto.credential.VerifyRecoveryContactRequest;
import com.example.hms.controller.support.AuthControllerProperties;
import com.example.hms.controller.support.AuthNotificationFacade;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.JwtTokenProvider;
import com.example.hms.security.LoginAttemptService;
import com.example.hms.utility.MessageUtil;
import com.example.hms.service.PasswordHistoryService;
import com.example.hms.security.provider.ProviderMfaGate;
import com.example.hms.service.MfaService;
import com.example.hms.security.WsTicketService;
import com.example.hms.security.RefreshTokenCookieService;
import com.example.hms.security.TokenBlacklistService;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.AuthBootstrapService;
import com.example.hms.service.UserCredentialLifecycleService;
import com.example.hms.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/auth")
@Slf4j
public class AuthController {

    private static final String EMAIL_VERIFICATION_FAILED = "auth.api.emailVerificationFailed";
    private static final String FIELD_NEW_PASSWORD = "newPassword";
    private static final String BEARER_PREFIX = "Bearer ";
    // QA D911 (re-test 3): the profile shows these as they are; bundle keys.
    private static final String NOT_AUTHENTICATED = "auth.session.notAuthenticated";
    private static final String USER_NOT_FOUND = "auth.session.userNotFound";

    /**
     * Shown when authentication succeeded but the account is not enabled.
     * Names both activation routes (the patient's emailed link, the staff
     * member's role-confirmation code) and the fallback, without disclosing
     * which one this account is on — see the DisabledException arm of
     * {@link #login} for why that matters.
     */

    private final UserRepository userRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final AuthBootstrapService authBootstrapService;

    private final AuthenticationManager authenticationManager;
    private final JwtTokenProvider jwtTokenProvider;
    private final AuthNotificationFacade authNotification;

    private final UserService userService;
    private final UserCredentialLifecycleService userCredentialLifecycleService;
    private final TokenBlacklistService tokenBlacklistService;
    /** Force-logout-all: a refresh token issued before it mints nothing (the filter's own rule). */
    private final com.example.hms.security.GlobalSessionRevocationService globalSessionRevocationService;
    private final com.example.hms.security.IdleSessionGate idleSessionGate;
    private final com.example.hms.security.ImpersonationSessionTracker impersonationSessionTracker;
    private final LoginAttemptService loginAttemptService;
    private final AuditEventLogService auditEventLogService;
    private final PasswordHistoryService passwordHistoryService;
    private final MfaService mfaService;
    private final WsTicketService wsTicketService;
    private final RefreshTokenCookieService refreshTokenCookieService;
    /**
     * Bundles the four {@code @Value}-injected configuration scalars
     * the controller previously took as separate constructor params:
     * frontend base URL, MFA-required roles, OIDC-required flag, and
     * OIDC issuer URI. Aggregation drops the constructor parameter
     * count from 21 to 18. Sonar S107 ("constructor has too many
     * parameters") still fires at 18 — the residual is documented as
     * "won't fix" in docs/SonarQubeInstructions.md §Pattern 7
     * because full helper-class extraction is a feature-scope refactor
     * (changes the auth-surface architecture) rather than a
     * Sonar-cleanup chore.
     *
     * <p>Field-level docstrings for the original scalars (KC-5 cutover
     * gate, RFC-8414 Link header behaviour) moved to the accessor
     * comments on {@link AuthControllerProperties}.</p>
     */
    private final AuthControllerProperties authProps;

    /**
     * QA D418: the anonymous re-send of an activation code may reach a given
     * assignment at most once per cooldown, so the endpoint cannot be used to
     * flood a number with SMS (or run up their cost). Enforced on the
     * assignment row ({@code claimActivationResend}), so it holds across
     * instances; the per-IP limit of {@code RateLimitFilter} also applies.
     */
    static final java.time.Duration RESEND_COOLDOWN = java.time.Duration.ofMinutes(5);
    /**
     * The provider MFA gate (provider plan AC-13). Through an
     * {@link ObjectProvider}: a {@code @WebMvcTest} slice has no such bean,
     * and its absence leaves login, refresh and the bootstrap as they were.
     */
    private final ObjectProvider<ProviderMfaGate> providerMfaGate;

    /**
     * Ends a super admin's tracked impersonation when the portal reloads or the
     * admin signs in again ({@link #endTrackedImpersonation}). Through an
     * {@link ObjectProvider} for the same reason as {@link #providerMfaGate}.
     */
    private final ObjectProvider<com.example.hms.service.SupportImpersonationService> supportImpersonation;

    /**
     * Sent by the portal on the refresh that restores a reloaded tab's session
     * (the access token lives in the tab's memory only).
     */
    static final String SESSION_RESTORE_HEADER = "X-Session-Restore";

    /**
     * That header's value on the refresh the portal sends after it dropped a
     * support session it could no longer use (its token refused or expired).
     */
    static final String SESSION_RESTORE_SUPPORT_SESSION_DROPPED = "support-session";

    /** The account's staff records (one per hospital); the sign-in answer names the session's. */
    private com.example.hms.repository.StaffRepository staffRepository;

    @org.springframework.beans.factory.annotation.Autowired
    void setStaffRepository(com.example.hms.repository.StaffRepository staffRepository) {
        this.staffRepository = staffRepository;
    }

    public AuthController(UserRepository userRepository,
            UserRoleHospitalAssignmentRepository assignmentRepository,
            AuthBootstrapService authBootstrapService,
            UserService userService,
            AuthenticationManager authenticationManager,
            JwtTokenProvider jwtTokenProvider,
            AuthNotificationFacade authNotification,
            UserCredentialLifecycleService userCredentialLifecycleService,
            TokenBlacklistService tokenBlacklistService,
            com.example.hms.security.GlobalSessionRevocationService globalSessionRevocationService,
            com.example.hms.security.IdleSessionGate idleSessionGate,
            com.example.hms.security.ImpersonationSessionTracker impersonationSessionTracker,
            LoginAttemptService loginAttemptService,
            AuditEventLogService auditEventLogService,
            PasswordHistoryService passwordHistoryService,
            MfaService mfaService,
            WsTicketService wsTicketService,
            RefreshTokenCookieService refreshTokenCookieService,
            AuthControllerProperties authProps,
            ObjectProvider<ProviderMfaGate> providerMfaGate,
            ObjectProvider<com.example.hms.service.SupportImpersonationService> supportImpersonation) {
        this.userRepository = userRepository;
        this.assignmentRepository = assignmentRepository;
        this.authBootstrapService = authBootstrapService;
        this.userService = userService;
        this.authenticationManager = authenticationManager;
        this.jwtTokenProvider = jwtTokenProvider;
        this.authNotification = authNotification;
        this.userCredentialLifecycleService = userCredentialLifecycleService;
        this.tokenBlacklistService = tokenBlacklistService;
        this.globalSessionRevocationService = globalSessionRevocationService;
        this.idleSessionGate = idleSessionGate;
        this.impersonationSessionTracker = impersonationSessionTracker;
        this.loginAttemptService = loginAttemptService;
        this.auditEventLogService = auditEventLogService;
        this.passwordHistoryService = passwordHistoryService;
        this.mfaService = mfaService;
        this.wsTicketService = wsTicketService;
        this.refreshTokenCookieService = refreshTokenCookieService;
        this.authProps = authProps;
        this.providerMfaGate = providerMfaGate;
        this.supportImpersonation = supportImpersonation;

        // KC-5 cutover signal: surface the gate state in the startup log so the
        // ops on-call running the cutover runbook can confirm the flip took
        // effect without grepping request-time WARN lines. Paths are reported
        // with the /api context-path (server.servlet.context-path=/api), which
        // is what hits the load balancer — the message must match the URL ops
        // are actually curling in their smoke checks.
        if (authProps.oidcRequired()) {
            log.info("[OIDC] app.auth.oidc.required=true — legacy POST /api/auth/login + POST /api/auth/token/refresh will return 410 Gone");
        } else {
            log.info("[OIDC] app.auth.oidc.required=false — legacy POST /api/auth/login + POST /api/auth/token/refresh accept username/password");
        }
    }

    /**
     * Deprecated: Public patient self-registration removed (web app is staff-only).
     * Always returns 410 Gone. Mobile apps should implement controlled onboarding.
     */
    @PostMapping("/register")
    public ResponseEntity<Object> registerUser() {
        return ResponseEntity.status(HttpStatus.GONE)
                .body(new MessageResponse(MessageUtil.resolve("auth.api.registrationClosed")));
    }

    @GetMapping("/bootstrap-status")
    public ResponseEntity<Object> bootstrapStatus() {
        long count = userRepository.count();
        if (count > 0) {
            log.info("[BOOTSTRAP] Status check while disallowed (userCount={})", count);
        }
        return ResponseEntity.ok(java.util.Map.of(
                "allowed", count == 0,
                "userCount", count));
    }

    @PostMapping("/bootstrap-signup")
    public ResponseEntity<Object> bootstrapSignup(@Valid @RequestBody BootstrapSignupRequest request) {
        long count = userRepository.count();
        if (count > 0) {
            log.info("[BOOTSTRAP] Signup attempted but users already exist (count={})", count);
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(new MessageResponse(MessageUtil.resolve("auth.r7.bootstrapNotAllowed")));
        }
        var result = userService.bootstrapFirstUser(request);
        if (!result.isSuccess()) {
            log.info("[BOOTSTRAP] Signup failed: {}", result.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(result);
        }
        log.info("[BOOTSTRAP] Super Admin created.");
        return ResponseEntity.status(HttpStatus.CREATED).body(result);
    }

    @PostMapping("/login")
    public ResponseEntity<Object> authenticateUser(
            @Parameter(description = "Login request payload", required = true) @Valid @RequestBody LoginRequest loginRequest,
            HttpServletResponse httpResponse) {
        // KC-5 prep: short-circuit the legacy issuer when the soak flag is on.
        // Callers must migrate to the Keycloak Auth Code + PKCE flow.
        if (authProps.oidcRequired()) {
            log.warn("🔐 [LOGIN] Rejected — legacy issuer disabled (app.auth.oidc.required=true).");
            return legacyIssuerGone(
                    MessageUtil.resolve("auth.api.legacyLoginDisabled"));
        }
        long start = System.nanoTime();
        log.debug("🔐 [LOGIN] Attempting login.");

        // ── Lockout check (T-12) ──
        // One lookup, the same for a known and an unknown name: see
        // LoginAttemptService on why the 423 must not tell them apart.
        long remainMs = loginAttemptService.remainingLockMs(loginRequest.getUsername());
        if (remainMs > 0) {
            long remainMin = Math.max(1, (remainMs + 59_999) / 60_000);
            log.warn("🔐 [LOGIN] Sign-in refused: account is locked.");
            // The name asked for is kept (an unknown name is locked out too);
            // a known account's id files the row at its hospital as well.
            UUID lockedAccountId = accountIdOf(loginRequest.getUsername());
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.ACCOUNT_LOCKED)
                    .eventDescription("Login rejected — account locked")
                    .userName(null)
                    .userId(lockedAccountId)
                    .resourceId(lockedAccountId == null ? null : lockedAccountId.toString())
                    .entityType("USER")
                    .ipAddress(com.example.hms.security.ClientAddress.current())
                    .details(com.example.hms.security.ClientDevice.currentDetails())
                    .status(AuditStatus.FAILURE)
                    .build());
            return ResponseEntity.status(423)
                    .body(new MessageResponse(MessageUtil.resolve("auth.login.locked", remainMin)));
        }

        try {
            log.debug("🔐 [LOGIN] Authenticating via AuthenticationManager...");
            Authentication authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(
                            loginRequest.getUsername(), loginRequest.getPassword()));
            log.debug("🔐 [LOGIN] AuthenticationManager succeeded; building tokens...");
            SecurityContextHolder.getContext().setAuthentication(authentication);

            // Collect ALL roles the user holds across assignments.
            //
            // An authority is not necessarily a role. Spring Security 7's
            // DaoAuthenticationProvider adds a FactorGrantedAuthority —
            // FACTOR_PASSWORD — to record WHICH authentication factor was
            // satisfied, for its multi-factor support. It arrived with the
            // Spring Boot 4.1 upgrade and it is not something a user can hold,
            // select, or be authorised by.
            //
            // Unfiltered it broke three things at once: every single-role user
            // suddenly had two authorities and so was forced through the
            // role picker; the picker offered "FACTOR PASSWORD" as a card; and
            // selecting it passed the holds-this-role check below and minted a
            // token whose only role no guard admits.
            //
            // QA D1973 / D2050: the picker offers the roles the account holds on
            // its own (the principal's authorities, before the login's
            // RoleExpansion widening), never one only super-admin inheritance
            // added: the session bootstrap does not list those, so the portal
            // signed the user out with no word after such a pick.
            var heldAuthorities = authentication.getPrincipal()
                    instanceof org.springframework.security.core.userdetails.UserDetails details
                    ? details.getAuthorities()
                    : authentication.getAuthorities();
            var allRoles = com.example.hms.security.RoleExpansion.selectableAtLogin(heldAuthorities.stream()
                    .map(GrantedAuthority::getAuthority)
                    .filter(authority -> authority != null && authority.startsWith(ROLE_PREFIX))
                    .distinct()
                    .toList());

            // ── Multi-role selection gate ──
            // If the user holds more than one role and has NOT yet chosen, ask them to pick.
            if (allRoles.size() > 1 && (loginRequest.getSelectedRole() == null || loginRequest.getSelectedRole().isBlank())) {
                long elapsedMs = (System.nanoTime() - start) / 1_000_000;
                log.debug("🔐 [LOGIN] Multi-role selection required roles={} in {}ms", allRoles, elapsedMs);

                // QA D536: the picker answer carries the account's real
                // credential flags; it used to default them to false, so a
                // multi-role user with a temporary password was not told.
                var pickerUser = userRepository.findByUsernameIgnoreCase(authentication.getName()).orElse(null);
                var body = JwtResponse.builder()
                        .roleSelectionRequired(true)
                        .availableRoles(allRoles)
                        .username(authentication.getName())
                        .forcePasswordChange(pickerUser != null && pickerUser.isForcePasswordChange())
                        .forceUsernameChange(pickerUser != null && pickerUser.isForceUsernameChange())
                        .build();
                return ResponseEntity.ok(body);
            }

            // Determine the effective role list for token generation
            List<String> effectiveRoles;
            if (loginRequest.getSelectedRole() != null && !loginRequest.getSelectedRole().isBlank()) {
                String typed = loginRequest.getSelectedRole().trim();
                // Validate the user actually holds this role, and use the held
                // spelling: the MFA required-roles check and the token compare
                // exact strings, so "Role_Doctor" must not skip the challenge.
                String selected = allRoles.stream().filter(r -> r.equalsIgnoreCase(typed)).findFirst().orElse(null);
                if (selected == null) {
                    log.warn("🔐 [LOGIN] Sign-in refused: the selected role '{}' is not one the account holds ({}).",
                            typed, allRoles);
                    return ResponseEntity.status(HttpStatus.FORBIDDEN)
                            .body(new MessageResponse(MessageUtil.resolve("auth.login.roleNotHeld", typed)));
                }
                effectiveRoles = List.of(selected);
            } else {
                // Single-role user — proceed as before
                effectiveRoles = allRoles;
            }

            // Generate tokens scoped to the effective roles
            var user = userRepository.findByUsername(authentication.getName())
                    .orElseThrow(() -> new RuntimeException("Authenticated user not found"));

            // The session's role set, fixed here: every later token of the
            // session (the MFA step, each refresh) carries these or fewer.
            // An account with no active role opens no session.
            var granted = com.example.hms.security.SessionRoles.atSignIn(effectiveRoles);
            if (granted.isEmpty()) {
                log.warn("🔐 [LOGIN] Sign-in refused: the account holds no active role.");
                auditLoginFailure(loginRequest.getUsername(), NO_ACTIVE_ROLE_AUDIT);
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(new MessageResponse(MessageUtil.resolve(NO_ACTIVE_ROLE_KEY)));
            }
            var descriptor = granted.descriptor(user.getId(), user.getUsername());

            // ── MFA challenge gate (T-28) ──
            // A provider user (a live assignment at a pharmacy or laboratory)
            // is challenged whatever the role list says (AC-13): the token the
            // challenge mints is the only one the provider MFA gate accepts.
            // QA D2182: an account with an active authenticator is challenged
            // whatever its roles. app.mfa.required-roles says who MUST enrol;
            // having enrolled always means the code is asked at sign-in.
            if (mfaService != null && isChallengedAtSignIn(user)) {
                boolean mfaEnabled = mfaService.isMfaEnabled(user.getId());
                // The roles this sign-in would mint (the one picked, or the
                // single one held) ride the challenge to the session it opens,
                // so the code changes nothing about which roles it carries.
                String mfaToken = jwtTokenProvider.generateMfaToken(user.getUsername(), effectiveRoles);

                auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                        .eventType(AuditEventType.MFA_CHALLENGE)
                        .eventDescription("MFA challenge issued")
                        .userName(user.getUsername())
                        .userId(user.getId())
                        .status(AuditStatus.PENDING)
                        .build());

                long elapsedMs = (System.nanoTime() - start) / 1_000_000;
                log.debug("🔐 [LOGIN] MFA required, enrolled={} in {}ms", mfaEnabled, elapsedMs);

                var body = JwtResponse.builder()
                        .mfaRequired(true)
                        .mfaEnrolled(mfaEnabled)
                        .mfaToken(mfaToken)
                        .username(user.getUsername())
                        .build();
                return ResponseEntity.ok(body);
            }

            // QA D2184: one session id for the pair and every pair its refresh
            // chain rotates to, so logout can revoke the whole family.
            String sessionId = JwtTokenProvider.newSessionId();
            String accessToken = jwtTokenProvider.generateAccessToken(descriptor, null, sessionId);
            String refreshToken = jwtTokenProvider.generateRefreshToken(descriptor, null, sessionId);
            log.debug("🔐 [LOGIN] Tokens generated (effectiveRoles={}); fetching profiles...", effectiveRoles);

            // A super admin signing in again leaves any impersonation of the
            // previous session behind: end it (audited) so the new session works.
            // First: a support session that cannot be ended answers 503 before
            // this sign-in is recorded as a success.
            endTrackedImpersonation(user.getId(), "the super admin signed in again");
            userCredentialLifecycleService.recordSuccessfulLogin(user.getId());
            loginAttemptService.resetAttempts(user.getId());
            loginAttemptService.resetIdentifier(loginRequest.getUsername());
            auditEventLogService.logEvent(com.example.hms.security.audit.SignInAuditRows.signedIn(user, false));

            // ── Hospital assignment context (source of truth: UserRoleHospitalAssignment) ──
            var accountAssignments = accountAssignments(user.getId());
            var hospitalContext = resolveHospitalContext(accountAssignments, effectiveRoles);

            // Pull details from related profiles. The staff record is the session's only
            // (SessionStaffRecord): a patient session, or a session at another hospital than the
            // record's, is not described by it.
            var patient = user.getPatientProfile();
            var staff = com.example.hms.security.SessionStaffRecord.of(
                    staffRepository.findByUserId(user.getId()),
                    com.example.hms.security.SessionStaffRecord.workRowsOf(accountAssignments,
                            com.example.hms.security.ActingHospitalRoles.sessionRoles(effectiveRoles)),
                    hospitalContext.primaryHospitalId()).orElse(null);

            String profileType;
            if (staff != null) {
                profileType = "STAFF";
            } else if (patient != null) {
                profileType = "PATIENT";
            } else {
                profileType = null;
            }

            String preferredRole = jwtTokenProvider.resolvePreferredRole(effectiveRoles);

            var body = JwtResponse.builder()
                    .tokenType("Bearer")
                    .accessToken(accessToken)
                    .refreshToken(refreshToken)
                    .sessionEndsAt(sessionEndsAt(refreshToken, granted.roles()))
                    .id(user.getId())
                    .username(user.getUsername())
                    .email(user.getEmail())
                    .firstName(user.getFirstName())
                    .lastName(user.getLastName())
                    .phoneNumber(user.getPhoneNumber())
                    .dateOfBirth(patient != null ? patient.getDateOfBirth() : null)
                    .gender(patient != null ? patient.getGender() : null)
                    .roles(effectiveRoles)
                    .profileType(profileType)
                    .licenseNumber(staff != null ? staff.getLicenseNumber() : null)
                    .patientId(patient != null ? patient.getId() : null)
                    .staffId(staff != null ? staff.getId() : null)
                    .roleName(preferredRole)
                    .active(user.isActive())
                    .profilePictureUrl(user.getProfileImageUrl())
                    .forcePasswordChange(user.isForcePasswordChange())
                    .forceUsernameChange(user.isForceUsernameChange())
                    .primaryHospitalId(hospitalContext.primaryHospitalId())
                    .primaryHospitalName(hospitalContext.primaryHospitalName())
                    .hospitalIds(hospitalContext.hospitalIds())
                    .build();

            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            log.debug("🔐 [LOGIN] Success effectiveRoles={} in {}ms", effectiveRoles, elapsedMs);
            // S-01: deliver refresh token via HttpOnly cookie (in addition to JSON body during rollout)
            writeRefreshCookie(httpResponse, refreshToken);
            // ── Idle session timeout — seed the idle window on token issue ──
            // Without this, the very first authenticated request after login
            // hits the idle gate with no tracker entry and is treated as
            // "idle past the window" (both InMemoryIdleSessionTracker.isIdle
            // and RedisIdleSessionTracker.isIdle return true on a missing
            // key). Touching here means the session becomes idle only after
            // the configured window of true inactivity, not immediately on
            // first use.
            idleSessionGate.touchIfHuman(user.getId(),
                AuthorityUtils.createAuthorityList(effectiveRoles.toArray(new String[0])));
            return ResponseEntity.ok(body);

        } catch (BadCredentialsException ex) {
            loginAttemptService.recordFailure(loginRequest.getUsername());
            auditLoginFailure(loginRequest.getUsername(), "Login failed: bad credentials");
            log.warn("🔐 [LOGIN] Sign-in refused: bad credentials.");
            // D64: the refusal is shown on the sign-in screen, so it speaks the
            // caller's language rather than always English.
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve("auth.login.badCredentials")));
        } catch (DisabledException ex) {
            // "Please verify your email" named a flow most accounts do not
            // have — staff activate by confirming a role assignment with an
            // emailed code — and that dead end is what gets reported as "I
            // never received an activation email". The wording below covers
            // both routes without asserting either, and is identical for every
            // inactive account. QA D168: the provider now checks the account
            // status only AFTER the password matched
            // (SecurityConfig#checkPasswordBeforeAccountStatus), so a wrong
            // password gets the bad-credentials answer above and this arm is
            // reached only by someone who knows the password. It IS counted toward the lockout, so the probe is
            // throttled like any other failed login. That is only safe because
            // every activation path clears the counter —
            // UserRoleHospitalAssignmentServiceImpl#activateVerifiedAssignment
            // (behind verifyAssignmentByCode, which the holder drives, and
            // confirmAssignment, which their registrar drives),
            // UserServiceImpl#verifyEmail (behind #verifyEmail below), and
            // UserServiceImpl#updateUser / #restoreUser when an administrator
            // switches an account back on. The welcome mail hands out temp
            // credentials, so trying them before confirming the code is the
            // expected mistake, and without those resets the holder would be
            // locked out at the exact moment activation succeeds.
            loginAttemptService.recordFailure(loginRequest.getUsername());
            auditLoginFailure(loginRequest.getUsername(), "Login failed: account not active");
            log.warn("🔐 [LOGIN] Sign-in refused: account not active.");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve("auth.login.inactive")));
        } catch (org.springframework.security.authentication.CredentialsExpiredException ex) {
            // A temporary password past its lifetime (TemporaryPasswords). The
            // provider checks this only after the password matched, so only
            // its holder gets this answer; it is not a guess and is not counted.
            // The way back is a reset link, by e-mail or SMS, or the registrar.
            auditLoginFailure(loginRequest.getUsername(), "Login refused: temporary password expired");
            log.warn("🔐 [LOGIN] Sign-in refused: temporary password expired.");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(java.util.Map.of(
                            "code", TEMPORARY_PASSWORD_EXPIRED_CODE,
                            "message", MessageUtil.resolve("auth.login.temporaryPasswordExpired")));
        } catch (com.example.hms.exception.SupportSessionNotEndedException notEnded) {
            // The earlier support session could not be ended: 503, worth trying again.
            throw notEnded;
        } catch (RuntimeException ex) {
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            log.error("🔐 [LOGIN] Unexpected failure after {}ms : {} - {}",
                    elapsedMs, ex.getClass().getSimpleName(), "authentication unavailable");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve("auth.login.failed")));
        } finally {
            resetSecurityContextToAnonymous();
        }
    }

    /**
     * A refused sign-in, in the audit trail (D20). The account id when the
     * typed name resolves to exactly one account, never the typed name itself
     * (it may be a password typed into the wrong field) and never the password.
     * An unknown name is recorded with no id at all.
     */
    /** A sign-in (or MFA step) whose role set is empty: no session without an active role. */
    public static final String NO_ACTIVE_ROLE_KEY = "auth.login.noActiveRole";
    /** The sign-in refusal's code for a temporary password past its lifetime. */
    public static final String TEMPORARY_PASSWORD_EXPIRED_CODE = "temporary_password_expired";
    private static final String NO_ACTIVE_ROLE_AUDIT = "Login refused: no active role";

    /** The one account a typed sign-in name names, or {@code null} (unknown, ambiguous or blank). */
    private UUID accountIdOf(String typedName) {
        return loginAttemptService.accountIdFor(typedName);
    }

    private void auditLoginFailure(String typedName, String description) {
        UUID accountId = accountIdOf(typedName);
        // With the address it came from and the device. The audit service
        // files a staff account's row at its hospital too.
        auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.LOGIN_FAILURE)
                .eventDescription(description)
                .userId(accountId)
                .resourceId(accountId == null ? null : accountId.toString())
                .entityType("USER")
                .ipAddress(com.example.hms.security.ClientAddress.current())
                .details(com.example.hms.security.ClientDevice.currentDetails())
                .status(AuditStatus.FAILURE)
                .build());
    }

    @Operation(summary = "Verify email address", description = "Endpoint to verify email using a token sent after registration. "
            +
            "Activates user account if token is valid.")
    @ApiResponse(responseCode = "200", description = "Email verified successfully", content = @Content(schema = @Schema(implementation = EmailVerificationResponseDTO.class)))
    @ApiResponse(responseCode = "400", description = "Invalid or expired token", content = @Content(schema = @Schema(implementation = EmailVerificationResponseDTO.class)))

    @PostMapping("/verify-email")
    public ResponseEntity<Object> verifyEmail(@Valid @RequestBody EmailVerificationRequestDTO dto) {
        // QA D921: the account and its patient assignments are switched on in
        // ONE transaction inside the service (the Patient row is not touched). This controller
        // runs with no session (open-in-view is off): the account save used to
        // commit on its own, then the assignment loop's lazy getRole() threw,
        // so the link answered 500 with the account half activated.
        // The mailed link carries the token alone; the installed apps still send the address typed beside it.
        boolean verified = dto.getEmail() == null || dto.getEmail().isBlank()
            ? userService.verifyEmailByToken(dto.getToken())
            : userService.verifyEmail(dto.getEmail(), dto.getToken());
        if (!verified) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(new EmailVerificationResponseDTO(MessageUtil.resolve(EMAIL_VERIFICATION_FAILED), false));
        }
        return ResponseEntity.ok(new EmailVerificationResponseDTO(MessageUtil.resolve("auth.api.emailVerified"), true));
    }

    /**
     * The GET twin of {@code POST /auth/verify-email}, kept for one release for the installed
     * patient mobile apps only: it puts the e-mail address and the token in the URL. The portal
     * posts the body instead; remove this once the apps do too.
     *
     * @deprecated use {@code POST /auth/verify-email} with a JSON body.
     */
    @Deprecated(since = "2026-11", forRemoval = true)
    @Operation(summary = "Verify email via link (deprecated: use POST)", deprecated = true,
               description = "GET version kept for installed mobile apps; the address and token travel in the URL. "
                   + "Use POST /auth/verify-email. Activates user and patient role assignments.")
    @GetMapping("/verify-email")
    public ResponseEntity<Object> verifyEmailViaLink(
            @RequestParam("email") @Email(message = "{validation.email.invalid}") @NotBlank String email,
            @RequestParam("token") @NotBlank String token) {
        var dto = new EmailVerificationRequestDTO();
        dto.setEmail(email);
        dto.setToken(token);
        return verifyEmail(dto);
    }

    @Operation(summary = "Resend verification email",
               description = "Generates a new activation token and resends the verification email.")
    @PostMapping("/resend-verification")
    public ResponseEntity<Object> resendVerificationEmail(
            @RequestParam(value = "email", required = false) @Email(message = "{validation.email.invalid}") String emailParam,
            @RequestParam(value = "phone", required = false) String phoneParam,
            @RequestBody(required = false) java.util.Map<String, String> body) {
        // QA D542: the portal now sends the contact in the body - a phone
        // number or address in the query string lands in access logs and the
        // browser history. The query parameters stay for older clients.
        String email = firstNonBlank(body == null ? null : body.get("email"), emailParam);
        String phone = firstNonBlank(body == null ? null : body.get("phone"), phoneParam);
        if (email == null || email.isBlank()) {
            if (phone == null || phone.isBlank()) {
                // QA round 29 sweep: named, so the form marks the contact field.
                throw new com.example.hms.exception.FieldBusinessException("email", "auth.r7.contactRequired");
            }
            return resendActivationByPhone(phone.trim());
        }
        // QA D1017: one answer whatever the address: unknown, active or
        // waiting. An active account used to answer "already verified", which
        // told an anonymous caller which addresses hold a live account.
        MessageResponse neutral = new MessageResponse(MessageUtil.resolve("auth.resend.emailNeutral"));
        var userOpt = userRepository.findByEmail(email);
        if (userOpt.isEmpty() || userOpt.get().isActive()) {
            return ResponseEntity.ok(neutral);
        }
        var user = userOpt.get();

        // Generate new token
        var issued = com.example.hms.utility.ActivationTokens.issue();
        user.setActivationToken(issued.stored());
        user.setActivationTokenExpiresAt(LocalDateTime.now().plusDays(1));
        userRepository.save(user);

        String activationLink = com.example.hms.utility.ActivationLinks.activation(
                authProps.frontendBaseUrl(), issued.raw());
        try {
            authNotification.email().sendActivationEmail(user.getEmail(), activationLink);
            log.info("📧 Resent verification email to '{}'", com.example.hms.utility.ActivationDeliveryTracker.maskEmail(user.getEmail()));
        } catch (Exception e) {
            log.warn("⚠️ Failed to resend verification email to '{}': {}",
                    com.example.hms.utility.ActivationDeliveryTracker.maskEmail(user.getEmail()), e.getClass().getSimpleName());
        }
        resendPendingAssignmentCodes(user);

        return ResponseEntity.ok(neutral);
    }

    private static String firstNonBlank(String preferred, String fallback) {
        return preferred != null && !preferred.isBlank() ? preferred.trim() : fallback;
    }

    /**
     * QA D311/D418: a phone-only account (a patient registered at the desk
     * without an e-mail) had no way to ask for a new activation. Re-sends the
     * code of every assignment still waiting for confirmation — by SMS, and by
     * e-mail as well when the account has one. Same neutral answer whether or
     * not the number is known, so the endpoint does not reveal accounts.
     */
    private ResponseEntity<Object> resendActivationByPhone(String phone) {
        MessageResponse neutral = new MessageResponse(MessageUtil.resolve("auth.resend.phoneNeutral"));
        // Same lookup as the reset-by-phone flow: the number as typed at the
        // desk ("70 00 00 00") is stored in E.164.
        String e164 = com.example.hms.utility.PhoneNumbers.toE164(
                phone, com.example.hms.utility.PhoneNumbers.DEFAULT_CALLING_CODE);
        java.util.Optional<com.example.hms.model.User> found = e164 == null
                ? java.util.Optional.empty() : userRepository.findByPhoneNumber(e164);
        found.or(() -> userRepository.findByPhoneNumber(phone))
                .filter(user -> !user.isActive())
                .ifPresent(this::resendPendingAssignmentCodes);
        return ResponseEntity.ok(neutral);
    }

    /**
     * Re-sends the code of every assignment of {@code user} still waiting for
     * confirmation, through the assignment notifier (e-mail when the account
     * has an address, SMS when it has a number). Staff stay inactive until
     * that code is typed, so the plain verification link alone did not
     * activate a staff account (QA D311/D418).
     */
    private void resendPendingAssignmentCodes(com.example.hms.model.User user) {
        var assignments = authNotification.assignments();
        if (assignments == null) {
            return;
        }
        for (var assignment : assignmentRepository.findByUserId(user.getId())) {
            boolean pending = !Boolean.TRUE.equals(assignment.getActive())
                    && assignment.getConfirmationCode() != null
                    && !assignment.getConfirmationCode().isBlank();
            if (!pending) {
                continue;
            }
            try {
                assignments.resendPendingActivationCode(assignment.getId(), RESEND_COOLDOWN);
            } catch (RuntimeException e) {
                log.warn("Activation re-send failed for assignment {}: {}",
                        assignment.getId(), e.getClass().getSimpleName());
            }
        }
    }

    @WriteAudited(skip = true, reason = "emits LOGOUT / TOKEN_REFRESH itself, or is a check that mutates nothing")
    @PostMapping("/logout")
    @Operation(summary = "Logout current user",
        description = "Public. Revokes the bearer access token when one is sent, and every valid refresh "
            + "token presented — the HttpOnly cookie (web) and the optional body field "
            + "{\"refreshToken\": \"...\"} (mobile) — then clears the refresh cookie. With a bearer, "
            + "a refresh token of another user is left alone. 200, or 503 when a support session "
            + "could not be ended (worth trying again).")
    @ApiResponse(responseCode = "200", description = "Logout successful", content = @Content(schema = @Schema(implementation = MessageResponse.class)))
    @ApiResponse(responseCode = "503", description = "A support session could not be ended; try again")
    public ResponseEntity<Object> logout(
            @RequestBody(required = false) java.util.Map<String, String> body,
            HttpServletRequest request,
            HttpServletResponse response) {
        String bodyRefresh = body != null ? body.get("refreshToken") : null;
        try {
            SignedOut signedOut = revokePresentedSession(request, response, bodyRefresh, "logout");
            // The session that could be closed was: its sign-out is recorded either way.
            completeSignOut(signedOut);
            if (signedOut.supportSessionNotEnded() != null) {
                throw signedOut.supportSessionNotEnded();
            }
        } finally {
            // Set by revokePresentedSession for a support-session token (this
            // request skips the filter that sets and clears it otherwise).
            com.example.hms.security.context.ImpersonationContextHolder.clear();
        }
        SecurityContextHolder.clearContext();
        return ResponseEntity.ok(new MessageResponse(MessageUtil.resolve("auth.api.loggedOut")));
    }

    /**
     * Ends the session the request presents: blacklists the bearer access
     * token and every valid refresh token presented (the HttpOnly cookie and,
     * for the apps, the body field), audits each revocation, and clears the
     * refresh cookie. Shared by {@code POST /auth/logout} and the lock-screen
     * lockout (D2001), so both close a session the same way.
     *
     * <p>A support session is the super admin's, not the target account's:
     * when the bearer is a support-session token, the session that ends is the
     * impersonator's (read from the verified token, never from a request
     * value). The support session ends at once with its IMPERSONATION_ENDED
     * row, the super admin's refresh token is revoked, every row carries the
     * impersonator, and nothing of the target account is touched. A support
     * session that was started from the session ending here (or is still
     * starting) is ended too.
     *
     * @param occasion what ended it, for the audit row ("logout", "lock-screen lockout")
     * @return the username whose session ended (the bearer's, or in a support session the
     *     impersonator's; else the refresh token's), or {@code null}; and, when a support
     *     session could not be ended, why: the caller answers with it
     */
    private SignedOut revokePresentedSession(HttpServletRequest request, HttpServletResponse response,
                                          String bodyRefresh, String occasion) {
        SignOutOwner owner = new SignOutOwner();
        List<String> endedSessionIds = new java.util.ArrayList<>();
        String bearerToken = request.getHeader("Authorization");
        if (bearerToken != null && bearerToken.startsWith(BEARER_PREFIX)) {
            try {
                revokePresentedAccessToken(bearerToken.substring(7), request, occasion, owner, endedSessionIds);
            } catch (com.example.hms.exception.SupportSessionNotEndedException notEnded) {
                owner.supportSessionNotEnded = notEnded;
            } catch (Exception ex) {
                log.debug("[LOGOUT] Could not extract jti from token: {}", ex.getMessage());
            }
        }
        if (owner.supportSession && !owner.supportTokenRevoked && owner.supportSessionNotEnded == null) {
            // Whatever stopped it (the store could not be read or written):
            // a support session whose token is not known revoked has not ended.
            owner.supportSessionNotEnded = new com.example.hms.exception.SupportSessionNotEndedException(null);
        }
        String username = owner.username;
        boolean supportSessionSignOut = owner.supportSession;
        // Revoke the refresh token too. Without this a signed-out session
        // was only half closed: the access token was blacklisted, but the
        // refresh token — which the mobile apps hold themselves and send in
        // the body — could mint a fresh pair until it expired.
        // Both sources, not one or the other: the Android client's cookie jar
        // keeps the refresh cookie from login while it rotates the refresh
        // token it actually uses in the body, so the cookie can be stale.
        String cookieRefresh = refreshTokenCookieService.read(request);
        String ip = com.example.hms.security.ClientAddress.of(request);
        String cookieSubject = revokeRefreshTokenOnLogout(cookieRefresh, username, ip, occasion, endedSessionIds,
                owner);
        String bodySubject = null;
        if (bodyRefresh != null && !bodyRefresh.equals(cookieRefresh)) {
            bodySubject = revokeRefreshTokenOnLogout(bodyRefresh, username, ip, occasion, endedSessionIds, owner);
        }
        // S-01: clear the HttpOnly refresh-token cookie. Not when the support
        // session's refresh token could not be revoked: trying again needs it.
        if (!owner.refreshNotRevoked) {
            refreshTokenCookieService.clear(response);
        }
        // A support session started from a session that ended here ends with
        // it, also one whose start is still on its way: looked up AFTER the
        // revocations above, as the start checks them AFTER registering.
        endSupportSessionsStartedFrom(endedSessionIds, owner);
        return new SignedOut(signedOutName(username, supportSessionSignOut, cookieSubject, bodySubject),
                endedSessionIds, owner.supportSessionNotEnded);
    }

    /** Whose session a sign-out closed: the bearer's (or the impersonator's), else a refresh token's. */
    private static String signedOutName(String username, boolean supportSessionSignOut,
                                        String cookieSubject, String bodySubject) {
        if (username != null || supportSessionSignOut) {
            // In a support session the owner is the impersonator or nobody:
            // never the refresh token's subject by default, never the target.
            return username;
        }
        return cookieSubject != null ? cookieSubject : bodySubject;
    }

    /**
     * What a sign-out closed: whose session ({@code null} when nobody's), which sign-in sessions
     * it presented, and, when a support session could not be ended, why.
     */
    private record SignedOut(String username, List<String> sessionIds,
                             com.example.hms.exception.SupportSessionNotEndedException supportSessionNotEnded) {
    }

    /** Whose session a sign-out ends, as far as the presented access token has said so far. */
    private static final class SignOutOwner {
        private String username;
        private boolean supportSession;
        /** The presented support-session token is revoked: by this sign-out, or already. */
        private boolean supportTokenRevoked;
        /** The support session's refresh token could not be revoked: its cookie is kept for a retry. */
        private boolean refreshNotRevoked;
        /** Set when a token of a support session could not be revoked: the sign-out answers with it. */
        private com.example.hms.exception.SupportSessionNotEndedException supportSessionNotEnded;
    }

    /**
     * Revokes a token of a support session that is ending. A write that fails is tried once
     * more; when it fails again the session has not ended, and the sign-out says so. The token
     * is refused all the same: the revocation is held until the store takes it
     * ({@link TokenBlacklistService#holdRevocation}).
     */
    private void revokeSupportSessionToken(String jti, long expMs) {
        com.example.hms.security.SupportTokenRevocation.revokeOrHold(tokenBlacklistService, jti, expMs);
    }

    /**
     * Blacklists the presented access token and revokes its sign-in session, naming in {@code owner}
     * whose session that is. What it has named stays named if a later step fails.
     */
    private void revokePresentedAccessToken(String jwt, HttpServletRequest request, String occasion,
                                            SignOutOwner owner, List<String> endedSessionIds) {
        String jti = jwtTokenProvider.getJtiFromToken(jwt);
        long expMs = jwtTokenProvider.getExpiration(jwt).getTime();
        String subject = jwtTokenProvider.getUsernameFromJWT(jwt);
        // R116 RT1-L3: read before this sign-out revokes it. A token a first sign-out already killed is
        // revoked by nobody a second time: no further « Jeton révoqué » row (it named no user either).
        boolean alreadyRevoked = tokenKnownRevoked(jti);
        com.example.hms.security.context.ImpersonationContext supportSession = verifiedSupportSession(jwt, jti, expMs);
        if (supportSession == null) {
            owner.username = subject;
        } else {
            // A support-session token names the impersonator or nobody, never the target
            // account: settled before anything that can fail, so a failure below (the
            // blacklist store, the impersonator lookup) leaves no target identity behind
            // to purge devices, audit a sign-out or shield the super admin's refresh token.
            owner.username = null;
            owner.supportSession = true;
            signOutOfSupportSession(supportSession, subject, jti, expMs, owner);
        }
        // QA D2184: the whole sign-in session, not only this token: an
        // access token a refresh superseded is still alive otherwise.
        String sessionId = jwtTokenProvider.getSessionId(jwt);
        revokeSession(sessionId, owner.username, com.example.hms.security.ClientAddress.of(request), occasion);
        endedSessionIds.add(sessionId);
        if (jti != null && !alreadyRevoked) {
            if (!owner.supportTokenRevoked) {
                // A support-session token was revoked above already.
                tokenBlacklistService.blacklist(jti, expMs);
            }
            log.info("[LOGOUT] Blacklisted access token jti={} ({})", jti, occasion);

            auditTokenRevoked(AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.TOKEN_REVOKED)
                    .eventDescription("Access token revoked on " + occasion + " (jti=" + jti + ")")
                    .ipAddress(com.example.hms.security.ClientAddress.of(request))
                    .status(AuditStatus.SUCCESS)
                    .userName(owner.username)
                    .build());
        }
    }

    /**
     * The support session the token belongs to, from its verified claims; {@code null} for an
     * ordinary token. Incomplete support-session claims are no session of anybody: the token is
     * revoked and the refusal goes on, so nothing is ended in its subject's name.
     */
    private com.example.hms.security.context.ImpersonationContext verifiedSupportSession(String jwt, String jti,
                                                                                       long expMs) {
        try {
            return jwtTokenProvider.extractImpersonationContext(jwt).orElse(null);
        } catch (org.springframework.security.authentication.BadCredentialsException malformed) {
            if (jti != null) {
                tokenBlacklistService.blacklist(jti, expMs);
            }
            throw malformed;
        }
    }

    /** The bearer is a support-session token: the session that ends is the super admin's, or nobody's. */
    private void signOutOfSupportSession(com.example.hms.security.context.ImpersonationContext supportSession,
                                         String targetUsername, String jti, long expMs, SignOutOwner owner) {
        Objects.requireNonNull(supportSession, "supportSession");
        if (jti != null && knownRevoked(supportSession, jti, expMs) && !supportSessionUnfinished(supportSession, jti)) {
            // A support session that already ended (stopped, expired from the
            // registry, signed out): its token ends nothing a second time and
            // names nobody. A refresh token presented with it is still revoked.
            owner.username = null;
            owner.supportTokenRevoked = true;
            return;
        }
        // From here on every audit row of this request carries the
        // impersonator, as the filter would have arranged.
        com.example.hms.security.context.ImpersonationContextHolder.set(supportSession);
        if (jti != null) {
            // Before anything else: whatever follows fails, the token is dead.
            // And when it cannot be revoked, nothing is recorded as ended.
            revokeSupportSessionToken(jti, expMs);
        }
        owner.supportTokenRevoked = true;
        endPresentedSupportSession(supportSession, targetUsername, jti, owner);
        // The session that ends is the super admin's.
        owner.username = userRepository.findById(supportSession.impersonatorUserId())
                .map(com.example.hms.model.User::getUsername).orElse(null);
        owner.supportSession = true;
    }

    /**
     * Whether the store says this support-session token is revoked. A store that cannot be read
     * does not say whether the session has ended: the token is revoked (or its revocation held)
     * all the same. Once it is revoked, a session still registered here has not ended, so this
     * sign-out goes on and ends it; otherwise it answers that it is to be tried again.
     */
    private boolean knownRevoked(com.example.hms.security.context.ImpersonationContext supportSession,
                                 String jti, long expMs) {
        try {
            return tokenBlacklistService.isBlacklisted(jti);
        } catch (RuntimeException unreadable) {
            log.warn("[LOGOUT] Could not read the token store: {}", unreadable.getClass().getSimpleName());
            revokeSupportSessionToken(jti, expMs);
            if (supportSessionUnfinished(supportSession, jti)) {
                return false;
            }
            throw new com.example.hms.exception.SupportSessionNotEndedException(unreadable);
        }
    }

    /**
     * An earlier attempt refused this support session's token without ending the session: the
     * revocation is held until the store takes it, or the session is still registered. Signing out
     * again finishes it, with its end in the audit trail, rather than reporting a success.
     */
    private boolean supportSessionUnfinished(com.example.hms.security.context.ImpersonationContext supportSession,
                                             String jti) {
        return tokenBlacklistService.isRevocationHeld(jti)
                || impersonationSessionTracker.get(supportSession.impersonatorUserId())
                        .filter(info -> jti.equals(info.impersonationTokenJti())).isPresent();
    }

    /**
     * A sign-out presented a support-session token: the support session ends
     * now. Through the service when there is one (a {@code @WebMvcTest} slice
     * has none); the presented token itself is revoked by the caller, first.
     */
    private void endPresentedSupportSession(com.example.hms.security.context.ImpersonationContext supportSession,
                                            String targetUsername, String jti, SignOutOwner owner) {
        try {
            supportImpersonation.ifAvailable(service -> service.endSignedOut(supportSession, targetUsername, jti,
                    com.example.hms.service.SupportImpersonationService.REASON_SIGNED_OUT));
        } catch (com.example.hms.exception.SupportSessionNotEndedException notEnded) {
            // Not ended: the rest of the sign-out goes on, and it answers with this.
            owner.supportSessionNotEnded = notEnded;
        } catch (RuntimeException ex) {
            log.warn("[LOGOUT] Could not record the end of the support session: {}", ex.getClass().getSimpleName());
        }
    }

    /** Ends the support session started from any of the sign-in sessions that just ended. */
    private void endSupportSessionsStartedFrom(List<String> endedSessionIds, SignOutOwner owner) {
        for (String sessionId : endedSessionIds) {
            if (sessionId == null) {
                continue;
            }
            try {
                supportImpersonation.ifAvailable(service -> service.endForOriginSession(sessionId,
                        com.example.hms.service.SupportImpersonationService.REASON_SIGNED_OUT));
            } catch (com.example.hms.exception.SupportSessionNotEndedException notEnded) {
                // Its token could not be revoked: it stays registered, and the sign-out says so.
                owner.supportSessionNotEnded = notEnded;
            } catch (RuntimeException ex) {
                log.warn("[LOGOUT] Could not end the support session of an ended session: {}",
                        ex.getClass().getSimpleName());
            }
        }
    }

    /**
     * The sign-out, in the audit trail, with the address and the device: one row for each sign-in
     * session, however often its sign-out is sent. Nothing when no session was presented.
     */
    private void completeSignOut(SignedOut signedOut) {
        String username = signedOut.username();
        if (username == null || username.isBlank()) {
            return;
        }
        var account = userRepository.findByUsername(username).orElse(null);
        if (account == null) {
            return;
        }
        userRepository.purgeMobileDevices(account.getId());
        if (firstSignOutOf(signedOut.sessionIds())) {
            auditEventLogService.logEvent(com.example.hms.security.audit.SignInAuditRows.signedOut(account));
        }
    }

    /**
     * Whether any of these sign-in sessions signs out for the first time (atomic across instances:
     * {@link TokenBlacklistService#claim}). A session without an id, or a store that cannot answer,
     * counts as a first time: a row too many, never a sign-out left out.
     */
    private boolean firstSignOutOf(List<String> sessionIds) {
        boolean anyNamed = false;
        boolean first = false;
        for (String sessionId : sessionIds) {
            if (sessionId == null || sessionId.isBlank()) {
                continue;
            }
            anyNamed = true;
            try {
                first |= tokenBlacklistService.claim(SIGNED_OUT_PREFIX + sessionId,
                        System.currentTimeMillis() + jwtTokenProvider.getRefreshTokenExpirationMs());
            } catch (RuntimeException storeDown) {
                log.warn("[LOGOUT] Could not tell whether this session signed out before: {}",
                        storeDown.getClass().getSimpleName());
                first = true;
            }
        }
        return first || !anyNamed;
    }

    /** The store key of a sign-in session whose sign-out is recorded: never a jti, never a session's own key. */
    private static final String SIGNED_OUT_PREFIX = "signed-out:";

    /**
     * Blacklist a refresh token presented at logout.
     *
     * <p>A valid refresh token is revoked on its own: holding it already lets
     * the holder mint tokens with it, so revoking it grants nothing, and an
     * idle client arrives here with an EXPIRED access token (no bearer
     * identity) and must still be able to close its session. When the bearer
     * did identify a user, a refresh token belonging to someone else is left
     * alone, so logout cannot sign another person out. An expired or
     * unparseable refresh token needs no revocation and is ignored.
     */
    private String revokeRefreshTokenOnLogout(String refreshToken, String bearerUsername, String ip, String occasion,
                                              List<String> endedSessionIds, SignOutOwner owner) {
        if (refreshToken == null || refreshToken.isBlank()) {
            return null;
        }
        try {
            if (!jwtTokenProvider.validateToken(refreshToken)) {
                return null;
            }
            String subject = jwtTokenProvider.getUsernameFromJWT(refreshToken);
            if (bearerUsername != null && !bearerUsername.equals(subject)) {
                log.warn("[LOGOUT] Refresh token not revoked: it belongs to a different user than the bearer");
                return null;
            }
            // QA D2184: an idle client arrives with an expired bearer (no
            // session read from it); the refresh token names the session too.
            String sessionId = jwtTokenProvider.getSessionId(refreshToken);
            String jti = jwtTokenProvider.getJtiFromToken(refreshToken);
            boolean alreadyRevoked = tokenKnownRevoked(jti);
            long refreshExpMs = jti == null ? 0L : jwtTokenProvider.getExpiration(refreshToken).getTime();
            endedSessionIds.add(sessionId);
            if (owner.supportSession) {
                revokeImpersonatorsSession(sessionId, jti, refreshExpMs, subject, ip, occasion);
            } else {
                revokeSession(sessionId, subject, ip, occasion);
            }
            if (jti == null) {
                return subject;
            }
            if (alreadyRevoked) {
                // R116 RT1-L3: revoked by an earlier sign-out; nothing is revoked, nothing recorded, again.
                return subject;
            }
            if (!owner.supportSession) {
                tokenBlacklistService.blacklist(jti, refreshExpMs);
            }
            log.info("[LOGOUT] Blacklisted refresh token jti={} ({})", jti, occasion);
            auditTokenRevoked(AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.TOKEN_REVOKED)
                    .eventDescription("Refresh token revoked on " + occasion + " (jti=" + jti + ")")
                    .ipAddress(ip)
                    .status(AuditStatus.SUCCESS)
                    .userName(subject)
                    .build());
            return subject;
        } catch (com.example.hms.exception.SupportSessionNotEndedException notEnded) {
            owner.supportSessionNotEnded = notEnded;
            owner.refreshNotRevoked = true;
            return null;
        } catch (Exception ex) {
            log.debug("[LOGOUT] Could not revoke the refresh token: {}", ex.getMessage());
            if (owner.supportSession && ex instanceof RuntimeException failed) {
                // The impersonator's refresh token or its session may still be live.
                owner.supportSessionNotEnded = new com.example.hms.exception.SupportSessionNotEndedException(failed);
                owner.refreshNotRevoked = true;
            }
            return null;
        }
    }

    /**
     * The impersonator's refresh token and their sign-in session: part of ending the support
     * session. Each on its own, so one the store refuses never leaves the other untried: a write
     * that fails is tried again, then held until the store takes it.
     *
     * @throws com.example.hms.exception.SupportSessionNotEndedException when either is only held
     */
    private void revokeImpersonatorsSession(String sessionId, String refreshJti, long refreshExpMs,
                                            String username, String ip, String occasion) {
        com.example.hms.exception.SupportSessionNotEndedException notRevoked = null;
        if (refreshJti != null) {
            try {
                revokeSupportSessionToken(refreshJti, refreshExpMs);
            } catch (com.example.hms.exception.SupportSessionNotEndedException held) {
                notRevoked = held;
            }
        }
        String sessionKey = TokenBlacklistService.SESSION_KEY_PREFIX + sessionId;
        if (sessionId != null && (tokenBlacklistService.isRevocationHeld(sessionKey) || !sessionKnownRevoked(sessionId))) {
            try {
                com.example.hms.security.SupportTokenRevocation.revokeSessionOrHold(tokenBlacklistService, sessionId,
                        System.currentTimeMillis() + jwtTokenProvider.getRefreshTokenExpirationMs());
                recordSessionRevoked(sessionId, username, ip, occasion);
            } catch (com.example.hms.exception.SupportSessionNotEndedException held) {
                notRevoked = held;
            }
        }
        if (notRevoked != null) {
            throw notRevoked;
        }
    }

    /**
     * R116 RT1-L3: whether the store says this token is revoked already. A revocation only HELD (the store
     * did not take it; S1756-1) is not done yet: this sign-out does it, and records it. A store that cannot
     * be read says nothing: the token is revoked, and recorded, as if it were live.
     */
    private boolean tokenKnownRevoked(String jti) {
        if (jti == null) {
            return false;
        }
        try {
            return tokenBlacklistService.isBlacklisted(jti) && !tokenBlacklistService.isRevocationHeld(jti);
        } catch (RuntimeException unreadable) {
            log.warn("[LOGOUT] Could not read the token store: {}", unreadable.getClass().getSimpleName());
            return false;
        }
    }

    /** Whether the store says this sign-in session is revoked; one that cannot be read says nothing: revoke it. */
    private boolean sessionKnownRevoked(String sessionId) {
        try {
            return tokenBlacklistService.isSessionRevoked(sessionId);
        } catch (RuntimeException unreadable) {
            log.warn("[LOGOUT] Could not read the token store: {}", unreadable.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * QA D2184: ends the sign-in session {@code sessionId}, so every access and
     * refresh token of it is refused (the filter and the refresh), including
     * one a refresh superseded that this logout never saw. Kept for a refresh
     * token's lifetime from now: no token of the session outlives that. A
     * token minted before sessions were stamped carries none: nothing to do.
     */
    private void revokeSession(String sessionId, String username, String ip, String occasion) {
        if (sessionId == null || tokenBlacklistService.isSessionRevoked(sessionId)) {
            return;
        }
        tokenBlacklistService.revokeSession(sessionId,
                System.currentTimeMillis() + jwtTokenProvider.getRefreshTokenExpirationMs());
        recordSessionRevoked(sessionId, username, ip, occasion);
    }

    /** A sign-in session's revocation, once it is in the store, in the log and the audit trail. */
    private void recordSessionRevoked(String sessionId, String username, String ip, String occasion) {
        log.info("[LOGOUT] Revoked session sid={} ({})", sessionId, occasion);
        auditTokenRevoked(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.TOKEN_REVOKED)
                .eventDescription("Session revoked on " + occasion + " (sid=" + sessionId + ")")
                .ipAddress(ip)
                .status(AuditStatus.SUCCESS)
                .userName(username)
                .build());
    }

    /**
     * A revocation already done, in the audit trail. A row that cannot be written is logged and
     * changes nothing: the revocation stands, and the sign-out is not refused for it.
     */
    private void auditTokenRevoked(AuditEventRequestDTO row) {
        try {
            auditEventLogService.logEvent(row);
        } catch (RuntimeException auditStore) {
            log.warn("[LOGOUT] Could not record a token revocation: {}", auditStore.getClass().getSimpleName());
        }
    }

    /**
     * Why this token may not mint a session, or {@code null} when it may
     * go on: not a refresh token, issued before a force-logout-all, or
     * already spent (superseded by a sibling tab: 409; replayed: 401, and its
     * whole session ends).
     */
    private ResponseEntity<Object> refreshRefusal(String refreshToken,
                                                  HttpServletRequest request, HttpServletResponse response) {
        // A refresh token, and nothing else the same key signs: the MFA
        // challenge token would mint a session past MFA, an impersonation
        // token an ordinary session that outlives the impersonation, and an
        // access token a session that never ends.
        if (!jwtTokenProvider.isRefreshToken(refreshToken)) {
            log.warn("🔄 [REFRESH] Invalid or expired refresh token");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve(REFRESH_INVALID_MESSAGE)));
        }

        // Force-logout-all revokes refresh tokens too: one issued before it
        // must not mint a new session (GlobalSessionRevocationService#revokes,
        // the rule the filter applies to access tokens).
        // The fresh read, not the 30-second cache: an instance that has not
        // caught up would otherwise mint a post-cut-off pair from a revoked
        // token, which then outlives the kill switch. Refresh is rare.
        if (globalSessionRevocationService.revokesFresh(jwtTokenProvider.getIssuedAt(refreshToken))) {
            log.warn("🔄 [REFRESH] Refused — refresh token predates the last force-logout-all");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve(REFRESH_INVALID_MESSAGE)));
        }

        // QA D2184: its session was ended (logout, lock-screen lockout).
        if (tokenBlacklistService.isSessionRevoked(jwtTokenProvider.getSessionId(refreshToken))) {
            log.warn("🔄 [REFRESH] Refused — the refresh token's session was revoked");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve(REFRESH_INVALID_MESSAGE)));
        }

        // Replay detection: an already-used refresh token is refused here; the
        // atomic claim below settles a race between two concurrent uses. Used
        // a moment ago by another tab of the same browser: superseded (409),
        // not replayed, so that tab retries with the rotated cookie instead
        // of signing every tab out.
        String refreshJti = jwtTokenProvider.getJtiFromToken(refreshToken);
        if (refreshJti != null && tokenBlacklistService.isBlacklisted(refreshJti)) {
            if (tokenBlacklistService.wasRecentlyRotated(refreshJti)) {
                return refreshSuperseded(refreshJti);
            }
            log.warn("🔄 [REFRESH] Replay detected — refresh token jti={} already used; ending its session", refreshJti);
            endSessionOfReusedToken(refreshToken, refreshJti, request, response);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve("auth.api.refreshUsed")));
        }
        return null;
    }

    /**
     * A refresh token used again after its grace: whoever holds the newer
     * tokens of its session, the session ends. Every access and refresh token
     * of it is refused from now on ({@link #revokeSession}), so the holder of
     * the newest pair signs in again too. A token minted before sessions were
     * stamped names none: only its own refusal is recorded.
     */
    private void endSessionOfReusedToken(String refreshToken, String refreshJti,
                                         HttpServletRequest request, HttpServletResponse response) {
        String sessionId = jwtTokenProvider.getSessionId(refreshToken);
        String subject;
        try {
            subject = jwtTokenProvider.getUsernameFromJWT(refreshToken);
        } catch (RuntimeException expiredSinceChecked) {
            subject = null; // the session still ends; the audit row just names no user
        }
        revokeSession(sessionId, subject, com.example.hms.security.ClientAddress.of(request), "refresh token reuse");
        auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.TOKEN_REFRESH)
                .eventDescription("Refresh refused — a used refresh token was presented again (jti=" + refreshJti
                        + "); its session was ended")
                .ipAddress(com.example.hms.security.ClientAddress.of(request))
                .userName(subject)
                .status(AuditStatus.FAILURE)
                .build());
        // This cookie can never yield a pair again.
        refreshTokenCookieService.clear(response);
    }

    /**
     * How long after a rotation another use of the old refresh token counts as
     * a sibling tab that lost the race (409, retry) rather than a replay (401).
     */
    static final long REFRESH_ROTATION_GRACE_MS = 30_000L;

    /** The 409: a readable sentence (clients show it); the status is what a client acts on. */
    private static final String REFRESH_SUPERSEDED_MESSAGE =
            "auth.api.refreshSuperseded";

    private static final String REFRESH_INVALID_MESSAGE =
            "auth.api.refreshInvalid";

    /** When the session a sign-in just opened ends (no refresh after it), in epoch milliseconds. */
    private Long sessionEndsAt(String refreshToken, List<String> roles) {
        java.time.Instant signedIn = java.util.Optional.ofNullable(jwtTokenProvider.signedInAt(refreshToken))
                .orElseGet(java.time.Instant::now);
        return authProps.sessionLifetime().endsAt(signedIn, roles).toEpochMilli();
    }

    /** The session reached its absolute lifetime (app.auth.session-max-lifetime): sign in again. */
    private static final String SESSION_LIFETIME_REACHED_KEY = "auth.refresh.sessionLifetimeReached";

    /**
     * Tells a client the 401 is the session's lifetime, not a fault, so it
     * can say so on the sign-in page (as the idle timeout's challenge does).
     */
    public static final String SESSION_LIFETIME_CHALLENGE =
            "Bearer realm=\"Hospital\", error=\"invalid_token\", error_description=\"session_lifetime\"";

    /** A provider user's refresh token without a (current) second factor: sign in, with the code. */
    private static final String REFRESH_SECOND_FACTOR_KEY = "auth.refresh.secondFactorRequired";

    /** The HttpOnly cookie first; the body is the legacy fallback (S-01). */
    private String readRefreshToken(HttpServletRequest request, java.util.Map<String, String> body) {
        String fromCookie = refreshTokenCookieService.read(request);
        if (fromCookie != null) {
            return fromCookie;
        }
        return body != null ? body.get("refreshToken") : null;
    }

    /** The session's role set is gone (a legacy token without one, or no carried role still held). */
    private static final String REFRESH_ROLES_GONE_KEY = "auth.refresh.rolesNoLongerHeld";

    /**
     * The roles this refresh may mint — the roles the refresh token
     * carries (fixed at sign-in) that the account still holds, never one it
     * gained since. Empty: the session cannot continue (a legacy token
     * carrying no role set, or every carried role was removed since).
     */
    private com.example.hms.security.SessionRoles.Granted sessionRolesStillHeld(
            String refreshToken, com.example.hms.model.User user) {
        List<String> carried = jwtTokenProvider.carriedRoles(refreshToken).orElse(List.of());
        return com.example.hms.security.SessionRoles.stillHeld(carried,
                com.example.hms.security.EffectiveRoles.codes(user, assignmentRepository.findByUser(user)));
    }

    /**
     * AC-13: a refresh token without a (current) second factor may not
     * continue a session of an account whose roles require one
     * (app.mfa.required-roles, QA D5204: any role it holds), nor
     * a provider user's: the sign-in would have challenged it.
     */
    private boolean lapsedSecondFactor(com.example.hms.model.User user, java.time.Instant secondFactor) {
        return secondFactor == null
                && (isMfaRequiredForUser(user) || isProviderUserChallenged(user.getId(), user.getUsername()));
    }

    /** Another tab rotated this refresh token a moment ago: no tokens, retry with the new cookie. */
    private ResponseEntity<Object> refreshSuperseded(String jti) {
        // WARN, like a replay: a sibling tab looks exactly like a stolen copy
        // replayed inside the grace, and theft alerting must still see it.
        log.warn("🔄 [REFRESH] Superseded (or a replay within the grace) — refresh token jti={} was just rotated", jti);
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new MessageResponse(MessageUtil.resolve(REFRESH_SUPERSEDED_MESSAGE)));
    }

    /**
     * Silent token refresh.
     *
     * <p>Accepts a still-valid refresh token and issues a new short-lived access token.
     * The refresh token itself is also rotated so each use produces a fresh pair.
     * This endpoint is intentionally <strong>public</strong> (no JWT required) because
     * it is called precisely when the access token has expired.
     *
     * <p>Security rationale: the refresh token is signed with the same HMAC-SHA secret and
     * carries its own {@code exp} claim, so a tampered or expired refresh token is rejected
     * by {@link JwtTokenProvider#isRefreshToken}, which also refuses every other token the
     * same key signs (access, impersonation, MFA challenge).
     */
    @WriteAudited(skip = true, reason = "emits LOGOUT / TOKEN_REFRESH itself, or is a check that mutates nothing")
    @PostMapping("/token/refresh")
    @Operation(
        summary = "Refresh access token",
        description = "Exchange a valid refresh token for a new access token + rotated refresh token.")
    @ApiResponse(responseCode = "200", description = "Tokens refreshed")
    @ApiResponse(responseCode = "401", description = "Refresh token missing, invalid, or expired")
    @ApiResponse(responseCode = "409", description = "Superseded: another tab just rotated this refresh token; retry")
    public ResponseEntity<Object> refreshToken(
            @RequestBody(required = false) java.util.Map<String, String> body,
            HttpServletRequest request,
            HttpServletResponse response) {

        // KC-5 prep: once the soak flag is on, no new access tokens are
        // minted from refresh tokens either. Existing access tokens keep
        // working until they expire; after that clients must re-authenticate
        // via Keycloak.
        if (authProps.oidcRequired()) {
            log.warn("🔄 [REFRESH] Rejected — legacy issuer disabled (app.auth.oidc.required=true)");
            return legacyIssuerGone(
                    MessageUtil.resolve("auth.api.legacyRefreshDisabled"));
        }

        // S-01: prefer the HttpOnly refresh cookie over a body-borne refresh token.
        // Body-based refresh remains supported as a legacy fallback during rollout.
        String refreshToken = readRefreshToken(request, body);
        if (refreshToken == null || refreshToken.isBlank()) {
            log.warn("🔄 [REFRESH] Missing refresh token (cookie + body both empty)");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve("auth.api.refreshRequired")));
        }

        ResponseEntity<Object> refusal = refreshRefusal(refreshToken, request, response);
        if (refusal != null) {
            return refusal;
        }
        String refreshJti = jwtTokenProvider.getJtiFromToken(refreshToken);

        String username = jwtTokenProvider.getUsernameFromJWT(refreshToken);
        var user = userRepository.findByUsername(username).orElse(null);
        if (user == null || !user.isActive()) {
            log.warn("🔄 [REFRESH] Refused — user not found or inactive");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve("auth.api.accountUnavailable")));
        }
        // QA D114: a refresh token minted before the last password change mints nothing.
        if (com.example.hms.security.PasswordChangeCutoff.predates(
                jwtTokenProvider.getIssuedAt(refreshToken), user.getPasswordChangedAt())) {
            log.warn("🔄 [REFRESH] Refused — refresh token predates the last password change");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve(REFRESH_INVALID_MESSAGE)));
        }
        // app.auth.refresh-not-before: every refresh token issued before the
        // configured instant mints nothing, so each session signs in again
        // once (and its role set and second factor are decided afresh).
        if (authProps.refreshIssuedBeforeCutoff(jwtTokenProvider.getIssuedAt(refreshToken))) {
            log.warn("🔄 [REFRESH] Refused — refresh token issued before the configured sign-in cutoff");
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.TOKEN_REFRESH)
                    .eventDescription("Refresh refused — issued before the sign-in cutoff")
                    .userName(username)
                    .userId(user.getId())
                    .status(AuditStatus.FAILURE)
                    .build());
            refreshTokenCookieService.clear(response);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve(REFRESH_INVALID_MESSAGE)));
        }
        // app.auth.session-max-lifetime: a session ends a fixed time after its
        // sign-in, however often it was refreshed. A token minted before the
        // sign-in time was carried counts from its own issue time. Only a
        // session found within its lifetime can mint the rotated refresh token.
        // The token's own signed times and role set, never a caller's: a
        // patient-only session gets the patient lifetime, any other the staff one.
        var liveSession = jwtTokenProvider.presentedSession(refreshToken)
                .flatMap(authProps.sessionLifetime()::live);
        if (liveSession.isEmpty()) {
            log.warn("🔄 [REFRESH] Refused — the session reached its maximum lifetime");
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.TOKEN_REFRESH)
                    .eventDescription("Refresh refused — the session reached its maximum lifetime")
                    .userName(username)
                    .userId(user.getId())
                    .status(AuditStatus.FAILURE)
                    .build());
            refreshTokenCookieService.clear(response);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header("WWW-Authenticate", SESSION_LIFETIME_CHALLENGE)
                    .body(new MessageResponse(MessageUtil.resolve(SESSION_LIFETIME_REACHED_KEY)));
        }

        // Closes Copilot review #4 on PR #224 — refuse to mint a new
        // super-admin access token from the surviving refresh cookie while
        // an impersonation session is active for this user. Without this
        // check, a 401 on the impersonation token would auto-trigger this
        // refresh path and silently elevate the caller back to super-admin
        // without ever emitting an IMPERSONATION_ENDED audit event.
        //
        // The portal's start-up refresh after a reload is the exception: the
        // tab no longer holds the impersonation token (memory only), so the
        // tracked session is ended there, with its IMPERSONATION_ENDED row,
        // and the super admin's own session continues.
        //
        // So is the refresh the portal sends after it dropped a support
        // session whose token was refused or had expired: the tab is back on
        // the super admin's own session and can no longer stop the tracked one
        // with its token. Either way the end is audited before any token is
        // minted, and the refresh token presented is the super admin's own.
        //
        // The dropped session is named by its own token id, and only that one is
        // ended: a late refresh from one browser never ends a support session the
        // same super admin has opened since in another.
        if (impersonationSessionTracker.hasActive(user.getId())
                && !endSupportSessionForRefresh(user.getId(), request.getHeader(SESSION_RESTORE_HEADER))) {
            log.warn("🔄 [REFRESH] Refused — an impersonation session is active");
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(new MessageResponse(
                        MessageUtil.resolve("auth.api.stopImpersonation")));
        }

        // The session keeps the role set it was signed in with, less any
        // role removed since (SessionRoles). A role granted since sign-in
        // needs a new sign-in, and the challenge that sign-in decides on.
        var granted = sessionRolesStillHeld(refreshToken, user);
        if (granted.isEmpty()) {
            log.warn("🔄 [REFRESH] Refused — no role the session was signed in with is still held (or none carried)");
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.TOKEN_REFRESH)
                    .eventDescription("Refresh refused — the session's roles are no longer held")
                    .userName(username)
                    .userId(user.getId())
                    .status(AuditStatus.FAILURE)
                    .build());
            // This token can never yield a pair: drop the cookie so the
            // portal's silent refresh stops retrying and signs in instead.
            refreshTokenCookieService.clear(response);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve(REFRESH_ROLES_GONE_KEY)));
        }
        List<String> roles = granted.roles();

        // ── Idle session timeout gate (v1.0 row 7) ───────────────────────
        // Refusing refresh-while-idle is the spec invariant: a silent
        // refresh of an idle session would defeat the timeout entirely.
        // Gate sits AFTER the impersonation + role-resolution checks so
        // the role list is available for the machine-role carve-out, and
        // BEFORE token rotation so a rejected refresh does not extend the
        // window via the post-rotation touch below.
        var refreshAuthorities = roles.stream()
                .<org.springframework.security.core.GrantedAuthority>map(
                    org.springframework.security.core.authority.SimpleGrantedAuthority::new)
                .toList();
        if (idleSessionGate.shouldReject(user.getId(), refreshAuthorities)) {
            log.warn("🔄 [REFRESH] Refused — idle past the configured window");
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.TOKEN_REFRESH)
                    .eventDescription("Refresh refused — idle timeout")
                    .userName(username)
                    .userId(user.getId())
                    .status(AuditStatus.FAILURE)
                    .build());
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header("WWW-Authenticate",
                        com.example.hms.security.IdleSessionGate.WWW_AUTHENTICATE_CHALLENGE)
                    .body(new MessageResponse(
                        MessageUtil.resolve("auth.api.idleTimeout")));
        }

        // Spend the refresh token atomically BEFORE minting: of two concurrent
        // refreshes with one token, exactly one gets a new pair. The other is
        // superseded (409): it gets no tokens and retries with the cookie the
        // winner rotated, so two tabs refreshing at once stay signed in.
        if (refreshJti == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve(REFRESH_INVALID_MESSAGE)));
        }
        // Rotated is recorded BEFORE the token is spent: a sibling tab that
        // sees it spent always sees it rotated too, so it is told
        // "superseded" (409, retry), never "replayed" (401, sign out). Marking
        // a token we then fail to claim is harmless: it only turns another
        // use within the grace from 401 into 409, and issues nothing.
        tokenBlacklistService.markRotated(refreshJti, REFRESH_ROTATION_GRACE_MS);
        if (!tokenBlacklistService.claim(refreshJti, jwtTokenProvider.getExpiration(refreshToken).getTime())) {
            return refreshSuperseded(refreshJti);
        }

        // Claimed and marked rotated above: if anything below fails before
        // the new pair is out, give the old token back, or the session is
        // stranded (every retry would read "superseded" until it expires).
        try {
            var descriptor = granted.descriptor(user.getId(), username);
            // A refresh token minted after a verified TOTP code passes its second
            // factor on, with the time it was verified, until that is older than
            // the max age (AC-13); a password-only one never gains it.
            java.time.Instant secondFactor = jwtTokenProvider.secondFactorAt(refreshToken);
            // AC-13: a session whose roles require a second factor (or
            // a provider user's) continues only while its refresh token
            // carries a current one. Without it the sign-in would have
            // challenged it; a lapsed provider factor would also get a pair
            // every call refuses (403 mfa.enrollment.required). Refuse, so the
            // normal sign-in and challenge take over.
            if (lapsedSecondFactor(user, secondFactor)) {
                // Left spent, not released: this token can never yield a pair again.
                // Its session ends too, so a later use of the token reads as an
                // ended session, not as a reused one.
                revokeSession(jwtTokenProvider.getSessionId(refreshToken), username, com.example.hms.security.ClientAddress.of(request),
                        "second-factor lapse");
                auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                        .eventType(AuditEventType.TOKEN_REFRESH)
                        .eventDescription("Refresh refused — second factor missing or expired")
                        .userName(username)
                        .userId(user.getId())
                        .status(AuditStatus.FAILURE)
                        .build());
                // The cookie can never yield a pair again: drop it, so the
                // portal's silent refresh stops retrying and signs in instead.
                refreshTokenCookieService.clear(response);
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(new MessageResponse(MessageUtil.resolve(REFRESH_SECOND_FACTOR_KEY)));
            }
            // QA D2184: the rotated pair stays in the session it continues; a
            // refresh token minted before sessions were stamped starts one.
            String sessionId = java.util.Optional.ofNullable(jwtTokenProvider.getSessionId(refreshToken))
                    .orElseGet(JwtTokenProvider::newSessionId);
            String newAccessToken  = jwtTokenProvider.generateAccessToken(descriptor, secondFactor, sessionId);

            // Rotate the refresh token so each use yields a fresh one, carrying
            // the same (possibly narrowed) role set on to the next refresh.
            String newRefreshToken = jwtTokenProvider.generateRefreshToken(descriptor, secondFactor, sessionId,
                    liveSession.get());

            // ── Idle session timeout — touch on successful refresh ──────────
            // Only after the rotation has succeeded; touching pre-rotation
            // would extend the window even if rotation failed downstream.
            idleSessionGate.touchIfHuman(user.getId(), refreshAuthorities);

            long nowMs      = System.currentTimeMillis();
            long accessExp  = jwtTokenProvider.getExpiration(newAccessToken).getTime();
            long refreshExp = jwtTokenProvider.getExpiration(newRefreshToken).getTime();

            log.debug("🔄 [REFRESH] Tokens rotated");

            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.TOKEN_REFRESH)
                    .eventDescription("Token pair rotated (old refresh jti=" + refreshJti + ")")
                    .userName(username)
                    .userId(user.getId())
                    .status(AuditStatus.SUCCESS)
                    .build());

            // Include fresh hospital context so the frontend can re-hydrate
            var hospitalContext = resolveHospitalContext(user.getId(), roles);

            // S-01: rotate the HttpOnly refresh-token cookie
            writeRefreshCookie(response, newRefreshToken);

            // A locked screen stays locked through a refresh, for as long as
            // the rotated token lives; the answer says so, and the portal
            // shows its lock screen whatever the browser remembers.
            boolean screenLocked = tokenBlacklistService.isSessionLocked(sessionId);
            if (screenLocked) {
                long lockedAt = java.util.Optional.ofNullable(tokenBlacklistService.sessionLockedAt(sessionId))
                        .orElse(nowMs);
                tokenBlacklistService.lockSession(sessionId, lockedAt, refreshExp);
            }

            return ResponseEntity.ok(JwtResponse.builder()
                    .accessToken(newAccessToken)
                    .refreshToken(newRefreshToken)
                    .issuedAt(nowMs)
                    .accessTokenExpiresAt(accessExp)
                    .refreshTokenExpiresAt(refreshExp)
                    .sessionEndsAt(liveSession.get().endsAt().toEpochMilli())
                    .sessionLocked(screenLocked ? Boolean.TRUE : null)
                    .sessionUnlockedAt(screenLocked ? null : tokenBlacklistService.sessionUnlockedAt(sessionId))
                    .id(user.getId())
                    .username(user.getUsername())
                    .roles(roles)
                    .primaryHospitalId(hospitalContext.primaryHospitalId())
                    .primaryHospitalName(hospitalContext.primaryHospitalName())
                    .hospitalIds(hospitalContext.hospitalIds())
                    .build());
        } catch (RuntimeException mintFailed) {
            tokenBlacklistService.release(refreshJti);
            throw mintFailed;
        }
    }

    /**
     * Verify current user's password without issuing new tokens.
     * Used by the lock-screen to re-authenticate when the session is idle.
     * Requires a valid JWT (user is already logged in but screen is locked).
     *
     * <p>D2001: the guesses count in the account's sign-in bucket
     * ({@link LoginAttemptService#checkPassword}), so the lock screen and the
     * sign-in page add up to one limit. While the account is locked the answer
     * is the sign-in's 423, and the session behind the lock screen is ended:
     * its access and refresh tokens are revoked, as at logout. Someone at an
     * unattended workstation gets the sign-in page's five guesses, not
     * unlimited ones.
     */
    @WriteAudited(skip = true, reason = "emits LOGOUT / TOKEN_REFRESH itself, or is a check that mutates nothing")
    @PostMapping("/verify-password")
    @Operation(summary = "Verify password for screen unlock",
               description = "Validates the current user's password. Returns 200 if correct, 401 if wrong, "
                           + "423 when the account is locked after repeated wrong passwords (the session is then ended). "
                           + "Does NOT issue new tokens - the existing JWT remains valid.")
    @ApiResponse(responseCode = "200", description = "Password verified")
    @ApiResponse(responseCode = "401", description = "Invalid password")
    @ApiResponse(responseCode = "423", description = "Account locked; the session's tokens were revoked")
    public ResponseEntity<Object> verifyPassword(@Valid @RequestBody LoginRequest request,
                                                 HttpServletRequest httpRequest,
                                                 HttpServletResponse httpResponse) {
        String currentUsername = SecurityContextHolder.getContext().getAuthentication().getName();
        // Read now: the check below resets the security context.
        String lockKey = sessionLockKey(httpRequest);

        // Security: only allow verifying the password for the currently authenticated user
        if (!currentUsername.equalsIgnoreCase(request.getUsername())) {
            log.warn("🔒 [VERIFY-PWD] Refused — requested username differs from the authenticated one");
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(new MessageResponse(MessageUtil.resolve("auth.api.differentUserPassword")));
        }
        var user = userRepository.findByUsername(currentUsername).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve("auth.verifyPassword.invalid")));
        }

        LoginAttemptService.PasswordCheck check;
        try {
            check = loginAttemptService.checkPassword(user.getId(),
                    () -> passwordAccepted(currentUsername, request.getPassword()));
        } catch (DisabledException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve("auth.account.disabled")));
        } finally {
            resetSecurityContextToAnonymous();
        }

        if (check == LoginAttemptService.PasswordCheck.ACCEPTED) {
            log.debug("🔒 [VERIFY-PWD] Password verified");
            // The holder authenticated again: the session's screen lock is lifted.
            tokenBlacklistService.unlockSession(lockKey);
            return ResponseEntity.ok(new MessageResponse(MessageUtil.resolve("auth.api.passwordVerified")));
        }
        if (check != LoginAttemptService.PasswordCheck.LOCKED) {
            auditLoginFailure(currentUsername, "Lock-screen unlock failed: bad credentials");
        }
        if (check == LoginAttemptService.PasswordCheck.REJECTED) {
            log.warn("🔒 [VERIFY-PWD] Wrong password");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve("auth.verifyPassword.invalid")));
        }
        log.warn("🔒 [VERIFY-PWD] Account locked: ending the session");
        auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.ACCOUNT_LOCKED)
                .eventDescription(check == LoginAttemptService.PasswordCheck.LOCKED
                        ? "Lock-screen unlock refused: account locked; session ended"
                        : "Lock-screen unlock failed too many times: account locked; session ended")
                .userId(user.getId())
                .entityType("USER")
                .resourceId(user.getId().toString())
                .userName(user.getUsername())
                .ipAddress(com.example.hms.security.ClientAddress.of(httpRequest))
                .status(AuditStatus.FAILURE)
                .build());
        SignedOut lockedOut = revokePresentedSession(httpRequest, httpResponse, null, "lock-screen lockout");
        if (lockedOut.supportSessionNotEnded() != null) {
            // The lockout is the stronger answer: the account is locked whatever the support session did.
            log.warn("🔒 [VERIFY-PWD] Locked out; a support session of this sign-in could not be ended");
        }
        return lockedAnswer(user.getId());
    }

    /**
     * The key the screen lock of the presented session is kept under: the
     * sign-in session of a native token; for an identity-provider token, its
     * provider session ({@link com.example.hms.security.SessionLockGate#providerLockKey}).
     * {@code null} when the request names none.
     */
    private String sessionLockKey(HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication
                instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken provider) {
            return com.example.hms.security.SessionLockGate.providerLockKey(provider.getToken());
        }
        String bearer = request.getHeader("Authorization");
        if (bearer == null || !bearer.startsWith(BEARER_PREFIX)) {
            return null;
        }
        try {
            return jwtTokenProvider.getSessionId(bearer.substring(BEARER_PREFIX.length()));
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    /**
     * The portal's idle lock, recorded for the session: from now on the
     * session may only unlock, read who it is, refresh and sign out
     * ({@link com.example.hms.security.SessionLockGate}), until its holder
     * authenticates again. Locking a locked password session changes
     * nothing; for an identity-provider token the lock takes the time of the
     * latest call, is also kept for the person, and only tokens signed in
     * after it are let through.
     */
    @WriteAudited(skip = true, reason = "locks the caller's own screen; changes no record")
    @PostMapping("/session/lock")
    @Operation(summary = "Lock the session's screen",
               description = "Marks the caller's sign-in session as locked. Until the password is verified "
                           + "(POST /auth/verify-password) or the identity provider signs the holder in again "
                           + "(POST /auth/session/unlock), every other request of the session is refused.")
    @ApiResponse(responseCode = "204", description = "Locked")
    public ResponseEntity<Void> lockSession(HttpServletRequest request) {
        String lockKey = sessionLockKey(request);
        long now = System.currentTimeMillis();
        long until = now + jwtTokenProvider.getRefreshTokenExpirationMs();
        if (SecurityContextHolder.getContext().getAuthentication()
                instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken provider) {
            String personKey = com.example.hms.security.SessionLockGate.providerPersonKey(provider.getToken());
            if (lockKey != null) {
                tokenBlacklistService.lockSession(lockKey, now, until);
            }
            if (personKey != null && !personKey.equals(lockKey)) {
                tokenBlacklistService.lockSession(personKey, now, until);
            }
        } else if (lockKey != null && !tokenBlacklistService.isSessionLocked(lockKey)) {
            tokenBlacklistService.lockSession(lockKey, now, until);
        }
        return ResponseEntity.noContent().build();
    }

    /**
     * Confirms that a tab signed in through the identity provider may leave
     * its lock screen: only for a provider token, only when the lock is on
     * record (for the token's provider session; else, as a new sign-in may
     * open a new provider session, the person's latest lock), and only when
     * the token's sign-in at the provider is later than that lock. Everything
     * else is refused with the lock's code, so the tab
     * stays locked: a password session unlocks with
     * {@code POST /auth/verify-password}; a token that names no person, a
     * lock that never reached the server and a token with no sign-in time
     * prove nothing. The lock record is kept: tokens signed in before it stay
     * locked.
     */
    @WriteAudited(skip = true, reason = "unlocks the caller's own screen; changes no record")
    @PostMapping("/session/unlock")
    @Operation(summary = "Unlock the session's screen after a new sign-in at the identity provider")
    @ApiResponse(responseCode = "204", description = "The sign-in at the provider is later than the lock")
    @ApiResponse(responseCode = "403", description = "Nothing proves a sign-in later than the lock")
    public ResponseEntity<Object> unlockSession(HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken provider) {
            String lockKey = com.example.hms.security.SessionLockGate.providerLockKey(provider.getToken());
            if (lockKey == null || !tokenBlacklistService.isSessionLocked(lockKey)) {
                lockKey = com.example.hms.security.SessionLockGate.providerPersonKey(provider.getToken());
            }
            if (lockKey != null && tokenBlacklistService.isSessionLocked(lockKey)
                    && !com.example.hms.security.SessionLockGate.providerLocked(
                            tokenBlacklistService.sessionLockedAt(lockKey), provider.getToken())) {
                return ResponseEntity.noContent().build();
            }
        }
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(java.util.Map.of(
                "status", 403,
                "error", "Forbidden",
                "code", com.example.hms.security.SessionLockGate.CODE,
                "message", MessageUtil.resolve(com.example.hms.security.SessionLockGate.MESSAGE_KEY)));
    }

    /**
     * Whether the account accepts this password, through the same
     * AuthenticationManager the sign-in uses. Only ever called inside
     * {@link LoginAttemptService#checkPassword}, which counts the attempt
     * (PasswordChecksCountInLoginBucketGuardTest). An inactive account's
     * {@link DisabledException} propagates, as at sign-in.
     */
    private boolean passwordAccepted(String username, String password) {
        try {
            authenticationManager.authenticate(new UsernamePasswordAuthenticationToken(username, password));
            return true;
        } catch (BadCredentialsException ex) {
            return false;
        } catch (org.springframework.security.authentication.CredentialsExpiredException expired) {
            // Raised only after the password matched: a session opened before
            // the temporary password expired may still replace it, which is
            // the one thing that session can do (PasswordChangeGate).
            return true;
        }
    }

    /**
     * QA D2020 (round 57): a wrong current password on a password change or the forced setup is a counted failure
     * in the account's sign-in bucket (D2001), and could lock the account, yet it wrote no audit row: an admin saw
     * four sign-in failures and a lock. Each refused check now leaves a {@code LOGIN_FAILURE} row, and the one that
     * locks the account (or a check refused because it is locked) an {@code ACCOUNT_LOCKED} row, as the lock screen
     * does. The rows carry the account id and a fixed description: never the typed password, never a typed name.
     */
    private void auditOwnPasswordCheck(LoginAttemptService.PasswordCheck check, UUID userId, String surface) {
        if (check == LoginAttemptService.PasswordCheck.ACCEPTED) {
            return;
        }
        String resourceId = userId == null ? null : userId.toString();
        if (check != LoginAttemptService.PasswordCheck.LOCKED) {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.LOGIN_FAILURE)
                    .eventDescription(surface + " refused: current password incorrect")
                    .userId(userId)
                    .resourceId(resourceId)
                    .entityType("USER")
                    .ipAddress(com.example.hms.security.ClientAddress.current())
                    .status(AuditStatus.FAILURE)
                    .build());
        }
        if (check != LoginAttemptService.PasswordCheck.REJECTED) {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.ACCOUNT_LOCKED)
                    .eventDescription(check == LoginAttemptService.PasswordCheck.LOCKED
                            ? surface + " refused: account locked"
                            : surface + " failed too many times: account locked")
                    .userId(userId)
                    .resourceId(resourceId)
                    .entityType("USER")
                    .ipAddress(com.example.hms.security.ClientAddress.current())
                    .status(AuditStatus.FAILURE)
                    .build());
        }
    }

    /** The sign-in's 423 for a locked account, with the minutes left on its lock. */
    private ResponseEntity<Object> lockedAnswer(UUID userId) {
        long remainMin = LoginAttemptService.lockMinutes(loginAttemptService.remainingAccountLockMs(userId));
        return ResponseEntity.status(423)
                .body(new MessageResponse(MessageUtil.resolve("auth.login.locked", remainMin)));
    }

    /**
     * Change the authenticated user's own password.
     * Clears the {@code forcePasswordChange} flag on success so subsequent
     * logins return {@code forcePasswordChange: false}.
     */
    @PostMapping("/me/change-password")
    @Operation(summary = "Change own password", description = "Allows any authenticated user to change their own password. Clears the force-password-change flag.")
    @ApiResponse(responseCode = "200", description = "Password changed successfully")
    @ApiResponse(responseCode = "400", description = "New password too short or same as current")
    @ApiResponse(responseCode = "401", description = "Current password incorrect")
    public ResponseEntity<Object> changeOwnPassword(
            @Valid @RequestBody ChangePasswordRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve(NOT_AUTHENTICATED)));
        }
        String username = authentication.getName();
        var userOpt = userRepository.findByUsername(username);
        if (userOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve(USER_NOT_FOUND)));
        }
        var user = userOpt.get();

        // Verify the user knows their current credentials (prevents CSRF token theft).
        // D2001: counted in the account's sign-in bucket, refused while it is locked.
        LoginAttemptService.PasswordCheck check;
        try {
            check = loginAttemptService.checkPassword(user.getId(),
                    () -> passwordAccepted(username, request.currentPassword()));
        } finally {
            resetSecurityContextToAnonymous();
            // Restore the original authentication after verify sub-call
            SecurityContextHolder.getContext().setAuthentication(authentication);
        }
        auditOwnPasswordCheck(check, user.getId(), "Password change");
        if (check == LoginAttemptService.PasswordCheck.REJECTED) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve("auth.password.currentIncorrect")));
        }
        if (check != LoginAttemptService.PasswordCheck.ACCEPTED) {
            return lockedAnswer(user.getId());
        }

        // Length, common passwords and the account's own name (PasswordPolicy), named so the form marks the field.
        com.example.hms.security.PasswordPolicy.require(FIELD_NEW_PASSWORD, request.newPassword(), user);
        if (request.newPassword().equals(request.currentPassword())) {
            // QA round 29 sweep: named, so the form marks the field.
            throw new com.example.hms.exception.FieldBusinessException(FIELD_NEW_PASSWORD, "auth.password.sameAsCurrent");
        }

        // Refuses the last 5 passwords on the field (T-20; audited), updates the password, clears the
        // force-change flag and records the new one: PasswordHistoryService.choose, for every own-password path.
        userService.changeOwnPassword(user.getId(), request.newPassword());

        log.info("🔑 [CHANGE-PWD] Password changed for userId={}; forcePasswordChange cleared.", user.getId());
        return ResponseEntity.ok(new MessageResponse(MessageUtil.resolve("auth.password.changed")));
    }

    /** Request body for {@code POST /auth/me/change-password}. */
    public record ChangePasswordRequest(
            @NotBlank String currentPassword,
            @NotBlank String newPassword) {}

    /**
     * Change the authenticated user's own username.
     * Clears the {@code forceUsernameChange} flag on success.
     */
    @PostMapping("/me/change-username")
    @Operation(summary = "Change own username", description = "Allows any authenticated user to change their own username. Clears the force-username-change flag.")
    @ApiResponse(responseCode = "200", description = "Username changed successfully")
    @ApiResponse(responseCode = "400", description = "Username invalid or already taken")
    public ResponseEntity<Object> changeOwnUsername(
            @Valid @RequestBody ChangeUsernameRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve(NOT_AUTHENTICATED)));
        }
        String currentUsername = authentication.getName();
        var userOpt = userRepository.findByUsername(currentUsername);
        if (userOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve(USER_NOT_FOUND)));
        }
        var user = userOpt.get();

        String newUsername = request.newUsername() == null ? "" : request.newUsername().trim();
        if (newUsername.length() < 3 || newUsername.length() > com.example.hms.model.User.USERNAME_MAX_LENGTH) {
            // QA round 29 sweep: named, so the form marks the field.
            throw new com.example.hms.exception.FieldBusinessException("newUsername", "auth.username.length");
        }
        if (!newUsername.matches("^[a-zA-Z0-9._-]+$")) {
            // QA round 29 sweep: named, so the form marks the field.
            throw new com.example.hms.exception.FieldBusinessException("newUsername", "auth.username.characters");
        }
        if (newUsername.equals(currentUsername)) {
            // QA round 29 sweep: named, so the form marks the field.
            throw new com.example.hms.exception.FieldBusinessException("newUsername", "auth.username.sameAsCurrent");
        }

        try {
            userService.changeOwnUsername(user.getId(), newUsername);
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest()
                    .body(new MessageResponse(ex.getMessage()));
        }

        log.info("🔑 [CHANGE-USR] Username changed; forceUsernameChange cleared.");
        return ResponseEntity.ok(new MessageResponse(MessageUtil.resolve("auth.username.changed")));
    }

    /** Request body for {@code POST /auth/me/change-username}. */
    public record ChangeUsernameRequest(@NotBlank String newUsername) {}

    /**
     * The message key for what is wrong with the new password of a forced
     * setup, or {@code null}. A reused password is audited (ids only).
     */
    private String setupPasswordProblem(com.example.hms.model.User user, String newUsername,
                                        CompleteSetupRequest request) {
        String newPassword = request.newPassword();
        if (newPassword == null || newPassword.isBlank()) {
            return "account.setup.password.required";
        }
        if (newPassword.length() < com.example.hms.security.PasswordPolicy.MIN_LENGTH) {
            return "account.setup.password.length";
        }
        // Against the username the holder is taking in the same call.
        String policyProblem = com.example.hms.security.PasswordPolicy.problemKey(newPassword,
                com.example.hms.security.PasswordPolicy.Identity.of(user).withUsername(newUsername));
        if (policyProblem != null) {
            return com.example.hms.security.PasswordPolicy.TOO_COMMON_KEY.equals(policyProblem)
                    ? "auth.password.tooCommon"
                    : "auth.password.containsIdentity";
        }
        if (newPassword.equals(request.currentPassword())) {
            return "account.setup.password.same";
        }
        if (passwordHistoryService.refusesAsReused(user, newPassword)) {
            return "account.setup.password.reused";
        }
        return null;
    }

    /**
     * The forced first sign-in (D17), in ONE call: the new username (when the
     * account must change it) and the new password (when it must change it)
     * are validated first and then applied in one transaction. The two calls
     * it replaces could not be made in sequence: the rename invalidated the
     * access token (its subject is the username), so the session ended before
     * the password call and the account kept its temporary password. Each
     * forced flag clears only with its own change. The client signs out after
     * success and the holder signs in with the new details.
     */
    @PostMapping("/me/complete-setup")
    @Operation(summary = "Complete the forced first sign-in",
            description = "Changes the username and the password together when the account is forced to change them.")
    @ApiResponse(responseCode = "200", description = "Account set up; sign in again with the new details")
    @ApiResponse(responseCode = "400", description = "A value is invalid, the current password is wrong, or nothing is pending")
    public ResponseEntity<Object> completeAccountSetup(@Valid @RequestBody CompleteSetupRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve(NOT_AUTHENTICATED)));
        }
        String username = authentication.getName();
        var userOpt = userRepository.findByUsername(username);
        if (userOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new MessageResponse(MessageUtil.resolve(USER_NOT_FOUND)));
        }
        var user = userOpt.get();
        boolean mustRename = user.isForceUsernameChange();
        boolean mustChangePassword = user.isForcePasswordChange();
        if (!mustRename && !mustChangePassword) {
            return badSetup("account.setup.nothing");
        }

        // D2001: counted in the account's sign-in bucket, refused while it is locked.
        LoginAttemptService.PasswordCheck check;
        try {
            check = loginAttemptService.checkPassword(user.getId(),
                    () -> passwordAccepted(username, request.currentPassword()));
        } finally {
            resetSecurityContextToAnonymous();
            SecurityContextHolder.getContext().setAuthentication(authentication);
        }
        auditOwnPasswordCheck(check, user.getId(), "Account setup");
        if (check == LoginAttemptService.PasswordCheck.REJECTED) {
            // 400, not 401: the session is fine, and the portal treats a 401
            // as an expired session (refresh, then sign-out).
            return badSetup("account.setup.password.current");
        }
        if (check != LoginAttemptService.PasswordCheck.ACCEPTED) {
            return lockedAnswer(user.getId());
        }

        String newUsername = mustRename ? Objects.toString(request.newUsername(), "").trim() : null;
        String problem = mustRename ? usernameProblem(newUsername) : null;
        if (problem == null && mustChangePassword) {
            problem = setupPasswordProblem(user, newUsername, request);
        }
        if (problem != null) {
            return badSetup(problem);
        }
        String newPassword = mustChangePassword ? request.newPassword() : null;

        try {
            userService.completeAccountSetup(user.getId(), newUsername, newPassword);
        } catch (BusinessException ex) {
            return ResponseEntity.badRequest().body(new MessageResponse(ex.getMessage()));
        }
        log.info("🔑 [ACCOUNT-SETUP] Completed for user={}", user.getId());
        return ResponseEntity.ok(new MessageResponse(MessageUtil.resolve("account.setup.done")));
    }

    /** The bundle key for what is wrong with a chosen username, or {@code null}. */
    private static String usernameProblem(String newUsername) {
        if (newUsername.isEmpty()) {
            return "account.setup.username.required";
        }
        if (newUsername.length() < 3 || newUsername.length() > com.example.hms.model.User.USERNAME_MAX_LENGTH) {
            return "account.setup.username.length";
        }
        if (!newUsername.matches("^[a-zA-Z0-9._-]+$")) {
            return "account.setup.username.chars";
        }
        // Keeping the current username is a valid choice (QA D52): the forced
        // step asks the holder to confirm a name they will sign in with, and
        // the one they were given may already suit them. Only the format is
        // checked; the service clears the flag either way.
        return null;
    }

    private static ResponseEntity<Object> badSetup(String key) {
        String message = MessageUtil.resolve(key);
        // Not the wrong CURRENT password: that one is about the other field.
        boolean aboutTheNewPassword = !"account.setup.password.current".equals(key)
            && (key.startsWith("account.setup.password.") || key.startsWith("auth.password."));
        if (aboutTheNewPassword) {
            // A refusal of the new password names its field, as the reset and the profile change do,
            // so the form shows it under the field beside the stated rules.
            Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("message", message);
            body.put("field", FIELD_NEW_PASSWORD);
            body.put("fieldErrors", Map.of(FIELD_NEW_PASSWORD, message));
            return ResponseEntity.badRequest().body(body);
        }
        return ResponseEntity.badRequest().body(new MessageResponse(message));
    }

    /** Request body for {@code POST /auth/me/complete-setup}. */
    public record CompleteSetupRequest(
            String newUsername,
            @NotBlank String currentPassword,
            String newPassword) {}

    /**
     * The oldest reset request. QA D787: it answered 400 to a phone number or a
     * username (the parameter was {@code @Email(message = "{validation.email.invalid}")}); like
     * {@code POST /auth/password/request} it now takes an e-mail address, a
     * username or a phone number, as {@code identifier}, {@code email} or
     * {@code phone}, in a JSON body or (older clients) the query string, and is
     * always 204 for an account it cannot name or reach. Rate-limited per IP in
     * {@code RateLimitFilter}.
     */
    @PostMapping("/request-reset")
    public ResponseEntity<Void> legacyRequestPasswordReset(
            @RequestParam(value = "email", required = false) String email,
            @RequestParam(value = "identifier", required = false) String identifier,
            @RequestParam(value = "phone", required = false) String phone,
            @RequestBody(required = false) PasswordResetRequestDTO body,
            Locale locale,
            HttpServletRequest request) {
        String named = body == null ? null : body.effectiveIdentifier();
        if (named == null) {
            named = PasswordResetRequestDTO.builder()
                    .email(email).identifier(identifier).phone(phone).build()
                    .effectiveIdentifier();
        }
        if (named == null) {
            // QA round 29 sweep: an empty 400 said nothing; the identifier is named.
            throw new com.example.hms.exception.FieldBusinessException("identifier", "auth.reset.identifierRequired");
        }
        // QA D802: the account work runs off the request thread, so the answer
        // takes the same time whether or not the identifier names an account.
        authNotification.passwordResetRequests().dispatch(named, locale, clientIp(request));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/reset-password")
    public ResponseEntity<Void> legacyConfirmPasswordReset(@Valid @RequestBody PasswordResetConfirmDTO dto) {
        // QA D2051: a bad, expired or spent link is the service's 400, not a 204.
        authNotification.passwordReset().confirmReset(dto.getToken(), dto.getNewPassword());
        return ResponseEntity.noContent().build();
    }

    // Diagnostic endpoint — restricted to SUPER_ADMIN only (T-15 security hardening)
    @GetMapping("/token/echo")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<Object> echoToken(@RequestHeader(value = "Authorization", required = false) String authz) {
        if (authz == null || !authz.startsWith(BEARER_PREFIX)) {
            return ResponseEntity.badRequest().body(new MessageResponse(MessageUtil.resolve("auth.api.authorizationHeaderInvalid")));
        }
        String token = authz.substring(BEARER_PREFIX.length());
        try {
            boolean valid = jwtTokenProvider.validateToken(token);
            var roles = valid ? jwtTokenProvider.getRolesFromToken(token) : null;
            return ResponseEntity.ok(java.util.Map.of(
                    "valid", valid,
                    "length", token.length(),
                    "roles", roles,
                    "subject", valid ? jwtTokenProvider.getUsernameFromJWT(token) : null));
        } catch (RuntimeException ex) {
            return ResponseEntity.status(400).body(java.util.Map.of(
                    "valid", false,
                    "error", ex.getMessage()));
        }
    }

    // Lightweight connectivity / readiness probe (no DB access beyond basic
    // controller dispatch)
    @GetMapping("/ping")
    public ResponseEntity<Object> ping() {
        return ResponseEntity.ok(new MessageResponse("pong"));
    }

    /**
     * CSRF token bootstrap endpoint.
     *
     * Angular (or any SPA) must call {@code GET /auth/csrf-token} at application
     * startup (before the first mutating request). Spring Security writes the
     * {@code XSRF-TOKEN} cookie on this response. Subsequent POST/PUT/PATCH/DELETE
     * requests must echo the cookie value back via the {@code X-XSRF-TOKEN} header
     * (handled by {@code CsrfInterceptor} on the frontend).
     *
     * The endpoint is publicly accessible (no authentication required) because
     * it must work before login.
     */
    @Operation(
        summary = "CSRF Token Bootstrap",
        description = "Returns an empty 204 response that causes Spring Security to set the XSRF-TOKEN cookie. " +
                      "Call this once at SPA startup before any state-mutating requests.",
        responses = @ApiResponse(responseCode = "204", description = "CSRF cookie issued.")
    )
    @GetMapping("/csrf-token")
    public ResponseEntity<Void> csrfToken(
            HttpServletRequest request,
            HttpServletResponse response) {
        // Accessing the CsrfToken attribute forces Spring Security's
        // CookieCsrfTokenRepository to write the XSRF-TOKEN Set-Cookie header.
        CsrfToken token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
        if (token != null) {
            // Touch the token to ensure the deferred token is loaded and cookie is written.
            token.getToken();
        }
        return ResponseEntity.noContent().build();
    }

    private static String clientIp(HttpServletRequest request) {
        return com.example.hms.security.ClientAddress.of(request);
    }

    @GetMapping("/credentials/me")
    public ResponseEntity<UserCredentialHealthDTO> getCredentialHealthForCurrentUser() {
        UUID userId = resolveCurrentUserId();
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        UserCredentialHealthDTO dto = userCredentialLifecycleService.getCredentialHealth(userId);
        return ResponseEntity.ok(dto);
    }

    /**
     * Rewrites the caller's MFA records, which can disable or delete a verified
     * authenticator: while one is active, that takes the step-up in
     * {@code X-Mfa-Token} (a current code or an unused backup code; 403 with a
     * reason code otherwise), checked in the same transaction as the change.
     */
    @PutMapping("/credentials/mfa")
    public ResponseEntity<List<UserMfaEnrollmentDTO>> updateMfaEnrollments(
            @Valid @RequestBody List<UserMfaEnrollmentRequestDTO> payload,
            @RequestHeader(value = "X-Mfa-Token", required = false) String stepUpCode) {
        UUID userId = resolveCurrentUserId();
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        List<UserMfaEnrollmentDTO> response = userCredentialLifecycleService.upsertOwnMfaEnrollments(
                userId, payload, SecurityContextHolder.getContext().getAuthentication(), stepUpCode);
        return ResponseEntity.ok(response);
    }

    @PutMapping("/credentials/recovery")
    public ResponseEntity<List<UserRecoveryContactDTO>> updateRecoveryContacts(
            @Valid @RequestBody List<UserRecoveryContactRequestDTO> payload) {
        UUID userId = resolveCurrentUserId();
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        List<UserRecoveryContactDTO> response = userCredentialLifecycleService.upsertRecoveryContacts(userId, payload);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/credentials/recovery/{contactId}/send-code")
    public ResponseEntity<java.util.Map<String, String>> sendRecoveryContactVerificationCode(
            @PathVariable UUID contactId,
            @Valid @RequestBody com.example.hms.payload.dto.credential.RecoveryContactConfirmationRequest confirmation) {
        UUID userId = resolveCurrentUserId();
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String contactType = userCredentialLifecycleService.sendRecoveryContactVerificationCode(userId, contactId, confirmation.confirmedContactValue());
        return ResponseEntity.ok(java.util.Map.of("message", MessageUtil.resolve("auth.api.verificationCodeSent"), "contactType", contactType));
    }

    @PostMapping("/credentials/recovery/{contactId}/verify")
    public ResponseEntity<UserRecoveryContactDTO> verifyRecoveryContact(
            @PathVariable UUID contactId,
            @Valid @RequestBody VerifyRecoveryContactRequest request) {
        UUID userId = resolveCurrentUserId();
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        UserRecoveryContactDTO dto = userCredentialLifecycleService.verifyRecoveryContact(
                userId, contactId, request.getCode());
        return ResponseEntity.ok(dto);
    }

    private UUID resolveCurrentUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return null;
        }
        String identifier = authentication.getName();
        if (identifier == null || identifier.isBlank()) {
            return null;
        }
        return userRepository
            .findFirstByUsernameIgnoreCaseOrEmailIgnoreCaseOrPhoneNumber(identifier, identifier, identifier)
            .map(com.example.hms.model.User::getId)
            .orElse(null);
    }

    private void resetSecurityContextToAnonymous() {
        SecurityContextHolder.clearContext();
        var anonymousContext = SecurityContextHolder.createEmptyContext();
        anonymousContext.setAuthentication(new AnonymousAuthenticationToken(
                "anonymousUser",
                "anonymousUser",
                AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        SecurityContextHolder.setContext(anonymousContext);
    }

    // helper methods removed as self-registration is deprecated

    // ── WebSocket ticket (T-37) ──

    /**
     * Issue a single-use, 1-minute ticket for WebSocket handshake authentication.
     * The client passes this as {@code ?ticket=<value>} on the {@code /ws-chat} endpoint
     * instead of sending the JWT as a query parameter. The ticket carries the session's roles
     * and the hospital this request acts at ({@code X-Hospital-Id}), so the socket acts as the
     * session, not as the account.
     */
    @WriteAudited(skip = true, reason = "emits LOGOUT / TOKEN_REFRESH itself, or is a check that mutates nothing")
    @PostMapping("/ws-ticket")
    public ResponseEntity<Map<String, String>> issueWsTicket(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return ResponseEntity.status(401).build();
        }
        // The ticket carries this session (its roles, the hospital this request acts at), never
        // the account: the socket it opens acts exactly as the session does over HTTP.
        java.util.Set<String> sessionRoles =
                com.example.hms.security.ActingHospitalRoles.sessionRolesOf(authentication);
        if (sessionRoles == null || sessionRoles.isEmpty()) {
            return ResponseEntity.status(401).build();
        }
        // null when the request is pinned to no hospital: a super-admin's global view, a patient,
        // or staff at several hospitals naming none (that socket then subscribes to no tracker).
        UUID hospitalId = com.example.hms.security.tenant.ActingScopeResolver.pinnedHospitalIdOf(
                com.example.hms.security.context.HospitalContextHolder.getContextOrEmpty());
        String ticket = wsTicketService.issue(authentication.getName(), sessionRoles, hospitalId);
        return ResponseEntity.ok(Map.of("ticket", ticket));
    }

    /**
     * Session bootstrap — resolves authoritative hospital/permission context from the DB.
     *
     * <p>Replaces client-side JWT claim decoding for hospital_id. The frontend
     * (and mobile apps) should call this once after receiving a valid token so
     * all hospital-context decisions are based on the DB, not the token payload.
     *
     * <p>Side-effect: when {@code authSource == "keycloak"}, updates
     * {@code lastOidcLoginAt} on the user record.
     *
     * @return {@link SessionBootstrapResponseDTO} with identity, roles, and hospital context
     */
    @Operation(
        summary = "Session Bootstrap",
        description = "Returns authoritative session context (roles, hospital, staff/patient profile) "
                    + "from the DB for the currently authenticated principal. "
                    + "Updates lastOidcLoginAt when authSource is 'keycloak'.")
    @ApiResponse(responseCode = "200", description = "Session context resolved",
        content = @Content(schema = @Schema(implementation = SessionBootstrapResponseDTO.class)))
    @ApiResponse(responseCode = "401", description = "Not authenticated")
    // Not a read of a record: the caller's own session. Its patientId is the caller's own patient file.
    @com.example.hms.security.audit.PatientAccessAudited(skip = true)
    @GetMapping("/session/bootstrap")
    @org.springframework.security.access.prepost.PreAuthorize("isAuthenticated()")
    public ResponseEntity<SessionBootstrapResponseDTO> sessionBootstrap(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String username = authentication.getName();
        log.debug("[SESSION-BOOTSTRAP] Resolving session context");
        SessionBootstrapResponseDTO response = authBootstrapService.resolveCurrentSession(username,
                com.example.hms.security.ActingHospitalRoles.sessionRolesOf(authentication));
        // AC-13: a provider user whose token carries no second factor is told
        // so here; every other request answers 403 mfa.enrollment.required.
        ProviderMfaGate gate = providerMfaGate.getIfAvailable();
        response.setMfaEnrollmentRequired(response.isProviderUser()
                && gate != null && !gate.secondFactorPresented(authentication));
        return ResponseEntity.ok(response);
    }

    /* ── Hospital assignment context ── */
    private record HospitalContext(UUID primaryHospitalId, String primaryHospitalName,
                                   List<UUID> hospitalIds) {}

    /**
     * A role the account holds requires a second factor
     * ({@link com.example.hms.security.SecondFactorRule}): all of its roles,
     * whichever one the session was opened with.
     */
    private boolean isMfaRequiredForUser(com.example.hms.model.User user) {
        // QA D5204: every role the account holds, never the role picked for the session.
        return com.example.hms.security.SecondFactorRule.requiredFor(user,
                assignmentRepository.findByUser(user), authProps.mfaRequiredRoles());
    }

    /**
     * Whether a password sign-in must be completed with a second factor: a
     * role the account holds (any of them, not only the one picked) in
     * {@code app.mfa.required-roles} (which must enrol), a provider
     * user (AC-13), or, QA D2182, any account with an active authenticator,
     * whatever its roles: enrolling always means being asked for the code.
     */
    private boolean isChallengedAtSignIn(com.example.hms.model.User user) {
        return isMfaRequiredForUser(user)
                || isProviderUserChallenged(user.getId(), user.getUsername())
                || mfaService.isMfaEnabled(user.getId());
    }

    /** The account holds a live provider assignment, so its login is challenged (AC-13). */
    private boolean isProviderUserChallenged(UUID userId, String username) {
        ProviderMfaGate gate = providerMfaGate.getIfAvailable();
        return gate != null && gate.isProviderUser(userId, username);
    }

    /** A token id as this application mints it: nothing else is compared with the registry. */
    private static final java.util.regex.Pattern TOKEN_ID = java.util.regex.Pattern.compile("[A-Za-z0-9._-]{1,128}");

    /**
     * Whether this refresh ended the support session that stood in its way, going by the value of
     * {@link #SESSION_RESTORE_HEADER}. {@code 1}: the portal was reloaded and holds no support token
     * any more, so the session tracked for the user ends. {@code support-session:<token id>}: the
     * portal dropped the support session of that token, and only that session ends, when it is the
     * one registered for this user (the user comes from the refresh token, never from the header).
     * Anything else, a bare {@code support-session} included, ends nothing: the refresh is refused
     * while a support session is active.
     */
    private boolean endSupportSessionForRefresh(UUID userId, String restoreHeader) {
        if ("1".equals(restoreHeader)) {
            return endTrackedImpersonation(userId, "the portal was reloaded");
        }
        String prefix = SESSION_RESTORE_SUPPORT_SESSION_DROPPED + ":";
        if (restoreHeader == null || !restoreHeader.startsWith(prefix)) {
            return false;
        }
        String droppedTokenId = restoreHeader.substring(prefix.length());
        if (!TOKEN_ID.matcher(droppedTokenId).matches()) {
            return false;
        }
        var service = supportImpersonation.getIfAvailable();
        return service != null && service.endForImpersonatorToken(userId, droppedTokenId,
            com.example.hms.service.SupportImpersonationService.REASON_INTERRUPTED);
    }

    /**
     * Ends the user's tracked impersonation, if any (audited, impersonation
     * token blacklisted, tracker entry removed). {@code false} when there was
     * none or the service is absent (a {@code @WebMvcTest} slice).
     */
    private boolean endTrackedImpersonation(UUID userId, String reason) {
        if (!impersonationSessionTracker.hasActive(userId)) {
            return false;
        }
        var service = supportImpersonation.getIfAvailable();
        return service != null && service.endForImpersonator(userId, reason);
    }

    /**
     * Roadmap row 8 — uniform 410 Gone response for the two legacy
     * issuer endpoints. Adds an RFC 8414 {@code Link: rel="oauth2-issuer"}
     * header pointing at the OIDC discovery document so clients can
     * self-discover the SSO endpoint without operator intervention. The
     * header is only emitted when {@code app.auth.oidc.issuer-uri} is
     * non-empty — local dev runs without OIDC configured still get the
     * runbook copy in the JSON body.
     */
    private ResponseEntity<Object> legacyIssuerGone(String userFacingMessage) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(HttpStatus.GONE);
        String issuer = authProps.oidcIssuerUri();
        if (!issuer.isEmpty()) {
            String discovery = issuer.endsWith("/")
                    ? issuer + ".well-known/openid-configuration"
                    : issuer + "/.well-known/openid-configuration";
            builder = builder.header("Link",
                    "<" + discovery + ">; rel=\"oauth2-issuer\"; type=\"application/json\"");
        }
        return builder.body(new MessageResponse(userFacingMessage));
    }

    /**
     * S-01: writes the refresh token into an HttpOnly cookie so it is not
     * accessible from browser JavaScript. MaxAge is derived from the token's
     * own {@code exp} claim so the cookie expires in lockstep with the JWT.
     */
    private void writeRefreshCookie(HttpServletResponse response, String refreshToken) {
        if (response == null || refreshToken == null || refreshToken.isBlank()) {
            return;
        }
        try {
            long expMs = jwtTokenProvider.getExpiration(refreshToken).getTime();
            long maxAgeMs = Math.max(0L, expMs - System.currentTimeMillis());
            refreshTokenCookieService.write(response, refreshToken, maxAgeMs);
        } catch (Exception ex) {
            log.warn("Failed to set refresh cookie: {}", ex.getMessage());
        }
    }

    /** QA D5204: the hospitals the session's roles are held at, the only ones it may act at. */
    private HospitalContext resolveHospitalContext(UUID userId, List<String> sessionRoles) {
        return resolveHospitalContext(accountAssignments(userId), sessionRoles);
    }

    /** The account's assignments, with their hospital and role, as the session answers read them. */
    private List<com.example.hms.model.UserRoleHospitalAssignment> accountAssignments(UUID userId) {
        return assignmentRepository.findAllDetailedByUserId(userId);
    }

    /** {@link #resolveHospitalContext(UUID, List)} over the account's assignments already read. */
    private HospitalContext resolveHospitalContext(
            List<com.example.hms.model.UserRoleHospitalAssignment> accountAssignments, List<String> sessionRoles) {
        var carried = com.example.hms.security.ActingHospitalRoles.sessionRoles(sessionRoles);
        var assignments = accountAssignments.stream()
                .filter(a -> Boolean.TRUE.equals(a.getActive()) && a.getHospital() != null)
                .filter(a -> com.example.hms.security.ActingHospitalRoles.carries(a, carried))
                .toList();

        List<UUID> ids = assignments.stream()
                .map(a -> a.getHospital().getId())
                .distinct()
                .toList();

        UUID primaryId = ids.isEmpty() ? null : ids.get(0);
        String primaryName = assignments.stream()
                .filter(a -> a.getHospital().getId().equals(primaryId))
                .map(a -> a.getHospital().getName())
                .findFirst()
                .orElse(null);

        return new HospitalContext(primaryId, primaryName, ids.isEmpty() ? null : ids);
    }

}
