package com.example.hms.payload.dto;

import java.util.Set;

/**
 * QA R108-01: what the desk's « Compte portail » card on the patient page may show and offer, as the server
 * decides it. The card read {@code /sms-status} on load, which answered 404 for every patient with no portal
 * invitation at the acting hospital, and offered « Afficher le code d'activation » and « Renvoyer l'activation »
 * whatever the endpoints would answer. It now reads this state first and shows a button only when
 * {@link #availableActions} lists it; the set is computed by the predicates the reveal and the re-send refuse
 * with ({@code UserRoleHospitalAssignmentServiceImpl#patientActivationState}).
 *
 * @param invitation       whether the patient has a portal invitation at the acting hospital, and its stage.
 *                         {@link Invitation#NONE} also stands for a patient of another hospital and a caller
 *                         without the desk role here: the same answer, so it names no patient the desk does not serve
 * @param availableActions {@link AssignmentAction#REVEAL_CODE} ({@code POST /code}) and
 *                         {@link AssignmentAction#RESEND_ACTIVATION} ({@code POST /resend}) when the endpoint takes
 *                         them; the re-send cooldown is still answered on submit, in words
 * @param sms              the latest activation SMS of the invitation, or null when none was tracked or there is no
 *                         invitation
 */
public record PatientPortalActivationStateDTO(
    Invitation invitation,
    Set<AssignmentAction> availableActions,
    PortalActivationSmsStatusDTO sms
) {

    /** The stage of the patient's portal invitation at the acting hospital. */
    public enum Invitation {
        /** No invitation the desk of the acting hospital may see. */
        NONE,
        /** Waiting for the patient's code. */
        PENDING,
        /** The patient activated the account. */
        CONFIRMED
    }

    /** The answer for a patient with no invitation here: nothing to show, nothing to offer. */
    public static PatientPortalActivationStateDTO none() {
        return new PatientPortalActivationStateDTO(Invitation.NONE, Set.of(), null);
    }
}
