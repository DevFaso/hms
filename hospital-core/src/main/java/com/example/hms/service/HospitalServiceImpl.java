package com.example.hms.service;

import com.example.hms.enums.FacilityType;
import com.example.hms.enums.ProviderVerificationStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ConflictException;
import com.example.hms.repository.provider.ProviderVerificationRepository;
import com.example.hms.utility.MessageUtil;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.HospitalMapper;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.payload.dto.DepartmentSummaryDTO;
import com.example.hms.payload.dto.HospitalRequestDTO;
import com.example.hms.payload.dto.HospitalResponseDTO;
import com.example.hms.payload.dto.HospitalWithDepartmentsDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.support.HospitalScopeUtils;
import com.example.hms.utility.HospitalLocaleRules;
import com.example.hms.utility.RoleValidator;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.Objects;
import java.util.UUID;

@Service
public class HospitalServiceImpl implements HospitalService {

    /** The directory's message for an unknown provider type, reused for the list's super-admin filter. */
    static final String MSG_PROVIDER_TYPE_INVALID = "provider.type.invalid";

    private static final String HOSPITAL_NOT_FOUND = "hospital.notFound";

    private final HospitalRepository hospitalRepository;
    private final OrganizationRepository organizationRepository;
    private final HospitalMapper hospitalMapper;
    private final MessageSource messageSource;
    private final RoleValidator roleValidator;
    private final ProviderVerificationRepository providerVerificationRepository;


    public HospitalServiceImpl(HospitalRepository hospitalRepository,
                               OrganizationRepository organizationRepository,
                               HospitalMapper hospitalMapper,
                               MessageSource messageSource,
                               RoleValidator roleValidator,
                               ProviderVerificationRepository providerVerificationRepository) {
        this.hospitalRepository = hospitalRepository;
        this.organizationRepository = organizationRepository;
        this.hospitalMapper = hospitalMapper;
        this.messageSource = messageSource;
        this.roleValidator = roleValidator;
        this.providerVerificationRepository = providerVerificationRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public List<HospitalResponseDTO> getAllHospitals(UUID organizationId,
                                                     Boolean unassignedOnly,
                                                     String city,
                                                     String state,
                                                     String facilityType,
                                                     Locale locale) {
        FacilityType type = listFacilityType(facilityType);
        boolean providerList = type != FacilityType.HOSPITAL;
        UUID organizationFilter = Boolean.TRUE.equals(unassignedOnly) ? null : organizationId;
        Boolean unassignedFilter = Boolean.TRUE.equals(unassignedOnly) ? Boolean.TRUE : null;
        String normalizedCity = normalizeQuery(city);
        String normalizedState = normalizeQuery(state);

        List<Hospital> hospitals = providerList
            ? hospitalRepository.findAllForFiltersByFacilityType(type, organizationFilter, unassignedFilter,
                normalizedCity, normalizedState)
            : hospitalRepository.findAllForFilters(organizationFilter, unassignedFilter, normalizedCity, normalizedState);
        if (hospitals == null || hospitals.isEmpty()) {
            return List.of();
        }

        // QA D36: the full record (address, phone, email, licence) is the
        // caller's own hospitals' only; a super-admin reads every one. The
        // destination picker of cross-hospital workflows reads the directory
        // ({@link #getHospitalDirectory()}) instead.
        return applyHospitalScope(hospitals).stream()
                .filter(java.util.Objects::nonNull)
                .map(hospitalMapper::toHospitalDTO)
                .toList();
    }

    /**
     * AC-11: the list is clinical unless a verified super-admin names a
     * provider type. Who first, then what: anyone else naming any type but
     * HOSPITAL (an unknown one included) gets the same 403, before the value
     * is parsed and before any read; only a super-admin's unknown type is a
     * 400 ({@code provider.type.invalid}, case-insensitive parse shared with
     * the directory).
     */
    private FacilityType listFacilityType(String raw) {
        if (raw == null || raw.isBlank() || FacilityType.HOSPITAL.name().equalsIgnoreCase(raw.trim())) {
            return FacilityType.HOSPITAL;
        }
        if (!roleValidator.isSuperAdminFromJwtClaim()) {
            throw new AccessDeniedException("Access denied");
        }
        try {
            return FacilityType.fromParameter(raw);
        } catch (IllegalArgumentException unknown) {
            throw new BusinessException(MSG_PROVIDER_TYPE_INVALID);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<com.example.hms.payload.dto.HospitalDirectoryEntryDTO> getHospitalDirectory() {
        List<Hospital> hospitals = hospitalRepository.findAllForFilters(null, null, null, null);
        if (hospitals == null) {
            return List.of();
        }
        return hospitals.stream()
                .filter(h -> h != null && h.isActive())
                .map(h -> new com.example.hms.payload.dto.HospitalDirectoryEntryDTO(h.getId(), h.getName(), h.getCity()))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public HospitalResponseDTO getHospitalById(UUID id, Locale locale) {
        Hospital hospital = getHospitalOrThrow(id);
        requireHospitalScope(hospital.getId(), locale);
        HospitalResponseDTO dto = hospitalMapper.toHospitalDTO(hospital);
        // QA D3059 (r68): the locks applyCodeChange and applyLocale enforce, shown before the save.
        dto.setCodeLocked(hospitalRepository.hasAllocatedInvoiceNumber(hospital.getId()));
        dto.setCurrencyLocked(hasInvoiceOrPrice(hospital.getId()));
        return dto;
    }

    @Override
    @Transactional(readOnly = true)
    public HospitalResponseDTO getHospitalByIdUnscoped(UUID id, Locale locale) {
        Hospital hospital = getHospitalOrThrow(id);
        return hospitalMapper.toHospitalDTO(hospital);
    }

    @Override
    @Transactional
    public HospitalResponseDTO createHospital(HospitalRequestDTO dto, Locale locale) {
        validateSuperAdminOrThrow(locale);
        validateAddressFields(dto, null, locale);
        dto.setPhoneNumber(requireFacilityPhone(dto.getPhoneNumber(), dto.getCountry()));
        // QA D285: "Clinique  X " and "clinique x" are one hospital; the name
        // is stored as typed, minus stray blanks, and checked the same way.
        dto.setName(normalizeName(dto.getName()));

        boolean exists = hospitalRepository.existsByNameIgnoreCaseAndZipCode(dto.getName(), dto.getZipCode());
        if (exists) {
            String message = messageSource.getMessage("hospital.exists",
                    new Object[]{dto.getName()}, "Hospital already exists.", locale);
            throw new ConflictException("name:" + message); // QA D167: a 409, not Kafka's exception (which answered 500)
        }

        Organization organization = null;
        if (dto.getOrganizationId() != null) {
            organization = getOrganizationOrThrow(dto.getOrganizationId());
        }

        Hospital hospital = hospitalMapper.toHospital(dto);
        if (organization != null) {
            hospital.setOrganization(organization);
        }

        // QA r65 D2500: the super-admin's own code when one is typed (unique,
        // validated), a generated one otherwise.
        hospital.setCode(HospitalLocaleRules.isBlank(dto.getCode())
            ? generateHospitalCode(dto.getName())
            : requireFreeCode(dto.getCode(), null));
        applyLocale(dto, hospital);

        Hospital saved = hospitalRepository.save(hospital);
        return hospitalMapper.toHospitalDTO(saved);
    }

    /**
     * QA r65 D2500: a typed code, validated and not held by another facility
     * (the comparison ignores case, as the unique lookup does).
     *
     * @param ownId the hospital being edited, whose own code is not a clash; null on create
     */
    private String requireFreeCode(String raw, UUID ownId) {
        String code = HospitalLocaleRules.requireCode(raw);
        boolean taken = hospitalRepository.findByCodeIgnoreCase(code)
            .filter(other -> !other.getId().equals(ownId))
            .isPresent();
        if (taken) {
            throw new ConflictException(HospitalLocaleRules.FIELD_CODE + ":"
                + MessageUtil.resolveOrRaw("hospital.code.exists", code));
        }
        return code;
    }

    /**
     * Rule 3: a hospital that has a price or an invoice has amounts in its
     * currency. An allocated invoice number counts as an invoice: the number
     * is committed on its own before the invoice that carries it, so it is
     * what a concurrent first invoice shows this check.
     */
    private boolean hasInvoiceOrPrice(UUID hospitalId) {
        return hospitalRepository.hasPriceListItem(hospitalId)
            || hospitalRepository.hasInvoice(hospitalId)
            || hospitalRepository.hasAllocatedInvoiceNumber(hospitalId);
    }

    /**
     * QA r65 D2501: the hospital's currency and time zone, when the request
     * names them. A blank currency keeps what the row has (XOF on a new one);
     * a blank time zone on a request that carries the field clears it, which
     * means "the organisation's default" ({@code HospitalCalendar.zoneOf}).
     */
    private void applyLocale(HospitalRequestDTO dto, Hospital hospital) {
        if (!HospitalLocaleRules.isBlank(dto.getCurrencyCode())) {
            String currency = HospitalLocaleRules.requireCurrency(dto.getCurrencyCode());
            // Platform admin rules 2026-11-20, rule 3: one currency per
            // facility, locked once it has billed. Every stored amount is a
            // bare whole number in the facility's currency, so a change after
            // the first invoice or the first price would silently relabel them.
            if (hospital.getId() != null && !currency.equals(hospital.getCurrencyCode())
                    && hasInvoiceOrPrice(hospital.getId())) {
                throw new com.example.hms.exception.FieldBusinessException(
                    HospitalLocaleRules.FIELD_CURRENCY, "hospital.currency.locked");
            }
            hospital.setCurrencyCode(currency);
        }
        if (dto.getTimeZone() != null) {
            hospital.setTimeZone(dto.getTimeZone().isBlank()
                ? null
                : HospitalLocaleRules.requireTimeZone(dto.getTimeZone()));
        }
    }

    /**
     * QA r65 D2500: the code on an edit. Unchanged (or not sent) is left
     * alone. A new one is accepted only while the hospital has issued no
     * invoice number: the code prefixes every number
     * ({@code InvoiceNumberAllocator.prefixOf}), and a hospital whose numbers
     * change prefix mid-year is what an auditor flags.
     */
    private void applyCodeChange(HospitalRequestDTO dto, Hospital hospital) {
        if (HospitalLocaleRules.isBlank(dto.getCode())
                || dto.getCode().trim().equalsIgnoreCase(hospital.getCode())) {
            return;
        }
        String code = requireFreeCode(dto.getCode(), hospital.getId());
        if (hospitalRepository.hasAllocatedInvoiceNumber(hospital.getId())) {
            throw new com.example.hms.exception.FieldBusinessException(
                HospitalLocaleRules.FIELD_CODE, "hospital.code.locked");
        }
        hospital.setCode(code);
    }


    /**
     * QA D833: the number to store (E.164 when it can be), or a refusal on the
     * phone field. A blank stays as sent: {@code @NotBlank} answers for it.
     */
    static String requireFacilityPhone(String raw, String country) {
        if (raw == null || raw.isBlank()) {
            return raw;
        }
        String normalized = com.example.hms.utility.PhoneNumbers.normalizeFacilityPhone(raw, country);
        if (normalized == null) {
            throw new com.example.hms.exception.FieldBusinessException("phoneNumber", "hospital.phoneNumber.invalid");
        }
        return normalized;
    }

    /** Trims and collapses inner runs of blanks; null stays null. */
    static String normalizeName(String name) {
        return name == null ? null : name.trim().replaceAll("\\s+", " ");
    }

    private static String normalizeZip(String zip) {
        return zip == null || zip.isBlank() ? "" : zip.trim();
    }

    @Override
    @Transactional
    public HospitalResponseDTO updateHospital(UUID id, HospitalRequestDTO dto, Locale locale) {
        validateSuperAdminOrThrow(locale);
        // Review of #1246: the row is locked for the edit. The code and the
        // currency are refused once the hospital has billed or priced; the
        // first invoice number and the first price take a shared lock on this
        // same row (InvoiceNumberAllocator, PriceListService), so either they
        // are committed before the checks below read, or they wait for this
        // edit and bill under what it saved.
        Hospital hospital = hospitalRepository.findByIdForUpdate(id)
            .filter(com.example.hms.security.provider.ClinicalHospitals::isClinical)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND, id));
        validateAddressFields(dto, hospital.getAddress(), locale);
        // An unchanged number is left as stored: a value saved before the
        // rule existed does not block an edit of another field.
        if (dto.getPhoneNumber() != null
                && !dto.getPhoneNumber().trim().equals(hospital.getPhoneNumber())) {
            dto.setPhoneNumber(requireFacilityPhone(dto.getPhoneNumber(),
                dto.getCountry() != null ? dto.getCountry() : hospital.getCountry()));
        }
        // The create rule holds on update too: renaming onto another
        // hospital's name and zip code is a 409, not a silent duplicate (D223).
        if (dto.getName() != null) {
            dto.setName(normalizeName(dto.getName()));
        }
        String name = dto.getName() != null ? dto.getName() : hospital.getName();
        String zipCode = dto.getZipCode() != null ? dto.getZipCode() : hospital.getZipCode();
        boolean identityChanged = name != null
            && (!name.equalsIgnoreCase(normalizeName(hospital.getName()))
                || !Objects.equals(normalizeZip(zipCode), normalizeZip(hospital.getZipCode())));
        // Unchanged, the only match is this hospital itself.
        if (identityChanged && hospitalRepository.existsByNameIgnoreCaseAndZipCode(name, zipCode)) {
            String message = messageSource.getMessage("hospital.exists",
                    new Object[]{name}, "Hospital already exists.", locale);
            throw new ConflictException("name:" + message);
        }
        boolean wasActive = hospital.isActive();
        hospitalMapper.updateHospitalFromDto(dto, hospital);
        applyActiveSwitch(hospital, wasActive);
        applyCodeChange(dto, hospital);
        applyLocale(dto, hospital);
        if (dto.getOrganizationId() != null) {
            Organization organization = getOrganizationOrThrow(dto.getOrganizationId());
            hospital.setOrganization(organization);
        }
        Hospital updated = hospitalRepository.save(hospital);
        return hospitalMapper.toHospitalDTO(updated);
    }

    /**
     * QA D4317 class: the form's "active" switch and the lifecycle state move
     * together. Deactivating is refused while staff are still assigned (the
     * count is given); with none, the hospital becomes SUSPENDED and inactive
     * at once. Reactivating lifts that suspension only: a hospital suspended,
     * archived or purge-scheduled through its lifecycle comes back there.
     */
    private static final String FORM_DEACTIVATION_REASON = "HOSPITAL_DEACTIVATED";

    private void applyActiveSwitch(Hospital hospital, boolean wasActive) {
        boolean wanted = hospital.isActive();
        boolean lifecycleActive = hospital.getLifecycleState() == null
            || hospital.getLifecycleState() == com.example.hms.enums.HospitalLifecycleState.ACTIVE;
        if (wanted == wasActive) {
            return;
        }
        if (!wanted) {
            if (!lifecycleActive) {
                return;
            }
            long activeStaff = hospitalRepository.countActiveStaffAssignments(hospital.getId());
            if (activeStaff > 0) {
                throw new ConflictException("active:"
                    + MessageUtil.resolveOrRaw("hospital.deactivate.activeStaff", activeStaff));
            }
            hospital.setLifecycleState(com.example.hms.enums.HospitalLifecycleState.SUSPENDED);
            hospital.setSuspendedAt(java.time.Instant.now());
            hospital.setSuspensionReason(FORM_DEACTIVATION_REASON);
            return;
        }
        if (lifecycleActive) {
            return;
        }
        if (hospital.getLifecycleState() == com.example.hms.enums.HospitalLifecycleState.SUSPENDED
                && FORM_DEACTIVATION_REASON.equals(hospital.getSuspensionReason())) {
            hospital.setLifecycleState(com.example.hms.enums.HospitalLifecycleState.ACTIVE);
            hospital.setSuspendedAt(null);
            hospital.setSuspendedBy(null);
            hospital.setSuspensionReason(null);
            return;
        }
        throw new ConflictException("active:" + MessageUtil.resolveOrRaw("hospital.reactivate.useLifecycle"));
    }

    @Override
    @Transactional
    public void deleteHospital(UUID id, Locale locale) {
        validateSuperAdminOrThrow(locale);

        // Locked before the "never verified" check: a VERIFY of this provider
        // holds the same facility-row lock, so the two run one after the other
        // and the check reads what the verify committed.
        Hospital hospital = hospitalRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND, id));
        // A provider onboarded by mistake may be deleted while it has never
        // been verified: it has never been ACTIVE, so no user has signed in
        // there and nothing was routed to it. Its verification history goes
        // with it (V180: ON DELETE CASCADE). Once verified (even if revoked
        // since) it may have staff, orders and audit trail: it is retired
        // through the lifecycle (suspend, archive, purge), not deleted (409).
        if (hospital.isProvider() && providerVerificationRepository.existsByHospital_IdAndStatusIn(id,
                java.util.EnumSet.of(ProviderVerificationStatus.VERIFIED, ProviderVerificationStatus.REVOKED))) {
            throw new ConflictException(MessageUtil.resolveOrRaw("provider.delete.verified"));
        }

        hospitalRepository.deleteById(id);
    }

    @Override
    @Transactional(readOnly = true)
    public List<HospitalResponseDTO> searchHospitals(String name, String city, String state, Boolean active, int page, int size, Locale locale) {
        Pageable pageable = PageRequest.of(page, size);
        // Slice, not Page: the callers only read the content, and a Page runs a
        // second COUNT over the same predicate whenever the page is full — which
        // the scope picker's empty-query opener always is. Blank filters mean
        // "no filter" here, so no caller has to know to pass null.
        Slice<Hospital> hospitals = hospitalRepository.searchHospitals(
            normalizeQuery(name), normalizeQuery(city), normalizeQuery(state), active, pageable);
    return hospitals.getContent().stream()
        .map(hospitalMapper::toHospitalDTO)
        .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<HospitalWithDepartmentsDTO> getHospitalsWithDepartments(String hospitalQuery,
                                                                        String departmentQuery,
                                                                        Boolean activeOnly,
                                                                        Locale locale) {
        String normalizedHospitalQuery = normalizeQuery(hospitalQuery);
        String normalizedDepartmentQuery = normalizeQuery(departmentQuery);

        List<Hospital> hospitals = hospitalRepository.findAllWithDepartments(normalizedHospitalQuery, activeOnly);
        hospitals = applyHospitalScope(hospitals);
        if (hospitals.isEmpty()) {
            return List.of();
        }

        List<HospitalWithDepartmentsDTO> results = new ArrayList<>();
        for (Hospital hospital : hospitals) {
            HospitalWithDepartmentsDTO mapped = mapHospitalWithDepartments(hospital, normalizedDepartmentQuery);
            if (mapped != null) {
                results.add(mapped);
            }
        }

        results.sort(Comparator.comparing(HospitalWithDepartmentsDTO::getHospitalName,
                Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)));
        return results;
    }

    @Override
    @Transactional(readOnly = true)
    public List<HospitalResponseDTO> getHospitalsByOrganization(UUID organizationId, Locale locale) {
        List<Hospital> hospitals = hospitalRepository.findByOrganizationIdOrderByNameAsc(organizationId);
        if (hospitals.isEmpty()) {
            if (!organizationRepository.existsById(organizationId)) {
                throw new ResourceNotFoundException("organization.notFound", organizationId);
            }
            return List.of();
        }

        List<Hospital> scopedHospitals = applyHospitalScope(hospitals);

        return scopedHospitals.stream()
                .map(hospitalMapper::toHospitalDTO)
                .toList();
    }

    @Override
    @Transactional
    public HospitalResponseDTO assignHospitalToOrganization(UUID hospitalId, UUID organizationId, Locale locale) {
        validateSuperAdminOrThrow(locale);
        Hospital hospital = getClinicalHospitalOrThrow(hospitalId);
        Organization organization = getOrganizationOrThrow(organizationId);
        hospital.setOrganization(organization);
        Hospital saved = hospitalRepository.save(hospital);
        return hospitalMapper.toHospitalDTO(saved);
    }

    @Override
    @Transactional
    public HospitalResponseDTO unassignHospitalFromOrganization(UUID hospitalId, Locale locale) {
        validateSuperAdminOrThrow(locale);
        Hospital hospital = getClinicalHospitalOrThrow(hospitalId);
        hospital.setOrganization(null);
        Hospital saved = hospitalRepository.save(hospital);
        return hospitalMapper.toHospitalDTO(saved);
    }

    /**
     * A hospital for one of the generic super-admin writes (edit, organisation
     * link and unlink). A provider facility answers exactly as an unknown id:
     * it is edited only through /super-admin/providers, whose rules (VERIFY is
     * the only way to ACTIVE; never attached to a hospital organisation,
     * provider plan AC-4 and AC-11) the generic writes would skip.
     */
    private Hospital getClinicalHospitalOrThrow(UUID id) {
        return hospitalRepository.findClinicalById(id)
                .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND, id));
    }

    private Hospital getHospitalOrThrow(UUID id) {
        return hospitalRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND, id));
    }

    private List<Hospital> applyHospitalScope(List<Hospital> hospitals) {
        if (hospitals == null || hospitals.isEmpty()) {
            return List.of();
        }
        HospitalContext context = HospitalContextHolder.getContextOrEmpty();
        if (context.isSuperAdmin() || isAnonymousContext(context)) {
            return hospitals;
        }
        Set<UUID> scope = HospitalScopeUtils.heldHospitals(context);
        if (scope.isEmpty()) {
            return List.of();
        }
        return hospitals.stream()
                .filter(h -> h != null && h.getId() != null && scope.contains(h.getId()))
                .toList();
    }

    private boolean hasHospitalAccess(UUID hospitalId) {
        if (hospitalId == null) {
            return false;
        }
        HospitalContext context = HospitalContextHolder.getContextOrEmpty();
        if (context.isSuperAdmin() || isAnonymousContext(context)) {
            return true;
        }
        return HospitalScopeUtils.heldHospitals(context).contains(hospitalId);
    }

    private boolean isAnonymousContext(HospitalContext context) {
        return context.getPrincipalUserId() == null && context.getPrincipalUsername() == null;
    }

    private void requireHospitalScope(UUID hospitalId, Locale locale) {
        if (!hasHospitalAccess(hospitalId)) {
            throw new AccessDeniedException(messageSource.getMessage("access.denied", null, "Access denied", locale));
        }
    }

    private Organization getOrganizationOrThrow(UUID id) {
        return organizationRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("organization.notFound", id));
    }

    private void validateSuperAdminOrThrow(Locale locale) {
        if (!roleValidator.isSuperAdminFromAuth()) {
            throw new AccessDeniedException(
                    messageSource.getMessage("access.denied", null, "Access denied", locale));
        }
    }

    /**
     * Validates country-specific address rules.
     * QA D734/D747: the street address is required for every hospital, on
     * create and on update (where an omitted field keeps the stored street,
     * but an empty one is refused). It used to be optional whenever a P.O.
     * box was given, so the form's "Adresse / Rue *" was never enforced.
     */
    private void validateAddressFields(HospitalRequestDTO dto, String storedAddress, Locale locale) {
        String street = dto.getAddress() != null ? dto.getAddress() : storedAddress;
        if (street == null || street.isBlank()) {
            throw new IllegalArgumentException(
                    messageSource.getMessage("hospital.address.required", null,
                            "The street address is required.", locale));
        }
        String country = dto.getCountry() != null ? dto.getCountry().toUpperCase() : "";

        if (country.equals("US") || country.equals("USA")) {
            if (dto.getState() == null || dto.getState().isBlank()) {
                throw new com.example.hms.exception.FieldBusinessException("state", "hospital.state.required");
            }
            if (dto.getZipCode() == null || dto.getZipCode().isBlank()) {
                throw new com.example.hms.exception.FieldBusinessException("zipCode", "hospital.zipCode.required");
            }
        }
    }

    private HospitalWithDepartmentsDTO mapHospitalWithDepartments(Hospital hospital, String departmentQuery) {
        if (hospital == null) {
            return null;
        }

        List<DepartmentSummaryDTO> departmentSummaries = new ArrayList<>();
        if (hospital.getDepartments() != null) {
            for (Department department : hospital.getDepartments()) {
                if (department != null && matchesDepartmentQuery(department, departmentQuery)) {
                    DepartmentSummaryDTO summary = toDepartmentSummary(department, hospital);
                    if (summary != null) {
                        departmentSummaries.add(summary);
                    }
                }
            }
        }

        departmentSummaries.sort(Comparator.comparing(DepartmentSummaryDTO::getName,
                Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)));

        if (departmentQuery != null && !departmentQuery.isEmpty() && departmentSummaries.isEmpty()) {
            return null;
        }

        return HospitalWithDepartmentsDTO.builder()
                .hospitalId(hospital.getId())
                .hospitalName(hospital.getName())
                .hospitalCode(hospital.getCode())
                .city(hospital.getCity())
                .state(hospital.getState())
                .country(hospital.getCountry())
                .active(hospital.isActive())
                .phoneNumber(hospital.getPhoneNumber())
                .email(hospital.getEmail())
                .website(hospital.getWebsite())
                .departments(departmentSummaries)
                .build();
    }

    private boolean matchesDepartmentQuery(Department department, String departmentQuery) {
        if (departmentQuery == null || departmentQuery.isEmpty()) {
            return true;
        }

        String queryLower = departmentQuery.toLowerCase(Locale.ROOT);
        return matchesDepartmentBasics(department, queryLower)
            || matchesHeadOfDepartment(department != null ? department.getHeadOfDepartment() : null, queryLower)
            || matchesHospitalForDepartment(department != null ? department.getHospital() : null, queryLower);
    }

    private boolean matchesDepartmentBasics(Department department, String queryLower) {
        if (department == null) {
            return false;
        }
        return matches(department.getName(), queryLower)
            || matches(department.getCode(), queryLower)
            || matches(department.getEmail(), queryLower)
            || matches(department.getPhoneNumber(), queryLower);
    }

    private boolean matchesHeadOfDepartment(Staff head, String queryLower) {
        if (head == null) {
            return false;
        }

        if (matches(head.getName(), queryLower)) {
            return true;
        }

        User user = head.getUser();
        if (user != null) {
            if (matches(user.getEmail(), queryLower)) {
                return true;
            }
            if (matches(buildFullName(user.getFirstName(), user.getLastName()), queryLower)) {
                return true;
            }
        }

        return false;
    }

    private boolean matchesHospitalForDepartment(Hospital hospital, String queryLower) {
        if (hospital == null) {
            return false;
        }
        return matches(hospital.getName(), queryLower) || matches(hospital.getCode(), queryLower);
    }

    private DepartmentSummaryDTO toDepartmentSummary(Department department, Hospital hospital) {
        Staff head = department.getHeadOfDepartment();
        String headName = null;
        String headEmail = null;

        if (head != null) {
            if (head.getUser() != null) {
                headEmail = head.getUser().getEmail();
                headName = buildFullName(head.getUser().getFirstName(), head.getUser().getLastName());
            }
            if ((headName == null || headName.isBlank()) && head.getName() != null) {
                headName = head.getName();
            }
        }

        int staffCount = 0;
        if (department.getStaffMembers() != null) {
            staffCount = department.getStaffMembers().size();
        }

        return DepartmentSummaryDTO.builder()
                .id(department.getId())
                .hospitalId(hospital != null ? hospital.getId() : null)
                .hospitalName(hospital != null ? hospital.getName() : null)
                .name(department.getName())
                .code(department.getCode())
                .email(department.getEmail())
                .phoneNumber(department.getPhoneNumber())
                .active(department.isActive())
                .staffCount(staffCount)
                .bedCount(department.getBedCapacity())
                .headOfDepartmentName(headName)
                .headOfDepartmentEmail(headEmail)
                .description(department.getDescription())
                .build();
    }

    private String buildFullName(String firstName, String lastName) {
        StringBuilder sb = new StringBuilder();
        if (firstName != null && !firstName.isBlank()) {
            sb.append(firstName.trim());
        }
        if (lastName != null && !lastName.isBlank()) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(lastName.trim());
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    private String normalizeQuery(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private boolean matches(String candidate, String queryLower) {
        return candidate != null && candidate.toLowerCase(Locale.ROOT).contains(queryLower);
    }
}
