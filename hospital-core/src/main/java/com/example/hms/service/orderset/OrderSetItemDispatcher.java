package com.example.hms.service.orderset;

import com.example.hms.enums.ImagingModality;
import com.example.hms.enums.ImagingOrderPriority;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.payload.dto.LabOrderRequestDTO;
import com.example.hms.payload.dto.PrescriptionRequestDTO;
import com.example.hms.payload.dto.PrescriptionResponseDTO;
import com.example.hms.payload.dto.imaging.ImagingOrderRequestDTO;
import com.example.hms.payload.dto.imaging.ImagingOrderResponseDTO;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.service.ImagingOrderService;
import com.example.hms.service.LabOrderService;
import com.example.hms.service.PrescriptionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Translates a single JSONB order-set item into a real order via the
 * existing {@link PrescriptionService} / {@link LabOrderService} /
 * {@link ImagingOrderService}. The dispatcher fills in safe defaults
 * for required DTO fields the JSONB schema does not carry (e.g.
 * {@code clinicalIndication}, {@code primaryDiagnosisCode}) using
 * the order set's name and the admission's primary diagnosis.
 *
 * <p>Routing the medication branch through {@code PrescriptionService}
 * means the existing CDS rule engine (drug-drug, allergy, pediatric
 * dose) fires for every order-set medication — preserving the
 * critical-block contract and {@code forceOverride} semantics from
 * P1 #3 without bespoke wiring here.
 *
 * <p>QA D1396 (round 33): the item's quantity, unit and catalogue pick reach
 * the order, so a catalogue-controlled drug can be applied (its quantity is
 * required at save, {@link OrderSetItemQuantityRules}).
 *
 * <p>Diet, activity and monitoring instructions are stored on the admission by the caller.
 */
@Component
public class OrderSetItemDispatcher {

    private static final Logger logger = LoggerFactory.getLogger(OrderSetItemDispatcher.class);

    /** Order-item type discriminators recognised in the JSONB payload. */
    public static final String TYPE_MEDICATION = "MEDICATION";
    public static final String TYPE_LAB = "LAB";
    public static final String TYPE_IMAGING = "IMAGING";
    public static final String TYPE_DIET = "DIET";
    public static final String TYPE_ACTIVITY = "ACTIVITY";
    public static final String TYPE_MONITORING = "MONITORING";

    /** Fallback ICD-10 used when the admission has no primary diagnosis. */
    private static final String FALLBACK_DIAGNOSIS_CODE = "Z00.00";

    /** Common prefix for indication / question / note narratives generated from a set. */
    private static final String NARRATIVE_PREFIX = "Per order set: ";

    /** Lab order channel for system-applied order sets. */
    private static final String DEFAULT_ORDER_CHANNEL = "ELECTRONIC";

    private final PrescriptionService prescriptionService;
    private final LabOrderService labOrderService;
    private final ImagingOrderService imagingOrderService;
    private final LabTestDefinitionRepository labTestDefinitionRepository;

    public OrderSetItemDispatcher(
        PrescriptionService prescriptionService,
        LabOrderService labOrderService,
        ImagingOrderService imagingOrderService,
        LabTestDefinitionRepository labTestDefinitionRepository
    ) {
        this.prescriptionService = prescriptionService;
        this.labOrderService = labOrderService;
        this.imagingOrderService = imagingOrderService;
        this.labTestDefinitionRepository = labTestDefinitionRepository;
    }

    /**
     * Apply a single order item against the supplied context.
     * Throws on critical CDS blocks (the medication branch propagates
     * {@code CdsCriticalBlockException} from {@code PrescriptionService})
     * so the surrounding {@code @Transactional} boundary in
     * {@code AdmissionOrderSetServiceImpl#applyToAdmission} rolls the
     * whole bundle back.
     */
    public DispatchResult dispatch(Map<String, Object> item, OrderSetApplicationContext ctx, Locale locale) {
        String type = string(item.get("orderType"));
        if (type == null) {
            return DispatchResult.skipped("missing orderType");
        }
        switch (type.toUpperCase(Locale.ROOT)) {
            case TYPE_MEDICATION:
                return dispatchMedication(item, ctx, locale);
            case TYPE_LAB:
                return dispatchLab(item, ctx, locale);
            case TYPE_IMAGING:
                return dispatchImaging(item, ctx, locale);
            case TYPE_DIET, TYPE_ACTIVITY, TYPE_MONITORING:
                String field = switch (type.toUpperCase(Locale.ROOT)) {
                    case TYPE_DIET -> "dietType";
                    case TYPE_ACTIVITY -> "activityLevel";
                    default -> "monitoringType";
                };
                return item.get(field) instanceof String name && !name.isBlank()
                    ? DispatchResult.instruction() : DispatchResult.skipped(type + " missing " + field);
            default:
                logger.warn("orderset item {} unknown type={}", ctx.orderSetId(), type);
                return DispatchResult.skipped("unknown orderType " + type);
        }
    }

    /** « Protocole : <name> », in the language of the clinician applying the order set. */
    private static String narrative(OrderSetApplicationContext ctx, Locale locale) {
        return com.example.hms.utility.MessageUtil.resolve(locale, "orderset.applied.narrative", ctx.orderSetName());
    }

    private DispatchResult dispatchMedication(Map<String, Object> item, OrderSetApplicationContext ctx, Locale locale) {
        String name = string(item.get("medicationName"));
        if (name == null || name.isBlank()) return DispatchResult.skipped("medication missing medicationName");

        PrescriptionRequestDTO req = new PrescriptionRequestDTO();
        req.setPatientId(ctx.patientId());
        req.setStaffId(ctx.orderingStaffId());
        req.setEncounterId(ctx.encounterId());
        req.setMedicationName(name);
        req.setMedicationCode(string(item.get("medicationCode")));
        req.setMedicationCatalogItemId(catalogItemId(item));
        req.setDosage(combineDose(item));
        req.setQuantity(OrderSetItemQuantityRules.quantityOf(item));
        req.setQuantityUnit(string(item.get(OrderSetItemQuantityRules.QUANTITY_UNIT_KEY)));
        req.setFrequency(string(item.get("frequency")));
        // QA D1378 / D1382 (round 32): the item is as-needed because its
        // author ticked it, and the order carries the item's interval. The
        // apply checked every item first (OrderSetItemPrnRules), so an
        // as-needed item without its interval is refused by name, never
        // skipped, and createPrescription holds the order to the same rule.
        boolean asNeeded = OrderSetItemPrnRules.asNeeded(item);
        req.setAsNeeded(asNeeded);
        if (asNeeded) {
            req.setPrnMinIntervalHours(OrderSetItemPrnRules.intervalHours(item));
        }
        // QA D1419: the author's answer about a wording the MAR cannot schedule reaches the order.
        req.setFrequencyConfirmed(OrderSetItemPrnRules.frequencyAnsweredAtApply(item));
        req.setDuration(string(item.get("duration")));
        // QA D1396 class: what the editor writes reaches the order: the route
        // (it reached only the dose text, so the MAR's route right saw none),
        // when it is one the route reading knows, and the item's own notes.
        String route = string(item.get("route"));
        if (com.example.hms.service.emar.MedicationRoutes.canonical(route) != null) {
            req.setRoute(route);
        }
        String notes = string(item.get("notes"));
        // R116-P2-02 class: the order says where it came from in the applying clinician's language.
        req.setNotes(narrative(ctx, locale) + (notes == null ? "" : " - " + notes));
        req.setForceOverride(ctx.forceOverride());
        req.setOverrideReason(ctx.overrideReason());

        PrescriptionResponseDTO created = prescriptionService.createPrescription(req, locale);
        return DispatchResult.medication(created.getId(), created.getCdsAdvisories());
    }

    private DispatchResult dispatchLab(Map<String, Object> item, OrderSetApplicationContext ctx, Locale locale) {
        String testName = firstNonBlank(string(item.get("orderName")), string(item.get("testName")));
        if (testName == null) return DispatchResult.skipped("lab missing orderName/testName");

        // LabOrderRequestDTO requires orderingStaffId / labTestDefinitionId /
        // assignmentId / orderChannel / providerSignature — fields the
        // order-set JSONB doesn't carry. Resolve them here so the dispatcher
        // hands the service a fully-populated DTO; skip the item with a
        // clear reason when a prerequisite is missing rather than letting
        // the service NPE / 400.
        if (ctx.orderingStaffId() == null) {
            return DispatchResult.skipped("lab requires an orderingStaffId");
        }
        if (ctx.orderingAssignmentId() == null) {
            return DispatchResult.skipped(
                "lab requires the ordering staff's hospital assignment (none active)");
        }
        Optional<LabTestDefinition> testDefinition =
            labTestDefinitionRepository.findByNameIgnoreCase(testName);
        if (testDefinition.isEmpty() || testDefinition.get().getId() == null) {
            return DispatchResult.skipped("lab test definition '" + testName + "' not found");
        }

        LabOrderRequestDTO req = new LabOrderRequestDTO();
        req.setPatientId(ctx.patientId());
        req.setHospitalId(ctx.hospitalId());
        req.setEncounterId(ctx.encounterId());
        req.setTestName(testName);
        req.setTestCode(firstNonBlank(string(item.get("orderCode")), string(item.get("testCode"))));
        req.setStatus("PENDING");
        req.setPriority(firstNonBlank(string(item.get("priority")), "ROUTINE"));
        // R116-P2-02 class: an indication stored on an order is never an English sentence.
        req.setClinicalIndication(narrative(ctx, locale));
        req.setMedicalNecessityNote(ctx.orderSetDescription() != null
            ? ctx.orderSetDescription()
            : com.example.hms.utility.MessageUtil.resolve(locale, "orderset.applied.labNecessity", ctx.orderSetName()));
        req.setPrimaryDiagnosisCode(ctx.primaryDiagnosisCode() != null
            ? ctx.primaryDiagnosisCode()
            : FALLBACK_DIAGNOSIS_CODE);
        req.setOrderingStaffId(ctx.orderingStaffId());
        req.setLabTestDefinitionId(testDefinition.get().getId());
        req.setAssignmentId(ctx.orderingAssignmentId());
        req.setOrderChannel(DEFAULT_ORDER_CHANNEL);
        req.setProviderSignature(NARRATIVE_PREFIX + ctx.orderSetName());
        req.setOrderDatetime(LocalDateTime.now());

        String createdId = labOrderService.createLabOrder(req, locale).getId();
        com.example.hms.config.PlanModuleInterceptor.noteUse(ctx.hospitalId(), "lab");
        return DispatchResult.lab(UUID.fromString(createdId));
    }

    private DispatchResult dispatchImaging(Map<String, Object> item, OrderSetApplicationContext ctx, Locale locale) {
        String studyType = string(item.get("studyType"));
        if (studyType == null || studyType.isBlank()) return DispatchResult.skipped("imaging missing studyType");

        ImagingModality modality = parseModality(string(item.get("modality")));
        if (modality == null) return DispatchResult.skipped("imaging missing/invalid modality");

        // ImagingOrderRequestDTO.encounterId is @NotNull. Skip cleanly when
        // the apply request didn't supply one rather than letting validation
        // fail the whole bundle (medication + lab tolerate a null encounter).
        if (ctx.encounterId() == null) {
            return DispatchResult.skipped("imaging requires an encounter — none supplied");
        }

        ImagingOrderRequestDTO req = new ImagingOrderRequestDTO();
        req.setPatientId(ctx.patientId());
        req.setHospitalId(ctx.hospitalId());
        req.setEncounterId(ctx.encounterId());
        req.setModality(modality);
        req.setStudyType(studyType);
        req.setBodyRegion(string(item.get("bodyRegion")));
        req.setPriority(parsePriority(string(item.get("priority"))));
        req.setClinicalQuestion(narrative(ctx, locale));

        // QA D3903: a recent order of the same study is placed again only with a reason, which a
        // protocol cannot give. The item is skipped (and counted) instead of failing the whole set;
        // the clinician orders it on its own, with the reason, if it is really needed again.
        if (!imagingOrderService.previewDuplicates(ctx.patientId(), ctx.hospitalId(), modality,
                req.getBodyRegion(), null).isEmpty()) {
            return DispatchResult.skipped("imaging duplicate of a recent order: order it on its own with a reason");
        }

        ImagingOrderResponseDTO created = imagingOrderService.createOrder(req, ctx.orderingStaffId());
        com.example.hms.config.PlanModuleInterceptor.noteUse(ctx.hospitalId(), "imaging");
        return DispatchResult.imaging(created.getId());
    }

    /* ------------------------------- helpers ----------------------------- */

    private static String string(Object value) {
        return value instanceof String s && !s.isBlank() ? s : null;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null ? a : b;
    }

    /** The catalogue pick when the item carries a well-formed one. */
    private static UUID catalogItemId(Map<String, Object> item) {
        String pick = string(item.get(OrderSetItemQuantityRules.CATALOG_ITEM_KEY));
        if (pick == null) {
            return null;
        }
        try {
            return UUID.fromString(pick.strip());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String combineDose(Map<String, Object> item) {
        String dose = OrderSetItemDoseRules.doseOf(item);
        String route = string(item.get("route"));
        if (dose == null && route == null) return null;
        if (dose == null) return route;
        if (route == null) return dose;
        return dose + " " + route;
    }

    private static ImagingModality parseModality(String value) {
        if (value == null) return null;
        try {
            return ImagingModality.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static ImagingOrderPriority parsePriority(String value) {
        if (value == null) return ImagingOrderPriority.ROUTINE;
        try {
            return ImagingOrderPriority.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return ImagingOrderPriority.ROUTINE;
        }
    }
}
