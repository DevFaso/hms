package com.example.hms.service;

import com.example.hms.service.support.PatientChartAccess;
import com.example.hms.security.ActingContext;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.PatientInsuranceMapper;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientInsurance;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.LinkPatientInsuranceRequestDTO;
import com.example.hms.payload.dto.PatientInsuranceRequestDTO;
import com.example.hms.payload.dto.PatientInsuranceResponseDTO;
import com.example.hms.repository.PatientInsuranceRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.utility.RoleValidator;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.service.billing.PayerCatalogueService;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import com.example.hms.payload.dto.OtherHospitalInsuranceDTO;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

@Service
@RequiredArgsConstructor
public class PatientInsuranceServiceImpl implements PatientInsuranceService {
    private static final String PATIENT_REQUIRED_KEY = "patientinsurance.patient.required";
    private static final String ROLE_PATIENT = "PATIENT";
    /** PatientChartAccess's key for a patient id that matches no row (the list read's miss). */
    private static final String CHART_PATIENT_NOT_FOUND_KEY = "patient.notFound";
    private static final String HOSPITAL_REQUIRED_KEY = "hospital.required";
    private static final String INSURANCE_LINK_FORBIDDEN_KEY = "insurance.link.forbidden";
    private static final String INSURANCE_LINK_FORBIDDEN_MSG = "You don't have permission to link insurance in this hospital";
    private static final String ASSIGNMENT_REQUIRED_KEY = "assignment.required";
    /** Owner decision 2026-11-22: the disclosure ledger's reasons for another hospital's policy read here. */
    static final String OTHER_HOSPITAL_READ_DESCRIPTION =
        "Cross-hospital insurance policy identity read to verify at the desk";
    static final String OTHER_HOSPITAL_REUSE_DESCRIPTION =
        "Cross-hospital insurance policy identity reused into this hospital's own coverage";


    private final PatientInsuranceRepository patientInsuranceRepository;
    private final PatientRepository patientRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final PatientInsuranceMapper patientInsuranceMapper;
    private final MessageSource messageSource;
    private final RoleValidator roleValidator;
    private final PatientChartAccess patientChartAccess;
    /**
     * Who the caller is and whether a patient row is theirs: the one ownership
     * check the patient-subject reads share. It resolves the caller through
     * {@code ControllerAuthUtils} (the {@code appUserId} claim on a Keycloak
     * token), where {@code RoleValidator.getCurrentUserId()} is null on one and
     * refused a Keycloak patient their own insurance.
     */
    private final PatientSubjectReadGuard subjectReadGuard;
    private final ActingScopeResolver actingScopeResolver;
    /** Billing-money plan PR 6: the payer catalogue, which says whether a plan may be linked at a hospital. */
    private final PayerCatalogueService payerCatalogueService;
    /** Owner decision 2026-11-22: which other hospitals' policies this caller may see (opt-out, posture, isolation). */
    private final RecordAccessPolicy recordAccessPolicy;
    /** Owner decision 2026-11-22: every policy surfaced from another hospital is accounted like any other reach. */
    private final CrossHospitalReachRecorder reachRecorder;

    @Override
    @Transactional
    public PatientInsuranceResponseDTO addInsuranceToPatient(PatientInsuranceRequestDTO dto, Locale locale) {
        if (dto.getPatientId() == null) {
            throw new FieldBusinessException("patientId", PATIENT_REQUIRED_KEY);
        }

        Patient patient = getPatientOrThrow(dto.getPatientId());
        // PATIENT may only act on self; another patient answers as a missing one
        enforceSelfAccessIfPatient(patient, () -> patientNotFound(dto.getPatientId()));

        PatientInsurance insurance = patientInsuranceMapper.toPatientInsurance(dto, patient);

        // Do NOT stamp assignment during create
        insurance.setAssignment(null);

        PatientInsurance saved = patientInsuranceRepository.save(insurance);
        return patientInsuranceMapper.toPatientInsuranceResponseDTO(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public PatientInsuranceResponseDTO getPatientInsuranceById(UUID insuranceId, Locale locale) {
        // QA D1651: another hospital's row answers exactly as a missing id
        // does, like an edit or a delete; another patient's too.
        PatientInsurance insurance = getScopedInsuranceOrThrow(insuranceId);
        enforceSelfAccessIfPatient(insurance.getPatient(), () -> insuranceNotFound(insuranceId));
        return patientInsuranceMapper.toPatientInsuranceResponseDTO(insurance);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientInsuranceResponseDTO> getInsurancesByPatientId(UUID patientId, Locale locale) {
        // A patient-only caller may name only their own row, and is told so
        // exactly as an unknown id is (PatientChartAccess's answer), BEFORE the
        // chart lookup, whose answers could otherwise tell the two apart.
        if (roleValidator.isPatientOnlyFromAuth() && !subjectReadGuard.ownsPatientRow(patientId)) {
            throw new ResourceNotFoundException(CHART_PATIENT_NOT_FOUND_KEY, patientId);
        }
        getPatientScoped(patientId);

        // QA D1651: the acting hospital's coverage plus legacy rows tagged to
        // no hospital; a patient-only caller sees all of their own.
        UUID hospitalId = roleValidator.isPatientOnlyFromAuth() ? null : roleValidator.requireActiveHospitalId();
        List<PatientInsurance> visible = patientInsuranceRepository.findByPatient_Id(patientId)
            .stream()
            .filter(insurance -> insurance.isVisibleAt(hospitalId))
            .toList();
        return patientInsuranceMapper.toPatientInsuranceResponseDTOs(visible);
    }

    @Override
    @Transactional
    public PatientInsuranceResponseDTO updatePatientInsurance(UUID insuranceId, PatientInsuranceRequestDTO dto, Locale locale) {
        PatientInsurance existing = getScopedInsuranceOrThrow(insuranceId);
        // The record's current owner first: a patient naming their own id in
        // the body must not rewrite, and so take over, another patient's
        // coverage. (The endpoint admits no patient today; the rule is the
        // service's, so a future caller cannot skip it.)
        enforceSelfAccessIfPatient(existing.getPatient(), () -> insuranceNotFound(insuranceId));

        Patient targetPatient = (dto.getPatientId() != null)
            ? getPatientOrThrow(dto.getPatientId())
            : existing.getPatient();

        if (targetPatient == null) {
            throw new FieldBusinessException("patientId", PATIENT_REQUIRED_KEY);
        }
        lockPatient(targetPatient.getId());

        enforceSelfAccessIfPatient(targetPatient, () -> patientNotFound(targetPatient.getId()));

        // Billing-money plan PR 6: a plan named in the edit is linked by the same rule as the "Formule" picker.
        // Review of #1202: the edit never changes the row's hospital tag; a shared (untagged) row gets its own
        // copy only through the "Formule" picker.
        // Review of #1418 (F3): the insurer as it was, so an edit that leaves it and the plan alone (a policy number
        // corrected) is never refused for a link made before D4228, and a new insurer is checked with the new plan.
        String codeBefore = existing.getPayerCode();
        String nameBefore = existing.getProviderName();

        // Apply changes (do not touch assignment here); the insurer first, so a plan named in the same edit is
        // checked against the insurer the row will name.
        patientInsuranceMapper.updateEntityFromDto(existing, dto, targetPatient);
        PlanLink planLink = planForEdit(existing, dto.getPayerPlanId(), insuranceId);
        // QA D4228: an edit of the insurer keeps the plan only when it is still that insurer's plan.
        boolean insurerChanged = !Objects.equals(codeBefore, existing.getPayerCode())
            || !Objects.equals(nameBefore, existing.getProviderName());
        if (planLink == null && insurerChanged) {
            payerCatalogueService.requirePlanOfRecordedInsurer(existing.getPayerPlanId(), existing.getPayerCode(),
                existing.getProviderName(), hospitalOf(existing), "providerName");
        }

        PatientInsurance saved = patientInsuranceRepository.save(existing);
        auditPlanLink(planLink, saved);
        saved = keepOnePrimary(saved, false);
        return patientInsuranceMapper.toPatientInsuranceResponseDTO(saved);
    }

    @Override
    @Transactional
    public void deletePatientInsurance(UUID insuranceId, Locale locale) {
        PatientInsurance existing = getScopedInsuranceOrThrow(insuranceId);
        enforceSelfAccessIfPatient(existing.getPatient(), () -> insuranceNotFound(insuranceId));
        UUID patientId = existing.getPatient() != null ? existing.getPatient().getId() : null;
        UUID hospitalId = hospitalOf(existing);
        lockPatient(patientId);
        patientInsuranceRepository.deleteById(insuranceId);
        // QA D3250: the primary removed, another coverage in force takes its place.
        promotePrimary(patientId, hospitalId, null);
    }

    @Override
    @Transactional
    public PatientInsuranceResponseDTO linkPatientInsurance(UUID insuranceId,
                                                            LinkPatientInsuranceRequestDTO req,
                                                            ActingContext ctx,
                                                            Locale locale) {
        PatientInsurance insurance = getInsuranceOrThrow(insuranceId);
        Patient patient = getPatientOrThrow(req.getPatientId());

        // Decide acting mode
        boolean actAsPatient = isActingAsPatient(ctx);
        UUID actorUserId = resolveActorUserId(ctx);

        // A patient-only caller is held to their own rows whatever X-Act-As
        // says, before the staff checks below, whose answers (400/403) would
        // otherwise differ between a real id and a missing one.
        enforceSelfAccessIfPatient(patient, () -> patientNotFound(req.getPatientId()));
        enforceSelfAccessIfPatient(insurance.getPatient(), () -> insuranceNotFound(insuranceId));

        if (actAsPatient) {
            // A patient links only their own row, and only coverage that is
            // unowned or already theirs: another patient's insurance record
            // could otherwise be re-pointed at the caller. Either refusal
            // answers exactly as the missing id does.
            enforcePatientSelfAccess(patient, () -> patientNotFound(req.getPatientId()));
            enforcePatientSelfAccess(insurance.getPatient(), () -> insuranceNotFound(insuranceId));
            rejectHospitalLinkForPatient(req);
            rejectPlanForPatient(req.getPayerPlanId(), insurance.getPayerPlanId());
        }
        PlanLink planLink = null;
        if (!actAsPatient) {
            UUID hospitalId = resolveHospitalId(req, ctx);
            enforceStaffAuthorization(hospitalId, actorUserId, ctx, locale);
            patientChartAccess.require(patient.getId(), hospitalId);
            lockPatient(patient.getId());
            insurance = rowAtHospital(insurance, hospitalId, actorUserId, () -> insuranceNotFound(insuranceId));
            planLink = applyRequestedPlan(insurance, req.getPayerPlanId(), hospitalId, actorUserId,
                () -> insuranceNotFound(insuranceId));
        }

        // Always attach to patient
        insurance.setPatient(patient);

        PatientInsurance saved = patientInsuranceRepository.save(insurance);
        auditPlanLink(planLink, saved);
        saved = keepOnePrimary(saved, false);
        return patientInsuranceMapper.toPatientInsuranceResponseDTO(saved);
    }

    /* ==================== helpers ==================== */

    /**
     * Same rule as the chart header: resolve unscoped, then authorize against the
     * registration table. {@code findById} is tenant-scoped on Patient.hospitalId
     * — the patient's FIRST hospital — so it 404'd insurance for every
     * multi-hospital patient viewed from their second hospital.
     *
     * <p>READS only. Every write in this class still resolves through
     * {@link #getPatientOrThrow}, deliberately: moving a write onto the
     * registration rule would let a caller at the patient's second hospital
     * create and relink coverage, which is an authorization decision rather
     * than the display fix this is. The split is recorded in tasklist.md so it
     * is a choice, not an oversight — if you are adding a read here, use this
     * method; if you are adding a write, do not change the rule on your own.
     */
    private Patient getPatientScoped(UUID patientId) {
        // A patient-only caller is bounded by ownership and has no hospital to
        // measure against (design Q1), so the adapter refuses them outright —
        // and the argument is evaluated before the call, so the owner branch
        // inside PatientChartAccess could never run: a patient was refused
        // their OWN coverage with 403 PATIENT_OWNED. Pass no hospital for that
        // one scope; the chart helper then admits the caller's own chart and
        // answers every other exactly as a missing one. Every other scope still
        // goes through the adapter, so a staff caller who named no hospital is
        // still told to select one.
        UUID hospitalId = actingScopeResolver.current() instanceof ActingScope.PatientOwned
            ? null
            : roleValidator.requireActiveHospitalId();
        return patientChartAccess.require(patientId, hospitalId);
    }

    private Patient getPatientOrThrow(UUID patientId) {
        return patientRepository.findById(patientId).orElseThrow(() -> patientNotFound(patientId));
    }

    /**
     * Review of #1131 (the D1590 class) and QA D1651: a read, an edit or a
     * delete by id reaches only
     * the rows of the hospital the request acts at, plus legacy rows tagged to
     * no hospital. Another hospital's row answers exactly as a missing one
     * (404), so B's desk can neither change nor remove A's coverage. A
     * patient-only caller is held to their own rows by the ownership check
     * that follows; a verified super-admin in global view has no hospital to
     * measure against.
     */
    private PatientInsurance getScopedInsuranceOrThrow(UUID insuranceId) {
        PatientInsurance insurance = getInsuranceOrThrow(insuranceId);
        if (roleValidator.isPatientOnlyFromAuth()) {
            return insurance;
        }
        if (!insurance.isVisibleAt(roleValidator.requireActiveHospitalId())) {
            throw insuranceNotFound(insuranceId);
        }
        return insurance;
    }

    private PatientInsurance getInsuranceOrThrow(UUID insuranceId) {
        return patientInsuranceRepository.findById(insuranceId).orElseThrow(() -> insuranceNotFound(insuranceId));
    }

    /** The answer for a patient id that matches no row — and for one the caller may not name. */
    private static ResourceNotFoundException patientNotFound(UUID patientId) {
        return new ResourceNotFoundException("patient.notfound", patientId);
    }

    /** The answer for an insurance id that matches no row — and for one the caller may not read. */
    private static ResourceNotFoundException insuranceNotFound(UUID insuranceId) {
        return new ResourceNotFoundException("patientinsurance.notfound", insuranceId);
    }

    /**
     * A PATIENT may only act on their own row. Another patient's answers
     * exactly as a missing one ({@code notFound}), not 403: a 403 for a real
     * id beside a 404 for a made-up one told a patient which ids exist.
     * Ownership is the shared {@link PatientSubjectReadGuard#callerOwns}, so a
     * Keycloak patient (no {@code CustomUserDetails}) is recognised too.
     */
    private void enforceSelfAccessIfPatient(Patient patient, Supplier<ResourceNotFoundException> notFound) {
        if (roleValidator.isPatientOnlyFromAuth()) {
            enforcePatientSelfAccess(patient, notFound);
        }
    }

    @Transactional
    @Override
    public PatientInsuranceResponseDTO upsertAndLinkByInsuranceId(
        UUID insuranceId,
        LinkPatientInsuranceRequestDTO req,
        ActingContext ctx,
        Locale locale
    ) {
        PatientInsurance insurance = getInsuranceOrThrow(insuranceId);

        if (req.getPatientId() == null) {
            throw new FieldBusinessException("patientId", PATIENT_REQUIRED_KEY);
        }
        Patient patient = getPatientOrThrow(req.getPatientId());
        enforceSelfAccessIfPatient(patient, () -> patientNotFound(req.getPatientId()));
        // As in linkPatientInsurance: a patient-only caller is held to their own
        // coverage whatever X-Act-As says, before the staff checks answer.
        enforceSelfAccessIfPatient(insurance.getPatient(), () -> insuranceNotFound(insuranceId));

        boolean actAsPatient = isActingAsPatient(ctx);
        UUID actorUserId = resolveActorUserId(ctx);

        PlanLink planLink = null;
        if (actAsPatient) {
            enforcePatientSelfAccess(patient, () -> patientNotFound(req.getPatientId()));
            enforcePatientSelfAccess(insurance.getPatient(), () -> insuranceNotFound(insuranceId));
            rejectPlanForPatient(req.getPayerPlanId(), insurance.getPayerPlanId());
            insurance.setPatient(patient);
        } else {
            UUID hospitalId = resolveHospitalId(req, ctx);
            enforceStaffAuthorization(hospitalId, actorUserId, ctx, locale);
            patientChartAccess.require(patient.getId(), hospitalId);
            lockPatient(patient.getId());
            insurance = rowAtHospital(insurance, hospitalId, actorUserId, () -> insuranceNotFound(insuranceId));
            insurance.setPatient(patient);
            planLink = applyRequestedPlan(insurance, req.getPayerPlanId(), hospitalId, actorUserId,
                () -> insuranceNotFound(insuranceId));
        }

        PatientInsurance saved = patientInsuranceRepository.save(insurance);
        auditPlanLink(planLink, saved);
        saved = keepOnePrimary(saved, false);
        return patientInsuranceMapper.toPatientInsuranceResponseDTO(saved);
    }

    @Override
    @Transactional
    public PatientInsuranceResponseDTO upsertAndLinkByNaturalKey(
        LinkPatientInsuranceRequestDTO req,
        ActingContext ctx,
        Locale locale
    ) {
        validateNaturalKeyParts(req);

        final UUID patientId = req.getPatientId();
        final String payerCode = req.getPayerCode().trim();
        final String policyNumber = req.getPolicyNumber().trim();

        Patient patient = getPatientOrThrow(patientId);
        enforceSelfAccessIfPatient(patient, () -> patientNotFound(patientId));

        final boolean actAsPatient = isActingAsPatient(ctx);
        final UUID actorUserId = resolveActorUserId(ctx);

        UUID hospitalIdForStaff = null;
        if (actAsPatient) {
            enforcePatientSelfAccess(patient, () -> patientNotFound(patientId));
            rejectHospitalLinkForPatient(req);
        } else {
            hospitalIdForStaff = resolveHospitalId(req, ctx);
            enforceStaffAuthorization(hospitalIdForStaff, actorUserId, ctx, locale);
            patientChartAccess.require(patientId, hospitalIdForStaff);
            // Review of #1284: before any coverage row is written (the primary flag bulk-updates the others).
            lockPatient(patientId);
        }

        PatientInsurance found = findOrCreateInsurance(patientId, payerCode, policyNumber, patient,
            hospitalIdForStaff);
        if (actAsPatient) {
            rejectPlanForPatient(req.getPayerPlanId(), found.getPayerPlanId());
        }

        PlanLink planLink = null;
        final PatientInsurance insurance = actAsPatient ? found
            : rowAtHospital(found, hospitalIdForStaff, actorUserId, () -> insuranceNotFound(found.getId()));
        applyProviderName(insurance, req.getProviderName(), payerCode, hospitalIdForStaff);
        if (!actAsPatient) {
            planLink = applyRequestedPlan(insurance, req.getPayerPlanId(), hospitalIdForStaff, actorUserId,
                () -> insuranceNotFound(insurance.getId()));
        }

        applyPrimaryFlag(req, actAsPatient, insurance, patient, hospitalIdForStaff);

        insurance.setLinkedByUserId(actorUserId);
        insurance.setLinkedAs(actAsPatient ? ROLE_PATIENT : "STAFF");

        PatientInsurance saved = patientInsuranceRepository.save(insurance);

        if (!actAsPatient && Boolean.TRUE.equals(req.getPrimary())) {
            patientInsuranceRepository.unsetOtherPrimariesForPatientInHospital(patient.getId(), saved.getId(), hospitalIdForStaff);
            saved.setPrimary(true);
            saved = patientInsuranceRepository.save(saved);
        }

        auditPlanLink(planLink, saved);
        saved = keepOnePrimary(saved, !actAsPatient && Boolean.FALSE.equals(req.getPrimary()));
        return patientInsuranceMapper.toPatientInsuranceResponseDTO(saved);
    }

    /**
     * Billing-money plan PR 6 (plan section 3.8): the "Formule" picker. The caller holds HOSPITAL_ADMIN,
     * BILLING_SPECIALIST or RECEPTIONIST at the acting hospital (checked before any lookup); the coverage row is that
     * hospital's (another's answers 404, as a missing one); the plan is that hospital's (404 otherwise), of an active
     * payer, not ended. Null removes the link.
     */
    @Override
    @Transactional
    public PatientInsuranceResponseDTO setPayerPlan(UUID insuranceId, UUID payerPlanId, Locale locale) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            throw new BusinessException(HOSPITAL_REQUIRED_KEY);
        }
        UUID actorUserId = resolveActorUserId(null);
        requirePlanLinker(hospitalId, actorUserId);
        PatientInsurance scoped = getScopedInsuranceOrThrow(insuranceId);
        if (Objects.equals(scoped.getPayerPlanId(), payerPlanId)) {
            return patientInsuranceMapper.toPatientInsuranceResponseDTO(scoped);
        }
        // Review of #1202: the patient is one this hospital may chart (registered here, or treated here), else
        // the row answers as a missing one; a shared row is never re-tagged: this hospital gets its own copy.
        patientChartAccess.require(scoped.getPatient() != null ? scoped.getPatient().getId() : null, hospitalId);
        lockPatient(scoped.getPatient() != null ? scoped.getPatient().getId() : null);
        PatientInsurance insurance = scoped.getAssignment() != null
            ? scoped
            : rowAtHospital(scoped, hospitalId, actorUserId, () -> insuranceNotFound(insuranceId));
        PlanLink planLink = applyPayerPlan(insurance, payerPlanId, hospitalId, actorUserId,
            () -> insuranceNotFound(insuranceId));
        PatientInsurance saved = patientInsuranceRepository.save(insurance);
        auditPlanLink(planLink, saved);
        saved = keepOnePrimary(saved, false);
        return patientInsuranceMapper.toPatientInsuranceResponseDTO(saved);
    }

    /* ==================== another hospital's policy, to verify (owner decision 2026-11-22) ==================== */

    /**
     * Owner decision 2026-11-22 (replaces "cross-hospital insurance stays hidden", 2026-11-12): the policy belongs to
     * the patient, the agreement with the insurer to each hospital. The desk (hospital admin, billing specialist,
     * reception) of the acting hospital sees the patient's policies recorded at the other hospitals
     * {@link RecordAccessPolicy#readableHospitalIds} lets it read - so the patient's sharing opt-out and a source
     * hospital's EXPLICIT_CONSENT or SCHEMA isolation still hide them - by their identity only
     * ({@link OtherHospitalInsuranceDTO}), never through {@code patientInsuranceMapper}. A policy this hospital already
     * holds is not repeated. Every one shown is accounted in the disclosure ledger.
     */
    @Override
    @Transactional(readOnly = true)
    public List<OtherHospitalInsuranceDTO> getOtherHospitalPolicies(UUID patientId) {
        UUID hospitalId = requireActingHospital();
        UUID actorUserId = resolveActorUserId(null);
        requirePlanLinker(hospitalId, actorUserId);
        patientChartAccess.require(patientId, hospitalId);
        Set<UUID> others = new HashSet<>(recordAccessPolicy.readableHospitalIds(actorUserId, patientId, hospitalId));
        others.remove(hospitalId);
        if (others.isEmpty()) {
            return List.of();
        }
        List<PatientInsurance> here = heldAt(patientId, hospitalId);
        List<PatientInsurance> candidates = patientInsuranceRepository
            .findByPatient_IdAndAssignment_Hospital_IdIn(patientId, others).stream()
            .filter(row -> others.contains(hospitalOf(row)))
            .toList();
        if (candidates.isEmpty()) {
            return List.of();
        }
        // QA D3601 (r72): each plan is read at its own row's hospital; labelsOf is scoped to this hospital.
        Map<UUID, UUID> hospitalByPlan = new HashMap<>();
        candidates.stream().filter(row -> row.getPayerPlanId() != null)
            .forEach(row -> hospitalByPlan.putIfAbsent(row.getPayerPlanId(), hospitalOf(row)));
        Map<UUID, PayerCatalogueService.PlanLabel> plans = payerCatalogueService.labelsAtHospitals(hospitalByPlan);
        InsurerNames names = new InsurerNames(hospitalId, plans);
        List<PatientInsurance> shown = onePerPolicyAndHospital(candidates.stream()
            .filter(row -> here.stream().noneMatch(own -> samePolicy(own, row, names)))
            .toList(), names);
        if (shown.isEmpty()) {
            return List.of();
        }
        List<PayerCatalogueService.Agreement> agreements = payerCatalogueService.activeAgreementsAt(hospitalId);
        reachRecorder.recordReach(patientId, hospitalId, actorUserId, null,
            CrossHospitalReachRecorder.reachOf(shown.stream().map(PatientInsuranceServiceImpl::hospitalOf).toList(),
                hospitalId),
            OTHER_HOSPITAL_READ_DESCRIPTION);
        return shown.stream()
            .map(row -> toVerify(row, row.getPayerPlanId() == null ? null : plans.get(row.getPayerPlanId()),
                names.of(row), agreements))
            .toList();
    }

    /**
     * Owner decision 2026-11-22: "Reprendre pour cet établissement". The acting hospital gets its OWN coverage row,
     * made from the source policy's identity fields only (policy number, holder relationship, validity dates),
     * unverified, with no plan: it bills no payer share until the desk links one of THIS hospital's formules (plan
     * A-9). With an agreement here the row is named after this hospital's payer (its code and name); without one it
     * keeps the insurer as recorded, an identity-only record, and the desk is told there is no agreement (research
     * 2026-11-22: tiers payant only where the facility holds its own convention). The source row is read only through
     * {@link RecordAccessPolicy} (another one answers as a missing id) and never written. Taking it twice returns the
     * row this hospital already holds.
     */
    @Override
    @Transactional
    public PatientInsuranceResponseDTO reuseOtherHospitalPolicy(UUID sourceInsuranceId) {
        UUID hospitalId = requireActingHospital();
        UUID actorUserId = resolveActorUserId(null);
        requirePlanLinker(hospitalId, actorUserId);
        PatientInsurance source = getInsuranceOrThrow(sourceInsuranceId);
        UUID patientId = source.getPatient() != null ? source.getPatient().getId() : null;
        UUID sourceHospitalId = hospitalOf(source);
        if (patientId == null || sourceHospitalId == null || sourceHospitalId.equals(hospitalId)
            || !recordAccessPolicy.readableHospitalIds(actorUserId, patientId, hospitalId).contains(sourceHospitalId)) {
            throw insuranceNotFound(sourceInsuranceId);
        }
        patientChartAccess.require(patientId, hospitalId);
        lockPatient(patientId);
        reachRecorder.recordReach(patientId, hospitalId, actorUserId, null,
            CrossHospitalReachRecorder.reachOf(List.of(sourceHospitalId), hospitalId),
            OTHER_HOSPITAL_REUSE_DESCRIPTION);
        // Review of #1293: under the patient lock, the same "already held" rule as the list (its own rows and the
        // shared ones it sees), so a stale page or a direct call never makes a second row of the policy.
        InsurerNames names = new InsurerNames(hospitalId, Map.of());
        java.util.Optional<PatientInsurance> held = heldAt(patientId, hospitalId).stream()
            .filter(own -> samePolicy(own, source, names))
            .findFirst();
        if (held.isPresent()) {
            return patientInsuranceMapper.toPatientInsuranceResponseDTO(held.get());
        }
        // This hospital's agreement with the insurer, by the insurer's name as the source hospital knows it (review of
        // #1293 and #1301 M1: never by the code alone), else none: identity only.
        String insurer = names.of(source);
        PayerCatalogueService.Agreement agreement = agreementFor(payerCatalogueService.activeAgreementsAt(hospitalId),
            source, insurer);
        PatientInsurance own = rowAtHospital(identityOf(source, agreement, insurer), hospitalId, actorUserId,
            () -> insuranceNotFound(sourceInsuranceId));
        own.setLinkedByUserId(actorUserId);
        own.setLinkedAs("STAFF");
        PatientInsurance saved = keepOnePrimary(patientInsuranceRepository.save(own), false);
        return patientInsuranceMapper.toPatientInsuranceResponseDTO(saved);
    }

    /**
     * A new, untagged row: the source policy's identity, unverified, no plan. Under this hospital's payer when it has
     * an agreement; otherwise the insurer's name (as the source hospital knows it, QA D3601, else as recorded) and no
     * payer code (another hospital's code is free text that means nothing here, review of #1293).
     */
    private static PatientInsurance identityOf(PatientInsurance source, PayerCatalogueService.Agreement agreement,
                                               String insurer) {
        String name = insurer != null ? insurer : source.getProviderName();
        return PatientInsurance.builder()
            .patient(source.getPatient())
            .payerCode(agreement == null ? null : agreement.payerCode())
            .providerName(agreement == null ? name : agreement.payerName())
            .policyNumber(source.getPolicyNumber())
            .subscriberRelationship(source.getSubscriberRelationship())
            .effectiveDate(source.getEffectiveDate())
            .expirationDate(source.getExpirationDate())
            .primary(false)
            .build();
    }

    /**
     * QA D3601 (r71): one card per policy and hospital. A hospital may hold the same policy twice (its link and an
     * earlier copy); the card shows the row that names a formule, so « FORMULE — » is never shown for a policy the
     * other hospital did file under one.
     */
    private static List<PatientInsurance> onePerPolicyAndHospital(List<PatientInsurance> rows, InsurerNames names) {
        List<PatientInsurance> kept = new java.util.ArrayList<>();
        for (PatientInsurance row : rows) {
            int at = -1;
            for (int i = 0; i < kept.size() && at < 0; i++) {
                PatientInsurance other = kept.get(i);
                if (Objects.equals(hospitalOf(other), hospitalOf(row)) && samePolicy(other, row, names)) {
                    at = i;
                }
            }
            if (at < 0) {
                kept.add(row);
            } else if (kept.get(at).getPayerPlanId() == null && row.getPayerPlanId() != null) {
                kept.set(at, row);
            }
        }
        return kept;
    }

    /**
     * The identity of another hospital's policy, and nothing else of the row (owner decision 2026-11-22). QA D3601
     * (r71): the insurer is shown by its name as the source hospital knows it ({@link InsurerNames}), never this
     * hospital's payer's name (review of #1301 M1), and by the code only when the source names none; the formule by
     * its name.
     */
    private static OtherHospitalInsuranceDTO toVerify(PatientInsurance row, PayerCatalogueService.PlanLabel plan,
                                                      String insurer,
                                                      List<PayerCatalogueService.Agreement> agreements) {
        UserRoleHospitalAssignment assignment = row.getAssignment();
        String recorded = trimToNull(row.getProviderName()) != null ? row.getProviderName().trim() : row.getPayerCode();
        return OtherHospitalInsuranceDTO.builder()
            .sourceInsuranceId(row.getId())
            .sourceHospitalName(assignment != null && assignment.getHospital() != null
                ? assignment.getHospital().getName() : null)
            .insurerName(insurer != null ? insurer : recorded)
            .policyNumber(row.getPolicyNumber())
            .planName(plan == null ? null : plan.planName())
            .holderRelationship(row.getSubscriberRelationship())
            .effectiveDate(row.getEffectiveDate())
            .expirationDate(row.getExpirationDate())
            .declaredOn(row.getCreatedAt() == null ? null : row.getCreatedAt().toLocalDate())
            .agreementHere(agreementFor(agreements, row, insurer) != null)
            .build();
    }

    /** {@link PayerCatalogueService.Agreement#matchRank}: 2 and 3 are the same insurer name. */
    private static final int SAME_NAME_RANK = 2;

    /**
     * This hospital's agreement with the insurer of another hospital's row (review of #1293): matched on the
     * insurer's NAME as that hospital knows it ({@code insurer}, {@link InsurerNames}); a code counts only beside the
     * same name. Without a name there is no agreement: a payer code is unique only within one hospital (V305), so the
     * code alone never matches across hospitals (review of #1301 M1).
     */
    private static PayerCatalogueService.Agreement agreementFor(List<PayerCatalogueService.Agreement> agreements,
                                                                PatientInsurance row, String insurer) {
        if (insurer == null) {
            return null;
        }
        return PayerCatalogueService.Agreement.bestFor(agreements, row.getPayerCode(), insurer)
            .filter(found -> found.matchRank(row.getPayerCode(), insurer) >= SAME_NAME_RANK)
            .orElse(null);
    }

    /**
     * QA D3600 (r71), review of #1301 (M1): the insurer a coverage row names, as the hospital that HOLDS the row knows
     * it. The desk's link form sent the payer code alone, so many rows are named by their code (« MUT-TEST-A »). A
     * code means something only in its own hospital's catalogue, so such a row is named after its own hospital's
     * formule's payer, else its own hospital's payer of that code; with neither it names no insurer (null). A shared
     * (untagged) row is read with the acting hospital's catalogue, where it is held. Lookups are kept per call.
     */
    private final class InsurerNames {

        private final UUID actingHospitalId;
        private final Map<UUID, PayerCatalogueService.PlanLabel> plans;
        private final Map<String, java.util.Optional<String>> catalogue = new HashMap<>();

        InsurerNames(UUID actingHospitalId, Map<UUID, PayerCatalogueService.PlanLabel> plans) {
            this.actingHospitalId = actingHospitalId;
            this.plans = new HashMap<>(plans);
        }

        String of(PatientInsurance row) {
            String code = trimToNull(row.getPayerCode());
            String name = trimToNull(row.getProviderName());
            UUID holder = hospitalOf(row) != null ? hospitalOf(row) : actingHospitalId;
            if (name != null && (code == null || !name.equalsIgnoreCase(code))) {
                // A name; with no code it may still be a code of the holder's catalogue, typed as the name.
                return code == null ? catalogueName(holder, name).orElse(name) : name;
            }
            PayerCatalogueService.PlanLabel plan = planOf(row.getPayerPlanId(), holder);
            if (plan != null && trimToNull(plan.payerName()) != null) {
                return plan.payerName().trim();
            }
            return code == null ? null : catalogueName(holder, code).orElse(null);
        }

        /** The plan's label, read at the hospital that holds the row (QA D3601: never through the acting scope). */
        private PayerCatalogueService.PlanLabel planOf(UUID planId, UUID holder) {
            if (planId == null) {
                return null;
            }
            if (!plans.containsKey(planId)) {
                plans.put(planId, payerCatalogueService.labelsAtHospitals(Map.of(planId, holder)).get(planId));
            }
            return plans.get(planId);
        }

        private java.util.Optional<String> catalogueName(UUID hospitalId, String code) {
            return catalogue.computeIfAbsent(hospitalId + "|" + code.toUpperCase(java.util.Locale.ROOT),
                key -> payerCatalogueService.payerNameAt(hospitalId, code));
        }
    }

    private static String trimToNull(String text) {
        return text == null || text.isBlank() ? null : text.trim();
    }

    /**
     * Review of #1293 (L3): the rows this hospital already holds for the patient - its own and the shared (untagged)
     * ones it sees ({@link PatientInsurance#isVisibleAt}).
     */
    private List<PatientInsurance> heldAt(UUID patientId, UUID hospitalId) {
        List<PatientInsurance> held = new java.util.ArrayList<>(
            patientInsuranceRepository.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId));
        held.addAll(patientInsuranceRepository.findByPatient_IdAndAssignmentIsNull(patientId));
        return held;
    }

    /**
     * The same policy: the same number, of the same insurer. Within one hospital its codes are one catalogue's, so
     * the same code is the same insurer (and so is the same name, {@link PayerCatalogueService.Agreement#matches}).
     * Across hospitals only the same insurer NAME, as each holding hospital knows it ({@link InsurerNames}): the code
     * alone never (review of #1293 and #1301 M1).
     */
    private static boolean samePolicy(PatientInsurance own, PatientInsurance other, InsurerNames names) {
        if (own.getPolicyNumber() == null || !own.getPolicyNumber().equalsIgnoreCase(other.getPolicyNumber())) {
            return false;
        }
        String ownInsurer = names.of(own);
        String otherInsurer = names.of(other);
        boolean sameName = ownInsurer != null && otherInsurer != null
            && new PayerCatalogueService.Agreement(own.getPayerCode(), ownInsurer)
                .matchRank(other.getPayerCode(), otherInsurer) >= SAME_NAME_RANK;
        if (!Objects.equals(hospitalOf(own), hospitalOf(other))) {
            return sameName;
        }
        String ownCode = trimToNull(own.getPayerCode());
        return sameName || (ownCode != null && ownCode.equalsIgnoreCase(trimToNull(other.getPayerCode())))
            || new PayerCatalogueService.Agreement(own.getPayerCode(), own.getProviderName())
                .matches(other.getPayerCode(), other.getProviderName());
    }

    private UUID requireActingHospital() {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            throw new BusinessException(HOSPITAL_REQUIRED_KEY);
        }
        return hospitalId;
    }

    /* ==================== payer plan link (billing-money plan PR 6) ==================== */

    /**
     * Review of #1202: a plan named in the edit, linked by the picker's rules (plan role, a patient this hospital may
     * chart, a plan of this hospital). The edit never changes the row's hospital tag: a shared row is refused and
     * sent to the picker, which gives this hospital its own copy. Naming the plan the row already has changes nothing.
     */
    private PlanLink planForEdit(PatientInsurance existing, UUID payerPlanId, UUID insuranceId) {
        if (payerPlanId == null || Objects.equals(payerPlanId, existing.getPayerPlanId())) {
            return null;
        }
        rejectPlanForPatientOnly(payerPlanId);
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            throw new BusinessException(HOSPITAL_REQUIRED_KEY);
        }
        UUID actorUserId = resolveActorUserId(null);
        requirePlanLinker(hospitalId, actorUserId);
        patientChartAccess.require(existing.getPatient() != null ? existing.getPatient().getId() : null, hospitalId);
        if (existing.getAssignment() == null) {
            throw new FieldBusinessException("payerPlanId", "patientinsurance.payerPlan.sharedRow");
        }
        return applyPayerPlan(existing, payerPlanId, hospitalId, actorUserId, () -> insuranceNotFound(insuranceId));
    }

    /** A change of a row's plan, audited after the row is saved (a new row has no id before). */
    private record PlanLink(UUID hospitalId, UUID actorUserId) {
    }

    /** A plan named in a link or an edit request: linked by the picker's rule; null leaves the link as it is. */
    private PlanLink applyRequestedPlan(PatientInsurance insurance, UUID payerPlanId, UUID hospitalId,
                                        UUID actorUserId, Supplier<ResourceNotFoundException> notFound) {
        if (payerPlanId == null || Objects.equals(insurance.getPayerPlanId(), payerPlanId)) {
            return null;
        }
        requirePlanLinker(hospitalId, actorUserId);
        return applyPayerPlan(insurance, payerPlanId, hospitalId, actorUserId, notFound);
    }

    /**
     * The one place a coverage row's plan changes (PayerCatalogueGuardTest). A plan of the row's hospital only, on a
     * row tagged to that hospital: a shared (untagged) row reaches here only as this hospital's own copy
     * ({@link #rowAtHospital}), and any other row answers exactly as a missing one. Never changes the tag.
     */
    private PlanLink applyPayerPlan(PatientInsurance insurance, UUID payerPlanId, UUID hospitalId, UUID actorUserId,
                                    Supplier<ResourceNotFoundException> notFound) {
        if (Objects.equals(insurance.getPayerPlanId(), payerPlanId)) {
            return null;
        }
        if (payerPlanId != null) {
            payerCatalogueService.requireLinkablePlan(payerPlanId, hospitalId);
            if (insurance.getAssignment() == null || !insurance.isVisibleAt(hospitalId)) {
                throw notFound.get();
            }
            // QA D4228: the plan billed is a plan of the insurer the row names, never another payer's.
            payerCatalogueService.requirePlanOfRecordedInsurer(payerPlanId, insurance.getPayerCode(),
                insurance.getProviderName(), hospitalId);
        }
        insurance.setPayerPlanId(payerPlanId);
        return new PlanLink(hospitalId, actorUserId);
    }

    /** Only the hospital admin, the billing specialist and reception link a coverage to a plan (plan section 3.8). */
    private void requirePlanLinker(UUID hospitalId, UUID actorUserId) {
        if (actorUserId == null || !roleValidator.canLinkPayerPlan(actorUserId, hospitalId)) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolve("patientinsurance.payerPlan.forbidden"));
        }
    }

    /**
     * A patient acting as a patient never picks the plan their coverage is billed under; naming the plan it already
     * has changes nothing and is let through.
     */
    private static void rejectPlanForPatient(UUID payerPlanId, UUID current) {
        if (payerPlanId != null && !payerPlanId.equals(current)) {
            throw new FieldBusinessException("payerPlanId", "patientinsurance.payerPlan.staffOnly");
        }
    }

    private void rejectPlanForPatientOnly(UUID payerPlanId) {
        if (roleValidator.isPatientOnlyFromAuth()) {
            rejectPlanForPatient(payerPlanId, null);
        }
    }

    /**
     * Review of #1202 (the re-tag class): the row a staff write at {@code hospitalId} acts on. A new row is tagged to
     * the hospital; a row already this hospital's is re-stamped with the caller's assignment there; another
     * hospital's answers as a missing one. A SHARED row (tagged to no hospital, so visible to every hospital) is never
     * re-tagged, which would take it away from every other hospital: this hospital gets its own copy (decision
     * 2026-11-12, "B gets its own copy through its own desk"), found again on a later write, and the shared row stays
     * as it was.
     */
    private PatientInsurance rowAtHospital(PatientInsurance insurance, UUID hospitalId, UUID actorUserId,
                                           Supplier<ResourceNotFoundException> notFound) {
        UserRoleHospitalAssignment assignment = resolveStaffAssignment(actorUserId, hospitalId);
        if (insurance.getId() == null || insurance.getAssignment() != null) {
            tagForStaffHospital(insurance, assignment, notFound);
            return insurance;
        }
        PatientInsurance copy = existingCopyAt(insurance, hospitalId).orElseGet(() -> copyOf(insurance));
        tagForStaffHospital(copy, assignment, notFound);
        copy.setLinkedByUserId(actorUserId);
        copy.setLinkedAs("STAFF");
        return copy;
    }

    /** This hospital's copy of a shared row, made by an earlier write (same patient, payer or insurer, policy). */
    private java.util.Optional<PatientInsurance> existingCopyAt(PatientInsurance shared, UUID hospitalId) {
        UUID patientId = shared.getPatient() != null ? shared.getPatient().getId() : null;
        if (patientId == null || shared.getPolicyNumber() == null) {
            return java.util.Optional.empty();
        }
        if (shared.getPayerCode() != null) {
            return patientInsuranceRepository
                .findFirstByPatient_IdAndAssignment_Hospital_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                    patientId, hospitalId, shared.getPayerCode(), shared.getPolicyNumber());
        }
        return patientInsuranceRepository
            .findFirstByPatient_IdAndAssignment_Hospital_IdAndProviderNameIgnoreCaseAndPolicyNumberIgnoreCase(
                patientId, hospitalId, shared.getProviderName(), shared.getPolicyNumber());
    }

    /** A new, untagged row with the shared row's coverage details (no plan: the caller sets it). */
    private static PatientInsurance copyOf(PatientInsurance shared) {
        return PatientInsurance.builder()
            .patient(shared.getPatient())
            .payerCode(shared.getPayerCode())
            .providerName(shared.getProviderName())
            .policyNumber(shared.getPolicyNumber())
            .groupNumber(shared.getGroupNumber())
            .subscriberName(shared.getSubscriberName())
            .subscriberRelationship(shared.getSubscriberRelationship())
            .effectiveDate(shared.getEffectiveDate())
            .expirationDate(shared.getExpirationDate())
            .primary(false)
            .build();
    }

    private void auditPlanLink(PlanLink planLink, PatientInsurance saved) {
        if (planLink != null && saved != null) {
            payerCatalogueService.auditCoverageLink(saved.getId(), saved.getPayerPlanId(), planLink.hospitalId(),
                planLink.actorUserId());
        }
    }

    /* ==================== shared helpers ==================== */

    private boolean isActingAsPatient(ActingContext ctx) {
        return ctx != null && ctx.mode() != null && ROLE_PATIENT.equalsIgnoreCase(ctx.mode().name());
    }

    /**
     * The acting user. {@code ActingContext.userId} is filled only for a
     * password-login principal, and {@code RoleValidator.getCurrentUserId()} is
     * null on a Keycloak token, so the caller is resolved the way every
     * patient-subject read resolves it (the {@code appUserId} claim).
     */
    private UUID resolveActorUserId(ActingContext ctx) {
        return (ctx != null && ctx.userId() != null) ? ctx.userId() : subjectReadGuard.callerUserId().orElse(null);
    }

    /**
     * Acting as PATIENT: the row must be the caller's own. {@code null} (an
     * insurance record not yet linked to anyone) passes. A foreign row
     * answers exactly as a missing one.
     */
    private void enforcePatientSelfAccess(Patient patient, Supplier<ResourceNotFoundException> notFound) {
        if (patient != null && !subjectReadGuard.callerOwns(patient)) {
            throw notFound.get();
        }
    }

    private void rejectHospitalLinkForPatient(LinkPatientInsuranceRequestDTO req) {
        if (req.getHospitalId() != null) {
            throw new com.example.hms.exception.FieldBusinessException("hospitalId", "patient.cannot.link.hospital");
        }
    }

    private void enforceStaffAuthorization(UUID hospitalId, UUID actorUserId, ActingContext ctx, Locale locale) {
        if (hospitalId == null) {
            throw new BusinessException(HOSPITAL_REQUIRED_KEY);
        }
        final boolean hasChosenRole = ctx != null && ctx.roleCode() != null && !ctx.roleCode().isBlank();
        final boolean jwtGlobalOverride = roleValidator.isSuperAdminFromAuth()
            || roleValidator.isHospitalAdminFromAuthGlobalOnly();

        if (hasChosenRole) {
            roleValidator.validateRoleOrThrow(actorUserId, hospitalId, ctx.roleCode().trim());
        } else {
            final boolean hasScopedPermission = roleValidator.canLinkInsurance(actorUserId, hospitalId);
            if (!hasScopedPermission && !jwtGlobalOverride) {
                throw new AccessDeniedException(
                    messageSource.getMessage(INSURANCE_LINK_FORBIDDEN_KEY, null,
                        INSURANCE_LINK_FORBIDDEN_MSG, locale));
            }
        }
    }

    /**
     * Review of #1131 (the D1590 class): a staff link tags the row with the
     * caller's hospital. A row another hospital already holds is never
     * re-tagged (it would vanish from that desk and could become this
     * hospital's primary); it answers exactly as a missing row does.
     */
    private static void tagForStaffHospital(PatientInsurance insurance, UserRoleHospitalAssignment assignment,
                                            Supplier<ResourceNotFoundException> notFound) {
        UserRoleHospitalAssignment held = insurance.getAssignment();
        UUID heldBy = held != null && held.getHospital() != null ? held.getHospital().getId() : null;
        UUID caller = assignment.getHospital() != null ? assignment.getHospital().getId() : null;
        if (heldBy != null && !heldBy.equals(caller)) {
            throw notFound.get();
        }
        // Review of #1202: an existing shared row is never re-tagged (rowAtHospital copies it instead).
        if (held == null && insurance.getId() != null) {
            throw new IllegalStateException("patientinsurance.sharedRow.neverRetagged");
        }
        insurance.setAssignment(assignment);
    }

    private UserRoleHospitalAssignment resolveStaffAssignment(UUID actorUserId, UUID hospitalId) {
        return assignmentRepository
            .findFirstByUser_IdAndHospital_IdAndActiveTrue(actorUserId, hospitalId)
            .orElseThrow(() -> new BusinessException(ASSIGNMENT_REQUIRED_KEY));
    }

    private void validateNaturalKeyParts(LinkPatientInsuranceRequestDTO req) {
        // QA D1355 class (round 30): the patient, the payer and the policy named in one refusal.
        com.example.hms.exception.RequiredFields.check()
            .requireValue(req == null ? null : req.getPatientId(), "patientId", PATIENT_REQUIRED_KEY)
            .requireValue(req == null ? null : req.getPayerCode(), "payerCode", "patientinsurance.payer.required")
            .requireValue(req == null ? null : req.getPolicyNumber(), "policyNumber", "patientinsurance.policy.required")
            .orThrow();
    }

    /**
     * Review of #1131 (the D1590 class): the policy as the caller's hospital
     * holds it, else one tagged to no hospital yet, else a new row. A staff
     * link at hospital B never finds, and so never re-tags or promotes,
     * hospital A's row; B gets its own. A patient (no hospital) reaches only
     * untagged rows.
     */
    private PatientInsurance findOrCreateInsurance(UUID patientId, String payerCode, String policyNumber, Patient patient,
                                                   UUID hospitalId) {
        java.util.Optional<PatientInsurance> here = hospitalId == null
            ? java.util.Optional.empty()
            : patientInsuranceRepository
                .findFirstByPatient_IdAndAssignment_Hospital_IdAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                    patientId, hospitalId, payerCode, policyNumber);
        PatientInsurance insurance = here
            .or(() -> patientInsuranceRepository
                .findFirstByPatient_IdAndAssignmentIsNullAndPayerCodeIgnoreCaseAndPolicyNumberIgnoreCase(
                    patientId, payerCode, policyNumber))
            .orElse(null);

        if (insurance == null) {
            insurance = new PatientInsurance();
            insurance.setPatient(patient);
            insurance.setPayerCode(payerCode);
            insurance.setPolicyNumber(policyNumber);
        } else {
            insurance.setPatient(patient);
        }
        return insurance;
    }

    /**
     * QA D925: {@code provider_name} is required, and a policy created through
     * the natural-key link had none, so every new link answered 500 (or 400
     * "providerName: must not be blank" when it was also made primary). A
     * typed name wins; otherwise an existing policy keeps the name it has.
     *
     * <p>QA D3600 (r71): the desk's link form sends the payer code alone, so
     * every row it made was named by its code (« MUT-TEST-A »), and another
     * hospital's agreement with the insurer was never recognised by name. A
     * name that is only the code is no name: the row is filed under the name
     * of the acting hospital's payer of that code, and keeps the code only
     * when there is none (a patient's own add names no hospital).
     */
    private void applyProviderName(PatientInsurance insurance, String typed, String payerCode, UUID hospitalId) {
        String name = typed == null ? null : typed.trim();
        if (namesTheInsurer(name, payerCode)) {
            insurance.setProviderName(name);
            return;
        }
        if (namesTheInsurer(insurance.getProviderName(), payerCode)) {
            return;
        }
        insurance.setProviderName(payerCatalogueService.payerNameAt(hospitalId, payerCode).orElse(payerCode));
    }

    /** A name that is neither blank nor only the payer code. */
    private static boolean namesTheInsurer(String name, String payerCode) {
        return name != null && !name.isBlank() && !name.trim().equalsIgnoreCase(payerCode);
    }

    private void applyPrimaryFlag(LinkPatientInsuranceRequestDTO req, boolean actAsPatient,
                                  PatientInsurance insurance, Patient patient, UUID hospitalId) {
        if (actAsPatient || req.getPrimary() == null) {
            return;
        }
        if (Boolean.TRUE.equals(req.getPrimary())) {
            patientInsuranceRepository.unsetOtherPrimariesForPatientInHospital(patient.getId(), insurance.getId(), hospitalId);
            insurance.setPrimary(true);
        } else {
            insurance.setPrimary(false);
        }
    }

    /**
     * QA D3250 (r70): exactly one primary coverage per patient and hospital. A patient's only policy, linked without
     * « Définir comme principale », stayed non-primary: the invoice billed it ({@code CoverageOrder}) while the desk
     * said « Problème d'assurance » and the check-in tick recorded nothing. After every write of a hospital's
     * coverage row: when no coverage of that patient at that hospital in force today is primary, the first in force
     * ({@link com.example.hms.service.billing.CoverageOrder#ordered}: the oldest) becomes primary; a second primary
     * is unset. A row the staff explicitly unticked ({@code declined}) is passed over while another is in force. A
     * shared (untagged) row has no hospital and is left alone.
     *
     * @return the row written, as it now stands
     */
    private PatientInsurance keepOnePrimary(PatientInsurance saved, boolean declined) {
        UUID hospitalId = hospitalOf(saved);
        UUID patientId = saved.getPatient() != null ? saved.getPatient().getId() : null;
        if (hospitalId == null || patientId == null || saved.getId() == null) {
            return saved;
        }
        // Review of #1284: every write took the patient row lock first (lockPatient), so two links of one patient
        // run one after the other and the second reads the first's coverage before choosing the primary.
        lockPatient(patientId);
        if (saved.isPrimary()) {
            // The row just made (or kept) primary is the one; any other primary of this hospital is unset.
            patientInsuranceRepository.unsetOtherPrimariesForPatientInHospital(patientId, saved.getId(), hospitalId);
        } else {
            promotePrimary(patientId, hospitalId, declined ? saved.getId() : null);
        }
        return patientInsuranceRepository.findByIdAndAssignment_Hospital_Id(saved.getId(), hospitalId).orElse(saved);
    }

    /**
     * Review of #1284: the patient row lock, taken at the START of every coverage write, before any coverage row is
     * written: two writes of one patient's coverage then queue on one lock and can never deadlock on the rows the
     * primary flag bulk-updates. Taking it again in the same transaction is free.
     */
    private void lockPatient(UUID patientId) {
        if (patientId != null) {
            patientRepository.lockByIdUnscoped(patientId);
        }
    }

    /** Makes the first coverage in force today primary when none in force is (QA D3250); {@code passOver} last. */
    private void promotePrimary(UUID patientId, UUID hospitalId, UUID passOver) {
        if (patientId == null || hospitalId == null) {
            return;
        }
        List<PatientInsurance> rows = patientInsuranceRepository.findByPatient_IdAndAssignment_Hospital_Id(patientId,
            hospitalId);
        List<PatientInsurance> inForce = com.example.hms.service.billing.CoverageOrder.ordered(rows,
            java.time.LocalDate.now(java.time.ZoneId.systemDefault()));
        if (inForce.isEmpty()) {
            return;
        }
        if (inForce.get(0).isPrimary()) {
            // Review of #1284: a second primary (written before this rule, or by a race) is unset.
            if (com.example.hms.service.billing.CoverageOrder.primaryCount(rows) > 1) {
                patientInsuranceRepository.unsetOtherPrimariesForPatientInHospital(patientId, inForce.get(0).getId(),
                    hospitalId);
            }
            return;
        }
        PatientInsurance chosen = inForce.stream()
            .filter(row -> passOver == null || !passOver.equals(row.getId()))
            .findFirst()
            .orElse(inForce.get(0));
        patientInsuranceRepository.unsetOtherPrimariesForPatientInHospital(patientId, chosen.getId(), hospitalId);
        PatientInsurance fresh = patientInsuranceRepository.findByIdAndAssignment_Hospital_Id(chosen.getId(), hospitalId)
            .orElse(chosen);
        fresh.setPrimary(true);
        patientInsuranceRepository.save(fresh);
    }

    /** The hospital a coverage row is tagged to, or null for a shared (untagged) row. */
    private static UUID hospitalOf(PatientInsurance insurance) {
        return insurance != null && insurance.getAssignment() != null && insurance.getAssignment().getHospital() != null
            ? insurance.getAssignment().getHospital().getId() : null;
    }

    private UUID resolveHospitalId(LinkPatientInsuranceRequestDTO req, ActingContext ctx) {
        if (req.getHospitalId() != null) {
            return req.getHospitalId();
        }
        return ctx != null ? ctx.hospitalId() : null;
    }

}
