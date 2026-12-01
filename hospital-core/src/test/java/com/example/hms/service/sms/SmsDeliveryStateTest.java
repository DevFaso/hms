package com.example.hms.service.sms;

import com.example.hms.enums.platform.SmsDeliveryState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("SmsDeliveryState and DeliveryReceiptToken (QA D4712)")
class SmsDeliveryStateTest {

    @Test
    @DisplayName("every deliveryStatus Orange documents maps, case-insensitively; others do not")
    void mapsOrangeValues() {
        assertThat(SmsDeliveryState.fromOrange("DeliveredToTerminal")).contains(SmsDeliveryState.DELIVERED_TO_TERMINAL);
        assertThat(SmsDeliveryState.fromOrange("deliveredtonetwork")).contains(SmsDeliveryState.DELIVERED_TO_NETWORK);
        assertThat(SmsDeliveryState.fromOrange(" DeliveryUncertain ")).contains(SmsDeliveryState.DELIVERY_UNCERTAIN);
        assertThat(SmsDeliveryState.fromOrange("DeliveryImpossible")).contains(SmsDeliveryState.DELIVERY_IMPOSSIBLE);
        assertThat(SmsDeliveryState.fromOrange("MessageWaiting")).contains(SmsDeliveryState.MESSAGE_WAITING);
        assertThat(SmsDeliveryState.fromOrange("Delivered")).isEmpty();
        assertThat(SmsDeliveryState.fromOrange(null)).isEmpty();
    }

    @Test
    @DisplayName("states only move forward, and the two final outcomes never replace each other")
    void forwardOnly() {
        assertThat(SmsDeliveryState.ACCEPTED.canMoveTo(SmsDeliveryState.MESSAGE_WAITING)).isTrue();
        assertThat(SmsDeliveryState.NO_RECEIPT.canMoveTo(SmsDeliveryState.DELIVERED_TO_TERMINAL)).isTrue();
        assertThat(SmsDeliveryState.DELIVERED_TO_NETWORK.canMoveTo(SmsDeliveryState.MESSAGE_WAITING)).isFalse();
        assertThat(SmsDeliveryState.DELIVERED_TO_TERMINAL.canMoveTo(SmsDeliveryState.DELIVERY_IMPOSSIBLE)).isFalse();
        assertThat(SmsDeliveryState.DELIVERY_IMPOSSIBLE.canMoveTo(SmsDeliveryState.DELIVERED_TO_TERMINAL)).isFalse();
        assertThat(SmsDeliveryState.ACCEPTED.canMoveTo(SmsDeliveryState.NO_RECEIPT)).isFalse();
        assertThat(SmsDeliveryState.DELIVERED_TO_TERMINAL.isFinal()).isTrue();
        assertThat(SmsDeliveryState.DELIVERY_UNCERTAIN.isFinal()).isFalse();
    }

    @Test
    @DisplayName("the receipt token must be long, and is compared exactly")
    void token() {
        String token = "0123456789abcdef0123456789abcdef";
        assertThat(DeliveryReceiptToken.usable(token)).isTrue();
        assertThat(DeliveryReceiptToken.usable("short")).isFalse();
        assertThat(DeliveryReceiptToken.usable(null)).isFalse();
        assertThat(DeliveryReceiptToken.matches(token, token)).isTrue();
        assertThat(DeliveryReceiptToken.matches(token, token + "x")).isFalse();
        assertThat(DeliveryReceiptToken.matches(token, null)).isFalse();
        assertThat(DeliveryReceiptToken.matches("short", "short")).isFalse();
        assertThat(DeliveryReceiptToken.matches("", "")).isFalse();
    }
}
