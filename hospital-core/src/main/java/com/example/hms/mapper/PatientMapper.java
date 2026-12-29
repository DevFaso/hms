package com.example.hms.mapper;

import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.User;
import com.example.hms.payload.dto.BloodGroupStatusDTO;
import com.example.hms.payload.dto.PatientRequestDTO;
import com.example.hms.payload.dto.PatientResponseDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

import jakarta.persistence.EntityNotFoundException;
import org.hibernate.Hibernate;
import org.springframework.orm.jpa.JpaObjectRetrievalFailureException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
public class PatientMapper {

    private final MessageSource messageSource;

    /**
     * QA D3901: the laboratory's confirmed group beside the typed one. Optional for the hand-built mappers of the
     * unit tests (they get the declared group alone); in the application the bean always exists.
     */
    private com.example.hms.service.transfusion.PatientBloodGroupStatusService bloodGroupStatus;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setBloodGroupStatus(com.example.hms.service.transfusion.PatientBloodGroupStatusService bloodGroupStatus) {
        this.bloodGroupStatus = bloodGroupStatus;
    }

    /* -------------------------------------------------------
     * Public mapping API
     * ------------------------------------------------------- */

    public PatientResponseDTO toPatientDTO(Patient patient, UUID hospitalScopeId) {
        return toPatientDTO(patient, hospitalScopeId, true, true);
    }

    public PatientResponseDTO toPatientDTO(Patient patient) {
        return toPatientDTO(patient, null, true, true);
    }

    /** Scoped, bounded laboratory reads for a collection; never reuses another hospital's status. */
    public List<PatientResponseDTO> toPatientDTOs(List<Patient> patients, UUID hospitalId) {
        Map<UUID, BloodGroupStatusDTO> groups = preloadBloodGroups(patients, hospitalId);
        return patients.stream()
            .map(patient -> toPatientDTO(patient, hospitalId, true, true, batchGroup(patient, groups)))
            .toList();
    }

    /** Unpaged hospital lists can exceed PostgreSQL's parameter limit; pages normally need just one read. */
    private Map<UUID, BloodGroupStatusDTO> preloadBloodGroups(List<Patient> patients, UUID hospitalId) {
        if (bloodGroupStatus == null) {
            return Map.of();
        }
        List<Patient> present = patients.stream().filter(Objects::nonNull).toList();
        Map<UUID, BloodGroupStatusDTO> groups = new java.util.HashMap<>();
        final int batchSize = 1_000;
        for (int start = 0; start < present.size(); start += batchSize) {
            groups.putAll(bloodGroupStatus.ofAll(present.subList(start, Math.min(start + batchSize, present.size())), hospitalId));
        }
        return groups;
    }

    private static BloodGroupStatusDTO batchGroup(Patient patient, Map<UUID, BloodGroupStatusDTO> groups) {
        if (patient == null) {
            return null;
        }
        BloodGroupStatusDTO group = patient.getId() == null ? null : groups.get(patient.getId());
        return group != null ? group
            : com.example.hms.service.transfusion.PatientBloodGroupStatusService.declaredOnly(patient.getBloodType());
    }

    /** Status flags have the same meaning on a minimal identity result and a full patient response. */
    public static PatientResponseDTO.PatientResponseDTOBuilder withIdentityStatus(
            PatientResponseDTO.PatientResponseDTOBuilder builder, Patient patient) {
        return builder.active(patient.isActive())
            .deceased(patient.isDeceased())
            .deceasedAt(patient.getDeceasedAt())
            .deathDisputed(com.example.hms.service.support.DeceasedPatientGuard.deathDisputedHere(patient))
            .careBlockedByDeath(com.example.hms.service.support.DeceasedPatientGuard.careBlocked(patient))
            .chartRestricted(patient.isChartRestricted());
    }

    /**
     * Core mapper with flags allowing the caller to include
     * primary hospital and department lookup costs.
     */
    @SuppressWarnings("java:S3776")
    public PatientResponseDTO toPatientDTO(Patient patient,
                                           UUID scopedHospitalId,
                                           boolean includeHospital,
                                           boolean includeDepartment) {
        if (patient == null) {
            return null;
        }
        BloodGroupStatusDTO group = bloodGroupStatus != null ? bloodGroupStatus.of(patient, scopedHospitalId)
            : com.example.hms.service.transfusion.PatientBloodGroupStatusService.declaredOnly(patient.getBloodType());
        return toPatientDTO(patient, scopedHospitalId, includeHospital, includeDepartment, group);
    }

    @SuppressWarnings("java:S3776")
    private PatientResponseDTO toPatientDTO(Patient patient, UUID scopedHospitalId,
                                            boolean includeHospital, boolean includeDepartment,
                                            BloodGroupStatusDTO group) {
        if (patient == null) return null;

        // ---------- SAFE DEFAULTS (never-null targets) ----------
    final UUID nilUuid = uuidNil();
    UUID outHospitalId = nilUuid;
        String outHospitalName = "";
    UUID outOrganizationId = optionalUUID(patient.getOrganizationId(), nilUuid);
    UUID outDepartmentId = optionalUUID(patient.getDepartmentId(), nilUuid);

    UUID outPatientId = optionalUUID(patient.getId(), nilUuid);
        String outPatientName = buildFullName(patient.getFirstName(), patient.getMiddleName(), patient.getLastName());
        String outPatientEmail = defaultString(patient.getEmail());
        String outPatientPhone = defaultString(firstNonBlank(patient.getPhoneNumberPrimary(), patient.getPhoneNumberSecondary()));

    UUID outPrimaryHospitalId = nilUuid;
        String outPrimaryHospitalName = "";
        String outPrimaryHospitalAddress = "";
        String outPrimaryHospitalCode = "";
        LocalDate outRegistrationDate = LocalDate.of(1970, 1, 1);

        // MRI scoped to provided hospital if present
        String mrn = (scopedHospitalId != null) ? patient.getMrnForHospital(scopedHospitalId) : null;

        PatientHospitalRegistration scopedRegistration = resolveScopedRegistration(patient, scopedHospitalId);
        Hospital scopedHospital = scopedRegistration != null ? safeInit(scopedRegistration.getHospital()) : null;

        if (includeHospital && scopedHospital != null) {
            if (scopedHospital.getId() != null) {
                outHospitalId = scopedHospital.getId();
                outPrimaryHospitalId = scopedHospital.getId();
            }
            if (scopedHospital.getName() != null) {
                outHospitalName = scopedHospital.getName();
                outPrimaryHospitalName = scopedHospital.getName();
            }
            // Review of #1720: scoped to a hospital, the answer names that hospital's organisation or none,
            // never the record's own in its place.
            UUID shown = organizationIdShownAt(patient, scopedHospitalId);
            outOrganizationId = shown != null ? shown : nilUuid;
            if (scopedRegistration != null && scopedRegistration.getRegistrationDate() != null) {
                outRegistrationDate = scopedRegistration.getRegistrationDate();
            }
            if (scopedHospital.getAddress() != null) {
                outPrimaryHospitalAddress = scopedHospital.getAddress();
            }
            if (scopedHospital.getCode() != null) {
                outPrimaryHospitalCode = scopedHospital.getCode();
            }
            if (mrn == null && scopedRegistration != null && scopedRegistration.getMrn() != null) {
                mrn = scopedRegistration.getMrn();
            }
        }

        // ---------- PRIMARY HOSPITAL MIRRORING ----------
        Hospital primaryH = safeInit(patient.getPrimaryHospital());
        if (includeHospital && outPrimaryHospitalId.equals(nilUuid) && primaryH != null) {
            Hospital h = primaryH;
            if (h.getId() != null) {
                outPrimaryHospitalId = h.getId();
                outHospitalId = h.getId(); // backward/legacy mirror
            }
            if (h.getName() != null) {
                outPrimaryHospitalName = h.getName();
                outHospitalName = h.getName(); // backward/legacy mirror
            }
            if (h.getAddress() != null) outPrimaryHospitalAddress = h.getAddress();
            if (h.getCode() != null) outPrimaryHospitalCode = h.getCode();

            // If you have a true registration date per hospital, set it there.
            // As a reasonable fallback, use createdAt date.
            if (patient.getCreatedAt() != null) {
                outRegistrationDate = patient.getCreatedAt().toLocalDate();

            }
        }

        if (mrn == null || mrn.isBlank()) {
            mrn = Optional.ofNullable(patient.getHospitalRegistrations())
                .orElseGet(Collections::emptySet)
                .stream()
                .filter(Objects::nonNull)
                .filter(PatientHospitalRegistration::isActive)
                .sorted(Comparator.comparing(
                    PatientHospitalRegistration::getRegistrationDate,
                    Comparator.nullsLast(Comparator.naturalOrder())
                ))
                .map(PatientHospitalRegistration::getMrn)
                .filter(value -> value != null && !value.isBlank())
                .findFirst()
                .orElse(null);
        }

        String resolvedMrn = nullIfBlank(mrn);

        // ---------- DEPARTMENT (latest encounter) ----------
        String departmentName = null;
        if (includeDepartment) {
            Collection<Encounter> encounters = Optional.ofNullable(patient.getEncounters()).orElseGet(Collections::emptySet);
            departmentName = encounters.stream()
                .sorted(Comparator.comparing(Encounter::getEncounterDate,
                    Comparator.nullsLast(Comparator.reverseOrder())))
                .map(Encounter::getDepartment)
                .filter(Objects::nonNull)
                .map(PatientMapper::safeInit)
                .filter(Objects::nonNull)
                .map(Department::getName)
                .findFirst()
                .orElse(null);
        }

        // ---------- BUILD DTO (do not pass null to never-null outputs) ----------

        return withIdentityStatus(PatientResponseDTO.builder(), patient)
            .id(patient.getId())
            .nationalUniqueIdMasked(com.example.hms.security.PatientNationalUniqueId.masked(patient.getNationalUniqueId()))
            .nationalHealthCodeMasked(com.example.hms.security.NationalHealthCode.masked(patient.getNationalHealthCode()))
            .firstName(patient.getFirstName())
            .lastName(patient.getLastName())
            .middleName(patient.getMiddleName())
            .dateOfBirth(patient.getDateOfBirth())
            .gender(patient.getGender())
            // QA D1074: a legacy pipe-joined composite shows its street lines.
            .address(resolveMessage(com.example.hms.utility.PatientAddressText.display(
                patient.getAddress(), patient.getAddressLine1(), patient.getAddressLine2())))
            .addressLine1(patient.getAddressLine1())
            .addressLine2(patient.getAddressLine2())
            .city(patient.getCity())
            .state(patient.getState())
            .zipCode(patient.getZipCode())
            .postalCode(patient.getZipCode())
            .country(patient.getCountry())
            .ethnicity(patient.getEthnicity())
            .phoneNumberPrimary(patient.getPhoneNumberPrimary())
            .phoneNumberSecondary(patient.getPhoneNumberSecondary())
            .email(patient.getEmail())
            .emergencyContactName(patient.getEmergencyContactName())
            .emergencyContactPhone(patient.getEmergencyContactPhone())
            .emergencyContactRelationship(patient.getEmergencyContactRelationship())
            .bloodType(patient.getBloodType())
            // QA D3901: the confirmed group of the hospital this read is scoped to, beside the declared one.
            .bloodGroup(group)
            .allergies(resolveMessage(patient.getAllergies()))
            .medicalHistorySummary(resolveMessage(patient.getMedicalHistorySummary()))
            .preferredPharmacy(patient.getPreferredPharmacy())
            .careTeamNotes(patient.getCareTeamNotes())
            .chronicConditions(parseChronicConditions(patient.getChronicConditions()))
            .chartRestrictionReason(patient.getChartRestrictionReason())
            .chartRestrictedAt(patient.getChartRestrictedAt())
            .mrn(resolvedMrn)
            // QA D1036 / D926: the live name first. The registration's copy is
            // taken once, when the patient is registered, so a middle name
            // added later never showed, and a blank middle name left two spaces.
            .displayName(nullIfBlank(firstNonBlank(
                outPatientName,
                scopedRegistration != null ? scopedRegistration.getPatientFullName() : null
            )))
            .username(safeInit(patient.getUser()) != null ? patient.getUser().getUsername() : null)
            .room(scopedRegistration != null ? nullIfBlank(firstNonBlank(
                scopedRegistration.getCurrentRoom(),
                scopedRegistration.getCurrentBed()
            )) : null)
            .bed(scopedRegistration != null ? nullIfBlank(scopedRegistration.getCurrentBed()) : null)

            .organizationId(outOrganizationId)

            .hospitalId(outHospitalId)
            .hospitalName(outHospitalName)
            .departmentId(outDepartmentId)

            .patientId(outPatientId)
            .patientName(outPatientName)
            .patientEmail(outPatientEmail)
            .patientPhoneNumber(outPatientPhone)

            .primaryHospitalId(outPrimaryHospitalId)
            .primaryHospitalName(outPrimaryHospitalName)
            .primaryHospitalAddress(outPrimaryHospitalAddress)
            .primaryHospitalCode(outPrimaryHospitalCode)
            .registrationDate(outRegistrationDate)

            .departmentName(departmentName)
            .createdAt(patient.getCreatedAt())
            .updatedAt(patient.getUpdatedAt())
            .photoUpdatedAt(patient.getPhotoUpdatedAt())
            .build();
    }

    /* -------------------------------------------------------
     * Entity <-> Request mapping
     * ------------------------------------------------------- */

    public Patient toPatient(PatientRequestDTO dto, User user) {
        if (dto == null) return null;
        Patient patient = new Patient();
        mapCommonFields(dto, patient);
        // The home hospital and organisation are set when a record is created, never by an update: who owns a
        // record decides what other organisations read of it (PatientOrganisationBoundary).
        if (dto.getOrganizationId() != null) {
            patient.setOrganizationId(dto.getOrganizationId());
        }
        if (dto.getHospitalId() != null) {
            patient.setHospitalId(dto.getHospitalId());
        }
        com.example.hms.service.PatientPrimaryPhoneService.onNewRecord(patient, dto.getPhoneNumberPrimary());
        patient.setUser(user);
        return patient;
    }

    public void updatePatientFromDto(PatientRequestDTO dto, Patient patient, User user) {
        if (dto == null || patient == null) return;
        mapCommonFields(dto, patient);
        if (user != null) patient.setUser(user);
    }

    private void mapCommonFields(PatientRequestDTO dto, Patient patient) {
        patient.setFirstName(dto.getFirstName());
        patient.setLastName(dto.getLastName());
        patient.setMiddleName(dto.getMiddleName());
        patient.setDateOfBirth(dto.getDateOfBirth());
        patient.setGender(com.example.hms.enums.PatientGender.normalize(dto.getGender()));
        patient.setAddress(dto.getAddress());
    patient.setAddressLine1(dto.getAddressLine1());
    patient.setAddressLine2(dto.getAddressLine2());
        patient.setCity(dto.getCity());
        patient.setState(dto.getState());
        patient.setZipCode(dto.getZipCode());
        patient.setCountry(dto.getCountry());
        patient.setEthnicity(dto.getEthnicity());
        // Not the primary phone: a new record takes it in toPatient, an existing one through
        // PatientPrimaryPhoneService, which moves the linked sign-in account with it (D-SMS-1).
        patient.setPhoneNumberSecondary(dto.getPhoneNumberSecondary());
        patient.setEmail(dto.getEmail());
        patient.setEmergencyContactName(dto.getEmergencyContactName());
        patient.setEmergencyContactPhone(dto.getEmergencyContactPhone());
        patient.setEmergencyContactRelationship(dto.getEmergencyContactRelationship());
        patient.setBloodType(dto.getBloodType());
        // E9 #56 — patients.allergies is a derived summary of the structured
        // patient_allergies rows (PatientAllergySummarySync). The request's free
        // text is imported as rows at create time by LegacyAllergyTextImporter and
        // is never written to the column directly.
        patient.setMedicalHistorySummary(dto.getMedicalHistorySummary());
    patient.setPreferredPharmacy(dto.getPreferredPharmacy());
    patient.setCareTeamNotes(dto.getCareTeamNotes());
    patient.setChronicConditions(joinChronicConditions(dto.getChronicConditions()));
        patient.setActive(dto.isActive());
        if (dto.getDepartmentId() != null) {
            patient.setDepartmentId(dto.getDepartmentId());
        }
    }

    /* -------------------------------------------------------
     * Helpers
     * ------------------------------------------------------- */

    /**
     * Safely initialise a Hibernate lazy proxy, returning {@code null} when the
     * referenced row has been deleted (dangling FK).
     */
    private static <T> T safeInit(T proxyOrEntity) {
        if (proxyOrEntity == null) return null;
        try {
            Hibernate.initialize(proxyOrEntity);
            return proxyOrEntity;
        } catch (EntityNotFoundException | JpaObjectRetrievalFailureException e) {
            return null;
        }
    }

    /**
     * QA R109-04: the organisation an answer scoped to a hospital names: the organisation of that hospital, where the
     * patient holds an active registration. {@code null} when the patient holds no active registration there, or when
     * that hospital has no organisation (review of #1720: the answer then names none, never the record's own home in
     * its place). One definition, for the answer and for the write that receives it back
     * ({@code ForeignPatientWrite.refuseProtectedChanges}).
     */
    public static UUID organizationIdShownAt(Patient patient, UUID scopedHospitalId) {
        PatientHospitalRegistration registration = resolveScopedRegistration(patient, scopedHospitalId);
        Hospital hospital = registration != null ? safeInit(registration.getHospital()) : null;
        if (hospital == null || hospital.getId() == null) {
            return null;
        }
        var org = safeInit(hospital.getOrganization());
        return org != null ? org.getId() : null;
    }

    private static PatientHospitalRegistration resolveScopedRegistration(Patient patient, UUID scopedHospitalId) {
        if (patient == null || scopedHospitalId == null) {
            return null;
        }

        return Optional.ofNullable(patient.getHospitalRegistrations())
            .orElseGet(Collections::emptySet)
            .stream()
            .filter(reg -> reg != null && reg.isActive())
            .filter(reg -> reg.getHospital() != null && reg.getHospital().getId() != null)
            .filter(reg -> scopedHospitalId.equals(reg.getHospital().getId()))
            .findFirst()
            .orElse(null);
    }

    private String resolveMessage(String code) {
        if (code == null) return null;
        try {
            return messageSource.getMessage(code, null, LocaleContextHolder.getLocale());
        } catch (RuntimeException ignored) {
            return code; // Return raw string if not a resolvable message key
        }
    }

    private static UUID uuidNil() {
        return UUID.fromString("00000000-0000-0000-0000-000000000000");
    }

    private static UUID optionalUUID(UUID value, UUID fallback) {
        return value != null ? value : fallback;
    }

    private static String defaultString(String s) {
        return s == null ? "" : s;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        if (b != null && !b.isBlank()) return b;
        return "";
    }

    private static String nullIfBlank(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String buildFullName(String first, String middle, String last) {
        String f = first == null ? "" : first.trim();
        String m = middle == null ? "" : middle.trim();
        String l = last == null ? "" : last.trim();
        String full = (f + " " + (m.isEmpty() ? "" : m + " ") + l).replaceAll("\\s+", " ").trim();
        return full.isEmpty() ? "" : full;
    }

    private static List<String> parseChronicConditions(String stored) {
        if (stored == null || stored.isBlank()) {
            return new ArrayList<>();
        }
        return Arrays.stream(stored.split(","))
            .map(String::trim)
            .filter(token -> !token.isEmpty())
            .toList();
    }

    private static String joinChronicConditions(List<String> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        return values.stream()
            .filter(Objects::nonNull)
            .map(String::trim)
            .filter(token -> !token.isEmpty())
            .collect(Collectors.joining(","));
    }
}
