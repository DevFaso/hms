package com.example.hms.service.impl;

import com.example.hms.service.PatientDose;
import com.example.hms.service.recordaccess.RestrictedVisitScope;
import com.example.hms.service.recordaccess.NeverSentRule;
import com.example.hms.enums.RefillStatus;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.RefillRequest;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.medication.PatientMedicationResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.service.support.PatientChartAccess;
import com.example.hms.service.support.PrescriptionIssuance;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.RefillRequestRepository;
import com.example.hms.service.PatientMedicationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import java.util.Set;
import com.example.hms.security.context.HospitalContextHolder;

@Service
@RequiredArgsConstructor
@Slf4j
public class PatientMedicationServiceImpl implements PatientMedicationService {

    private static final int DEFAULT_LIMIT = 50;
    /** The key PatientChartAccess throws: a refused staff read reads as "no such patient". */
    private static final String MSG_PATIENT_NOT_FOUND = "patient.notFound";
    static final String REFILL_BLOCKED_CONTROLLED = "CONTROLLED";
    static final String REFILL_BLOCKED_NOT_REFILLABLE = "NOT_REFILLABLE";
    /** QA D4198 (r82): the order has not had its first fill yet: there is nothing to renew. */
    static final String REFILL_BLOCKED_NOT_FILLED_YET = "NOT_FILLED_YET";

    /** QA D4198: which orders had their first fill. Setter-injected; null in hand-built unit tests (not checked). */
    private com.example.hms.service.pharmacy.PrescriptionFirstFill firstFill;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setFirstFill(com.example.hms.service.pharmacy.PrescriptionFirstFill firstFill) {
        this.firstFill = firstFill;
    }

    private final PrescriptionRepository prescriptionRepository;
    /** QA D719 re-test: the catalog decides "controlled" too, not the tick alone. */
    private final com.example.hms.service.pharmacy.PrescriptionControlledResolver controlledResolver;
    private final PatientChartAccess patientChartAccess;
    private final HospitalRepository hospitalRepository;
    private final RefillRequestRepository refillRequestRepository;
    private final RecordAccessPolicy recordAccessPolicy;
    private final CrossHospitalReachRecorder reachRecorder;
    /** G15 AC-12: a fill waiting at the counter, on each row. */
    private final com.example.hms.service.pharmacy.ReadyForCollectionLookup readyForCollection;
    private final com.example.hms.repository.AdmissionRepository admissionRepository;
    /** QA D2730: what a proxy may read of the grantor's medications. */
    private final com.example.hms.service.recordaccess.ProxyRecordFilter proxyRecordFilter;

    /** The patient (or staff) reads every issued order. */
    private static final java.util.function.Predicate<Prescription> EVERY_ORDER = p -> true;

    @Override
    @Transactional(readOnly = true)
    public List<PatientMedicationResponseDTO> getMedicationsForPatient(UUID patientId, UUID hospitalId, int limit) {
        return getMedications(patientId, hospitalId, limit, false, EVERY_ORDER);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientMedicationResponseDTO> getMedicationsForPatientPortal(UUID patientId, UUID hospitalId, int limit) {
        return getMedications(patientId, hospitalId, limit, true, EVERY_ORDER);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PatientMedicationResponseDTO> getMedicationsForProxy(UUID patientId, int limit) {
        return getMedications(patientId, null, limit, true, proxyRecordFilter::admits);
    }

    /**
     * QA D1399 (D1347 class): every issued prescription, in the order of the list
     * read (active courses first, then history, each newest first, ties by id so a
     * row is on one page only), sliced after the course status is known.
     */
    @Override
    @Transactional(readOnly = true)
    public org.springframework.data.domain.Page<PatientMedicationResponseDTO> getMedicationsPageForPatientPortal(
            UUID patientId, Pageable pageable) {
        return medicationsPage(patientId, pageable, EVERY_ORDER);
    }

    @Override
    @Transactional(readOnly = true)
    public org.springframework.data.domain.Page<PatientMedicationResponseDTO> getMedicationsPageForProxy(
            UUID patientId, Pageable pageable) {
        return medicationsPage(patientId, pageable, proxyRecordFilter::admits);
    }

    private org.springframework.data.domain.Page<PatientMedicationResponseDTO> medicationsPage(
            UUID patientId, Pageable pageable, java.util.function.Predicate<Prescription> shown) {
        Patient patient = patientChartAccess.requireOwnRecord(patientId);
        List<Prescription> prescriptions = issuedFor(patient, shown);
        List<com.example.hms.model.Admission> closedStays = closedStaysOf(patient, prescriptions);
        List<Prescription> ordered = activeFirst(prescriptions, closedStays, Integer.MAX_VALUE);
        int from = (int) Math.min(pageable.getOffset(), ordered.size());
        int to = Math.min(from + pageable.getPageSize(), ordered.size());
        return new org.springframework.data.domain.PageImpl<>(
            toResponses(ordered.subList(from, to), closedStays), pageable, ordered.size());
    }

    @Override
    @Transactional(readOnly = true)
    public long countMedicationsForPatientPortal(UUID patientId) {
        Patient patient = patientChartAccess.requireOwnRecord(patientId);
        // QA D1537 review: counted in the database, by the rule of PrescriptionIssuance.wasIssued, with
        // no row loaded or decrypted.
        return prescriptionRepository.countIssuedByPatientId(patient.getId(), PrescriptionIssuance.PROPOSALS);
    }

    /** QA D2730: the proxy's total, counted on the rows it may see (wasIssued, then the proxy filter). */
    @Override
    @Transactional(readOnly = true)
    public long countMedicationsForProxy(UUID patientId) {
        return issuedFor(patientChartAccess.requireOwnRecord(patientId), proxyRecordFilter::admits).size();
    }

    /**
     * Every issued prescription of the patient, from every hospital; on a
     * proxy's read, less those a proxy may not see (QA D2730: written in a
     * sensitive visit).
     */
    private List<Prescription> issuedFor(Patient patient, java.util.function.Predicate<Prescription> shown) {
        return prescriptionRepository.findByPatient_Id(patient.getId(), Pageable.unpaged()).getContent()
            .stream()
            .filter(PrescriptionIssuance::wasIssued)
            .filter(shown)
            .toList();
    }

    private List<PatientMedicationResponseDTO> getMedications(UUID patientId, UUID hospitalId, int limit,
                                                              boolean portalView, java.util.function.Predicate<Prescription> shown) {
        log.info("Fetching medications for patient {} in hospital {}", patientId, hospitalId);

        // Staff: the chart gate. It was tenant-scoped findById with NO
        // registration check: cross-hospital patients 404'd, and the prose
        // passed as a message key rendered as "[Missing translation] ...".
        // PatientChartAccess fixes both and adds the authorization this read
        // never had. Portal: the patient's own record, already established by
        // the caller — the staff gate refuses a patient their own restricted
        // chart (see PatientChartAccess.requireOwnRecord).
        Patient patient = portalView
            ? patientChartAccess.requireOwnRecord(patientId)
            : patientChartAccess.require(patientId, hospitalId);

        List<Prescription> prescriptions;
        if (portalView) {
            // The patient's own record (or a verified proxy's view of it):
            // every row, from every hospital, whatever hospital the portal
            // resolved. The hospital id is NOT a scope here - scoping it made
            // the patient a staff reader of their own chart (foreign rows
            // dropped by consent/restriction) and logged their own read as a
            // cross-hospital disclosure. No reach is recorded: nothing is
            // disclosed to anyone but the owner.
            // QA D152 (D101 on a second endpoint): the D101 fix filtered
            // unsigned work in progress out of /me/patient/prescriptions only;
            // /medications and the dashboard card read here and still listed a
            // DRAFT as the patient's medication. QA D1537: nor a draft that was
            // cancelled before anyone signed it (PrescriptionIssuance).
            prescriptions = issuedFor(patient, shown);
        } else if (hospitalId != null) {
            Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", hospitalId));
            // E9 #59c — medications follow the patient across the readable
            // hospitals; every foreign row surfaced is accounted.
            UUID requesterUserId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
            Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patient.getId(), hospital.getId());
            // QA D652: less another hospital's never-sent prescriptions (NeverSentRule).
            // QA D1537: a live draft stays (on hold); a discarded one is not a stopped course.
            // A prescription follows the restriction of the visit it was written in.
            RestrictedVisitScope restricted = RestrictedVisitScope.of(
                recordAccessPolicy.withheldVisits(requesterUserId, patient.getId(), hospital.getId()));
            prescriptions = PrescriptionIssuance.withoutDiscardedProposals(NeverSentRule.prescriptionsReadableHere(
                prescriptionRepository.findByPatient_IdAndHospital_IdIn(patient.getId(), readable), hospital.getId()))
                .stream().filter(restricted::admits).toList();
            reachRecorder.recordReach(patient.getId(), hospital.getId(), requesterUserId, null,
                CrossHospitalReachRecorder.reachOf(prescriptions.stream().map(p -> CrossHospitalReachRecorder.hospitalIdOf(p.getHospital())).toList(), hospital.getId()),
                "Cross-hospital medication read on the treatment relationship");
        } else {
            // A staff read with no hospital scope used to fall through to the
            // patient-only query below: every hospital's prescriptions, with
            // RecordAccessPolicy never consulted and no disclosure row (there
            // is no acting hospital to name one against). require() already
            // refuses a null scope for anyone but a super-admin, so what
            // reached here was a super-admin in global view. Refused, as the
            // lab-result read is (#735): pick a hospital and the read is
            // scoped, readable-checked and disclosed. The same key require()
            // throws, so the refusal reads as "no such patient".
            log.warn("Staff medication read refused: no hospital scope resolved for patient {}", patient.getId());
            throw new ResourceNotFoundException(MSG_PATIENT_NOT_FOUND, patient.getId());
        }

        // QA D136: the same stay-end rule as the MAR, so an order a
        // non-attending clinician wrote during the stay ends with it too.
        List<com.example.hms.model.Admission> closedStays = closedStaysOf(patient, prescriptions);
        List<Prescription> visible = activeFirst(prescriptions, closedStays, limit > 0 ? limit : DEFAULT_LIMIT);
        return toResponses(visible, closedStays);
    }

    private List<com.example.hms.model.Admission> closedStaysOf(Patient patient, List<Prescription> prescriptions) {
        return prescriptions.isEmpty() ? List.of()
            : admissionRepository.findByPatientIdOrderByAdmissionDateTimeDesc(patient.getId()).stream()
                .filter(a -> a.getActualDischargeDateTime() != null)
                .toList();
    }

    private List<PatientMedicationResponseDTO> toResponses(List<Prescription> visible,
                                                           List<com.example.hms.model.Admission> closedStays) {
        Map<UUID, RefillRequest> latestRefills = latestRefillsFor(visible);
        Map<UUID, com.example.hms.service.pharmacy.ReadyForCollectionLookup.Readiness> ready =
            readyForCollection.openPreparations(visible);
        java.util.Set<UUID> filled = firstFill == null ? null
            : firstFill.filledAmong(visible);

        return visible.stream()
            .map(p -> withReadiness(toResponse(p, latestRefills.get(p.getId()), closedStays,
                filled == null || filled.contains(p.getId())), ready.get(p.getId())))
            .toList();
    }

    /**
     * QA D1346 (round 30): the list was every issued prescription, newest
     * first, cut at {@code limit} (20 from the portal) BEFORE the course status
     * was known - a patient with twenty cancelled orders saw none of their
     * three running medicines, and the dashboard card read the same list. Every
     * ACTIVE course is returned, newest first, whatever the limit; the limit
     * bounds only the history (completed, discontinued, on hold) that follows,
     * so no number of past orders can push a running medicine out.
     */
    public static List<Prescription> activeFirst(List<Prescription> prescriptions,
                                          List<com.example.hms.model.Admission> closedStays, int historyLimit) {
        Comparator<Prescription> newestFirst = Comparator.comparing(
            Prescription::getCreatedAt, Comparator.nullsLast(Comparator.<java.time.LocalDateTime>naturalOrder())
        ).reversed().thenComparing(Prescription::getId, Comparator.nullsLast(Comparator.<UUID>naturalOrder()));
        Map<Boolean, List<Prescription>> byActive = prescriptions.stream()
            .sorted(newestFirst)
            .collect(java.util.stream.Collectors.partitioningBy(
                p -> com.example.hms.service.MedicationCourseStatus.isActive(p, closedStays)));
        List<Prescription> out = new java.util.ArrayList<>(byActive.get(true));
        byActive.get(false).stream().limit(historyLimit).forEach(out::add);
        return out;
    }

    /**
     * One query for the page rather than a lookup per medication. Returns the
     * newest request per prescription — that is the one whose state the patient
     * is waiting on.
     */
    private Map<UUID, RefillRequest> latestRefillsFor(List<Prescription> prescriptions) {
        if (prescriptions.isEmpty()) {
            return Map.of();
        }
        List<UUID> ids = prescriptions.stream().map(Prescription::getId).toList();
        Map<UUID, RefillRequest> latest = new HashMap<>();
        for (RefillRequest refill : refillRequestRepository.findByPrescription_IdInOrderByUpdatedAtDesc(ids)) {
            if (refill.getPrescription() != null) {
                latest.putIfAbsent(refill.getPrescription().getId(), refill);
            }
        }
        return latest;
    }

    private PatientMedicationResponseDTO toResponse(Prescription prescription, RefillRequest latestRefill,
                                                    List<com.example.hms.model.Admission> closedStays,
                                                    boolean filledOnce) {
        LocalDate startDate = com.example.hms.service.MedicationCourseStatus.startDate(prescription);
        LocalDate endDate = com.example.hms.service.MedicationCourseStatus.endDate(prescription);
        String status = com.example.hms.service.MedicationCourseStatus.of(prescription, closedStays);
        // QA D813: the same gate the portal's refill request applies, in the same order, so the
        // row and the server's refusal name the same reason.
        String refillBlockedReason = refillBlockedReason(prescription, filledOnce);

        return PatientMedicationResponseDTO.builder()
            .id(prescription.getId())
            .medicationName(resolveMedicationName(prescription))
            .dosage(PatientDose.display(prescription))
            .frequency(prescription.getFrequency())
            .route(prescription.getRoute())
            .status(status)
            .stoppedAfterAllergyReview(prescription.getAllergyReviewDecision() == com.example.hms.enums.AllergyReviewDecision.STOP)
            .startDate(startDate)
            .endDate(endDate)
            .prescribedBy(Optional.ofNullable(prescription.getStaff()).map(Staff::getFullName).orElse(null))
            .indication(prescription.getNotes())
            .instructions(prescription.getInstructions())
            .asNeeded(PrnMinInterval.isAsNeeded(prescription))
            .prnMinIntervalHours(prescription.getPrnMinIntervalHours())
            .refillsAllowed(prescription.getRefillsAllowed())
            .refillsRemaining(prescription.getRefillsRemaining())
            .refillsUsed(prescription.getRefillsUsed())
            .refillable(refillBlockedReason == null)
            .refillBlockedReason(refillBlockedReason)
            .refillRequestStatus(latestRefill != null && latestRefill.getStatus() != null
                ? latestRefill.getStatus().name() : null)
            .refillRequestUpdatedAt(latestRefill != null ? latestRefill.getUpdatedAt() : null)
            .refillProviderNotes(latestRefill != null ? latestRefill.getProviderNotes() : null)
            .refillRequestOpen(isAwaitingDecision(latestRefill))
            .hospitalId(CrossHospitalReachRecorder.hospitalIdOf(prescription.getHospital()))
            .hospitalName(prescription.getHospital() != null ? prescription.getHospital().getName() : null)
            .build();
    }

    /**
     * CONTROLLED wins over NOT_REFILLABLE: a controlled medicine is refused even with renewals left. QA D4198 (r82):
     * then NOT_FILLED_YET, an order with no fill yet (the portal's request refuses it in the same order).
     */
    private String refillBlockedReason(Prescription prescription, boolean filledOnce) {
        boolean allowsRefill = prescription.allowsRefill();
        if (controlledResolver.isControlled(prescription)) {
            return REFILL_BLOCKED_CONTROLLED;
        }
        if (!allowsRefill) {
            return REFILL_BLOCKED_NOT_REFILLABLE;
        }
        return filledOnce ? null : REFILL_BLOCKED_NOT_FILLED_YET;
    }

    private static PatientMedicationResponseDTO withReadiness(
            PatientMedicationResponseDTO dto, com.example.hms.service.pharmacy.ReadyForCollectionLookup.Readiness ready) {
        if (ready != null) {
            dto.setReadyForCollectionAt(ready.readyAt());
            dto.setReadyForCollectionPharmacyName(ready.pharmacyName());
        }
        return dto;
    }

    /**
     * REQUESTED and PAUSED both mean the patient is still waiting on an answer,
     * so both suppress the request button. A held request is not a decided one.
     */
    private boolean isAwaitingDecision(RefillRequest refill) {
        if (refill == null || refill.getStatus() == null) {
            return false;
        }
        return refill.getStatus() == RefillStatus.REQUESTED || refill.getStatus() == RefillStatus.PAUSED;
    }

    private String resolveMedicationName(Prescription prescription) {
        String displayName = prescription.getMedicationDisplayName();
        if (displayName != null && !displayName.isBlank()) {
            return displayName;
        }
        return prescription.getMedicationName();
    }

}
