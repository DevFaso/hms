package com.example.hms.service;

import com.example.hms.exception.BusinessRuleException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.StaffAvailabilityMapper;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.StaffAvailability;
import com.example.hms.payload.dto.StaffAvailabilityRequestDTO;
import com.example.hms.payload.dto.StaffAvailabilityResponseDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.StaffAvailabilityRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.utility.DisplayDates;
import lombok.RequiredArgsConstructor;
import org.springframework.context.i18n.LocaleContextHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class StaffAvailabilityServiceImpl implements StaffAvailabilityService {

    private final StaffRepository staffRepository;
    private final HospitalRepository hospitalRepository;
    private final StaffAvailabilityRepository availabilityRepository;
    private final StaffAvailabilityMapper mapper;
    private final DepartmentRepository departmentRepository;
    private final com.example.hms.repository.StaffLeaveRequestRepository leaveRepository;
    /** The shifts behind a day record the rota wrote: where a night really ends (review of #1872). */
    private final com.example.hms.repository.StaffShiftRepository shiftRepository;

    /** A working day has its hours, the end after the start; a day off has none (Sonar S3776, round 30). */
    private static void requireWorkingHours(StaffAvailabilityRequestDTO dto) {
        // Sonar S5411 (round 31): never null (the record defaults it), compared without unboxing.
        if (Boolean.TRUE.equals(dto.dayOff())) {
            return;
        }
        if (dto.availableFrom() == null || dto.availableTo() == null) {
            throw new com.example.hms.exception.FieldBusinessException(
                dto.availableFrom() == null ? "availableFrom" : "availableTo", "availability.time.required");
        }
        if (!dto.availableTo().isAfter(dto.availableFrom())) {
            throw new com.example.hms.exception.FieldBusinessException("availableTo", "availability.time.range.invalid");
        }
    }

    @Override
    @Transactional
    public StaffAvailabilityResponseDTO create(StaffAvailabilityRequestDTO dto, Locale locale) {

        Hospital hospital = hospitalRepository.findClinicalById(dto.hospitalId())
            .orElseThrow(() -> new ResourceNotFoundException("hospital.not.found", dto.hospitalId()));

        Staff staff = staffRepository.findById(dto.staffId())
            .orElseThrow(() -> new ResourceNotFoundException("staff.not.found", dto.staffId()));

        if (!staff.getHospital().getId().equals(dto.hospitalId())) {
            throw BusinessRuleException.ofKey("staff.not.assigned",
                staff.getFullName() + " (" + dto.staffId() + ")", hospital.getName() + " (" + dto.hospitalId() + ")");
        }
        // QA r111 P3-01: checked after the hospital, and names the person, not an id.
        com.example.hms.service.support.ActivePractitionerGuard.require(staff, "staffId");

        Department department = departmentRepository.findById(dto.departmentId())
            .orElseThrow(() -> new ResourceNotFoundException("department.not.found", dto.departmentId()));

        if (!department.getHospital().getId().equals(hospital.getId())) {
            throw BusinessRuleException.ofKey("department.hospital.mismatch");
        }
        if (staff.getDepartment() == null) {
            throw BusinessRuleException.ofKey("staff.department.required");
        }
        if (!staff.getDepartment().getId().equals(department.getId())) {
            throw BusinessRuleException.ofKey("staff.department.mismatch");
        }

        // The day is taken when THIS hospital entered it: a day the record keeps from a hospital it left is that
        // hospital's, and does not stop this one entering its own (V791: unique per hospital, staff record and date).
        if (availabilityRepository.existsByStaff_IdAndHospital_IdAndDate(dto.staffId(), hospital.getId(), dto.date())) {
            throw BusinessRuleException.ofKey("availability.exists", DisplayDates.date(dto.date(), LocaleContextHolder.getLocale()));
        }

        requireWorkingHours(dto);

        if (dto.date().isBefore(LocalDate.now())) {
            throw BusinessRuleException.ofKey("availability.date.past");
        }

        StaffAvailability availability = mapper.toEntity(dto, staff, hospital);
        return mapper.toDto(availabilityRepository.save(availability));
    }

    @Override
    public boolean isStaffAvailableAtActingHospital(UUID staffId, LocalDateTime appointmentDateTime) {
        // Asked first, so a request with no hospital scope is answered the same whatever the id.
        UUID acting = com.example.hms.security.tenant.TenantOwnership.actingHospitalIdOrNullForGlobal();
        java.util.List<Object[]> served = staffRepository.findHospitalIdAndUserIdById(staffId);
        UUID servedHospitalId = served == null || served.isEmpty() ? null : (UUID) served.get(0)[0];
        if (servedHospitalId == null || (acting != null && !acting.equals(servedHospitalId))) {
            return false;
        }
        // Review of #1868: the hospital just checked is the one the leave is read at. It is not read a second
        // time, so a record moved to another hospital meanwhile is never answered with that hospital's leave.
        return staffRepository.existsByIdAndActiveTrue(staffId)
            && availableAt(staffId, servedHospitalId, appointmentDateTime);
    }

    @Override
    public boolean isStaffAvailable(UUID staffId, LocalDateTime appointmentDateTime) {
        if (!staffRepository.existsByIdAndActiveTrue(staffId)) {
            log.warn("Staff not found or inactive: {}", staffId);
            return false;
        }
        // The hospital the record serves, read as a pair of ids: no staff row is loaded for a yes or a no.
        java.util.List<Object[]> served = leaveRepository == null ? null
            : staffRepository.findHospitalIdAndUserIdById(staffId);
        return availableAt(staffId, served == null || served.isEmpty() ? null : (UUID) served.get(0)[0],
            appointmentDateTime);
    }

    /**
     * Whether an active staff record of {@code servedHospitalId} is available at that time: outside their approved
     * leave there, and inside the day's hours when the day has a record.
     *
     * <p>Approved leave is time off like a day off: nobody is available inside it, whoever asks (the desk, a
     * patient, an off-slot or overbooked booking, a move). Read as the slot inventory reads it
     * ({@link com.example.hms.service.support.ApprovedLeave}): APPROVED only, a part-day leave holds its hours
     * only, and a leave acts at the hospital it was asked at.
     */
    private boolean availableAt(UUID staffId, UUID servedHospitalId, LocalDateTime appointmentDateTime) {
        LocalDate date = appointmentDateTime.toLocalDate();
        LocalTime time = appointmentDateTime.toLocalTime();
        if (com.example.hms.service.support.ApprovedLeave.covers(
                com.example.hms.service.support.ApprovedLeave.touching(leaveRepository, staffId, servedHospitalId,
                    date, date),
                appointmentDateTime, appointmentDateTime.plusMinutes(1))) {
            log.info("Staff {} is on approved leave on {} at {}", staffId, date, time);
            return false;
        }

        // A day record is the hospital's own, like a leave: one kept from another hospital (the record keeps its
        // id when it moves) neither closes nor describes a day here, and the day this hospital entered is the one
        // read, whatever the other one holds for the same date.
        return availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, servedHospitalId, date)
            .map(a -> {
                log.info("Checking staff availability: staffId={}, date={}, time={}, availableFrom={}, availableTo={}, dayOff={}",
                    staffId, date, time, a.getAvailableFrom(), a.getAvailableTo(), a.isDayOff());
                if (a.isDayOff()) {
                    log.info("Staff {} is on day off on {}", staffId, date);
                    return false;
                }
                if (a.getAvailableFrom() == null || a.getAvailableTo() == null) {
                    log.warn("Staff {} has invalid availability times on {}: availableFrom={}, availableTo={}",
                        staffId, date, a.getAvailableFrom(), a.getAvailableTo());
                    return false;
                }
                // Review of #1869 (Rex): hours that end at or before they start run past midnight (the day a night
                // shift writes, 22:00-06:00). Compared as two clock times, no time of the day was ever inside
                // them and the whole day was refused. On their date they hold from their start; the hours after
                // midnight fall on the next date, so a time before this date's hours start is still inside the
                // night that began the day before.
                boolean ok = time.isBefore(a.getAvailableFrom())
                    ? insideTheNightBefore(staffId, servedHospitalId, date, time)
                    : runsPastMidnight(a) || !time.isAfter(a.getAvailableTo());
                if (!ok) {
                    log.info("Staff {} not available at {} (available {}-{})",
                        staffId, time, a.getAvailableFrom(), a.getAvailableTo());
                } else {
                    log.info("Staff {} is available at {} (available {}-{})",
                        staffId, time, a.getAvailableFrom(), a.getAvailableTo());
                }
                return ok;
            })
            .orElseGet(() -> {
                log.info("No availability record found for staff {} on {} — treating as available (open schedule)", staffId, date);
                return true;
            });
    }

    /** Hours that end at or before they start: they run into the next date. */
    private static boolean runsPastMidnight(StaffAvailability day) {
        return !day.getAvailableTo().isAfter(day.getAvailableFrom());
    }

    /** Whether {@code time} of {@code date} is inside hours this hospital entered for the day before, past midnight. */
    private boolean insideTheNightBefore(UUID staffId, UUID servedHospitalId, LocalDate date, LocalTime time) {
        return availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, servedHospitalId, date.minusDays(1))
            .filter(before -> !before.isDayOff() && before.getAvailableFrom() != null
                && before.getAvailableTo() != null)
            // Review of #1872 (Rex): hours the rota wrote for the day's shifts are two clock times, less than 24
            // hours: with 06:00-14:00 and 20:00-10:00 they cannot say "until 10:00 the next day". The night's end
            // is read from the shifts themselves, so the morning after is inside it up to its real end.
            .map(before -> before.isWrittenForShift() && shiftRepository != null
                ? com.example.hms.service.support.ShiftDayRecord.nightReaches(shiftRepository, staffId,
                    servedHospitalId, date.minusDays(1), date.atTime(time))
                : runsPastMidnight(before) && !time.isAfter(before.getAvailableTo()))
            .orElse(false);
    }

}
