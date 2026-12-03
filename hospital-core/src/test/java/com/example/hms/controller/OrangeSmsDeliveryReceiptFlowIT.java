package com.example.hms.controller;

import com.example.hms.BaseIT;
import com.example.hms.enums.platform.SmsDeliveryState;
import com.example.hms.model.platform.SmsDeliveryReceipt;
import com.example.hms.repository.platform.SmsDeliveryReceiptRepository;
import com.example.hms.service.sms.SmsDeliveryReceiptService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * QA D4712, end to end through the real security chain and database: an
 * anonymous receipt with the right token (and no CSRF token, as Orange sends
 * none) updates a tracked message; everything else changes nothing. No SMS is
 * sent: the tracked row is written directly.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "hms.test.context=orange-sms-delivery-receipts",
    "app.orange-sms.delivery-receipt-token=" + OrangeSmsDeliveryReceiptFlowIT.TOKEN
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@DisplayName("Orange delivery receipts, end to end")
class OrangeSmsDeliveryReceiptFlowIT extends BaseIT {

    static final String TOKEN = "it-0123456789abcdef0123456789abcdef";

    @Autowired private MockMvc mvc;
    @Autowired private SmsDeliveryReceiptRepository repository;
    @Autowired private SmsDeliveryReceiptService service;

    @AfterEach
    void clean() {
        repository.deleteAll();
    }

    private SmsDeliveryReceipt tracked(String messageId, LocalDateTime acceptedAt) {
        return repository.save(SmsDeliveryReceipt.builder()
            .provider("orange").providerMessageId(messageId).purpose(SmsDeliveryReceipt.PURPOSE_ACTIVATION)
            .recipientMasked("+226*****56").state(SmsDeliveryState.ACCEPTED)
            .acceptedAt(acceptedAt).stateChangedAt(acceptedAt).build());
    }

    private static String receipt(String id, String status) {
        return "{\"deliveryInfoNotification\":{\"callbackData\":\"" + id + "\",\"deliveryInfo\":{"
            + "\"address\":\"tel:+22670707070\",\"deliveryStatus\":\"" + status + "\"}}}";
    }

    private org.springframework.test.web.servlet.ResultActions send(String token, String body) throws Exception {
        return mvc.perform(post("/webhooks/orange-sms/delivery-receipts/" + token)
            .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    @DisplayName("the right token updates the tracked message once; repeats and late earlier states change nothing")
    void appliesOnce() throws Exception {
        String id = UUID.randomUUID().toString();
        SmsDeliveryReceipt row = tracked(id, LocalDateTime.now());

        send(TOKEN, receipt(id, "DeliveredToTerminal")).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ok"));
        send(TOKEN, receipt(id, "DeliveredToTerminal")).andExpect(status().isOk());
        send(TOKEN, receipt(id, "MessageWaiting")).andExpect(status().isOk());

        SmsDeliveryReceipt after = repository.findById(row.getId()).orElseThrow();
        assertThat(after.getState()).isEqualTo(SmsDeliveryState.DELIVERED_TO_TERMINAL);
        assertThat(after.getReceiptCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("an unknown message id is acknowledged and stores nothing")
    void unknownStoresNothing() throws Exception {
        send(TOKEN, receipt(UUID.randomUUID().toString(), "DeliveredToTerminal"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ignored"));

        assertThat(repository.count()).isZero();
    }

    @Test
    @DisplayName("a wrong token answers 404 and the message is untouched")
    void wrongToken() throws Exception {
        String id = UUID.randomUUID().toString();
        SmsDeliveryReceipt row = tracked(id, LocalDateTime.now());

        send(TOKEN.substring(1), receipt(id, "DeliveryImpossible")).andExpect(status().isNotFound());

        assertThat(repository.findById(row.getId()).orElseThrow().getState()).isEqualTo(SmsDeliveryState.ACCEPTED);
    }

    @Test
    @DisplayName("the sweep marks a message with no receipt NO_RECEIPT, and a late receipt still lands")
    void sweepThenLateReceipt() throws Exception {
        String id = UUID.randomUUID().toString();
        SmsDeliveryReceipt old = tracked(id, LocalDateTime.now().minusHours(1));
        SmsDeliveryReceipt fresh = tracked(UUID.randomUUID().toString(), LocalDateTime.now());

        service.sweep();

        assertThat(repository.findById(old.getId()).orElseThrow().getState()).isEqualTo(SmsDeliveryState.NO_RECEIPT);
        assertThat(repository.findById(fresh.getId()).orElseThrow().getState()).isEqualTo(SmsDeliveryState.ACCEPTED);

        send(TOKEN, receipt(id, "DeliveryImpossible")).andExpect(status().isOk());
        assertThat(repository.findById(old.getId()).orElseThrow().getState())
            .isEqualTo(SmsDeliveryState.DELIVERY_IMPOSSIBLE);
    }
}
