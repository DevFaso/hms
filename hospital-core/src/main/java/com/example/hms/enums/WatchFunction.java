package com.example.hms.enums;

import java.util.Optional;

/** A function a watch agent follows, and the routes that belong to it. */
public enum WatchFunction {
    DISPENSING(WatchAgentName.PHARMACY),
    STOCK(WatchAgentName.PHARMACY),
    PHARMACY_SALES(WatchAgentName.PHARMACY),
    INVOICES(WatchAgentName.BILLING),
    CASH_DESK(WatchAgentName.BILLING),
    INSURER_CLAIMS(WatchAgentName.BILLING);

    private final WatchAgentName agent;

    WatchFunction(WatchAgentName agent) {
        this.agent = agent;
    }

    public WatchAgentName agent() {
        return agent;
    }

    /** The function a matched route pattern belongs to; empty when no agent watches it. */
    public static Optional<WatchFunction> ofRoute(String pattern) {
        if (pattern == null) {
            return Optional.empty();
        }
        String route = pattern.startsWith("/api/") ? pattern.substring(4) : pattern;
        if (under(route, "/pharmacy/dispense")) {
            return Optional.of(DISPENSING);
        }
        if (under(route, "/pharmacy/stock-transactions") || under(route, "/pharmacy/stock-counts")) {
            return Optional.of(STOCK);
        }
        if (under(route, "/pharmacy-sales") || under(route, "/pharmacy/payments")) {
            return Optional.of(PHARMACY_SALES);
        }
        if (under(route, "/billing-invoices/insurer-claims")) {
            return Optional.of(INSURER_CLAIMS);
        }
        if (under(route, "/cash-sessions")) {
            return Optional.of(CASH_DESK);
        }
        if (under(route, "/billing-invoices")) {
            // Money taken or given back on an invoice is the cash desk's work.
            return Optional.of(route.contains("/payments") || route.contains("/refunds") ? CASH_DESK : INVOICES);
        }
        return Optional.empty();
    }

    private static boolean under(String route, String root) {
        return route.equals(root) || route.startsWith(root + "/");
    }
}
