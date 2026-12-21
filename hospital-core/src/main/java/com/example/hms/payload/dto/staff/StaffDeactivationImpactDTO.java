package com.example.hms.payload.dto.staff;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

/**
 * QA r111 P3-01: what deactivating a staff member does to their future work, shown before the admin confirms and
 * returned again once it is done. Privacy: an appointment is listed by its date, time, status and department,
 * never by the patient's name: the admin decides about the practitioner, reception sees the patients.
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StaffDeactivationImpactDTO {

    private int futureAppointments;
    private int activeTemplates;
    private int openSlots;
    private List<AppointmentItem> appointments;
    private List<TemplateItem> templates;
    private LocalDate firstOpenSlot;
    private LocalDate lastOpenSlot;
    /** QA r112 R112-03: scheduled shifts still to come, cancelled by the deactivation. */
    private int futureShifts;
    private List<ShiftItem> shifts;

    @Getter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ShiftItem {
        private String id;
        private LocalDate date;
        private LocalTime startTime;
        private LocalTime endTime;
        private String departmentName;
    }

    @Getter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AppointmentItem {
        private String id;
        private LocalDate date;
        private LocalTime startTime;
        private String status;
        private String departmentName;
    }

    @Getter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TemplateItem {
        private String id;
        private int dayOfWeek;
        private LocalTime startTime;
        private LocalTime endTime;
        private String visitTypeName;
        private LocalDate effectiveFrom;
        private LocalDate effectiveTo;
    }

    /** When the deactivation ran: null on a preview. */
    private LocalDateTime appliedAt;
}
