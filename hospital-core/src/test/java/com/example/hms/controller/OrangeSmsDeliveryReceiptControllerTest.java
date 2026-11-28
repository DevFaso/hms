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
        mvc.perform(postTo(TOKEN, "{\"pad\":\"" + "a".repeat(OrangeSmsDeliveryReceiptController.MAX_BODY_CHARS)
            + "\"}")).andExpect(status().isBadRequest());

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
}
