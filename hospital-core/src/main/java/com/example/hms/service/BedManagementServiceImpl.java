package com.example.hms.service;

import com.example.hms.enums.BedStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Bed;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Ward;
import com.example.hms.payload.dto.bed.BedRequestDTO;
import com.example.hms.payload.dto.bed.BedResponseDTO;
import com.example.hms.payload.dto.bed.BedStatusUpdateRequestDTO;
import com.example.hms.payload.dto.bed.WardRequestDTO;
import com.example.hms.payload.dto.bed.WardResponseDTO;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.BedRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.TransferOrderRepository;
import com.example.hms.repository.WardRepository;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Ward/bed CRUD with the house tenant idiom:
 * {@code RoleValidator.requireActiveHospitalId()} (null = super-admin
 * unscoped, honors the X-Hospital-Id pin). Cross-tenant reads surface as
 * {@link ResourceNotFoundException} (404, no existence leak); writes always
 * require a concrete hospital scope.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class BedManagementServiceImpl implements BedManagementService {
    private static final String WARD_NOT_FOUND_KEY = "ward.notFound";
    private static final String BED_NOT_FOUND_KEY = "bed.notFound";



    private final WardRepository wardRepository;
    private final BedRepository bedRepository;
    private final DepartmentRepository departmentRepository;
    private final HospitalRepository hospitalRepository;
    private final AdmissionRepository admissionRepository;
    private final TransferOrderRepository transferOrderRepository;
    private final com.example.hms.repository.AdmissionBedStayRepository bedStayRepository;
    private final RoleValidator roleValidator;
    private final com.example.hms.repository.PatientRepository patientRepository;

    /* ═══════════════════════ Wards ═══════════════════════ */

    @Override
    public List<WardResponseDTO> getWards(boolean includeInactive) {
        UUID scope = roleValidator.requireActiveHospitalId();
        List<Ward> wards = scope == null
            ? wardRepository.findAll()
            : wardRepository.findByHospital_Id(scope);
        Map<UUID, Map<BedStatus, Long>> counts = bedCountsByWard(scope);
        return wards.stream()
            .filter(w -> includeInactive || w.isActive())
            .map(w -> toWardDto(w, counts.getOrDefault(w.getId(), Map.of())))
            .toList();
    }

    @Override
    @Transactional
    public WardResponseDTO createWard(WardRequestDTO request) {
        UUID hospitalId = requireWriteScope();
        Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", hospitalId));

        String code = request.getCode().trim();
        if (wardRepository.existsByHospital_IdAndCodeIgnoreCase(hospitalId, code)) {
            throw new com.example.hms.exception.FieldBusinessException("code", "ward.code.duplicate", code);
        }

        Ward ward = Ward.builder()
            .hospital(hospital)
            .name(request.getName().trim())
            .code(code)
            .wardType(request.getWardType())
            .floor(request.getFloor())
            .description(request.getDescription())
            .department(resolveDepartment(request.getDepartmentId(), hospitalId))
            .build();
        if (request.getActive() != null) {
            ward.setActive(request.getActive());
        }
        return toWardDto(wardRepository.save(ward), Map.of());
    }

    @Override
    @Transactional
    public WardResponseDTO updateWard(UUID wardId, WardRequestDTO request) {
        UUID hospitalId = requireWriteScope();
        Ward ward = wardRepository.findByIdAndHospital_Id(wardId, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(WARD_NOT_FOUND_KEY, wardId));

        String code = request.getCode().trim();
        if (wardRepository.existsByHospital_IdAndCodeIgnoreCaseAndIdNot(hospitalId, code, wardId)) {
            throw new com.example.hms.exception.FieldBusinessException("code", "ward.code.duplicate", code);
        }

        ward.setName(request.getName().trim());
        ward.setCode(code);
        ward.setWardType(request.getWardType());
        ward.setFloor(request.getFloor());
        ward.setDescription(request.getDescription());
        ward.setDepartment(resolveDepartment(request.getDepartmentId(), hospitalId));
        if (request.getActive() != null) {
            ward.setActive(request.getActive());
        }
        Ward saved = wardRepository.save(ward);
        return toWardDto(saved, countStatuses(bedRepository.findByWard_IdAndActiveTrue(saved.getId())));
    }

    @Override
    @Transactional
    public void deleteWard(UUID wardId) {
        UUID hospitalId = requireWriteScope();
        Ward ward = wardRepository.findByIdAndHospital_Id(wardId, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(WARD_NOT_FOUND_KEY, wardId));
        if (!bedRepository.findByWard_Id(wardId).isEmpty()) {
            throw new BusinessException("ward.delete.hasBeds", ward.getCode());
        }
        // QA D601: a transfer from or to this ward keeps it in the patient's
        // movement history; deactivate the ward instead.
        if (transferOrderRepository.existsByFromWard_IdOrToWard_Id(wardId, wardId)) {
            throw new BusinessException("ward.delete.inUse", ward.getCode());
        }
        wardRepository.delete(ward);
    }

    /* ═══════════════════════ Beds ═══════════════════════ */

    @Override
    public List<BedResponseDTO> getBedsByWard(UUID wardId) {
        Ward ward = loadWardReadScoped(wardId);
        return bedRepository.findByWard_IdOrderByBedNumberAsc(ward.getId()).stream()
            .map(this::toBedDto)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<BedResponseDTO> getAvailableBeds() {
        return availableBeds(null);
    }

    @Override
    @Transactional(readOnly = true)
    public List<BedResponseDTO> getAvailableBeds(UUID patientId) {
        return availableBeds(patientId);
    }

    /** Shared body of both overloads, so neither calls a transactional method through 'this'. */
    private List<BedResponseDTO> availableBeds(UUID patientId) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            throw new BusinessException("bed.hospitalContextRequired");
        }
        // The tenant-scoped finder: a patient this hospital does not know
        // narrows nothing (and the assignment itself refuses them).
        com.example.hms.model.Patient patient = patientId == null ? null
            : patientRepository.findById(patientId).orElse(null);
        return bedRepository
            .findByWard_Hospital_IdAndStatusAndActiveTrueOrderByBedNumberAsc(hospitalId, BedStatus.AVAILABLE)
            .stream()
            .filter(bed -> patient == null || fitsPatient(bed, patient))
            // Owner decision 2026-12-15: a baby under one year sees the neonatal and maternity cots first, then the
            // paediatric and emergency beds; the sort is stable, so each ward keeps its bed-number order.
            .sorted(BedAssignmentService.isInfant(patient)
                ? java.util.Comparator.comparingInt(BedAssignmentService::infantWardRank)
                : (a, b) -> 0)
            .map(this::toBedDto)
            .toList();
    }

    private static boolean fitsPatient(Bed bed, com.example.hms.model.Patient patient) {
        try {
            BedAssignmentService.requireWardFitsPatient(bed, patient);
            return true;
        } catch (BusinessException refused) {
            return false;
        }
    }

    @Override
    @Transactional
    public BedResponseDTO createBed(UUID wardId, BedRequestDTO request) {
        UUID hospitalId = requireWriteScope();
        Ward ward = wardRepository.findByIdAndHospital_Id(wardId, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(WARD_NOT_FOUND_KEY, wardId));

        String bedNumber = request.getBedNumber().trim();
        if (bedRepository.existsByWard_IdAndBedNumberIgnoreCase(wardId, bedNumber)) {
            throw new com.example.hms.exception.FieldBusinessException("bedNumber", "bed.number.duplicate", bedNumber, ward.getCode());
        }

        Bed bed = Bed.builder()
            .ward(ward)
            .bedNumber(bedNumber)
            .bedType(request.getBedType())
            .floor(request.getFloor() != null ? request.getFloor() : ward.getFloor())
            .roomNumber(request.getRoomNumber())
            .notes(request.getNotes())
            .build();
        if (request.getActive() != null) {
            bed.setActive(request.getActive());
        }
        return toBedDto(bedRepository.save(bed));
    }

    @Override
    @Transactional
    public BedResponseDTO updateBed(UUID bedId, BedRequestDTO request) {
        UUID hospitalId = requireWriteScope();
        Bed bed = bedRepository.findByIdAndWard_Hospital_Id(bedId, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(BED_NOT_FOUND_KEY, bedId));

        String bedNumber = request.getBedNumber().trim();
        if (bedRepository.existsByWard_IdAndBedNumberIgnoreCaseAndIdNot(bed.getWard().getId(), bedNumber, bedId)) {
            throw new com.example.hms.exception.FieldBusinessException("bedNumber", "bed.number.duplicate", bedNumber,
                bed.getWard().getCode());
        }
        if (Boolean.FALSE.equals(request.getActive()) && bed.getStatus() == BedStatus.OCCUPIED) {
            throw new com.example.hms.exception.FieldBusinessException("active", "bed.occupied.cannotRetire");
        }

        bed.setBedNumber(bedNumber);
        bed.setBedType(request.getBedType());
        bed.setFloor(request.getFloor());
        bed.setRoomNumber(request.getRoomNumber());
        bed.setNotes(request.getNotes());
        if (request.getActive() != null) {
            bed.setActive(request.getActive());
        }
        return toBedDto(bedRepository.save(bed));
    }

    @Override
    @Transactional
    public BedResponseDTO updateBedStatus(UUID bedId, BedStatusUpdateRequestDTO request) {
        UUID hospitalId = requireWriteScope();
        Bed bed = bedRepository.findByIdAndWard_Hospital_Id(bedId, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(BED_NOT_FOUND_KEY, bedId));

        if (request.getStatus() == BedStatus.OCCUPIED) {
            throw new com.example.hms.exception.FieldBusinessException("status", "bed.occupied.manualStatus");
        }
        if (bed.getStatus() == BedStatus.OCCUPIED) {
            // QA D1366 class: the requested status is refused while the bed is occupied; named on it.
            throw new com.example.hms.exception.FieldBusinessException("status", "bed.occupied.unassignFirst");
        }
        bed.setStatus(request.getStatus());
        if (request.getNotes() != null) {
            bed.setNotes(request.getNotes());
        }
        return toBedDto(bedRepository.save(bed));
    }

    @Override
    @Transactional
    public void deleteBed(UUID bedId) {
        UUID hospitalId = requireWriteScope();
        Bed bed = bedRepository.findByIdAndWard_Hospital_Id(bedId, hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(BED_NOT_FOUND_KEY, bedId));
        if (bed.getStatus() == BedStatus.OCCUPIED) {
            throw new BusinessException("bed.occupied.cannotDelete");
        }
        // QA D601: a bed any admission or transfer ever used is part of the
        // chart (bed history), even once it is free again.
        // Review of #1672: after an unassignment the bed-stay history (V680) can be the only trace.
        if (admissionRepository.existsByBed_Id(bedId)
            || transferOrderRepository.existsByFromBed_IdOrToBed_Id(bedId, bedId)
            || bedStayRepository.existsByBedId(bedId)) {
            throw new BusinessException("bed.delete.inUse", bed.getBedNumber());
        }
        bedRepository.delete(bed);
    }

    /* ═══════════════════════ Helpers ═══════════════════════ */

    private UUID requireWriteScope() {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            throw new BusinessException("ward.hospitalContextRequired");
        }
        return hospitalId;
    }

    private Ward loadWardReadScoped(UUID wardId) {
        UUID scope = roleValidator.requireActiveHospitalId();
        return (scope == null
            ? wardRepository.findById(wardId)
            : wardRepository.findByIdAndHospital_Id(wardId, scope))
            .orElseThrow(() -> new ResourceNotFoundException(WARD_NOT_FOUND_KEY, wardId));
    }

    private Department resolveDepartment(UUID departmentId, UUID hospitalId) {
        if (departmentId == null) {
            return null;
        }
        Department department = departmentRepository.findById(departmentId)
            .orElseThrow(() -> new ResourceNotFoundException("department.notFound", departmentId));
        // ── Tenant isolation: a department from another hospital reads as not-found. ──
        if (department.getHospital() == null || !hospitalId.equals(department.getHospital().getId())) {
            throw new ResourceNotFoundException("department.notFound", departmentId);
        }
        return department;
    }

    private Map<UUID, Map<BedStatus, Long>> bedCountsByWard(UUID hospitalScope) {
        List<Object[]> rows = hospitalScope == null
            ? bedRepository.countAllGroupByWardIdAndStatus()
            : bedRepository.countByHospitalGroupByWardIdAndStatus(hospitalScope);
        Map<UUID, Map<BedStatus, Long>> counts = new HashMap<>();
        for (Object[] row : rows) {
            counts.computeIfAbsent((UUID) row[0], id -> new EnumMap<>(BedStatus.class))
                .put((BedStatus) row[1], (Long) row[2]);
        }
        return counts;
    }

    private Map<BedStatus, Long> countStatuses(List<Bed> beds) {
        Map<BedStatus, Long> counts = new EnumMap<>(BedStatus.class);
        for (Bed bed : beds) {
            counts.merge(bed.getStatus(), 1L, Long::sum);
        }
        return counts;
    }

    private WardResponseDTO toWardDto(Ward ward, Map<BedStatus, Long> counts) {
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        Department department = ward.getDepartment();
        return WardResponseDTO.builder()
            .id(ward.getId())
            .hospitalId(ward.getHospital() != null ? ward.getHospital().getId() : null)
            .name(ward.getName())
            .code(ward.getCode())
            .wardType(ward.getWardType() != null ? ward.getWardType().name() : null)
            .floor(ward.getFloor())
            .description(ward.getDescription())
            .departmentId(department != null ? department.getId() : null)
            .departmentName(department != null ? department.getName() : null)
            .active(ward.isActive())
            .totalBeds(total)
            .availableBeds(counts.getOrDefault(BedStatus.AVAILABLE, 0L))
            .occupiedBeds(counts.getOrDefault(BedStatus.OCCUPIED, 0L))
            .build();
    }

    private BedResponseDTO toBedDto(Bed bed) {
        Ward ward = bed.getWard();
        return BedResponseDTO.builder()
            .id(bed.getId())
            .wardId(ward != null ? ward.getId() : null)
            .wardName(ward != null ? ward.getName() : null)
            .wardCode(ward != null ? ward.getCode() : null)
            .wardType(ward != null && ward.getWardType() != null ? ward.getWardType().name() : null)
            .bedNumber(bed.getBedNumber())
            .label(BedAssignmentService.bedLabel(bed))
            .status(bed.getStatus() != null ? bed.getStatus().name() : null)
            .bedType(bed.getBedType())
            .floor(bed.getFloor())
            .roomNumber(bed.getRoomNumber())
            .notes(bed.getNotes())
            .active(bed.isActive())
            .build();
    }
}
