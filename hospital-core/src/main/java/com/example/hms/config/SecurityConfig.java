package com.example.hms.config;

import com.example.hms.security.JwtAuthenticationEntryPoint;
import com.example.hms.security.JwtAuthenticationFilter;
import com.example.hms.security.RoleExpansion;
import com.example.hms.security.HospitalUserDetailsService;
import com.example.hms.security.oidc.KeycloakHospitalContextFilter;
import com.example.hms.security.oidc.KeycloakJwtAuthenticationConverter;
import com.example.hms.security.provider.ProviderCallerResolver;
import com.example.hms.security.provider.ProviderConfinementPolicy;
import com.example.hms.security.provider.ProviderFacilityConfinementFilter;
import com.example.hms.security.provider.ProviderMfaGate;
import com.example.hms.security.tenant.ActingScopeResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.mapping.GrantedAuthoritiesMapper;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

import static com.example.hms.config.SecurityConstants.ROLE_DOCTOR;
import static com.example.hms.config.SecurityConstants.ROLE_HOSPITAL_ADMIN;
import static com.example.hms.config.SecurityConstants.ROLE_LAB_SCIENTIST;
import static com.example.hms.config.SecurityConstants.ROLE_LAB_TECHNICIAN;
import static com.example.hms.config.SecurityConstants.ROLE_LAB_MANAGER;
import static com.example.hms.config.SecurityConstants.ROLE_LAB_DIRECTOR;
import static com.example.hms.config.SecurityConstants.ROLE_QUALITY_MANAGER;
import static com.example.hms.config.SecurityConstants.ROLE_MIDWIFE;
import static com.example.hms.config.SecurityConstants.ROLE_NURSE;
import static com.example.hms.config.SecurityConstants.ROLE_PATIENT;
import static com.example.hms.config.SecurityConstants.ROLE_PHARMACIST;
import static com.example.hms.config.SecurityConstants.ROLE_RECEPTIONIST;
import static com.example.hms.config.SecurityConstants.ROLE_ANESTHESIOLOGIST;
import static com.example.hms.config.SecurityConstants.ROLE_PHYSIOTHERAPIST;
import static com.example.hms.config.SecurityConstants.ROLE_RADIOLOGIST;
import static com.example.hms.config.SecurityConstants.ROLE_STAFF;
import static com.example.hms.config.SecurityConstants.ROLE_SUPER_ADMIN;
import static com.example.hms.config.SecurityConstants.ROLE_SURGEON;
import static com.example.hms.config.SecurityConstants.ROLE_IMAGING_TECHNICIAN;
import static com.example.hms.config.SecurityConstants.ROLE_BILLING_SPECIALIST;
import static com.example.hms.config.SecurityConstants.ROLE_ACCOUNTANT;
import static com.example.hms.config.SecurityConstants.ROLE_CLAIMS_REVIEWER;
import static com.example.hms.config.SecurityConstants.ROLE_ADMIN;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private static final Logger SEC_LOG = LoggerFactory.getLogger(SecurityConfig.class);

    // -----------------------------------------------------------------------
    // Path constants — context-path is /api, so Spring Security sees paths
    // *after* the context-path is stripped. All matchers are relative.
    // -----------------------------------------------------------------------
    private static final String API_AUTH_LOGOUT = "/auth/logout";

    private static final String API_FEATURE_FLAGS = "/feature-flags";
    private static final String API_FEATURE_FLAGS_PATTERN = API_FEATURE_FLAGS + "/**";

    private static final String API_PATIENTS = "/patients";
    private static final String API_PATIENTS_PATTERN = API_PATIENTS + "/**";

    private static final String API_PATIENT_VITALS = "/patients/*/vitals";
    private static final String API_PATIENT_VITALS_PATTERN = API_PATIENT_VITALS + "/**";
    /**
     * E9 #67 (D5) — the clinical sub-resources of a patient. Matched ahead of
     * the /patients/** blanket so HOSPITAL_ADMIN keeps the demographics the
     * blanket admits and none of these; the controller annotations stay the
     * precise gate per surface.
     */
    static final String[] API_PATIENT_CHART_PATTERNS = {
        "/patients/*/allergies", "/patients/*/allergies/**",
        "/patients/*/diagnoses", "/patients/*/diagnoses/**",
        "/patients/*/chart-updates", "/patients/*/chart-updates/**",
        "/patients/*/storyboard", "/patients/*/chart-review",
        "/patients/*/lab-results", "/patients/*/lab-results/**",
        "/patients/*/medications", "/patients/*/medications/**",
        "/patients/*/micro-cultures", "/patients/*/micro-cultures/**",
        "/patients/*/fhir-record",
        "/patients/*/growth-chart", "/patients/*/growth-chart/**",
        "/patients/*/intake-output", "/patients/*/intake-output/**"
    };

    /**
     * QA D1224 (round 24): the roles that pass the edge on a WRITE (PUT, PATCH,
     * DELETE) of a chart sub-resource. The clinicians who chart; each
     * controller's {@code @PreAuthorize} is the precise gate.
     */
    static final String[] CHART_WRITE_AUTHORITIES = {
        ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE, ROLE_PHARMACIST
    };

    /** QA D1224: the patient photo (its own WRITE_ROLES, not the whole-patient delete). */
    static final String API_PATIENT_PHOTO = "/patients/*/photo";

    /**
     * E8 #52 — the patient's own sharing opt-out: the one /patients/* surface a
     * PATIENT reaches. Matched per verb ahead of the chart patterns and the
     * /patients/** blanket, which lists no patient role (see the block below and
     * RecordAccessController.OPT_OUT_ROLES / OPT_OUT_REVOKE_ROLES).
     */
    static final String API_PATIENT_OPT_OUT = "/patients/*/record-sharing/opt-out";
    /**
     * E8 #52 — a hospital's record-access posture. Its controller admits
     * HOSPITAL_ADMIN on PUT (the admin's own legal escape hatch to
     * EXPLICIT_CONSENT) and QUALITY_MANAGER on GET, but the /hospitals/**
     * matchers below say SUPER_ADMIN-only on PUT and no quality manager on GET,
     * so both were 403 at the edge while every slice test passed — the #654
     * class on the endpoint next door. The controller still pins a hospital
     * admin to the hospital they are acting in.
     */
    static final String API_HOSPITAL_POSTURE = "/hospitals/*/record-access-posture";

    /** V317: a hospital's PACS connection; same admins as the posture, controller narrows further. */
    static final String API_HOSPITAL_PACS_SETTINGS = "/hospitals/*/pacs-settings";

    /** V346 (policy rule 3): a hospital's imaging reporting settings; the same admins as the PACS connection. */
    static final String API_HOSPITAL_IMAGING_REPORTING_SETTINGS = "/hospitals/*/imaging-reporting-settings";

    /** V363 (QA r70, C5): a hospital's critical-result escalation steps; the same admins as the settings above. */
    static final String API_HOSPITAL_CRITICAL_RESULT_ESCALATION = "/hospitals/*/critical-result-escalation";

    /**
     * Policy 2026-11-20 (V347): a hospital's adolescent confidentiality age. As the posture: its
     * controller admits HOSPITAL_ADMIN on PUT and QUALITY_MANAGER on GET, which the /hospitals/**
     * matchers below would refuse at the edge. The controller pins a hospital admin to the hospital
     * they are acting in.
     */
    static final String API_HOSPITAL_ADOLESCENT_AGE = "/hospitals/*/adolescent-confidentiality-age";

    /**
     * V356 (owner direction 2026-11-21): a hospital's clinical rules and their sign-off. Read by the admins and
     * the staff who see a « provisoire » label (HospitalClinicalRulesController.READ_ROLES), written by the admins;
     * the /hospitals/** matchers below would refuse both at the edge. The controller pins the request to the
     * hospital it acts at.
     */
    static final String API_HOSPITAL_CLINICAL_RULES = "/hospitals/*/clinical-rules";

    /**
     * The HAPI FHIR servlet ({@code FhirConfig}, mounted at {@code /fhir/*}).
     * It answers with the whole chart — Encounter, Condition,
     * MedicationRequest, Immunization, Observation, DiagnosticReport,
     * DocumentReference — so a READ admits the roles that read the chart
     * elsewhere: {@code EncounterController.ENCOUNTER_LIST_ROLES}
     * ({@code SecurityConfigFhirMatcherTest} keeps the two equal).
     *
     * <p>Until these matchers existed {@code /fhir/**} fell through to
     * {@code anyRequest().authenticated()}, so a patient's mobile-app bearer
     * token, a receptionist or a billing clerk reached every provider.
     *
     * <p>What this does NOT do: a path matcher sees the union of the caller's
     * authorities across every hospital they work at, so a DOCTOR at A who is
     * a RECEPTIONIST at B passes while acting at B; and it says nothing about
     * which hospital's rows an admitted caller sees. Both belong to the FHIR
     * tenant boundary, which must bind the request to one hospital AND check
     * the role held there.
     *
     * <p>No machine role is admitted. {@code ROLE_FHIR_CLIENT} (named by
     * {@code IdleSessionGate}) is refused because nothing can grant it today:
     * no migration, realm role or service-account client provisions it. It
     * comes back with a real way to provision it. (The Keycloak converter
     * reads realm roles only, so a client role named {@code fhir_client}
     * could not grant it either.)
     *
     * <p>{@code ROLE_PHYSICIAN} and {@code ROLE_SURGEON} are named on top, and
     * are now redundant, not required: {@code RoleExpansion} grants them
     * {@code ROLE_DOCTOR} on both auth paths ({@code JwtTokenProvider} and
     * {@code KeycloakJwtAuthenticationConverter}). They were added while the
     * Keycloak converter did not expand; removing them is a later cleanup.
     */
    static final String[] FHIR_READER_AUTHORITIES = {
        ROLE_DOCTOR, RoleExpansion.ROLE_PHYSICIAN, ROLE_SURGEON, ROLE_NURSE, ROLE_MIDWIFE,
        ROLE_RADIOLOGIST, ROLE_ANESTHESIOLOGIST, ROLE_PHYSIOTHERAPIST, ROLE_SUPER_ADMIN
    };

    /**
     * FHIR writes (PUT Patient / Encounter / Observation, the conditional
     * POST Patient — all behind {@code app.fhir.write.enabled}) and every
     * other method that is not a read. The write services check only the
     * tenant, so the role gate is here: the charting clinicians, without the
     * consulting clinicians, who read the chart and write only within their
     * own specialty surface ({@code CONSULTING_CLINICIANS_AUTHORITIES}).
     */
    static final String[] FHIR_WRITER_AUTHORITIES = {
        ROLE_DOCTOR, RoleExpansion.ROLE_PHYSICIAN, ROLE_SURGEON, ROLE_NURSE, ROLE_MIDWIFE, ROLE_SUPER_ADMIN
    };

    /**
     * {@code $export} (system and Patient level) is a POST, and its service
     * ({@code FhirBulkExportService.requireBulkExportRole}) and the status
     * controller admit SUPER_ADMIN and HOSPITAL_ADMIN. The matcher carries the
     * same pair, ahead of the other {@code /fhir/**} matchers, so the hospital
     * admin keeps the export and gains no clinical read.
     */
    static final String[] FHIR_BULK_EXPORT_PATHS = {"/fhir/$export", "/fhir/Patient/$export"};

    private static final String API_REGISTRATIONS = "/registrations";
    private static final String API_REGISTRATIONS_PATTERN = API_REGISTRATIONS + "/**";

    private static final String API_LAB_ORDERS = "/lab-orders";
    private static final String API_LAB_ORDERS_PATTERN = API_LAB_ORDERS + "/**";

    private static final String API_LAB_TEST_DEFINITIONS = "/lab-test-definitions";
    private static final String API_LAB_TEST_DEFINITIONS_PATTERN = API_LAB_TEST_DEFINITIONS + "/**";

    private static final String API_LAB_RESULTS = "/lab-results";
    private static final String API_LAB_RESULTS_PATTERN = API_LAB_RESULTS + "/**";

    private static final String API_LAB_SPECIMENS = "/lab-specimens";
    private static final String API_LAB_SPECIMENS_PATTERN = API_LAB_SPECIMENS + "/**";

    private static final String API_LAB_QC_EVENTS = "/lab-qc-events";
    private static final String API_LAB_QC_EVENTS_PATTERN = API_LAB_QC_EVENTS + "/**";

    private static final String API_LAB_REFLEX_RULES = "/lab-reflex-rules";
    private static final String API_LAB_REFLEX_RULES_PATTERN = API_LAB_REFLEX_RULES + "/**";

    private static final String API_LAB_HL7 = "/lab/hl7";
    private static final String API_LAB_HL7_PATTERN = API_LAB_HL7 + "/**";

    private static final String API_LAB_INSTRUMENT_OUTBOX = "/lab-instrument-outbox";
    private static final String API_LAB_INSTRUMENT_OUTBOX_PATTERN = API_LAB_INSTRUMENT_OUTBOX + "/**";

    private static final String API_NURSE = "/nurse";
    private static final String API_NURSE_PATTERN = API_NURSE + "/**";

    private static final String API_ME_PATIENT_PATTERN = "/me/patient/**";

    private static final String API_STAFF = "/staff";
    private static final String API_STAFF_PATTERN = API_STAFF + "/**";

    private static final String API_HOSPITALS = "/hospitals";
    private static final String API_HOSPITALS_PATTERN = API_HOSPITALS + "/**";

    // Extracted to avoid duplicated string literals (Sonar S1192).
    // Follows Pattern 5 of docs/SonarQubeInstructions.md.
    private static final String API_DEPARTMENTS = "/departments";
    private static final String API_DEPARTMENTS_PATTERN = API_DEPARTMENTS + "/**";

    private static final String API_BILLING_INVOICES = "/billing-invoices";
    private static final String API_BILLING_INVOICES_PATTERN = API_BILLING_INVOICES + "/**";

    private static final String API_INVOICE_ITEMS = "/invoice-items";
    private static final String API_INVOICE_ITEMS_PATTERN = API_INVOICE_ITEMS + "/**";

    private final HospitalUserDetailsService userDetailsService;
    private final JwtAuthenticationEntryPoint unauthorizedHandler;
    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    /**
     * Optional Keycloak resource-server beans (S-03 phase 1). Present only when
     * {@code app.auth.oidc.issuer-uri} is set (see {@code OidcResourceServerConfig}).
     * When absent, the resource-server stack is not wired into the filter chain
     * and behaviour is identical to the pre-S-03 baseline.
     */
    private final ObjectProvider<JwtDecoder> oidcJwtDecoderProvider;
    private final ObjectProvider<BearerTokenResolver> oidcBearerTokenResolverProvider;
    private final KeycloakJwtAuthenticationConverter oidcJwtAuthenticationConverter;
    private final ObjectProvider<KeycloakHospitalContextFilter> oidcHospitalContextFilterProvider;

    /**
     * ObjectProvider on purpose (the PR #536 lesson): the API-key filter is
     * constructed here, not component-scanned, and in a {@code @WebMvcTest}
     * slice with no ApiKeyService bean it degrades to a no-op instead of
     * breaking every controller slice.
     */
    private final ObjectProvider<com.example.hms.service.apikey.ApiKeyService> apiKeyServiceProvider;

    /**
     * Provider confinement (provider plan §6.4). ObjectProvider for the same
     * reason as above: in a {@code @WebMvcTest} slice there is no policy bean
     * and the filter passes every request through.
     */
    private final ObjectProvider<ProviderConfinementPolicy> providerConfinementPolicyProvider;
    private final ObjectProvider<ProviderCallerResolver> providerCallerResolverProvider;
    private final ObjectProvider<ActingScopeResolver> actingScopeResolverProvider;
    /** The provider MFA gate (AC-13), carried by the confinement filter; same slice reason. */
    private final ObjectProvider<ProviderMfaGate> providerMfaGateProvider;

    /**
     * Shared secret that authorizes a Prometheus scrape of {@code /actuator/prometheus}.
     *
     * <p>Blank (the default) means the endpoint is closed to everyone — which is the correct
     * production posture here, because Railway publishes the management port on the same public
     * hostname as the API and metrics carry the whole endpoint inventory. Prod/dev export metrics
     * by push instead (OTEL Java agent -> Grafana Cloud OTLP gateway).
     *
     * <p>Set {@code METRICS_SCRAPE_TOKEN} only where something must genuinely pull, e.g. the local
     * docker-compose Alloy collector or a Grafana Cloud hosted-Prometheus scrape job.
     */
    @Value("${app.observability.metrics.scrape-token:}")
    private String metricsScrapeToken;

    @Value("${app.cors.allowed-origins:http://localhost:4200}")
    private String allowedOrigins;

    /**
     * CDS Hooks sandbox + SMART App Launcher origins. Honored when
     * {@code app.cors.cds-hooks-sandbox.enabled=true} (default).
     * Per the CDS Hooks 1.0 spec the discovery endpoint
     * ({@code GET /cds-services}) must be reachable from the
     * partner EHR's browser context; explicit allowlisting these
     * origins lets the Cerner + Epic + SMART App Launcher
     * validation pages probe HMS without `*` wildcarding.
     *
     * <p>Override with {@code APP_CORS_CDS_HOOKS_SANDBOX_ORIGINS}
     * to add private validation environments. Leave the default
     * intact in production — these are public testing sandboxes
     * and they do not carry PHI.
     */
    @Value("${app.cors.cds-hooks-sandbox.enabled:true}")
    private boolean cdsHooksSandboxOriginsEnabled;

    @Value("${app.cors.cds-hooks-sandbox.origins:"
        + "https://fhir.epic.com,"
        + "https://*.epic.com,"
        + "https://fhir-ehr-code.cerner.com,"
        + "https://sandbox.cerner.com,"
        + "https://*.cerner.com,"
        + "https://launcher.smarthealthit.org,"
        + "https://*.smarthealthit.org}")
    private String cdsHooksSandboxOrigins;

    // ===== Shared beans =====

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public DaoAuthenticationProvider authenticationProvider() {
        // Spring Security 7: the UserDetailsService is a constructor argument.
        var provider = new DaoAuthenticationProvider(userDetailsService::loadForPasswordLogin);
        provider.setPasswordEncoder(passwordEncoder());
        provider.setAuthoritiesMapper(authoritiesMapper());
        checkPasswordBeforeAccountStatus(provider);
        return provider;
    }

    /**
     * QA D168: by default the provider checks enabled/locked BEFORE the password, so
     * "account inactive" answered a wrong password too and told anyone that the
     * username exists and is inactive. The status is checked only once the password
     * matched; a wrong password is a plain bad-credentials answer for every account.
     */
    static void checkPasswordBeforeAccountStatus(DaoAuthenticationProvider provider) {
        provider.setPreAuthenticationChecks(user -> { });
        provider.setPostAuthenticationChecks(
            new org.springframework.security.authentication.AccountStatusUserDetailsChecker());
    }

    /**
     * E9 #67 (D6): the password-login path widens a super-admin and a
     * doctor-like role through {@link RoleExpansion}, the same rule the JWT
     * path applies per request. This used to carry a fourteen-role list of
     * its own against the JWT path's seven; the login role picker showed the
     * difference. Authorization and tenant isolation are still enforced at
     * the service layer.
     */
    @Bean
    public GrantedAuthoritiesMapper authoritiesMapper() {
        return RoleExpansion.authoritiesMapper();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration cfg) {
        return cfg.getAuthenticationManager();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        var cfg = new CorsConfiguration();

        // Build origin patterns from env-driven property + local defaults
        var patterns = new java.util.ArrayList<>(List.of(
                "http://localhost:*",
                "http://127.0.0.1:*",
                "https://e-keneya.com",        // prod portal — the apex is NOT matched by the wildcard below
                "https://*.e-keneya.com"       // deployed portals + patient app (dev/prod)
        ));
        if (allowedOrigins != null && !allowedOrigins.isBlank()) {
            for (String origin : allowedOrigins.split(",")) {
                String trimmed = origin.trim();
                if (!trimmed.isEmpty() && !patterns.contains(trimmed)) {
                    patterns.add(trimmed);
                }
            }
        }

        // CDS Hooks sandbox + SMART App Launcher origins (roadmap row 27).
        // Discovery is public per the spec; explicit allowlisting lets the
        // partner sandbox UIs probe HMS without `*` wildcarding.
        if (cdsHooksSandboxOriginsEnabled
            && cdsHooksSandboxOrigins != null
            && !cdsHooksSandboxOrigins.isBlank()) {
            for (String origin : cdsHooksSandboxOrigins.split(",")) {
                String trimmed = origin.trim();
                if (!trimmed.isEmpty() && !patterns.contains(trimmed)) {
                    patterns.add(trimmed);
                }
            }
        }

        cfg.setAllowedOriginPatterns(patterns);
        // TRACE is intentionally excluded (should be denied/disabled)
        cfg.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "HEAD"));
        cfg.setAllowedHeaders(List.of("*"));
        // QA D1009: the browser keeps the document name the server gives.
        cfg.setExposedHeaders(List.of("Authorization", "Content-Type", "Content-Disposition", "X-Records-Withheld",
            "X-Patient-Search"));
        cfg.setAllowCredentials(true);
        cfg.setMaxAge(3600L);

        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cfg);
        return source;
    }

    /**
     * Authorizes {@code GET /actuator/prometheus} against the configured scrape token.
     *
     * <p>Deliberately an {@link AuthorizationManager} rather than a servlet {@code Filter}: adding a
     * filter bean with dependencies to this context breaks every {@code @WebMvcTest} controller
     * slice, which has already cost this codebase a 257-failure run (PR #536).
     *
     * <p>The token may arrive as {@code Authorization: Bearer <token>} (what Prometheus, Alloy and
     * Grafana Cloud all emit natively) or as {@code X-Metrics-Token}. Comparison is constant-time so
     * the endpoint cannot be used as a timing oracle for the token.
     */
    private AuthorizationManager<RequestAuthorizationContext> metricsScrapeAuthorization() {
        return (authentication, context) -> {
            if (metricsScrapeToken == null || metricsScrapeToken.isBlank()) {
                return new AuthorizationDecision(false);
            }
            // Trim the configured value as well as the presented one. Railway's UI happily
            // stores a trailing newline on a pasted secret, and an untrimmed comparison would
            // then reject every correct scrape with a 403 nothing in the logs explains.
            byte[] expected = metricsScrapeToken.trim().getBytes(StandardCharsets.UTF_8);
            for (String presented : presentedScrapeTokens(context.getRequest())) {
                if (MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8), expected)) {
                    return new AuthorizationDecision(true);
                }
            }
            return new AuthorizationDecision(false);
        };
    }

    /**
     * Extracts the presented scrape credentials, most specific first.
     *
     * <p>Returns every candidate rather than the first one found. A scraper behind a proxy that
     * injects its own {@code Authorization: Bearer <jwt>} would otherwise have that unrelated JWT
     * shadow a perfectly good {@code X-Metrics-Token}, and the scrape would 403 for a reason
     * nothing in the logs explains.
     */
    private static List<String> presentedScrapeTokens(HttpServletRequest request) {
        List<String> candidates = new ArrayList<>(2);

        String headerToken = request.getHeader("X-Metrics-Token");
        if (headerToken != null && !headerToken.isBlank()) {
            candidates.add(headerToken.trim());
        }

        String authorization = request.getHeader("Authorization");
        if (authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String bearer = authorization.substring(7).trim();
            if (!bearer.isEmpty()) {
                candidates.add(bearer);
            }
        }
        return candidates;
    }

    @Bean
    @Order(1)
    @SuppressWarnings({"java:S3330", "java:S4502"})
    // S3330: XSRF-TOKEN cookie intentionally lacks HttpOnly so Angular can read it when CSRF is enabled.
    // S4502: CSRF is enabled by default, but selectively ignored for preflight and specific public bootstrap endpoint.
    public SecurityFilterChain apiSecurity(HttpSecurity http) {

        var csrfTokenRepo = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrfTokenRepo.setCookiePath("/");

        var csrfRequestHandler = new CsrfTokenRequestAttributeHandler();

        http
            .securityMatcher("/**")
            .cors(c -> {})
            .csrf(csrf -> csrf
                .csrfTokenRepository(csrfTokenRepo)
                .csrfTokenRequestHandler(csrfRequestHandler)
                // Keep CSRF enabled for browser-cookie flows; ignore only what is necessary.
                .ignoringRequestMatchers(
                    // CORS preflight (no cookies should mutate state anyway)
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.OPTIONS, "/**"),
                    // Public auth endpoints return JWTs — no cookie session to protect.
                    // The patient-mobile-app (React/fetch) does not use the XSRF-TOKEN
                    // dance, so these must be CSRF-exempt.
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/auth/login"),
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/auth/register"),
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/auth/bootstrap-signup"),
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/auth/token/refresh"),
                    // Logout from the native apps (Bearer + body refresh token, no
                    // XSRF dance). A forged cross-site logout cannot carry the
                    // SameSite=Strict refresh cookie, so it revokes nothing.
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, API_AUTH_LOGOUT),
                    // MFA login step: authenticated by the one-time mfaToken in
                    // the body, never by a cookie session.
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/auth/mfa/verify"),
                    // Change own password and the push-device registry: the
                    // access token is read ONLY from the Authorization header
                    // (JwtAuthenticationFilter.getJwtFromRequest, and the OIDC
                    // resolver's default header-only delegate), never from a
                    // cookie, so a cross-site request cannot carry credentials
                    // and CSRF has nothing to protect. The native apps send no
                    // XSRF header, which made these unreachable for them.
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/auth/me/change-password"),
                    // The WebSocket ticket exchange: same header-only bearer
                    // auth, mints no cookie and changes no state. A stale
                    // XSRF cookie after login rotation made it answer 403
                    // (QA D35), leaving every socket unauthenticated.
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/auth/ws-ticket"),
                    PathPatternRequestMatcher.withDefaults().matcher("/me/push-devices/**"),
                    PathPatternRequestMatcher.withDefaults().matcher("/auth/password/**"),
                    // Anonymous legacy recovery: like /auth/password/**, these use
                    // a one-time reset token, never a cookie-authenticated session.
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/auth/request-reset"),
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/auth/reset-password"),
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/auth/resend-verification"),
                    // SockJS handshake & transport (xhr_send, xhr_streaming are POSTs
                    // that bypass Angular's HttpClient and therefore carry no XSRF token)
                    PathPatternRequestMatcher.withDefaults().matcher("/ws-chat/**"),
                    // REST chat endpoints
                    PathPatternRequestMatcher.withDefaults().matcher("/chat/**"),
                    // Patient portal self-service (native mobile apps use Bearer JWT,
                    // not browser cookies, so CSRF protection is unnecessary)
                    PathPatternRequestMatcher.withDefaults().matcher(API_ME_PATIENT_PATTERN),
                    PathPatternRequestMatcher.withDefaults().matcher("/me/notifications/**"),
                    PathPatternRequestMatcher.withDefaults().matcher("/notifications/**"),
                    PathPatternRequestMatcher.withDefaults().matcher("/me/chat/**"),
                    // File uploads from mobile apps (multipart — no XSRF token)
                    PathPatternRequestMatcher.withDefaults().matcher("/files/**"),
                    // Appointment booking from mobile apps (Bearer JWT, no cookies)
                    PathPatternRequestMatcher.withDefaults().matcher("/appointments/**"),
                    // Partner pharmacy SMS webhook (T-55) — shared-secret header auth, no cookies
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/webhooks/partner-sms"),
                    // Orange SMS delivery receipts (QA D4712) — a token in the registered URL, no cookies
                    PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST,
                        "/webhooks/orange-sms/delivery-receipts/*"),
                    // FHIR R4 endpoints — server-to-server clients (OpenMRS/DHIS2/HIE)
                    // authenticate via Bearer JWT, not browser cookies.
                    PathPatternRequestMatcher.withDefaults().matcher("/fhir/**"),
                    // CDS Hooks invocations — server-to-server callers post JSON
                    // with Bearer JWT.
                    PathPatternRequestMatcher.withDefaults().matcher("/cds-services/**")
                )
            )
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint(unauthorizedHandler)
                .accessDeniedHandler(new com.example.hms.security.JsonAccessDeniedHandler())
            )
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth

                // Hard deny TRACE everywhere
                .requestMatchers(HttpMethod.TRACE, "/**").denyAll()

                // Preflight
                .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()

                // -------------------- Auth / Tokens --------------------
                // Credential / token endpoints require authentication
                .requestMatchers("/auth/credentials/**").authenticated()
                // Refresh is public (access token may be expired)
                .requestMatchers(HttpMethod.POST, "/auth/token/refresh").permitAll()
                .requestMatchers("/auth/token/**").authenticated()
                // Logout is public: an idle client's access token has expired
                // by the time it signs out, and it must still be able to hand
                // back its refresh token for revocation. The endpoint only ever
                // revokes the tokens presented to it (AuthController.logout).
                .requestMatchers(HttpMethod.POST, API_AUTH_LOGOUT).permitAll()
                .requestMatchers(API_AUTH_LOGOUT).authenticated()
                .requestMatchers("/auth/verify-password").authenticated()
                .requestMatchers("/auth/session/lock", "/auth/session/unlock").authenticated()
                .requestMatchers("/auth/me/**").authenticated()
                .requestMatchers("/auth/session/bootstrap").authenticated()

                // Public auth endpoints (login, register, csrf-token bootstrap, etc.)
                .requestMatchers("/auth/csrf-token").permitAll()
                .requestMatchers("/auth/bootstrap-signup").permitAll()
                .requestMatchers("/auth/**").permitAll()

                // -------------------- Swagger / OpenAPI --------------------
                .requestMatchers("/swagger-ui/**", "/v3/api-docs/**", "/api-docs/**").permitAll()

                // -------------------- Public / Health --------------------
                .requestMatchers("/error").permitAll()
                .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                // Metrics scrape is NOT public: the series expose the full URI inventory,
                // JVM/DB internals and business counters. Production ships metrics by PUSH
                // (OTEL agent -> Grafana Cloud OTLP), so this endpoint stays closed unless a
                // scrape token is configured. See docs/GRAFANA_CLOUD_SETUP.md.
                .requestMatchers("/actuator/prometheus").access(metricsScrapeAuthorization())
                // Default-deny for the rest of the actuator surface. Without this, anything
                // added to management.endpoints.web.exposure.include falls through to
                // anyRequest().authenticated() and is readable by ANY valid token, including
                // a patient app's — which is exactly how /actuator/metrics came to expose the
                // URI inventory and business counters. Exposing a new endpoint should be a
                // deliberate act, not an accidental one.
                .requestMatchers("/actuator/**").hasAuthority(ROLE_SUPER_ADMIN)
                .requestMatchers("/.well-known/jwks.json").permitAll()
                // FHIR conformance discovery — public per HL7 FHIR R4 spec
                // (clients query /fhir/metadata before authenticating)
                .requestMatchers(HttpMethod.GET, "/fhir/metadata").permitAll()
                // SMART-on-FHIR App Launch 1.0 discovery — public per spec.
                .requestMatchers(HttpMethod.GET, "/fhir/.well-known/smart-configuration").permitAll()
                // Everything else on the FHIR servlet, first match wins:
                // $export (its own admin pair), then reads — GET, and the
                // POST form of a search — for the chart readers, then every
                // other method for the charting clinicians only.
                .requestMatchers(HttpMethod.POST, FHIR_BULK_EXPORT_PATHS)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN)
                .requestMatchers(HttpMethod.GET, "/fhir/**").hasAnyAuthority(FHIR_READER_AUTHORITIES)
                .requestMatchers(HttpMethod.POST, "/fhir/*/_search").hasAnyAuthority(FHIR_READER_AUTHORITIES)
                .requestMatchers("/fhir/**").hasAnyAuthority(FHIR_WRITER_AUTHORITIES)
                // CDS Hooks discovery — public per HL7 CDS Hooks 1.0 spec
                // (decision-support clients enumerate services before auth).
                .requestMatchers(HttpMethod.GET, "/cds-services").permitAll()
                // Partner pharmacy SMS webhook — authenticated inside the controller
                // via the X-HMS-Partner-Signature shared-secret header (T-55).
                .requestMatchers(HttpMethod.POST, "/webhooks/partner-sms").permitAll()
                // Orange SMS delivery receipts (QA D4712) — authenticated inside the
                // controller by the token in the URL registered with Orange.
                .requestMatchers(HttpMethod.POST, "/webhooks/orange-sms/delivery-receipts/*").permitAll()

                // Third-party partner surface (Tier 2 item 45): authenticated by
                // ApiKeyAuthenticationFilter from the X-API-Key header. The
                // authority exists ONLY on a verified key — no staff token
                // carries it, so a JWT cannot reach /partner/**.
                .requestMatchers("/partner/**")
                    .hasAuthority(com.example.hms.security.ApiKeyAuthenticationFilter.ROLE_PARTNER_API)

                // Feature flags
                .requestMatchers(HttpMethod.PUT, API_FEATURE_FLAGS, API_FEATURE_FLAGS_PATTERN).hasAuthority(ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.DELETE, API_FEATURE_FLAGS, API_FEATURE_FLAGS_PATTERN).hasAuthority(ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.GET, API_FEATURE_FLAGS, API_FEATURE_FLAGS_PATTERN).permitAll()

                // Phone-first registration: SMS OTP verification shares the
                // registration role set (see PhoneVerificationController).
                .requestMatchers("/patients/phone-verification", "/patients/phone-verification/**")
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_NURSE, ROLE_MIDWIFE, ROLE_SUPER_ADMIN)

                // ---------------- Patient sharing opt-out (E8 #52) ----------------
                // One verb per line, so nothing depends on which line comes first.
                // GET and POST carry RecordAccessController.OPT_OUT_ROLES; DELETE
                // carries OPT_OUT_REVOKE_ROLES — revoking re-opens the record to
                // other hospitals, so it stays with the patient and the two admin
                // roles the blanket DELETE /patients/** already names. Verbs with no
                // handler fall to the blanket like every other /patients route. A
                // single path, not a prefix: a patient is still refused every other
                // chart route. The service's tenant reach is tasklist debt (E8 #49).
                .requestMatchers(HttpMethod.GET, API_PATIENT_OPT_OUT)
                .hasAnyAuthority(ROLE_PATIENT, ROLE_RECEPTIONIST, ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.POST, API_PATIENT_OPT_OUT)
                .hasAnyAuthority(ROLE_PATIENT, ROLE_RECEPTIONIST, ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.DELETE, API_PATIENT_OPT_OUT)
                .hasAnyAuthority(ROLE_PATIENT, ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)

                // -------------------- Patient chart (E9 #67, D5) --------------------
                // First match wins: the chart sub-resources sit ahead of the
                // /patients/** blanket below, which HOSPITAL_ADMIN and ADMIN keep
                // for demographics. Same list as the blanket minus those two.
                .requestMatchers(HttpMethod.GET, API_PATIENT_CHART_PATTERNS)
                .hasAnyAuthority(ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE,
                        ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER,
                        ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER, ROLE_PHARMACIST,
                        ROLE_RADIOLOGIST, ROLE_ANESTHESIOLOGIST, ROLE_PHYSIOTHERAPIST, ROLE_SUPER_ADMIN)

                // QA D1224 (round 24): the WRITES on a chart sub-resource reach
                // their own @PreAuthorize. The blanket DELETE /patients/** below
                // (HOSPITAL_ADMIN, SUPER_ADMIN - deleting a whole patient) refused
                // every clinician deactivating an allergy or removing a diagnosis
                // with a reason, and PUT /patients/** refused the pharmacist the
                // allergy edit its annotation admits. The clinical roles pass the
                // edge; the controller annotation decides per surface, and
                // PreAuthorizeMatcherPairingTest holds every pair. Whole-patient
                // deletion is not a chart sub-resource and stays admin-only.
                .requestMatchers(HttpMethod.DELETE, API_PATIENT_CHART_PATTERNS)
                .hasAnyAuthority(CHART_WRITE_AUTHORITIES)
                .requestMatchers(HttpMethod.PUT, API_PATIENT_CHART_PATTERNS)
                .hasAnyAuthority(CHART_WRITE_AUTHORITIES)
                .requestMatchers(HttpMethod.PATCH, API_PATIENT_CHART_PATTERNS)
                .hasAnyAuthority(CHART_WRITE_AUTHORITIES)
                // QA D1224 class: removing the photo is the photo controller's
                // WRITE_ROLES (who uploads a photo also replaces or removes it),
                // not the whole-patient delete rule.
                .requestMatchers(HttpMethod.DELETE, API_PATIENT_PHOTO)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_NURSE, ROLE_MIDWIFE, ROLE_DOCTOR,
                        ROLE_SUPER_ADMIN)

                // -------------------- Patients --------------------
                // PHARMACIST: the shared patient picker (/patients/search, /patients/lookup)
                // backs pharmacist-reachable pages such as /medication-history.
                // ROLE_ADMIN is the organisation's administrator and reads no
                // patient here (platform admin rules 2026-11-20, rule 1b; it
                // supersedes role audit decision C1 of 2026-08-23).
                // RADIOLOGIST and PHYSIOTHERAPIST join PHARMACIST for the same
                // reason: the shared patient picker lives under /patients/**,
                // and their pages embed it (/imaging, /treatment-plans). The
                // matcher rejected the picker call, so both pages had a dead
                // search box — 2026-08-23 role audit, D4. Chart list/detail
                // stays narrower at the controller.
                // QA D92: the invoice form picks its patient with the shared
                // picker, so the two billing roles reach the picker's two
                // reads, and only those; the rest of /patients stays closed to them.
                .requestMatchers(HttpMethod.POST, API_PATIENTS + "/national-unique-id/search",
                    API_PATIENTS + "/national-health-code/search")
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE,
                    ROLE_LAB_SCIENTIST, ROLE_PHARMACIST, ROLE_RADIOLOGIST, ROLE_PHYSIOTHERAPIST,
                    ROLE_SUPER_ADMIN, ROLE_BILLING_SPECIALIST, ROLE_ACCOUNTANT)
                .requestMatchers(HttpMethod.POST, API_PATIENTS + "/national-unique-id/check",
                    API_PATIENTS + "/national-unique-id/*/reveal",
                    // The national health code: the same two reads, for the same identity editors.
                    API_PATIENTS + "/national-health-code/check",
                    API_PATIENTS + "/national-health-code/*/reveal")
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE, ROLE_SUPER_ADMIN)
                // The picker's two reads are POSTs whose identifiers travel in the
                // body; this is the same role set the GET matcher had.
                .requestMatchers(HttpMethod.POST, API_PATIENTS + "/search", API_PATIENTS + "/lookup")
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE,
                        ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER,
                        ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER, ROLE_PHARMACIST,
                        ROLE_RADIOLOGIST, ROLE_ANESTHESIOLOGIST, ROLE_PHYSIOTHERAPIST, ROLE_SUPER_ADMIN,
                        ROLE_BILLING_SPECIALIST, ROLE_ACCOUNTANT)
                // QA D4223 (round 81): who pays for a patient is read by the cashier and the accountant too (who
                // to bill, who an invoice may be mailed to), in their own hospital; the rest of GET /patients/**
                // stays closed to them. Mirrors PatientGuarantorController.READ_ROLES; the writes keep their gate.
                .requestMatchers(HttpMethod.GET, API_PATIENTS + "/*/guarantors")
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_NURSE, ROLE_DOCTOR, ROLE_MIDWIFE,
                    ROLE_BILLING_SPECIALIST, ROLE_ACCOUNTANT)
                .requestMatchers(HttpMethod.GET, API_PATIENTS, API_PATIENTS_PATTERN)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE,
                        ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER,
                        ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER, ROLE_PHARMACIST,
                        ROLE_RADIOLOGIST, ROLE_ANESTHESIOLOGIST, ROLE_PHYSIOTHERAPIST, ROLE_SUPER_ADMIN)
                // The patient typeahead's term left the list's query string for this POST
                // read's body (QA D3750): the same role set as the GET matcher above, which
                // is what the list's ?search= used to pass.
                .requestMatchers(HttpMethod.POST, API_PATIENTS + "/blood-group-picker")
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER, ROLE_LAB_DIRECTOR)
                .requestMatchers(HttpMethod.POST, API_PATIENTS + "/term-search")
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE,
                        ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER,
                        ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER, ROLE_PHARMACIST,
                        ROLE_RADIOLOGIST, ROLE_ANESTHESIOLOGIST, ROLE_PHYSIOTHERAPIST, ROLE_SUPER_ADMIN)

                // The registration form's duplicate check, a POST read since its
                // identifiers left the URL. The controller's registrar set, which is what the
                // GET /patients/** matcher above intersected with before.
                .requestMatchers(HttpMethod.POST, API_PATIENTS + "/registration-match")
                .hasAnyAuthority(ROLE_RECEPTIONIST, ROLE_HOSPITAL_ADMIN, ROLE_NURSE, ROLE_MIDWIFE, ROLE_SUPER_ADMIN)

                .requestMatchers(HttpMethod.POST, API_PATIENTS)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE)

                .requestMatchers(HttpMethod.POST, API_PATIENT_VITALS, API_PATIENT_VITALS_PATTERN)
                .hasAnyAuthority(ROLE_NURSE, ROLE_MIDWIFE, ROLE_DOCTOR, ROLE_SUPER_ADMIN)

                // Consulting clinicians READ vitals (pre-operative assessment,
                // exercise tolerance before therapy) but never write them —
                // the POST matcher above stays narrow. Role audit D7.
                // E9 #69: the pharmacist reads vitals to verify a prescription.
                .requestMatchers(HttpMethod.GET, API_PATIENT_VITALS, API_PATIENT_VITALS_PATTERN)
                .hasAnyAuthority(ROLE_NURSE, ROLE_MIDWIFE, ROLE_DOCTOR, ROLE_PHARMACIST, ROLE_RADIOLOGIST,
                        ROLE_ANESTHESIOLOGIST, ROLE_PHYSIOTHERAPIST, ROLE_SUPER_ADMIN)

                // QA D4282: the desk's channel preferences, refused to other roles
                // before the body is read (the handler admits these two only).
                .requestMatchers(HttpMethod.PUT, "/patients/*/channel-preferences")
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST)

                .requestMatchers(HttpMethod.PUT, API_PATIENTS_PATTERN)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE)

                .requestMatchers(HttpMethod.PATCH, API_PATIENTS_PATTERN)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE)

                .requestMatchers(HttpMethod.DELETE, API_PATIENTS_PATTERN)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)

                // -------------------- Registrations --------------------
                .requestMatchers(HttpMethod.GET, API_REGISTRATIONS, API_REGISTRATIONS_PATTERN)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE, ROLE_SUPER_ADMIN)

                // Mirrors the controller @PreAuthorize: every role that can create a
                // patient (which auto-registers) can also link an existing one; the
                // service pins non-super-admin writes to the caller's hospital.
                .requestMatchers(HttpMethod.POST, API_REGISTRATIONS)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_NURSE, ROLE_MIDWIFE, ROLE_SUPER_ADMIN)

                .requestMatchers(HttpMethod.PUT, API_REGISTRATIONS_PATTERN)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST)

                .requestMatchers(HttpMethod.DELETE, API_REGISTRATIONS_PATTERN)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST)

                // Allow all clinical staff to register users via admin-register
                // The same lists as UserController's admin-register annotation:
                // the patient registrars plus the provider registrar (provider
                // plan §6.3); what each may GRANT is UserAccountAccess.requireMayGrant.
                .requestMatchers(HttpMethod.POST, "/users/admin-register")
                .hasAnyAuthority(SecurityConstants.authorities(SecurityConstants.ADMIN_REGISTER_AUTHORITIES))

                // -------------------- Hospitals (tenant-safe) --------------------
                // /me/hospital and /me/hospitals return only the caller's assigned hospital(s):
                // the controller answers from the caller's OWN acting scope, so there is
                // nothing a role list here protects. Every authenticated page resolves its
                // hospital scope through it, and a role list kept drifting behind the roles
                // that exist (role audit D7 added three; QA D33: the pharmacist was still
                // missing and the pharmacy registry went to /error/403).
                .requestMatchers(HttpMethod.GET, "/me/hospital", "/me/hospitals")
                .authenticated()

                // Global hospital directory (read): open to clinical staff so they can
                // pick destination hospitals in referral / consultation workflows.
                // The controller's @PreAuthorize further narrows allowed roles.
                // Record-access posture (E8 #52): ahead of the /hospitals matchers so
                // the controller's own role sets are the ones that decide.
                .requestMatchers(HttpMethod.GET, API_HOSPITAL_POSTURE)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN, ROLE_QUALITY_MANAGER)
                .requestMatchers(HttpMethod.PUT, API_HOSPITAL_POSTURE)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)
                // Policy 2026-11-20: the adolescent confidentiality age, ahead of the /hospitals
                // matchers as the posture, so the controller's own role sets decide.
                .requestMatchers(HttpMethod.GET, API_HOSPITAL_ADOLESCENT_AGE)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN, ROLE_QUALITY_MANAGER)
                .requestMatchers(HttpMethod.PUT, API_HOSPITAL_ADOLESCENT_AGE)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.GET, "/hospitals/*/visit-questionnaires")
                .hasAuthority(ROLE_HOSPITAL_ADMIN)
                .requestMatchers(HttpMethod.POST, "/hospitals/*/visit-questionnaires")
                .hasAuthority(ROLE_HOSPITAL_ADMIN)
                .requestMatchers(HttpMethod.PATCH, "/hospitals/*/visit-questionnaires/*/retire")
                .hasAuthority(ROLE_HOSPITAL_ADMIN)
                // V317 PACS connection: ahead of the /hospitals matchers, as the posture.
                .requestMatchers(HttpMethod.GET, API_HOSPITAL_PACS_SETTINGS)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.PUT, API_HOSPITAL_PACS_SETTINGS)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.POST, API_HOSPITAL_PACS_SETTINGS + "/test")
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)
                // V356 clinical rules and their sign-off: ahead of the /hospitals matchers, as the posture.
                .requestMatchers(HttpMethod.GET, API_HOSPITAL_CLINICAL_RULES, API_HOSPITAL_CLINICAL_RULES + "/**")
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN, ROLE_DOCTOR, ROLE_SURGEON, ROLE_NURSE,
                    ROLE_MIDWIFE, ROLE_PHARMACIST, ROLE_RADIOLOGIST, ROLE_IMAGING_TECHNICIAN, ROLE_LAB_DIRECTOR,
                    ROLE_QUALITY_MANAGER, ROLE_BILLING_SPECIALIST, ROLE_ACCOUNTANT)
                .requestMatchers(HttpMethod.POST, API_HOSPITAL_CLINICAL_RULES + "/**")
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)
                // V346 imaging reporting settings: ahead of the /hospitals matchers, as the PACS connection.
                .requestMatchers(HttpMethod.GET, API_HOSPITAL_IMAGING_REPORTING_SETTINGS)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.PUT, API_HOSPITAL_IMAGING_REPORTING_SETTINGS)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)
                // V363 critical-result escalation steps: ahead of the /hospitals matchers, like the two above.
                .requestMatchers(HttpMethod.GET, API_HOSPITAL_CRITICAL_RESULT_ESCALATION)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.PUT, API_HOSPITAL_CRITICAL_RESULT_ESCALATION)
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)

                .requestMatchers(HttpMethod.GET, API_HOSPITALS, API_HOSPITALS + "/", API_HOSPITALS_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE)

                // Hospital mutations: super-admin only
                .requestMatchers(HttpMethod.POST, API_HOSPITALS_PATTERN).hasAuthority(ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.PUT, API_HOSPITALS_PATTERN).hasAuthority(ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.PATCH, API_HOSPITALS_PATTERN).hasAuthority(ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.DELETE, API_HOSPITALS_PATTERN).hasAuthority(ROLE_SUPER_ADMIN)

                .requestMatchers(HttpMethod.PUT, "/super-admin/data-residency/policies/*")
                .hasAuthority(ROLE_SUPER_ADMIN)

                // External provider onboarding (D5): super-admin only; the
                // service then requires a verified (live) super-admin.
                .requestMatchers("/super-admin/providers", "/super-admin/providers/**")
                .hasAuthority(ROLE_SUPER_ADMIN)

                // The provider directory (D5, plan section 6.5): the same list as
                // ProviderDirectoryController's annotation; the service then
                // requires a hospital acting scope and the role held there, live.
                .requestMatchers(HttpMethod.GET, "/provider-directory")
                .hasAnyAuthority(SecurityConstants.authorities(SecurityConstants.PROVIDER_DIRECTORY_AUTHORITIES))

                // A provider facility's own pages (D5, plan section 6.5): any
                // authenticated caller reaches the handler, which decides from
                // the caller's LIVE assignments at the facility and answers
                // everyone else exactly as an unmapped path. A role matcher
                // here would answer a hospital user 403, telling them it exists.
                .requestMatchers("/provider/**").authenticated()

                // Organizations and security management. QA D4282: every write
                // under /organizations is the super-admin's alone; refused here,
                // before the body is read, so a hospital admin gets 403 and not
                // the request's field list.
                .requestMatchers(HttpMethod.POST, "/organizations/**").hasAuthority(ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.PUT, "/organizations/**").hasAuthority(ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.PATCH, "/organizations/**").hasAuthority(ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.DELETE, "/organizations/**").hasAuthority(ROLE_SUPER_ADMIN)
                .requestMatchers("/organizations/**")
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN)

                // Public assignment endpoints — no auth required (onboarding flow)
                .requestMatchers(HttpMethod.GET, "/assignments/public/**").permitAll()
                .requestMatchers(HttpMethod.POST, "/assignments/public/**").permitAll()

                // All other assignment endpoints — admin only. The organisation
                // admin (platform admin rules, rule 1a) is admitted at the edge;
                // each handler's annotation says which ones it really works.
                .requestMatchers("/assignments/**")
                .hasAnyAuthority(SecurityConstants.authorities(SecurityConstants.ASSIGNMENT_ADMIN_AUTHORITIES))

                // -------------------- Staff --------------------
                // Narrow scheduling matcher FIRST (first-match-wins): the
                // StaffSchedulingController annotations admit STAFF, PHARMACIST
                // and RADIOLOGIST on their own-shift/leave
                // endpoints, but the broad /staff/** matchers 403'd them before
                // any annotation ran (2026-08-23 role audit, B1). The union
                // below mirrors the controller; each endpoint's @PreAuthorize
                // stays the precise gate.
                .requestMatchers("/staff/scheduling/**")
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE,
                        ROLE_RECEPTIONIST, ROLE_STAFF, ROLE_PHARMACIST, ROLE_RADIOLOGIST,
                        ROLE_LAB_DIRECTOR, ROLE_LAB_MANAGER, ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_QUALITY_MANAGER)

                // QA D5003/D5004 (r82): the booking desk (ROLE_STAFF) chooses the clinician of an
                // appointment and the physiotherapist is the author of his own treatment plan, so both
                // list the hospital's staff. Narrow matcher FIRST; StaffController answers them with the
                // directory fields only (no contact, no licence).
                .requestMatchers(HttpMethod.GET, API_STAFF, API_STAFF + "/hospital/*/active")
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE,
                        ROLE_LAB_DIRECTOR, ROLE_LAB_MANAGER, ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_QUALITY_MANAGER,
                        ROLE_STAFF, ROLE_PHYSIOTHERAPIST)

                .requestMatchers(HttpMethod.GET, API_STAFF, API_STAFF_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_RECEPTIONIST, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE,
                        ROLE_LAB_DIRECTOR, ROLE_LAB_MANAGER, ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_QUALITY_MANAGER)

                .requestMatchers(HttpMethod.POST, API_STAFF)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN)

                // Staff by e-mail or phone, POST reads since the identifier left the
                // URL. The controller's set, which the GET /staff/** matcher intersected with.
                .requestMatchers(HttpMethod.POST, API_STAFF + "/search/*")
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN)

                // QA D846: a lab director sets a lab staff member's lab role
                // (StaffController#updateLabRole admits them, the service holds
                // it to the caller's hospital). Narrow matcher FIRST: the blanket
                // PUT /staff/** below refused them before the annotation ran.
                .requestMatchers(HttpMethod.PUT, API_STAFF + "/*/lab-role")
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_LAB_DIRECTOR)

                .requestMatchers(HttpMethod.PUT, API_STAFF_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN)

                .requestMatchers(HttpMethod.DELETE, API_STAFF_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN)

                // -------------------- Departments / Roles --------------------
                .requestMatchers(HttpMethod.GET, API_DEPARTMENTS_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE, ROLE_RECEPTIONIST,
                        ROLE_LAB_DIRECTOR, ROLE_LAB_MANAGER, ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_QUALITY_MANAGER)

                // QA D3750: the department search's term (it matches the head's name and e-mail, the
                // department's phone and e-mail) is a POST body read; same roles as the GET matcher.
                .requestMatchers(HttpMethod.POST, "/departments/filter", "/departments/search")
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE, ROLE_RECEPTIONIST,
                        ROLE_LAB_DIRECTOR, ROLE_LAB_MANAGER, ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_QUALITY_MANAGER)

                .requestMatchers(HttpMethod.POST, API_DEPARTMENTS_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN)

                .requestMatchers(HttpMethod.PUT, API_DEPARTMENTS_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN)

                .requestMatchers(HttpMethod.PATCH, API_DEPARTMENTS_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN)

                .requestMatchers(HttpMethod.DELETE, API_DEPARTMENTS_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN)

                // The role list of the register form: the organisation admin
                // reads it too (rule 1a); everything else under /roles is unchanged.
                .requestMatchers(HttpMethod.GET, "/roles")
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_ADMIN)
                .requestMatchers("/roles/**")
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN)

                // -------------------- Billing --------------------
                // QA D538: the pharmacy checkout. Mirrors the controller's
                // @PreAuthorize so a role it refuses gets the 403 here, before
                // the body is validated (a nurse saw 400 field errors first).
                .requestMatchers(HttpMethod.POST, "/pharmacy/payments")
                .hasAnyAuthority(ROLE_PHARMACIST, ROLE_BILLING_SPECIALIST, ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)

                // Billing-money plan PR 7: an invoice's payer shares, read and decided by the claims reviewer too
                // (plan 3.8, bordereau row); mirrors InvoicePayerShareController. Before the broader patterns.
                // QA D2706 (r70): the hospital-wide list of payer shares, the claims reviewer's own screen.
                .requestMatchers(HttpMethod.GET, API_BILLING_INVOICES + "/payer-shares")
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_ACCOUNTANT, ROLE_BILLING_SPECIALIST,
                    ROLE_CLAIMS_REVIEWER)
                .requestMatchers(HttpMethod.GET, API_BILLING_INVOICES + "/*/payer-shares")
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_ACCOUNTANT, ROLE_BILLING_SPECIALIST,
                    ROLE_CLAIMS_REVIEWER)
                .requestMatchers(HttpMethod.POST, API_BILLING_INVOICES + "/*/payer-shares/*/*")
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_ACCOUNTANT, ROLE_BILLING_SPECIALIST, ROLE_CLAIMS_REVIEWER)

                // Insurer claims plan PRs 2-4 (QA D3983): bordereaux, insurer payments, refusals, write-offs and the
                // receivable reports; mirrors InsurerClaimController (which narrows payments, cancellations and
                // write-off decisions to the hospital admin and the accountant). Before the broader patterns: the
                // claims reviewer reads and builds here, reception and clinicians never do.
                .requestMatchers(HttpMethod.GET, API_BILLING_INVOICES + "/insurer-claims/**")
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_ACCOUNTANT, ROLE_BILLING_SPECIALIST,
                    ROLE_CLAIMS_REVIEWER)
                .requestMatchers(API_BILLING_INVOICES + "/insurer-claims/**")
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_ACCOUNTANT, ROLE_BILLING_SPECIALIST, ROLE_CLAIMS_REVIEWER)

                // QA D4222 / D4223 (round 81): the addresses an invoice may be mailed to, for those who may mail
                // it (the POST below), not for every reader of invoices. Before the broader GET pattern.
                .requestMatchers(HttpMethod.GET, API_BILLING_INVOICES + "/*/email-recipients")
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_BILLING_SPECIALIST)
                .requestMatchers(HttpMethod.GET, API_BILLING_INVOICES_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_BILLING_SPECIALIST, ROLE_ACCOUNTANT, ROLE_RECEPTIONIST, ROLE_DOCTOR)

                .requestMatchers(HttpMethod.POST, "/billing-invoices/search")
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_BILLING_SPECIALIST, ROLE_ACCOUNTANT, ROLE_RECEPTIONIST)

                .requestMatchers(HttpMethod.POST, "/billing-invoices/*/email")
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_BILLING_SPECIALIST)

                // Receptionists are included for the payments sub-path, whose
                // controller annotation admits front-desk payment capture. The
                // create and update endpoints still exclude receptionists at the
                // annotation, which remains the precise per-endpoint gate.
                .requestMatchers(HttpMethod.POST, API_BILLING_INVOICES_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_BILLING_SPECIALIST, ROLE_ACCOUNTANT, ROLE_RECEPTIONIST)

                // Insurer claims PR 1 (QA D3984): the insurer's pre-authorisation number of an act, recorded by the
                // desk and billing (InvoicePayerShareController.PRE_AUTHORISATION_RECORDERS; never the super-admin).
                .requestMatchers(HttpMethod.PUT, API_BILLING_INVOICES + "/*/items/*/pre-authorisation",
                    API_BILLING_INVOICES + "/imaging-orders/*/pre-authorisation")
                .hasAnyAuthority(ROLE_HOSPITAL_ADMIN, ROLE_ACCOUNTANT, ROLE_BILLING_SPECIALIST, ROLE_CLAIMS_REVIEWER,
                    ROLE_RECEPTIONIST)

                .requestMatchers(HttpMethod.PUT, API_BILLING_INVOICES_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_BILLING_SPECIALIST)

                .requestMatchers(HttpMethod.DELETE, API_BILLING_INVOICES_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN)

                // QA D973: the receptionist who opens an invoice reads its lines.
                .requestMatchers(HttpMethod.GET, API_INVOICE_ITEMS_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_BILLING_SPECIALIST, ROLE_ACCOUNTANT, ROLE_RECEPTIONIST)

                .requestMatchers(HttpMethod.POST, API_INVOICE_ITEMS_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_BILLING_SPECIALIST)

                .requestMatchers(HttpMethod.PUT, API_INVOICE_ITEMS_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_BILLING_SPECIALIST)

                .requestMatchers(HttpMethod.DELETE, API_INVOICE_ITEMS_PATTERN)
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_BILLING_SPECIALIST)

                .requestMatchers("/invoices/*/email", "/invoices/*/send-to")
                .hasAnyAuthority(ROLE_SUPER_ADMIN, ROLE_HOSPITAL_ADMIN, ROLE_BILLING_SPECIALIST)

                // -------------------- Chat / Notifications --------------------
                // Internal messaging is for EVERY hospital user (2026-08-23
                // role audit, decision C3: real-world semantics) — role
                // enumeration here kept locking out whichever staff role the
                // list forgot (pharmacists, radiologists, therapists…). The
                // real protection is the participant gating inside
                // ChatMessageService: you only read threads you are part of.
                .requestMatchers("/chat/**").authenticated()

                // WebSocket endpoints should NOT be public in an HMS; require authentication.
                .requestMatchers("/ws-chat/**").authenticated()

                // Notifications - allow all authenticated users
                .requestMatchers("/notifications/**").authenticated()

                // -------------------- Patient portal — self-service --------------------
                .requestMatchers(HttpMethod.GET, API_ME_PATIENT_PATTERN).hasAuthority(ROLE_PATIENT)
                .requestMatchers(HttpMethod.PUT, API_ME_PATIENT_PATTERN).hasAuthority(ROLE_PATIENT)
                .requestMatchers(HttpMethod.POST, API_ME_PATIENT_PATTERN).hasAuthority(ROLE_PATIENT)
                .requestMatchers(HttpMethod.DELETE, API_ME_PATIENT_PATTERN).hasAuthority(ROLE_PATIENT)

                // -------------------- Nurse workflow dashboard endpoints --------------------
                .requestMatchers(HttpMethod.GET, API_NURSE, API_NURSE_PATTERN)
                .hasAnyAuthority(ROLE_NURSE, ROLE_MIDWIFE, ROLE_DOCTOR, ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.PUT, API_NURSE, API_NURSE_PATTERN)
                .hasAnyAuthority(ROLE_NURSE, ROLE_MIDWIFE, ROLE_DOCTOR, ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.POST, API_NURSE, API_NURSE_PATTERN)
                .hasAnyAuthority(ROLE_NURSE, ROLE_MIDWIFE, ROLE_DOCTOR, ROLE_SUPER_ADMIN)

                // -------------------- Lab modules --------------------
                .requestMatchers(HttpMethod.GET, API_LAB_TEST_DEFINITIONS, API_LAB_TEST_DEFINITIONS_PATTERN)
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER,
                        ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER,
                        ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE, ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)

                // ROLE_STAFF added to match LabOrderController's GET
                // @PreAuthorize — the filter chain is first-match-wins and
                // terminal, so a role missing HERE gets 403 before the
                // annotation that explicitly permits it ever runs.
                .requestMatchers(HttpMethod.GET, API_LAB_ORDERS, API_LAB_ORDERS_PATTERN)
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER,
                        ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER, ROLE_STAFF,
                        ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE, ROLE_SUPER_ADMIN)

                // Workflow sub-resources FIRST (first-match-wins): the state
                // machine requires lab staff for every step past PENDING
                // (LabOrderServiceImpl.validateTransitionAuthority), and
                // specimen collection is lab work — but the broad
                // provider-only POST matcher below used to swallow these
                // paths and 403 exactly the roles the endpoints exist for.
                // This coarse gate carries the UNION of both endpoints'
                // @PreAuthorize lists; the annotations stay the precise gate
                // (the /lab-instrument-outbox/*/retry narrow-scoping
                // precedent).
                .requestMatchers(HttpMethod.POST,
                        API_LAB_ORDERS + "/*/transition",
                        API_LAB_ORDERS + "/*/specimens")
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER,
                        ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER,
                        ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE, ROLE_SUPER_ADMIN)

                // Only providers (doctors, nurses, midwives) can place orders (E9 #67: no admins).
                // Exact path only — a /** pattern here is what swallowed the
                // workflow sub-resources above; future sub-resources ride
                // anyRequest().authenticated() + their own @PreAuthorize.
                .requestMatchers(HttpMethod.POST, API_LAB_ORDERS)
                .hasAnyAuthority(ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE, ROLE_SUPER_ADMIN)

                // r65 D2183: the hospital's critical lists only, for the
                // HOSPITAL_ADMIN the escalation pages from round 2; the union
                // of the two @PreAuthorize lists, which stay the precise gate.
                // Acknowledge and read-back stay clinical (matcher below).
                .requestMatchers(HttpMethod.GET,
                        API_LAB_RESULTS + "/hospital/*/critical",
                        API_LAB_RESULTS + "/hospital/*/critical/unacknowledged")
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER,
                        ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE, ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)

                // E9 #69: PHARMACIST reads results (renal function before verifying, V139).
                .requestMatchers(HttpMethod.GET, API_LAB_RESULTS, API_LAB_RESULTS_PATTERN)
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER,
                        ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER,
                        ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE, ROLE_PHARMACIST, ROLE_SUPER_ADMIN)

                // The UNION of LabResultAuthority.ENTRY_EXPRESSION, which is the
                // annotation on POST /lab-results: LAB_DIRECTOR, QUALITY_MANAGER
                // and SUPER_ADMIN were missing here and got 403 before the
                // annotation that admits them ever ran
                // (SecurityConfigLabMatcherTest pins the two lists together).
                .requestMatchers(HttpMethod.POST, API_LAB_RESULTS)
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER,
                        ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER,
                        ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE, ROLE_SUPER_ADMIN)

                // Aligned to LabResultController's acknowledge @PreAuthorize
                // exactly: the old list omitted HOSPITAL_ADMIN / LAB_DIRECTOR /
                // QUALITY_MANAGER / SUPER_ADMIN (403'd from their own
                // endpoint) and admitted LAB_TECHNICIAN, whom the annotation
                // then rejected anyway.
                .requestMatchers(HttpMethod.POST, API_LAB_RESULTS + "/*/acknowledge")
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_MANAGER, ROLE_LAB_DIRECTOR,
                        ROLE_QUALITY_MANAGER, ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE,
                        ROLE_SUPER_ADMIN)

                // ---- Specimen endpoints (POST /lab-orders/{id}/specimens has its own matcher above) ----
                .requestMatchers(HttpMethod.GET,  API_LAB_SPECIMENS, API_LAB_SPECIMENS_PATTERN)
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER,
                        ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER,
                        ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE, ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.POST, API_LAB_SPECIMENS, API_LAB_SPECIMENS_PATTERN)
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER,
                        ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER,
                        ROLE_SUPER_ADMIN)

                // ---- QC Events ----
                .requestMatchers(HttpMethod.GET,  API_LAB_QC_EVENTS, API_LAB_QC_EVENTS_PATTERN)
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER,
                        ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER,
                        ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.POST, API_LAB_QC_EVENTS)
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER,
                        ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER,
                        ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)

                // ---- Reflex Rules ----
                .requestMatchers(HttpMethod.GET,  API_LAB_REFLEX_RULES, API_LAB_REFLEX_RULES_PATTERN)
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER,
                        ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER,
                        ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.POST, API_LAB_REFLEX_RULES, API_LAB_REFLEX_RULES_PATTERN)
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_MANAGER, ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER,
                        ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)
                .requestMatchers(HttpMethod.PUT, API_LAB_REFLEX_RULES_PATTERN)
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_MANAGER, ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER,
                        ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)

                // ---- HL7 inbound (system-to-system: an analyzer or middleware account) ----
                // These are the roles Hl7InboundController's own @PreAuthorize names.
                // They must match: the matchers here are first-match-wins, so a
                // matcher narrower than the annotation answers 403 in the filter
                // chain and the annotation never runs. It was narrower, and the
                // three lab roles the endpoint is written for could not reach it at
                // all - the door was open only to HOSPITAL_ADMIN, who is not in the
                // result-author allow-list either.
                //
                // Widening this is safe only because the endpoint now has a tenant
                // boundary that does not come from the caller: the message's sending
                // pair must resolve to an active MLLP allowlist entry and the order
                // must belong to that entry's hospital, and a caller who DOES have a
                // hospital scope is still pinned to it as well. Before that, role
                // was the only gate and the order id came from a header the caller
                // chose.
                .requestMatchers(HttpMethod.POST, API_LAB_HL7, API_LAB_HL7_PATTERN)
                .hasAnyAuthority(ROLE_LAB_TECHNICIAN, ROLE_LAB_SCIENTIST, ROLE_LAB_MANAGER,
                        ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)

                // ---- Instrument outbox monitoring ----
                .requestMatchers(HttpMethod.GET, API_LAB_INSTRUMENT_OUTBOX, API_LAB_INSTRUMENT_OUTBOX_PATTERN)
                .hasAnyAuthority(ROLE_LAB_SCIENTIST, ROLE_LAB_TECHNICIAN, ROLE_LAB_MANAGER,
                        ROLE_LAB_DIRECTOR, ROLE_QUALITY_MANAGER,
                        ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)
                // Manual requeue of a failed message. Scoped to exactly this
                // path so the rule cannot drift against the @PreAuthorize on
                // the unrelated POST /lab-instrument-outbox/hl7/parse.
                .requestMatchers(HttpMethod.POST, API_LAB_INSTRUMENT_OUTBOX + "/*/retry")
                .hasAnyAuthority(ROLE_LAB_MANAGER, ROLE_LAB_DIRECTOR,
                        ROLE_HOSPITAL_ADMIN, ROLE_SUPER_ADMIN)

                // Public access to profile images ONLY — avatars render via
                // bare <img src> on web + both mobile apps, which cannot
                // carry a bearer token, and new filenames embed a random
                // UUID so they are not guessable. The old "/uploads/**"
                // form also exposed patient documents, chat attachments
                // and chart/referral attachments UNAUTHENTICATED; those
                // classes now have no static mapping at all (WebConfig)
                // and stream only through authenticated, ownership-checked
                // endpoints (/me/patient/documents/{id}/download,
                // /chat/attachments/{id}/download).
                .requestMatchers(HttpMethod.GET, "/uploads/profile-images/**").permitAll()

                // QA round 33: a caller who may not prescribe is answered 403 at the
                // edge. Spring validates a @Valid body BEFORE a method's @PreAuthorize,
                // so a receptionist's refused body read a 400 about the frequency: the
                // answer told her why the order was wrong, not that it is not hers to
                // write. The same roles as the two handlers' annotations
                // (PreAuthorizeMatcherPairingTest holds the pair).
                .requestMatchers(HttpMethod.POST, "/prescriptions")
                .hasAnyAuthority(ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE)
                .requestMatchers(HttpMethod.PUT, "/prescriptions/*")
                .hasAnyAuthority(ROLE_DOCTOR, ROLE_NURSE, ROLE_MIDWIFE)

                .anyRequest().authenticated()
            )
            .authenticationProvider(authenticationProvider())
            .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
            // Partner API keys (Tier 2 item 45); no-op outside /partner/**.
            .addFilterBefore(
                new com.example.hms.security.ApiKeyAuthenticationFilter(apiKeyServiceProvider),
                UsernamePasswordAuthenticationFilter.class)
            // Helpful debug for 401/403
            .addFilterAfter((request, response, chain) -> {
                chain.doFilter(request, response);
                if (request instanceof HttpServletRequest req && response instanceof HttpServletResponse res) {
                    int status = res.getStatus();
                    if (status == 401 || status == 403) {
                        var ctx = org.springframework.security.core.context.SecurityContextHolder.getContext();
                        var auth = ctx.getAuthentication();
                        var principal = (auth != null ? auth.getName() : "anonymous");
                        var roles = (auth != null ? auth.getAuthorities() : List.of());
                        SEC_LOG.debug("[SEC API] {} {} -> status={} principal={} roles={}",
                            req.getMethod(), com.example.hms.security.SensitivePaths.redact(req.getRequestURI()), status, principal, roles);
                    }
                }
            }, UsernamePasswordAuthenticationFilter.class);

        // Provider confinement: after both context filters (the legacy one
        // above, the Keycloak one after BearerTokenAuthenticationFilter) and
        // before AuthorizationFilter, so a confined caller gets the unmapped
        // path's 404 for a hospital endpoint, never a URL matcher's 403.
        http.addFilterBefore(
            new ProviderFacilityConfinementFilter(providerConfinementPolicyProvider,
                providerCallerResolverProvider, actingScopeResolverProvider, providerMfaGateProvider),
            AuthorizationFilter.class);

        // ── Hardened HTTP response headers ──────────────────────────────────
        http.headers(headers -> headers
            .contentTypeOptions(cto -> {})   // X-Content-Type-Options: nosniff
            .frameOptions(fo -> fo.deny())   // X-Frame-Options: DENY
            // HSTS: TLS ends at the edge (Cloudflare, then Railway's proxy), so
            // the request reaching Tomcat is plain HTTP and Spring's default
            // "secure requests only" matcher never wrote the header. Browsers
            // ignore HSTS received over HTTP, so sending it on every response
            // is safe and is the only way it reaches them.
            .httpStrictTransportSecurity(hsts -> hsts
                .requestMatcher(org.springframework.security.web.util.matcher.AnyRequestMatcher.INSTANCE)
                .includeSubDomains(true)
                .maxAgeInSeconds(604800L) // one week while it settles; raise to 31536000 after a clean week on prod
            )
            .contentSecurityPolicy(csp -> csp
                .policyDirectives(
                    "default-src 'self'; " +
                    "script-src 'self'; " +
                    "style-src 'self' 'unsafe-inline'; " +
                    "img-src 'self' data:; " +
                    "font-src 'self'; " +
                    "connect-src 'self'; " +
                    "frame-ancestors 'none'; " +
                    "form-action 'self';"
                )
            )
            .referrerPolicy(rp -> rp
                .policy(org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN)
            )
        );

        configureOidcResourceServer(http);

        return http.build();
    }

    /**
     * Optional Keycloak resource-server stack (S-03 phase 1+).
     * Activated only when {@code app.auth.oidc.issuer-uri} is configured. The
     * {@code IssuerAwareBearerTokenResolver} routes only Keycloak-issued
     * tokens (matched by {@code iss} claim) to this filter, so the existing
     * custom {@code JwtAuthenticationFilter} continues to handle internal
     * HMAC/RSA tokens unchanged.
     */
    private void configureOidcResourceServer(HttpSecurity http) {
        JwtDecoder oidcDecoder = oidcJwtDecoderProvider.getIfAvailable();
        BearerTokenResolver oidcResolver = oidcBearerTokenResolverProvider.getIfAvailable();
        if (oidcDecoder == null || oidcResolver == null) {
            return;
        }

        SEC_LOG.info("[OIDC] Keycloak resource-server is enabled — accepting JWTs alongside internal tokens");
        http.oauth2ResourceServer(oauth -> oauth
            .bearerTokenResolver(oidcResolver)
            .jwt(jwt -> jwt
                .decoder(oidcDecoder)
                .jwtAuthenticationConverter(oidcJwtAuthenticationConverter)
            )
        );

        // Populate HospitalContextHolder from Keycloak custom claims
        // (hospital_id, role_assignments) so tenant-scoped specifications
        // and @PreAuthorize rules see the same data they get from the
        // legacy JwtAuthenticationFilter path.
        KeycloakHospitalContextFilter hospitalContextFilter =
                oidcHospitalContextFilterProvider.getIfAvailable();
        if (hospitalContextFilter != null) {
            http.addFilterAfter(hospitalContextFilter, BearerTokenAuthenticationFilter.class);
        }
    }
}
