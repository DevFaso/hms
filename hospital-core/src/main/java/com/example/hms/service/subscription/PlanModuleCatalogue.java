package com.example.hms.service.subscription;

import java.util.List;

/**
 * QA D4700 (r82): the modules a subscription plan can name.
 *
 * <p>A plan describes what an organisation buys: the laboratory, the pharmacy,
 * imaging, maternity, billing and so on. The plan picker offered only the
 * platform's feature flags, so a plan could not name a module, and a plan that
 * already named one could no longer be saved. These keys are offered beside the
 * flags and accepted on a plan.
 *
 * <p>Module access is enforced by HospitalPlanAccess, independently of integration flags.
 * Labels live in shared/feature-key-labels.ts.
 */
public final class PlanModuleCatalogue {

    /** In the order the plan form lists them. */
    public static final List<String> KEYS = List.of(
        "admissions",
        "billing",
        "blood-bank",
        "emergency",
        "imaging",
        "lab",
        "maternity",
        "microbiology",
        "patient-portal",
        "pharmacy");

    private PlanModuleCatalogue() {
    }
}
