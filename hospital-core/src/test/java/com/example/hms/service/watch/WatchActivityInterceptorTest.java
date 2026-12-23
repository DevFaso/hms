package com.example.hms.service.watch;

import com.example.hms.security.ReadsOnly;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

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

        assertThat(activityLog.between(LocalDateTime.MIN, LocalDateTime.MAX)).singleElement().satisfies(activity -> {
            assertThat(activity.route()).isEqualTo("/billing-invoices/{id}");
            assertThat(activity.status()).isEqualTo(200);
            assertThat(activity.toString()).doesNotContain("7f3c", "Awa", "cashier");
        });
    }

    @Test
    void anExceptionThatLeftNoStatusIsAFailure() {
        finish(interceptor(activityLog), "/billing-invoices/{id}", 200, new IllegalStateException());

        assertThat(activityLog.between(LocalDateTime.MIN, LocalDateTime.MAX)).singleElement().matches(WatchActivity::failed);
    }

    @Test
    void notesNothingElsewhereAndNothingWhenTheAgentsAreOff() {
        finish(interceptor(activityLog), "/patients/{id}", 500, null);
        assertThat(activityLog.between(LocalDateTime.MIN, LocalDateTime.MAX)).isEmpty();

        assertThatCode(() -> finish(interceptor(null), "/billing-invoices/{id}", 500, null)).doesNotThrowAnyException();
    }

    @Test
    void aSearchSentAsAPostIsNotedAsARead() throws NoSuchMethodException {
        noted("search");
        noted("create");

        assertThat(activityLog.between(LocalDateTime.MIN, LocalDateTime.MAX))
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

    @Test
    void theLogIsBounded() {
        WatchActivityInterceptor interceptor = interceptor(activityLog);
        for (int i = 0; i < WatchActivityLog.CAPACITY + 10; i++) {
            finish(interceptor, "/billing-invoices/{id}", 200, null);
        }
        assertThat(activityLog.between(LocalDateTime.MIN, LocalDateTime.MAX)).hasSize(WatchActivityLog.CAPACITY);
    }
}
