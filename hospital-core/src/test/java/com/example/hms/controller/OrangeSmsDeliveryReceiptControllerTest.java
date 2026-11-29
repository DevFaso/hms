package com.example.hms.controller;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.hms.service.sms.SmsDeliveryReceiptService;
import com.example.hms.service.sms.SmsDeliveryReceiptService.ReceiptOutcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** QA D4712: Orange's delivery-receipt callback. Mocks only: nothing reaches Orange. */
@DisplayName("OrangeSmsDeliveryReceiptController")
class OrangeSmsDeliveryReceiptControllerTest {

    private static final String TOKEN = "0f1e2d3c4b5a69788796a5b4c3d2e1f0aa";
    private static final String PHONE = "+22670707070";
    private static final String PATH = OrangeSmsDeliveryReceiptController.PATH + "/";

    private SmsDeliveryReceiptService receipts;
    private ListAppender<ILoggingEvent> logs;
    private Logger logger;

    @BeforeEach
    void setUp() {
        receipts = mock(SmsDeliveryReceiptService.class);
        logger = (Logger) LoggerFactory.getLogger(OrangeSmsDeliveryReceiptController.class);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(logs);
    }

    private MockMvc mvc(String token, int perMinute) {
        return MockMvcBuilders.standaloneSetup(new OrangeSmsDeliveryReceiptController(receipts, token, perMinute))
            .build();
    }

    private static String receipt(String id, String status) {
        return "{\"deliveryInfoNotification\":{\"callbackData\":\"" + id + "\",\"deliveryInfo\":{\"address\":\"tel:"
            + PHONE + "\",\"deliveryStatus\":\"" + status + "\"}}}";
    }

    private static MockHttpServletRequestBuilder postTo(String token, String body) {
        return post(PATH + token).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    @DisplayName("a known message's receipt is applied and answered 200; the number is never logged")
    void appliesKnown() throws Exception {
        when(receipts.applyOrangeReceipt("abc-1", "DeliveredToTerminal")).thenReturn(ReceiptOutcome.APPLIED);

        mvc(TOKEN, 300).perform(postTo(TOKEN, receipt("abc-1", "DeliveredToTerminal")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ok"));

        verify(receipts).applyOrangeReceipt("abc-1", "DeliveredToTerminal");
        assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage)
            .noneMatch(m -> m.contains("70707070") || m.contains(TOKEN));
    }

    @Test
    @DisplayName("an unknown message id is acknowledged but stores nothing")
    void unknownAcknowledged() throws Exception {
        when(receipts.applyOrangeReceipt("zzz", "DeliveredToTerminal")).thenReturn(ReceiptOutcome.UNKNOWN_MESSAGE);

        mvc(TOKEN, 300).perform(postTo(TOKEN, receipt("zzz", "DeliveredToTerminal")))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ignored"));
    }

    @Test
    @DisplayName("a wrong token answers 404 and never reaches the service")
    void wrongToken() throws Exception {
        mvc(TOKEN, 300).perform(postTo(TOKEN + "x", receipt("abc", "DeliveredToTerminal")))
            .andExpect(status().isNotFound());
        mvc(TOKEN, 300).perform(postTo("guess", receipt("abc", "DeliveredToTerminal")))
            .andExpect(status().isNotFound());

        verify(receipts, never()).applyOrangeReceipt(any(), any());
    }

    @Test
    @DisplayName("with no token configured (dev) or one too short, every receipt answers 404")
    void offWithoutToken() throws Exception {
        mvc("", 300).perform(postTo("", receipt("abc", "DeliveredToTerminal")))
            .andExpect(status().isNotFound());
        mvc("short", 300).perform(postTo("short", receipt("abc", "DeliveredToTerminal")))
            .andExpect(status().isNotFound());

        verify(receipts, never()).applyOrangeReceipt(any(), any());
    }

    @Test
    @DisplayName("a body that is not a receipt is refused 400, and its content is not logged")
    void malformed() throws Exception {
        when(receipts.applyOrangeReceipt(any(), any())).thenReturn(ReceiptOutcome.MALFORMED);
        MockMvc mvc = mvc(TOKEN, 300);

        mvc.perform(postTo(TOKEN, "not json")).andExpect(status().isBadRequest());
        mvc.perform(postTo(TOKEN, receipt("abc", "Odd " + PHONE))).andExpect(status().isBadRequest());
        mvc.perform(postTo(TOKEN, "{\"x\":1}")).andExpect(status().isBadRequest());
        mvc.perform(postTo(TOKEN, "{\"pad\":\"" + "a".repeat(OrangeSmsDeliveryReceiptController.MAX_BODY_BYTES)
            + "\"}")).andExpect(status().isPayloadTooLarge());

        assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage)
            .noneMatch(m -> m.contains("70707070"));
    }

    @Test
    @DisplayName("past the per-caller rate limit a caller gets 429, checked before the token")
    void rateLimited() throws Exception {
        when(receipts.applyOrangeReceipt(any(), any())).thenReturn(ReceiptOutcome.UNCHANGED);
        MockMvc mvc = mvc(TOKEN, 2);

        mvc.perform(postTo(TOKEN, receipt("abc", "DeliveredToTerminal"))).andExpect(status().isOk());
        mvc.perform(postTo("wrong", receipt("abc", "DeliveredToTerminal"))).andExpect(status().isNotFound());
        mvc.perform(postTo(TOKEN, receipt("abc", "DeliveredToTerminal"))).andExpect(status().isTooManyRequests());

        verify(receipts, times(1)).applyOrangeReceipt(any(), any());
    }

    @Test
    @DisplayName("a failure while applying the receipt answers a fixed 503, and no log line anywhere holds the token")
    void failureNeverLogsTheToken() throws Exception {
        // A real service over a repository that fails, as during a database incident.
        com.example.hms.repository.platform.SmsDeliveryReceiptRepository repository =
            mock(com.example.hms.repository.platform.SmsDeliveryReceiptRepository.class);
        when(repository.lockByProviderMessageId(any(), any()))
            .thenThrow(new org.springframework.dao.PessimisticLockingFailureException("lock timeout"));
        SmsDeliveryReceiptService real = new SmsDeliveryReceiptService(repository, java.time.Clock.systemUTC(),
            TOKEN, 120, 30, 90);
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> all = new ListAppender<>();
        all.start();
        root.addAppender(all);
        try {
            MockMvc mvc = MockMvcBuilders.standaloneSetup(new OrangeSmsDeliveryReceiptController(real, TOKEN, 300))
                .setControllerAdvice(new com.example.hms.exception.GlobalExceptionHandler())
                .build();
            mvc.perform(postTo(TOKEN, receipt("abc-1", "DeliveredToTerminal")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("retry"));
        } finally {
            root.detachAppender(all);
        }
        assertThat(all.list).isNotEmpty();
        assertThat(all.list).allSatisfy(event -> {
            assertThat(event.getFormattedMessage()).doesNotContain(TOKEN);
            if (event.getThrowableProxy() != null) {
                assertThat(event.getThrowableProxy().getMessage()).doesNotContain(TOKEN);
            }
        });
    }

    @Test
    @DisplayName("a declared body over the limit is refused without being read")
    void declaredTooLargeIsNotRead() throws Exception {
        CountingStream stream = new CountingStream(new byte[0]);
        org.springframework.mock.web.MockHttpServletRequest request =
            streamed(stream, OrangeSmsDeliveryReceiptController.MAX_BODY_BYTES + 1L);

        var response = new OrangeSmsDeliveryReceiptController(receipts, TOKEN, 300).receive(TOKEN, request);

        assertThat(response.getStatusCode().value()).isEqualTo(413);
        assertThat(stream.read).isZero();
        verify(receipts, never()).applyOrangeReceipt(any(), any());
    }

    @Test
    @DisplayName("a body with no declared length is read at most one byte past the limit")
    void undeclaredBodyIsReadBounded() throws Exception {
        CountingStream stream = new CountingStream(new byte[OrangeSmsDeliveryReceiptController.MAX_BODY_BYTES * 50]);

        var response = new OrangeSmsDeliveryReceiptController(receipts, TOKEN, 300).receive(TOKEN, streamed(stream));

        assertThat(response.getStatusCode().value()).isEqualTo(413);
        assertThat(stream.read).isLessThanOrEqualTo(OrangeSmsDeliveryReceiptController.MAX_BODY_BYTES + 1);
        verify(receipts, never()).applyOrangeReceipt(any(), any());
    }

    @Test
    @DisplayName("a throttled or unauthenticated request never has its body read")
    void bodyReadOnlyAfterLimitAndToken() throws Exception {
        OrangeSmsDeliveryReceiptController controller = new OrangeSmsDeliveryReceiptController(receipts, TOKEN, 1);
        CountingStream wrongToken = new CountingStream(receipt("abc", "DeliveredToTerminal").getBytes());
        assertThat(controller.receive("wrong", streamed(wrongToken)).getStatusCode().value()).isEqualTo(404);
        CountingStream throttled = new CountingStream(receipt("abc", "DeliveredToTerminal").getBytes());
        assertThat(controller.receive(TOKEN, streamed(throttled)).getStatusCode().value()).isEqualTo(429);

        assertThat(wrongToken.read).isZero();
        assertThat(throttled.read).isZero();
    }

    @Test
    @DisplayName("a flood of new callers evicts idle buckets one at a time and never resets an active one")
    void floodNeverResetsActiveLimits() throws Exception {
        OrangeSmsDeliveryReceiptController controller = new OrangeSmsDeliveryReceiptController(receipts, TOKEN, 1, 3);
        when(receipts.applyOrangeReceipt(any(), any())).thenReturn(ReceiptOutcome.UNCHANGED);
        String body = receipt("abc", "DeliveredToTerminal");

        assertThat(controller.receive(TOKEN, from("198.51.100.1", body)).getStatusCode().value()).isEqualTo(200);
        assertThat(controller.receive(TOKEN, from("198.51.100.1", body)).getStatusCode().value()).isEqualTo(429);
        for (int i = 2; i < 40; i++) {
            controller.receive(TOKEN, from("203.0.113." + i, body));
            // The active caller keeps knocking: its bucket stays among the most recent, still empty.
            assertThat(controller.receive(TOKEN, from("198.51.100.1", body)).getStatusCode().value())
                .as("after %d new callers", i - 1).isEqualTo(429);
            assertThat(controller.trackedCallers()).isLessThanOrEqualTo(3);
        }
    }

    private static org.springframework.mock.web.MockHttpServletRequest from(String address, String body) {
        org.springframework.mock.web.MockHttpServletRequest request =
            new org.springframework.mock.web.MockHttpServletRequest("POST", PATH + TOKEN);
        request.setRemoteAddr(address);
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);
        request.setContent(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return request;
    }

    private static org.springframework.mock.web.MockHttpServletRequest streamed(CountingStream stream) {
        return streamed(stream, -1L);
    }

    /** A request whose body is {@code stream}, declaring {@code declared} bytes (-1: no length). */
    private static org.springframework.mock.web.MockHttpServletRequest streamed(CountingStream stream, long declared) {
        org.springframework.mock.web.MockHttpServletRequest request =
            new org.springframework.mock.web.MockHttpServletRequest("POST", PATH + TOKEN) {
                @Override
                public jakarta.servlet.ServletInputStream getInputStream() {
                    return stream;
                }

                @Override
                public long getContentLengthLong() {
                    return declared;
                }
            };
        request.setRemoteAddr("198.51.100.7");
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);
        return request;
    }

    /** A request body that counts the bytes the controller pulls from it. */
    private static final class CountingStream extends jakarta.servlet.ServletInputStream {
        private final java.io.ByteArrayInputStream in;
        int read;

        CountingStream(byte[] bytes) {
            this.in = new java.io.ByteArrayInputStream(bytes);
        }

        @Override
        public int read() {
            int b = in.read();
            if (b >= 0) {
                read++;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            int n = in.read(b, off, len);
            if (n > 0) {
                read += n;
            }
            return n;
        }

        @Override
        public boolean isFinished() {
            return in.available() == 0;
        }

        @Override
        public boolean isReady() {
            return true;
        }

        @Override
        public void setReadListener(jakarta.servlet.ReadListener listener) {
            // not used
        }
    }
}
