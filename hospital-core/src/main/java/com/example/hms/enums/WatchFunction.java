package com.example.hms.enums;

import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/** A function a watch agent follows, and the routes that belong to it. */
public enum WatchFunction {
    DISPENSING(WatchAgentName.PHARMACY),
    STOCK(WatchAgentName.PHARMACY),
    PHARMACY_SALES(WatchAgentName.PHARMACY),
    INVOICES(WatchAgentName.BILLING),
    CASH_DESK(WatchAgentName.BILLING),
    INSURER_CLAIMS(WatchAgentName.BILLING),
    PRESCRIPTIONS(WatchAgentName.PRESCRIBING),
    REFILLS(WatchAgentName.PRESCRIBING),
    MEDICINE_CHECKS(WatchAgentName.PRESCRIBING),
    LAB_ORDERS(WatchAgentName.LAB),
    LAB_RESULTS(WatchAgentName.LAB),
    LAB_BENCH(WatchAgentName.LAB),
    ADMISSIONS(WatchAgentName.STAYS),
    DISCHARGES(WatchAgentName.STAYS),
    TRANSFERS(WatchAgentName.STAYS),
    BLOOD_STOCK(WatchAgentName.BLOOD_BANK),
    BLOOD_REQUESTS(WatchAgentName.BLOOD_BANK),
    TRANSFUSIONS(WatchAgentName.BLOOD_BANK),
    SIGNING_IN(WatchAgentName.SIGN_IN),
    SECOND_STEP(WatchAgentName.SIGN_IN),
    ACCOUNT_ACCESS(WatchAgentName.SIGN_IN);

    private static final String TRANSFUSION_ROOT = "/transfusions";
    private static final Map<String, WatchFunction> ROOTS = Map.ofEntries(
        Map.entry("/pharmacy/dispense", DISPENSING),
        Map.entry("/pharmacy/routing", DISPENSING),
        Map.entry("/pharmacy/billing-deferrals", DISPENSING),
        Map.entry("/pharmacy/inventory", STOCK),
        Map.entry("/pharmacy/ward-stock", STOCK),
        Map.entry("/pharmacy/stock-lots", STOCK),
        Map.entry("/pharmacy/stock-transactions", STOCK),
        Map.entry("/pharmacy/stock-counts", STOCK),
        Map.entry("/pharmacy/controlled-register", STOCK),
        Map.entry("/pharmacy-sales", PHARMACY_SALES),
        Map.entry("/pharmacy/payments", PHARMACY_SALES),
        Map.entry("/pharmacy/refunds", PHARMACY_SALES),
        Map.entry("/pharmacy/reconciliation", PHARMACY_SALES),
        Map.entry("/pharmacy/claims", INSURER_CLAIMS),
        Map.entry("/cash-sessions", CASH_DESK),
        Map.entry("/invoices", INVOICES),
        Map.entry("/invoice-items", INVOICES),
        Map.entry("/prescriptions", PRESCRIPTIONS),
        Map.entry("/medication-history", PRESCRIPTIONS),
        Map.entry("/refills", REFILLS),
        Map.entry("/cds-services", MEDICINE_CHECKS),
        Map.entry("/cds-acknowledgements", MEDICINE_CHECKS),
        Map.entry("/lab-orders", LAB_ORDERS),
        Map.entry("/lab-specimens", LAB_ORDERS),
        Map.entry("/lab-results", LAB_RESULTS),
        Map.entry("/micro-cultures", LAB_RESULTS),
        Map.entry("/lab/instruments", LAB_BENCH),
        Map.entry("/lab/inventory", LAB_BENCH),
        Map.entry("/lab/hl7", LAB_BENCH),
        Map.entry("/lab-qc-events", LAB_BENCH),
        Map.entry("/lab-qc-targets", LAB_BENCH),
        Map.entry("/admissions", ADMISSIONS),
        Map.entry("/order-sets", ADMISSIONS),
        Map.entry("/discharge-approvals", DISCHARGES),
        Map.entry("/discharge-summaries", DISCHARGES),
        Map.entry("/transfers", TRANSFERS),
        Map.entry("/auth/login", SIGNING_IN),
        Map.entry("/auth/logout", SIGNING_IN),
        Map.entry("/auth/session", SIGNING_IN),
        Map.entry("/auth/verify-password", SIGNING_IN),
        Map.entry("/auth/mfa", SECOND_STEP),
        Map.entry("/auth/password", ACCOUNT_ACCESS),
        Map.entry("/auth/username", ACCOUNT_ACCESS),
        Map.entry("/auth/request-reset", ACCOUNT_ACCESS),
        Map.entry("/auth/reset-password", ACCOUNT_ACCESS),
        Map.entry("/auth/me", ACCOUNT_ACCESS),
        Map.entry("/auth/credentials", ACCOUNT_ACCESS));

    private final WatchAgentName agent;

    WatchFunction(WatchAgentName agent) {
        this.agent = agent;
    }

    public WatchAgentName agent() {
        return agent;
    }

    /** The function a matched route pattern belongs to; empty when no agent watches it (docs/watch-agents.md). */
    public static Optional<WatchFunction> ofRoute(String pattern) {
        if (pattern == null) {
            return Optional.empty();
        }
        String route = pattern.startsWith("/api/") ? pattern.substring(4) : pattern;
        if (under(route, "/billing-invoices")) {
            return Optional.of(ofInvoiceRoute(route));
        }
        if (under(route, TRANSFUSION_ROOT)) {
            return Optional.of(ofTransfusionRoute(route));
        }
        return ROOTS.entrySet().stream().filter(root -> under(route, root.getKey())).map(Map.Entry::getValue).findFirst();
    }

    /** Money taken or given back on an invoice is the cash desk's work, and what an insurer owes is claims work. */
    private static WatchFunction ofInvoiceRoute(String route) {
        if (under(route, "/billing-invoices/insurer-claims") || route.contains("/payer-shares")
            || route.contains("/pre-authorisation")) {
            return INSURER_CLAIMS;
        }
        return route.contains("/payments") || route.contains("/refunds") ? CASH_DESK : INVOICES;
    }

    /** The bags and the blood groups are the stock's, what is given at the bedside is a transfusion, the rest a request. */
    private static WatchFunction ofTransfusionRoute(String route) {
        if (Stream.of("/units", "/stock-levels", "/blood-groups", "/antibody-workups", "/antibody-status")
            .anyMatch(part -> under(route, TRANSFUSION_ROOT + part))) {
            return BLOOD_STOCK;
        }
        return Stream.of("/administrations", "/reactions", "/verifier-candidates")
            .anyMatch(part -> under(route, TRANSFUSION_ROOT + part)) ? TRANSFUSIONS : BLOOD_REQUESTS;
    }

    private static boolean under(String route, String root) {
        return route.equals(root) || route.startsWith(root + "/");
    }
}
