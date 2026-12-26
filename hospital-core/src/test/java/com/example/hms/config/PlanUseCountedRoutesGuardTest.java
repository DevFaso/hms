package com.example.hms.config;

import com.example.hms.security.ReadsOnly;
import com.example.hms.service.subscription.HospitalPlanAccess;
import com.example.hms.testsupport.ControllerMappingRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * R115-P4b-L1: a search of invoices was counted as a use of the billing module.
 *
 * <p>Class: a request that only reads, counted as a use of a module a plan may not include. Every
 * POST, PUT and PATCH of every controller the plan report maps goes through the real interceptor
 * here. One that declares {@link ReadsOnly} records nothing, any other records its module, and the
 * billing routes that count are listed by name so that a new one is a decision somebody reads.
 * ({@code ReadOnlyPostGuardTest} keeps the declaration honest: a POST named as a read declares it.)
 */
@DisplayName("R115-P4b-L1: a read under POST is not a use of the module")
class PlanUseCountedRoutesGuardTest {

    /** The billing routes whose success counts as a use of the billing module. */
    private static final Set<String> BILLING_COUNTED = Set.of(
        "POST /billing-invoices",
        "PUT /billing-invoices/{id}",
        "POST /billing-invoices/{invoiceId}/payments",
        "POST /billing-invoices/{invoiceId}/adjustments",
        "POST /billing-invoices/{invoiceId}/adjustments/{adjustmentId}/reverse",
        "POST /billing-invoices/{invoiceId}/payments/{paymentId}/confirm",
        "POST /billing-invoices/{invoiceId}/payments/{paymentId}/reject",
        "POST /billing-invoices/{invoiceId}/payments/{paymentId}/reverse",
        "POST /billing-invoices/{id}/email");

    private record Route(String verb, String pattern, HandlerMethod handler) {
        String label() {
            return verb + " " + pattern;
        }

        String controller() {
            return handler.getBeanType().getSimpleName();
        }
    }

    private static List<Route> writeVerbRoutes() {
        List<Route> routes = new ArrayList<>();
        ControllerMappingRegistry.mapping().getHandlerMethods().forEach((info, handler) -> {
            for (RequestMethod verb : info.getMethodsCondition().getMethods()) {
                if (verb != RequestMethod.POST && verb != RequestMethod.PUT && verb != RequestMethod.PATCH) continue;
                for (String pattern : info.getPathPatternsCondition().getPatternValues()) {
                    routes.add(new Route(verb.name(), pattern, handler));
                }
            }
        });
        return routes;
    }

    /** The module the real interceptor records for a successful call of this route, or null. */
    private static String recorded(Route route) {
        HospitalPlanAccess plans = mock(HospitalPlanAccess.class);
        UUID hospital = UUID.randomUUID();
        when(plans.hospital()).thenReturn(hospital);
        PlanModuleInterceptor interceptor = new PlanModuleInterceptor(
            new StaticListableBeanFactory(Map.of("plans", plans)).getBeanProvider(HospitalPlanAccess.class));
        MockHttpServletRequest request = new MockHttpServletRequest(route.verb(), route.pattern());
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, route.pattern());
        interceptor.afterCompletion(request, new MockHttpServletResponse(), route.handler(), null);
        for (String module : com.example.hms.service.subscription.PlanModuleCatalogue.KEYS) {
            try {
                verify(plans, never()).recordUse(hospital, module);
            } catch (AssertionError counted) {
                return module;
            }
        }
        return null;
    }

    @Test
    @DisplayName("the invoice search records nothing; recording a payment records billing")
    void theInvoiceSearchIsNotAUse() {
        List<Route> routes = writeVerbRoutes();
        Route search = routes.stream().filter(r -> r.label().equals("POST /billing-invoices/search"))
            .findFirst().orElseThrow();
        Route payment = routes.stream().filter(r -> r.label().equals("POST /billing-invoices/{invoiceId}/payments"))
            .findFirst().orElseThrow();

        assertThat(recorded(search)).isNull();
        assertThat(recorded(payment)).isEqualTo("billing");
    }

    @Test
    @DisplayName("in every module, a declared read records nothing and a write records its module")
    void declaredReadsAreNeverCounted() {
        Set<String> countedReads = new TreeSet<>();
        Set<String> uncountedWrites = new TreeSet<>();
        int reads = 0;
        for (Route route : writeVerbRoutes()) {
            String module = PlanModuleInterceptor.CONTROLLERS.entrySet().stream()
                .filter(entry -> entry.getValue().contains(route.controller()))
                .map(Map.Entry::getKey).findFirst().orElse(null);
            if (module == null || module.equals("patient-portal") || route.pattern().startsWith("/me/patient/")) {
                continue; // the patient portal counts a visit of any kind, reads included, by design
            }
            boolean read = route.handler().hasMethodAnnotation(ReadsOnly.class);
            String counted = recorded(route);
            if (read) {
                reads++;
                if (counted != null) countedReads.add(route.label());
            } else if (!module.equals(counted)) {
                uncountedWrites.add(route.label());
            }
        }

        assertThat(countedReads).as("reads under POST that count as a use of a module").isEmpty();
        assertThat(uncountedWrites).as("writes of a mapped module that stopped counting").isEmpty();
        assertThat(reads).as("the walk met the declared reads of the mapped modules").isGreaterThanOrEqualTo(3);
    }

    @Test
    @DisplayName("the invoice routes that count are exactly the listed writes")
    void theCountedInvoiceRoutesAreListed() {
        Set<String> counted = new TreeSet<>();
        for (Route route : writeVerbRoutes()) {
            if (route.controller().equals("BillingInvoiceController") && recorded(route) != null) {
                counted.add(route.label());
            }
        }

        assertThat(counted).as("a new invoice route that counts as billing use is added here on purpose; "
            + "a read under POST declares @ReadsOnly instead").containsExactlyInAnyOrderElementsOf(BILLING_COUNTED);
    }
}
