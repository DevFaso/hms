package com.example.hms.enums;

/** What a watch agent looks for. */
public enum WatchRule {
    /** A request answered 5xx. */
    SERVER_ERROR,
    /** A request that succeeded but took longer than the configured limit. */
    SLOW_RESPONSE,
    /** A fill saved from a stock lot with no stock movement beside it. */
    DISPENSE_WITHOUT_STOCK_MOVEMENT,
    /** Two identical payments by the same person within seconds. */
    DUPLICATE_PAYMENT;

    /** The severity a confirmed finding of this rule gets; a failed write outranks a failed read. */
    public WatchSeverity severity(String method) {
        return switch (this) {
            case DUPLICATE_PAYMENT -> WatchSeverity.CRITICAL;
            case DISPENSE_WITHOUT_STOCK_MOVEMENT -> WatchSeverity.HIGH;
            case SERVER_ERROR -> "GET".equals(method) ? WatchSeverity.MEDIUM : WatchSeverity.HIGH;
            case SLOW_RESPONSE -> WatchSeverity.LOW;
        };
    }
}
