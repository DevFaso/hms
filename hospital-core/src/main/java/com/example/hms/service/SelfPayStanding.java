package com.example.hms.service;

import com.example.hms.model.PatientInsurance;
import com.example.hms.service.billing.CoverageOrder;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * QA R97-01: the one reading of a patient's insurance at the front desk. A patient with no insurance by choice was
 * always an « insurance problem », so in a clinic where most patients pay for their own care the worklist was noise.
 * The desk records a self-pay declaration on the registration; every count, flag and worklist of insurance problems
 * asks here, so none of them can forget it.
 *
 * <p>The declaration counts only while no coverage is in force: it says « nobody else pays », and a coverage in
 * force says the opposite, so the coverage wins and its own problems (an ambiguous order) are still listed.
 */
public final class SelfPayStanding {

    public static final String MISSING_INSURANCE = "MISSING_INSURANCE";
    public static final String EXPIRED_INSURANCE = "EXPIRED_INSURANCE";
    public static final String NO_PRIMARY = "NO_PRIMARY";

    private SelfPayStanding() {
    }

    /** True when the patient pays for their own care: declared, and no coverage in force on {@code day}. */
    public static boolean selfPay(List<PatientInsurance> insurances, boolean declared, LocalDate day) {
        return declared && !hasCoverageInForce(insurances, day);
    }

    /**
     * Whether a declaration made at {@code declaredAt} still stands: a coverage recorded or renewed (any later
     * write of its row) after it replaced it, so the day that coverage lapses the patient is an expired insurance
     * again, not silently self-pay. The desk declares again if that is still the case.
     */
    public static boolean stands(LocalDateTime declaredAt, List<PatientInsurance> insurances) {
        if (declaredAt == null) {
            return false;
        }
        return insurances == null || insurances.stream()
                .noneMatch(i -> writtenAfter(i.getCreatedAt(), declaredAt) || writtenAfter(i.getUpdatedAt(), declaredAt));
    }

    private static boolean writtenAfter(LocalDateTime written, LocalDateTime declaredAt) {
        return written != null && written.isAfter(declaredAt);
    }

    public static boolean hasCoverageInForce(List<PatientInsurance> insurances, LocalDate day) {
        return insurances != null && insurances.stream().anyMatch(i -> CoverageOrder.inForceOn(i, day));
    }

    /**
     * The insurance problem the desk lists for the patient on {@code day}, or null when there is none: no coverage
     * on file, none in force, or several in force with no order between them. A self-pay patient has none.
     */
    public static String issueOf(List<PatientInsurance> insurances, boolean declared, LocalDate day) {
        if (selfPay(insurances, declared, day)) {
            return null;
        }
        if (insurances == null || insurances.isEmpty()) {
            return MISSING_INSURANCE;
        }
        if (!hasCoverageInForce(insurances, day)) {
            return EXPIRED_INSURANCE;
        }
        // QA D3250: the same order the invoice bills by (CoverageOrder).
        return CoverageOrder.ambiguous(insurances, day) ? NO_PRIMARY : null;
    }
}
