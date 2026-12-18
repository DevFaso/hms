package com.example.hms.payload.dto;

/**
 * QA R107-07: what an administrator may do with one assignment row, as the
 * server decides it. Each value names one endpoint of
 * {@code /user-role-hospital-assignments/{id}}; the portal shows the matching
 * button only when the row's {@code availableActions} lists it, so a button
 * the endpoint would refuse (a 404 for a row out of reach) is never offered.
 * The set is computed by the same predicates the endpoints refuse with
 * ({@code UserRoleHospitalAssignmentServiceImpl#availableActions}).
 */
public enum AssignmentAction {
    /** {@code PUT /{id}}: the row as it stands may be edited (the new values are checked on submit). */
    EDIT,
    /** {@code POST /{id}/regenerate-code}: a fresh activation code, sent again. */
    REGENERATE_CODE,
    /** {@code POST /{id}/resend-notification}: the pending activation sent again. */
    RESEND_ACTIVATION,
    /** {@code POST /{id}/activation-code}: the registrar is shown the pending code. */
    REVEAL_CODE,
    /** {@code PATCH /{id}/deactivate}: the row still grants access and may be switched off. */
    DEACTIVATE,
    /** {@code PUT /{id}} with {@code active=true}: a super-administrator switches the row back on. */
    REACTIVATE,
    /** {@code DELETE /{id}}: the row may be removed (records still pointing at it are named on refusal). */
    DELETE
}
