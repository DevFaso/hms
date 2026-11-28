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
 * <p>They are not feature flags: nothing switches them on or off, they are not
 * listed on the feature-flag console, and the plan gate (which only reads flags)
 * never sees them. Each key has a name in the portal
 * ({@code shared/feature-key-labels.ts}).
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
