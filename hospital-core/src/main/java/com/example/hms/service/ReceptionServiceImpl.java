package com.example.hms.service;

import com.example.hms.service.billing.CheckInVisitType;
import com.example.hms.service.i18n.NotificationText;
import com.example.hms.utility.ElapsedTime;
import com.example.hms.utility.PatientMatchKeys;
import com.example.hms.enums.AppointmentStatus;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.EncounterStatus;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.SlotStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.CheckInRequestDTO;
import com.example.hms.payload.dto.CheckInResponseDTO;
import com.example.hms.model.Appointment;
import com.example.hms.model.AppointmentWaitlist;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.PatientInsurance;
import com.example.hms.service.billing.CoverageOrder;
import com.example.hms.service.billing.InvoiceCoverageService;
import com.example.hms.service.billing.TariffResolver;
import com.example.hms.service.billing.CheckInTariff;
import com.example.hms.model.Staff;
import com.example.hms.model.scheduling.AppointmentSlot;
import com.example.hms.payload.dto.DuplicateCandidateDTO;
import com.example.hms.payload.dto.EligibilityAttestationRequestDTO;
import com.example.hms.payload.dto.FlowBoardDTO;
import com.example.hms.payload.dto.FrontDeskPatientSnapshotDTO;
import com.example.hms.payload.dto.InsuranceIssueDTO;
import com.example.hms.payload.dto.ReceptionDashboardSummaryDTO;
import com.example.hms.payload.dto.ReceptionQueueItemDTO;
import com.example.hms.payload.dto.WaitlistEntryRequestDTO;
import com.example.hms.payload.dto.WaitlistEntryResponseDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.AppointmentWaitlistRepository;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientInsuranceRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.scheduling.AppointmentSlotRepository;
import com.example.hms.payload.dto.scheduling.AppointmentSlotDTO;
import com.example.hms.service.scheduling.PatientOutreachNotifier;
import com.example.hms.service.scheduling.SlotInventoryService;
import com.example.hms.utility.DisplayDates;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ReceptionServiceImpl implements ReceptionService {

    /** QA D1295 class: a patient's invoices at one hospital, all of them, newest first. */
    public static final Pageable EVERY_INVOICE_NEWEST_FIRST =
        Pageable.unpaged(Sort.by(Sort.Direction.DESC, "invoiceDate", "id"));
    private static final String WAITLIST_ENTRY_NOT_FOUND_KEY = "waitlist.entry.notFound";


    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm");
    private static final String WAITLIST_STATUS_WAITING = "WAITING";
    private static final String WAITLIST_STATUS_OFFERED = "OFFERED";
    private static final String WAITLIST_STATUS_CLOSED = "CLOSED";
    /** How far a slot's hold end may be from the offer's expiry and still be that offer's hold. */
    private static final long OFFER_HOLD_TOLERANCE_MINUTES = 2;
    private static final int DEFAULT_OFFER_HOURS = 48;
    private static final String STATUS_ARRIVED = "ARRIVED";
    private static final String STATUS_WALK_IN = "WALK_IN";
    private static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String STATUS_LEFT_WITHOUT_BEING_SEEN = "LEFT_WITHOUT_BEING_SEEN";
    private static final String STATUS_NO_SHOW = "NO_SHOW";
    private static final String ENTITY_TYPE_ENCOUNTER = "ENCOUNTER";

    private final AppointmentRepository appointmentRepo;
    private final com.example.hms.service.i18n.PatientLocaleResolver patientLocaleResolver;
    private final EncounterRepository encounterRepo;
    private final PatientInsuranceRepository insuranceRepo;
    private final BillingInvoiceRepository invoiceRepo;
    private final PatientRepository patientRepo;
    private final com.example.hms.repository.PatientHospitalRegistrationRepository registrationRepo;
    private final AppointmentWaitlistRepository waitlistRepo;
    private final HospitalRepository hospitalRepo;
    private final DepartmentRepository departmentRepo;
    private final StaffRepository staffRepo;
    private final AuditEventLogService auditEventLogService;
    private final com.example.hms.repository.UserRepository userRepo;
    private final com.example.hms.service.TreatmentConsentService treatmentConsentService;
    /** QA D1591: the consent the patient gave at pre-check-in, read by the queue and the check-in. */
    private final com.example.hms.repository.PatientTreatmentConsentRepository consentRepo;
    private final AppointmentSlotRepository slotRepo;
    private final SlotInventoryService slotInventoryService;
    private final PatientOutreachNotifier outreachNotifier;
    private final MessageSource messageSource;
    private final com.example.hms.service.BillingInvoiceService billingInvoiceService;
    private final com.example.hms.service.support.PatientOrganisationBoundary organisationBoundary;
    /** QA D788: the flow board's "completed" drop is a check-out. Lazy: EncounterService is a large graph. */
    private final org.springframework.beans.factory.ObjectProvider<EncounterService> encounterServiceProvider;

    /** Outreach has no request locale — explicit config, French by default. */
    @Value("${hms.scheduling.outreach.locale:fr}")
    private String outreachLocale;

    // ── MVP 9: Dashboard Summary ─────────────────────────────────────────────

    /**
     * QA D1400 + D1401: every number on the strip is a count of the rows the
     * queue shows, read through {@link ReceptionQueueFilters}: the same rows,
     * the same computed status, the same rule as the filter the card opens.
     * It used to count encounters by their raw status (47 against the queue's
     * 102 ARRIVED: triage and waiting-for-physician were left out).
     */
    @Override
    public ReceptionDashboardSummaryDTO getDashboardSummary(LocalDate date, UUID hospitalId) {
        List<VisitRow> rows = visitRows(date, hospitalId, null, null);
        long arrivedCount = countOpenedBy(rows, STATUS_ARRIVED);

        return ReceptionDashboardSummaryDTO.builder()
                .date(date)
                .hospitalId(hospitalId)
                .scheduledToday(countOpenedBy(rows, ReceptionQueueFilters.SCHEDULED))
                .arrivedCount(arrivedCount)
                // Arrived and not yet seen: an ARRIVED row is exactly that.
                .waitingCount(arrivedCount)
                .inProgressCount(countOpenedBy(rows, STATUS_IN_PROGRESS))
                .noShowCount(countOpenedBy(rows, STATUS_NO_SHOW))
                .completedCount(countOpenedBy(rows, STATUS_COMPLETED))
                .walkInCount(countOpenedBy(rows, STATUS_WALK_IN))
                // QA D6201 (r94): of these rows, the visits still open from an earlier day, by the queue's rule.
                .carriedOverCount(rows.stream().filter(row -> row.carriedOverFrom(date)).count())
                .build();
    }

    private static long countOpenedBy(List<VisitRow> rows, String filter) {
        return rows.stream().filter(row -> row.filters().contains(filter)).count();
    }

    // ── MVP 9: Queue ─────────────────────────────────────────────────────────

    @Override
    public List<ReceptionQueueItemDTO> getQueue(LocalDate date, UUID hospitalId, String status,
                                                  UUID departmentId, UUID providerId) {
        return queue(date, hospitalId, status, departmentId, providerId).items();
    }

    /** The queue's rows and the facts they were built from, for the worklists that read both. */
    private record Queue(List<ReceptionQueueItemDTO> items, DeskFacts facts) {
    }

    private Queue queue(LocalDate date, UUID hospitalId, String status, UUID departmentId, UUID providerId) {
        List<ReceptionQueueItemDTO> items = new ArrayList<>();
        List<VisitRow> rows = visitRows(date, hospitalId, departmentId, providerId);
        DeskFacts facts = deskFacts(rows, hospitalId);
        for (VisitRow row : rows) {
            if (ReceptionQueueFilters.opens(status, row.filters())) {
                ReceptionQueueItemDTO item = row.isWalkIn()
                        ? buildWalkInQueueItem(row, facts)
                        : buildQueueItem(row, hospitalId, facts);
                // QA D6201 (r94): a carried-over visit says its own day; its time alone read as today's.
                item.setVisitDate(row.visitDate());
                item.setCarriedOver(row.carriedOverFrom(date));
                items.add(item);
            }
        }
        items.sort(Comparator.comparing(i -> i.getAppointmentTime() == null ? "" : i.getAppointmentTime()));
        return new Queue(items, facts);
    }

    /**
     * Busy screens: what each row of the desk's day asks of its patient at this hospital (coverage,
     * self-pay declaration, balance, registration state) and of its appointment (pre-check-in
     * consent). With {@link ReceptionDeskReads} wired it is read once for the whole day, a handful
     * of statements; without it (a unit test) each question is asked per row, as the rule reads it.
     * Both answer every question by the same repository rule.
     */
    private interface DeskFacts {
        List<PatientInsurance> insurances(UUID patientId, UUID hospitalId);

        Optional<PatientHospitalRegistration> registration(UUID patientId, UUID hospitalId);

        boolean registrationInactive(UUID patientId, UUID hospitalId);

        boolean owes(UUID patientId, UUID hospitalId);

        boolean preCheckInConsent(UUID appointmentId);
    }

    /** One question per row, straight to the repositories. */
    private final DeskFacts perRow = new DeskFacts() {
        @Override
        public List<PatientInsurance> insurances(UUID patientId, UUID hospitalId) {
            return insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId);
        }

        @Override
        public Optional<PatientHospitalRegistration> registration(UUID patientId, UUID hospitalId) {
            return registrationRepo.findByPatientIdAndHospitalId(patientId, hospitalId);
        }

        @Override
        public boolean registrationInactive(UUID patientId, UUID hospitalId) {
            return registrationRepo.existsByPatientIdAndHospitalIdAndActiveFalse(patientId, hospitalId);
        }

        @Override
        public boolean owes(UUID patientId, UUID hospitalId) {
            return invoiceRepo.existsOutstandingBalance(patientId, hospitalId);
        }

        @Override
        public boolean preCheckInConsent(UUID appointmentId) {
            return consentRepo.existsByAppointment_IdAndSourceAndStatus(appointmentId,
                    com.example.hms.enums.TreatmentConsentSource.PRE_CHECK_IN,
                    com.example.hms.enums.TreatmentConsentStatus.ACTIVE);
        }
    };

    private DeskFacts deskFacts(List<VisitRow> rows, UUID hospitalId) {
        if (deskReads == null || hospitalId == null || rows.isEmpty()) {
            return perRow;
        }
        Set<UUID> patientIds = new java.util.LinkedHashSet<>();
        Set<UUID> preCheckedIn = new java.util.LinkedHashSet<>();
        for (VisitRow row : rows) {
            Patient patient = row.isWalkIn() ? row.encounter().getPatient() : row.appointment().getPatient();
            if (patient != null && patient.getId() != null) {
                patientIds.add(patient.getId());
            }
            if (!row.isWalkIn() && Boolean.TRUE.equals(row.appointment().getPreCheckedIn())
                    && row.appointment().getId() != null) {
                preCheckedIn.add(row.appointment().getId());
            }
        }
        Map<UUID, List<PatientInsurance>> insurances = deskReads.insurancesHeldAt(patientIds, hospitalId);
        Map<UUID, List<PatientHospitalRegistration>> registrations = deskReads.registrationsAt(patientIds, hospitalId);
        Set<UUID> owing = deskReads.owingAt(patientIds, hospitalId);
        Set<UUID> consented = preCheckedIn.isEmpty() ? Set.of() : deskReads.appointmentsWithConsent(preCheckedIn,
                com.example.hms.enums.TreatmentConsentSource.PRE_CHECK_IN,
                com.example.hms.enums.TreatmentConsentStatus.ACTIVE);
        return new DeskFacts() {
            private boolean read(UUID patientId, UUID askedHospitalId) {
                return hospitalId.equals(askedHospitalId) && patientIds.contains(patientId);
            }

            @Override
            public List<PatientInsurance> insurances(UUID patientId, UUID askedHospitalId) {
                return read(patientId, askedHospitalId) ? insurances.get(patientId)
                        : perRow.insurances(patientId, askedHospitalId);
            }

            @Override
            public Optional<PatientHospitalRegistration> registration(UUID patientId, UUID askedHospitalId) {
                List<PatientHospitalRegistration> held = read(patientId, askedHospitalId)
                        ? registrations.get(patientId) : null;
                // More than one registration here is the single read's own failure: let it say so.
                if (held == null || held.size() > 1) {
                    return perRow.registration(patientId, askedHospitalId);
                }
                return held.stream().findFirst();
            }

            @Override
            public boolean registrationInactive(UUID patientId, UUID askedHospitalId) {
                return read(patientId, askedHospitalId)
                        ? registrations.get(patientId).stream().anyMatch(registration -> !registration.isActive())
                        : perRow.registrationInactive(patientId, askedHospitalId);
            }

            @Override
            public boolean owes(UUID patientId, UUID askedHospitalId) {
                return read(patientId, askedHospitalId) ? owing.contains(patientId)
                        : perRow.owes(patientId, askedHospitalId);
            }

            @Override
            public boolean preCheckInConsent(UUID appointmentId) {
                return preCheckedIn.contains(appointmentId) ? consented.contains(appointmentId)
                        : perRow.preCheckInConsent(appointmentId);
            }
        };
    }

    /**
     * One row of the desk's day: a booked visit (with its encounter, once it
     * has one) or a walk-in (an encounter with no appointment), its computed
     * status, and the filters that open it. The summary, the queue, the flow
     * board and the panels all read these, so they cannot disagree.
     */
    private record VisitRow(Appointment appointment, Encounter encounter, String status, Set<String> filters) {
        boolean isWalkIn() {
            return appointment == null;
        }

        /** The day of the visit: its appointment's, or a walk-in's arrival day. */
        LocalDate visitDate() {
            if (appointment != null && appointment.getAppointmentDate() != null) {
                return appointment.getAppointmentDate();
            }
            return encounter != null && encounter.getEncounterDate() != null
                    ? encounter.getEncounterDate().toLocalDate() : null;
        }

        /**
         * QA D6201 (r94): a visit of an earlier day the queue carries because it is still open (QA D1021). The
         * ONE rule the row's flag, its shown date and the summary's count read.
         */
        boolean carriedOverFrom(LocalDate day) {
            LocalDate visit = visitDate();
            return day != null && visit != null && visit.isBefore(day);
        }
    }

    private List<VisitRow> visitRows(LocalDate date, UUID hospitalId, UUID departmentId, UUID providerId) {
        // QA D1021: today's queue also carries the visits still open from an
        // earlier day (a walk-in at 23:57, a late check-in): they used to drop
        // off at midnight, still ARRIVED, and the desk could neither close
        // them nor mark them left-without-being-seen.
        List<Encounter> carried = carriedOverVisits(hospitalId, date);
        List<Appointment> appointments = applyQueueFilters(
                withCarriedAppointments(appointmentRepo.findByHospital_IdAndAppointmentDate(hospitalId, date), carried),
                departmentId, providerId);

        Map<UUID, Encounter> encounterByApptId = buildEncounterMap(appointments);
        List<VisitRow> rows = new ArrayList<>();
        for (Appointment appt : appointments) {
            Encounter encounter = encounterByApptId.get(appt.getId());
            String computed = computeStatus(appt, encounter);
            rows.add(new VisitRow(appt, encounter, computed, ReceptionQueueFilters.of(computed, false)));
        }
        for (Encounter walkIn : walkInsShownOn(hospitalId, date, carried)) {
            String computed = computeWalkInStatus(walkIn);
            rows.add(new VisitRow(null, walkIn, computed, ReceptionQueueFilters.of(computed, true)));
        }
        return rows;
    }

    // ── MVP 9: Patient Snapshot ───────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<com.example.hms.payload.dto.ReceptionOpenVisitDTO> getOpenVisit(UUID patientId,
                                                                                           UUID hospitalId) {
        if (hospitalId == null) {
            throw new com.example.hms.exception.HospitalScopeRefusedException(
                "Select a hospital: this action needs one hospital and the request is in global view.");
        }
        if (!registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)) {
            throw new ResourceNotFoundException("patient.notfound", patientId);
        }
        return encounterRepo.findFirstByPatient_IdAndHospital_IdAndStatusInOrderByEncounterDateDesc(
                patientId, hospitalId, OPEN_VISIT_STATUSES)
            .map(visit -> new com.example.hms.payload.dto.ReceptionOpenVisitDTO(
                visit.getEncounterDate(), visit.getDepartment() == null ? null : visit.getDepartment().getName(),
                visit.getDepartment() == null ? null : visit.getDepartment().getId(),
                visit.getEncounterType() == null ? null : visit.getEncounterType().name(),
                visit.getStatus() == null ? null : visit.getStatus().name()));
    }

    @Override
    public FrontDeskPatientSnapshotDTO getPatientSnapshot(UUID patientId, UUID hospitalId) {
        return getPatientSnapshot(patientId, hospitalId, null);
    }

    @Override
    public FrontDeskPatientSnapshotDTO getPatientSnapshot(UUID patientId, UUID hospitalId, UUID appointmentId) {
        return getPatientSnapshot(patientId, hospitalId, appointmentId, CheckInVisitType.CONSULTATION);
    }

    @Override
    public FrontDeskPatientSnapshotDTO getPatientSnapshot(UUID patientId, UUID hospitalId, UUID appointmentId,
                                                         CheckInVisitType visitType) {
        // QA D4284: the desk snapshot is one hospital's (its record number,
        // insurance, balance). In global view there is none: the same « select
        // a hospital » refusal as every other one-hospital action, not a 500.
        if (hospitalId == null) {
            throw new com.example.hms.exception.HospitalScopeRefusedException(
                "Select a hospital: this action needs one hospital and the request is in global view.");
        }
        // Unscoped lookup plus an explicit registration check — the pattern
        // PatientRepository.findByIdUnscoped's javadoc prescribes.
        //
        // The tenant-scoped findById filters on Patient.hospital_id, which is
        // the hospital the patient was FIRST registered at. A patient
        // registered here but originally seen elsewhere therefore vanished,
        // and the front desk got "Patient not found" for somebody standing in
        // front of them. Cross-hospital registration is a shipped feature
        // (#429), so this was not an edge case.
        Patient patient = patientRepo.findByIdUnscoped(patientId)
                .orElseThrow(() -> new ResourceNotFoundException("patient.notfound", patientId));
        // Access control is the caller's job once the scope filter is off.
        // 404-not-403: a patient at another hospital reads the same as one
        // that does not exist.
        if (hospitalId != null && !registrationRepo.existsByPatientIdAndHospitalId(patientId, hospitalId)) {
            throw new ResourceNotFoundException("patient.notfound", patientId);
        }

        // MRN from hospital registration
        String mrn = patient.getHospitalRegistrations().stream()
                .filter(r -> r.getHospital() != null && hospitalId.equals(r.getHospital().getId()))
                .map(PatientHospitalRegistration::getMrn)
                .findFirst()
                .orElse(null);

        // Insurance
        List<PatientInsurance> insurances = insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId);
        LocalDate today = LocalDate.now();
        boolean hasActive = insurances.stream()
                .anyMatch(i -> CoverageOrder.inForceOn(i, today));
        // QA D3250: the desk shows and attests the coverage an invoice bills, by the CoverageOrder rule.
        // A single coverage in force is the one that applies, flagged primary or not.
        boolean hasPrimary = !insurances.isEmpty() && !CoverageOrder.ambiguous(insurances, today)
                && (CoverageOrder.first(insurances, today).isPresent() || CoverageOrder.hasPrimary(insurances));
        PatientInsurance primary = deskCoverage(patientId, hospitalId, insurances, today);
        if (primary == null) {
            primary = snapshotCoverage(insurances);
        }
        CheckInCoverage checkIn = checkInCoverage(patientId, hospitalId, today,
                checkedInAppointment(appointmentId, patientId, hospitalId), visitType);

        // QA R97-01: the self-pay declaration, read by the rule the worklist uses.
        PatientHospitalRegistration selfPayRow = hospitalId == null ? null
                : registrationRepo.findByPatientIdAndHospitalId(patientId, hospitalId).orElse(null);
        boolean selfPay = SelfPayStanding.selfPay(insurances,
                selfPayRow != null && SelfPayStanding.stands(selfPayRow.getSelfPayDeclaredAt(), insurances), today);

        FrontDeskPatientSnapshotDTO.InsuranceSummary insuranceSummary = FrontDeskPatientSnapshotDTO.InsuranceSummary.builder()
                .selfPay(selfPay)
                .selfPayDeclaredAt(selfPay ? selfPayRow.getSelfPayDeclaredAt() : null)
                .insuranceId(primary != null ? primary.getId() : null)
                .hasActiveCoverage(hasActive)
                .primaryPayer(primary != null ? primary.getProviderName() : null)
                .policyNumber(primary != null ? primary.getPolicyNumber() : null)
                .expiresOn(primary != null ? primary.getExpirationDate() : null)
                .expired(primary != null && primary.getExpirationDate() != null && primary.getExpirationDate().isBefore(today))
                .hasPrimary(hasPrimary)
                .verifiedAt(primary != null ? primary.getVerifiedAt() : null)
                .verifiedBy(primary != null ? primary.getVerifiedBy() : null)
                .verifiedByName(primary != null
                        ? new com.example.hms.service.support.UserDisplayNames(userRepo).ofUsername(primary.getVerifiedBy())
                        : null)
                // QA D3258: what the check-in dialog shows: payer, plan, validity and the suggested copay.
                .payerName(checkIn.quote() != null ? checkIn.quote().payerName() : null)
                .planName(checkIn.quote() != null ? checkIn.quote().planName() : null)
                .effectiveFrom(primary != null ? primary.getEffectiveDate() : null)
                .coveragePercent(checkIn.quote() != null ? checkIn.quote().defaultPercent() : null)
                .consultationFee(checkIn.fee())
                .consultationLabel(checkIn.label())
                .suggestedPayerShare(checkIn.quote() != null ? checkIn.quote().payerShare() : null)
                .suggestedCopay(checkIn.suggestedCopay())
                .build();

        // Billing
        List<BillingInvoice> openInvoices = openInvoicesOf(patientId, hospitalId);
        BigDecimal totalBalance = openInvoices.stream()
                .map(this::balanceDue)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // QA D3985 (r77): a pharmacy fill that left « à facturer » and is not settled is owed too (1 500 F was
        // invisible at the desk): counted in the balance, named apart, and it raises the balance alert.
        com.example.hms.service.pharmacy.PatientPharmacyCredit.Due pharmacyDue = pharmacyCredit != null
                ? pharmacyCredit.of(patientId, hospitalId)
                : com.example.hms.service.pharmacy.PatientPharmacyCredit.Due.NONE;
        FrontDeskPatientSnapshotDTO.BillingSummary billingSummary = FrontDeskPatientSnapshotDTO.BillingSummary.builder()
                .openInvoiceCount(openInvoices.size())
                .invoiceBalanceDue(totalBalance)
                .pharmacyCreditCount(pharmacyDue.count())
                .pharmacyCreditDue(pharmacyDue.amount())
                .totalBalanceDue(totalBalance.add(pharmacyDue.amount()))
                .build();

        // Alert flags
        boolean incompleteDemographics = patient.getPhoneNumberPrimary() == null || patient.getAddress() == null;
        FrontDeskPatientSnapshotDTO.AlertFlags alerts = FrontDeskPatientSnapshotDTO.AlertFlags.builder()
                .incompleteDemographics(incompleteDemographics)
                // QA R97-01: a patient who declared they pay for their own care is not flagged.
                .missingInsurance(insurances.isEmpty() && !selfPay)
                .expiredInsurance(!insurances.isEmpty() && !hasActive && !selfPay)
                .noPrimaryInsurance(!insurances.isEmpty() && !hasPrimary)
                .outstandingBalance(!openInvoices.isEmpty() || pharmacyDue.count() > 0)
                .pharmacyCreditDue(pharmacyDue.count() > 0)
                .build();

        return FrontDeskPatientSnapshotDTO.builder()
                .patientId(patientId)
                .fullName(patient.getFullName())
                .mrn(mrn)
                .dob(patient.getDateOfBirth())
                .phone(patient.getPhoneNumberPrimary())
                .email(patient.getEmail())
                // QA D1074: a legacy pipe-joined composite shows its street lines.
                .address(com.example.hms.utility.PatientAddressText.display(
                        patient.getAddress(), patient.getAddressLine1(), patient.getAddressLine2()))
                .insurance(insuranceSummary)
                .billing(billingSummary)
                .alerts(alerts)
                .build();
    }

    // ── MVP 10: Insurance Issues ──────────────────────────────────────────────

    /**
     * QA D1401: the rows the queue flags, one for one: walk-ins and carried
     * visits too. It used to read only the day's appointments (9 against 166
     * flagged rows).
     */
    @Override
    public List<InsuranceIssueDTO> getInsuranceIssues(LocalDate date, UUID hospitalId) {
        LocalDate today = LocalDate.now();
        Queue queue = queue(date, hospitalId, ReceptionQueueFilters.ALL, null, null);
        DeskFacts facts = queue.facts();
        return queue.items().stream()
                .filter(ReceptionQueueItemDTO::isHasInsuranceIssue)
                .map(item -> {
                    List<PatientInsurance> insurances = facts.insurances(item.getPatientId(), hospitalId);
                    return buildInsuranceIssueItem(item, SelfPayStanding.issueOf(insurances,
                            selfPayDeclared(item.getPatientId(), hospitalId, insurances, facts), today), insurances);
                })
                .toList();
    }

    /** QA R97-01: the registration's self-pay declaration; false for a patient not registered here. */
    private boolean selfPayDeclared(UUID patientId, UUID hospitalId, List<PatientInsurance> insurances,
                                    DeskFacts facts) {
        if (patientId == null || hospitalId == null) {
            return false;
        }
        return facts.registration(patientId, hospitalId)
                .map(registration -> SelfPayStanding.stands(registration.getSelfPayDeclaredAt(), insurances))
                .orElse(false);
    }

    /**
     * QA R97-01: the patient declares at the desk that they have no insurance and pay for their own care here.
     * They leave the insurance-problem worklist until a coverage is recorded; the declaration is withdrawn the
     * same way it was made, and both are on the audit trail.
     */
    @Override
    @Transactional
    public void declareSelfPay(UUID patientId, UUID hospitalId, String actorUsername) {
        PatientHospitalRegistration registration = selfPayRegistration(patientId, hospitalId);
        List<PatientInsurance> insurances = insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId,
                hospitalId);
        if (SelfPayStanding.hasCoverageInForce(insurances, LocalDate.now())) {
            // A coverage in force is billed: « nobody else pays » cannot be recorded next to it.
            throw new com.example.hms.exception.FieldBusinessException("patientId", "reception.selfPay.coverageInForce");
        }
        // A declaration a later coverage replaced no longer stands: declaring again writes a new one.
        if (!SelfPayStanding.stands(registration.getSelfPayDeclaredAt(), insurances)) {
            registration.setSelfPayDeclaredAt(LocalDateTime.now());
            registration.setSelfPayDeclaredBy(userRepo.findByUsername(actorUsername).map(u -> u.getId()).orElse(null));
            registrationRepo.save(registration);
            auditSelfPay(patientId, actorUsername, "Self-pay declared at the front desk: the patient has no insurance "
                    + "and pays for their own care at this hospital.");
        }
    }

    @Override
    @Transactional
    public void withdrawSelfPay(UUID patientId, UUID hospitalId, String actorUsername) {
        PatientHospitalRegistration registration = selfPayRegistration(patientId, hospitalId);
        if (registration.getSelfPayDeclaredAt() != null) {
            registration.setSelfPayDeclaredAt(null);
            registration.setSelfPayDeclaredBy(null);
            registrationRepo.save(registration);
            auditSelfPay(patientId, actorUsername, "Self-pay declaration withdrawn at the front desk.");
        }
    }

    private PatientHospitalRegistration selfPayRegistration(UUID patientId, UUID hospitalId) {
        if (hospitalId == null) {
            throw new com.example.hms.exception.FieldBusinessException("hospitalId", "reception.selfPay.hospitalRequired");
        }
        return registrationRepo.findByPatientIdAndHospitalId(patientId, hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("patient.notfound", patientId));
    }

    private void auditSelfPay(UUID patientId, String actorUsername, String description) {
        auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .userName(actorUsername)
                .eventType(AuditEventType.PATIENT_UPDATE)
                .eventDescription(description)
                .resourceId(patientId.toString())
                .entityType("PATIENT")
                .status(AuditStatus.SUCCESS)
                .build());
    }

    private InsuranceIssueDTO buildInsuranceIssueItem(ReceptionQueueItemDTO item, String issueType,
                                                       List<PatientInsurance> insurances) {
        PatientInsurance relevantInsurance = CoverageOrder.first(insurances, LocalDate.now(ZoneId.systemDefault()))
                .orElse(snapshotCoverage(insurances));
        return InsuranceIssueDTO.builder()
                .appointmentId(item.getAppointmentId())
                .encounterId(item.getEncounterId())
                .patientId(item.getPatientId())
                .patientName(item.getPatientName())
                .mrn(item.getMrn())
                .appointmentTime(item.getAppointmentTime())
                .issueType(issueType)
                .clinicianName(item.getProviderName())
                .departmentName(item.getDepartmentName())
                .insurance(mapInsuranceDto(relevantInsurance))
                .build();
    }

    private com.example.hms.patient.dto.PatientInsuranceDto mapInsuranceDto(PatientInsurance ins) {
        if (ins == null) return null;
        com.example.hms.patient.dto.PatientInsuranceDto dto = new com.example.hms.patient.dto.PatientInsuranceDto();
        dto.setId(ins.getId());
        dto.setProviderName(ins.getProviderName());
        dto.setPolicyNumber(ins.getPolicyNumber());
        dto.setCoverageStart(ins.getEffectiveDate());
        dto.setCoverageEnd(ins.getExpirationDate());
        dto.setPrimaryPlan(ins.isPrimary());
        return dto;
    }

    // ── MVP 10: Payments Pending ──────────────────────────────────────────────

    @Override
    public List<ReceptionQueueItemDTO> getPaymentsPending(LocalDate date, UUID hospitalId) {
        List<ReceptionQueueItemDTO> rows = getQueue(date, hospitalId, ReceptionQueueFilters.ALL, null, null).stream()
                .filter(ReceptionQueueItemDTO::isHasOutstandingBalance)
                .toList();
        // QA D4236 (r81): each row says what is owed and on which invoice, read once per patient.
        java.util.Map<UUID, List<BillingInvoice>> openByPatient = new java.util.HashMap<>();
        if (deskReads != null && hospitalId != null && !rows.isEmpty()) {
            // Busy screens: every owing patient's invoices in one read, each patient's in the single read's order.
            deskReads.invoicesAt(rows.stream().map(ReceptionQueueItemDTO::getPatientId).toList(), hospitalId,
                    EVERY_INVOICE_NEWEST_FIRST.getSort())
                .forEach((patientId, invoices) -> openByPatient.put(patientId, stillOpen(invoices)));
        }
        for (ReceptionQueueItemDTO row : rows) {
            List<BillingInvoice> open = openByPatient.computeIfAbsent(row.getPatientId(),
                    patientId -> openInvoicesOf(patientId, hospitalId));
            row.setOpenInvoiceCount(open.size());
            row.setBalanceDue(open.stream().map(this::balanceDue).reduce(BigDecimal.ZERO, BigDecimal::add));
            row.setOldestOpenInvoiceNumber(open.isEmpty() ? null : open.get(open.size() - 1).getInvoiceNumber());
        }
        return rows;
    }

    /** The patient's invoices here that still ask the patient for money, the newest first. */
    private List<BillingInvoice> openInvoicesOf(UUID patientId, UUID hospitalId) {
        // QA D1295 class: every invoice of the patient here, not an unordered first 100.
        org.springframework.data.domain.Page<BillingInvoice> page = invoiceRepo.findByPatient_IdAndHospital_Id(
                patientId, hospitalId, EVERY_INVOICE_NEWEST_FIRST);
        if (page == null) {
            return List.of();
        }
        return stillOpen(page.getContent());
    }

    /** Of a patient's invoices, newest first, those that still ask the patient for money, in that order. */
    private List<BillingInvoice> stillOpen(List<BillingInvoice> invoices) {
        return invoices.stream()
                .filter(inv -> inv.getStatus() != InvoiceStatus.PAID
                        && inv.getStatus() != InvoiceStatus.CANCELLED
                        && inv.getStatus() != InvoiceStatus.DRAFT)
                .filter(inv -> balanceDue(inv).compareTo(BigDecimal.ZERO) > 0)
                .toList();
    }

    // ── MVP 10: Flow Board ────────────────────────────────────────────────────

    @Override
    public FlowBoardDTO getFlowBoard(LocalDate date, UUID hospitalId, UUID departmentId) {
        List<ReceptionQueueItemDTO> all = getQueue(date, hospitalId, ReceptionQueueFilters.ALL, departmentId, null);
        return FlowBoardDTO.builder()
                .scheduled(filterByStatus(all, "SCHEDULED"))
                .confirmed(filterByStatus(all, "CONFIRMED"))
                .arrived(filterByStatus(all, STATUS_ARRIVED))
                .inProgress(filterByStatus(all, STATUS_IN_PROGRESS))
                .noShow(filterByStatus(all, STATUS_NO_SHOW))
                .completed(filterByStatus(all, STATUS_COMPLETED))
                .walkIn(filterByStatus(all, STATUS_WALK_IN))
                .build();
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    private String computeStatus(Appointment appt, Encounter encounter) {
        // Round 13: a patient who walked out is shown as such, not as the
        // appointment's CANCELLED the close-unseen also writes.
        if (encounter != null && encounter.getStatus() == EncounterStatus.LEFT_WITHOUT_BEING_SEEN) {
            return STATUS_LEFT_WITHOUT_BEING_SEEN;
        }
        if (appt.getStatus() == AppointmentStatus.NO_SHOW) return STATUS_NO_SHOW;
        if (appt.getStatus() == AppointmentStatus.CANCELLED) return STATUS_CANCELLED;
        if (appt.getStatus() == AppointmentStatus.COMPLETED && encounter == null) return STATUS_COMPLETED;
        if (encounter == null) return appt.getStatus().name();
        return switch (encounter.getStatus()) {
            case ARRIVED -> STATUS_ARRIVED;
            case TRIAGE, WAITING_FOR_PHYSICIAN -> STATUS_ARRIVED;
            case IN_PROGRESS, AWAITING_RESULTS -> STATUS_IN_PROGRESS;
            case READY_FOR_DISCHARGE -> STATUS_IN_PROGRESS;
            case COMPLETED -> STATUS_COMPLETED;
            case CANCELLED -> STATUS_CANCELLED;
            case LEFT_WITHOUT_BEING_SEEN -> STATUS_LEFT_WITHOUT_BEING_SEEN;
            default -> appt.getStatus().name();
        };
    }

    private ReceptionQueueItemDTO buildQueueItem(VisitRow row, UUID hospitalId, DeskFacts facts) {
        Appointment appt = row.appointment();
        Encounter encounter = row.encounter();
        Patient p = appt.getPatient();
        UUID pid = p.getId();

        String insuranceIssue = ReceptionQueueFilters.expectedAtTheDesk(row.status())
                ? detectInsuranceIssue(pid, hospitalId, facts) : null;
        return ReceptionQueueItemDTO.builder()
                .appointmentId(appt.getId())
                .patientId(pid)
                .patientName(p.getFullName())
                // QA D239: the MRN at this hospital, and the booked reason
                // (else what triage recorded); both were hard-wired to null.
                .mrn(p.getMrnForHospital(hospitalId))
                .dateOfBirth(p.getDateOfBirth())
                .appointmentTime(appt.getStartTime() != null ? appt.getStartTime().format(TIME_FMT) : null)
                .providerName(providerName(appt))
                .departmentName(appt.getDepartment() != null ? appt.getDepartment().getName() : null)
                .appointmentReason(visitReason(appt, encounter))
                .deskAppointmentReason(deskVisitReason(appt, encounter))
                .status(row.status())
                .queueFilters(List.copyOf(row.filters()))
                .waitMinutes(computeWaitMinutes(encounter))
                .encounterId(encounter != null ? encounter.getId() : null)
                .hasInsuranceIssue(insuranceIssue != null)
                .insuranceIssueType(insuranceIssue)
                .hasOutstandingBalance(facts.owes(pid, hospitalId))
                // QA D1489: the row does not offer a check-in that can only be refused.
                .patientDeceased(com.example.hms.service.support.DeceasedPatientGuard.careBlocked(p))
                .registrationInactive(ReceptionQueueFilters.expectedAtTheDesk(row.status())
                        && facts.registrationInactive(pid, hospitalId))
                // QA D1591: what the patient did at pre-check-in, consent included.
                .preCheckedIn(Boolean.TRUE.equals(appt.getPreCheckedIn()))
                .preCheckinTimestamp(Boolean.TRUE.equals(appt.getPreCheckedIn()) ? appt.getPreCheckinTimestamp() : null)
                .preCheckInConsent(Boolean.TRUE.equals(appt.getPreCheckedIn())
                        && facts.preCheckInConsent(appt.getId()))
                .build();
    }

    private ReceptionQueueItemDTO buildWalkInQueueItem(VisitRow row, DeskFacts facts) {
        Encounter walkIn = row.encounter();
        Patient p = walkIn.getPatient();
        UUID walkInHospitalId = walkIn.getHospital() != null ? walkIn.getHospital().getId() : null;
        int waitMins = 0;
        if (walkIn.getStatus() != null && walkIn.getStatus().isWaitingForCare()) {
            // QA D1039 class: from the arrival, never from the visit day's midnight.
            waitMins = (int) com.example.hms.utility.EncounterWait.minutes(walkIn, LocalDateTime.now(java.time.ZoneId.systemDefault()));
        }
        String insuranceIssue = walkInHospitalId != null && ReceptionQueueFilters.expectedAtTheDesk(row.status())
                ? detectInsuranceIssue(p.getId(), walkInHospitalId, facts) : null;
        return ReceptionQueueItemDTO.builder()
                .appointmentId(null)
                .patientId(p.getId())
                .patientName(p.getFullName())
                .mrn(p.getMrnForHospital(walkInHospitalId))
                .dateOfBirth(p.getDateOfBirth())
                .appointmentTime(walkIn.getEncounterDate() != null
                        ? walkIn.getEncounterDate().toLocalTime().format(TIME_FMT) : null)
                .providerName(walkIn.getStaff() != null
                        ? walkIn.getStaff().getUser().getFirstName() + " " + walkIn.getStaff().getUser().getLastName()
                        : null)
                .departmentName(walkIn.getDepartment() != null ? walkIn.getDepartment().getName() : null)
                .appointmentReason(walkInReason(walkIn))
                .deskAppointmentReason(notBlank(walkIn.getDeskChiefComplaint()) ? walkIn.getDeskChiefComplaint() : null)
                .status(row.status())
                .queueFilters(List.copyOf(row.filters()))
                .waitMinutes(waitMins)
                .encounterId(walkIn.getId())
                .hasInsuranceIssue(insuranceIssue != null)
                .insuranceIssueType(insuranceIssue)
                .hasOutstandingBalance(walkInHospitalId != null && facts.owes(p.getId(), walkInHospitalId))
                .build();
    }

    /**
     * QA D944: a walk-in's reason is its chief complaint, else nothing: the
     * queue shows its own translated placeholder. It used to be the English
     * literal "Walk-in" in every language. Never the encounter notes: those
     * are the clinician's, written during the visit, and not the desk's.
     */
    static String walkInReason(Encounter walkIn) {
        return notBlank(walkIn.getChiefComplaint()) ? walkIn.getChiefComplaint() : null;
    }

    /** QA D239: the booked reason, else the chief complaint triage recorded, else the booking notes. */
    static String visitReason(Appointment appt, Encounter encounter) {
        if (notBlank(appt.getReason())) return appt.getReason();
        if (encounter != null && notBlank(encounter.getChiefComplaint())) return encounter.getChiefComplaint();
        return notBlank(appt.getNotes()) ? appt.getNotes() : null;
    }

    /**
     * RCPT-CLIN (user decision 2026-11-06): the same row as a receptionist reads it. The booked
     * reason, else what the desk itself typed, else the booking notes; never triage's complaint.
     */
    static String deskVisitReason(Appointment appt, Encounter encounter) {
        if (notBlank(appt.getReason())) return appt.getReason();
        if (encounter != null && notBlank(encounter.getDeskChiefComplaint())) return encounter.getDeskChiefComplaint();
        return notBlank(appt.getNotes()) ? appt.getNotes() : null;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private String providerName(Appointment appt) {
        if (appt.getStaff() == null || appt.getStaff().getUser() == null) return null;
        return appt.getStaff().getUser().getFirstName() + " " + appt.getStaff().getUser().getLastName();
    }

    private List<Appointment> applyQueueFilters(List<Appointment> appointments,
                                                 UUID departmentId, UUID providerId) {
        if (departmentId != null) {
            appointments = appointments.stream()
                    .filter(a -> a.getDepartment() != null && departmentId.equals(a.getDepartment().getId()))
                    .toList();
        }
        if (providerId != null) {
            appointments = appointments.stream()
                    .filter(a -> a.getStaff() != null && providerId.equals(a.getStaff().getId()))
                    .toList();
        }
        return appointments;
    }

    /** QA D1021: the statuses of a visit nobody has finished with yet. */
    static final Set<EncounterStatus> OPEN_VISIT_STATUSES = EnumSet.of(
            EncounterStatus.ARRIVED, EncounterStatus.TRIAGE, EncounterStatus.WAITING_FOR_PHYSICIAN,
            EncounterStatus.IN_PROGRESS, EncounterStatus.AWAITING_RESULTS, EncounterStatus.READY_FOR_DISCHARGE);

    /**
     * QA D1021: the visits begun on an earlier day and still open, shown on
     * today's queue, board and counts. Only for today: a past or future day
     * shows what happened on it.
     */
    private List<Encounter> carriedOverVisits(UUID hospitalId, LocalDate date) {
        if (hospitalId == null || date == null) {
            return List.of();
        }
        // "Today" is the hospital's calendar day (its organisation's zone),
        // the day the desk asked for, not the server's.
        LocalDate hospitalToday = com.example.hms.utility.HospitalCalendar.today(
                hospitalRepo.findById(hospitalId).orElse(null), java.time.Clock.systemDefaultZone());
        if (!date.equals(hospitalToday)) {
            return List.of();
        }
        return encounterRepo.findOpenStartedBefore(hospitalId, date.atStartOfDay(), OPEN_VISIT_STATUSES);
    }

    /** The day's walk-ins plus the carried-over open ones (no appointment), each once. */
    private List<Encounter> walkInsShownOn(UUID hospitalId, LocalDate date, List<Encounter> carried) {
        List<Encounter> out = new ArrayList<>(encounterRepo.findWalkInsForHospitalAndPeriod(
                hospitalId, date.atStartOfDay(), date.plusDays(1).atStartOfDay()));
        Set<UUID> seen = out.stream().map(Encounter::getId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        for (Encounter e : carried) {
            if (e.getAppointment() == null && (e.getId() == null || seen.add(e.getId()))) {
                out.add(e);
            }
        }
        return out;
    }

    /** The day's appointments plus those whose visit was carried over, each once. */
    private static List<Appointment> withCarriedAppointments(List<Appointment> appointments, List<Encounter> carried) {
        if (carried.isEmpty()) {
            return appointments;
        }
        List<Appointment> out = new ArrayList<>(appointments);
        Set<UUID> seen = appointments.stream().map(Appointment::getId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        carried.stream().map(Encounter::getAppointment).filter(Objects::nonNull)
                .filter(a -> a.getId() == null || seen.add(a.getId()))
                .forEach(out::add);
        return out;
    }

    private Map<UUID, Encounter> buildEncounterMap(List<Appointment> appointments) {
        List<UUID> appointmentIds = appointments.stream().map(Appointment::getId).toList();
        List<Encounter> linkedEncounters = appointmentIds.isEmpty()
                ? Collections.emptyList()
                : encounterRepo.findByAppointmentIdIn(appointmentIds);
        return linkedEncounters.stream()
                .filter(e -> e.getAppointment() != null)
                .collect(Collectors.toMap(e -> e.getAppointment().getId(), e -> e, (a, b) -> a));
    }

    private String computeWalkInStatus(Encounter walkIn) {
        return switch (walkIn.getStatus()) {
            case ARRIVED, TRIAGE, WAITING_FOR_PHYSICIAN -> STATUS_ARRIVED;
            case IN_PROGRESS, AWAITING_RESULTS, READY_FOR_DISCHARGE -> STATUS_IN_PROGRESS;
            case COMPLETED -> STATUS_COMPLETED;
            // A walk-in closed without a consultation is closed: it went back
            // to the walk-in column as if it were still waiting.
            case CANCELLED -> STATUS_CANCELLED;
            case LEFT_WITHOUT_BEING_SEEN -> STATUS_LEFT_WITHOUT_BEING_SEEN;
            default -> STATUS_WALK_IN;
        };
    }

    /** The problem the queue row flags (SelfPayStanding), or null. */
    private String detectInsuranceIssue(UUID patientId, UUID hospitalId, DeskFacts facts) {
        List<PatientInsurance> insurances = facts.insurances(patientId, hospitalId);
        LocalDate today = LocalDate.now();
        // QA R97-01: one reading (SelfPayStanding), the worklist's own; a self-pay patient is no problem. The
        // declaration is read only when it can matter: no coverage in force.
        boolean declared = !SelfPayStanding.hasCoverageInForce(insurances, today)
                && selfPayDeclared(patientId, hospitalId, insurances, facts);
        return SelfPayStanding.issueOf(insurances, declared, today);
    }

    private int computeWaitMinutes(Encounter encounter) {
        // QA r117: a booked visit in triage or waiting for the doctor is shown « Arrivé » like a walk-in,
        // and waits like one; only ARRIVED was counted, so its wait read 0.
        if (encounter != null && encounter.getStatus() != null && encounter.getStatus().isWaitingForCare()) {
            // QA D1039 class: from the arrival, never from the visit day's midnight.
            return (int) com.example.hms.utility.EncounterWait.minutes(encounter, LocalDateTime.now(java.time.ZoneId.systemDefault()));
        }
        return 0;
    }

    /** Billing-money plan PR 7: what the patient owes, by the one rule (the patient's share, less what is held). */
    private BigDecimal balanceDue(BillingInvoice inv) {
        return com.example.hms.utility.InvoiceBalance.dueOf(inv);
    }

    private List<ReceptionQueueItemDTO> filterByStatus(List<ReceptionQueueItemDTO> items, String status) {
        return items.stream().filter(i -> status.equals(i.getStatus())).toList();
    }

    // ── MVP 11: Duplicate Candidate Detection ─────────────────────────────────

    /** Duplicate-check weights: offered from 40 (QA D924); the same name and birth date is 80. */
    private static final int SCORE_SAME_NAME = 50;
    /** QA D2520: a near spelling of the name. With the same birth date 65, a day off 50; alone never offered. */
    private static final int SCORE_SIMILAR_NAME = 35;
    private static final int SCORE_SAME_DOB = 30;
    /** A common family name and exact DOB is a low-confidence desk review (45), never a merge. */
    private static final int SCORE_FAMILY_NAME = 15;
    /** QA D2520: a birth date one day off; with the same name 65, with a near spelling 50. */
    private static final int SCORE_NEAR_DOB = 15;

    /**
     * QA D924: the phone number used to be ANDed with the name and the date of
     * birth, and the phone is mandatory on the form, so only a patient with the
     * same number was ever offered, and a second chart was created for
     * everyone else. Candidates are now the patients whose name matches (a
     * name + date-of-birth query first, then the name alone) OR who hold the
     * same subscriber number, all folded by {@link PatientMatchKeys} (accents,
     * phone formatting). The name scores 50, the date of birth 30 and the
     * phone 20, with 40 to be offered: a same-name record is offered even with
     * another date of birth (a transposed date must not hide it), and a shared
     * family number alone is not.
     *
     * <p>A record whose home is another organisation is proposed on its name and date of birth only: this desk
     * reads its phone masked, so the number typed neither finds nor ranks it. The registration form's match step
     * ({@code POST /patients/registration-match}) is where an identity is checked across organisations.</p>
     */
    @Override
    public List<DuplicateCandidateDTO> getDuplicateCandidates(String name, String dob, String phone,
                                                               UUID hospitalId) {
        if (hospitalId == null) {
            // No hospital, no scope: a duplicate check never crosses tenants.
            return List.of();
        }
        String namePattern = PatientMatchKeys.nameContainsPattern(name);
        // QA D1274: a birth date in any accepted format, compared as yyyy-mm-dd.
        String dobValue = PatientMatchKeys.birthDateKey(dob);
        Map<UUID, Patient> candidates = new java.util.LinkedHashMap<>();
        // The name is its own candidate source: a mistyped or transposed date
        // of birth must not hide a same-name record (the D924 class, one field
        // gating the others). The date only scores. A DOB alone (30) can never
        // reach the threshold, so it asks nothing on its own.
        if (namePattern != null && dobValue != null) {
            // Same name and same date of birth first (80, a duplicate whatever
            // the phone): a common name must not push it out of the capped
            // name-only page below (review round 8).
            patientRepo.searchPatientsExtended(
                    null, namePattern, dobValue, null, null, hospitalId, true,
                    PageRequest.of(0, 20)).getContent()
                .forEach(p -> candidates.putIfAbsent(p.getId(), p));
        }
        if (namePattern != null) {
            patientRepo.searchPatientsExtended(
                    null, namePattern, null, null, null, hospitalId, true,
                    PageRequest.of(0, 20)).getContent()
                .forEach(p -> candidates.putIfAbsent(p.getId(), p));
        }
        // QA D2520 (r65): a near spelling (« Awa Test Diallo », « Awa TestDyallo ») born
        // within a day of the typed date. The LIKE above finds exact spellings only.
        java.time.LocalDate bornOn = PatientMatchKeys.birthDate(dob);
        if (namePattern != null && bornOn != null) {
            patientRepo.findActiveBornBetweenAtHospital(bornOn.minusDays(1), bornOn.plusDays(1), hospitalId,
                    PageRequest.of(0, PatientRepository.BORN_NEAR_CAP)).stream()
                .filter(p -> PatientMatchKeys.similarName(name, p.getFirstName(), p.getMiddleName(), p.getLastName()))
                .forEach(p -> candidates.putIfAbsent(p.getId(), p));
        }
        if (bornOn != null) {
            var familyKeys = PatientMatchKeys.familyNameKeys(name);
            if (!familyKeys.isEmpty()) {
                patientRepo.findActiveFamilyBornAtHospital(familyKeys, bornOn, hospitalId,
                        PageRequest.of(0, PatientRepository.FAMILY_DOB_CAP)).stream()
                    .filter(p -> PatientMatchKeys.sharedFamilyName(name, p.getLastName()))
                    .forEach(p -> candidates.putIfAbsent(p.getId(), p));
            }
        }
        Set<UUID> foundByPhoneOnly = new java.util.HashSet<>();
        String phoneKey = PatientMatchKeys.phoneKey(phone);
        if (PatientMatchKeys.isSubscriberKey(phoneKey)) {
            patientRepo.findAllByPhoneSubscriberAtHospital("%" + phoneKey, hospitalId,
                    PageRequest.of(0, PatientRepository.PHONE_SUBSCRIBER_CAP)).stream()
                .filter(Patient::isActive)
                .filter(p -> candidates.putIfAbsent(p.getId(), p) == null)
                .forEach(p -> foundByPhoneOnly.add(p.getId()));
        }
        Set<UUID> foreign = candidates.isEmpty() ? Set.of()
            : organisationBoundary.foreignAmong(candidates.keySet(), hospitalId);
        candidates.keySet().removeIf(id -> foreign.contains(id) && foundByPhoneOnly.contains(id));

        // Scored once, first: a shared family number alone (20) is dropped
        // before anyone's registrations are read for an MRN.
        String callingCode = com.example.hms.utility.PhoneNumbers.callingCodeForCountry(
                hospitalRepo.findById(hospitalId).map(Hospital::getCountry).orElse(null));
        Map<Patient, Integer> scored = new java.util.LinkedHashMap<>();
        candidates.values().forEach(p -> scored.put(p, computeConfidenceScore(p, name, dobValue,
                foreign.contains(p.getId()) ? null : phone, callingCode)));
        return scored.entrySet().stream()
                .filter(e -> e.getValue() >= 40)
                .map(e -> {
                    Patient p = e.getKey();
                    int score = e.getValue();
                    String mrn = p.getHospitalRegistrations().stream()
                            .filter(r -> r.getHospital() != null && hospitalId.equals(r.getHospital().getId()))
                            .map(PatientHospitalRegistration::getMrn)
                            .findFirst().orElse(null);
                    return DuplicateCandidateDTO.builder()
                            .patientId(p.getId())
                            .fullName(p.getFullName())
                            .mrn(mrn)
                            .dateOfBirth(p.getDateOfBirth())
                            .phone(p.getPhoneNumberPrimary())
                            .email(p.getEmail())
                            .confidenceScore(score)
                            .build();
                })
                .sorted(Comparator.comparingInt(DuplicateCandidateDTO::getConfidenceScore).reversed())
                .toList();
    }

    /**
     * Name 50 (accents and word order ignored), date of birth 30, same
     * subscriber number 20. A shared family phone alone (20) is not a
     * duplicate; the same name and birth date (80) is one whatever the phone.
     */
    private int computeConfidenceScore(Patient p, String name, String dob, String phone, String callingCode) {
        int score = 0;
        if (name != null && !name.isBlank()
                && (PatientMatchKeys.nameContains(p.getFirstName() + " " + p.getLastName(), name)
                    || PatientMatchKeys.nameContains(p.getLastName() + " " + p.getFirstName(), name)
                    // QA D1103: the name as displayed, middle name included, is the same name.
                    || PatientMatchKeys.nameContains(p.getFullName(), name))) {
            score += SCORE_SAME_NAME;
        } else if (PatientMatchKeys.similarName(name, p.getFirstName(), p.getMiddleName(), p.getLastName())) {
            // QA D2520: a near spelling is asked about, never as sure as the same name.
            score += SCORE_SIMILAR_NAME;
        } else if (dob != null && p.getDateOfBirth() != null && p.getDateOfBirth().toString().equals(dob)
                && PatientMatchKeys.sharedFamilyName(name, p.getLastName())) {
            score += SCORE_FAMILY_NAME;
        }
        if (dob != null && p.getDateOfBirth() != null && p.getDateOfBirth().toString().equals(dob)) {
            score += SCORE_SAME_DOB;
        } else if (dob != null && p.getDateOfBirth() != null && PatientMatchKeys.birthDate(dob) != null
                && Math.abs(java.time.temporal.ChronoUnit.DAYS.between(p.getDateOfBirth(),
                    PatientMatchKeys.birthDate(dob))) == 1) {
            // QA D2520: a birth date one day off (a slip of the pen, a midnight birth).
            score += SCORE_NEAR_DOB;
        }
        if (PatientMatchKeys.samePhone(p.getPhoneNumberPrimary(), phone, callingCode)
                || PatientMatchKeys.samePhone(p.getPhoneNumberSecondary(), phone, callingCode)) {
            score += 20;
        }
        return Math.min(score, 100);
    }

    // ── MVP 11: Waitlist ──────────────────────────────────────────────────────

    /**
     * QA D1215 (round 23): a waitlist range that ends before it starts, or
     * that ended before today at the hospital, can never be offered a slot.
     * Both are refused on the end date, in the reader's language.
     */
    static void requireOfferableRange(java.time.LocalDate from, java.time.LocalDate to, Hospital hospital) {
        if (to == null) {
            return;
        }
        if (from != null && to.isBefore(from)) {
            throw new com.example.hms.exception.FieldBusinessException("requestedDateTo", "waitlist.dateRange.reversed");
        }
        if (to.isBefore(com.example.hms.utility.HospitalCalendar.today(hospital))) {
            throw new com.example.hms.exception.FieldBusinessException("requestedDateTo", "waitlist.dateRange.past");
        }
    }

    /**
     * QA D4225 (round 81): a department named in a desk request is one of the acting hospital. Any other id, known
     * elsewhere or not, is the same « not found ».
     */
    private Department departmentOfHospital(UUID departmentId, UUID hospitalId) {
        return departmentRepo.findById(departmentId)
                .filter(d -> d.getHospital() != null && hospitalId != null
                        && hospitalId.equals(d.getHospital().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("department.notFound", departmentId));
    }

    /** QA D4225: a clinician named in a desk request is an active member of the acting hospital's staff. */
    private Staff clinicianOfHospital(UUID staffId, UUID hospitalId) {
        return staffRepo.findByIdAndActiveTrue(staffId)
                .filter(s -> s.getHospital() != null && hospitalId != null
                        && hospitalId.equals(s.getHospital().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("provider.notFound", staffId));
    }

    @Override
    @Transactional
    public WaitlistEntryResponseDTO addToWaitlist(WaitlistEntryRequestDTO req, UUID hospitalId,
                                                   String actorUsername) {
        Hospital hospital = hospitalRepo.findClinicalById(hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", hospitalId));
        Department department = departmentOfHospital(req.getDepartmentId(), hospitalId);
        // Same fix as the snapshot above: a waitlist entry for a patient whose
        // first hospital is elsewhere would otherwise be impossible to create.
        Patient patient = patientRepo.findByIdUnscoped(req.getPatientId())
                .orElseThrow(() -> new ResourceNotFoundException("patient.notfound", req.getPatientId()));
        if (!registrationRepo.existsByPatientIdAndHospitalId(req.getPatientId(), hospitalId)) {
            throw new ResourceNotFoundException("patient.notfound", req.getPatientId());
        }
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(patient);
        // QA D1476: nor is a deactivated registration put on the waitlist.
        com.example.hms.service.support.PatientRegistrationGuard.refuseDeactivatedRegistration(
                registrationRepo, req.getPatientId(), hospitalId);
        requireOfferableRange(req.getRequestedDateFrom(), req.getRequestedDateTo(), hospital);
        Staff provider = (req.getPreferredProviderId() != null)
                ? clinicianOfHospital(req.getPreferredProviderId(), hospitalId)
                : null;
        // QA r111 P3-01: a waitlist request is not addressed to a practitioner who has left.
        com.example.hms.service.support.ActivePractitionerGuard.require(provider, "preferredProviderId");
        // QA D4229 (round 81): one open request per patient and department; the desk added the same one twice.
        if (waitlistRepo.existsByHospital_IdAndPatient_IdAndDepartment_IdAndStatusIn(hospitalId, patient.getId(),
                department.getId(), List.of(WAITLIST_STATUS_WAITING, WAITLIST_STATUS_OFFERED))) {
            throw new com.example.hms.exception.FieldBusinessException("departmentId", "waitlist.entry.alreadyOpen",
                department.getName());
        }

        AppointmentWaitlist entry = AppointmentWaitlist.builder()
                .hospital(hospital)
                .department(department)
                .patient(patient)
                .preferredProvider(provider)
                .requestedDateFrom(req.getRequestedDateFrom())
                .requestedDateTo(req.getRequestedDateTo())
                .priority(req.getPriority() != null ? req.getPriority() : "ROUTINE")
                .reason(req.getReason())
                .status(WAITLIST_STATUS_WAITING)
                .createdBy(actorUsername)
                .build();

        entry = waitlistRepo.save(entry);
        return toWaitlistResponse(entry, hospitalId);
    }

    @Override
    public List<WaitlistEntryResponseDTO> getWaitlist(UUID hospitalId, UUID departmentId,
                                                       String status) {
        return waitlistRepo.findByHospitalFiltered(hospitalId, departmentId, status)
                .stream()
                .map(e -> toWaitlistResponse(e, hospitalId))
                .toList();
    }

    @Override
    @Transactional
    public WaitlistEntryResponseDTO offerWaitlistSlot(UUID waitlistId, UUID hospitalId, UUID slotId,
                                                      Integer expiresInHours) {
        AppointmentWaitlist entry = waitlistRepo.findByIdAndHospital_Id(waitlistId, hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException(WAITLIST_ENTRY_NOT_FOUND_KEY, waitlistId));
        if (!WAITLIST_STATUS_WAITING.equals(entry.getStatus())) {
            throw new BusinessException("reception.offer.notWaiting");
        }
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(entry.getPatient());
        if (slotId == null) {
            throw new com.example.hms.exception.FieldBusinessException("slotId", "reception.offer.slotRequired");
        }
        AppointmentSlot slot = slotRepo.findById(slotId)
                .filter(s -> s.getHospital() != null && hospitalId.equals(s.getHospital().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("slot.notFound", slotId));

        LocalDateTime now = LocalDateTime.now();
        int hours = expiresInHours != null && expiresInHours > 0 ? expiresInHours : DEFAULT_OFFER_HOURS;
        LocalDateTime expiry = now.plusHours(hours);
        if (slot.getStartAt().isBefore(expiry)) {
            // An offer must lapse before the slot starts, or accepting a stale
            // one could book time already in the past.
            expiry = slot.getStartAt();
        }
        // Zone-aware duration (Sonar S8700) — the hand-rolled version that
        // used to live here is now ElapsedTime, shared by every call site.
        long minutes = ElapsedTime.minutesBetween(now, expiry);
        if (minutes < 1) {
            throw new BusinessException("reception.offer.tooSoon");
        }
        // hold() re-validates availability and stamps HELD for the offer window,
        // so nobody else books the time while the patient decides.
        slotInventoryService.hold(slotId, (int) minutes);

        entry.setOfferedSlot(slot);
        entry.setOfferedAt(now);
        entry.setOfferExpiresAt(expiry);
        entry.setStatus(WAITLIST_STATUS_OFFERED);
        entry = waitlistRepo.save(entry);

        notifyOffer(entry, slot, expiry);
        return toWaitlistResponse(entry, hospitalId);
    }

    @Override
    @Transactional
    public WaitlistEntryResponseDTO acceptWaitlistOffer(UUID waitlistId, UUID hospitalId) {
        AppointmentWaitlist entry = waitlistRepo.findByIdAndHospital_Id(waitlistId, hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException(WAITLIST_ENTRY_NOT_FOUND_KEY, waitlistId));
        if (!WAITLIST_STATUS_OFFERED.equals(entry.getStatus()) || entry.getOfferedSlot() == null) {
            throw new BusinessException("reception.offer.none");
        }
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(entry.getPatient());
        LocalDateTime now = LocalDateTime.now();
        if (entry.getOfferExpiresAt() != null && entry.getOfferExpiresAt().isBefore(now)) {
            throw new BusinessException("reception.offer.expired");
        }
        AppointmentSlot slot = entry.getOfferedSlot();
        if (slot.getStatus() == SlotStatus.HELD) {
            // Free the offer-hold so booking can claim the slot; the version
            // column turns any concurrent taker into a friendly refusal.
            slotInventoryService.release(slot.getId());
        }
        AppointmentSlotDTO booked = slotInventoryService.book(
                slot.getId(), entry.getPatient().getId(), entry.getReason());
        Appointment appointment = appointmentRepo.findById(booked.getAppointmentId())
                .orElseThrow(() -> new ResourceNotFoundException("appointment.notFound", booked.getAppointmentId()));
        entry.setOfferedAppointment(appointment);
        entry.setStatus(WAITLIST_STATUS_CLOSED);
        return toWaitlistResponse(waitlistRepo.save(entry), hospitalId);
    }

    @Override
    @Transactional
    public WaitlistEntryResponseDTO declineWaitlistOffer(UUID waitlistId, UUID hospitalId) {
        AppointmentWaitlist entry = waitlistRepo.findByIdAndHospital_Id(waitlistId, hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException(WAITLIST_ENTRY_NOT_FOUND_KEY, waitlistId));
        if (!WAITLIST_STATUS_OFFERED.equals(entry.getStatus())) {
            throw new BusinessException("reception.offer.none");
        }
        releaseOfferedSlot(entry);
        entry.setStatus(WAITLIST_STATUS_WAITING);
        entry.setOfferedSlot(null);
        entry.setOfferExpiresAt(null);
        return toWaitlistResponse(waitlistRepo.save(entry), hospitalId);
    }

    @Override
    @Transactional
    public int reconcileExpiredWaitlistOffers() {
        List<AppointmentWaitlist> lapsed = waitlistRepo
                .findByStatusAndOfferExpiresAtBefore(WAITLIST_STATUS_OFFERED, LocalDateTime.now());
        for (AppointmentWaitlist entry : lapsed) {
            releaseOfferedSlot(entry);
            entry.setStatus(WAITLIST_STATUS_WAITING);
            entry.setOfferedSlot(null);
            entry.setOfferExpiresAt(null);
            waitlistRepo.save(entry);
        }
        if (!lapsed.isEmpty()) {
            log.info("Waitlist offer reconciliation: {} lapsed offer(s) returned to WAITING",
                    lapsed.size());
        }
        return lapsed.size();
    }

    /**
     * Undo an offer-hold. Deliberately repo-direct rather than through
     * SlotInventoryService.release(): the reconciliation sweep runs with no
     * authentication, so the tenant-scoped path is not available to it.
     */
    private void releaseOfferedSlot(AppointmentWaitlist entry) {
        AppointmentSlot slot = entry.getOfferedSlot();
        if (slot != null && slot.getStatus() == SlotStatus.HELD && holdIsThisOffer(slot, entry)) {
            slot.setHeldUntil(null);
            slot.setHeldByUserId(null);
            // Review of #1734: a slot whose practitioner has left, or moved to another hospital, is not put back
            // on sale when an offer of it lapses.
            boolean practitionerGone = !com.example.hms.service.support.ActivePractitionerGuard
                .servesAt(slot.getStaff(), slot.getHospital());
            // Review of #1864: nor one inside the practitioner's approved leave (an offer held before the approval).
            boolean onLeave = !practitionerGone && slotInventoryService.coveredByApprovedLeave(slot);
            slot.setStatus(practitionerGone || onLeave ? SlotStatus.BLOCKED : SlotStatus.OPEN);
            if (practitionerGone) {
                slot.setBlockedReason(StaffDeactivationEffects.BLOCKED_REASON);
            } else if (onLeave) {
                slot.setBlockedReason(com.example.hms.service.support.ApprovedLeave.BLOCKED_REASON);
            }
            slotRepo.save(slot);
        }
    }

    /**
     * QA D1185 (round 22, review round 1): the hold on the slot is this offer's.
     * offer() holds the slot until the offer expires, so the two times agree to
     * the minute. Once an offer lapses, the slot can be held again by someone
     * else before the sweep runs, and closing or declining the old entry must
     * not free that other hold. An entry without an expiry (or a hold without
     * an end) cannot be told apart and keeps the old behaviour.
     */
    static boolean holdIsThisOffer(AppointmentSlot slot, AppointmentWaitlist entry) {
        if (entry.getOfferExpiresAt() == null || slot.getHeldUntil() == null) {
            return true;
        }
        long apart = Math.abs(java.time.Duration.between(slot.getHeldUntil().atOffset(java.time.ZoneOffset.UTC),
            entry.getOfferExpiresAt().atOffset(java.time.ZoneOffset.UTC)).toMinutes());
        return apart <= OFFER_HOLD_TOLERANCE_MINUTES;
    }

    private void notifyOffer(AppointmentWaitlist entry, AppointmentSlot slot, LocalDateTime expiry) {
        try {
            String hospitalName = entry.getHospital() != null && entry.getHospital().getName() != null
                    ? entry.getHospital().getName() : "";
            // Configured locale is the fallback; a patient who stated a
            // language we can render gets it.
            Locale locale = patientLocaleResolver.resolve(
                    entry.getPatient(), Locale.forLanguageTag(outreachLocale));
            NotificationText text = NotificationText.of("sms.waitlist.offer",
                    // QA D1234 class: the patient's own way of writing a date, not dd/MM/yyyy.
                    DisplayDates.date(slot.getStartAt().toLocalDate(), locale),
                    DisplayDates.time(slot.getStartAt().toLocalTime(), locale),
                    hospitalName,
                    DisplayDates.dateTime(expiry, locale));
            outreachNotifier.notifyPatient(entry.getPatient(), text, locale,
                    new com.example.hms.service.notification.PatientMessageGate.Notice(
                            com.example.hms.enums.PatientNotificationEvent.WAITLIST_OFFER,
                            entry.getHospital() != null ? entry.getHospital().getId() : null, entry.getId()));
        } catch (RuntimeException ex) {
            // Outreach is best-effort: the desk can always phone the patient.
            log.warn("Waitlist offer notification failed for entry {}: {}",
                    entry.getId(), ex.getMessage());
        }
    }

    @Override
    @Transactional
    public void closeWaitlistEntry(UUID waitlistId, UUID hospitalId, String reason) {
        // QA D1157 (round 21): closing an entry says why, on the server; an
        // empty body closed it at once and nothing recorded the decision.
        // QA round 29: the body is read before any lookup, so a missing reason
        // is named whatever the entry's state.
        String closeReason = com.example.hms.service.support.CancelledOrders.requireReason(reason, "reason",
            "waitlist.close.reasonRequired");
        AppointmentWaitlist entry = waitlistRepo.findByIdAndHospital_Id(waitlistId, hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException(WAITLIST_ENTRY_NOT_FOUND_KEY, waitlistId));
        // QA D1186 (round 22): a closed entry stays closed, and the reason it
        // was closed with (the D1157 record) is never overwritten.
        if (WAITLIST_STATUS_CLOSED.equals(entry.getStatus())) {
            throw new BusinessException("waitlist.close.alreadyClosed");
        }
        // QA D1185 (round 22): closing an OFFERED entry withdraws the offer and
        // frees the held slot at once, as a decline and the expiry sweep do;
        // the slot stayed HELD (and out of search) until the hold expired.
        if (WAITLIST_STATUS_OFFERED.equals(entry.getStatus())) {
            releaseOfferedSlot(entry);
            entry.setOfferedSlot(null);
            entry.setOfferExpiresAt(null);
        }
        entry.setCloseReason(closeReason);
        entry.setStatus(WAITLIST_STATUS_CLOSED);
        waitlistRepo.save(entry);
    }

    // ── MVP 11: Eligibility Attestation ──────────────────────────────────────

    @Override
    @Transactional
    public void attestEligibility(UUID insuranceId, UUID hospitalId, String actorUsername,
                                   EligibilityAttestationRequestDTO req) {
        PatientInsurance insurance = insuranceRepo.findByIdAndAssignment_Hospital_Id(insuranceId, hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("patientinsurance.notfound", insuranceId));
        insurance.setVerifiedAt(LocalDateTime.now());
        insurance.setVerifiedBy(actorUsername);
        insurance.setEligibilityNotes(req.getEligibilityNotes());
        insuranceRepo.save(insurance);
    }

    // ── MVP 11: Encounter status update (flow board drag-and-drop) ────────────

    /**
     * Provisional platform rule (unsigned-note workflow): a closed visit's unsigned notes go to their authors'
     * in-basket (UnsignedNoteHookGuardTest). Setter-injected; null in hand-built unit tests.
     */
    private com.example.hms.service.UnsignedNoteFollowUp unsignedNotes;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setUnsignedNotes(com.example.hms.service.UnsignedNoteFollowUp unsignedNotes) {
        this.unsignedNotes = unsignedNotes;
    }


    @Override
    @Transactional
    public void updateEncounterStatus(UUID encounterId, EncounterStatus status, UUID hospitalId, String callerUsername) {
        Encounter encounter = encounterRepo.findByIdAndHospital_Id(encounterId, hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("encounter.notfound", encounterId));

        // Ownership check: RECEPTIONIST and admin roles may move any encounter.
        // DOCTOR / NURSE / MIDWIFE may only move encounters assigned to them.
        boolean isAdminActor = isAdminOrReceptionist(callerUsername, hospitalId)
            && !isItsClinicianHere(callerUsername, encounter, hospitalId);
        if (!isAdminActor) {
            Staff callerStaff = staffRepo.findByUsernameOrLicenseOrRoleCode(callerUsername, hospitalId)
                    .orElse(null);
            UUID encStaffId = encounter.getStaff() != null ? encounter.getStaff().getId() : null;
            if (callerStaff == null || !(callerStaff.getId().equals(encStaffId)
                    || com.example.hms.security.CallerIdentity.sameUser(callerStaff, encounter.getStaff()))) {
                auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                        .userName(callerUsername)
                        .eventType(AuditEventType.DATA_UPDATE)
                        .eventDescription("Encounter status update DENIED — encounter not assigned to caller")
                        .resourceId(encounterId.toString())
                        .entityType(ENTITY_TYPE_ENCOUNTER)
                        .status(AuditStatus.FAILURE)
                        .build());
                throw new AccessDeniedException("You may only update encounter status for your own patients.");
            }
        }

        EncounterStatus previousStatus = encounter.getStatus();
        // QA D788: the flow board writes a status directly. The desk never sets a
        // clinical status, and nobody closes a visit here that the check-out
        // (seen) or close-unseen (never seen) would refuse.
        if (isAdminActor) {
            EncounterClosureRules.requireDeskTransition(previousStatus, status);
        } else {
            // The encounter's own clinician (checked above): their consultation.
            EncounterClosureRules.requireDirectTransition(previousStatus, status, true);
        }
        if (status == EncounterStatus.COMPLETED && previousStatus != EncounterStatus.COMPLETED) {
            // A seen, examined visit dropped on "completed" is checked out: the
            // appointment, the After-Visit Summary and the recall go with it.
            encounterServiceProvider.getObject().checkOut(encounterId,
                new com.example.hms.payload.dto.clinical.CheckOutRequestDTO(), callerUsername, false, hospitalId);
        } else {
            encounter.setStatus(status);
            encounterRepo.save(encounter);
            // The rules above send every close elsewhere; should one ever pass here, its notes are still followed.
            if (unsignedNotes != null) {
                unsignedNotes.visitClosed(encounter);
            }
        }

        auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .userName(callerUsername)
                .eventType(AuditEventType.DATA_UPDATE)
                .eventDescription("Encounter status updated from " + previousStatus + " to " + status)
                .resourceId(encounterId.toString())
                .entityType(ENTITY_TYPE_ENCOUNTER)
                .status(AuditStatus.SUCCESS)
                .build());
    }

    private boolean isAdminOrReceptionist(String username, UUID hospitalId) {
        if (username == null) return false;
        return staffRepo.findByUsernameOrLicenseOrRoleCode(username, hospitalId)
                .map(s -> isOfAnotherHospital(s, hospitalId) ? holdsRoleAt(s, hospitalId, this::isPrivileged)
                        : isPrivileged(s.getAssignment()))
                .orElse(false);
    }

    /**
     * Someone with no record here who is both at the desk and a clinician here: on their own visit they act as its
     * clinician, whom the desk's statuses would refuse. With a record here, its role decides, as before.
     */
    private boolean isItsClinicianHere(String username, Encounter encounter, UUID hospitalId) {
        return username != null && staffRepo.findByUsernameOrLicenseOrRoleCode(username, hospitalId)
                .filter(s -> isOfAnotherHospital(s, hospitalId) && holdsRoleAt(s, hospitalId, this::isClinical))
                .filter(s -> com.example.hms.security.CallerIdentity.sameUser(s, encounter.getStaff()))
                .isPresent();
    }

    private boolean isClinical(com.example.hms.model.UserRoleHospitalAssignment assignment) {
        return assignment != null && assignment.getRole() != null && assignment.getRole().getCode() != null
                && CLINICAL_FLOW_ROLES.contains(assignment.getRole().getCode());
    }

    /** The clinical roles the flow board's endpoint admits (a physician and a surgeon as doctors). */
    private static final java.util.Set<String> CLINICAL_FLOW_ROLES =
        java.util.Set.of("ROLE_DOCTOR", "ROLE_PHYSICIAN", "ROLE_SURGEON", "ROLE_NURSE", "ROLE_MIDWIFE");

    /** With no record at the hospital, the look-up answers their oldest: it says who they are, not what they are here. */
    private static boolean isOfAnotherHospital(Staff staff, UUID hospitalId) {
        return staff.getHospital() != null && !staff.getHospital().getId().equals(hospitalId);
    }

    /** Review of #1788: the role held at this hospital now, never the one of a record of another hospital. */
    private boolean holdsRoleAt(Staff staff, UUID hospitalId,
                                java.util.function.Predicate<com.example.hms.model.UserRoleHospitalAssignment> which) {
        return assignmentRepo != null && staff.getUser() != null
                && assignmentRepo.findAllByUser_IdAndHospital_IdAndActiveTrue(staff.getUser().getId(), hospitalId).stream()
                    .anyMatch(which);
    }

    private boolean isPrivileged(com.example.hms.model.UserRoleHospitalAssignment assignment) {
        return assignment != null && assignment.getRole() != null && isPrivilegedRoleCode(assignment.getRole().getCode());
    }

    /** Setter-injected; null in a hand-built unit test, where nobody holds a role elsewhere. */
    private com.example.hms.repository.UserRoleHospitalAssignmentRepository assignmentRepo;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAssignmentRepo(com.example.hms.repository.UserRoleHospitalAssignmentRepository assignmentRepo) {
        this.assignmentRepo = assignmentRepo;
    }

    // ── MVP 1: Patient Check-In ──────────────────────────────────────────────

    @Override
    @Transactional
    public CheckInResponseDTO checkInPatient(CheckInRequestDTO request, UUID hospitalId, String actorUsername) {
        LocalDateTime now = LocalDateTime.now();

        // 1. Resolve appointment (required — walk-in handled by separate endpoint)
        if (request.getAppointmentId() == null) {
            throw new FieldBusinessException("appointmentId", "reception.checkin.appointmentRequired");
        }
        // QA D149: a copay is money taken at the desk; it is validated before
        // anything is written, and recorded below (it used to be dropped).
        java.math.BigDecimal copay = request.getCopayAmount();
        if (copay != null) {
            if (copay.signum() < 0) {
                throw new com.example.hms.exception.FieldBusinessException("copayAmount", "reception.checkin.copayNegative");
            }
            if (copay.stripTrailingZeros().scale() > 0) {
                throw new com.example.hms.exception.FieldBusinessException("copayAmount", "billing.payment.wholeAmountOnly");
            }
            // QA D1293: a copay taken needs its method, refused before anything is written.
            if (copay.signum() > 0 && request.getCopayMethod() == null) {
                throw new FieldBusinessException("copayMethod", "billing.payment.methodRequired");
            }
            // QA D1611: refused before anything is written, as the missing method is.
            if (copay.signum() > 0) {
                com.example.hms.service.payment.TillPaymentMethods.requireReceivedAtTill(
                    request.getCopayMethod(), "copayMethod");
                // Billing plan PR 9: a Mobile Money copay names its operator, refused before anything is written.
                com.example.hms.service.payment.MobileMoneyOperators.require(
                    request.getCopayMethod(), request.getCopayMobileMoneyOperator(), "copayMobileMoneyOperator");
            }
        }

        // QA D936: two check-ins of one appointment (double click, retry) are
        // serialised; the second reads CHECKED_IN and is refused, so the patient
        // is never billed two copays for one visit.
        Appointment appointment = appointmentRepo.lockById(request.getAppointmentId()) // SELECT … FOR UPDATE
                .orElseThrow(() -> new ResourceNotFoundException("appointment.notFound", request.getAppointmentId()));

        // Validate hospital scope
        if (hospitalId != null && !hospitalId.equals(appointment.getHospital().getId())) {
            throw new AccessDeniedException("Appointment does not belong to this hospital");
        }

        // Billing plan PR 11 (QA D2430): the same check-in sent again after its answer was lost answers with the
        // check-in and copay already recorded, instead of "not eligible" (which the desk read as a failure).
        CheckInResponseDTO replay = replayedCheckIn(request, appointment);
        if (replay != null) {
            return replay;
        }

        // Validate appointment is in a check-in-eligible status
        AppointmentStatus currentStatus = appointment.getStatus();
        if (currentStatus != AppointmentStatus.SCHEDULED && currentStatus != AppointmentStatus.CONFIRMED) {
            throw new BusinessException("reception.checkin.notEligible", AppointmentStatus.labelOf(currentStatus));
        }
        // QA D630: a check-in is the patient at the desk TODAY. A 24 Oct
        // appointment was checked in on 23 Oct and opened an encounter dated
        // the 23rd. Another day's appointment is rescheduled, not checked in.
        if (appointment.getAppointmentDate() != null && !appointment.getAppointmentDate().equals(now.toLocalDate())) {
            throw new com.example.hms.exception.FieldBusinessException("appointmentId", "reception.checkin.notToday", DisplayDates.date(appointment.getAppointmentDate()));
        }

        // QA D1489: refused here, on the patient, as booking and walk-in are. It used to reach the
        // consent call below, whose failure inside this transaction answered 500, and without consent
        // it opened a visit on a registration the desk had deactivated.
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(appointment.getPatient());
        com.example.hms.service.support.PatientRegistrationGuard.refuseDeactivatedRegistration(
                registrationRepo, appointment.getPatient().getId(), appointment.getHospital().getId());

        // 2. Transition appointment to CHECKED_IN
        appointment.setStatus(AppointmentStatus.CHECKED_IN);
        appointment.setCheckedInAt(now);
        appointmentRepo.save(appointment);

        // 3. Create Encounter with status ARRIVED
        Patient patient = appointment.getPatient();
        Hospital hospital = appointment.getHospital();

        Encounter encounter = CheckInTariff.checkInVisit(appointment, request.getChiefComplaint(), now);
        encounter.setPatient(patient);
        encounter.setHospital(hospital);
        encounter.setAssignment(appointment.getAssignment());
        encounter.setStatus(EncounterStatus.ARRIVED);
        encounter.setCode(encounter.generateEncounterCode());
        encounter.setCreatedBy(actorUsername);

        if (request.getNotes() != null && !request.getNotes().isBlank()) {
            encounter.setNotes(request.getNotes());
        }

        encounterRepo.save(encounter);

        // 3a. QA D1591: the consent the patient already gave for this visit (at
        // pre-check-in) carries onto its encounter, and is not recorded twice.
        List<com.example.hms.model.PatientTreatmentConsent> givenConsents = consentRepo
                .findByAppointment_IdAndStatus(appointment.getId(), com.example.hms.enums.TreatmentConsentStatus.ACTIVE);
        for (com.example.hms.model.PatientTreatmentConsent given : givenConsents) {
            if (given.getEncounter() == null) {
                given.setEncounter(encounter);
                consentRepo.save(given);
            }
        }

        // 3b. Consent-to-treat capture (P3 #21) — recorded, never gating.
        // Best effort by policy: a consent-recording failure must not roll
        // back the check-in the patient is standing at the desk for.
        if (Boolean.TRUE.equals(request.getConsentObtained()) && givenConsents.isEmpty()) {
            try {
                UUID actorUserId = userRepo.findByUsername(actorUsername)
                    .map(u -> u.getId()).orElse(null);
                treatmentConsentService.record(patient.getId(), hospital.getId(), actorUserId,
                    com.example.hms.enums.TreatmentConsentSource.CHECK_IN,
                    com.example.hms.payload.dto.TreatmentConsentRequestDTO.builder()
                        .method(request.getConsentMethod() != null
                            ? request.getConsentMethod()
                            : com.example.hms.enums.TreatmentConsentMethod.ELECTRONIC)
                        .signedName(request.getConsentSignedName())
                        .appointmentId(appointment.getId())
                        .encounterId(encounter.getId())
                        .build());
            } catch (RuntimeException ex) {
                log.warn("Consent-to-treat recording failed during check-in of appointment {}: {}",
                    appointment.getId(), ex.getMessage());
            }
        }

        // 3c. QA D149: the copay collected at the desk becomes a paid invoice
        // on this encounter, with its cash payment in the ledger.
        // QA D975: in the method the desk chose, with its reference.
        com.example.hms.model.PaymentTransaction copayPayment = null;
        if (copay != null && copay.signum() > 0) {
            UUID actorUserId = userRepo.findByUsername(actorUsername).map(u -> u.getId()).orElse(null);
            copayPayment = billingInvoiceService.recordCheckInCopay(encounter, copay,
                request.getCopayMethod(), request.getCopayReference(), request.getCopayMobileMoneyOperator(),
                actorUserId, request.getCopayClientRequestId());
        }

        // 3d. QA D2522 (r65): « Assurance vérifiée » is recorded on the coverage itself (who, when),
        // as the desk's eligibility attestation is; it used to survive only in the audit text below,
        // so the snapshot and the front-desk alerts kept the coverage unverified.
        // Review of #1276: the audit says « Insurance verified » only when a coverage was stamped.
        boolean insuranceStamped = request.isInsuranceVerified()
                && stampInsuranceVerified(patient.getId(), hospital.getId(), actorUsername, now);

        // 4. Audit trail
        auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .userName(actorUsername)
                .eventType(AuditEventType.DATA_UPDATE)
                .eventDescription("Patient checked in for appointment " + appointment.getId()
                        + ". Encounter " + encounter.getCode() + " created with status ARRIVED."
                        + (request.isIdentityConfirmed() ? " Identity confirmed." : "")
                        + (insuranceStamped ? " Insurance verified." : ""))
                .resourceId(encounter.getId().toString())
                .entityType(ENTITY_TYPE_ENCOUNTER)
                .status(AuditStatus.SUCCESS)
                .build());

        log.info("Patient {} checked in for appointment {}. Encounter {} created [actor={}]",
                patient.getId(), appointment.getId(), encounter.getCode(), actorUsername);

        // 5. Build response
        return checkInResponse(appointment, encounter, copayPayment);
    }

    /**
     * QA D2522: stamps the patient's coverage at this hospital as verified by {@code actorUsername} at
     * {@code at}, when it is current on that day. Review of #1276: the desk's tick attests the coverage it
     * bills. QA D3250 (r70): that is the coverage an invoice issued today would bill ({@link CoverageOrder}:
     * primary first, else the only one in force), so a patient's only policy, never ticked « principale »,
     * is stamped too. When several coverages are in force, none primary and none billed, there is no telling
     * which policy was checked, so nothing is stamped (never an arbitrary first one). An expired policy is
     * never marked verified.
     *
     * @return whether a coverage was stamped
     */
    private boolean stampInsuranceVerified(UUID patientId, UUID hospitalId, String actorUsername, LocalDateTime at) {
        LocalDate day = at.toLocalDate();
        PatientInsurance coverage = deskCoverage(patientId, hospitalId,
                insuranceRepo.findByPatient_IdAndAssignment_Hospital_Id(patientId, hospitalId), day);
        if (coverage == null || !CoverageOrder.inForceOn(coverage, day)) {
            return false;
        }
        coverage.setVerifiedAt(at);
        coverage.setVerifiedBy(actorUsername);
        insuranceRepo.save(coverage);
        return true;
    }

    /**
     * QA D3250 (r70): the coverage the desk shows and attests on {@code day}: the one an invoice issued that day
     * would bill, else the first in force by the same order ({@link CoverageOrder}); null when none is in force or
     * several are with none primary.
     */
    private PatientInsurance deskCoverage(UUID patientId, UUID hospitalId, List<PatientInsurance> insurances,
                                          LocalDate day) {
        if (invoiceCoverage != null) {
            java.util.Optional<PatientInsurance> billed = invoiceCoverage.billedCoverage(patientId, hospitalId, day);
            if (billed.isPresent()) {
                return billed.get();
            }
        }
        if (CoverageOrder.ambiguous(insurances, day)) {
            return null;
        }
        return CoverageOrder.first(insurances, day).orElse(null);
    }

    /** QA D3258: the consultation tariff and the coverage's split of it, for the check-in dialog. */
    private record CheckInCoverage(InvoiceCoverageService.CoverageQuote quote, BigDecimal fee, String label) {
        BigDecimal suggestedCopay() {
            if (fee == null) {
                return null;
            }
            return quote != null ? quote.patientShare() : fee;
        }
    }

    /**
     * The appointment the check-in dialog is about, when it names one of this patient here; else null (the
     * snapshot then suggests the general consultation).
     */
    private Appointment checkedInAppointment(UUID appointmentId, UUID patientId, UUID hospitalId) {
        if (appointmentId == null) {
            return null;
        }
        return appointmentRepo.findById(appointmentId)
                .filter(a -> a.getHospital() != null && a.getHospital().getId().equals(hospitalId))
                .filter(a -> a.getPatient() != null && a.getPatient().getId().equals(patientId))
                .orElse(null);
    }

    /**
     * QA D3258 (r70): the check-in dialog showed no coverage and no expected patient share, so the desk typed the
     * copay with nothing to go by. The suggestion is the patient's share of the consultation tariff under the
     * coverage an invoice would bill ({@link InvoiceCoverageService#quote}); the whole tariff when no coverage
     * applies; nothing when the hospital has no consultation tariff. A suggestion only: the desk types what it takes.
     *
     * <p>QA D4221 (r81): the tariff is the one the invoice will bill for this visit
     * ({@link com.example.hms.service.billing.ConsultationTariffContext}), not always the general consultation: the
     * visit check-in opens (a consultation of the appointment's department, arriving now on the hospital's clock),
     * the most specific key the price list holds.
     */
    private CheckInCoverage checkInCoverage(UUID patientId, UUID hospitalId, LocalDate day, Appointment appointment,
                                             CheckInVisitType visitType) {
        if (tariffResolver == null || invoiceCoverage == null) {
            return new CheckInCoverage(null, null, null);
        }
        var tariff = CheckInTariff.preview(tariffResolver, hospitalId, appointment, visitType, LocalDateTime.now());
        BigDecimal fee = tariff.map(TariffResolver.Tariff::unitPrice).orElse(null);
        java.util.Optional<InvoiceCoverageService.CoverageQuote> quote = invoiceCoverage.quote(patientId, hospitalId,
                day, fee != null ? fee : BigDecimal.ZERO, com.example.hms.enums.PriceListCategory.CONSULTATION,
                tariff.map(TariffResolver.Tariff::itemId).orElse(null));
        return new CheckInCoverage(quote.orElse(null), fee,
                tariff.map(TariffResolver.Tariff::label).orElse(null));
    }

    private InvoiceCoverageService invoiceCoverage;
    private TariffResolver tariffResolver;

    /** QA D3250 / D3258: the invoice's coverage rule and the tariff. Required setters; a unit test may omit them. */
    @org.springframework.beans.factory.annotation.Autowired
    public void setInvoiceCoverage(InvoiceCoverageService invoiceCoverage) {
        this.invoiceCoverage = invoiceCoverage;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setTariffResolver(TariffResolver tariffResolver) {
        this.tariffResolver = tariffResolver;
    }

    /** Busy screens: the desk's day read for all its patients at once. A required setter; a unit test may omit it. */
    private ReceptionDeskReads deskReads;

    @org.springframework.beans.factory.annotation.Autowired
    public void setDeskReads(ReceptionDeskReads deskReads) {
        this.deskReads = deskReads;
    }

    /** QA D3985: the pharmacy fills the patient still owes. A required setter; a unit test may omit it. */
    private com.example.hms.service.pharmacy.PatientPharmacyCredit pharmacyCredit;

    @org.springframework.beans.factory.annotation.Autowired
    public void setPharmacyCredit(com.example.hms.service.pharmacy.PatientPharmacyCredit pharmacyCredit) {
        this.pharmacyCredit = pharmacyCredit;
    }

    /** The coverage the front-desk snapshot reads when none is in force: the primary one, else the oldest. */
    private static PatientInsurance snapshotCoverage(List<PatientInsurance> insurances) {
        return CoverageOrder.preferred(insurances).orElse(null);
    }

    private CheckInResponseDTO checkInResponse(Appointment appointment, Encounter encounter,
                                               com.example.hms.model.PaymentTransaction copayPayment) {
        Patient patient = encounter.getPatient();
        String patientName = patient.getFullName();
        return CheckInResponseDTO.builder()
                .appointmentId(appointment.getId())
                .appointmentStatus(appointment.getStatus())
                .encounterId(encounter.getId())
                .encounterCode(encounter.getCode())
                .encounterStatus(encounter.getStatus())
                .patientId(patient.getId())
                .patientName(patientName)
                .arrivalTimestamp(encounter.getArrivalTimestamp())
                .chiefComplaint(encounter.getChiefComplaint())
                .copayInvoiceId(copayPayment != null && copayPayment.getInvoice() != null
                        ? copayPayment.getInvoice().getId() : null)
                .copayPaymentId(copayPayment != null ? copayPayment.getId() : null)
                .message(messageSource.getMessage("reception.r7.checkedIn", new Object[] {patientName},
                        org.springframework.context.i18n.LocaleContextHolder.getLocale()))
                .build();
    }

    /**
     * Billing plan PR 11 (QA D2430): the check-in whose copay this request's key already recorded, answered
     * again (null when the key is absent or unknown). Called with the appointment row locked, so a second
     * submit waits for the first. The key on another appointment, or for another amount or method, is
     * refused, never answered with the check-in it first named.
     */
    private CheckInResponseDTO replayedCheckIn(CheckInRequestDTO request, Appointment appointment) {
        if (request.getCopayClientRequestId() == null) {
            return null;
        }
        com.example.hms.model.PaymentTransaction prior = billingInvoiceService
                .findPaymentByClientRequest(appointment.getHospital().getId(), request.getCopayClientRequestId())
                .orElse(null);
        if (prior == null) {
            return null;
        }
        Encounter encounter = prior.getInvoice() != null ? prior.getInvoice().getEncounter() : null;
        boolean same = encounter != null && encounter.getAppointment() != null
                && appointment.getId().equals(encounter.getAppointment().getId())
                && request.getCopayAmount() != null && prior.getAmount() != null
                && request.getCopayAmount().compareTo(prior.getAmount()) == 0
                && prior.getPaymentMethod() == request.getCopayMethod();
        if (!same) {
            throw new com.example.hms.exception.ConflictException(
                    com.example.hms.utility.MessageUtil.resolve("billing.payment.clientRequestReused"));
        }
        log.info("Check-in of appointment {} replayed by its copay key; nothing recorded again", appointment.getId());
        return checkInResponse(appointment, encounter, prior);
    }

    private boolean isPrivilegedRoleCode(String roleCode) {
        if (roleCode == null) return false;
        return switch (roleCode) {
            case "ROLE_SUPER_ADMIN", "ROLE_HOSPITAL_ADMIN", "ROLE_RECEPTIONIST" -> true;
            default -> false;
        };
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    private WaitlistEntryResponseDTO toWaitlistResponse(AppointmentWaitlist e, UUID hospitalId) {
        Patient p = e.getPatient();
        // QA D4284 class: no hospital, no record number (never a NullPointerException).
        String mrn = hospitalId == null ? null : p.getHospitalRegistrations().stream()
                .filter(r -> r.getHospital() != null && hospitalId.equals(r.getHospital().getId()))
                .map(PatientHospitalRegistration::getMrn)
                .findFirst().orElse(null);
        String provName = null;
        UUID provId = null;
        if (e.getPreferredProvider() != null) {
            provId = e.getPreferredProvider().getId();
            var pu = e.getPreferredProvider().getUser();
            if (pu != null) provName = pu.getFirstName() + " " + pu.getLastName();
        }
        return WaitlistEntryResponseDTO.builder()
                .id(e.getId())
                .hospitalId(e.getHospital().getId())
                .patientId(p.getId())
                .patientName(p.getFullName())
                .mrn(mrn)
                .departmentId(e.getDepartment().getId())
                .departmentName(e.getDepartment().getName())
                .preferredProviderId(provId)
                .preferredProviderName(provName)
                .requestedDateFrom(e.getRequestedDateFrom())
                .requestedDateTo(e.getRequestedDateTo())
                .priority(e.getPriority())
                .reason(e.getReason())
                .status(e.getStatus())
                .offeredAppointmentId(e.getOfferedAppointment() != null ? e.getOfferedAppointment().getId() : null)
                .offeredSlotId(e.getOfferedSlot() != null ? e.getOfferedSlot().getId() : null)
                .offeredSlotStartAt(e.getOfferedSlot() != null ? e.getOfferedSlot().getStartAt() : null)
                .offeredAt(e.getOfferedAt())
                .offerExpiresAt(e.getOfferExpiresAt())
                .createdAt(e.getCreatedAt())
                .createdBy(e.getCreatedBy())
                .closeReason(e.getCloseReason())
                .build();
    }
}
