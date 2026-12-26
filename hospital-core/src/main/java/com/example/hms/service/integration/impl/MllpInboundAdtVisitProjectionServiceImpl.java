package com.example.hms.service.integration.impl;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.hl7.mllp.AdtVisitSyncProperties;
import com.example.hms.model.Admission;
import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.platform.AdtIntakeProviderConfig;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.repository.platform.AdtIntakeProviderConfigRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.integration.MllpInboundAdtVisitProjectionService;
import com.example.hms.service.integration.message.MllpRecordingContext;
import com.example.hms.utility.Hl7FieldBounds;
import com.example.hms.utility.Hl7SenderText;
import com.example.hms.utility.Hl7v2MessageBuilder.ParsedAdtMessage;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * ADT visit-projection service. Foundation pass on row 24 added
 * reconciliation (visit-number triplet → existing Admission /
 * Encounter); the row-24 follow-on (this revision) adds the
 * auto-create path for the no-match branch, gated behind a three-layer
 * flag stack:
 *
 * <ol>
 *   <li>{@code app.hl7.adt.visit-sync.enabled} — master ADT projection</li>
 *   <li>{@code app.hl7.adt.visit-sync.auto-create.enabled} — cluster-wide</li>
 *   <li>{@code platform.adt_intake_provider_configs.enabled} — per-hospital</li>
 * </ol>
 *
 * <p>Auto-create fires for:
 * <ul>
 *   <li>A01 (admit notification) → provisions an Admission</li>
 *   <li>A04 (patient registration) → provisions an Encounter
 *       (requires {@code default_assignment_id} populated on the
 *       intake config, since Encounter has a non-null
 *       {@code assignment} field with a hospital-match invariant)</li>
 * </ul>
 *
 * <p>A08 (patient update) intentionally stays on the reconcile-only
 * path — updates with no existing match are visibility-only.
 * Discharge / transfer triggers are the next named follow-on.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MllpInboundAdtVisitProjectionServiceImpl
    implements MllpInboundAdtVisitProjectionService {

    private static final String TRIGGER_A01 = "A01";
    private static final String TRIGGER_A02 = "A02";
    private static final String TRIGGER_A03 = "A03";
    private static final String TRIGGER_A04 = "A04";
    private static final String AUDIT_ENTITY_ADMISSION = "ADMISSION";
    private static final String AUDIT_ENTITY_ENCOUNTER = "ENCOUNTER";
    /**
     * Placeholder rendered into cross-tenant-guard WARN logs when the
     * referent entity's {@code hospital} association is null (i.e. the
     * DB row exists but its FK column is unset — rare, but possible
     * during data-rebuild windows). Extracted to a constant because
     * Sonar's duplicate-literal threshold is 3 occurrences and the
     * three resolve* helpers all need it.
     */
    private static final String NULL_HOSPITAL_PLACEHOLDER = "<null>";

    private final AdmissionRepository admissionRepository;
    // QA R117-I-01: the auto-created stay is checked under the patient row lock.
    private final com.example.hms.repository.PatientRepository patientRepository;
    private final EncounterRepository encounterRepository;
    private final AdtVisitSyncProperties properties;

    // Row-24 follow-on dependencies (auto-create path).
    private final AdtIntakeProviderConfigRepository intakeConfigRepository;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final StaffRepository staffRepository;
    private final DepartmentRepository departmentRepository;
    // Row-24 A04 follow-on additional dependency.
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final AuditEventLogService auditEventLogService;
    // QA D515: an A03 discharge frees the bed and cancels a pending transfer
    // like every in-app discharge path.
    private final com.example.hms.service.BedAssignmentService bedAssignmentService;
    // QA D804: an A02 moves the stay's encounter with the admission, as the
    // in-app transfer does. A provider keeps the projection free of a bean
    // cycle through the stay service.
    private final org.springframework.beans.factory.ObjectProvider<com.example.hms.service.AdmissionStayEncounterService>
        stayEncounters;

    /**
     * Runs in a nested transaction so a projection failure cannot roll
     * back the demographic upsert in
     * {@link com.example.hms.service.integration.impl.MllpInboundAdtServiceImpl}.
     * Worst case the projection logs a warning and the demographics
     * still land — exactly the priority order documented in the
     * conflict-resolution runbook (demographics: HL7 wins;
     * Admission/Encounter clinical fields: HMS wins).
     */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public VisitProjectionResult projectVisit(
        ParsedAdtMessage parsed,
        Patient patient,
        Hospital receivingHospital,
        String sendingApplication,
        String sendingFacility,
        String messageControlId
    ) {
        if (!properties.isEnabled()) {
            return VisitProjectionResult.SKIPPED;
        }
        if (parsed == null || !StringUtils.hasText(parsed.visitNumber())) {
            // No PV1-19 to reconcile against. Common case for sites that
            // send pure demographic A08 updates with no visit context.
            return VisitProjectionResult.SKIPPED;
        }
        if (receivingHospital == null || receivingHospital.getId() == null
            || patient == null || patient.getId() == null) {
            // Caller's contract: both must already be resolved by the
            // demographic step. If they aren't, projection is not the
            // place to surface that — degrade quietly.
            return VisitProjectionResult.SKIPPED;
        }
        // PV1-19 is held to its column here, where it is read, and not in the
        // ADT parser: this projection is its only reader, and refusing the
        // message for it would drop the demographic update it also carries.
        // Skipped rather than truncated - a cut visit number could reconcile
        // against somebody else's visit. Bounded as matched (trimmed). The log
        // does not name the value. PV1-3 is bounded in applyTransfer, the only
        // step that reads it, so a long location cannot skip a discharge.
        if (!Hl7FieldBounds.fits(parsed.visitNumber().trim(), Hl7FieldBounds.VISIT_NUMBER_MAX)) {
            UUID hospitalId = receivingHospital.getId();
            String loggedControlId = MllpRecordingContext.quotedControlId(messageControlId);
            log.warn("ADT visit-sync skipped — PV1-19 is wider than its column "
                    + "(sender={}/{} hospital={} msgCtrlId={})",
                sendingApplication, sendingFacility, hospitalId, loggedControlId);
            return VisitProjectionResult.SKIPPED_OVER_WIDTH;
        }

        ProjectionContext ctx = new ProjectionContext(
            parsed,
            patient,
            receivingHospital,
            receivingHospital.getId(),
            parsed.visitNumber().trim(),
            trimToNull(sendingApplication),
            trimToNull(sendingFacility),
            // Stored as sent (spaces aside), not trim()med: the same MSH-10
            // rule as the ORU replay key, so ABC and ABC+BEL stay distinct.
            MllpRecordingContext.messageControlIdKey(messageControlId)
        );

        // QA R117 RT-F-02: an A01 says she is admitted, so its admit time is not in the future. One that is
        // opens no stay (the screen refuses the same), and the caller leaves a dead letter.
        // Review of #1802: checked before anything is matched. Checked only where a stay is created, a
        // future-dated A01 whose visit was already known was reconciled: its control id replaced the stay's
        // and nothing said the message had been wrong.
        if (TRIGGER_A01.equalsIgnoreCase(parsed.triggerEvent())
                && com.example.hms.service.support.StayTimeRule.opensInFuture(parsed.admitDateTime())) {
            // Debt of #1802: the message is named by its control id; no patient id goes to the log.
            log.warn("ADT visit-sync skipped — A01 admit time is in the future (visit={} hospital={} msgCtrlId={})",
                ctx.visitNumber, ctx.hospitalId, ctx.loggedControlId);
            return VisitProjectionResult.SKIPPED_INVALID_TIME;
        }

        Optional<VisitProjectionResult> reconciled = tryReconcileAdmission(ctx);
        if (reconciled.isPresent()) return reconciled.get();

        reconciled = tryReconcileEncounter(ctx);
        if (reconciled.isPresent()) return reconciled.get();

        Optional<VisitProjectionResult> autoCreated = tryAutoCreateAdmission(ctx);
        if (autoCreated.isPresent()) return autoCreated.get();

        autoCreated = tryAutoCreateEncounter(ctx);
        if (autoCreated.isPresent()) return autoCreated.get();

        logUnmatched(ctx);
        return VisitProjectionResult.NO_MATCH;
    }

    private Optional<VisitProjectionResult> tryReconcileAdmission(ProjectionContext ctx) {
        // The stay's row lock first, before the stay is read and before anything of the message is
        // written, as the on-screen discharge and the discharge approval take it. A discharge made
        // on screen at the same moment has then committed, and the row read below is the committed
        // one: an A03 for a stay already closed finds it closed (no second discharge row), and no
        // message writes back a copy of the stay read before that discharge.
        admissionRepository.findIdsByExternalVisit(ctx.app, ctx.fac, ctx.visitNumber, ctx.hospitalId)
            .forEach(admissionRepository::lockStatusById);
        Optional<Admission> admission = admissionRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospitalId(
                ctx.app, ctx.fac, ctx.visitNumber, ctx.hospitalId);
        if (admission.isEmpty()) return Optional.empty();
        Admission row = admission.get();

        // A02 / A03 piggy-back on the reconcile step — they only update
        // an existing Admission. The trigger-specific helpers mutate
        // additional fields on the row (status / discharge timestamp /
        // department) and emit the matching audit event; both still
        // count as a reconciliation as far as the outer return value
        // is concerned, but we surface the more specific result so
        // observability can see the discharge/transfer separately.
        VisitProjectionResult result = VisitProjectionResult.ADMISSION_RECONCILED;
        String trigger = ctx.parsed.triggerEvent();
        if (TRIGGER_A03.equalsIgnoreCase(trigger)) {
            // QA R117 RT-F-02: a stay never ends before it began, on this path as on screen. The discharge
            // is refused whole (the stay stays as it is, for a person to close) and the caller leaves a
            // dead letter.
            // Review of #1802: a discharge time the sender states is never replaced by one it did not send,
            // so one earlier than the admission is refused whatever the gap, a few minutes included. Only
            // the time this server reads from its own clock, when the sender gave none, is allowed the
            // clock tolerance an admission time has.
            LocalDateTime sent = ctx.parsed.dischargeDateTime();
            Optional<LocalDateTime> dischargeAt;
            if (sent == null) {
                dischargeAt = row.endNotBeforeAdmission(LocalDateTime.now());
            } else {
                dischargeAt = row.beganAfter(sent) ? Optional.empty() : Optional.of(sent);
            }
            if (dischargeAt.isEmpty()) {
                log.warn("ADT visit-sync skipped — A03 discharge time is earlier than the stay's admission "
                        + "(admission={} hospital={} msgCtrlId={})", row.getId(), ctx.hospitalId, ctx.loggedControlId);
                return Optional.of(VisitProjectionResult.SKIPPED_INVALID_TIME);
            }
            // Review of #1802: nothing of a refused message is written. The row is a managed entity, so
            // a control id set before the check above was committed with the refusal and replaced the
            // trace of the last update that was applied. It is stamped below, once the message stands.
            row.setExternalMessageControlId(ctx.controlId);
            result = applyDischarge(row, ctx, dischargeAt.get());
        } else {
            row.setExternalMessageControlId(ctx.controlId);
            if (TRIGGER_A02.equalsIgnoreCase(trigger)) {
                result = applyTransfer(row, ctx);
            }
        }

        admissionRepository.save(row);
        log.info("ADT visit-sync reconciled — admission={} visit={} sender={}/{} hospital={} event={} result={} msgCtrlId={}",
            row.getId(), ctx.visitNumber, ctx.app, ctx.fac, ctx.hospitalId,
            ctx.parsed.triggerEvent(), result, ctx.loggedControlId);
        return Optional.of(result);
    }

    /**
     * Apply ADT^A03 (discharge) semantics to a reconciled Admission.
     * Closes the row with {@link AdmissionStatus#DISCHARGED} and stamps
     * {@code actualDischargeDateTime} from PV1-45 (falling back to
     * {@code now()} when the segment was missing). Emits an
     * {@code ADMISSION_DISCHARGED} audit row on the first transition;
     * idempotent re-sends update the timestamp but skip the audit when
     * the row is already in a terminal state.
     *
     * <p>Length-of-stay is recomputed via
     * {@link Admission#calculateLengthOfStay()} so downstream
     * reporting picks up the closed window without a separate batch
     * job.
     */
    private VisitProjectionResult applyDischarge(Admission row, ProjectionContext ctx, LocalDateTime dischargeAt) {
        boolean firstTransition = row.getStatus() != AdmissionStatus.DISCHARGED
            && row.getStatus() != AdmissionStatus.DECEASED
            // QA D1516: its bed was released when the voided death closed it.
            && row.getStatus() != AdmissionStatus.CLOSED_IN_ERROR;

        row.setStatus(AdmissionStatus.DISCHARGED);
        row.setActualDischargeDateTime(dischargeAt);
        row.calculateLengthOfStay();

        if (firstTransition) {
            bedAssignmentService.releaseBed(row);
            // QA D1435: an ADT discharge ends the stay's nursing work like any other.
            stayEncounters.ifAvailable(service -> service.closeNursingWorkOfEndedStay(row));
            emitAdmissionLifecycleAudit(
                AuditEventType.ADMISSION_DISCHARGED, row, ctx,
                String.format(
                    "ADT^A03 discharge — visit=%s sender=%s/%s hospital=%s patient=%s dischargeAt=%s msgCtrlId=%s",
                    ctx.quotedVisitNumber(), ctx.quotedApp(), ctx.quotedFac(), ctx.hospitalId,
                    ctx.patient.getId(), dischargeAt, ctx.quotedControlId()));
        }
        return VisitProjectionResult.ADMISSION_DISCHARGED;
    }

    /**
     * Apply ADT^A02 (transfer) semantics to a reconciled Admission. The
     * destination location is parsed from PV1-3 ({@code assignedLocation})
     * — the first {@code ^}-separated component is treated as the
     * point-of-care identifier and looked up against
     * {@link DepartmentRepository#findByHospitalIdAndCodeIgnoreCase}
     * then {@link DepartmentRepository#findByHospitalIdAndNameIgnoreCase}.
     *
     * <p>When the destination resolves we update {@link Admission#setDepartment}
     * and emit an {@code ADMISSION_TRANSFERRED} audit. When the
     * destination is blank or unresolvable we still reconcile the
     * message control id and emit the audit (with the unresolved
     * destination preserved in the description) — the operator gets
     * visibility but the in-app department reference stays stable.
     */
    private VisitProjectionResult applyTransfer(Admission row, ProjectionContext ctx) {
        String rawLocation = ctx.parsed.assignedLocation();
        String destination = firstComponent(rawLocation);

        // PV1-3's point of care is bounded here, the only place it is read.
        // Wider than any department code or name, it can match nothing, so it
        // is handled as an unresolvable destination - the transfer is still
        // reconciled and audited - and the audit records that it was over
        // width instead of quoting it: never truncated, never stored whole.
        //
        // The marker is ours and unquoted; a destination the sender wrote is
        // always quoted. That is what makes the marker unforgeable: a sender
        // whose PV1-3 reads "(over 255 characters)" is audited as
        // destination="(over 255 characters)", never as the marker itself.
        boolean destinationOverWidth =
            !Hl7FieldBounds.fits(destination, Hl7FieldBounds.ASSIGNED_LOCATION_MAX);
        String auditedDestination = destinationOverWidth
            ? "(over " + Hl7FieldBounds.ASSIGNED_LOCATION_MAX + " characters)"
            : Hl7SenderText.quote(destination);

        Department previous = row.getDepartment();
        Department resolved = destinationOverWidth
            ? null
            : resolveTransferDepartment(destination, ctx.hospitalId);
        if (resolved != null) {
            row.setDepartment(resolved);
            // QA D804: the encounter list showed the admitting department for
            // the whole stay, because only the in-app transfer moved the stay's
            // encounter, and an A03 discharge never carries the move onto it.
            com.example.hms.service.AdmissionStayEncounterService stayService =
                stayEncounters.getIfAvailable();
            if (stayService != null) {
                stayService.followStayDepartment(row);
            }
        }

        emitAdmissionLifecycleAudit(
            AuditEventType.ADMISSION_TRANSFERRED, row, ctx,
            String.format(
                "ADT^A02 transfer — visit=%s sender=%s/%s hospital=%s patient=%s destination=%s resolved=%s previous=%s msgCtrlId=%s",
                ctx.quotedVisitNumber(), ctx.quotedApp(), ctx.quotedFac(), ctx.hospitalId,
                ctx.patient.getId(),
                auditedDestination,
                resolved != null ? resolved.getId() : NULL_HOSPITAL_PLACEHOLDER,
                previous != null ? previous.getId() : NULL_HOSPITAL_PLACEHOLDER,
                ctx.quotedControlId()));
        return VisitProjectionResult.ADMISSION_TRANSFERRED;
    }

    /**
     * Resolve a transfer destination string to a {@link Department}
     * scoped to the receiving hospital. Try {@code code} first (the
     * canonical interop identifier when a sender opts to map their
     * point-of-care code to ours) then fall back to {@code name}.
     * Returns {@code null} when blank or unresolvable — the caller
     * still emits the transfer audit with the unresolved value.
     */
    private Department resolveTransferDepartment(String destination, UUID hospitalId) {
        if (!StringUtils.hasText(destination)) return null;
        String token = destination.trim();
        Optional<Department> byCode =
            departmentRepository.findByHospitalIdAndCodeIgnoreCase(hospitalId, token);
        if (byCode.isPresent()) return byCode.get();
        Optional<Department> byName =
            departmentRepository.findByHospitalIdAndNameIgnoreCase(hospitalId, token);
        if (byName.isPresent()) return byName.get();
        String loggedDestination = Hl7SenderText.quote(token);
        log.warn("ADT^A02 transfer destination {} could not be resolved at hospital {} — department change skipped",
            loggedDestination, hospitalId);
        return null;
    }

    private static String firstComponent(String raw) {
        if (!StringUtils.hasText(raw)) return null;
        int idx = raw.indexOf('^');
        return idx >= 0 ? raw.substring(0, idx).trim() : raw.trim();
    }

    /**
     * Shared audit emitter for the A02/A03 lifecycle transitions.
     * Mirrors {@link #emitAutoCreateAudit} — SYSTEM-actor, wrapped in
     * try/catch so audit emission can never roll back the clinical
     * write (the hl7-mllp-integration skill rule).
     */
    private void emitAdmissionLifecycleAudit(
        AuditEventType eventType,
        Admission row,
        ProjectionContext ctx,
        String description
    ) {
        try {
            AuditEventRequestDTO request = AuditEventRequestDTO.builder()
                .eventType(eventType)
                .status(AuditStatus.SUCCESS)
                .entityType(AUDIT_ENTITY_ADMISSION)
                .resourceId(row.getId() != null ? row.getId().toString() : null)
                .eventDescription(description)
                .build();
            auditEventLogService.logEvent(request);
        } catch (RuntimeException ex) {
            log.warn("audit emission failed for ADT {} on admission {}: {}",
                eventType, row.getId(), ex.toString());
        }
    }

    private Optional<VisitProjectionResult> tryReconcileEncounter(ProjectionContext ctx) {
        Optional<Encounter> encounter = encounterRepository
            .findFirstByExternalSendingApplicationAndExternalSendingFacilityAndExternalVisitNumberAndHospital_Id(
                ctx.app, ctx.fac, ctx.visitNumber, ctx.hospitalId);
        if (encounter.isEmpty()) return Optional.empty();
        Encounter row = encounter.get();
        row.setExternalMessageControlId(ctx.controlId);
        encounterRepository.save(row);
        log.info("ADT visit-sync reconciled — encounter={} visit={} sender={}/{} hospital={} event={} msgCtrlId={}",
            row.getId(), ctx.visitNumber, ctx.app, ctx.fac, ctx.hospitalId,
            ctx.parsed.triggerEvent(), ctx.loggedControlId);
        return Optional.of(VisitProjectionResult.ENCOUNTER_RECONCILED);
    }

    /**
     * Resolve the shared auto-create context — flag, config, cross-tenant
     * registration gate, staff, optional department. Both the A01
     * (Admission) and A04 (Encounter) auto-create branches share these
     * gates, so extracting them here keeps the type-specific helpers
     * focused on their own write paths and keeps SonarQube duplication
     * on new code under the 3% gate (PR A04 round 1 came in at 9.2%).
     *
     * <p>Gate order (cheapest first):
     * <ol>
     *   <li>Cluster-wide auto-create sub-flag</li>
     *   <li>Per-hospital intake config exists AND is enabled</li>
     *   <li>Patient has an active registration at the receiving hospital</li>
     *   <li>The Staff (admitting provider) referenced in the config exists
     *       AND belongs to the receiving hospital</li>
     *   <li>The Department (if specified) exists AND belongs to the receiving hospital</li>
     * </ol>
     */
    private Optional<AutoCreateContext> resolveAutoCreateContext(ProjectionContext ctx) {
        if (!properties.getAutoCreate().isEnabled()) return Optional.empty();

        Optional<AdtIntakeProviderConfig> configOpt =
            intakeConfigRepository.findByHospital_IdAndEnabledTrue(ctx.hospitalId);
        if (configOpt.isEmpty()) return Optional.empty();
        AdtIntakeProviderConfig config = configOpt.get();

        if (!registrationRepository.isPatientRegisteredInHospitalFixed(
            ctx.patient.getId(), ctx.hospitalId)) {
            log.warn("ADT auto-create skipped — the patient is not actively registered at hospital {} (cross-tenant gate; visit={} msgCtrlId={})",
                ctx.hospitalId, ctx.visitNumber, ctx.loggedControlId);
            return Optional.empty();
        }

        Optional<Staff> providerOpt = resolveProvider(config, ctx.hospitalId);
        if (providerOpt.isEmpty()) return Optional.empty();

        Optional<Department> departmentOpt = resolveDepartment(config, ctx.hospitalId);
        if (departmentOpt.isEmpty() && config.getDepartmentId() != null) {
            // Configured but unresolvable (missing row OR cross-tenant). The
            // helper already logged the precise reason — bail.
            return Optional.empty();
        }

        return Optional.of(new AutoCreateContext(
            config, providerOpt.get(), departmentOpt.orElse(null)));
    }

    /**
     * A01 (Admission) auto-create branch. Trigger-event gate + the shared
     * gate stack from {@link #resolveAutoCreateContext} + the Admission
     * write path.
     */
    private Optional<VisitProjectionResult> tryAutoCreateAdmission(ProjectionContext ctx) {
        if (!TRIGGER_A01.equalsIgnoreCase(ctx.parsed.triggerEvent())) return Optional.empty();
        Optional<AutoCreateContext> resolved = resolveAutoCreateContext(ctx);
        if (resolved.isEmpty()) return Optional.empty();
        AutoCreateContext ac = resolved.get();

        // QA D304: one open stay per patient, on this path too. An A01 for a
        // patient already in a bed does not open a second, bedless stay.
        // QA R117-I-01: under the patient row lock, like the in-app admission: the cross-hospital half of the
        // rule is no longer the database's, so this path must not race an admission at another hospital.
        if (com.example.hms.service.support.OpenStayRule.refusalUnderPatientLock(
                patientRepository, admissionRepository, ctx.patient.getId(), ctx.hospitalId).isPresent()) {
            log.warn("ADT auto-create skipped — the patient already has an open admission at hospital {} (visit={} msgCtrlId={})",
                ctx.hospitalId, ctx.visitNumber, ctx.loggedControlId);
            return Optional.empty();
        }
        // QA R117 RT-F-02: an A01 dated in the future never reaches this point (projectVisit refuses it
        // before any stay is matched or built).

        Admission admission = buildAdmission(ctx, ac.config(), ac.provider(), ac.department());
        admission = admissionRepository.save(admission);
        emitAutoCreateAudit(admission, ctx);
        // r53 (provisional): an intake configured to admit as labour screens a minor like any labour admission.
        if (admission.getAdmissionType() == com.example.hms.enums.AdmissionType.LABOR_DELIVERY
                && minorLabourSafeguarding != null) {
            minorLabourSafeguarding.onLabourAdmission(ctx.patient, ctx.receivingHospital.getId(),
                admission.getAdmissionDateTime(), com.example.hms.model.safeguarding.SafeguardingReview.SOURCE_ADMISSION,
                admission.getId(), null);
        }

        log.info("ADT visit-sync auto-created admission={} visit={} sender={}/{} hospital={} provider={} msgCtrlId={}",
            admission.getId(), ctx.visitNumber, ctx.app, ctx.fac, ctx.hospitalId,
            ac.provider().getId(), ctx.loggedControlId);
        return Optional.of(VisitProjectionResult.ADMISSION_AUTOCREATED);
    }

    /**
     * Resolved bag of (config, provider, department) returned by
     * {@link #resolveAutoCreateContext}. Lets the type-specific helpers
     * pull just the parts they need without re-checking gates.
     */
    private record AutoCreateContext(
        AdtIntakeProviderConfig config,
        Staff provider,
        Department department
    ) { }

    /**
     * Resolve the configured admitting-provider Staff and enforce the
     * cross-tenant invariant. The intake-config table stores the
     * provider as a raw UUID so an operator can re-seed
     * {@code hospital.staff} without dropping the config; that
     * convenience means the service is responsible for verifying the
     * referent points at the receiving hospital. Caught on PR #358
     * Copilot review (High): a wrong-tenant provider UUID would
     * otherwise create an Admission under the provider's hospital
     * despite the cross-tenant gate having been performed for the
     * sender's hospital.
     */
    private Optional<Staff> resolveProvider(AdtIntakeProviderConfig config, UUID hospitalId) {
        Optional<Staff> providerOpt = staffRepository.findById(config.getAdmittingProviderId());
        if (providerOpt.isEmpty()) {
            log.warn("ADT auto-create skipped — admittingProviderId {} in intake config for hospital {} not found in hospital.staff",
                config.getAdmittingProviderId(), hospitalId);
            return Optional.empty();
        }
        Staff provider = providerOpt.get();
        if (provider.getHospital() == null
            || !hospitalId.equals(provider.getHospital().getId())) {
            log.warn("ADT auto-create skipped — admittingProviderId {} belongs to hospital {} but receiving hospital is {} (cross-tenant guard)",
                provider.getId(),
                provider.getHospital() != null ? provider.getHospital().getId() : NULL_HOSPITAL_PLACEHOLDER,
                hospitalId);
            return Optional.empty();
        }
        // QA D852: a config saved before the write rule existed may name a
        // non-physician; it must not admit anyone under that name.
        UUID providerUserId = provider.getUser() != null ? provider.getUser().getId() : null;
        if (providerUserId == null || !assignmentRepository.existsActiveByUserAndHospitalAndAnyRoleCode(
                providerUserId, hospitalId,
                com.example.hms.service.platform.AdtIntakeProviderConfigService.ADMITTING_ROLE_CODES)) {
            log.warn("ADT auto-create skipped — admittingProviderId {} in intake config for hospital {} holds no doctor, physician or surgeon role there",
                provider.getId(), hospitalId);
            return Optional.empty();
        }
        return Optional.of(provider);
    }

    /**
     * Resolve the optional department reference. Returns
     * {@code Optional.empty()} when the config has no department set
     * AND when the department UUID can't be resolved / is cross-tenant.
     * The caller distinguishes "no department configured (fine)" from
     * "configured but unresolvable (skip auto-create)" by checking
     * {@code config.getDepartmentId() != null}. Caught on PR #358
     * Copilot review (High).
     */
    private Optional<Department> resolveDepartment(AdtIntakeProviderConfig config, UUID hospitalId) {
        if (config.getDepartmentId() == null) return Optional.empty();
        Optional<Department> deptOpt = departmentRepository.findById(config.getDepartmentId());
        if (deptOpt.isEmpty()) {
            log.warn("ADT auto-create skipped — departmentId {} in intake config for hospital {} not found in hospital.departments",
                config.getDepartmentId(), hospitalId);
            return Optional.empty();
        }
        Department department = deptOpt.get();
        if (department.getHospital() == null
            || !hospitalId.equals(department.getHospital().getId())) {
            log.warn("ADT auto-create skipped — departmentId {} belongs to hospital {} but receiving hospital is {} (cross-tenant guard)",
                department.getId(),
                department.getHospital() != null ? department.getHospital().getId() : NULL_HOSPITAL_PLACEHOLDER,
                hospitalId);
            return Optional.empty();
        }
        return Optional.of(department);
    }

    /** r53: the safeguarding screen of a labour admission (setter-injected: never part of the constructor). */
    private com.example.hms.service.safeguarding.MinorLabourSafeguarding minorLabourSafeguarding;

    @org.springframework.beans.factory.annotation.Autowired
    void setMinorLabourSafeguarding(com.example.hms.service.safeguarding.MinorLabourSafeguarding minorLabourSafeguarding) {
        this.minorLabourSafeguarding = minorLabourSafeguarding;
    }

    private Admission buildAdmission(
        ProjectionContext ctx,
        AdtIntakeProviderConfig config,
        Staff provider,
        Department department
    ) {
        Admission admission = new Admission();
        // The Patient passed in was loaded via PatientRepository.findByIdUnscoped
        // by the demographic layer; reusing the reference avoids a second
        // tenant-scoped lookup the MLLP worker can't satisfy.
        admission.setPatient(ctx.patient);
        // Stamp the receiving hospital explicitly — do NOT trust
        // provider.getHospital() (already validated to match
        // ctx.hospitalId, but the source of truth for "which hospital
        // is this admission for" is the allowlisted sender, not the
        // config's provider lookup). PR #358 Copilot review (High).
        admission.setHospital(ctx.receivingHospital);
        admission.setAdmittingProvider(provider);
        admission.setDepartment(department);
        admission.setAdmissionType(config.getDefaultAdmissionType());
        admission.setAcuityLevel(config.getDefaultAcuityLevel());
        admission.setChiefComplaint(config.getDefaultChiefComplaint());
        admission.setAdmissionDateTime(
            ctx.parsed.admitDateTime() != null ? ctx.parsed.admitDateTime() : LocalDateTime.now());
        // ADT^A01 is an admit-notification, not a pre-registration.
        // The patient is already physically present at the sending
        // facility; AdmissionStatus.PENDING (pre-registration
        // placeholder) would route the row out of active-admission
        // workflows. PR #358 Copilot review (Medium).
        admission.setStatus(AdmissionStatus.ACTIVE);
        // Reconciliation key — required so the next ADT update (typically
        // an A08) routes back to this row instead of producing a duplicate.
        admission.setExternalVisitNumber(ctx.visitNumber);
        admission.setExternalSendingApplication(ctx.app);
        admission.setExternalSendingFacility(ctx.fac);
        admission.setExternalMessageControlId(ctx.controlId);
        return admission;
    }

    /**
     * A04 (Encounter-only) auto-create branch. Same three-layer gate
     * stack as the A01 path, plus:
     *
     * <ol>
     *   <li>Trigger event must be A04</li>
     *   <li>{@code default_assignment_id} must be populated on the
     *       intake config row (Encounter requires a non-null
     *       {@code assignment})</li>
     *   <li>The resolved {@code Staff}, {@code Department}, and
     *       {@code UserRoleHospitalAssignment} must all belong to the
     *       receiving hospital — enforced both by the resolve helpers
     *       and by {@code Encounter#validate} at write time.</li>
     * </ol>
     *
     * <p>Encounter's {@code @PrePersist} would throw on a mismatched
     * hospital — service-layer validation is defence-in-depth so the
     * failure surfaces as a clean WARN + {@code NO_MATCH} instead of
     * a stack trace in the MLLP worker.
     */
    private Optional<VisitProjectionResult> tryAutoCreateEncounter(ProjectionContext ctx) {
        if (!TRIGGER_A04.equalsIgnoreCase(ctx.parsed.triggerEvent())) return Optional.empty();
        Optional<AutoCreateContext> resolved = resolveAutoCreateContext(ctx);
        if (resolved.isEmpty()) return Optional.empty();
        AutoCreateContext ac = resolved.get();

        if (ac.config().getDefaultAssignmentId() == null) {
            // Hospital opted into auto-create cluster-wide but didn't
            // populate the assignment column required for A04. Visible
            // soak signal: "you've enabled the path, populate the column."
            log.warn("ADT A04 auto-create skipped — intake config for hospital {} has no default_assignment_id (required for Encounter.assignment)",
                ctx.hospitalId);
            return Optional.empty();
        }

        Optional<UserRoleHospitalAssignment> assignmentOpt =
            resolveAssignment(ac.config(), ac.provider(), ctx.hospitalId);
        if (assignmentOpt.isEmpty()) return Optional.empty();

        Encounter encounter = buildEncounter(
            ctx, ac.config(), ac.provider(), ac.department(), assignmentOpt.get());
        encounter = encounterRepository.save(encounter);
        emitEncounterAutoCreateAudit(encounter, ctx);

        log.info("ADT A04 auto-created encounter={} visit={} sender={}/{} hospital={} staff={} msgCtrlId={}",
            encounter.getId(), ctx.visitNumber, ctx.app, ctx.fac, ctx.hospitalId,
            ac.provider().getId(), ctx.loggedControlId);
        return Optional.of(VisitProjectionResult.ENCOUNTER_AUTOCREATED);
    }

    /**
     * Resolve {@link UserRoleHospitalAssignment} and enforce the
     * cross-tenant invariant. Mirrors {@link #resolveProvider} /
     * {@link #resolveDepartment} — defence in depth on top of
     * {@code Encounter#validate}.
     */
    private Optional<UserRoleHospitalAssignment> resolveAssignment(
        AdtIntakeProviderConfig config, Staff provider, UUID hospitalId
    ) {
        Optional<UserRoleHospitalAssignment> opt =
            assignmentRepository.findById(config.getDefaultAssignmentId());
        if (opt.isEmpty()) {
            log.warn("ADT A04 auto-create skipped — defaultAssignmentId {} in intake config for hospital {} not found in security.user_role_hospital_assignment",
                config.getDefaultAssignmentId(), hospitalId);
            return Optional.empty();
        }
        UserRoleHospitalAssignment assignment = opt.get();
        if (assignment.getHospital() == null
            || !hospitalId.equals(assignment.getHospital().getId())) {
            log.warn("ADT A04 auto-create skipped — defaultAssignmentId {} belongs to hospital {} but receiving hospital is {} (cross-tenant guard)",
                assignment.getId(),
                assignment.getHospital() != null ? assignment.getHospital().getId() : NULL_HOSPITAL_PLACEHOLDER,
                hospitalId);
            return Optional.empty();
        }
        // QA D852/D872: a config saved before the write rule existed may pair
        // the physician with another person's assignment, or with a
        // non-physician one; no encounter is recorded under that pairing.
        UUID providerUserId = provider.getUser() != null ? provider.getUser().getId() : null;
        if (!Boolean.TRUE.equals(assignment.getActive())
            || !com.example.hms.service.platform.AdtIntakeProviderConfigService
                .isAdmittingAssignmentOf(assignment, providerUserId)) {
            log.warn("ADT A04 auto-create skipped — defaultAssignmentId {} in intake config for hospital {} is not an active physician assignment of admitting provider {}",
                assignment.getId(), hospitalId, provider.getId());
            return Optional.empty();
        }
        return Optional.of(assignment);
    }

    private Encounter buildEncounter(
        ProjectionContext ctx,
        AdtIntakeProviderConfig config,
        Staff provider,
        Department department,
        UserRoleHospitalAssignment assignment
    ) {
        Encounter encounter = new Encounter();
        encounter.setPatient(ctx.patient);
        // Same load-bearing decision as buildAdmission — stamp the
        // receiving hospital directly. Encounter#validate verifies
        // staff/assignment/department all match this hospital.
        encounter.setHospital(ctx.receivingHospital);
        encounter.setStaff(provider);
        encounter.setAssignment(assignment);
        encounter.setDepartment(department);
        encounter.setEncounterType(config.getDefaultEncounterType());
        encounter.setChiefComplaint(config.getDefaultChiefComplaint());
        encounter.setEncounterDate(
            ctx.parsed.admitDateTime() != null ? ctx.parsed.admitDateTime() : LocalDateTime.now());
        // Reconciliation key — same shape as Admission so the next ADT
        // update (typically an A08) routes back to this row.
        encounter.setExternalVisitNumber(ctx.visitNumber);
        encounter.setExternalSendingApplication(ctx.app);
        encounter.setExternalSendingFacility(ctx.fac);
        encounter.setExternalMessageControlId(ctx.controlId);
        return encounter;
    }

    /**
     * Emit the ENCOUNTER_AUTOCREATED audit row. Same try/catch +
     * warn-on-failure pattern as the admission emitter — audit must
     * never roll back the clinical write.
     */
    private void emitEncounterAutoCreateAudit(Encounter encounter, ProjectionContext ctx) {
        try {
            AuditEventRequestDTO request = AuditEventRequestDTO.builder()
                .eventType(AuditEventType.ENCOUNTER_AUTOCREATED)
                .status(AuditStatus.SUCCESS)
                .entityType(AUDIT_ENTITY_ENCOUNTER)
                .resourceId(encounter.getId().toString())
                .eventDescription(String.format(
                    "ADT^A04 auto-create — visit=%s sender=%s/%s hospital=%s patient=%s msgCtrlId=%s",
                    ctx.quotedVisitNumber(), ctx.quotedApp(), ctx.quotedFac(), ctx.hospitalId,
                    ctx.patient.getId(), ctx.quotedControlId()))
                .build();
            auditEventLogService.logEvent(request);
        } catch (RuntimeException ex) {
            log.warn("audit emission failed for ADT A04 auto-create of encounter {}: {}",
                encounter.getId(), ex.toString());
        }
    }

    /**
     * Emit the ADMISSION_AUTOCREATED audit row. Wrapped in try/catch
     * with warn-on-failure per the hl7-mllp-integration skill rule —
     * audit must never roll back the clinical write.
     */
    private void emitAutoCreateAudit(Admission admission, ProjectionContext ctx) {
        try {
            AuditEventRequestDTO request = AuditEventRequestDTO.builder()
                .eventType(AuditEventType.ADMISSION_AUTOCREATED)
                .status(AuditStatus.SUCCESS)
                .entityType(AUDIT_ENTITY_ADMISSION)
                .resourceId(admission.getId().toString())
                .eventDescription(String.format(
                    "ADT^A01 auto-create — visit=%s sender=%s/%s hospital=%s patient=%s msgCtrlId=%s",
                    ctx.quotedVisitNumber(), ctx.quotedApp(), ctx.quotedFac(), ctx.hospitalId,
                    ctx.patient.getId(), ctx.quotedControlId()))
                .build();
            auditEventLogService.logEvent(request);
        } catch (RuntimeException ex) {
            // SYSTEM-actor audit; no caller User in the MLLP worker.
            // The hl7-mllp-integration skill requires this: audit
            // emission must never roll back the clinical write.
            log.warn("audit emission failed for ADT auto-create of admission {}: {}",
                admission.getId(), ex.toString());
        }
    }

    private void logUnmatched(ProjectionContext ctx) {
        if (!properties.isLogUnmatched()) return;
        // Visible during soak as "ADT would-create" workload. See
        // conflict-resolution runbook for what to do with the warning
        // (typically: enable per-hospital auto-create OR provision an
        // Admission in-app and stamp external_visit_number manually).
        log.warn("ADT visit-sync NO_MATCH — visit={} sender={}/{} hospital={} event={} msgCtrlId={} (no existing Admission or Encounter; auto-create either off or gates failed)",
            ctx.visitNumber, ctx.app, ctx.fac, ctx.hospitalId,
            ctx.parsed.triggerEvent(), ctx.loggedControlId);
    }

    private static String trimToNull(String raw) {
        if (!StringUtils.hasText(raw)) return null;
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Bag-of-fields for the orchestrator → helper hand-off. Keeps the
     * helper signatures from sprouting an 8-argument constructor and
     * keeps {@code projectVisit} under the cognitive-complexity gate.
     *
     * <p>{@code receivingHospital} is the live Hospital reference
     * passed in by the caller (the MLLP-allowlist resolution result).
     * The auto-create branch stamps this directly on the new Admission
     * — never the {@code Staff#getHospital()} indirection — so a
     * mis-configured provider UUID can't relocate the Admission to a
     * different tenant. {@code hospitalId} is the same identity in
     * UUID form, kept for repository lookups that don't need the
     * full entity.
     */
    private static final class ProjectionContext {
        final ParsedAdtMessage parsed;
        final Patient patient;
        final Hospital receivingHospital;
        final UUID hospitalId;
        final String visitNumber;
        final String app;
        final String fac;
        final String controlId;
        /**
         * MSH-10 as the log lines show it: {@link MllpRecordingContext#quotedControlId},
         * computed once so no log call evaluates a method in its arguments.
         */
        final String loggedControlId;

        ProjectionContext(
            ParsedAdtMessage parsed,
            Patient patient,
            Hospital receivingHospital,
            UUID hospitalId,
            String visitNumber,
            String app,
            String fac,
            String controlId
        ) {
            this.parsed = parsed;
            this.patient = patient;
            this.receivingHospital = receivingHospital;
            this.hospitalId = hospitalId;
            this.visitNumber = visitNumber;
            this.app = app;
            this.fac = fac;
            this.controlId = controlId;
            this.loggedControlId = MllpRecordingContext.quotedControlId(controlId);
        }

        /*
         * The sender's text as the persisted audit descriptions show it:
         * quoted and escaped (Hl7SenderText), so a visit number, a sender
         * pair or an MSH-10 cannot end its slot and write text that reads as
         * ours, nor carry an ANSI escape or a line separator into the audit
         * trail. An absent value is Hl7SenderText.ABSENT, unquoted.
         */

        String quotedVisitNumber() {
            return Hl7SenderText.quote(visitNumber);
        }

        String quotedApp() {
            return Hl7SenderText.quote(app);
        }

        String quotedFac() {
            return Hl7SenderText.quote(fac);
        }

        String quotedControlId() {
            return Hl7SenderText.quote(controlId);
        }
    }
}
