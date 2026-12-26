package com.example.hms.mapper;


import com.example.hms.model.Appointment;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AppointmentRequestDTO;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.payload.dto.AppointmentToReassignDTO;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Component
public class AppointmentMapper {

    public AppointmentResponseDTO toAppointmentResponseDTO(Appointment appointment) {
    if (appointment == null) return null;

    AppointmentResponseDTO dto = new AppointmentResponseDTO();
        dto.setId(appointment.getId());
        dto.setAppointmentDate(appointment.getAppointmentDate());
        dto.setStartTime(appointment.getStartTime());
        dto.setEndTime(appointment.getEndTime());
        dto.setStatus(appointment.getStatus());
        dto.setReason(appointment.getReason());
        dto.setNotes(appointment.getNotes());
        dto.setStatusReason(appointment.getStatusReason());
        dto.setOverbookReason(appointment.getOverbookReason());
        // R112-11: « À réaffecter » holds only while the practitioner cannot take the visit at its hospital; once they
        // serve there again (reactivated, by whichever route) or another practitioner took it, the flag reads clear.
        boolean stillToReassign = appointment.isNeedsReassignment()
            && !com.example.hms.service.support.ActivePractitionerGuard.servesAt(
                appointment.getStaff(), appointment.getHospital());
        dto.setNeedsReassignment(stillToReassign);
        dto.setReassignmentFlaggedAt(stillToReassign ? appointment.getReassignmentFlaggedAt() : null);
        dto.setCheckedInAt(appointment.getCheckedInAt());
        dto.setPreCheckedIn(appointment.getPreCheckedIn());
        dto.setPreCheckinTimestamp(appointment.getPreCheckinTimestamp());
        dto.setCreatedAt(appointment.getCreatedAt());
        dto.setUpdatedAt(appointment.getUpdatedAt());

        if (appointment.getDepartment() != null) {
            dto.setDepartmentId(appointment.getDepartment().getId());
            dto.setDepartmentName(appointment.getDepartment().getName());
        }

        Patient patient = appointment.getPatient();
        if (patient != null) {
            dto.setPatientId(patient.getId());
            // QA D1036: the whole name, middle name included.
            dto.setPatientName(patient.getFullName());

            if (patient.getUser() != null) {
                dto.setPatientEmail(patient.getUser().getEmail());
                dto.setPatientPhone(patient.getUser().getPhoneNumber());
            }
        }

        Staff staff = appointment.getStaff();
        if (staff != null) {
            dto.setStaffId(staff.getId());
            if (staff.getUser() != null) {
                dto.setStaffUserId(staff.getUser().getId());
                dto.setStaffName(getFullName(staff.getUser().getFirstName(), staff.getUser().getLastName()));
                dto.setStaffEmail(staff.getUser().getEmail());
            }
        }

        Hospital hospital = appointment.getHospital();
        if (hospital != null) {
            dto.setHospitalId(hospital.getId());
            dto.setHospitalName(hospital.getName());

            String fullAddress = Stream.of(
                    hospital.getAddress(),
                    hospital.getCity(),
                    hospital.getState(),
                    hospital.getZipCode(),
                    hospital.getCountry(),
                    hospital.getProvince(),
                    hospital.getRegion(),
                    hospital.getSector(),
                    hospital.getPoBox()
            )
            .filter(Objects::nonNull)
            .filter(s -> !s.isBlank())
            .collect(Collectors.joining(", "));

            dto.setHospitalAddress(fullAddress.isEmpty() ? null : fullAddress);
        }

        User createdBy = appointment.getCreatedBy();
        if (createdBy != null) {
            dto.setCreatedById(createdBy.getId());
            dto.setCreatedByName(getFullName(createdBy.getFirstName(), createdBy.getLastName()));
        }

        return dto;
    }

    /**
     * R111-P3-01, review of #1732 (privacy): the « à réaffecter » row carries only what reception needs, never the
     * visit's notes, reasons or anyone's contact details.
     */
    public AppointmentToReassignDTO toReassignRow(Appointment appointment) {
        if (appointment == null) return null;
        AppointmentToReassignDTO row = new AppointmentToReassignDTO();
        row.setId(appointment.getId());
        row.setAppointmentDate(appointment.getAppointmentDate());
        row.setStartTime(appointment.getStartTime());
        row.setEndTime(appointment.getEndTime());
        row.setStatus(appointment.getStatus());
        row.setNeedsReassignment(appointment.isNeedsReassignment());
        if (appointment.getPatient() != null) {
            row.setPatientName(appointment.getPatient().getFullName());
        }
        Staff staff = appointment.getStaff();
        if (staff != null) {
            row.setStaffId(staff.getId());
            if (staff.getUser() != null) {
                row.setStaffName(getFullName(staff.getUser().getFirstName(), staff.getUser().getLastName()));
            }
        }
        if (appointment.getDepartment() != null) {
            row.setDepartmentName(appointment.getDepartment().getName());
        }
        return row;
    }

    public Appointment toAppointment(
            AppointmentRequestDTO dto,
            Patient patient,
            Staff staff,
            Hospital hospital,
            // Treatment removed
            UserRoleHospitalAssignment resolvedAssignment,
            User createdBy
    ) {
    return Appointment.builder()
        .appointmentDate(dto.getAppointmentDate())
        .startTime(dto.getStartTime())
        .endTime(dto.getEndTime())
        .status(dto.getStatus())
        .reason(dto.getReason())
        .notes(dto.getNotes())
        .patient(patient)
        .staff(staff)
        .hospital(hospital)
        .assignment(resolvedAssignment)
        .createdBy(createdBy)
        .build();
    }

    public void updateAppointmentFromDto(
        AppointmentRequestDTO dto,
        Appointment appointment,
        Patient patient,
        Staff staff,
        Hospital hospital
    ) {
        if (dto == null || appointment == null) return;

        appointment.setAppointmentDate(dto.getAppointmentDate());
        appointment.setStartTime(dto.getStartTime());
        appointment.setEndTime(dto.getEndTime());
        // QA D1018: an edit that sends no status keeps the current one; a
        // null used to be written over it (NOT NULL column).
        if (dto.getStatus() != null) appointment.setStatus(dto.getStatus());
        appointment.setReason(dto.getReason());
        appointment.setNotes(dto.getNotes());

        if (patient != null) appointment.setPatient(patient);
        if (staff != null) appointment.setStaff(staff);
        if (hospital != null) appointment.setHospital(hospital);
    }

    private String getFullName(String first, String last) {
        return ((first != null ? first : "") + " " + (last != null ? last : "")).trim();
    }
}
