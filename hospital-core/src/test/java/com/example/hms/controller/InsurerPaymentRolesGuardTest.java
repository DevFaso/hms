package com.example.hms.controller;

import com.example.hms.controller.pharmacy.PharmacyClaimController;
import com.example.hms.service.pharmacy.PharmacyClaimExportService;
import com.example.hms.service.pharmacy.PharmacyClaimService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Owner's decision of 2026-11-26: an insurer payment is recorded only by the hospital admin or the accountant, never
 * by a till or billing role. Pharmacy claims ({@code /pay}, {@code /credit-cleared}) follow it as invoice claims do:
 * a real method-security matrix on the pharmacy endpoints, and a guard over every insurer-payment endpoint of both
 * controllers, so a new one cannot be opened to a wider role.
 */
@AutoConfigureMockMvc(addFilters = false)
@WebMvcTest(
    controllers = PharmacyClaimController.class,
    excludeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = "com\\.example\\.hms\\.security\\..*"))
@Import(InsurerPaymentRolesGuardTest.MethodSecurity.class)
@DisplayName("Insurer payments: only the hospital admin and the accountant record them")
class InsurerPaymentRolesGuardTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class MethodSecurity {
    }

    @Autowired private MockMvc mockMvc;
    @MockitoBean private PharmacyClaimService claimService;
    @MockitoBean private PharmacyClaimExportService exportService;

    private static final Set<String> PAYMENT_ROLES = Set.of("ACCOUNTANT", "HOSPITAL_ADMIN");
    private static final List<String> EVERY_ROLE = List.of("SUPER_ADMIN", "HOSPITAL_ADMIN", "ACCOUNTANT",
        "BILLING_SPECIALIST", "CLAIMS_REVIEWER", "PHARMACIST", "RECEPTIONIST", "DOCTOR", "NURSE", "PATIENT");
    private static final Pattern ROLE_NAME = Pattern.compile("'(?:ROLE_)?([A-Z_]+)'");
    private static final Pattern PAYMENT_PATH = Pattern.compile("(?i)/pay\\b|/pay$|payment|credit-cleared");

    @AfterEach
    void clearCaller() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("pharmacy /pay and /credit-cleared: the till and the claims reviewer get 403, the admin and the accountant pass")
    void pharmacyPaymentEndpointsAreFinanceOnly() throws Exception {
        UUID id = UUID.randomUUID();
        for (String path : List.of("/pharmacy/claims/" + id + "/pay", "/pharmacy/claims/" + id + "/credit-cleared")) {
            for (String role : EVERY_ROLE) {
                SecurityContextHolder.getContext().setAuthentication(
                    new TestingAuthenticationToken("someone", "n/a", "ROLE_" + role));
                int code = mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andReturn().getResponse().getStatus();
                if (PAYMENT_ROLES.contains(role)) {
                    assertThat(code).as(path + " as " + role).isNotIn(401, 403, 404, 405);
                } else {
                    assertThat(code).as(path + " as " + role).isEqualTo(403);
                }
            }
        }
    }

    @Test
    @DisplayName("pharmacy /accept and /reject keep the wider payer-decision desk")
    void acceptAndRejectKeepTheDecisionDesk() throws Exception {
        UUID id = UUID.randomUUID();
        for (String action : List.of("accept", "reject")) {
            SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("someone", "n/a", "ROLE_BILLING_SPECIALIST"));
            int code = mockMvc.perform(post("/pharmacy/claims/" + id + "/" + action)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"rejectionReason\":\"x\"}"))
                .andReturn().getResponse().getStatus();
            assertThat(code).as(action).isNotIn(401, 403);
        }
    }

    @Test
    @DisplayName("guard: every insurer-payment write endpoint (pharmacy and invoice claims) is limited to the admin and the accountant")
    void everyInsurerPaymentEndpointIsFinanceOnly() {
        List<String> found = new ArrayList<>();
        for (Class<?> controller : List.of(PharmacyClaimController.class, InsurerClaimController.class)) {
            String base = String.join("", AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class).value());
            for (Method method : controller.getDeclaredMethods()) {
                RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
                if (mapping == null || Arrays.stream(mapping.method()).noneMatch(m -> m.name().equals("POST"))) {
                    continue;
                }
                String path = base + String.join("", mapping.value());
                if (!PAYMENT_PATH.matcher(path).find()) {
                    continue;
                }
                PreAuthorize rule = method.getAnnotation(PreAuthorize.class);
                assertThat(rule).as(path + " must be secured").isNotNull();
                assertThat(rolesOf(rule.value())).as(path).isEqualTo(new TreeSet<>(PAYMENT_ROLES));
                found.add(path);
            }
        }
        assertThat(found).anyMatch(p -> p.endsWith("/pay")).anyMatch(p -> p.endsWith("/credit-cleared"))
            .anyMatch(p -> p.endsWith("/payments")).anyMatch(p -> p.endsWith("/reverse"));
    }

    private static Set<String> rolesOf(String expression) {
        Set<String> roles = new TreeSet<>();
        Matcher matcher = ROLE_NAME.matcher(expression);
        while (matcher.find()) {
            roles.add(matcher.group(1));
        }
        return roles;
    }
}
