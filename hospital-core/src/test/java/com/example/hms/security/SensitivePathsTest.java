package com.example.hms.security;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.hms.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** QA D4712 review: a secret path segment never reaches a log line or an error body. */
@DisplayName("SensitivePaths")
class SensitivePathsTest {

    private static final String TOKEN = "0f1e2d3c4b5a69788796a5b4c3d2e1f0aa";

    @Test
    @DisplayName("masks the receipt token in a path, with or without the context path, a query or a trailing slash")
    void masks() {
        assertThat(SensitivePaths.redact("/api/webhooks/orange-sms/delivery-receipts/" + TOKEN))
            .isEqualTo("/api/webhooks/orange-sms/delivery-receipts/***");
        assertThat(SensitivePaths.redact("uri=/webhooks/orange-sms/delivery-receipts/" + TOKEN + "?a=1"))
            .isEqualTo("uri=/webhooks/orange-sms/delivery-receipts/***?a=1");
        assertThat(SensitivePaths.redact("/webhooks/orange-sms/delivery-receipts/" + TOKEN + "/"))
            .isEqualTo("/webhooks/orange-sms/delivery-receipts/***/");
        assertThat(SensitivePaths.redact("/api/patients/123")).isEqualTo("/api/patients/123");
        assertThat(SensitivePaths.redact(null)).isNull();
    }

    /** Stands in for any failure at the receipt path that reaches the generic handler. */
    @RestController
    static class FailingReceiptEndpoint {
        @PostMapping("/webhooks/orange-sms/delivery-receipts/{token}")
        void fail(@PathVariable String token) {
            throw new PessimisticLockingFailureException("lock timeout");
        }
    }

    @RestController
    static class CrashingReceiptEndpoint {
        @PostMapping("/webhooks/orange-sms/delivery-receipts/{token}")
        void fail(@PathVariable String token) {
            throw new IllegalStateException("boom");
        }
    }

    @Test
    @DisplayName("the generic exception handler logs and answers the path without the token")
    void handlerNeverLogsTheToken() throws Exception {
        for (Object endpoint : new Object[] {new FailingReceiptEndpoint(), new CrashingReceiptEndpoint()}) {
            MockMvc mvc = MockMvcBuilders.standaloneSetup(endpoint)
                .setControllerAdvice(new GlobalExceptionHandler()).build();
            Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
            ListAppender<ILoggingEvent> all = new ListAppender<>();
            all.start();
            root.addAppender(all);
            MvcResult result;
            try {
                result = mvc.perform(post("/webhooks/orange-sms/delivery-receipts/" + TOKEN)).andReturn();
            } finally {
                root.detachAppender(all);
            }
            assertThat(result.getResponse().getStatus()).isGreaterThanOrEqualTo(400);
            assertThat(result.getResponse().getContentAsString()).doesNotContain(TOKEN);
            if (endpoint instanceof FailingReceiptEndpoint) {
                // The lock-failure handler logs the path: the line is there, without the token.
                assertThat(all.list).isNotEmpty();
            }
            assertThat(all.list).as(endpoint.getClass().getSimpleName())
                .allSatisfy(event -> assertThat(event.getFormattedMessage()).doesNotContain(TOKEN));
        }
    }
}
