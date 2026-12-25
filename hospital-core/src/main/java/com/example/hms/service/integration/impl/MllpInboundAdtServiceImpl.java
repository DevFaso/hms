package com.example.hms.service.integration.impl;

import com.example.hms.utility.PatientIdentityRules;
import com.example.hms.enums.empi.EmpiAliasType;
import com.example.hms.enums.integration.IntegrationMessageDirection;
import com.example.hms.enums.integration.IntegrationMessageStatus;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.empi.EmpiIdentityResponseDTO;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.service.empi.EmpiService;
import com.example.hms.service.integration.MllpInboundAdtService;
import com.example.hms.service.integration.MllpInboundAdtVisitProjectionService;
import com.example.hms.service.integration.MllpInboundAdtVisitProjectionService.VisitProjectionResult;
import com.example.hms.service.integration.MllpInboundOutcome;
import com.example.hms.service.integration.message.IntegrationMessageRecorder;
import com.example.hms.service.integration.message.MllpRecordingContext;
import com.example.hms.utility.Hl7FieldBounds;
import com.example.hms.utility.Hl7v2MessageBuilder.ParsedAdtMessage;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
public class MllpInboundAdtServiceImpl implements MllpInboundAdtService {

    private final EmpiService empiService;
    private final PatientRepository patientRepository;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final MllpInboundAdtVisitProjectionService visitProjection;
    // Last so existing positional constructor calls only append.
    private final IntegrationMessageRecorder messageRecorder;

    @Override
    @Transactional
    public MllpInboundOutcome processAdt(ParsedAdtMessage parsed,
                                         Hospital receivingHospital,
                                         String sendingApplication,
                                         String sendingFacility) {
        return processAdt(parsed, receivingHospital, sendingApplication, sendingFacility, null);
    }

    @Override
    @Transactional
    public MllpInboundOutcome processAdt(ParsedAdtMessage parsed,
                                         Hospital receivingHospital,
                                         String sendingApplication,
                                         String sendingFacility,
                                         String messageControlId) {
        if (parsed == null || !StringUtils.hasText(parsed.mrn())) {
            log.warn("MLLP ADT rejected — missing PID-3 MRN (sender={}/{} hospital={})",
                sendingApplication, sendingFacility,
                receivingHospital != null ? receivingHospital.getId() : null);
            return MllpInboundOutcome.REJECTED_INVALID;
        }
        if (receivingHospital == null || receivingHospital.getId() == null) {
            log.warn("MLLP ADT rejected — no resolved hospital (sender={}/{})",
                sendingApplication, sendingFacility);
            return MllpInboundOutcome.REJECTED_INVALID;
        }

        // Every demographic this message would write, held to its column
        // before anything is looked up - decided on the message alone, so the
        // answer says nothing about any tenant. Refused, not truncated: a cut
        // name is a different name stored as if it were the one sent. Until
        // this check an over-width value failed at flush as a generic server
        // error with no dead letter, and the sender retried it for ever.
        String overWidth = firstOverWidthDemographic(parsed);
        if (overWidth != null) {
            log.warn("MLLP ADT rejected — {} (sender={}/{} hospital={} event={})",
                overWidth, sendingApplication, sendingFacility,
                receivingHospital.getId(), parsed.triggerEvent());
            recordReject(parsed, receivingHospital, sendingApplication, sendingFacility,
                messageControlId, overWidth);
            return MllpInboundOutcome.REJECTED_INVALID;
        }

        String mrn = parsed.mrn().trim();
        Optional<EmpiIdentityResponseDTO> identity =
            empiService.findIdentityByAlias(EmpiAliasType.MRN, mrn);
        if (identity.isEmpty() || identity.get().getPatientId() == null) {
            // No MRN in the log line: PID-3 is PHI wherever the log ends up.
            log.warn("MLLP ADT rejected — PID-3 unknown to EMPI (sender={}/{} hospital={} event={})",
                sendingApplication, sendingFacility,
                receivingHospital.getId(), parsed.triggerEvent());
            recordReject(parsed, receivingHospital, sendingApplication, sendingFacility,
                messageControlId, "PID-3 not found");
            return MllpInboundOutcome.REJECTED_NOT_FOUND;
        }

        UUID patientId = identity.get().getPatientId();
        // PatientRepository.findById() is tenant-scoped via
        // TenantAwareJpaRepository and would return empty in this MLLP
        // path because no HospitalContext is set on the worker thread.
        // findByIdUnscoped bypasses that filter; the cross-tenant
        // PatientHospitalRegistration gate below is what actually
        // enforces "this sender is allowed to update this patient".
        Optional<Patient> patientOpt = patientRepository.findByIdUnscoped(patientId);
        if (patientOpt.isEmpty()) {
            // EMPI has the alias but the patient row is gone — data
            // inconsistency, treat as not-found rather than crashing.
            // Debt of #1802: a message is named by its control id; no patient id goes to the log.
            log.warn("MLLP ADT — PID-3 resolved to an identity with no Patient row (msgCtrlId={})",
                MllpRecordingContext.quotedControlId(messageControlId));
            recordReject(parsed, receivingHospital, sendingApplication, sendingFacility,
                messageControlId, "EMPI alias without a patient row");
            return MllpInboundOutcome.REJECTED_NOT_FOUND;
        }
        Patient patient = patientOpt.get();

        // Cross-tenant gate: the allowlisted hospital must already have
        // this patient registered. Reject otherwise — a sender at
        // hospital B cannot push demographic updates for a patient who
        // is only known to hospital A.
        //
        // The rejection is REJECTED_NOT_FOUND, exactly what an MRN no
        // hospital has ever heard of returns, and the dispatcher builds
        // one ACK for both. It used to be REJECTED_CROSS_TENANT → AR,
        // and the difference between that AR and this AE was a read
        // primitive: an allowlisted sender could send one A08 per
        // candidate MRN and collect the MRNs that exist in hospitals it
        // cannot see. Same fix the ORU^R01 path took in #715.
        // OPEN QUESTION, not a decision (the same one is noted on
        // MllpInboundMergeServiceImpl.isRegisteredHere): this accepts an
        // INACTIVE registration - findByPatientIdAndHospitalId, not the
        // ...AndActiveTrue variant - so a patient whose registration here was
        // closed is still writable by this hospital's sender. There is an
        // argument for it (corrections arrive after a transfer, and this only
        // updates demographics on a record the hospital already holds) and
        // one against (a closed registration is how a tenant says "not ours
        // any more"). Never decided; surfaced rather than changed here.
        boolean registered = registrationRepository
            .findByPatientIdAndHospitalId(patient.getId(), receivingHospital.getId())
            .isPresent();
        if (!registered) {
            log.warn("MLLP ADT cross-tenant reject — the patient is not registered at hospital={} "
                + "(sender={}/{} msgCtrlId={})",
                receivingHospital.getId(),
                sendingApplication, sendingFacility, MllpRecordingContext.quotedControlId(messageControlId));
            recordReject(parsed, receivingHospital, sendingApplication, sendingFacility,
                messageControlId, "cross-tenant rejection");
            return MllpInboundOutcome.REJECTED_NOT_FOUND;
        }

        // QA D1414: what a desk would be refused is refused from an interface too,
        // and only as a change: a stored value the sender repeats is not one.
        String impossible = firstImpossibleDemographic(patient, parsed);
        if (impossible != null) {
            log.warn("MLLP ADT rejected — {} (sender={}/{} hospital={} event={})",
                impossible, sendingApplication, sendingFacility,
                receivingHospital.getId(), parsed.triggerEvent());
            recordReject(parsed, receivingHospital, sendingApplication, sendingFacility,
                messageControlId, impossible);
            return MllpInboundOutcome.REJECTED_INVALID;
        }

        boolean changed = applyDemographics(patient, parsed);
        if (changed) {
            patientRepository.save(patient);
            log.info("MLLP ADT applied — event={} sender={}/{} hospital={} msgCtrlId={}",
                parsed.triggerEvent(),
                sendingApplication, sendingFacility, receivingHospital.getId(),
                MllpRecordingContext.quotedControlId(messageControlId));
        } else {
            log.info("MLLP ADT no-op — event={} (no demographic changes) sender={}/{} hospital={} msgCtrlId={}",
                parsed.triggerEvent(),
                sendingApplication, sendingFacility, receivingHospital.getId(),
                MllpRecordingContext.quotedControlId(messageControlId));
        }

        // Visit-sync projection runs AFTER the demographic write but
        // BEFORE the outer @Transactional commits. The projection
        // implementation uses REQUIRES_NEW and swallows its own
        // failures so it can never roll back the demographic write —
        // see the conflict-resolution runbook for the precedence
        // rationale. Guarded here as belt-and-braces in case the
        // projection bean throws before reaching its own
        // try/transaction boundary.
        try {
            VisitProjectionResult projected = visitProjection.projectVisit(
                parsed, patient, receivingHospital,
                sendingApplication, sendingFacility, messageControlId);
            if (projected == VisitProjectionResult.SKIPPED_OVER_WIDTH) {
                // Still AA: the demographic update above landed and commits
                // with this transaction. AE would make the sender resend a
                // message whose demographics are already applied, only to
                // skip the visit again - a retry loop over a permanent
                // condition - and AR would say the message was refused when
                // it was not. But a dropped discharge or transfer must not be
                // invisible either (it was, before and after #753), so the
                // skipped step leaves a dead letter: FAILED, no payload,
                // MSH-10 quoted, one correlation id per sender and reason.
                recordReject(parsed, receivingHospital, sendingApplication, sendingFacility,
                    messageControlId, REASON_VISIT_NUMBER_OVER_WIDTH);
            } else if (projected == VisitProjectionResult.SKIPPED_INVALID_TIME) {
                // QA R117 RT-F-02: the same reasoning, for an admission dated in the future or a
                // discharge dated before its admission: accepted, not applied, and visible.
                recordReject(parsed, receivingHospital, sendingApplication, sendingFacility,
                    messageControlId, REASON_VISIT_TIME_REFUSED);
            }
        } catch (RuntimeException ex) {
            // Note: at this point demographics have been WRITTEN to
            // the JDBC connection but the outer @Transactional commit
            // happens after this method returns. The ACK we send back
            // reflects that the outer transaction is expected to
            // commit — the projection failure does not block that.
            log.warn("ADT visit-sync projection threw for hospital={} event={} sender={}/{} msgCtrlId={} — demographics already written; ACK will still be sent",
                receivingHospital.getId(), parsed.triggerEvent(),
                sendingApplication, sendingFacility, MllpRecordingContext.quotedControlId(messageControlId), ex);
        }

        return MllpInboundOutcome.ACCEPTED;
    }

    /**
     * The rejection reason the ACK is not allowed to carry, written where the
     * sender cannot read it.
     *
     * <p><b>The message body is deliberately not stored.</b> The recorder will
     * take up to 64 KB of payload and the dispatcher's own parse-failure rows
     * use it, but a refusal on this path is reached once per probe by exactly
     * the sender this change is defending against — storing a full PID
     * (MRN, name, date of birth, address) per attempt would turn the
     * compensating control into an unbounded PHI sink - encrypted at rest
     * since the payload column gained its converter, but unbounded all the
     * same. MSH-10 is the
     * sender's own message id, not patient data, and is what an operator needs
     * to correlate the refusal with the sender's queue. Such a row is not
     * replayable, which is correct: a cross-tenant message must not be
     * replayed, it must be reconfigured.
     *
     * <p>Every one of these is {@code FAILED}, which is what
     * {@code countUnresolvedDeadLetters} and the super-admin badge count. A
     * refused message is a refused message; filing the ordinary ones as
     * {@code RECEIVED} to keep the badge quiet would have told a second
     * reader — anyone filtering a hospital's healthy inbound traffic — that
     * a refusal had been processed without error.
     *
     * <p>The badge is kept honest by the <b>correlation id</b> instead. It is
     * derived from what is wrong (sender, message type, reason) and from
     * nothing per-message, so a sender retrying the same broken thing — and
     * it will retry, because the ACK is AE, which HL7 senders treat as
     * transient — supersedes its own previous row rather than stacking a new
     * dead letter every time. One misconfigured feed is one dead letter,
     * however long it runs.
     *
     * <p>It does not clear by itself when the feed stops.
     * {@code countUnresolvedDeadLetters} counts a {@code FAILED} row when no
     * <em>later</em> row shares its correlation id, so the last one written
     * stays counted until an operator resolves it. That is the intended
     * shape — a refusal nobody has looked at is still outstanding — but it
     * means the badge holds one entry per (sender, message type, reason) that
     * a human has to clear, not a gauge that decays.
     *
     * <p>Best-effort: the recorder is {@code REQUIRES_NEW} and swallows its
     * own exceptions, so the row survives this transaction rolling back.
     */
    private void recordReject(ParsedAdtMessage parsed, Hospital receivingHospital,
                              String sendingApplication, String sendingFacility,
                              String messageControlId, String reason) {
        String integrationId =
            MllpRecordingContext.integrationId(sendingApplication, sendingFacility);
        String messageType = messageTypeOf(parsed);
        try {
            messageRecorder.recordMessage(
                integrationId,
                MllpRecordingContext.organizationId(receivingHospital),
                IntegrationMessageDirection.INBOUND,
                messageType,
                null,
                IntegrationMessageStatus.FAILED,
                MllpRecordingContext.withControlId(reason, messageControlId),
                // CORRELATION_TYPE, not messageType: the trigger event comes
                // off the message. The dispatcher only routes five of them so
                // the blast radius was a 5x multiplier rather than an
                // unbounded mint, but "nothing a sender controls may key a
                // correlation id" is either a rule or it is not. The precise
                // type still goes on the row.
                // senderScope, not integrationId: the id is clamped to its
                // column's 120 characters, so two allowlisted senders whose
                // pair agrees in the first 120 would share a correlation id
                // by construction - and the newer row supersedes the older in
                // countUnresolvedDeadLetters, so one tenant's refusal would
                // silently retire another's. The scope is never stored and so
                // has no column to fit.
                MllpRecordingContext.rejectionCorrelationId(
                    MllpRecordingContext.senderScope(sendingApplication, sendingFacility),
                    CORRELATION_TYPE, reason));
        } catch (RuntimeException ex) {
            log.warn("MLLP ADT message recorder threw for sender={}/{} reason={}",
                sendingApplication, sendingFacility, reason, ex);
        }
    }

    /**
     * Stands in for the message type in this path's correlation keys, so the
     * key depends on nothing the sender writes.
     */
    private static final String CORRELATION_TYPE = "ADT";

    /** Dead-letter reason for an accepted ADT whose visit step was refused for PV1-19's width. */
    static final String REASON_VISIT_NUMBER_OVER_WIDTH = "visit sync skipped: PV1-19 exceeds "
        + Hl7FieldBounds.VISIT_NUMBER_MAX + " characters";

    /** Dead-letter reason for an accepted ADT whose visit step was refused for its admit or discharge time. */
    static final String REASON_VISIT_TIME_REFUSED =
        "visit sync skipped: admit time in the future, or discharge time before the admission";

    private static String messageTypeOf(ParsedAdtMessage parsed) {
        String trigger = parsed == null ? null : parsed.triggerEvent();
        return StringUtils.hasText(trigger) ? "ADT^" + trigger.trim() : "ADT";
    }

    /** A fixed-set dead-letter reason for a birth date or a name the identity rules refuse, or null. */
    private static String firstImpossibleDemographic(Patient patient, ParsedAdtMessage parsed) {
        if (parsed.dateOfBirth() != null && !parsed.dateOfBirth().equals(patient.getDateOfBirth())
                && PatientIdentityRules.birthDateProblem(parsed.dateOfBirth(), PatientIdentityRules.today()) != null) {
            return "PID-7 is not a possible birth date";
        }
        if (digitNameChange(parsed.lastName(), patient.getLastName())) {
            return "PID-5 family name is made of digits";
        }
        if (digitNameChange(parsed.firstName(), patient.getFirstName())) {
            return "PID-5 given name is made of digits";
        }
        return digitNameChange(parsed.middleName(), patient.getMiddleName())
            ? "PID-5 middle name is made of digits" : null;
    }

    private static boolean digitNameChange(String sent, String stored) {
        return StringUtils.hasText(sent) && !sent.trim().equals(stored == null ? null : stored.trim())
            && PatientIdentityRules.isMadeOfDigits(sent);
    }

    /** One demographic field as {@link #applyDemographics} writes it, with its limit. */
    private record DemographicField(String label, String value, int max) {
    }

    /**
     * The first demographic that would not fit where
     * {@link #applyDemographics} writes it, as a dead-letter reason naming the
     * field and the limit (never the value), or null when all fit.
     *
     * <p>Checked as written: trimmed, and only when present, because a blank
     * field is not applied. Counted with {@link Hl7FieldBounds#fitsSize}, as
     * the {@code @Size} on each {@code Patient} field counts at flush. The
     * reasons are a fixed set, so they may key a correlation id.
     */
    private static String firstOverWidthDemographic(ParsedAdtMessage parsed) {
        List<DemographicField> fields = List.of(
            new DemographicField("PID-5 family name", parsed.lastName(), Hl7FieldBounds.PERSON_NAME_MAX),
            new DemographicField("PID-5 given name", parsed.firstName(), Hl7FieldBounds.PERSON_NAME_MAX),
            new DemographicField("PID-5 middle name", parsed.middleName(), Hl7FieldBounds.PERSON_NAME_MAX),
            new DemographicField("PID-8", parsed.sex(), Hl7FieldBounds.SEX_MAX),
            new DemographicField("PID-11 street", parsed.addressLine1(), Hl7FieldBounds.ADDRESS_LINE_MAX),
            new DemographicField("PID-11 city", parsed.city(), Hl7FieldBounds.ADDRESS_PART_MAX),
            new DemographicField("PID-11 state", parsed.state(), Hl7FieldBounds.ADDRESS_PART_MAX),
            new DemographicField("PID-11 zip", parsed.zipCode(), Hl7FieldBounds.ADDRESS_PART_MAX),
            new DemographicField("PID-11 country", parsed.country(), Hl7FieldBounds.ADDRESS_PART_MAX));
        for (DemographicField field : fields) {
            if (StringUtils.hasText(field.value())
                    && !Hl7FieldBounds.fitsSize(field.value().trim(), field.max())) {
                return field.label() + " exceeds " + field.max() + " characters";
            }
        }
        return null;
    }

    /**
     * Applies non-blank PID fields to the patient and returns whether
     * anything actually changed. Blank inbound fields are ignored —
     * ADT messages routinely omit fields the sender doesn't own, and
     * we don't want to wipe local data because of an under-populated
     * upstream record.
     */
    private boolean applyDemographics(Patient patient, ParsedAdtMessage parsed) {
        boolean changed = false;
        changed |= setIfChanged(parsed.lastName(), patient.getLastName(), patient::setLastName);
        changed |= setIfChanged(parsed.firstName(), patient.getFirstName(), patient::setFirstName);
        changed |= setIfChanged(parsed.middleName(), patient.getMiddleName(), patient::setMiddleName);
        if (parsed.dateOfBirth() != null
            && (patient.getDateOfBirth() == null
                || !patient.getDateOfBirth().equals(parsed.dateOfBirth()))) {
            patient.setDateOfBirth(parsed.dateOfBirth());
            changed = true;
        }
        changed |= setIfChanged(parsed.sex(), patient.getGender(), patient::setGender);
        changed |= setIfChanged(parsed.addressLine1(), patient.getAddressLine1(), patient::setAddressLine1);
        changed |= setIfChanged(parsed.city(), patient.getCity(), patient::setCity);
        changed |= setIfChanged(parsed.state(), patient.getState(), patient::setState);
        changed |= setIfChanged(parsed.zipCode(), patient.getZipCode(), patient::setZipCode);
        changed |= setIfChanged(parsed.country(), patient.getCountry(), patient::setCountry);
        return changed;
    }

    private boolean setIfChanged(String inbound, String current,
                                 java.util.function.Consumer<String> setter) {
        if (!StringUtils.hasText(inbound)) return false;
        String trimmed = inbound.trim();
        if (trimmed.equals(current)) return false;
        setter.accept(trimmed);
        return true;
    }
}
