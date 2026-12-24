package com.example.hms.enums;

/** What a watch agent looks for. */
public enum WatchRule {
    /** A request answered 5xx. */
    SERVER_ERROR,
    /** A request the database refused, other than for a duplicate: people are told 400, but the server is at fault. */
    DATABASE_REFUSAL,
    /** A request that succeeded but took longer than the configured limit. */
    SLOW_RESPONSE,
    /** A fill saved from a stock lot with no stock movement beside it. */
    DISPENSE_WITHOUT_STOCK_MOVEMENT,
    /** Two identical payments by the same person within seconds. */
    DUPLICATE_PAYMENT;

    /** What a failure of an action gets, and so how one is told from a failed read afterwards. */
    public static final WatchSeverity FAILED_ACTION = WatchSeverity.HIGH;

    /** The severity a confirmed finding of this rule gets; a failed write outranks a failed read. */
    public WatchSeverity severity(boolean readsOnly) {
        return switch (this) {
            case DUPLICATE_PAYMENT -> WatchSeverity.CRITICAL;
            case DISPENSE_WITHOUT_STOCK_MOVEMENT -> WatchSeverity.HIGH;
            case SERVER_ERROR, DATABASE_REFUSAL -> readsOnly ? WatchSeverity.MEDIUM : FAILED_ACTION;
            case SLOW_RESPONSE -> WatchSeverity.LOW;
        };
    }
}
