package com.example.hms.service.watch;

import com.example.hms.enums.WatchRule;
import com.example.hms.security.ReadsOnly;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("Watch agents: what is noted of a request")
class WatchActivityInterceptorTest {

    private final WatchActivityLog activityLog =
        new WatchActivityLog(Clock.fixed(Instant.parse("2026-12-22T10:00:00Z"), ZoneOffset.UTC));

    private static WatchActivityInterceptor interceptor(WatchActivityLog log) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        if (log != null) {
            beans.addBean("log", log);
        }
        return new WatchActivityInterceptor(beans.getBeanProvider(WatchActivityLog.class));
    }

    private static void finish(WatchActivityInterceptor interceptor, String pattern, int status, Exception failure) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/billing-invoices/7f3c");
        request.setQueryString("search=Awa");
        request.setRemoteUser("cashier");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(status);
        interceptor.preHandle(request, response, new Object());
        interceptor.afterCompletion(request, response, new Object(), failure);
    }

    @Test
    void keepsThePatternAndNothingThatNamesAPerson() {
        finish(interceptor(activityLog), "/billing-invoices/{id}", 200, null);

        assertThat(noted()).singleElement().satisfies(activity -> {
            assertThat(activity.route()).isEqualTo("/billing-invoices/{id}");
            assertThat(activity.status()).isEqualTo(200);
            assertThat(activity.toString()).doesNotContain("7f3c", "Awa", "cashier");
        });
    }

    @Test
    void anExceptionThatLeftNoStatusIsAFailure() {
        finish(interceptor(activityLog), "/billing-invoices/{id}", 200, new IllegalStateException());

        assertThat(noted()).singleElement()
            .returns(WatchRule.SERVER_ERROR, WatchActivity::fault).returns(500, WatchActivity::status);
    }

    @Test
    void anAnswerThatBrokeHalfWayKeepsTheCodeAlreadySent() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/billing-invoices/7f3c");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/billing-invoices/{id}");
        MockHttpServletResponse response = new MockHttpServletResponse();
        WatchActivityInterceptor interceptor = interceptor(activityLog);
        interceptor.preHandle(request, response, new Object());
        response.setCommitted(true);
        interceptor.afterCompletion(request, response, new Object(), new IllegalStateException());

        assertThat(noted()).singleElement().satisfies(activity -> {
            assertThat(activity.status()).isEqualTo(200);
            assertThat(activity.failed()).isTrue();
            assertThat(activity.succeeded()).isFalse();
        });
    }

    @Test
    void notesNothingElsewhereAndNothingWhenTheAgentsAreOff() {
        finish(interceptor(activityLog), "/patients/{id}", 500, null);
        assertThat(noted()).isEmpty();

        assertThatCode(() -> finish(interceptor(null), "/billing-invoices/{id}", 500, null)).doesNotThrowAnyException();
    }

    @Test
    void aSearchSentAsAPostIsNotedAsARead() throws NoSuchMethodException {
        noted("search");
        noted("create");

        assertThat(noted())
            .extracting(WatchActivity::readsOnly).containsExactly(true, false);
    }

    private void noted(String endpoint) throws NoSuchMethodException {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/billing-invoices/search");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/billing-invoices/search");
        HandlerMethod handler = new HandlerMethod(new Endpoints(), endpoint);
        WatchActivityInterceptor interceptor = interceptor(activityLog);
        interceptor.preHandle(request, new MockHttpServletResponse(), handler);
        interceptor.afterCompletion(request, new MockHttpServletResponse(), handler, null);
    }

    static class Endpoints {
        @ReadsOnly("a search")
        public void search() {
            // Only its declaration is read.
        }

        public void create() {
            // Only its declaration is read.
        }
    }

    /** Through a real dispatch: the exception was handled, so only the request still knows about it. */
    @ParameterizedTest
    @CsvSource({"23503, true", "23502, true", "23505, false"})
    void aRecordTheDatabaseRefusesIsAServerFaultUnlessItIsADuplicate(String sqlState, boolean fault) throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Refused()).setControllerAdvice(new Answered())
            .addInterceptors(interceptor(activityLog)).build();
        mvc.perform(post("/pharmacy-sales").param("state", sqlState)).andExpect(status().isBadRequest());

        assertThat(noted()).singleElement()
            .satisfies(activity -> {
                assertThat(activity.failed()).isEqualTo(fault);
                assertThat(activity.fault()).isEqualTo(fault ? WatchRule.DATABASE_REFUSAL : null);
                assertThat(activity.succeeded()).isFalse();
                assertThat(activity.status()).as("what the caller was answered").isEqualTo(400);
            });
    }

    @RestController
    static class Refused {
        @PostMapping("/pharmacy-sales")
        void sell(@RequestParam("state") String state) {
            throw new DataIntegrityViolationException("refused", new SQLException("refused", state));
        }
    }

    @RestControllerAdvice
    static class Answered {
        @ExceptionHandler(DataIntegrityViolationException.class)
        ResponseEntity<Object> refused() {
            return ResponseEntity.badRequest().body("refused");
        }
    }

    @Test
    void theLogIsBounded() {
        WatchActivityInterceptor interceptor = interceptor(activityLog);
        for (int i = 0; i < WatchActivityLog.CAPACITY + 10; i++) {
            finish(interceptor, "/billing-invoices/{id}", 200, null);
        }
        assertThat(noted()).hasSize(WatchActivityLog.CAPACITY);
    }

    /** Everything this instance noted: what worked or was refused, and the failures not saved yet. */
    private List<WatchActivity> noted() {
        return Stream.concat(activityLog.between(LocalDateTime.MIN, LocalDateTime.MAX).stream(),
            activityLog.unsavedFailures().stream()).toList();
    }
}
