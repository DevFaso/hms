package com.example.hms.payload.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReceptionQueueItemDTO {
    private UUID appointmentId;
    private UUID patientId;
    private String patientName;
    private String mrn;
    private LocalDate dateOfBirth;
    /** HH:mm formatted appointment start time */
    private String appointmentTime;
    private String providerName;
    private String departmentName;
    private String appointmentReason;
    /**
     * RCPT-CLIN: {@link #appointmentReason} without triage's complaint. Never serialized:
     * ReceptionistResponseShaping puts it in place of the other for a receptionist.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String deskAppointmentReason;
    /**
     * Computed front-desk status:
     * SCHEDULED | CONFIRMED | PENDING | ARRIVED | IN_PROGRESS | NO_SHOW | COMPLETED | WALK_IN
     */
    private String status;
    /**
     * QA D1400 + D1401: the filters that open this row (ReceptionQueueFilters),
     * the rule the summary counts through. A walk-in carries its status and WALK_IN.
     */
    private java.util.List<String> queueFilters;
    private int waitMinutes;
    private UUID encounterId;
    private boolean hasInsuranceIssue;
    /** R116-P1-09: which one, as the worklist names it (SelfPayStanding): no insurance is not called a problem. */
    private String insuranceIssueType;
    private boolean hasOutstandingBalance;
    /**
     * QA D4236 (r81): on the « Paiements en attente » rows only, what the patient owes here (the patient's share of
     * the open invoices, less what is held), how many invoices, and the oldest one's number. Null elsewhere.
     */
    private Integer openInvoiceCount;
    private java.math.BigDecimal balanceDue;
    private String oldestOpenInvoiceNumber;
    /** QA D1489: a check-in on either is refused, so the row does not offer one. */
    private boolean patientDeceased;
    private boolean registrationInactive;
    /**
     * QA D1591: the patient pre-checked in from the portal, when, and whether
     * they gave their consent to care there; the desk saw none of it.
     */
    private boolean preCheckedIn;
    private java.time.LocalDateTime preCheckinTimestamp;
    private boolean preCheckInConsent;
    /** QA D6201 (r94): the visit's own day (the appointment's, or a walk-in's arrival). */
    private LocalDate visitDate;
    /** QA D6201 (r94): a visit of an earlier day, still open, carried on today's queue. */
    private boolean carriedOver;
}
