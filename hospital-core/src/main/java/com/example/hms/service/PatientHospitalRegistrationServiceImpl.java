package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.PatientStayStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.PatientAlreadyRegisteredException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.PatientHospitalRegistrationMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.PatientHospitalRegistrationRequestDTO;
import com.example.hms.payload.dto.PatientHospitalRegistrationResponseDTO;
import com.example.hms.payload.dto.PatientMultiHospitalSummaryDTO;
import com.example.hms.payload.dto.RegistrationDeskRow;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.support.CrossOrganisationIdentity;
import com.example.hms.service.support.PatientHome;
import com.example.hms.utility.PhoneNumbers;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.Period;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class PatientHospitalRegistrationServiceImpl implements PatientHospitalRegistrationService {
    private static final String REGISTRATION_NOT_FOUND_KEY = "registration.notFound";
    /** The one answer for a patient the link step does not link (unknown, or not linkable from here). */
    static final String MSG_NOT_LINKED = "registration.link.notLinked";
    static final String MSG_LIMIT_REACHED = "registration.link.limitReached";
    static final String CROSS_ORGANISATION_LINK_DESCRIPTION_PREFIX = "Patient linked to hospital '";


    private final PatientHospitalRegistrationRepository registrationRepository;
    private final PatientRepository patientRepository;
    private final HospitalRepository hospitalRepository;
    private final PatientHospitalRegistrationMapper mapper;
    private final RoleValidator roleValidator;
    private final AuditEventLogService auditService;
    private final PatientMrnGenerator mrnGenerator;
    private final com.example.hms.service.support.PatientOrganisationBoundary organisationBoundary;
    private final com.example.hms.repository.PatientRecordSharingOptOutRepository optOutRepository;
    private final com.example.hms.service.support.DeskAccountLookupThrottle lookupThrottle;
    private final CrossOrganisationLinkNotifier linkNotifier;
    /** Which other hospitals of a patient the multi-hospital summary names to a caller. */
    private final com.example.hms.service.support.RecordReadScope recordReadScope;

    // -------------------- CREATE --------------------

    /**
     * Registers an existing patient at the caller's hospital.
     *
     * <p>A patient of the hospital's own organisation is linked as before, named by id, username or e-mail. A
     * patient whose home is another organisation is linked only on the identity of the person at the desk: the
     * first and last name and the date of birth, and at least one of the phone, the national unique id or a record
     * number they hold, all matching the record; the desk attests that the patient is present; and the patient's
     * record sharing is open. Such a link is audited with the attestation and what matched, and the patient is
     * told in their portal.
     *
     * <p>Every patient this step does not link, whatever the reason (no such patient, another organisation's
     * without a matching identity, sharing closed), gets the one answer {@link #notLinked()}: the step does not say
     * who exists. Every link from outside the record's organisation (or naming nobody) takes a place in the desk's
     * link budget before the record is compared, refused or not ({@code DeskAccountLookupThrottle}, apart from the
     * duplicate-check budget); a desk that used it up gets "limit reached", whatever it names.
     */
    @Override
    @Transactional
    public PatientHospitalRegistrationResponseDTO registerPatient(PatientHospitalRegistrationRequestDTO dto) {
        validateRequest(dto);
        boolean identityGiven = requireCompleteIdentityIfGiven(dto);

        // A patient registers at a hospital only; a provider facility answers as
        // an unknown one (provider plan AC-10, AC-11; the entity refuses it too).
        if (isBlank(dto.getHospitalName()) && dto.getHospitalId() == null) {
            throw new FieldBusinessException("hospitalId", "registration.hospital.required");
        }
        final Hospital hospital = !isBlank(dto.getHospitalName())
            ? hospitalRepository.findClinicalByName(dto.getHospitalName())
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFoundByIdentifier", dto.getHospitalName()))
            : hospitalRepository.findClinicalById(dto.getHospitalId())
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", dto.getHospitalId()));

        log.info("Hospital retrieved: name={}", hospital.getName());

        // ── Tenant isolation: a non-super-admin caller may only link patients to
        // their own active hospital — the client-supplied hospitalId/hospitalName
        // would otherwise be a cross-tenant write vector. Null = super-admin, unscoped. ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId != null && !activeHospitalId.equals(hospital.getId())) {
            throw new AccessDeniedException("Cannot register a patient at another hospital.");
        }

        // Before any patient is looked up: a desk that used up its refusals gets one answer, whatever it names.
        UUID actorUserId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        if (lookupThrottle.blocked(actorUserId)) {
            lookupThrottle.auditLinkLimited(actorUserId, hospital.getId());
            throw new BusinessException(MSG_LIMIT_REACHED);
        }

        // QA D756: the patient may be registered ELSEWHERE, so the lookup is
        // unscoped; what this step may do with them is decided just below.
        Patient patient = findNamedPatient(dto).orElse(null);
        // Under the record's lock from here to the commit: two hospitals linking it at once run one after the other,
        // and the second sees the home the first gave it.
        organisationBoundary.lockHome(patient);
        boolean sameOrganisation = patient != null && organisationBoundary.sameOrganisation(patient, hospital);
        List<String> matchedOn = List.of();
        if (!sameOrganisation) {
            // The attempt takes its place in the desk's link budget before the record is compared, in one step with
            // the budget's own check: links running at once cannot pass it together, refused or not.
            if (!lookupThrottle.reserveLinkAttempt(actorUserId)) {
                lookupThrottle.auditLinkLimited(actorUserId, hospital.getId());
                throw new BusinessException(MSG_LIMIT_REACHED);
            }
            matchedOn = patient == null || !identityGiven ? List.of() : matchedIdentifiers(patient, dto, hospital);
            if (matchedOn.isEmpty() || optOutRepository.existsByPatient_IdAndRevokedAtIsNull(patient.getId())) {
                lookupThrottle.auditLinkRefusal(actorUserId, hospital.getId());
                throw notLinked();
            }
        }

        // Prevent duplicate registration for same hospital
        if (registrationRepository.existsByPatientIdAndHospitalId(patient.getId(), hospital.getId())) {
            // QA D771: in the request's language, and without the two UUIDs.
            throw new PatientAlreadyRegisteredException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("registration.alreadyRegistered"));
        }

        // Minor guard
        if (patient.getDateOfBirth() != null
            && Period.between(patient.getDateOfBirth(), LocalDate.now()).getYears() < 18
            && (isBlank(patient.getEmergencyContactName())
                || isBlank(patient.getEmergencyContactPhone())
                || isBlank(patient.getEmergencyContactRelationship()))) {
            throw new IllegalArgumentException("registration.minor.guardianRequired");
        }

        // Generate mrn server-side (immutable) - QA D763: the same hospital
        // format (CNK0123) as a registration opened by patient creation.
        String mrn = mrnGenerator.generate(hospital);

        PatientHospitalRegistration registration = mapper.toEntity(dto, patient, hospital);
        registration.setMrn(mrn);
        registration.setActive(true);
        registration.setRegistrationDate(LocalDate.now());

        // A record for which no home resolves (lockHome above gave one from an earlier registration) takes this
        // hospital as its home, as a record created here would; one that has a home keeps it.
        PatientHospitalRegistration saved = registrationRepository.save(registration);
        if (PatientHome.claimIfNone(patient, hospital)) {
            patientRepository.save(patient);
        }

        log.info("Registered patient {} at hospital {}", patient.getId(), hospital.getId());

        if (sameOrganisation) {
            emitRegistrationAudit(saved, patient, hospital);
        } else {
            emitCrossOrganisationLinkAudit(saved, patient, hospital, actorUserId, matchedOn);
            linkNotifier.notifyLinked(patient, hospital);
        }

        return mapper.toResponseDTO(saved);
    }

    /** The patient the request names, by username or e-mail, else by id. Unscoped: see the caller. */
    private java.util.Optional<Patient> findNamedPatient(PatientHospitalRegistrationRequestDTO dto) {
        if (!isBlank(dto.getPatientUsername())) {
            return patientRepository.findByUsernameOrEmail(dto.getPatientUsername().trim());
        }
        // QA D1258: no patient named at all is a 400 naming the field.
        if (dto.getPatientId() == null) {
            throw new FieldBusinessException("patientId", "registration.patient.required");
        }
        return patientRepository.findByIdUnscoped(dto.getPatientId());
    }

    /**
     * The identity block, judged before any patient is looked up so a refusal here says nothing about who exists:
     * absent, the request names its patient alone (enough inside the organisation only); present, it is complete
     * and attested, or the step refuses it on its fields.
     *
     * @return whether the request carries an identity
     */
    private boolean requireCompleteIdentityIfGiven(PatientHospitalRegistrationRequestDTO dto) {
        boolean anyGiven = !isBlank(dto.getFirstName()) || !isBlank(dto.getLastName()) || dto.getDateOfBirth() != null
            || !isBlank(dto.getPhone()) || !isBlank(dto.getNationalUniqueId()) || !isBlank(dto.getRecordNumber())
            || dto.getPatientPresentAttested() != null;
        if (!anyGiven) {
            return false;
        }
        boolean strongGiven = !isBlank(dto.getPhone()) || !isBlank(dto.getNationalUniqueId())
            || !isBlank(dto.getRecordNumber());
        com.example.hms.exception.RequiredFields.check()
            .require(!isBlank(dto.getFirstName()), "firstName", "registration.link.firstNameRequired")
            .require(!isBlank(dto.getLastName()), "lastName", "registration.link.lastNameRequired")
            .require(dto.getDateOfBirth() != null, "dateOfBirth", "registration.link.dateOfBirthRequired")
            .require(strongGiven, "phone", "registration.link.identifierRequired")
            .require(Boolean.TRUE.equals(dto.getPatientPresentAttested()), "patientPresentAttested",
                "registration.link.attestationRequired")
            .orThrow();
        return true;
    }

    /** What of the typed identity matches the stored record, by name; the rule is {@link CrossOrganisationIdentity}. */
    private List<String> matchedIdentifiers(Patient patient, PatientHospitalRegistrationRequestDTO dto,
                                            Hospital hospital) {
        return CrossOrganisationIdentity.matchedOn(patient, dto.getFirstName(), dto.getLastName(),
            dto.getDateOfBirth(), dto.getPhone(), dto.getNationalUniqueId(), dto.getRecordNumber(),
            PhoneNumbers.callingCodeForCountry(hospital.getCountry()),
            () -> registrationRepository.findByPatientId(patient.getId()).stream()
                .map(PatientHospitalRegistration::getMrn)
                .toList());
    }

    /** The one answer for a patient this step does not link: as for a patient that does not exist. */
    private static ResourceNotFoundException notLinked() {
        return new ResourceNotFoundException(MSG_NOT_LINKED);
    }

    /** The cross-organisation link: who, where, that the patient was attested present, and what matched. */
    private void emitCrossOrganisationLinkAudit(PatientHospitalRegistration saved, Patient patient,
                                                Hospital hospital, UUID actorUserId, List<String> matchedOn) {
        java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("patientId", String.valueOf(patient.getId()));
        details.put("crossOrganisation", true);
        details.put("patientPresentAttested", true);
        details.put("matchedOn", String.join(",", matchedOn));
        logAfterCommit(AuditEventRequestDTO.builder()
            .eventType(AuditEventType.PATIENT_UPDATE)
            .status(AuditStatus.SUCCESS)
            .entityType("PatientHospitalRegistration")
            .resourceId(saved.getId() != null ? saved.getId().toString() : null)
            .userId(actorUserId)
            .userName(HospitalContextHolder.getContextOrEmpty().getPrincipalUsername())
            .patientId(patient.getId())
            .hospitalId(hospital.getId())
            .hospitalName(hospital.getName())
            .resourceName(patient.getId() != null ? patient.getId().toString() : null)
            .eventDescription(CROSS_ORGANISATION_LINK_DESCRIPTION_PREFIX + hospital.getName()
                + "' from another organisation, patient present")
            .details(details)
            .build());
    }

    /**
     * QA D1430: deactivating takes a reason, refused on its field, and the reason is shown on the
     * row; reactivating clears it. A row that stays inactive keeps the reason it was given.
     */
    private void applyActive(PatientHospitalRegistration registration, PatientHospitalRegistrationRequestDTO dto) {
        if (registration.isActive() && !dto.isActive()) {
            String reason = dto.getDeactivationReason();
            if (reason == null || reason.isBlank()) {
                throw new com.example.hms.exception.FieldBusinessException("deactivationReason",
                    "registration.deactivation.reasonRequired");
            }
            registration.setDeactivationReason(reason.trim());
        } else if (dto.isActive()) {
            registration.setDeactivationReason(null);
        }
        registration.setActive(dto.isActive());
    }

    /** QA D1430: ending a patient's registration is on the audit trail; the reason stays on the row. */
    private void auditIfDeactivated(PatientHospitalRegistration saved, boolean wasActive) {
        if (!wasActive || saved.isActive()) {
            return;
        }
        try {
            auditService.logEvent(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.PATIENT_UPDATE)
                .status(AuditStatus.SUCCESS)
                .entityType("PatientHospitalRegistration")
                .resourceId(saved.getId() != null ? saved.getId().toString() : null)
                .userName(HospitalContextHolder.getContextOrEmpty().getPrincipalUsername())
                .hospitalName(saved.getHospital() != null ? saved.getHospital().getName() : null)
                .eventDescription("Patient registration deactivated")
                .build());
        } catch (RuntimeException ex) {
            log.warn("Failed to emit audit for registration {}: {}", saved.getId(), ex.getMessage());
        }
    }

    /** Linking a patient grants this hospital ongoing chart access — auditable. */
    private void emitRegistrationAudit(PatientHospitalRegistration saved, Patient patient, Hospital hospital) {
        logAfterCommit(AuditEventRequestDTO.builder()
            .eventType(AuditEventType.PATIENT_UPDATE)
            .status(AuditStatus.SUCCESS)
            .entityType("PatientHospitalRegistration")
            .resourceId(saved.getId() != null ? saved.getId().toString() : null)
            .userName(HospitalContextHolder.getContextOrEmpty().getPrincipalUsername())
            .hospitalName(hospital.getName())
            .resourceName(patient.getId() != null ? patient.getId().toString() : null)
            .eventDescription("Patient linked to hospital '" + hospital.getName() + "'")
            .build());
    }

    /**
     * A link's success is recorded once its transaction commits, in the audit's own transaction: a link that rolls
     * back (a duplicate registration refused at commit) leaves no success row. The event is built here, in the
     * link's transaction, of ids and names only; nothing is read after the commit. An audit failure never breaks
     * the link. A refusal is audited as before, where it happens.
     */
    private void logAfterCommit(AuditEventRequestDTO event) {
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
            try {
                auditService.logEvent(event);
            } catch (RuntimeException ex) {
                log.warn("Failed to emit audit for registration {}: {}", event.getResourceId(),
                    ex.getClass().getSimpleName());
            }
        });
    }

    /**
     * ── Tenant isolation: by-patient reads disclose the patient's full
     * cross-hospital affiliation history (incl. per-hospital MRNs), so
     * non-super-admin callers only see rows at their own active hospital.
     * Null active hospital = super-admin, unscoped. ──
     */
    private List<PatientHospitalRegistration> scopeToActiveHospital(List<PatientHospitalRegistration> registrations) {
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId == null) {
            return registrations;
        }
        return registrations.stream()
            .filter(r -> r.getHospital() != null && activeHospitalId.equals(r.getHospital().getId()))
            .toList();
    }

    // -------------------- READ --------------------
    @Override
    @Transactional(readOnly = true)
    public PatientHospitalRegistrationResponseDTO getById(UUID id) {
        PatientHospitalRegistration reg = registrationRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(REGISTRATION_NOT_FOUND_KEY, id));
        // ── Tenant isolation: cross-hospital rows read as 404, not 403 ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId != null
            && (reg.getHospital() == null || !activeHospitalId.equals(reg.getHospital().getId()))) {
            throw new ResourceNotFoundException(REGISTRATION_NOT_FOUND_KEY, id);
        }
        return mapper.toResponseDTO(reg);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientHospitalRegistrationResponseDTO> getRegistrationsByPatient(String patientUsername, int page, int size, Boolean active) {
        log.debug("Fetching registrations for patient username: {}, page: {}, size: {}, active: {}", patientUsername, page, size, active);

        List<PatientHospitalRegistration> registrations =
            scopeToActiveHospital(registrationRepository.findByPatientUsername(patientUsername));
        if (active != null) {
            registrations = registrations.stream()
                .filter(r -> r.isActive() == active)
                .toList();
        }
        int fromIndex = Math.min(page * size, registrations.size());
        int toIndex = Math.min(fromIndex + size, registrations.size());
        List<PatientHospitalRegistration> paged = registrations.subList(fromIndex, toIndex);

        return paged.stream()
            .map(mapper::toResponseDTO)
            .toList();
    }

    // UUID-based overloads — PRIMARY (match your controller)
    @Override
    @Transactional(readOnly = true)
    public List<PatientHospitalRegistrationResponseDTO> getRegistrationsByPatient(UUID patientId, int page, int size, Boolean active) {
        log.debug("Fetch by patientId={} page={} size={} active={}", patientId, page, size, active);
        List<PatientHospitalRegistration> registrations =
            scopeToActiveHospital(registrationRepository.findByPatientId(patientId));
        if (active != null) {
            registrations = registrations.stream()
                .filter(r -> r.isActive() == active)
                .toList();
        }
        int fromIndex = Math.min(page * size, registrations.size());
        int toIndex = Math.min(fromIndex + size, registrations.size());
        return registrations.subList(fromIndex, toIndex).stream()
            .map(mapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientHospitalRegistrationResponseDTO> getRegistrationsByPatientAndHospital(
        UUID patientId, UUID hospitalId, Boolean active
    ) {
        return scopeToActiveHospital(registrationRepository.findByPatientId(patientId)).stream()
            .filter(r -> r.getHospital() != null && hospitalId.equals(r.getHospital().getId()))
            .filter(r -> active == null || r.isActive() == active)
            .map(mapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientHospitalRegistrationResponseDTO> getRegistrationsByHospital(
        UUID hospitalId, int page, int size, Boolean active
    ) {
        log.debug("Fetch by hospitalId={} page={} size={} active={}", hospitalId, page, size, active);
        // ── Tenant isolation: a caller may only list their own hospital's desk ──
        // The hospitalId arrives as a client-supplied query param; without this
        // the sibling by-patient/by-id reads were scoped but this one was not.
        // Null active hospital = super-admin, who may read any hospital.
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId != null && !activeHospitalId.equals(hospitalId)) {
            return List.of();
        }
        List<RegistrationDeskRow> rows = registrationRepository.findDeskRowsByHospitalId(hospitalId);
        warnOnOrphanedPatients(hospitalId, rows);
        if (active != null) {
            rows = rows.stream()
                .filter(r -> Boolean.TRUE.equals(r.active()) == active)
                .toList();
        }
        int fromIndex = Math.min(page * size, rows.size());
        int toIndex = Math.min(fromIndex + size, rows.size());
        return rows.subList(fromIndex, toIndex).stream()
            .map(mapper::toDeskResponseDTO)
            .toList();
    }

    /**
     * A registration whose patient row no longer exists still lists, with null
     * patient details — the desk is more useful degraded than absent, and that is
     * what the LEFT JOIN was always for.
     *
     * <p>But the row is broken data and nothing else surfaces it. The schema
     * carries no foreign keys, so nothing prevented it being created and nothing
     * reports it afterwards; before this it announced itself only by 500ing the
     * whole page. Warn once per load, naming the ids, so it stays reconcilable
     * instead of invisible.
     */
    private void warnOnOrphanedPatients(UUID hospitalId, List<RegistrationDeskRow> rows) {
        List<UUID> orphaned = rows.stream()
            .filter(RegistrationDeskRow::hasOrphanedPatient)
            .map(RegistrationDeskRow::id)
            .toList();
        if (!orphaned.isEmpty()) {
            log.warn("Hospital {} has {} registration(s) whose patient row is missing; "
                    + "listing them with null patient details. Registration ids: {}",
                hospitalId, orphaned.size(), orphaned);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientMultiHospitalSummaryDTO> getPatientsRegisteredInMultipleHospitals() {
        // A verified super-admin in global view reads the platform's list. Staff read their own hospital's
        // patients, and of each patient's other hospitals only those the sharing rule opens to them here: a
        // patient who is then left with one hospital is not listed, so the summary never says that a patient
        // is known somewhere it may not name.
        UUID actingHospitalId = recordReadScope.actingHospitalIdOrNullForGlobal();
        if (actingHospitalId == null) {
            return registrationRepository.findPatientsRegisteredInMultipleHospitals();
        }
        java.util.Map<UUID, List<PatientMultiHospitalSummaryDTO>> byPatient = new java.util.LinkedHashMap<>();
        for (PatientMultiHospitalSummaryDTO row
                : registrationRepository.findPatientsRegisteredInMultipleHospitalsIncluding(actingHospitalId)) {
            byPatient.computeIfAbsent(row.getPatientId(), id -> new java.util.ArrayList<>()).add(row);
        }
        // One question for the whole list: the sharing rule is not asked once per patient.
        java.util.Map<UUID, java.util.Set<UUID>> registeredAt = new java.util.LinkedHashMap<>();
        byPatient.forEach((patientId, rows) -> registeredAt.put(patientId, rows.stream()
            .map(PatientMultiHospitalSummaryDTO::getHospitalId)
            .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new))));
        java.util.Map<UUID, java.util.Set<UUID>> readableByPatient =
            recordReadScope.registrationHospitalIdsByPatient(registeredAt, actingHospitalId);
        List<PatientMultiHospitalSummaryDTO> shown = new java.util.ArrayList<>();
        java.util.Map<UUID, List<UUID>> namedByPatient = new java.util.LinkedHashMap<>();
        byPatient.forEach((patientId, rows) -> {
            java.util.Set<UUID> readable = readableByPatient.getOrDefault(patientId, java.util.Set.of());
            List<PatientMultiHospitalSummaryDTO> named = rows.stream()
                .filter(row -> readable.contains(row.getHospitalId()))
                .toList();
            if (named.size() > 1) {
                shown.addAll(named);
                namedByPatient.put(patientId, named.stream().map(PatientMultiHospitalSummaryDTO::getHospitalId).toList());
            }
        });
        // Naming another hospital of a patient is a disclosure: it is accounted, once for the list.
        recordReadScope.recordReachOfMany(namedByPatient, actingHospitalId,
            "Cross-hospital registration summary read at the registering hospital");
        return shown;
    }

    // -------------------- UPDATE --------------------
    @Override
    public PatientHospitalRegistrationResponseDTO patchRegistration(String mrn, PatientHospitalRegistrationRequestDTO dto) {
        log.debug("Patching registration mrn: {}", mrn);

        PatientHospitalRegistration registration = registrationRepository.findByMrnAndHospitalName(mrn, dto.getHospitalName())
            .orElseThrow(() -> new ResourceNotFoundException("registration.notFoundByMrn", mrn));

        boolean wasActive = registration.isActive();
        applyEditableFields(registration, dto, true);
        requireClinicalOnReactivation(registration, wasActive);
        PatientHospitalRegistration updated = registrationRepository.save(registration);
        auditIfDeactivated(updated, wasActive);
        log.info("✅ Patched registration mrn: {}", mrn);
        return mapper.toResponseDTO(updated);
    }

    @Override
    @Transactional
    public void deregisterPatient(UUID id) {
        log.debug("Deregister by registration UUID={}", id);
        PatientHospitalRegistration registration = registrationRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(REGISTRATION_NOT_FOUND_KEY, id));
        // QA r5 tenancy sweep: a write loads under the tenant guard.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(registration.getHospital(), REGISTRATION_NOT_FOUND_KEY, id);
        // The record's home is stored before the registration goes, so removing it never moves the home.
        organisationBoundary.lockHome(registration.getPatient());
        registrationRepository.delete(registration);
        log.info("🗑️ Deregistered Patient Registration ID '{}'", id);
    }

    // UUID-based (primary for your controller)
    @Override
    @Transactional
    public PatientHospitalRegistrationResponseDTO updateRegistration(UUID id, PatientHospitalRegistrationRequestDTO dto) {
        log.debug("Update by registration UUID={}", id);
        PatientHospitalRegistration registration = registrationRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(REGISTRATION_NOT_FOUND_KEY, id));
        // QA r5 tenancy sweep: a write loads under the tenant guard.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(registration.getHospital(), REGISTRATION_NOT_FOUND_KEY, id);
        boolean wasActive = registration.isActive();
        applyEditableFields(registration, dto, false);
        requireClinicalOnReactivation(registration, wasActive);
        PatientHospitalRegistration saved = registrationRepository.save(registration);
        auditIfDeactivated(saved, wasActive);
        return mapper.toResponseDTO(saved);
    }

    // -------------------- helpers --------------------

    /**
     * A registration re-activated at a pharmacy or laboratory (legacy, or
     * planted) is refused here with registerPatient's own answer, the
     * hospital not found, before the entity's guard fails the commit with a
     * 500. The update paths cannot move a registration to another facility;
     * the entity guard stays the backstop for any that could.
     */
    private void requireClinicalOnReactivation(PatientHospitalRegistration registration, boolean wasActive) {
        Hospital hospital = registration.getHospital();
        if (wasActive || !registration.isActive() || hospital == null || hospital.getId() == null) {
            return;
        }
        if (hospitalRepository.findClinicalById(hospital.getId()).isEmpty()) {
            throw new ResourceNotFoundException("hospital.notFound", hospital.getId());
        }
    }
    private void validateRequest(PatientHospitalRegistrationRequestDTO dto) {
        boolean hasUserRef = !isBlank(dto.getPatientUsername()) || dto.getPatientId() != null;
        boolean hasHospitalRef = !isBlank(dto.getHospitalName()) || dto.getHospitalId() != null;
        // QA D1299 (round 28): an IllegalArgumentException carrying the key
        // answered "Choisissez le patient à enregistrer." with no field, before
        // the field-named check in applyEditableFields was ever reached. Both
        // missing references are named in one refusal.
        com.example.hms.exception.RequiredFields.check()
            .require(hasUserRef, "patientId", "registration.patient.required")
            .require(hasHospitalRef, "hospitalId", "registration.hospital.required")
            .orThrow();
    }

    private boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private void applyEditableFields(PatientHospitalRegistration registration, PatientHospitalRegistrationRequestDTO dto, boolean isPatch) {
        if (dto == null) {
            return;
        }

        if (!isPatch || dto.isActive() != registration.isActive()) {
            applyActive(registration, dto);
        }

        if (!isPatch || dto.getCurrentRoom() != null) {
            registration.setCurrentRoom(trim(dto.getCurrentRoom()));
        }

        if (!isPatch || dto.getCurrentBed() != null) {
            registration.setCurrentBed(trim(dto.getCurrentBed()));
        }

        if (!isPatch || dto.getAttendingPhysicianName() != null) {
            registration.setAttendingPhysicianName(trim(dto.getAttendingPhysicianName()));
        }

        PatientStayStatus status = dto.getStayStatus();
        if (!isPatch || status != null) {
            registration.setStayStatus(status);
        }

        // RCPT-CLIN: the desk neither reads this note nor sees its box, and its PUT carries the
        // whole registration back: it kept emptying what an administrator had written.
        boolean deskCaller = com.example.hms.controller.support.ReceptionistResponseShaping.isReceptionistOnly();
        if (!deskCaller && (!isPatch || dto.getReadyForDischargeNote() != null)) {
            registration.setReadyForDischargeNote(trim(dto.getReadyForDischargeNote()));
        }
    }

    private String trim(String value) {
        return value == null ? null : value.trim();
    }
}
