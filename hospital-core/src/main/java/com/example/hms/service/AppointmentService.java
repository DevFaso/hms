package com.example.hms.service;

import com.example.hms.payload.dto.AppointmentRequestDTO;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.payload.dto.AppointmentFilterDTO;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

public interface AppointmentService {
    // GET BY PATIENT USERNAME, filtered/scoped by user
    List<AppointmentResponseDTO> getAppointmentsByPatientUsername(String patientUsername, Locale locale, String username);

    // CREATE
    com.example.hms.payload.dto.AppointmentSummaryDTO createAppointment(AppointmentRequestDTO appointmentRequestDTO, Locale locale, String username);

    // GET BY ID - scoped by user
    AppointmentResponseDTO getAppointmentById(UUID id, Locale locale, String username);

    // GET ALL for the current user (role, hospital etc. will be handled in implementation)
    List<AppointmentResponseDTO> getAppointmentsForUser(String username, Locale locale);

    // UPDATE
    AppointmentResponseDTO updateAppointment(UUID id, AppointmentRequestDTO appointmentRequestDTO, Locale locale, String username);

    // DELETE
    void deleteAppointment(UUID id, Locale locale, String username);

    // GET BY PATIENT ID, filtered/scoped by user
    List<AppointmentResponseDTO> getAppointmentsByPatientId(UUID patientId, Locale locale, String username);

    /**
     * A patient's appointments with NO authorization of its own — the caller
     * has already established the right to read this patient (P1 #9 proxy
     * access, verified per-grant by {@code verifyProxyAccess}).
     *
     * <p>Exists because the username-scoped variant above cannot express proxy
     * access: the proxy is a patient-role user, so the hospital-scope branch
     * rejects them, and passing {@code null} for username throws before any
     * query runs — which is exactly what the proxy Appointments tab did in
     * production while its test stubbed the null away.
     *
     * <p>QA D2730 (r65): the proxy's view, so an appointment in a sensitive
     * department, or one whose visit was tagged sensitive, is left out
     * ({@code ProxyRecordFilter}).
     */
    List<AppointmentResponseDTO> getAppointmentsForProxy(UUID patientId);

    // GET BY STAFF ID, filtered/scoped by user
    List<AppointmentResponseDTO> getAppointmentsByStaffId(UUID staffId, Locale locale, String username);

    // Confirm or cancel, with user context
    default AppointmentResponseDTO confirmOrCancelAppointment(UUID appointmentId, String action, Locale locale, String username) {
        return confirmOrCancelAppointment(appointmentId, action, null, locale, username);
    }

    /**
     * A status action. QA D1126 / D1132: {@code reason} is required (and kept)
     * when the action cancels the visit or marks it a no-show.
     */
    AppointmentResponseDTO confirmOrCancelAppointment(UUID appointmentId, String action, String reason,
                                                      Locale locale, String username);

    // Search with custom filters and pagination
    Page<AppointmentResponseDTO> searchAppointments(AppointmentFilterDTO filter, Pageable pageable, Locale locale, String username);

    // LEGACY/ADMIN: Get by doctor for super admin/analytics (no user context)
    List<AppointmentResponseDTO> getAppointmentsByDoctorId(UUID staffId, Locale locale);

    // WITH CONTEXT: Get by doctor, but only what the user is allowed to see
    List<AppointmentResponseDTO> getAppointmentsByDoctorId(UUID staffId, Locale locale, String username);


    /**
     * Date-range slice for the Cadence calendar grid. Hospital-scoped;
     * optionally filtered by provider. The controller caps the viewport
     * at one month to keep the result set bounded.
     */
    java.util.List<com.example.hms.payload.dto.appointment.AppointmentCalendarEventDTO> getCalendarEvents(
        java.util.UUID hospitalId, java.time.LocalDate from, java.time.LocalDate to,
        java.util.UUID staffId, String username, java.util.Locale locale);

    /**
     * QA D1474: why a booking at this time would be refused (past, off the clinician's schedule,
     * overlapping a held visit), in the reader's language; null when it can be booked.
     * {@code movedAppointmentId}, when set, is the visit being moved, which never conflicts with itself.
     */
    String bookingTimeRefusal(java.util.UUID staffId, java.time.LocalDate date, java.time.LocalTime time,
                              java.util.UUID movedAppointmentId, java.util.Locale locale, String username);

    /**
     * QA R115-P3-06: the notice that the slot at this time was closed by hand, and why, in the reader's
     * language; null when it was not. For staff readers only.
     */
    String closedSlotNotice(java.util.UUID staffId, java.time.LocalDate date, java.time.LocalTime time,
                            java.util.Locale locale, String username);

    /** QA r111 P3-01: the acting hospital's visits whose practitioner was deactivated, earliest first. */
    org.springframework.data.domain.Page<com.example.hms.payload.dto.AppointmentToReassignDTO> appointmentsToReassign(int page, int size);
}
