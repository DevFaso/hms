package com.example.hms.service.recordaccess;

import com.example.hms.payload.dto.recordaccess.RecordSharingOptOutDTO;

import java.util.Locale;
import java.util.UUID;

/**
 * E8 #52 — a patient's opt-out from cross-hospital reads. Their own hospital
 * keeps its access; only the treatment presumption across hospitals is
 * withdrawn. Every change emits a {@code CONSENT_UPDATE} audit row naming the
 * patient id only.
 */
public interface RecordSharingOptOutService {

    /** {@code actorUserId} decides the reach: the patient reaches their own row, staff reach their tenant. */
    RecordSharingOptOutDTO status(UUID patientId, UUID actorUserId, Locale locale);

    /** Idempotent by refusal: opting out twice is a 409, not a second row. */
    RecordSharingOptOutDTO optOut(UUID patientId, String reason, UUID actorUserId, Locale locale);

    /** Stamps {@code revokedAt}; the row stays for the disclosure report. */
    RecordSharingOptOutDTO revoke(UUID patientId, UUID actorUserId, Locale locale);

    /**
     * QA D4803 (r82): {@link #revoke} for a minor at the desk, with a parent or the legal guardian present. The
     * relationship and the document checked are stored on the row the re-opening ends, and audited (never the
     * document reference), with {@code minorCoApproved} when a 15-17-year-old agreed in person. The caller has
     * checked the patient's hospital and age, who recorded the opt-out, and the patient's agreement.
     */
    RecordSharingOptOutDTO revokeWithGuardian(UUID patientId, UUID actorUserId,
                                              com.example.hms.enums.GuardianRelationship relationship,
                                              com.example.hms.enums.IdentityDocumentType documentType,
                                              String documentReference, Boolean minorCoApproved, Locale locale);
}
