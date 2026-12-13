package com.example.hms.security;

import com.example.hms.config.SecurityConstants;

import java.util.Set;

/**
 * Finding CR5 (owner's policy of 2026-12-10): the one definition of who may witness an act on a
 * controlled drug. A witness is a second health professional who can vouch for what was counted, handed over,
 * destroyed or given: a pharmacist, a nurse, a midwife or a doctor, or one of the two pharmacy roles that already
 * checked controlled stock (the pharmacy verifier and the store manager, who keep the register day to day).
 *
 * <p>An administrative role is never one of them: the hospital administrator, the organisation administrator and
 * the super-admin run the establishment, they do not handle the drug. Every witness check of a controlled drug
 * reads its roles from here ({@code ControlledStockWitness} for stock, {@code ControlledAdministrationWitness} for
 * a dose), and {@code ControlledDrugWitnessRolesGuardTest} keeps it so.
 */
public final class ControlledDrugWitnessRoles {

    /** The clinicians: the witnesses of a dose, and of a stock movement where the pharmacy has no second person. */
    public static final Set<String> CLINICIAN_ROLE_CODES = Set.of(
        SecurityConstants.ROLE_NURSE, SecurityConstants.ROLE_MIDWIFE, SecurityConstants.ROLE_DOCTOR);

    /** The pharmacy's own staff: the witnesses of a stock movement in their own right. */
    public static final Set<String> PHARMACY_ROLE_CODES = Set.of(
        SecurityConstants.ROLE_PHARMACIST, SecurityConstants.ROLE_PHARMACY_VERIFIER,
        SecurityConstants.ROLE_STORE_MANAGER);

    /** Everyone who may ever be named as the witness of a controlled drug: the two sets above, nobody else. */
    public static final Set<String> ALL_ROLE_CODES = Set.of(
        SecurityConstants.ROLE_NURSE, SecurityConstants.ROLE_MIDWIFE, SecurityConstants.ROLE_DOCTOR,
        SecurityConstants.ROLE_PHARMACIST, SecurityConstants.ROLE_PHARMACY_VERIFIER,
        SecurityConstants.ROLE_STORE_MANAGER);

    private ControlledDrugWitnessRoles() {
    }
}
