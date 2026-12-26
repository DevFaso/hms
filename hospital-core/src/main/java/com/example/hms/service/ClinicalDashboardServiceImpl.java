package com.example.hms.service;

import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.enums.RefillStatus;
import com.example.hms.model.Encounter;
import com.example.hms.model.Patient;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.clinical.ClinicalAlertDTO;
import com.example.hms.payload.dto.clinical.ClinicalDashboardResponseDTO;
import com.example.hms.payload.dto.clinical.DashboardKPI;
import com.example.hms.payload.dto.clinical.InboxCountsDTO;
import com.example.hms.payload.dto.clinical.OnCallStatusDTO;
import com.example.hms.payload.dto.clinical.RoomedPatientDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.ChatMessageRepository;
import com.example.hms.repository.DigitalSignatureRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.OnCallScheduleRepository;
import com.example.hms.repository.RefillRequestRepository;
import com.example.hms.repository.StaffRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.hms.patient.dto.PatientResponse;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Implementation of Clinical Dashboard Service.
 * Provides real-time data sourced from the database.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ClinicalDashboardServiceImpl implements ClinicalDashboardService {

    // Sonar S1192 (Pattern 5 of docs/SonarQubeInstructions.md): the
    // KPI-card trend string TREND_STABLE appears 4x in this file. The
    // companion values "up" / "down" appear only twice each so Sonar
    // didn't flag them; if a third occurrence lands, extract both
    // here following the same pattern.
    private static final String TREND_STABLE = "stable";

    private final StaffRepository staffRepository;
    private final AppointmentRepository appointmentRepository;
    private final ChatMessageRepository chatMessageRepository;
    private final RefillRequestRepository refillRequestRepository;
    private final LabOrderRepository labOrderRepository;
    private final DigitalSignatureRepository digitalSignatureRepository;
    private final EncounterRepository encounterRepository;
    private final OnCallScheduleRepository onCallScheduleRepository;
    /**
     * Only {@link #getOnCallStatus} reads it (the on-call aggregate, shared with
     * {@code OnCallScheduleServiceImpl}); the age, wait-time and today's
     * appointment reads below belong to other aggregates and still use the
     * system clock.
     */
    private final java.time.Clock clock;

    @Override
    public ClinicalDashboardResponseDTO getClinicalDashboard(UUID userId) {
        log.info("Fetching clinical dashboard for user: {}", userId);

        java.util.Optional<Staff> staffOpt = com.example.hms.service.support.StaffRecords.here(staffRepository, userId);
        String specialization = staffOpt.map(Staff::getSpecialization).orElse(null);
        String departmentName = staffOpt
                .map(s -> s.getDepartment() != null ? s.getDepartment().getName() : null)
                .orElse(null);

        return ClinicalDashboardResponseDTO.builder()
                .kpis(generateKPIs(userId))
                .alerts(getCriticalAlerts(userId, 24))
                .inboxCounts(getInboxCounts(userId))
                .onCallStatus(getOnCallStatus(userId))
                .roomedPatients(getRoomedPatients(userId))
                .specialization(specialization)
                .departmentName(departmentName)
                .build();
    }

    @Override
    public List<ClinicalAlertDTO> getCriticalAlerts(UUID userId, int hours) {
        log.info("Fetching critical alerts for user: {} within {} hours", userId, hours);
        // No real alert subsystem exists yet — return empty list rather than fake data
        return Collections.emptyList();
    }

    @Override
    @Transactional
    public void acknowledgeAlert(UUID alertId, UUID userId) {
        log.info("Acknowledging alert: {} by user: {}", alertId, userId);
        // No alert persistence layer yet — no-op
    }

    @Override
    public InboxCountsDTO getInboxCounts(UUID userId) {
        log.info("Fetching inbox counts for user: {}", userId);

        // Unread chat messages sent to this user
        long unreadMessages = chatMessageRepository.countByRecipient_IdAndReadFalse(userId);

        // Pending refill requests for prescriptions belonging to this doctor's staff record
        long pendingRefills = com.example.hms.service.support.StaffRecords.work(staffRepository, userId)
                .map(work -> refillRequestRepository
                        .countByPrescription_Staff_IdAndStatus(work.staffId(), work.hospitalId(), RefillStatus.REQUESTED))
                .orElse(0L);

        // Lab orders placed by this doctor's staff record that are still pending / in-progress
        long pendingResults = com.example.hms.service.support.StaffRecords.work(staffRepository, userId)
                .map(work -> labOrderRepository
                        .countByOrderingStaff_IdAndStatus(work.staffId(), work.hospitalId(), LabOrderStatus.PENDING)
                        + labOrderRepository
                        .countByOrderingStaff_IdAndStatus(work.staffId(), work.hospitalId(), LabOrderStatus.IN_PROGRESS))
                .orElse(0L);

        // Active in-progress encounters assigned to this doctor (open "tasks")
        long tasksToComplete = com.example.hms.service.support.StaffRecords.work(staffRepository, userId)
                .map(work -> (long) encounterRepository
                        .findByStaff_IdAndStatus(work.staffId(), work.hospitalId(), EncounterStatus.IN_PROGRESS).size())
                .orElse(0L);

        // Documents awaiting signature by this doctor's staff record
        // DigitalSignature.signedBy links to Staff, so we look up the staff id first
        long documentsToSign = com.example.hms.service.support.StaffRecords.work(staffRepository, userId)
                .map(work -> digitalSignatureRepository
                        .countBySignedBy_IdAndStatus(work.staffId(), work.hospitalId(),
                                com.example.hms.enums.SignatureStatus.PENDING))
                .orElse(0L);

        return InboxCountsDTO.builder()
                .unreadMessages((int) Math.min(unreadMessages, Integer.MAX_VALUE))
                .pendingRefills((int) Math.min(pendingRefills, Integer.MAX_VALUE))
                .pendingResults((int) Math.min(pendingResults, Integer.MAX_VALUE))
                .tasksToComplete((int) Math.min(tasksToComplete, Integer.MAX_VALUE))
                .documentsToSign((int) Math.min(documentsToSign, Integer.MAX_VALUE))
                .build();
    }

    @Override
    public List<RoomedPatientDTO> getRoomedPatients(UUID userId) {
        log.info("Fetching roomed patients for user: {}", userId);

        return com.example.hms.service.support.StaffRecords.work(staffRepository, userId)
                .map(work -> {
                    List<Encounter> active = encounterRepository
                            .findByStaff_IdAndStatus(work.staffId(), work.hospitalId(), EncounterStatus.IN_PROGRESS);
                    List<RoomedPatientDTO> result = new ArrayList<>();
                    for (Encounter enc : active) {
                        Patient p = enc.getPatient();
                        if (p == null) continue;
                        String name = p.getFullName();
                        int age = p.getDateOfBirth() != null
                                ? Period.between(p.getDateOfBirth(), LocalDate.now()).getYears()
                                : 0;
                        // QA D1039: from the arrival, never from the visit day's midnight.
                        long waitMinutes = com.example.hms.utility.EncounterWait.minutes(enc, LocalDateTime.now(java.time.ZoneId.systemDefault()));
                        result.add(RoomedPatientDTO.builder()
                                .id(p.getId())
                                .encounterId(enc.getId())
                                .patientName(name)
                                .age(age)
                                .sex(p.getGender())
                                // QA D1040: the hospital's MRN, never the patient's UUID.
                                .mrn(enc.getHospital() != null ? p.getMrnForHospital(enc.getHospital().getId()) : null)
                                .chiefComplaint(enc.getNotes())
                                .waitTimeMinutes((int) Math.min(waitMinutes, Integer.MAX_VALUE))
                                .arrivalTime(com.example.hms.utility.EncounterWait.since(enc))
                                .flags(Collections.emptyList())
                                .prepStatus(RoomedPatientDTO.PrepStatusDTO.builder()
                                        .labsDrawn(false)
                                        .imagingOrdered(false)
                                        .consentSigned(false)
                                        .build())
                                .build());
                    }
                    return result;
                })
                .orElse(Collections.emptyList());
    }

    @Override
    public List<PatientResponse> getRecentPatients(UUID userId) {
        Optional<com.example.hms.service.support.StaffRecords.Work> workOpt = com.example.hms.service.support.StaffRecords.work(staffRepository, userId);
        if (workOpt.isEmpty() || workOpt.get().hospitalId() == null) return Collections.emptyList();

        List<PatientResponse> result = new ArrayList<>();
        Set<UUID> seen = new LinkedHashSet<>();
        try {
            // QA D791: patients seen in a visit; a prescription's anchor is not one.
            encounterRepository.findByStaff_IdAndHospital_Id(workOpt.get().staffId(), workOpt.get().hospitalId()).stream()
                    .filter(e -> e.getPatient() != null && !e.isPrescriptionAnchor())
                    .sorted(Comparator.comparing(
                            e -> e.getEncounterDate() != null ? e.getEncounterDate() : LocalDateTime.MIN,
                            Comparator.reverseOrder()))
                    .filter(e -> seen.add(e.getPatient().getId()))
                    .limit(6)
                    .forEach(e -> {
                        Patient p = e.getPatient();
                        PatientResponse dto = new PatientResponse();
                        dto.setId(p.getId());
                        // QA D1040: the hospital's MRN, never the patient's UUID.
                        dto.setMrn(e.getHospital() != null ? p.getMrnForHospital(e.getHospital().getId()) : null);
                        dto.setFirstName(p.getFirstName());
                        dto.setMiddleName(p.getMiddleName());
                        dto.setLastName(p.getLastName());
                        dto.setDateOfBirth(p.getDateOfBirth());
                        dto.setGender(p.getGender());
                        dto.setPhone(p.getPhoneNumberPrimary());
                        if (e.getEncounterDate() != null) {
                            dto.setLastEncounterDate(e.getEncounterDate().toString());
                        }
                        dto.setLastLocation(e.getDepartment() != null ? e.getDepartment().getName() : null);
                        result.add(dto);
                    });
        } catch (Exception ex) {
            log.debug("Recent patients query error: {}", ex.getMessage());
        }
        return result;
    }

    @Override
    public OnCallStatusDTO getOnCallStatus(UUID userId) {
        log.info("Fetching on-call status for user: {}", userId);
        // Read outside the catch below: a failed read here is not « not on call » (QA D1212).
        Optional<Staff> staffOpt = com.example.hms.service.support.StaffRecords.here(staffRepository, userId);
        if (staffOpt.isEmpty()) {
            return OnCallStatusDTO.builder().isOnCall(false).build();
        }
        try {
            UUID staffId = staffOpt.get().getId();
            java.time.OffsetDateTime now = java.time.OffsetDateTime.now(clock);
            var schedules = onCallScheduleRepository.findActiveByStaffIdAt(staffId, now);
            if (!schedules.isEmpty()) {
                var entry = schedules.get(0);
                return OnCallStatusDTO.builder()
                        .isOnCall(true)
                        .shiftStart(entry.getStartTime())
                        .shiftEnd(entry.getEndTime())
                        .build();
            }
        } catch (Exception e) {
            log.debug("On-call schedule query unavailable: {}", e.getMessage());
        }
        return OnCallStatusDTO.builder().isOnCall(false).build();
    }

    /**
     * Generate KPI metrics for the dashboard from real database data.
     */
    private List<DashboardKPI> generateKPIs(UUID userId) {
        List<DashboardKPI> kpis = new ArrayList<>();

        // Resolve the primary staff record for this user
        java.util.Optional<com.example.hms.service.support.StaffRecords.Work> workOpt =
                com.example.hms.service.support.StaffRecords.work(staffRepository, userId);

        // --- Patients / Appointments today ---
        int appointmentsToday = workOpt
                .map(work -> appointmentRepository
                        .findOfPersonAtHospitalOn(work.staffId(), work.hospitalId(), LocalDate.now()).size())
                .orElse(0);

        kpis.add(DashboardKPI.builder()
                .key("appointments")
                .label(com.example.hms.utility.MessageUtil.resolve("dashboard.kpi.appointments"))
                .value(appointmentsToday)
                .unit(com.example.hms.utility.MessageUtil.resolve("dashboard.unit.scheduled"))
                .trend(TREND_STABLE)
                .build());

        // --- Pending lab results ---
        long pendingLabs = workOpt
                .map(work -> labOrderRepository
                        .countByOrderingStaff_IdAndStatus(work.staffId(), work.hospitalId(), LabOrderStatus.PENDING)
                        + labOrderRepository
                        .countByOrderingStaff_IdAndStatus(work.staffId(), work.hospitalId(), LabOrderStatus.IN_PROGRESS))
                .orElse(0L);

        kpis.add(DashboardKPI.builder()
                .key("pending_results")
                .label(com.example.hms.utility.MessageUtil.resolve("dashboard.kpi.results"))
                .value((int) Math.min(pendingLabs, Integer.MAX_VALUE))
                .unit(com.example.hms.utility.MessageUtil.resolve("dashboard.unit.results"))
                .trend(pendingLabs > 0 ? "up" : TREND_STABLE)
                .build());

        // --- Active encounters (patients currently being seen) ---
        int activeEncounters = workOpt
                .map(work -> encounterRepository
                        .findByStaff_IdAndStatus(work.staffId(), work.hospitalId(), EncounterStatus.IN_PROGRESS).size())
                .orElse(0);

        kpis.add(DashboardKPI.builder()
                .key("patients_today")
                .label(com.example.hms.utility.MessageUtil.resolve("dashboard.kpi.patients"))
                .value(activeEncounters)
                .unit(com.example.hms.utility.MessageUtil.resolve("dashboard.unit.patients"))
                .trend(TREND_STABLE)
                .build());

        // --- Pending refill requests ---
        long pendingRefills = workOpt
                .map(work -> refillRequestRepository
                        .countByPrescription_Staff_IdAndStatus(work.staffId(), work.hospitalId(), RefillStatus.REQUESTED))
                .orElse(0L);

        kpis.add(DashboardKPI.builder()
                .key("tasks")
                .label(com.example.hms.utility.MessageUtil.resolve("dashboard.kpi.refills"))
                .value((int) Math.min(pendingRefills, Integer.MAX_VALUE))
                .unit(com.example.hms.utility.MessageUtil.resolve("dashboard.unit.requests"))
                .trend(pendingRefills > 0 ? "up" : TREND_STABLE)
                .build());

        return kpis;
    }
}
