package com.example.hms.integration;

import com.example.hms.BaseIT;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.IdleSessionGate;
import com.example.hms.security.IdleSessionTracker;
import com.example.hms.security.TenantLifecycleGate;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.oidc.IssuerAwareBearerTokenResolver;
import com.example.hms.security.oidc.KeycloakHospitalContextFilter;
import com.example.hms.security.oidc.KeycloakHospitalContextResolver;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

/**
 * Cross-hospital guards: the shared world of the {@code CrossHospital*PostgresIT} classes.
 *
 * <p>Two hospitals in two DIFFERENT organisations: A (organisation 1) and B (organisation 2). Each
 * holds a real local account for every staff role the guards are written for ({@link StaffRole}),
 * and requests go through the REAL filter chain with a signed Keycloak-style bearer token for that
 * account, naming its hospital in {@code X-Hospital-Id} (as the portal does): the account's live
 * assignments place it, never a token claim. One patient is registered at A; a test that needs
 * the patient seen at B registers them there through the flow under test, or, when that flow is
 * not what is tested, with {@link #registerAtB()}.
 *
 * <p>Real PostgreSQL (Testcontainers) with Liquibase, as the {@code *PostgresIT} classes: one
 * container for the JVM, so every subclass shares one Spring context. The container is
 * disposable, so rows are tagged per test and not deleted.
 */
@AutoConfigureMockMvc
@Import(CrossHospitalPostgresSupport.SignedKeycloakTokens.class)
public abstract class CrossHospitalPostgresSupport extends BaseIT {

    /** The roles a hospital's staff act in, as the guards name them. */
    public enum StaffRole {
        RECEPTIONIST("ROLE_RECEPTIONIST"),
        DOCTOR("ROLE_DOCTOR"),
        NURSE("ROLE_NURSE"),
        PHARMACIST("ROLE_PHARMACIST"),
        LAB("ROLE_LAB_SCIENTIST"),
        BILLING("ROLE_BILLING_SPECIALIST"),
        ADMIN("ROLE_HOSPITAL_ADMIN");

        public final String code;

        StaffRole(String code) {
            this.code = code;
        }
    }

    /** A staff account at one hospital, with its bearer token. */
    public record Staff(StaffRole role, User user, Hospital hospital, String token) { }

    @SuppressWarnings("resource")
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_cross_hospital").withUsername("hms_test_user").withPassword("hms_test_pass");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        properties.add("spring.liquibase.enabled", () -> "true");
        properties.add("spring.sql.init.mode", () -> "never");
        properties.add("app.encryption.index.key", () -> "BwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyAhIiMkJSY=");
    }

    private static final KeyPair KEYS = rsaKeyPair();
    private static final AtomicInteger PHONES = new AtomicInteger(new java.util.Random().nextInt(4_000_000));

    @Autowired protected MockMvc mvc;
    @Autowired protected tools.jackson.databind.ObjectMapper json;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected OrganizationRepository organizations;
    @Autowired protected HospitalRepository hospitals;
    @Autowired protected PatientRepository patients;
    @Autowired protected PatientHospitalRegistrationRepository registrations;
    @Autowired protected UserRepository users;
    @Autowired protected RoleRepository roles;
    @Autowired protected UserRoleHospitalAssignmentRepository assignments;
    @Autowired protected IdleSessionTracker idleSessions;

    protected String tag;
    protected Organization organisationA;
    protected Organization organisationB;
    protected Hospital hospitalA;
    protected Hospital hospitalB;
    /** Every staff role at A and at B. */
    protected final Map<StaffRole, Staff> atA = new EnumMap<>(StaffRole.class);
    protected final Map<StaffRole, Staff> atB = new EnumMap<>(StaffRole.class);
    /** Registered at A only, until a test registers them at B. */
    protected Patient patient;
    protected String mrnAtA;

    @BeforeEach
    void twoHospitalsTwoOrganisations() {
        tag = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        organisationA = organisation("1");
        organisationB = organisation("2");
        hospitalA = hospital("A", organisationA);
        hospitalB = hospital("B", organisationB);
        for (StaffRole role : StaffRole.values()) {
            atA.put(role, staff(role, hospitalA));
            atB.put(role, staff(role, hospitalB));
        }
        mrnAtA = "XHA" + tag;
        patient = patients.save(Patient.builder()
            .firstName("Awa").lastName("Cross" + tag).dateOfBirth(LocalDate.of(1988, 4, 12)).gender("F")
            .address("Secteur 15").city("Ouagadougou").country("Burkina Faso")
            .phoneNumberPrimary(phone()).email("xh." + tag.toLowerCase() + "@patient.test")
            .hospitalId(hospitalA.getId()).organizationId(organisationA.getId())
            .user(user("xh.patient", "Awa"))
            .build());
        register(patient, hospitalA, mrnAtA);
    }

    @AfterEach
    void clearThreadState() {
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
    }

    // ── the world ──────────────────────────────────────────────────────────

    /** The patient registered at B too (the result of B's registration, when that flow is not under test). */
    protected PatientHospitalRegistration registerAtB() {
        return register(patient, hospitalB, "XHB" + tag);
    }

    protected PatientHospitalRegistration register(Patient who, Hospital at, String mrn) {
        return registrations.save(PatientHospitalRegistration.builder()
            .patient(who).hospital(at).mrn(mrn).registrationDate(LocalDate.now()).active(true).build());
    }

    /** Another patient, registered only at {@code at}. */
    protected Patient patientOnlyAt(Hospital at, String firstName) {
        Patient other = patients.save(Patient.builder()
            .firstName(firstName).lastName("Only" + tag).dateOfBirth(LocalDate.of(1975, 9, 3)).gender("M")
            .address("Secteur 4").city("Ouagadougou").country("Burkina Faso")
            .phoneNumberPrimary(phone()).email(firstName.toLowerCase() + "." + tag.toLowerCase() + "@patient.test")
            .hospitalId(at.getId()).organizationId(at.getOrganization().getId())
            .user(user("xh.other", firstName))
            .build());
        register(other, at, "XHO" + firstName.charAt(0) + tag);
        return other;
    }

    // ── requests ───────────────────────────────────────────────────────────

    /** Sent as {@code who}, through the real filters, naming its hospital as the portal does. */
    protected static RequestPostProcessor as(Staff who) {
        return request -> {
            request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + who.token());
            request.addHeader("X-Hospital-Id", who.hospital().getId().toString());
            return csrf().postProcessRequest(request);
        };
    }

    /** A patient-portal caller: the patient's own account, with no hospital named. */
    protected RequestPostProcessor asPatient(Patient who) {
        String token = token(who.getUser().getUsername(), who.getUser().getId(), null, "PATIENT");
        idleSessions.touch(who.getUser().getId());
        return request -> {
            request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
            return csrf().postProcessRequest(request);
        };
    }

    /** One more active assignment for an existing account (a patient's account, a parent). */
    protected void assign(User user, Hospital at, String roleCode) {
        Role role = role(roleCode);
        assignments.save(UserRoleHospitalAssignment.builder()
            .assignmentCode("XH-" + UUID.randomUUID().toString().substring(0, 8))
            .description(roleCode + " assignment").user(user).hospital(at).role(role)
            .startDate(LocalDate.now()).assignedAt(LocalDateTime.now()).active(true).build());
    }

    // ── rows ───────────────────────────────────────────────────────────────

    private Organization organisation(String n) {
        return organizations.save(Organization.builder().name("Cross org " + n + " " + tag).code("XO" + n + tag)
            .type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
    }

    private Hospital hospital(String letter, Organization organisation) {
        return hospitals.save(Hospital.builder().name("Cross hospital " + letter + " " + tag)
            .code("XH" + letter + tag).city("Ouagadougou").country("Burkina Faso").address("1 Main St")
            .phoneNumber(phone()).email("xh" + letter.toLowerCase() + tag.toLowerCase() + "@hospital.test")
            .organization(organisation).active(true).build());
    }

    private Staff staff(StaffRole role, Hospital at) {
        User account = user("xh." + role.name().toLowerCase(), role.name());
        assign(account, at, role.code);
        idleSessions.touch(account.getId());
        return new Staff(role, account, at, token(account.getUsername(), account.getId(), at.getId(), role.code.substring(5)));
    }

    protected User user(String username, String firstName) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return users.save(User.builder().username(username + "-" + suffix).passwordHash("hashed-password")
            .email(username + "-" + suffix + "@cross.test").firstName(firstName).lastName("Cross" + tag)
            .phoneNumber(phone()).isActive(true).build());
    }

    private Role role(String code) {
        return roles.findByCode(code).orElseGet(() -> roles.save(Role.builder()
            .name(code).code(code).description(code + " role").build()));
    }

    protected static String phone() {
        return String.format("+2266%07d", PHONES.incrementAndGet());
    }

    // ── token minting (the shape CrossHospitalWriteSecurityIT uses) ────────

    protected static String token(String username, UUID appUserId, UUID hospitalId, String... realmRoles) {
        Instant now = Instant.now();
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
            .jwtID(UUID.randomUUID().toString())
            .issuer(OidcResourceServerIntegrationTest.TEST_ISSUER)
            .subject(UUID.randomUUID().toString())
            .audience(List.of(OidcResourceServerIntegrationTest.TEST_AUDIENCE))
            .issueTime(Date.from(now))
            .notBeforeTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(1800)))
            .claim("preferred_username", username)
            .claim("typ", "Bearer")
            .claim("azp", "hms-portal")
            .claim("appUserId", appUserId.toString())
            .claim("realm_access", Map.of("roles", List.of(realmRoles)));
        if (hospitalId != null) claims.claim("hospital_id", hospitalId.toString());
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("cross-hospital").build(), claims.build());
        try {
            jwt.sign(new RSASSASigner(KEYS.getPrivate()));
        } catch (JOSEException e) {
            throw new IllegalStateException("Failed to sign test JWT", e);
        }
        return jwt.serialize();
    }

    private static KeyPair rsaKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The decoder, resolver and hospital-context filter CrossHospitalWriteSecurityIT wires, over this class's key. */
    @TestConfiguration
    static class SignedKeycloakTokens {

        @Bean
        @Primary
        JwtDecoder oidcJwtDecoder() {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) KEYS.getPublic()).build();
            OAuth2TokenValidator<Jwt> validators = new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(OidcResourceServerIntegrationTest.TEST_ISSUER),
                new OidcResourceServerIntegrationTest.TestAudienceValidator(OidcResourceServerIntegrationTest.TEST_AUDIENCE));
            decoder.setJwtValidator(validators);
            return decoder;
        }

        @Bean
        @Primary
        BearerTokenResolver issuerAwareBearerTokenResolver() {
            return new IssuerAwareBearerTokenResolver(OidcResourceServerIntegrationTest.TEST_ISSUER);
        }

        @Bean
        KeycloakHospitalContextFilter keycloakHospitalContextFilter(KeycloakHospitalContextResolver resolver,
                                                                   ActingScopeResolver actingScopeResolver,
                                                                   IdleSessionGate idleSessionGate,
                                                                   TenantLifecycleGate tenantLifecycleGate,
                                                                   UserRepository userRepository) {
            return new KeycloakHospitalContextFilter(resolver, actingScopeResolver, idleSessionGate,
                tenantLifecycleGate, userRepository);
        }
    }
}
