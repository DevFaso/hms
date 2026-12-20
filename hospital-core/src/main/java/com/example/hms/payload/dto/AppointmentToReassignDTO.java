package com.example.hms.payload.dto;

import com.example.hms.enums.AppointmentStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

/**
 * R111-P3-01, review of #1732 (privacy): one row of reception's « à réaffecter » list. Only what the desk needs
 * to find and open the visit: no clinical notes, status or overbook reasons, contact details or hospital address.
 * {@code AppointmentReassignListTest} fails if a field is added here.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AppointmentToReassignDTO {
    private UUID id;
    private LocalDate appointmentDate;
    private LocalTime startTime;
    private LocalTime endTime;
    private AppointmentStatus status;
    private String patientName;
    private UUID staffId;
    private String staffName;
    private String departmentName;
    private boolean needsReassignment;
}
