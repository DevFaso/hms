package com.example.hms.payload.dto.portal;

import com.example.hms.enums.AppointmentStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.UUID;

/**
 * An appointment as its patient, or a proxy reading for them, receives it: when and where to come,
 * whom they see, why they booked, and where the pre-check-in stands. It carries only what the patient
 * screens show (the web portal and both apps), under the same JSON names as the staff read, so a
 * client that read the staff shape keeps working.
 *
 * <p>The desk's working fields (the booking's notes, why a status changed, why a visit was overbooked,
 * who booked it, the reassignment flag, contact details, staff record ids) are not here. A field is
 * added on purpose: {@code PatientPortalFieldSetGuardTest} pins this set with a reason per field.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PortalAppointmentDTO {

    private UUID id;

    private UUID patientId;
    private String patientName;

    /** The clinician's user id: what the patient's message composer addresses. */
    private UUID staffUserId;
    private String staffName;

    private UUID hospitalId;
    private String hospitalName;
    private String hospitalAddress;

    private UUID departmentId;
    private String departmentName;

    private String treatmentName;
    private String treatmentDescription;

    /** Why the patient is coming, as given at booking. */
    private String reason;

    private LocalDate appointmentDate;
    private LocalTime startTime;
    private LocalTime endTime;
    private AppointmentStatus status;

    /** Whether the visit is still ahead, on the hospital's clock. */
    private Boolean upcoming;

    private Boolean preCheckedIn;
    private LocalDateTime preCheckinTimestamp;

    /** When the visit was booked. */
    private LocalDateTime createdAt;
}
