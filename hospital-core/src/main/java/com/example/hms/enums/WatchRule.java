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
    DUPLICATE_PAYMENT,
    /** A medicine check that broke while an order was checked; whether that order was held or went on is not known. */
    CHECK_FAILED,
    /** A prescription with a signing time but no signer or no digest of what was signed. */
    SIGNED_WITHOUT_SIGNATURE,
    /** A released lab result flagged critical whose alert was never written. */
    CRITICAL_RESULT_WITHOUT_ALERT,
    /** A stay that was discharged, cancelled or closed by a death and still holds its bed. */
    CLOSED_STAY_HOLDS_BED,
    /** A transfusion one person checked alone, or whose bag or patient is not the request's. */
    TRANSFUSION_WITHOUT_SAFEGUARD,
    /** Several accounts locked after wrong passwords within minutes. */
    LOCKOUT_BURST;

    /** What a failure of an action gets, and so how one is told from a failed read afterwards. */
    public static final WatchSeverity FAILED_ACTION = WatchSeverity.HIGH;

    /** The severity a confirmed finding of this rule gets; a failed write outranks a failed read. */
    public WatchSeverity severity(boolean readsOnly) {
        return switch (this) {
            case DUPLICATE_PAYMENT -> WatchSeverity.CRITICAL;
            case DISPENSE_WITHOUT_STOCK_MOVEMENT, SIGNED_WITHOUT_SIGNATURE -> WatchSeverity.HIGH;
            // Nobody has to meet it twice: one order its check could not read is enough.
            case CHECK_FAILED -> FAILED_ACTION;
            case SERVER_ERROR, DATABASE_REFUSAL -> readsOnly ? WatchSeverity.MEDIUM : FAILED_ACTION;
            case CRITICAL_RESULT_WITHOUT_ALERT -> WatchSeverity.CRITICAL;
            case CLOSED_STAY_HOLDS_BED -> WatchSeverity.HIGH;
            case TRANSFUSION_WITHOUT_SAFEGUARD -> WatchSeverity.CRITICAL;
            // A burst happened or it did not: it need not happen twice.
            case LOCKOUT_BURST -> FAILED_ACTION;
            case SLOW_RESPONSE -> WatchSeverity.LOW;
        };
    }
}
