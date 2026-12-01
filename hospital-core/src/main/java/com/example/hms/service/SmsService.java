package com.example.hms.service;

public interface SmsService {
    void send(String phoneNumber, String message);

    /**
     * QA D4712: send, and say which provider accepted the message under which
     * id, so its delivery receipts can be tracked (V474). Null when nothing
     * real was sent (the mock); the id is null when the provider returns none.
     */
    default SmsSendReceipt sendTracked(String phoneNumber, String message) {
        send(phoneNumber, message);
        return null;
    }

    /** The provider that accepted a message and its id for it (null when it gave none). */
    record SmsSendReceipt(String provider, String messageId) {
    }

    /**
     * True only when messages actually reach a phone. The mock implementation
     * logs message bodies instead of sending — callers MUST check this before
     * routing anything secret (one-time credentials) through {@link #send}.
     */
    default boolean deliversRealSms() {
        return false;
    }
}
