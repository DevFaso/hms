package com.example.hms.service.impl;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.AppointmentStatus;
import com.example.hms.enums.BedStatus;
import com.example.hms.enums.ConsultationStatus;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.LicenseAlertStage;
import com.example.hms.enums.PaymentMethod;
import com.example.hms.enums.StaffShiftStatus;
import com.example.hms.enums.WardType;
import com.example.hms.model.AuditEventLog;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Consultation;
import com.example.hms.model.StaffShift;
import com.example.hms.payload.dto.dashboard.HospitalAdminSummaryDTO;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.AuditEventLogRepository;
import com.example.hms.repository.BedRepository;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.ConsultationRepository;
import com.example.hms.repository.PaymentTransactionRepository;
import com.example.hms.repository.StaffAvailabilityRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.StaffShiftRepository;
import com.example.hms.repository.platform.HospitalPlatformServiceLinkRepository;
import com.example.hms.service.HospitalAdminDashboardService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.time.temporal.ChronoUnit;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class HospitalAdminDashboardServiceImpl implements HospitalAdminDashboardService {

    private static final String KEY_COUNTS = "counts";

    private final AppointmentRepository appointmentRepository;
    private final AdmissionRepository admissionRepository;
    private final ConsultationRepository consultationRepository;
    private final BedRepository bedRepository;
    private final BillingInvoiceRepository billingInvoiceRepository;
    private final PaymentTransactionRepository paymentTransactionRepository;
    private final StaffRepository staffRepository;
    private final StaffAvailabilityRepository staffAvailabilityRepository;
    private final AuditEventLogRepository auditEventLogRepository;
    private final com.example.hms.security.audit.AuditSubjectNames auditSubjectNames;
    private final StaffShiftRepository staffShiftRepository;
    private final HospitalPlatformServiceLinkRepository hospitalPlatformServiceLinkRepository;
    /** Same SLA clock as ConsultationServiceImpl — the overdue count compares against slaDueBy. */
    private final Clock clock;

    @Override
    public HospitalAdminSummaryDTO getSummary(UUID hospitalId, LocalDate asOfDate, int auditLimit) {
        Object[] collection = collectionAtHospital(hospitalId);
        return HospitalAdminSummaryDTO.builder()
            .hospitalId(hospitalId)
            .asOfDate(asOfDate)
            .appointments(buildAppointmentMetrics(hospitalId, asOfDate))
            .admissions(buildAdmissionMetrics(hospitalId, asOfDate))
            .consultations(buildConsultationMetrics(hospitalId))
            .staffing(buildStaffingMetrics(hospitalId, asOfDate))
            .billing(buildBillingMetrics(hospitalId))
            .recentAuditEvents(buildAuditSnippets(hospitalId, auditLimit))
            .staffingByDepartment(buildStaffingByDepartment(hospitalId, asOfDate))
            .consultBacklog(buildConsultBacklog(hospitalId))
            .auditTrend(buildAuditTrend(hospitalId))
            .invoiceAging(buildInvoiceAging(hospitalId))
            .integrations(buildIntegrationStatus(hospitalId))
            .paymentCollectionRate(buildPaymentCollectionRate(collection))
            .licenseAlerts(buildLicenseAlerts(hospitalId))
            .leave(buildLeaveMetrics(hospitalId, asOfDate))
            .paymentTrend(buildPaymentTrend(hospitalId, asOfDate))
            .paymentMethodBreakdown(buildPaymentMethodBreakdown(hospitalId, asOfDate))
            .writeOffs(buildWriteOffs(collection))
            .bedOccupancy(buildBedOccupancy(hospitalId))
            .wardOccupancy(buildWardOccupancy(hospitalId))
            .build();
    }

    private HospitalAdminSummaryDTO.AppointmentMetrics buildAppointmentMetrics(UUID hospitalId, LocalDate date) {
        var appts = appointmentRepository.findByHospital_IdAndAppointmentDate(hospitalId, date);
        long total = appts.size();
        long completed = appts.stream().filter(a -> a.getStatus() == AppointmentStatus.COMPLETED).count();
        long noShows = appts.stream().filter(a -> a.getStatus() == AppointmentStatus.NO_SHOW).count();
        long cancelled = appts.stream().filter(a -> a.getStatus() == AppointmentStatus.CANCELLED).count();
        long pending = appts.stream().filter(a ->
            a.getStatus() == AppointmentStatus.PENDING
            || a.getStatus() == AppointmentStatus.SCHEDULED
            || a.getStatus() == AppointmentStatus.CONFIRMED).count();
        long inProgress = appts.stream().filter(a -> a.getStatus() == AppointmentStatus.IN_PROGRESS).count();

        return HospitalAdminSummaryDTO.AppointmentMetrics.builder()
            .today(total).completed(completed).noShows(noShows)
            .cancelled(cancelled).pending(pending).inProgress(inProgress)
            .build();
    }

    private HospitalAdminSummaryDTO.AdmissionMetrics buildAdmissionMetrics(UUID hospitalId, LocalDate date) {
        long active = admissionRepository.countActiveAdmissionsByHospital(hospitalId);

        LocalDateTime dayStart = date.atStartOfDay();
        LocalDateTime dayEnd = date.atTime(LocalTime.MAX);
        long admittedToday = admissionRepository.countAdmissionsByHospitalAndDateRange(hospitalId, dayStart, dayEnd);

        var discharged = admissionRepository.findByHospitalIdAndStatusOrderByAdmissionDateTimeDesc(
            hospitalId, AdmissionStatus.DISCHARGED);
        long dischargedToday = discharged.stream()
            .filter(a -> a.getActualDischargeDateTime() != null
                && a.getActualDischargeDateTime().toLocalDate().equals(date))
            .count();

        long awaitingDischarge = admissionRepository.findAwaitingDischarge(hospitalId).size();
        // QA D6304 (r94): the active stays with no bed, so « 20 admissions actives » beside the bed board's
        // « 10 patients hospitalisés » says where the other ten are.
        long withoutBed = admissionRepository.countActiveAdmissionsWithoutBedByHospital(hospitalId);

        return HospitalAdminSummaryDTO.AdmissionMetrics.builder()
            .withoutBed(withoutBed)
            .active(active).admittedToday(admittedToday)
            .dischargedToday(dischargedToday).awaitingDischarge(awaitingDischarge)
            .build();
    }

    private HospitalAdminSummaryDTO.ConsultationMetrics buildConsultationMetrics(UUID hospitalId) {
        var requested = consultationRepository.findByHospital_IdAndStatusOrderByRequestedAtDesc(
            hospitalId, ConsultationStatus.REQUESTED);
        var acknowledged = consultationRepository.findByHospital_IdAndStatusOrderByRequestedAtDesc(
            hospitalId, ConsultationStatus.ACKNOWLEDGED);
        var inProgress = consultationRepository.findByHospital_IdAndStatusOrderByRequestedAtDesc(
            hospitalId, ConsultationStatus.IN_PROGRESS);

        var completedStatuses = List.of(
            ConsultationStatus.COMPLETED, ConsultationStatus.CANCELLED, ConsultationStatus.DECLINED);
        // Scoped in the query now. The stream filter this replaces also
        // dereferenced getHospital() with no null guard, so a single
        // consultation with a dangling hospital would 500 this dashboard for
        // every tenant — it saw every tenant's rows.
        long overdue = consultationRepository
            .findOverdueConsultations(LocalDateTime.now(clock), completedStatuses, hospitalId).size();

        return HospitalAdminSummaryDTO.ConsultationMetrics.builder()
            .requested(requested.size())
            .acknowledged(acknowledged.size())
            .inProgress(inProgress.size())
            .overdue(overdue)
            .build();
    }

    private HospitalAdminSummaryDTO.StaffingMetrics buildStaffingMetrics(UUID hospitalId, LocalDate date) {
        long activeStaff = staffRepository.findByHospitalIdAndActiveTrueExcludingDeletedUsers(
            hospitalId, PageRequest.of(0, 1)).getTotalElements();

        var availability = staffAvailabilityRepository.findAll();
        long onShift = availability.stream()
            .filter(sa -> sa.getHospital() != null && sa.getHospital().getId().equals(hospitalId))
            .filter(sa -> sa.getDate() != null && sa.getDate().equals(date))
            .filter(sa -> !sa.isDayOff())
            .filter(sa -> sa.isActive())
            .count();

        long onLeave = staffAvailabilityRepository.findOnLeaveByHospitalAndDate(hospitalId, date).size();
        long upcomingLeave = staffAvailabilityRepository.findOnLeaveByHospitalAndDateRange(
            hospitalId, date.plusDays(1), date.plusDays(7)).size();

        return HospitalAdminSummaryDTO.StaffingMetrics.builder()
            .activeStaff(activeStaff)
            .onShiftToday(onShift)
            .staffOnLeaveToday(onLeave)
            .upcomingLeave(upcomingLeave)
            .build();
    }

    /**
     * QA D3981 (r77) class: what is still owed on an invoice: its total less the money the hospital keeps on it
     * (received less the refunds paid out, {@code InvoiceBalance.keptOf}). It counted a refunded franc as still paid.
     */
    public static BigDecimal stillOwed(BillingInvoice invoice) {
        BigDecimal total = invoice.getTotalAmount() != null ? invoice.getTotalAmount() : BigDecimal.ZERO;
        return total.subtract(com.example.hms.utility.InvoiceBalance.keptOf(invoice));
    }

    private HospitalAdminSummaryDTO.BillingMetrics buildBillingMetrics(UUID hospitalId) {
        var overdueStatuses = List.of(InvoiceStatus.SENT, InvoiceStatus.PARTIALLY_PAID);
        // Busy screens: counted at this hospital in the database. It read every hospital's overdue invoices
        // and kept this one's.
        long hospitalOverdue = billingInvoiceRepository.countOverdueAtHospital(hospitalId, LocalDate.now(),
            overdueStatuses);

        // QA D6312 (r94): the open balance is the billing screen's « En suspens », read by the same query
        // (BillingInvoiceRepository.summarize, its balance column): what patients still owe on issued invoices.
        // It was a second sum of its own (drafts and the payers' shares included), so the dashboard read
        // 1 110 551 F where the billing screen read 656 501 F for the same hospital, both called « dû ». The
        // payers' shares stay on the aging card, under their own label.
        BigDecimal openBalance = billingBalance(
            billingInvoiceRepository.summarize(hospitalId, LocalDate.now(java.time.ZoneId.systemDefault())));

        return HospitalAdminSummaryDTO.BillingMetrics.builder()
            .overdueInvoices(hospitalOverdue)
            .openBalanceTotal(openBalance)
            .build();
    }

    /** The balance column of {@code BillingInvoiceRepository.summarize}'s one row; 0 when the hospital has none. */
    static BigDecimal billingBalance(List<Object[]> rows) {
        if (rows == null || rows.isEmpty() || rows.get(0) == null || rows.get(0).length <= SUMMARY_BALANCE_COLUMN) {
            return BigDecimal.ZERO;
        }
        Object balance = rows.get(0)[SUMMARY_BALANCE_COLUMN];
        if (balance instanceof BigDecimal amount) {
            return amount;
        }
        return balance instanceof Number number ? new BigDecimal(number.toString()) : BigDecimal.ZERO;
    }

    /** {@code BillingInvoiceRepository.summarize}: {total, paid, outstanding, overdue, revenue, balance, ...}. */
    static final int SUMMARY_BALANCE_COLUMN = 5;

    private List<HospitalAdminSummaryDTO.AuditSnippet> buildAuditSnippets(UUID hospitalId, int limit) {
        var page = auditEventLogRepository.findAnchoredAtHospital(
            hospitalId, PageRequest.of(0, Math.max(limit, 1)));
        // A row refers to its patient or account; the name is read here, once for the feed.
        var names = auditSubjectNames.referredIn(page.getContent());
        return page.getContent().stream().map(evt -> toSnippet(evt, names)).toList();
    }

    private HospitalAdminSummaryDTO.AuditSnippet toSnippet(
            AuditEventLog evt, com.example.hms.security.audit.AuditSubjectNames.Names names) {
        return HospitalAdminSummaryDTO.AuditSnippet.builder()
            .id(evt.getId().toString())
            .eventType(evt.getEventType() != null ? evt.getEventType().name() : null)
            .status(evt.getStatus() != null ? evt.getStatus().name() : null)
            .entityType(evt.getEntityType())
            .resourceName(com.example.hms.mapper.AuditEventLogMapper.shownResourceName(
                names.text(evt, evt.getResourceName())))
            .userName(evt.getUserName())
            .eventTimestamp(evt.getEventTimestamp())
            .build();
    }

    // ── MVP 17: Staffing by department ──────────────────────────

    private List<HospitalAdminSummaryDTO.DepartmentStaffingRow> buildStaffingByDepartment(UUID hospitalId, LocalDate date) {
        List<StaffShift> shifts = staffShiftRepository.findByHospital_IdAndShiftDate(hospitalId, date);

        Map<String, List<StaffShift>> byDept = shifts.stream()
            .collect(Collectors.groupingBy(s ->
                s.getDepartment() != null ? s.getDepartment().getId().toString() : "unassigned"));

        return byDept.entrySet().stream().map(e -> {
            List<StaffShift> deptShifts = e.getValue();
            String deptName = deptShifts.stream()
                .filter(s -> s.getDepartment() != null)
                .findFirst()
                .map(s -> s.getDepartment().getName())
                .orElse("Unassigned");

            long scheduled = deptShifts.stream()
                .filter(s -> s.getStatus() != StaffShiftStatus.CANCELLED).count();
            long cancelled = deptShifts.stream()
                .filter(s -> s.getStatus() == StaffShiftStatus.CANCELLED).count();
            long active = deptShifts.stream()
                .filter(s -> s.getStatus() == StaffShiftStatus.SCHEDULED).count();

            return HospitalAdminSummaryDTO.DepartmentStaffingRow.builder()
                .departmentId(e.getKey())
                .departmentName(deptName)
                .scheduledShifts(scheduled)
                .cancelledShifts(cancelled)
                .activeStaff(active)
                .build();
        }).toList();
    }

    // ── MVP 17: Consultation backlog ────────────────────────────

    private List<HospitalAdminSummaryDTO.ConsultBacklogItem> buildConsultBacklog(UUID hospitalId) {
        var pendingStatuses = List.of(
            ConsultationStatus.REQUESTED, ConsultationStatus.ACKNOWLEDGED,
            ConsultationStatus.ASSIGNED, ConsultationStatus.SCHEDULED, ConsultationStatus.IN_PROGRESS);
        List<Consultation> backlog = consultationRepository.findByHospitalAndStatuses(hospitalId, pendingStatuses);

        LocalDateTime now = LocalDateTime.now(clock);
        return backlog.stream().map(c -> HospitalAdminSummaryDTO.ConsultBacklogItem.builder()
            .consultationId(c.getId().toString())
            .patientName(c.getPatient() != null
                ? c.getPatient().getFullName() : "Unknown")
            .specialtyRequested(c.getSpecialtyRequested())
            .urgency(c.getUrgency() != null ? c.getUrgency().name() : null)
            .status(c.getStatus().name())
            .requestedAt(c.getRequestedAt())
            .slaDueBy(c.getSlaDueBy())
            .overdue(c.getSlaDueBy() != null && c.getSlaDueBy().isBefore(now))
            .build()
        ).toList();
    }

    // ── MVP 17: Audit trend (last 7 days) ───────────────────────

    /** The days of the audit trend: today and the six before it. */
    static final int AUDIT_TREND_DAYS = 7;

    /**
     * QA D6303 (r94): seven consecutive days ending today, a day with no event included at 0. The window started
     * eight days back and only the days with events came back, so the card drew « DIM. MAR. JEU. VEN. SAM. DIM. »:
     * two Sundays, no Monday or Wednesday, under a « 7 j » title.
     */
    private List<HospitalAdminSummaryDTO.AuditDayCount> buildAuditTrend(UUID hospitalId) {
        // The server's day, as the audit rows' timestamps are stored.
        LocalDate today = LocalDate.now(java.time.ZoneId.systemDefault());
        return auditTrend(today,
            auditEventLogRepository.countDailyByHospital(hospitalId,
                today.minusDays(AUDIT_TREND_DAYS - 1L).atStartOfDay()));
    }

    /** The {@link #AUDIT_TREND_DAYS} days ending {@code today}, each with its count from {@code rows} (0 if none). */
    public static List<HospitalAdminSummaryDTO.AuditDayCount> auditTrend(LocalDate today, List<Object[]> rows) {
        Map<LocalDate, Long> byDay = new java.util.HashMap<>();
        for (Object[] r : rows) {
            LocalDate day = asLocalDate(r[0]);
            if (day != null) {
                byDay.merge(day, ((Number) r[1]).longValue(), Long::sum);
            }
        }
        List<HospitalAdminSummaryDTO.AuditDayCount> days = new java.util.ArrayList<>(AUDIT_TREND_DAYS);
        for (int back = AUDIT_TREND_DAYS - 1; back >= 0; back--) {
            LocalDate day = today.minusDays(back);
            days.add(HospitalAdminSummaryDTO.AuditDayCount.builder()
                .date(day)
                .count(byDay.getOrDefault(day, 0L))
                .build());
        }
        return days;
    }

    // ── MVP 18: Invoice aging buckets ───────────────────────────

    private HospitalAdminSummaryDTO.InvoiceAgingBuckets buildInvoiceAging(UUID hospitalId) {
        // QA D6312 (r94): issued invoices only. A draft is not owed by anyone yet (it is not issued), and counted
        // here it aged « overdue » and swelled the « total à encaisser » beside the billing screen's figures.
        var openStatuses = List.of(InvoiceStatus.SENT, InvoiceStatus.PARTIALLY_PAID);
        LocalDate today = LocalDate.now();
        // Busy screens: summed in the database (BillingInvoiceRepository.agingAtHospital), by the buckets and the
        // stillOwed rule below. It loaded every invoice of the hospital, with its patient, to sum them here.
        List<Object[]> rows = billingInvoiceRepository.agingAtHospital(hospitalId, openStatuses, today,
            today.minusDays(1), today.minusDays(30), today.minusDays(31), today.minusDays(60), today.minusDays(61),
            today.minusDays(90));
        Object[] row = rows == null || rows.isEmpty() || rows.get(0) == null ? new Object[10] : rows.get(0);

        var current = agingBucket("Current", row, 0);
        var days1to30 = agingBucket("1-30 Days", row, 2);
        var days31to60 = agingBucket("31-60 Days", row, 4);
        var days61to90 = agingBucket("61-90 Days", row, 6);
        var over90 = agingBucket("90+ Days", row, 8);

        BigDecimal grandTotal = java.util.stream.Stream.of(current, days1to30, days31to60, days61to90, over90)
            .map(HospitalAdminSummaryDTO.InvoiceAgingBucket::getTotal)
            .reduce(BigDecimal.ZERO, BigDecimal::add);

        return HospitalAdminSummaryDTO.InvoiceAgingBuckets.builder()
            .current(current).days1to30(days1to30).days31to60(days31to60)
            .days61to90(days61to90).over90(over90).grandTotal(grandTotal)
            .build();
    }

    /** One bucket of {@code agingAtHospital}'s row: its count at {@code at}, what is owed on it next. */
    private static HospitalAdminSummaryDTO.InvoiceAgingBucket agingBucket(String label, Object[] row, int at) {
        long count = row[at] instanceof Number number ? number.longValue() : 0L;
        return HospitalAdminSummaryDTO.InvoiceAgingBucket.builder()
            .label(label).count(count).total(count == 0 ? BigDecimal.ZERO : amount(row[at + 1])).build();
    }

    /** A sum of the database as an amount; nothing summed is zero. */
    private static BigDecimal amount(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        return value instanceof Number number ? new BigDecimal(number.toString()) : BigDecimal.ZERO;
    }

    // ── MVP 18: Payment collection rate ─────────────────────────

    private BigDecimal buildPaymentCollectionRate(Object[] collection) {
        long invoices = collection[0] instanceof Number number ? number.longValue() : 0L;
        if (invoices == 0) return BigDecimal.ZERO;

        BigDecimal totalBilled = amount(collection[1]);
        BigDecimal totalCollected = amount(collection[2]);

        if (totalBilled.compareTo(BigDecimal.ZERO) == 0) return BigDecimal.ZERO;
        return totalCollected.multiply(BigDecimal.valueOf(100))
            .divide(totalBilled, 1, RoundingMode.HALF_UP);
    }

    /**
     * Busy screens: {@code BillingInvoiceRepository.collectionAtHospital}'s one row (count, billed, collected,
     * cancelled count, cancelled total less paid), summed in the database: the collection rate and the
     * write-offs each loaded every invoice of the hospital, with its patient.
     */
    private Object[] collectionAtHospital(UUID hospitalId) {
        List<Object[]> rows = billingInvoiceRepository.collectionAtHospital(hospitalId, InvoiceStatus.CANCELLED);
        return rows == null || rows.isEmpty() || rows.get(0) == null ? new Object[5] : rows.get(0);
    }

    // ── MVP 18: Integration status ──────────────────────────────

    private List<HospitalAdminSummaryDTO.IntegrationStatusRow> buildIntegrationStatus(UUID hospitalId) {
        var links = hospitalPlatformServiceLinkRepository.findByHospitalId(hospitalId);
        return links.stream().map(link -> {
            var svc = link.getOrganizationService();
            return HospitalAdminSummaryDTO.IntegrationStatusRow.builder()
                .serviceType(svc.getServiceType() != null ? svc.getServiceType().name() : "UNKNOWN")
                .provider(svc.getProvider())
                .status(svc.getStatus() != null ? svc.getStatus().name() : "UNKNOWN")
                .enabled(link.isEnabled())
                .baseUrl(link.getOverrideEndpoint() != null ? link.getOverrideEndpoint() : svc.getBaseUrl())
                .build();
        }).toList();
    }
    // ── MVP 20: Payment trend (last 30 days) ────────────────────────────────

    private List<HospitalAdminSummaryDTO.PaymentTrendPoint> buildPaymentTrend(UUID hospitalId, LocalDate asOfDate) {
        LocalDate from = asOfDate.minusDays(29);
        List<Object[]> rows = paymentTransactionRepository.dailyCollectionsByHospital(hospitalId, from, asOfDate);
        return rows.stream().map(r -> HospitalAdminSummaryDTO.PaymentTrendPoint.builder()
            .date(asLocalDate(r[0]))
            .amount((BigDecimal) r[1])
            .build()
        ).toList();
    }

    // ── MVP 20: Payment method breakdown ─────────────────────────────────

    private List<HospitalAdminSummaryDTO.PaymentMethodBreakdown> buildPaymentMethodBreakdown(UUID hospitalId, LocalDate asOfDate) {
        LocalDate from = asOfDate.minusDays(29);
        List<Object[]> rows = paymentTransactionRepository.methodBreakdownByHospital(hospitalId, from, asOfDate);
        return rows.stream().map(r -> HospitalAdminSummaryDTO.PaymentMethodBreakdown.builder()
            .method(((PaymentMethod) r[0]).name())
            .count((Long) r[1])
            .total((BigDecimal) r[2])
            .build()
        ).toList();
    }

    // ── MVP 20: Write-off tracking ──────────────────────────────────────

    private HospitalAdminSummaryDTO.WriteOffSummary buildWriteOffs(Object[] collection) {
        long cancelled = collection[3] instanceof Number number ? number.longValue() : 0L;
        return HospitalAdminSummaryDTO.WriteOffSummary.builder()
            .cancelledCount(cancelled)
            .cancelledTotal(cancelled == 0 ? BigDecimal.ZERO : amount(collection[4]))
            .build();
    }

    // ── MVP 19: License expiry alerts ─────────────────────────────────────

    private List<HospitalAdminSummaryDTO.LicenseExpiryAlert> buildLicenseAlerts(UUID hospitalId) {
        LocalDate today = LocalDate.now();
        LocalDate cutoff = today.plusDays(LicenseAlertStage.WARNING_DAYS);
        var staff = staffRepository.findByHospitalIdAndLicenseExpiringBefore(hospitalId, cutoff);

        return staff.stream().map(s -> {
            long daysUntil = ChronoUnit.DAYS.between(today, s.getLicenseExpiryDate());
            // Delegated to the enum (Tier 2 item 40). The thresholds used to
            // live here as an if/else chain, which was fine while this screen
            // was the only reader and became a drift hazard the moment the
            // nightly sweep needed the same grading. One owner, two callers.
            LicenseAlertStage stage = LicenseAlertStage.grade(s.getLicenseExpiryDate(), today);
            String severity = stage != null ? stage.name() : LicenseAlertStage.WARNING.name();
            return HospitalAdminSummaryDTO.LicenseExpiryAlert.builder()
                .staffId(s.getId().toString())
                .staffName(s.getFullName())
                .jobTitle(s.getJobTitle() != null ? s.getJobTitle().name() : null)
                .departmentName(s.getDepartment() != null ? s.getDepartment().getName() : "Unassigned")
                .licenseNumber(s.getLicenseNumber())
                .licenseExpiryDate(s.getLicenseExpiryDate())
                .severity(severity)
                .daysUntilExpiry(daysUntil)
                .build();
        }).sorted((a, b) -> Long.compare(a.getDaysUntilExpiry(), b.getDaysUntilExpiry())).toList();
    }

    // ── MVP 19: Leave metrics ───────────────────────────────────────────

    private HospitalAdminSummaryDTO.LeaveMetrics buildLeaveMetrics(UUID hospitalId, LocalDate date) {
        long onLeaveToday = staffAvailabilityRepository.findOnLeaveByHospitalAndDate(hospitalId, date).size();
        long upcoming = staffAvailabilityRepository.findOnLeaveByHospitalAndDateRange(
            hospitalId, date.plusDays(1), date.plusDays(7)).size();
        return HospitalAdminSummaryDTO.LeaveMetrics.builder()
            .onLeaveToday(onLeaveToday)
            .upcomingLeaveNext7Days(upcoming)
            .build();
    }

    // ── MVP 21: Bed occupancy ──────────────────────────────────────────

    private HospitalAdminSummaryDTO.BedOccupancy buildBedOccupancy(UUID hospitalId) {
        List<Object[]> rows = bedRepository.countByHospitalGroupByStatus(hospitalId);
        Map<BedStatus, Long> counts = new EnumMap<>(BedStatus.class);
        for (Object[] r : rows) {
            counts.put((BedStatus) r[0], (Long) r[1]);
        }
        long occupied  = counts.getOrDefault(BedStatus.OCCUPIED, 0L);
        long available = counts.getOrDefault(BedStatus.AVAILABLE, 0L);
        long reserved  = counts.getOrDefault(BedStatus.RESERVED, 0L);
        long maintenance = counts.getOrDefault(BedStatus.MAINTENANCE, 0L)
                         + counts.getOrDefault(BedStatus.OUT_OF_SERVICE, 0L);
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        BigDecimal rate = total > 0
            ? BigDecimal.valueOf(occupied).multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(total), 1, RoundingMode.HALF_UP)
            : BigDecimal.ZERO;

        return HospitalAdminSummaryDTO.BedOccupancy.builder()
            .totalBeds(total).occupiedBeds(occupied).availableBeds(available)
            .reservedBeds(reserved).maintenanceBeds(maintenance).occupancyRate(rate)
            .build();
    }

    private List<HospitalAdminSummaryDTO.WardOccupancyRow> buildWardOccupancy(UUID hospitalId) {
        List<Object[]> rows = bedRepository.countByHospitalGroupByWardAndStatus(hospitalId);

        // Group by wardId wardName, wardType, statusCounts 
        Map<UUID, Map<String, Object>> wardMap = new LinkedHashMap<>();
        for (Object[] r : rows) {
            UUID wardId = (UUID) r[0];
            wardMap.computeIfAbsent(wardId, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", r[1]);
                m.put("type", ((WardType) r[2]).name());
                m.put(KEY_COUNTS, new EnumMap<>(BedStatus.class));
                return m;
            });
            @SuppressWarnings("unchecked")
            Map<BedStatus, Long> c = (Map<BedStatus, Long>) wardMap.get(wardId).get(KEY_COUNTS);
            c.put((BedStatus) r[3], (Long) r[4]);
        }

        List<HospitalAdminSummaryDTO.WardOccupancyRow> result = new ArrayList<>();
        for (var entry : wardMap.entrySet()) {
            UUID wardId = entry.getKey();
            Map<String, Object> data = entry.getValue();
            @SuppressWarnings("unchecked")
            Map<BedStatus, Long> counts = (Map<BedStatus, Long>) data.get(KEY_COUNTS);
            long occupied  = counts.getOrDefault(BedStatus.OCCUPIED, 0L);
            long avail     = counts.getOrDefault(BedStatus.AVAILABLE, 0L);
            long total     = counts.values().stream().mapToLong(Long::longValue).sum();
            BigDecimal rate = total > 0
                ? BigDecimal.valueOf(occupied).multiply(BigDecimal.valueOf(100))
                    .divide(BigDecimal.valueOf(total), 1, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
            result.add(HospitalAdminSummaryDTO.WardOccupancyRow.builder()
                .wardId(wardId.toString())
                .wardName((String) data.get("name"))
                .wardType((String) data.get("type"))
                .totalBeds(total).occupiedBeds(occupied).availableBeds(avail)
                .occupancyRate(rate)
                .build());
        }
        return result;
    }

    /**
     * QA D144: a grouped date column comes back as java.sql.Date from one query and
     * as LocalDate from another (Hibernate 7 maps CAST(... AS date) to LocalDate), so
     * a hard cast answered 500 for any hospital that had rows. Accept every shape.
     */
    static LocalDate asLocalDate(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LocalDate localDate) {
            return localDate;
        }
        if (value instanceof LocalDateTime localDateTime) {
            return localDateTime.toLocalDate();
        }
        if (value instanceof java.sql.Date sqlDate) {
            return sqlDate.toLocalDate();
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toLocalDateTime().toLocalDate();
        }
        if (value instanceof java.util.Date date) {
            return date.toInstant().atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        }
        return LocalDate.parse(value.toString());
    }

}
