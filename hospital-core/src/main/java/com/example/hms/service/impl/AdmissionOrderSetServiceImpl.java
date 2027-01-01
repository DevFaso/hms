package com.example.hms.service.impl;

import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.AdmissionOrderSetMapper;
import com.example.hms.model.Admission;
import com.example.hms.model.AdmissionOrderSet;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.AdmissionOrderSetRequestDTO;
import com.example.hms.payload.dto.AdmissionOrderSetResponseDTO;
import com.example.hms.payload.dto.orderset.ApplyOrderSetRequestDTO;
import com.example.hms.payload.dto.orderset.AppliedOrderSetSummaryDTO;
import com.example.hms.repository.AdmissionOrderSetRepository;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.AdmissionOrderSetService;
import com.example.hms.service.orderset.DispatchResult;
import com.example.hms.service.orderset.OrderSetApplicationContext;
import com.example.hms.service.orderset.OrderSetItemDispatcher;
import com.example.hms.service.orderset.OrderSetItemPrnRules;
import com.example.hms.service.orderset.OrderSetItemQuantityRules;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class AdmissionOrderSetServiceImpl implements AdmissionOrderSetService {
    private static final String DEPARTMENT_NOT_FOUND_KEY = "department.notFound";
    private static final String STAFF_NOT_FOUND_KEY = "staff.notFound";


    private static final Logger logger = LoggerFactory.getLogger(AdmissionOrderSetServiceImpl.class);


    private final AdmissionOrderSetRepository orderSetRepository;
    private final AdmissionRepository admissionRepository;
    private final com.example.hms.repository.PatientRepository patientRepository;
    private final jakarta.persistence.EntityManager entityManager;
    private final HospitalRepository hospitalRepository;
    private final DepartmentRepository departmentRepository;
    private final StaffRepository staffRepository;
    private final AdmissionOrderSetMapper mapper;
    private final OrderSetItemDispatcher dispatcher;
    private final OrderSetItemQuantityRules quantityRules;

    public AdmissionOrderSetServiceImpl(
        AdmissionOrderSetRepository orderSetRepository,
        AdmissionRepository admissionRepository,
        com.example.hms.repository.PatientRepository patientRepository,
        jakarta.persistence.EntityManager entityManager,
        HospitalRepository hospitalRepository,
        DepartmentRepository departmentRepository,
        StaffRepository staffRepository,
        AdmissionOrderSetMapper mapper,
        OrderSetItemDispatcher dispatcher,
        OrderSetItemQuantityRules quantityRules
    ) {
        this.orderSetRepository = orderSetRepository;
        this.admissionRepository = admissionRepository;
        this.patientRepository = patientRepository;
        this.entityManager = entityManager;
        this.hospitalRepository = hospitalRepository;
        this.departmentRepository = departmentRepository;
        this.staffRepository = staffRepository;
        this.mapper = mapper;
        this.dispatcher = dispatcher;
        this.quantityRules = quantityRules;
    }

    @Override
    @Transactional(readOnly = true)
    public Page<AdmissionOrderSetResponseDTO> list(UUID hospitalId, String search, Pageable pageable) {
        List<AdmissionOrderSet> rows = (search == null || search.isBlank())
            ? orderSetRepository.findByHospitalIdAndActiveOrderByNameAsc(hospitalId, true)
            : orderSetRepository.searchByName(hospitalId, search.trim());
        // The repo doesn't expose a Page-returning variant; slice in-memory to keep the
        // controller contract consistent. Hospital-scope already bounds the result set.
        int from = (int) Math.min(pageable.getOffset(), rows.size());
        int to = (int) Math.min(from + (long) pageable.getPageSize(), rows.size());
        List<AdmissionOrderSetResponseDTO> page = rows.subList(from, to).stream()
            .map(mapper::toDto)
            .toList();
        return new PageImpl<>(page, pageable, rows.size());
    }

    @Override
    @Transactional(readOnly = true)
    public AdmissionOrderSetResponseDTO getById(UUID id) {
        return mapper.toDto(loadOrderSet(id));
    }

    @Override
    @Transactional(readOnly = true)
    public List<AdmissionOrderSetResponseDTO> getVersionHistory(UUID id) {
        return orderSetRepository.findVersionChain(id).stream()
            .map(mapper::toDto)
            .toList();
    }

    @Override
    @Transactional
    public AdmissionOrderSetResponseDTO create(AdmissionOrderSetRequestDTO request) {
        Hospital hospital = hospitalRepository.findClinicalById(request.getHospitalId())
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", request.getHospitalId()));
        // QA r5 tenancy sweep: an order set is created at the caller's acting hospital; the body's id is a claim.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(hospital, "hospital.notFound", request.getHospitalId());
        Department department = request.getDepartmentId() == null ? null
            : departmentRepository.findById(request.getDepartmentId())
                .orElseThrow(() -> new ResourceNotFoundException(DEPARTMENT_NOT_FOUND_KEY, request.getDepartmentId()));
            if (department != null) {
                com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(department.getHospital(), DEPARTMENT_NOT_FOUND_KEY, request.getDepartmentId());
            }
        Staff createdBy = staffRepository.findById(request.getCreatedByStaffId())
            .orElseThrow(() -> new ResourceNotFoundException(STAFF_NOT_FOUND_KEY, request.getCreatedByStaffId()));
        // QA D1382 / D1378: an as-needed medication item names its interval at save.
        OrderSetItemPrnRules.requireValid(request.getOrderItems());
        // QA D1396: a controlled drug states its quantity at save, or it could never be applied.
        quantityRules.requireValid(request.getOrderItems(), hospital.getId());

        AdmissionOrderSet entity = new AdmissionOrderSet();
        entity.setName(request.getName());
        entity.setDescription(request.getDescription());
        entity.setAdmissionType(request.getAdmissionType());
        entity.setDepartment(department);
        entity.setHospital(hospital);
        entity.setOrderItems(request.getOrderItems() == null ? new ArrayList<>() : request.getOrderItems());
        entity.setClinicalGuidelines(request.getClinicalGuidelines());
        entity.setActive(request.getActive() == null || request.getActive());
        entity.setVersion(1);
        entity.setCreatedBy(createdBy);
        entity.setLastModifiedBy(createdBy);
        return mapper.toDto(orderSetRepository.save(entity));
    }

    @Override
    @Transactional
    public AdmissionOrderSetResponseDTO update(UUID id, AdmissionOrderSetRequestDTO request) {
        AdmissionOrderSet parent = loadOrderSet(id);
        // Reject cross-hospital edits: AdmissionOrderSetRequestDTO.hospitalId
        // is @NotNull, so consumers send it on every PUT. Silently reusing
        // parent.hospital (as the original code did) would let a misrouted
        // request mutate another hospital's template; better to fail loudly.
        UUID parentHospitalId = parent.getHospital() != null ? parent.getHospital().getId() : null;
        if (request.getHospitalId() != null && parentHospitalId != null
            && !request.getHospitalId().equals(parentHospitalId)) {
            throw new IllegalArgumentException(
                "Order set " + id + " belongs to hospital " + parentHospitalId
                    + " but request targets " + request.getHospitalId());
        }
        Staff modifiedBy = staffRepository.findById(request.getCreatedByStaffId())
            .orElseThrow(() -> new ResourceNotFoundException(STAFF_NOT_FOUND_KEY, request.getCreatedByStaffId()));
        // QA D1382 / D1378: every new version is held to the item rule too.
        OrderSetItemPrnRules.requireValid(request.getOrderItems());
        quantityRules.requireValid(request.getOrderItems(), parentHospitalId);
        Department department = request.getDepartmentId() == null ? null
            : departmentRepository.findById(request.getDepartmentId())
                .orElseThrow(() -> new ResourceNotFoundException(DEPARTMENT_NOT_FOUND_KEY, request.getDepartmentId()));
            if (department != null) {
                com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(department.getHospital(), DEPARTMENT_NOT_FOUND_KEY, request.getDepartmentId());
            }

        // Freeze the parent: keep the row but flip active off so the picker
        // only surfaces the head of the version chain.
        parent.setActive(false);
        parent.setLastModifiedBy(modifiedBy);
        orderSetRepository.save(parent);

        AdmissionOrderSet next = new AdmissionOrderSet();
        next.setName(request.getName());
        next.setDescription(request.getDescription());
        next.setAdmissionType(request.getAdmissionType());
        next.setDepartment(department);
        next.setHospital(parent.getHospital());
        next.setOrderItems(request.getOrderItems() == null ? new ArrayList<>() : request.getOrderItems());
        next.setClinicalGuidelines(request.getClinicalGuidelines());
        next.setActive(true);
        next.setVersion(parent.getVersion() + 1);
        next.setParentOrderSet(parent);
        next.setCreatedBy(parent.getCreatedBy());
        next.setLastModifiedBy(modifiedBy);
        return mapper.toDto(orderSetRepository.save(next));
    }

    @Override
    @Transactional
    public AdmissionOrderSetResponseDTO deactivate(UUID id, String reason, UUID actingStaffId) {
        AdmissionOrderSet entity = loadOrderSet(id);
        // QA D1226 class (round 24): who deactivated it is the session, never a
        // staff id the client names (any staff of any hospital was accepted).
        // The parameter is kept for old clients and ignored.
        Staff actor = com.example.hms.security.CallerIdentity.resolveActor(staffRepository, null,
            com.example.hms.security.CallerIdentity.hospitalIdOf(entity.getHospital()));
        entity.deactivate(reason, actor);
        return mapper.toDto(orderSetRepository.save(entity));
    }

    @Override
    @Transactional
    public AppliedOrderSetSummaryDTO applyToAdmission(
        UUID admissionId,
        UUID orderSetId,
        ApplyOrderSetRequestDTO request,
        Locale locale
    ) {
        AdmissionOrderSet orderSet = loadOrderSet(orderSetId);
        if (Boolean.FALSE.equals(orderSet.getActive())) {
            throw new IllegalStateException("Order set " + orderSetId + " is deactivated and cannot be applied");
        }

        Admission admission = admissionRepository.findById(admissionId)
            .orElseThrow(() -> new ResourceNotFoundException("admission.notFound", admissionId));
        // QA r5 tenancy sweep: a write loads under the tenant guard.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(admission.getHospital(), "admission.notFound", admissionId);
        // QA D1428: a closed stay takes no new orders.
        admission.requireOpen();

        UUID hospitalId = admission.getHospital().getId();
        Staff actor = com.example.hms.security.CallerIdentity.resolveActor(
            staffRepository, request.orderingStaffId(), hospitalId);
        if (actor == null) {
            throw new ResourceNotFoundException(STAFF_NOT_FOUND_KEY, request.orderingStaffId());
        }
        com.example.hms.service.support.ActivePractitionerGuard.require(actor, "orderingStaffId");
        UUID assignmentId = resolveOrderingAssignmentId(actor, hospitalId);

        // Lock before dispatch can touch a visit. Re-read the JSON list after any previous writer commits.
        if (admission.getPatient() != null) {
            patientRepository.lockByIdUnscoped(admission.getPatient().getId());
        }
        String current = admissionRepository.lockStatusById(admissionId)
            .orElseThrow(() -> new ResourceNotFoundException("admission.notFound", admissionId));
        if (com.example.hms.enums.AdmissionStatus.OPEN.stream().noneMatch(status -> status.name().equals(current))) {
            throw new com.example.hms.exception.ConflictException("admission.closed.readOnly");
        }
        entityManager.refresh(admission);
        admission.requireOpen();

        OrderSetApplicationContext ctx = new OrderSetApplicationContext(
            orderSet.getId(),
            orderSet.getName(),
            orderSet.getDescription(),
            admission.getId(),
            admission.getPatient() != null ? admission.getPatient().getId() : null,
            admission.getHospital() != null ? admission.getHospital().getId() : null,
            request.encounterId(),
            actor.getId(),
            assignmentId,
            admission.getPrimaryDiagnosisCode(),
            request.forceOverride(),
            request.overrideReason()
        );

        List<UUID> prescriptionIds = new ArrayList<>();
        List<UUID> labOrderIds = new ArrayList<>();
        List<UUID> imagingOrderIds = new ArrayList<>();
        var advisories = new ArrayList<com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard>();
        int skipped = 0;
        List<Map<String, Object>> instructions = new ArrayList<>();

        List<Map<String, Object>> items = orderSet.getOrderItems() == null
            ? List.of() : orderSet.getOrderItems();
        // QA D1382 / D1378 / D1396: a set saved before the item rules is refused
        // by name before any order is created, never applied with an item skipped.
        OrderSetItemPrnRules.requireValidToApply(items);
        quantityRules.requireValid(items, ctx.hospitalId());
        for (Map<String, Object> item : items) {
            // CdsCriticalBlockException propagates and rolls back the whole
            // transaction; non-blocking advisories are accumulated.
            DispatchResult result = dispatcher.dispatch(item, ctx, locale);
            switch (result.type()) {
                case MEDICATION -> prescriptionIds.add(result.createdId());
                case LAB        -> labOrderIds.add(result.createdId());
                case IMAGING    -> imagingOrderIds.add(result.createdId());
                case INSTRUCTION -> {
                    Map<String, Object> instruction = careInstruction(item);
                    instruction.put("sourceOrderSetId", orderSet.getId().toString());
                    instruction.put("sourceOrderSetVersion", orderSet.getVersion());
                    instruction.put("orderingStaffId", actor.getId());
                    instructions.add(instruction);
                }
                case SKIPPED    -> { skipped++;
                    logger.debug("orderset {} skipped item: {}", orderSet.getId(), result.skipReason());
                }
            }
            if (!result.cdsAdvisories().isEmpty()) advisories.addAll(result.cdsAdvisories());
        }

        if (!instructions.isEmpty()) {
            List<Map<String, Object>> orders = new ArrayList<>();
            if (admission.getCustomOrders() != null) orders.addAll(admission.getCustomOrders());
            orders.addAll(instructions);
            admission.setCustomOrders(orders);
        }
        admission.applyOrderSet(orderSet);
        admissionRepository.save(admission);

        return new AppliedOrderSetSummaryDTO(
            orderSet.getId(),
            orderSet.getName(),
            orderSet.getVersion(),
            admission.getId(),
            request.encounterId(),
            List.copyOf(prescriptionIds),
            List.copyOf(labOrderIds),
            List.copyOf(imagingOrderIds),
            instructions.size(),
            skipped,
            List.copyOf(advisories)
        );
    }

    private static Map<String, Object> careInstruction(Map<String, Object> item) {
        String type = item.get("orderType").toString().trim().toUpperCase(Locale.ROOT);
        List<String> fields = switch (type) {
            case OrderSetItemDispatcher.TYPE_DIET -> List.of("dietType", "restrictions", "notes");
            case OrderSetItemDispatcher.TYPE_ACTIVITY -> List.of("activityLevel", "notes");
            case OrderSetItemDispatcher.TYPE_MONITORING -> List.of("monitoringType", "notes");
            default -> throw new com.example.hms.exception.FieldBusinessException(
                "orderItems", "admissionOrderSet.item.invalidInstructionType");
        };
        Map<String, Object> instruction = new java.util.LinkedHashMap<>();
        instruction.put("orderType", type);
        for (String field : fields) {
            if (item.containsKey(field)) instruction.put(field, item.get(field));
        }
        return instruction;
    }

    private AdmissionOrderSet loadOrderSet(UUID id) {
        AdmissionOrderSet orderSet = orderSetRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("orderSet.notFound", id));
        // QA r5 tenancy sweep: another hospital's order set answers as unknown.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(
            orderSet.getHospital(), "orderSet.notFound", id);
        return orderSet;
    }

    /**
     * Look up the ordering staff's active hospital assignment for the
     * apply target. Returns null when the staff entity has no resolvable
     * user / no active assignment at the hospital — the dispatcher then
     * skips LAB items cleanly rather than NPE-ing inside LabOrderService.
     */
    private UUID resolveOrderingAssignmentId(Staff actor, UUID hospitalId) {
        return java.util.Optional.ofNullable(actor.getAssignment())
            .filter(a -> a.getHospital() != null && hospitalId.equals(a.getHospital().getId()))
            .map(com.example.hms.model.UserRoleHospitalAssignment::getId)
            .orElse(null);
    }
}
