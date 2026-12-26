package com.example.hms.service.impl;

import com.example.hms.service.recordaccess.RestrictedVisitScope;
import com.example.hms.service.recordaccess.NeverSentRule;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.PharmacyFillMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.medication.DrugInteraction;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.medication.PharmacyFill;
import com.example.hms.payload.dto.medication.DrugInteractionDTO;
import com.example.hms.payload.dto.medication.MedicationTimelineEntryDTO;
import com.example.hms.payload.dto.medication.MedicationTimelineResponseDTO;
import com.example.hms.payload.dto.medication.PharmacyFillRequestDTO;
import com.example.hms.payload.dto.medication.PharmacyFillResponseDTO;
import com.example.hms.repository.DrugInteractionRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.service.pharmacy.InteractingDrug;
import com.example.hms.repository.PatientRepository;
import com.example.hms.service.support.PatientChartAccess;
import com.example.hms.repository.PharmacyFillRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.service.MedicationHistoryService;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import com.example.hms.security.context.HospitalContextHolder;

@Service
@RequiredArgsConstructor
@Slf4j
public class MedicationHistoryServiceImpl implements MedicationHistoryService {
    /** QA D401: a patient write lands only at a hospital the patient is registered at. */
    private final com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;

    private static final String PHARMACY_FILL_NOT_FOUND_KEY = "pharmacyFill.notFound";
    private static final String HOSPITAL_NOT_FOUND_KEY = "hospital.notFound";
    private static final String PRESCRIPTION_ENTRY = "RX-";
    private static final String FILL_ENTRY = "FILL-";


    private final PharmacyFillRepository pharmacyFillRepository;
    private final PrescriptionRepository prescriptionRepository;
    private final DrugInteractionRepository drugInteractionRepository;
    private final PatientRepository patientRepository;
    private final PatientChartAccess patientChartAccess;
    private final HospitalRepository hospitalRepository;
    private final PharmacyFillMapper pharmacyFillMapper;
    private final RecordAccessPolicy recordAccessPolicy;
    private final CrossHospitalReachRecorder reachRecorder;
    private final MedicationCatalogItemRepository medicationCatalogItemRepository;

    @Override
    @Transactional(readOnly = true)
    public MedicationTimelineResponseDTO getMedicationTimeline(
            UUID patientId,
            UUID hospitalId,
            LocalDate startDate,
            LocalDate endDate,
            Locale locale) {

        log.info("Generating medication timeline for patient: {}, hospital: {}", patientId, hospitalId);

        // Validate patient and hospital exist
        patientChartAccess.require(patientId, hospitalId);
        hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, hospitalId));

        // E9 #59c — the timeline follows the patient: prescriptions and fills
        // across the readable hospitals, each entry carrying its hospital, and
        // the reach of the whole timeline accounted once below.
        UUID requesterUserId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, hospitalId);
        // QA D652: less another hospital's never-sent prescriptions (NeverSentRule).
        // QA D1537: a draft thrown away before anyone signed it is no course the patient took.
        // A prescription, and the dispensing that fills it, follow the restriction of the visit it was written in.
        RestrictedVisitScope restricted =
            RestrictedVisitScope.of(recordAccessPolicy.withheldVisits(requesterUserId, patientId, hospitalId), hospitalId);
        List<Prescription> prescriptions = com.example.hms.service.support.PrescriptionIssuance.withoutDiscardedProposals(
            NeverSentRule.prescriptionsReadableHere(
                fetchPrescriptions(patientId, readable, restricted, startDate, endDate), hospitalId));
        List<PharmacyFill> pharmacyFills = fetchPharmacyFills(patientId, readable, restricted, startDate, endDate);

        log.debug("Found {} prescriptions and {} pharmacy fills", prescriptions.size(), pharmacyFills.size());

        // Convert to timeline entries
        List<MedicationTimelineEntryDTO> timeline = new ArrayList<>();
        timeline.addAll(convertPrescriptionsToTimelineEntries(prescriptions, locale));
        timeline.addAll(convertFillsToTimelineEntries(pharmacyFills, locale));

        // Sort by start date
        timeline.sort((e1, e2) -> {
            if (e1.getStartDate() == null && e2.getStartDate() == null) return 0;
            if (e1.getStartDate() == null) return 1;
            if (e2.getStartDate() == null) return -1;
            return e1.getStartDate().compareTo(e2.getStartDate());
        });

        reachRecorder.recordReach(patientId, hospitalId, requesterUserId, null,
            CrossHospitalReachRecorder.reachOf(timeline.stream().map(MedicationTimelineEntryDTO::getHospitalId).toList(), hospitalId),
            "Cross-hospital medication timeline read on the treatment relationship");

        // Run overlap detection
        detectOverlaps(timeline);

        // Check interactions, each entry's drug by its code or its name (QA R117-D-01)
        List<DrugInteraction> interactions = flagInteractions(timeline, drugsByEntry(prescriptions, pharmacyFills));

        // Convert interactions to DTOs
        List<DrugInteractionDTO> interactionDTOs = interactions.stream()
            .map(this::convertInteractionToDTO)
            .toList();

        // Calculate statistics
        int total = timeline.size();
        int active = countActiveMedications(timeline);
        int controlled = countControlledSubstances(timeline);
        int withOverlaps = (int) timeline.stream().filter(MedicationTimelineEntryDTO::isHasOverlap).count();
        int withInteractions = (int) timeline.stream().filter(MedicationTimelineEntryDTO::isHasInteraction).count();
        int concurrent = countConcurrentMedications(timeline);
        boolean polypharmacy = concurrent >= 5;

        // Build warnings
        List<String> warnings = buildWarnings(withInteractions, withOverlaps, polypharmacy, concurrent, locale);

        log.info("Timeline generated: {} total meds, {} active, {} interactions, {} overlaps",
            total, active, withInteractions, withOverlaps);

        return MedicationTimelineResponseDTO.builder()
            .timeline(timeline)
            .totalMedications(total)
            .activeMedications(active)
            .controlledSubstances(controlled)
            .medicationsWithOverlaps(withOverlaps)
            .medicationsWithInteractions(withInteractions)
            .detectedInteractions(interactionDTOs)
            .polypharmacyDetected(polypharmacy)
            .concurrentMedicationsCount(concurrent)
            .warnings(warnings)
            .build();
    }

    @Override
    @Transactional
    public PharmacyFillResponseDTO createPharmacyFill(PharmacyFillRequestDTO request, Locale locale) {
        log.info("Creating pharmacy fill for patient: {}", request.getPatientId());

        // Validate required entities
        Patient patient = patientRepository.findById(request.getPatientId())
            .orElseThrow(() -> new ResourceNotFoundException("patient.notFound", request.getPatientId()));
        Hospital hospital = hospitalRepository.findClinicalById(request.getHospitalId())
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, request.getHospitalId()));
        // QA r5 tenancy sweep: the fill is recorded at the caller's acting hospital.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(hospital, HOSPITAL_NOT_FOUND_KEY, request.getHospitalId());
        patientRegistrationGuard.requireRegisteredAt(patient.getId(), hospital.getId());

        // Optional prescription link
        Prescription prescription = null;
        if (request.getPrescriptionId() != null) {
            prescription = prescriptionRepository.findById(request.getPrescriptionId())
                .filter(rx -> rx.getHospital() != null && rx.getHospital().getId().equals(hospital.getId()))
                .orElse(null); // Unknown or another hospital's prescription: leave unlinked
        }

        // Convert and save
        PharmacyFill fill = pharmacyFillMapper.toEntity(request, patient, hospital, prescription);
        PharmacyFill saved = pharmacyFillRepository.save(fill);

        log.info("Pharmacy fill created with ID: {}", saved.getId());

        return pharmacyFillMapper.toResponseDTO(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public PharmacyFillResponseDTO getPharmacyFillById(UUID fillId, Locale locale) {
        PharmacyFill fill = pharmacyFillRepository.findById(fillId)
            .orElseThrow(() -> new ResourceNotFoundException(PHARMACY_FILL_NOT_FOUND_KEY, fillId));
        // Read by id as the patient's fill list reads it: at the hospital that recorded the fill, or under
        // the sharing rule (accounted), less a fill of a visit withheld from this hospital.
        UUID actingHospitalId = com.example.hms.security.tenant.TenantOwnership.actingHospitalIdOrNullForGlobal();
        if (actingHospitalId != null && !readableAt(actingHospitalId, fill)) {
            throw new ResourceNotFoundException(PHARMACY_FILL_NOT_FOUND_KEY, fillId);
        }
        return pharmacyFillMapper.toResponseDTO(fill);
    }

    private boolean readableAt(UUID actingHospitalId, PharmacyFill fill) {
        UUID rowHospitalId = CrossHospitalReachRecorder.hospitalIdOf(fill.getHospital());
        if (actingHospitalId.equals(rowHospitalId)) {
            return true;
        }
        UUID patientId = fill.getPatient() != null ? fill.getPatient().getId() : null;
        if (rowHospitalId == null || patientId == null) {
            return false;
        }
        UUID requesterUserId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        if (!recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, actingHospitalId).contains(rowHospitalId)
            || !RestrictedVisitScope.of(recordAccessPolicy.withheldVisits(requesterUserId, patientId, actingHospitalId),
                actingHospitalId).admits(fill)) {
            return false;
        }
        reachRecorder.recordReach(patientId, actingHospitalId, requesterUserId, null,
            java.util.Map.of(rowHospitalId.toString(), 1L),
            "Cross-hospital pharmacy fill read on the treatment relationship");
        return true;
    }

    @Override
    @Transactional(readOnly = true)
    public List<PharmacyFillResponseDTO> getPharmacyFillsByPatient(UUID patientId, UUID hospitalId, Locale locale) {
        // E9 #59c — fills follow the patient across the readable hospitals.
        UUID requesterUserId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
        Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, hospitalId);
        RestrictedVisitScope restricted =
            RestrictedVisitScope.of(recordAccessPolicy.withheldVisits(requesterUserId, patientId, hospitalId), hospitalId);
        List<PharmacyFill> fills = pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, readable)
            .stream().filter(restricted::admits).toList();
        reachRecorder.recordReach(patientId, hospitalId, requesterUserId, null,
            CrossHospitalReachRecorder.reachOf(fills.stream().map(f -> CrossHospitalReachRecorder.hospitalIdOf(f.getHospital())).toList(), hospitalId),
            "Cross-hospital pharmacy fill read on the treatment relationship");
        return fills.stream()
            .map(pharmacyFillMapper::toResponseDTO)
            .toList();
    }

    @Override
    @Transactional
    public PharmacyFillResponseDTO updatePharmacyFill(UUID fillId, PharmacyFillRequestDTO request, Locale locale) {
        log.info("Updating pharmacy fill: {}", fillId);

        PharmacyFill fill = pharmacyFillRepository.findById(fillId)
            .orElseThrow(() -> new ResourceNotFoundException(PHARMACY_FILL_NOT_FOUND_KEY, fillId));
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(fill.getHospital(), PHARMACY_FILL_NOT_FOUND_KEY, fillId);

        pharmacyFillMapper.updateEntity(fill, request);
        PharmacyFill updated = pharmacyFillRepository.save(fill);

        log.info("Pharmacy fill updated: {}", fillId);

        return pharmacyFillMapper.toResponseDTO(updated);
    }

    @Override
    @Transactional
    public void deletePharmacyFill(UUID fillId, Locale locale) {
        log.info("Deleting pharmacy fill: {}", fillId);

        PharmacyFill fill = pharmacyFillRepository.findById(fillId)
            .orElseThrow(() -> new ResourceNotFoundException(PHARMACY_FILL_NOT_FOUND_KEY, fillId));
        // QA r5 tenancy sweep: a delete loads under the tenant guard first.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(fill.getHospital(), PHARMACY_FILL_NOT_FOUND_KEY, fillId);

        pharmacyFillRepository.delete(fill);
        log.info("Pharmacy fill deleted: {}", fillId);
    }

    // ========== Helper Methods ==========

    private List<Prescription> fetchPrescriptions(UUID patientId, Set<UUID> readableHospitalIds,
                                                  RestrictedVisitScope restricted, LocalDate startDate, LocalDate endDate) {
        List<Prescription> prescriptions = prescriptionRepository.findByPatient_IdAndHospital_IdIn(patientId, readableHospitalIds)
            .stream().filter(restricted::admits).toList();
        
        // Filter by date range if provided
        if (startDate != null || endDate != null) {
            prescriptions = prescriptions.stream()
                .filter(p -> isWithinDateRange(p.getCreatedAt().toLocalDate(), startDate, endDate))
                .toList();
        }
        
        return prescriptions;
    }

    private List<PharmacyFill> fetchPharmacyFills(UUID patientId, Set<UUID> readableHospitalIds,
                                                  RestrictedVisitScope restricted, LocalDate startDate, LocalDate endDate) {
        List<PharmacyFill> fills = startDate != null && endDate != null
            ? pharmacyFillRepository.findByPatient_IdAndHospital_IdInAndFillDateBetweenOrderByFillDateDesc(
                patientId, readableHospitalIds, startDate, endDate)
            : pharmacyFillRepository.findByPatient_IdAndHospital_IdInOrderByFillDateDesc(patientId, readableHospitalIds);
        return fills.stream().filter(restricted::admits).toList();
    }

    private boolean isWithinDateRange(LocalDate date, LocalDate startDate, LocalDate endDate) {
        if (startDate != null && date.isBefore(startDate)) {
            return false;
        }
        return endDate == null || !date.isAfter(endDate);
    }

    private List<MedicationTimelineEntryDTO> convertPrescriptionsToTimelineEntries(List<Prescription> prescriptions, Locale locale) {
        return prescriptions.stream()
            .map(rx -> prescriptionToTimelineEntry(rx, locale))
            .toList();
    }


    /**
     * QA D678: prescriber tick OR hospital catalog item controlled. Optional so
     * a hand-built instance in unit tests still works (then the tick alone).
     */
    private com.example.hms.service.pharmacy.PrescriptionControlledResolver controlledResolver;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setControlledResolver(com.example.hms.service.pharmacy.PrescriptionControlledResolver controlledResolver) {
        this.controlledResolver = controlledResolver;
    }

    private boolean controlled(com.example.hms.model.Prescription p) {
        return controlledResolver != null ? controlledResolver.isControlled(p) : p.isControlledSubstance();
    }

    private MedicationTimelineEntryDTO prescriptionToTimelineEntry(Prescription rx, Locale locale) {
        LocalDate startDate = rx.getCreatedAt() != null ? rx.getCreatedAt().toLocalDate() : null;
        LocalDate endDate = calculateEndDate(startDate, rx.getDuration());

        return MedicationTimelineEntryDTO.builder()
            .entryId(PRESCRIPTION_ENTRY + rx.getId())
            .entryType("PRESCRIPTION")
            .medicationName(rx.getMedicationDisplayName() != null ? rx.getMedicationDisplayName() : rx.getMedicationName())
            .medicationCode(rx.getMedicationCode())
            .strength(rx.getDosage())
            .dosageForm(null) // Not tracked in Prescription
            .startDate(startDate)
            .endDate(endDate)
            .daysSupply(null) // Not directly tracked
            .duration(rx.getDuration())
            .dosage(rx.getDosage())
            .frequency(rx.getFrequency())
            .route(rx.getRoute())
            .quantityDispensed(rx.getQuantity())
            .quantityUnit(rx.getQuantityUnit())
            .source(MessageUtil.resolve(locale, "medication.timeline.source.prescription"))
            .prescriberName(rx.getStaff() != null ? rx.getStaff().getFullName() : null)
            .pharmacyName(rx.getPharmacyName())
            .status(rx.getStatus() != null ? rx.getStatus().name() : null)
            .controlledSubstance(controlled(rx))
            .hasOverlap(false)
            .overlappingWith(new ArrayList<>())
            .hasInteraction(false)
            .interactingWith(new ArrayList<>())
            .prescriptionId(rx.getId())
            .signedAt(rx.getSignedAt())
            .documentedAt(rx.getCreatedAt())
            .hospitalId(CrossHospitalReachRecorder.hospitalIdOf(rx.getHospital()))
            .hospitalName(rx.getHospital() != null ? rx.getHospital().getName() : null)
            .build();
    }

    private List<MedicationTimelineEntryDTO> convertFillsToTimelineEntries(List<PharmacyFill> fills, Locale locale) {
        return fills.stream()
            .map(fill -> fillToTimelineEntry(fill, locale))
            .toList();
    }

    private MedicationTimelineEntryDTO fillToTimelineEntry(PharmacyFill fill, Locale locale) {
        LocalDate endDate = null;
        if (fill.getFillDate() != null && fill.getDaysSupply() != null) {
            endDate = fill.getFillDate().plusDays(fill.getDaysSupply());
        }

        String source = MessageUtil.resolve(locale, "medication.timeline.source.fill");
        if (fill.getSourceSystem() != null) {
            source = fill.getSourceSystem();
        }

        return MedicationTimelineEntryDTO.builder()
            .entryId(FILL_ENTRY + fill.getId())
            .entryType("PHARMACY_FILL")
            .medicationName(fill.getMedicationName())
            .medicationCode(fill.getNdcCode() != null ? fill.getNdcCode() : fill.getRxnormCode())
            .strength(fill.getStrength())
            .dosageForm(fill.getDosageForm())
            .startDate(fill.getFillDate())
            .endDate(endDate)
            .daysSupply(fill.getDaysSupply())
            .duration(fill.getDaysSupply() != null ? MessageUtil.resolve(locale, "medication.timeline.duration.days", fill.getDaysSupply()) : null)
            .dosage(fill.getStrength())
            .frequency(null) // Extracted from directions if needed
            .route(null) // Not in PharmacyFill
            .quantityDispensed(fill.getQuantityDispensed())
            .quantityUnit(fill.getQuantityUnit())
            .source(source)
            .prescriberName(fill.getPrescriberName())
            .pharmacyName(fill.getPharmacyName())
            .status("DISPENSED")
            .controlledSubstance(fill.isControlledSubstance())
            .hospitalId(CrossHospitalReachRecorder.hospitalIdOf(fill.getHospital()))
            .hospitalName(fill.getHospital() != null ? fill.getHospital().getName() : null)
            .hasOverlap(false)
            .overlappingWith(new ArrayList<>())
            .hasInteraction(false)
            .interactingWith(new ArrayList<>())
            .pharmacyFillId(fill.getId())
            .documentedAt(fill.getCreatedAt())
            .build();
    }

    /**
     * Detect overlapping medications in the timeline.
     * Two medications overlap if their date ranges intersect AND they are the same/similar medication.
     */
    private void detectOverlaps(List<MedicationTimelineEntryDTO> timeline) {
        for (int i = 0; i < timeline.size(); i++) {
            MedicationTimelineEntryDTO med1 = timeline.get(i);
            
            for (int j = i + 1; j < timeline.size(); j++) {
                MedicationTimelineEntryDTO med2 = timeline.get(j);
                
                if (datesOverlap(med1.getStartDate(), med1.getEndDate(), med2.getStartDate(), med2.getEndDate())
                        && isSameMedication(med1, med2)) {
                        markOverlap(med1, med2);
                }
            }
        }
    }

    private void markOverlap(MedicationTimelineEntryDTO med1, MedicationTimelineEntryDTO med2) {
        int overlapDays = calculateOverlapDays(
            med1.getStartDate(), med1.getEndDate(),
            med2.getStartDate(), med2.getEndDate()
        );
        
        med1.setHasOverlap(true);
        med1.getOverlappingWith().add(med2.getEntryId());
        if (med1.getOverlapDays() == null || overlapDays > med1.getOverlapDays()) {
            med1.setOverlapDays(overlapDays);
        }
        
        med2.setHasOverlap(true);
        med2.getOverlappingWith().add(med1.getEntryId());
        if (med2.getOverlapDays() == null || overlapDays > med2.getOverlapDays()) {
            med2.setOverlapDays(overlapDays);
        }
    }
    private boolean datesOverlap(LocalDate start1, LocalDate end1, LocalDate start2, LocalDate end2) {
        if (start1 == null || start2 == null) {
            return false; // Can't determine overlap without start dates
        }
        
        // Use current date as end if not specified
        LocalDate effectiveEnd1 = end1 != null ? end1 : LocalDate.now();
        LocalDate effectiveEnd2 = end2 != null ? end2 : LocalDate.now();
        
        // Overlap exists if: start1 <= end2 AND end1 >= start2
        return !start1.isAfter(effectiveEnd2) && !effectiveEnd1.isBefore(start2);
    }

    private boolean isSameMedication(MedicationTimelineEntryDTO med1, MedicationTimelineEntryDTO med2) {
        // First try code-based matching (most accurate)
        if (med1.getMedicationCode() != null && med2.getMedicationCode() != null) {
            return med1.getMedicationCode().equalsIgnoreCase(med2.getMedicationCode());
        }
        
        // Fall back to name similarity
        if (med1.getMedicationName() != null && med2.getMedicationName() != null) {
            String name1 = med1.getMedicationName().toLowerCase();
            String name2 = med2.getMedicationName().toLowerCase();
            
            // Simple substring matching (can be enhanced with fuzzy matching)
            return name1.contains(name2) || name2.contains(name1);
        }
        
        return false;
    }

    private int calculateOverlapDays(LocalDate start1, LocalDate end1, LocalDate start2, LocalDate end2) {
        LocalDate effectiveEnd1 = end1 != null ? end1 : LocalDate.now();
        LocalDate effectiveEnd2 = end2 != null ? end2 : LocalDate.now();
        
        LocalDate overlapStart = start1.isAfter(start2) ? start1 : start2;
        LocalDate overlapEnd = effectiveEnd1.isBefore(effectiveEnd2) ? effectiveEnd1 : effectiveEnd2;
        
        return (int) ChronoUnit.DAYS.between(overlapStart, overlapEnd) + 1;
    }

    /** What each timeline entry's drug is, by entry id; an order's item is read in the catalogue of the hospital that wrote it. */
    private Map<String, InteractingDrug> drugsByEntry(List<Prescription> prescriptions, List<PharmacyFill> fills) {
        Map<String, InteractingDrug> drugs = new HashMap<>();
        Map<UUID, List<Prescription>> byHospital = new HashMap<>();
        for (Prescription rx : prescriptions) {
            byHospital.computeIfAbsent(CrossHospitalReachRecorder.hospitalIdOf(rx.getHospital()), k -> new ArrayList<>()).add(rx);
        }
        byHospital.forEach((hospitalId, orders) -> {
            List<MedicationCatalogItem> items = InteractingDrug.itemsOf(orders, hospitalId, medicationCatalogItemRepository);
            for (int i = 0; i < orders.size(); i++) {
                Prescription rx = orders.get(i);
                drugs.put(PRESCRIPTION_ENTRY + rx.getId(),
                    InteractingDrug.of(rx.getMedicationName(), rx.getMedicationCode(), items.get(i), null));
            }
        });
        for (PharmacyFill fill : fills) {
            drugs.put(FILL_ENTRY + fill.getId(),
                InteractingDrug.of(fill.getMedicationName(), fill.getNdcCode(), null, fill.getRxnormCode()));
        }
        return drugs;
    }

    /** Marks the entries of every known interaction between two of them, and gives each interaction once. */
    private List<DrugInteraction> flagInteractions(List<MedicationTimelineEntryDTO> timeline,
                                                   Map<String, InteractingDrug> drugs) {
        Map<Set<Set<String>>, DrugInteraction> found = new LinkedHashMap<>();
        if (timeline.size() < 2) {
            return List.of();
        }
        for (DrugInteraction row : drugInteractionRepository.findByActiveTrue()) {
            List<MedicationTimelineEntryDTO> first = entriesOf(timeline, drugs, row.getDrug1Code(), row.getDrug1Name());
            List<MedicationTimelineEntryDTO> second = entriesOf(timeline, drugs, row.getDrug2Code(), row.getDrug2Name());
            if (first.isEmpty() || second.isEmpty() || (first.size() == 1 && first.equals(second))) {
                continue;
            }
            found.merge(InteractingDrug.pairOf(row), row, InteractingDrug::moreSevere);
            first.forEach(entry -> flagEntry(entry, second));
            second.forEach(entry -> flagEntry(entry, first));
        }
        return new ArrayList<>(found.values());
    }

    private static List<MedicationTimelineEntryDTO> entriesOf(List<MedicationTimelineEntryDTO> timeline,
                                                              Map<String, InteractingDrug> drugs, String code, String name) {
        return timeline.stream().filter(entry -> drugs.get(entry.getEntryId()).is(code, name)).toList();
    }

    private static void flagEntry(MedicationTimelineEntryDTO entry, List<MedicationTimelineEntryDTO> others) {
        entry.setHasInteraction(true);
        others.stream().map(MedicationTimelineEntryDTO::getMedicationName)
            .filter(name -> name != null && !entry.getInteractingWith().contains(name))
            .distinct().forEach(entry.getInteractingWith()::add);
    }

    private DrugInteractionDTO convertInteractionToDTO(DrugInteraction interaction) {
        return DrugInteractionDTO.builder()
            .id(interaction.getId())
            .drug1Code(interaction.getDrug1Code())
            .drug1Name(interaction.getDrug1Name())
            .drug2Code(interaction.getDrug2Code())
            .drug2Name(interaction.getDrug2Name())
            .severity(interaction.getSeverity())
            // QA D887: read-only display, so the reader's language.
            .description(com.example.hms.service.support.DrugInteractionText.description(interaction))
            .recommendation(com.example.hms.service.support.DrugInteractionText.recommendation(interaction))
            .mechanism(interaction.getMechanism())
            .clinicalEffects(interaction.getClinicalEffects())
            .requiresAvoidance(interaction.isRequiresAvoidance())
            .requiresDoseAdjustment(interaction.isRequiresDoseAdjustment())
            .requiresMonitoring(interaction.isRequiresMonitoring())
            .monitoringParameters(interaction.getMonitoringParameters())
            .monitoringIntervalHours(interaction.getMonitoringIntervalHours())
            .sourceDatabase(interaction.getSourceDatabase())
            .evidenceLevel(interaction.getEvidenceLevel())
            .literatureReferences(interaction.getLiteratureReferences())
            .active(interaction.isActive())
            .build();
    }

    private int countActiveMedications(List<MedicationTimelineEntryDTO> timeline) {
        LocalDate today = LocalDate.now();
        return (int) timeline.stream()
            .filter(entry -> {
                if (entry.getStartDate() == null) return false;
                if (entry.getStartDate().isAfter(today)) return false;
                if (entry.getEndDate() != null && entry.getEndDate().isBefore(today)) return false;
                return "ACTIVE".equals(entry.getStatus()) || "DISPENSED".equals(entry.getStatus());
            })
            .count();
    }

    private int countControlledSubstances(List<MedicationTimelineEntryDTO> timeline) {
        return (int) timeline.stream()
            .filter(MedicationTimelineEntryDTO::isControlledSubstance)
            .count();
    }

    private int countConcurrentMedications(List<MedicationTimelineEntryDTO> timeline) {
        LocalDate today = LocalDate.now();

        Set<String> concurrentMeds = new HashSet<>();
        for (MedicationTimelineEntryDTO entry : timeline) {
            if (isActiveOnDate(entry, today)) {
                String identifier = entry.getMedicationCode() != null ?
                    entry.getMedicationCode() : entry.getMedicationName();
                concurrentMeds.add(identifier);
            }
        }

        return concurrentMeds.size();
    }

    private boolean isActiveOnDate(MedicationTimelineEntryDTO entry, LocalDate date) {
        if (entry.getStartDate() == null || entry.getStartDate().isAfter(date)) {
            return false;
        }
        LocalDate endDate = entry.getEndDate() != null ? entry.getEndDate() : date.plusMonths(3);
        return !endDate.isBefore(date);
    }

    private List<String> buildWarnings(int interactions, int overlaps, boolean polypharmacy, int concurrent, Locale locale) {
        List<String> warnings = new ArrayList<>();
        
        if (interactions > 0) {
            warnings.add(MessageUtil.resolve(locale, "medication.timeline.warning.interactions", interactions));
        }
        
        if (overlaps > 0) {
            warnings.add(MessageUtil.resolve(locale, "medication.timeline.warning.overlaps", overlaps));
        }
        
        if (polypharmacy) {
            warnings.add(MessageUtil.resolve(locale, "medication.timeline.warning.polypharmacy", concurrent));
        }
        
        return warnings;
    }

    private LocalDate calculateEndDate(LocalDate startDate, String duration) {
        if (startDate == null || duration == null) {
            return null;
        }
        
        // The one reading of a course's length (TreatmentDurations), in EN/FR/ES, ended on the calendar: a month
        // from 31 January ends on the last day of February, as it did before review of #1711 (plusMonths).
        return com.example.hms.service.support.TreatmentDurations.courseEnd(startDate, duration).orElse(null);
    }
}
