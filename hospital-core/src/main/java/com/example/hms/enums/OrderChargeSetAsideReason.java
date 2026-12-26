package com.example.hms.enums;

/** Why a cashier takes an order off the list of orders to bill. */
public enum OrderChargeSetAsideReason {
    /** The order is already on an invoice typed by hand. */
    BILLED_BY_HAND,
    /** The hospital does not charge for it. */
    NOT_CHARGED
}
