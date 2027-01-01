package com.example.hms.mapper;

import com.example.hms.enums.StaffLeaveCancellationKind;
import com.example.hms.model.Department;
import com.example.hms.model.Staff;
import com.example.hms.model.StaffLeaveRequest;
import com.example.hms.model.StaffShift;
import com.example.hms.model.User;
import com.example.hms.payload.dto.StaffLeaveResponseDTO;
import com.example.hms.payload.dto.StaffShiftResponseDTO;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalTime;

@Component
public class StaffSchedulingMapper {

    public StaffShiftResponseDTO toShiftDto(StaffShift shift) {
        Staff staff = shift.getStaff();
        Department department = shift.getDepartment();
        User scheduledBy = shift.getScheduledBy();
        User lastModified = shift.getLastModifiedBy();

        LocalTime startTime = shift.getStartTime();
        LocalTime endTime   = shift.getEndTime();

        // A shift that ends earlier (by clock time) than it starts spans midnight.
        // e.g. startTime=17:00, endTime=01:30  →  crossMidnight=true, shiftEndDate = shiftDate+1
        boolean crossMidnight = (startTime != null && endTime != null)
            && endTime.isBefore(startTime);
        LocalDate shiftEndDate = crossMidnight
            ? shift.getShiftDate().plusDays(1)
            : shift.getShiftDate();

        return new StaffShiftResponseDTO(
            shift.getId(),
            staff != null ? staff.getId() : null,
            staff != null ? staff.getFullName() : null,
            staff != null && staff.getJobTitle() != null ? staff.getJobTitle().name() : null,
            shift.getHospital() != null ? shift.getHospital().getId() : null,
            shift.getHospital() != null ? shift.getHospital().getName() : null,
            department != null ? department.getId() : null,
            department != null ? department.getName() : null,
            shift.getShiftDate(),
            startTime,
            endTime,
            crossMidnight,
            shiftEndDate,
            shift.getShiftType(),
            shift.getStatus(),
            shift.isPublished(),
            shift.getNotes(),
            shift.getCancellationReason(),
            scheduledBy != null ? scheduledBy.getId() : null,
            scheduledBy != null ? resolveDisplayName(scheduledBy) : null,
            lastModified != null ? lastModified.getId() : null,
            lastModified != null ? resolveDisplayName(lastModified) : null,
            shift.getStatusChangedAt(),
            shift.getCreatedAt(),
            shift.getUpdatedAt()
        );
    }

    /**
     * Finding SCH1: there is no way to map a leave without saying whether this reader may know why. With
     * {@code showsWhy} false the type is the neutral « Absence » and the reason and the manager's note are left out;
     * who is away, when, and whether cover is needed stay, since that is what a planning is for.
     */
    public StaffLeaveResponseDTO toLeaveDto(StaffLeaveRequest leave, boolean showsWhy, boolean canDecide,
                                            boolean canCancel, StaffLeaveCancellationKind cancellationKind) {
        Staff staff = leave.getStaff();
        Department department = leave.getDepartment();
        User requestedBy = leave.getRequestedBy();
        User reviewedBy = leave.getReviewedBy();

        return new StaffLeaveResponseDTO(
            leave.getId(),
            staff != null ? staff.getId() : null,
            staff != null ? staff.getFullName() : null,
            staff != null && staff.getJobTitle() != null ? staff.getJobTitle().name() : null,
            leave.getHospital() != null ? leave.getHospital().getId() : null,
            leave.getHospital() != null ? leave.getHospital().getName() : null,
            department != null ? department.getId() : null,
            department != null ? department.getName() : null,
            leaveTypeFor(leave, showsWhy),
            leave.getStatus(),
            leave.getStartDate(),
            leave.getEndDate(),
            leave.getStartTime(),
            leave.getEndTime(),
            leave.isRequiresCoverage(),
            showsWhy ? leave.getReason() : null,
            showsWhy ? leave.getManagerNote() : null,
            requestedBy != null ? requestedBy.getId() : null,
            requestedBy != null ? resolveDisplayName(requestedBy) : null,
            reviewedBy != null ? reviewedBy.getId() : null,
            reviewedBy != null ? resolveDisplayName(reviewedBy) : null,
            leave.getReviewedAt(),
            leave.getCreatedAt(),
            leave.getUpdatedAt(),
            canDecide,
            canCancel,
            cancellationKind
        );
    }

    private static String leaveTypeFor(StaffLeaveRequest leave, boolean showsWhy) {
        if (!showsWhy) {
            return StaffLeaveResponseDTO.NEUTRAL_LEAVE_TYPE;
        }
        return leave.getLeaveType() != null ? leave.getLeaveType().name() : null;
    }

    private String resolveDisplayName(User user) {
        if (user.getFirstName() == null && user.getLastName() == null) {
            return user.getEmail();
        }
        String first = user.getFirstName() != null ? user.getFirstName().trim() : "";
        String last = user.getLastName() != null ? user.getLastName().trim() : "";
        String full = (first + " " + last).trim();
        return full.isEmpty() ? user.getEmail() : full;
    }
}
