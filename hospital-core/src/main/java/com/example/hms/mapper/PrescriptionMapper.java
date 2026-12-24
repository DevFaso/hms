package com.example.hms.mapper;

import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.service.pharmacy.CatalogControlledIndex;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.payload.dto.PrescriptionRequestDTO;
import com.example.hms.payload.dto.PrescriptionResponseDTO;
import jakarta.persistence.EntityNotFoundException;
import org.hibernate.Hibernate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.repository.MedicationCatalogItemRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.orm.jpa.JpaObjectRetrievalFailureException;
import org.springframework.stereotype.Component;

@Component
public class PrescriptionMapper {

    private static final Logger log = LoggerFactory.getLogger(PrescriptionMapper.class);

    /** Entity label carried into the {@code safeInit} lazy-load diagnostics. */
    private static final String ENTITY = "Prescription";

    /**
     * D654: the catalog's controlled flag is shown on the prescription even
     * when the prescriber did not tick it. Display only: the prescriber
     * two-factor signing block stays on the prescriber's own tick until a
     * two-factor step exists (tasklist standing debt). Optional so a plain
     * {@code new PrescriptionMapper()} in unit tests still works.
     */
    private MedicationCatalogItemRepository catalogRepository;

    @Autowired(required = false)
    public void setCatalogRepository(MedicationCatalogItemRepository catalogRepository) {
        this.catalogRepository = catalogRepository;
    }

    /**
     * QA D934: whether an unsigned order's prescriber holds a signature of her
     * own (doctor, physician, surgeon) at the order's hospital. Optional for
     * the same reason as the catalog repository.
     */
    private com.example.hms.utility.RoleValidator roleValidator;

    @Autowired(required = false)
    public void setRoleValidator(com.example.hms.utility.RoleValidator roleValidator) {
        this.roleValidator = roleValidator;
    }

    /**
     * Statuses the pharmacy writes (gap G7). While the row is in one of these
     * the status IS the latest pharmacy event; DRAFT, SIGNED, CANCELLED and
     * the like are the prescriber's, and report no pharmacy event.
     */
    static final java.util.Set<PrescriptionStatus> PHARMACY_OWNED_STATUSES = java.util.EnumSet.of(
        PrescriptionStatus.TRANSMITTED,
        PrescriptionStatus.TRANSMISSION_FAILED,
        PrescriptionStatus.PENDING_CLARIFICATION,
        PrescriptionStatus.DISPENSED,
        PrescriptionStatus.PARTIALLY_FILLED,
        PrescriptionStatus.PENDING_STOCK,
        PrescriptionStatus.SENT_TO_PARTNER,
        PrescriptionStatus.PARTNER_ACCEPTED,
        PrescriptionStatus.PARTNER_REJECTED,
        PrescriptionStatus.PARTNER_DISPENSED,
        PrescriptionStatus.PRINTED_FOR_PATIENT);

    /* ============================
       Response mapping
       ============================ */
    public PrescriptionResponseDTO toResponseDTO(Prescription p) {
        if (p == null) return null;
        Hospital hospital = safeInit(p.getHospital(), ENTITY, p.getId(), "hospital");
        Encounter enc = safeInit(p.getEncounter(), ENTITY, p.getId(), "encounter");
        // D654/D678: tick OR the catalog item at the order's hospital (the rule
        // PrescriptionControlledResolver applies for verification, chart and history).
        return toResponseDTO(p, ticked(p)
            || catalogControlled(resolveHospitalId(hospital, enc),
                p.getMedicationCatalogItemId(), p.getMedicationCode()), new java.util.HashMap<>(),
            formsOf(java.util.List.of(p)), strengthConflictsOf(java.util.List.of(p)));
    }

    /**
     * Owner decision 2026-12-24: the orders whose name states another strength than their catalogue item, by
     * order id. Only the orders whose name reads as a strength are looked up; none in the usual case, where the
     * name is the item's own.
     *
     * <p>Review: the item is the one the pharmacy's gate refuses on ({@code DispenseVerificationService}): the
     * linked item, else the one the order's formulary code names, each at the order's own hospital. A legacy
     * order identified by its code alone showed no warning here and was then refused at the hand-over. Two
     * statements per hospital of the page at most (ids, codes), and never an item of another hospital.
     */
    private java.util.Map<java.util.UUID, com.example.hms.service.pharmacy.ProductStrength.Disagreement> strengthConflictsOf(
            java.util.List<Prescription> rows) {
        java.util.Map<java.util.UUID, com.example.hms.service.pharmacy.ProductStrength.Disagreement> conflicts =
            new java.util.HashMap<>();
        if (catalogRepository == null) {
            return conflicts;
        }
        java.util.Map<java.util.UUID, java.util.Set<java.util.UUID>> idsAt = new java.util.HashMap<>();
        java.util.Map<java.util.UUID, java.util.Set<String>> codesAt = new java.util.HashMap<>();
        java.util.Map<java.util.UUID, java.util.UUID> hospitalOf = new java.util.HashMap<>();
        for (Prescription p : rows) {
            if (!com.example.hms.service.pharmacy.ProductStrength.statesStrength(p.getMedicationName())) {
                continue;
            }
            java.util.UUID hospitalId = hospitalIdOf(p);
            if (hospitalId == null) {
                continue;
            }
            hospitalOf.put(p.getId(), hospitalId);
            if (p.getMedicationCatalogItemId() != null) {
                idsAt.computeIfAbsent(hospitalId, h -> new java.util.HashSet<>()).add(p.getMedicationCatalogItemId());
            } else if (p.getMedicationCode() != null && !p.getMedicationCode().isBlank()) {
                codesAt.computeIfAbsent(hospitalId, h -> new java.util.HashSet<>()).add(p.getMedicationCode().trim());
            }
        }
        java.util.Map<String, com.example.hms.model.medication.MedicationCatalogItem> items = new java.util.HashMap<>();
        for (java.util.Map.Entry<java.util.UUID, java.util.Set<java.util.UUID>> at : idsAt.entrySet()) {
            java.util.List<com.example.hms.model.medication.MedicationCatalogItem> read =
                catalogRepository.findByHospital_IdAndIdIn(at.getKey(), at.getValue());
            if (read != null) {
                for (com.example.hms.model.medication.MedicationCatalogItem item : read) {
                    items.put(at.getKey() + "|id|" + item.getId(), item);
                }
            }
        }
        for (java.util.Map.Entry<java.util.UUID, java.util.Set<String>> at : codesAt.entrySet()) {
            java.util.List<com.example.hms.model.medication.MedicationCatalogItem> read =
                catalogRepository.findByHospitalIdAndCodeIn(at.getKey(), at.getValue());
            if (read != null) {
                for (com.example.hms.model.medication.MedicationCatalogItem item : read) {
                    if (item.getCode() != null) {
                        items.put(at.getKey() + "|code|" + item.getCode().trim(), item);
                    }
                }
            }
        }
        for (Prescription p : rows) {
            java.util.UUID hospitalId = hospitalOf.get(p.getId());
            if (hospitalId == null) {
                continue;
            }
            com.example.hms.model.medication.MedicationCatalogItem item = p.getMedicationCatalogItemId() != null
                ? items.get(hospitalId + "|id|" + p.getMedicationCatalogItemId())
                : items.get(hospitalId + "|code|" + (p.getMedicationCode() == null ? "" : p.getMedicationCode().trim()));
            if (item != null && !com.example.hms.service.pharmacy.OrderedDrugIdentity.contradicts(p.getMedicationName(), item)) {
                com.example.hms.service.pharmacy.ProductStrength.disagreement(p.getMedicationName(), item)
                    .ifPresent(conflict -> conflicts.put(p.getId(), conflict));
            }
        }
        return conflicts;
    }

    /**
     * QA R101-02: the form of each catalogue product these orders name, by item id, in one statement (none when
     * no order names a product). What the route of each order is compared with.
     */
    private java.util.Map<java.util.UUID, String> formsOf(java.util.List<Prescription> rows) {
        java.util.Set<java.util.UUID> ids = new java.util.HashSet<>();
        for (Prescription p : rows) {
            if (p.getMedicationCatalogItemId() != null) {
                ids.add(p.getMedicationCatalogItemId());
            }
        }
        java.util.Map<java.util.UUID, String> forms = new java.util.HashMap<>();
        if (catalogRepository == null || ids.isEmpty()) {
            return forms;
        }
        java.util.List<Object[]> read = catalogRepository.findFormsByIdIn(ids);
        if (read != null) {
            for (Object[] row : read) {
                forms.put((java.util.UUID) row[0], (String) row[1]);
            }
        }
        return forms;
    }

    /**
     * QA D1314: {@link #toResponseDTO(Prescription)} for one page of orders.
     * The catalogue is read once for the page, not once per row: a page of 200
     * cost about 100 statements in catalogue reads alone. An unsigned order's
     * prescriber is looked up once per prescriber, not once per order.
     */
    public java.util.List<PrescriptionResponseDTO> toResponseDTOs(java.util.List<Prescription> rows) {
        java.util.List<CatalogControlledIndex.Order> keys = new java.util.ArrayList<>();
        for (Prescription p : rows) {
            java.util.UUID hospitalId = hospitalIdOf(p);
            if (hospitalId != null) {
                keys.add(new CatalogControlledIndex.Order(hospitalId, p.getMedicationCatalogItemId(), p.getMedicationCode()));
            }
        }
        CatalogControlledIndex index = catalogRepository == null
            ? CatalogControlledIndex.EMPTY : CatalogControlledIndex.read(catalogRepository, keys);
        java.util.Map<String, Boolean> drafters = new java.util.HashMap<>();
        java.util.Map<java.util.UUID, String> forms = formsOf(rows);
        java.util.Map<java.util.UUID, com.example.hms.service.pharmacy.ProductStrength.Disagreement> conflicts =
            strengthConflictsOf(rows);
        return rows.stream()
            .map(p -> toResponseDTO(p, ticked(p)
                || index.controlled(hospitalIdOf(p), p.getMedicationCatalogItemId(), p.getMedicationCode()), drafters,
                forms, conflicts))
            .toList();
    }

    private static boolean ticked(Prescription p) {
        return p.isControlledSubstance();
    }

    private java.util.UUID hospitalIdOf(Prescription p) {
        return resolveHospitalId(safeInit(p.getHospital(), ENTITY, p.getId(), "hospital"),
            safeInit(p.getEncounter(), ENTITY, p.getId(), "encounter"));
    }

    private PrescriptionResponseDTO toResponseDTO(Prescription p, boolean controlled,
                                                  java.util.Map<String, Boolean> drafters,
                                                  java.util.Map<java.util.UUID, String> forms,
                                                  java.util.Map<java.util.UUID, com.example.hms.service.pharmacy.ProductStrength.Disagreement> conflicts) {
        String form = p.getMedicationCatalogItemId() == null ? null : forms.get(p.getMedicationCatalogItemId());
        com.example.hms.service.pharmacy.ProductStrength.Disagreement conflict = conflicts.get(p.getId());
        // Defensive: if a parent row was hard-deleted while a Prescription
        // still references it (dangling FK), `safeInit` returns null instead
        // of letting the lazy proxy throw EntityNotFoundException — which
        // would otherwise 500 the entire list endpoint via
        // GlobalExceptionHandler.handleEntityNotFound.
        Patient   patient  = safeInit(p.getPatient(),   ENTITY, p.getId(), "patient");
        Staff     staff    = safeInit(p.getStaff(),     ENTITY, p.getId(), "staff");
        Encounter enc      = safeInit(p.getEncounter(), ENTITY, p.getId(), "encounter");
        Hospital  hospital = safeInit(p.getHospital(),  ENTITY, p.getId(), "hospital");

        return PrescriptionResponseDTO.builder()
            .id(p.getId())

            .patientId(patient != null ? patient.getId() : null)
            .patientFullName(resolvePatientFullName(patient))
            .patientEmail(patient != null ? nullSafe(patient.getEmail()) : "")
            .patientPhone(patient != null ? nullSafe(patient.getPhoneNumberPrimary()) : "")

            .staffId(staff != null ? staff.getId() : null)
            .staffFullName(resolveStaffFullName(staff))
            .writtenByCaller(com.example.hms.security.CallerIdentity.isCaller(staff))

            .encounterId(enc != null ? enc.getId() : null)
            .hospitalId(resolveHospitalId(hospital, enc))
            .hospitalName(resolveHospitalName(hospital, enc))

            .medicationName(p.getMedicationName())
            .medicationDisplayName(p.getMedicationDisplayName())
            .medicationCatalogItemId(p.getMedicationCatalogItemId())

            .dosage(p.getDosage())
            .frequency(p.getFrequency())
            .prnMinIntervalHours(p.getPrnMinIntervalHours())
            .asNeeded(p.isAsNeeded())
            .frequencyUnread(com.example.hms.service.impl.MarDoseSchedule.read(p).kind()
                == com.example.hms.service.impl.MarDoseSchedule.Kind.UNREAD)
            .duration(p.getDuration())
            .route(p.getRoute())
            .medicationForm(form)
            .routeFormMismatch(com.example.hms.cdshooks.rules.OrderedRoute.of(p.getRoute(), form).contradictsFormulation())
            .strengthInName(conflict == null ? null : conflict.named())
            .strengthOfCatalogItem(conflict == null ? null : conflict.ofItem())
            .instructions(p.getInstructions())
            .notes(p.getNotes())

            // Gap G13 — what was ordered, so a remainder can carry its unit.
            .quantity(p.getQuantity())
            .quantityUnit(p.getQuantityUnit())
            .refillsAllowed(p.getRefillsAllowed())
            .refillsRemaining(p.getRefillsRemaining())
            .refillsUsed(p.getRefillsUsed())

            .status(p.getStatus() != null ? p.getStatus().name() : null)
            .controlledSubstance(controlled)
            .requiresCosign(p.isRequiresCosign())
            .awaitingPhysicianSignature(awaitsPhysicianSignature(p, staff, resolveHospitalId(hospital, enc), drafters))
            .takeHome(p.isTakeHome())
            .smsSensitive(p.isSmsSensitive())
            .twoFactorVerifiedAt(p.getTwoFactorVerifiedAt())
            .cosignedAt(p.getCosignedAt())
            // Tier 2 item 33. requiresPharmacistVerification mirrors
            // PharmacistVerificationService.requiresVerification — kept in
            // sync deliberately rather than injecting the service into a
            // mapper; the service test pins the rule and the mapper test
            // pins this projection.
            // QA D678: the same controlled answer as the service, catalog included.
            .requiresPharmacistVerification(controlled || p.isRequiresCosign())
            .pharmacistVerifiedAt(p.getPharmacistVerifiedAt())
            .pharmacistVerifiedByUserId(
                p.getPharmacistVerifiedBy() != null ? p.getPharmacistVerifiedBy().getId() : null)
            .pharmacistVerifiedByName(displayName(p.getPharmacistVerifiedBy()))
            .pharmacistVerificationNote(p.getPharmacistVerificationNote())
            .cosignedByStaffId(p.getCosignedBy() != null ? p.getCosignedBy().getId() : null)
            .signatureValue(p.getSignatureValue())
            .signatureAlgorithm(p.getSignatureAlgorithm())
            .signedAt(p.getSignedAt())
            .signedByStaffId(p.getSignedBy() != null ? p.getSignedBy().getId() : null)
            .signedByCaller(com.example.hms.security.CallerIdentity.isCaller(p.getSignedBy()))

            .pharmacyId(p.getPharmacyId())
            .pharmacyName(p.getPharmacyName())
            .pharmacyContact(p.getPharmacyContact())
            .dispatchChannel(p.getDispatchChannel())
            .dispatchStatus(p.getDispatchStatus())
            .dispatchedAt(p.getDispatchedAt())
            .lastPharmacyEvent(lastPharmacyEvent(p))
            .lastPharmacyEventAt(lastPharmacyEventAt(p))

            .clarificationReason(p.getClarificationReason())
            .clarificationRequestedAt(p.getClarificationRequestedAt())
            .clarificationResponse(p.getClarificationResponse())
            .clarificationResolvedAt(p.getClarificationResolvedAt())
            .withdrawalReason(p.getWithdrawalReason())
            .stoppedAfterAllergyReview(p.getAllergyReviewDecision() == com.example.hms.enums.AllergyReviewDecision.STOP)
            // QA D1101: the override reason the prescriber gave, for the
            // pharmacist, the co-signer and the chart.
            .overrideReason(p.getOverrideReason())
            .allergyOverride(p.getOverrideReason() == null ? null : p.isAllergiesReviewed())
            // QA D1096: the paediatric dose review, required and recorded.
            .pediatricDoseReviewRequired(p.isPediatricDoseReviewRequired())
            .pediatricDoseReviewedAt(p.getPediatricDoseReviewedAt())
            .pediatricDoseUrgentExceptionAt(p.getPediatricDoseUrgentExceptionAt())
            .pediatricDoseReviewedByName(displayName(p.getPediatricDoseReviewedBy()))
            .pediatricDoseReviewReason(p.getPediatricDoseReviewReason())

            .createdAt(p.getCreatedAt())
            .updatedAt(p.getUpdatedAt())
            .build();
    }

    private static String lastPharmacyEvent(Prescription p) {
        PrescriptionStatus status = p.getStatus();
        return status != null && PHARMACY_OWNED_STATUSES.contains(status) ? status.name() : null;
    }

    private static java.time.LocalDateTime lastPharmacyEventAt(Prescription p) {
        PrescriptionStatus status = p.getStatus();
        if (status == null || !PHARMACY_OWNED_STATUSES.contains(status)) {
            return null;
        }
        if (status == PrescriptionStatus.PENDING_CLARIFICATION && p.getClarificationRequestedAt() != null) {
            return p.getClarificationRequestedAt();
        }
        if (status == PrescriptionStatus.TRANSMITTED && p.getDispatchedAt() != null) {
            return p.getDispatchedAt();
        }
        return p.getUpdatedAt();
    }

    /* ============================
       Entity mapping
       ============================ */
    public Prescription toEntity(PrescriptionRequestDTO dto, Patient patient, Staff staff, Encounter encounter) {
        Prescription e = new Prescription();
        e.setPatient(patient);
        e.setStaff(staff);
        e.setEncounter(encounter);
        if (encounter != null && encounter.getHospital() != null) {
            e.setHospital(encounter.getHospital());
        } else if (staff != null) {
            e.setHospital(staff.getHospital());
        }

        e.setMedicationName(dto.getMedicationName());
        e.setMedicationCode(dto.getMedicationCode());
        e.setMedicationCatalogItemId(dto.getMedicationCatalogItemId());
        e.setMedicationDisplayName(dto.getMedicationName());

        e.setDosage(dto.getDosage());
        e.setFrequency(dto.getFrequency());
        // QA round 30: the as-needed interval (PrnMinInterval.applyTo checks it).
        e.setPrnMinIntervalHours(dto.getPrnMinIntervalHours());
        // QA D1378 / D1360: as-needed is the prescriber's tick, absent = not as-needed.
        e.setAsNeeded(Boolean.TRUE.equals(dto.getAsNeeded()));
        e.setRoute(normalizeRoute(dto.getRoute()));
        e.setDuration(dto.getDuration());
        e.setNotes(dto.getNotes());
        // QA D706: the prescribed quantity the pharmacy caps dispenses at.
        e.setQuantity(dto.getQuantity());
        e.setQuantityUnit(dto.getQuantityUnit());
        // QA D2926 (r66): the refills the prescriber writes on the order; all of them remain on a new order.
        if (dto.getRefillsAllowed() != null) {
            e.setRefillsAllowed(dto.getRefillsAllowed());
            e.setRefillsRemaining(dto.getRefillsAllowed());
        }

        if (dto.getStatus() != null) {
            e.setStatus(dto.getStatus());
        }

        // Safeguard flags (P2 #15). Writable at last: the gates guarding these
        // shipped with no writer anywhere, so they could never fire.
        if (Boolean.TRUE.equals(dto.getControlledSubstance())) {
            e.setControlledSubstance(true);
        }
        if (Boolean.TRUE.equals(dto.getRequiresCosign())) {
            e.setRequiresCosign(true);
        }
        // QA D757: a take-home order is marked as such by its prescriber.
        e.setTakeHome(Boolean.TRUE.equals(dto.getTakeHome()));
        // K4-M3 rule (b): the prescriber's "sensitive" tick.
        if (Boolean.TRUE.equals(dto.getSmsSensitive())) {
            e.setSmsSensitive(true);
        }

        return e;
    }

    public void updateEntity(Prescription target, PrescriptionRequestDTO dto,
                             Patient patient, Staff staff, Encounter encounter) {
        target.setPatient(patient);
        target.setStaff(staff);
        target.setEncounter(encounter);
        if (encounter != null && encounter.getHospital() != null) {
            target.setHospital(encounter.getHospital());
        } else if (staff != null) {
            target.setHospital(staff.getHospital());
        }

        // QA D1147: an edit that names another drug must not keep the old
        // drug's code either: a code left behind keys the catalogue, the CDS
        // rules and the pharmacy on a drug the order no longer is.
        boolean drugChanged = !sameDrugName(target.getMedicationName(), dto.getMedicationName());
        target.setMedicationName(dto.getMedicationName());
        if (dto.getMedicationCode() != null) {
            target.setMedicationCode(dto.getMedicationCode());
        } else if (drugChanged) {
            target.setMedicationCode(null);
        }
        // D654: an edit names its catalog pick again, or falls back to the code.
        target.setMedicationCatalogItemId(dto.getMedicationCatalogItemId());
        // QA D1147: the display name is a copy of the drug's name, rewritten on
        // every edit. It was written only while blank, so the list, the
        // pharmacist's view and the record PDF kept naming the first drug of an
        // order edited to Morphine.
        target.setMedicationDisplayName(dto.getMedicationName());

        target.setDosage(dto.getDosage());
        target.setFrequency(dto.getFrequency());
        updateAsNeededPart(target, dto);
        if (dto.getRoute() != null) {
            target.setRoute(normalizeRoute(dto.getRoute()));
        }
        target.setDuration(dto.getDuration());
        target.setNotes(dto.getNotes());
        updateQuantityStatusAndFlags(target, dto);
    }

    /**
     * QA round 30: null keeps the stored interval. QA D1378 / D1360: null keeps
     * the stored tick; unticking drops the stored interval (an interval sent
     * with the untick is refused).
     */
    private static void updateAsNeededPart(Prescription target, PrescriptionRequestDTO dto) {
        if (dto.getPrnMinIntervalHours() != null) {
            target.setPrnMinIntervalHours(dto.getPrnMinIntervalHours());
        }
        if (dto.getAsNeeded() != null) {
            target.setAsNeeded(dto.getAsNeeded());
            if (Boolean.FALSE.equals(dto.getAsNeeded()) && dto.getPrnMinIntervalHours() == null) {
                target.setPrnMinIntervalHours(null);
            }
        }
    }

    private static void updateQuantityStatusAndFlags(Prescription target, PrescriptionRequestDTO dto) {
        // QA D706: null leaves the prescribed quantity unchanged.
        if (dto.getQuantity() != null) {
            target.setQuantity(dto.getQuantity());
        }
        if (dto.getQuantityUnit() != null) {
            target.setQuantityUnit(dto.getQuantityUnit());
        }

        if (dto.getStatus() != null) {
            target.setStatus(dto.getStatus());
        }

        // Set-only on update: the service refuses a true->false withdrawal
        // before this runs, and null means "leave unchanged".
        if (Boolean.TRUE.equals(dto.getControlledSubstance())) {
            target.setControlledSubstance(true);
        }
        if (Boolean.TRUE.equals(dto.getRequiresCosign())) {
            target.setRequiresCosign(true);
        }
        if (dto.getTakeHome() != null) {
            target.setTakeHome(dto.getTakeHome());
        }
        if (Boolean.TRUE.equals(dto.getSmsSensitive())) {
            target.setSmsSensitive(true);
        }
    }

    /* ============================
       Helpers
       ============================ */
    private String nullSafe(String s) {
        return s == null ? "" : s;
    }

    private boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    /** The same drug name, ignoring case and surrounding blanks. */
    private static boolean sameDrugName(String a, String b) {
        if (a == null || b == null) {
            return a == null && b == null;
        }
        return a.trim().equalsIgnoreCase(b.trim());
    }

    private String resolveStaffFullName(Staff staff) {
        if (staff != null && notBlank(staff.getName())) {
            return staff.getName();
        }
        // staff.user is itself a LAZY @ManyToOne — guard against a dangling FK.
        com.example.hms.model.User user = staff != null
            ? safeInit(staff.getUser(), "Staff", staff.getId(), "user")
            : null;
        String firstName = user != null ? user.getFirstName() : null;
        String lastName  = user != null ? user.getLastName()  : null;
        return buildFullName(firstName, lastName);
    }

    private String resolvePatientFullName(Patient patient) {
        if (patient == null) return "";
        String fullName = patient.getFullName();
        return fullName != null ? fullName : "";
    }

    /**
     * Resolve the prescription's hospital, preferring the prescription's own
     * {@code hospital} field (set by {@code toEntity}) and falling back to
     * the encounter for older rows written before that field was always
     * populated. Both inputs are passed in already-{@link #safeInit safeInit}'d
     * to absorb dangling-FK lazy load failures.
     */
    private Hospital resolveHospital(Hospital hospital, Encounter enc) {
        if (hospital != null) {
            return hospital;
        }
        if (enc == null) {
            return null;
        }
        return safeInit(enc.getHospital(), "Encounter", enc.getId(), "hospital");
    }

    private boolean catalogControlled(java.util.UUID hospitalId, java.util.UUID catalogItemId,
                                      String medicationCode) {
        if (catalogRepository == null || hospitalId == null) {
            return false;
        }
        // D654: the picked item decides; a UI-created item has no code.
        if (catalogItemId != null) {
            return catalogRepository.findByIdAndHospital_Id(catalogItemId, hospitalId)
                .map(MedicationCatalogItem::isControlled)
                .orElse(false);
        }
        if (medicationCode == null || medicationCode.isBlank()) {
            return false;
        }
        return catalogRepository.findByHospitalIdAndCode(hospitalId, medicationCode.trim())
            .map(MedicationCatalogItem::isControlled)
            .orElse(false);
    }

    /**
     * QA D934: an unsigned order drafted by a nurse or a midwife of the
     * order's hospital ({@code RoleValidator.draftsForPhysicianSignature}),
     * the same rule {@code PrescriptionServiceImpl} applies when a doctor
     * signs it.
     */
    private boolean awaitsPhysicianSignature(Prescription p, Staff staff, java.util.UUID hospitalId,
                                             java.util.Map<String, Boolean> drafters) {
        if (roleValidator == null || hospitalId == null || p.getSignatureValue() != null
                || (p.getStatus() != PrescriptionStatus.DRAFT && p.getStatus() != PrescriptionStatus.PENDING_SIGNATURE)) {
            return false;
        }
        java.util.UUID userId = staff != null && staff.getUser() != null ? staff.getUser().getId() : null;
        if (userId == null) {
            return false;
        }
        return drafters.computeIfAbsent(userId + "@" + hospitalId,
            key -> roleValidator.draftsForPhysicianSignature(userId, hospitalId));
    }

    private java.util.UUID resolveHospitalId(Hospital hospital, Encounter enc) {
        Hospital h = resolveHospital(hospital, enc);
        return h != null ? h.getId() : null;
    }

    private String resolveHospitalName(Hospital hospital, Encounter enc) {
        Hospital h = resolveHospital(hospital, enc);
        return h != null ? h.getName() : null;
    }

    /**
     * Safely initialise a Hibernate lazy proxy. Returns {@code null} when the
     * referenced row was hard-deleted while this row still references it
     * (dangling FK) instead of letting {@link EntityNotFoundException} /
     * {@link JpaObjectRetrievalFailureException} propagate out — which would
     * otherwise be mapped to HTTP 500 by {@code GlobalExceptionHandler.handleEntityNotFound}
     * and break the whole list response over a single bad row.
     */
    private static <T> T safeInit(T proxyOrEntity, String parentEntity, Object parentId, String association) {
        if (proxyOrEntity == null) return null;
        try {
            Hibernate.initialize(proxyOrEntity);
            return proxyOrEntity;
        } catch (EntityNotFoundException | JpaObjectRetrievalFailureException e) {
            log.warn("⚠️ {}({}) has a dangling FK on '{}' — referenced row was deleted. " +
                     "Returning null for this association; DB cleanup required.",
                     parentEntity, parentId, association);
            return null;
        }
    }

    private String buildFullName(String first, String last) {
        String f = first == null ? "" : first.trim();
        String l = last  == null ? "" : last.trim();
        String full = (f + " " + l).trim();
        return full.isEmpty() ? "" : full;
    }

    /**
     * The name to put in front of a clinician (Tier 2 item 33).
     *
     * <p>Falls back to the login name only when there is nothing else, because
     * "Verified by pharm1" tells a nurse rather less than "Verified by Awa
     * Traoré" about who checked the drug they are holding. Same shape as
     * {@code ObgynReferralMapper.buildDisplayName}.
     */
    private String displayName(User user) {
        if (user == null) {
            return null;
        }
        String full = buildFullName(user.getFirstName(), user.getLastName());
        return full.isEmpty() ? user.getUsername() : full;
    }

    /** Trim and upper-case a route code; blank means "not given". */
    private static String normalizeRoute(String route) {
        if (route == null || route.isBlank()) {
            return null;
        }
        return route.trim().toUpperCase(java.util.Locale.ROOT);
    }
}
