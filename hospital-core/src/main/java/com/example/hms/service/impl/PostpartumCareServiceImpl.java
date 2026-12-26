package com.example.hms.service.impl;

import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.enums.PostpartumAlertSeverity;
import com.example.hms.enums.PostpartumAlertType;
import com.example.hms.enums.PostpartumFundusTone;
import com.example.hms.enums.PostpartumLochiaAmount;
import com.example.hms.enums.PostpartumMoodStatus;
import com.example.hms.enums.PostpartumSchedulePhase;
import com.example.hms.enums.PostpartumSupportStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.PostpartumObservationMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.postpartum.PostpartumCarePlan;
import com.example.hms.model.postpartum.PostpartumObservation;
import com.example.hms.model.postpartum.PostpartumObservationAlert;
import com.example.hms.payload.dto.clinical.postpartum.PostpartumObservationRequestDTO;
import com.example.hms.payload.dto.clinical.postpartum.PostpartumObservationResponseDTO;
import com.example.hms.payload.dto.clinical.postpartum.PostpartumScheduleDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PostpartumCarePlanRepository;
import com.example.hms.repository.PostpartumObservationRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.service.NotificationService;
import com.example.hms.service.PostpartumCareService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import java.util.Set;
import com.example.hms.security.context.HospitalContextHolder;
import org.springframework.context.MessageSource;
import com.example.hms.service.i18n.NotificationLocales;
import com.example.hms.utility.ObstetricEligibility;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional
public class PostpartumCareServiceImpl implements PostpartumCareService {

    private static final String ALERT_MSG_PREFIX = "postpartum.alert.msg.";

    private static final String HOSPITAL_NOT_FOUND = "hospital.notFound";

    private static final double FEVER_THRESHOLD_C = 38.0;
    private static final int TACHYCARDIA_THRESHOLD = 100;
    private static final int HYPOTENSION_SYSTOLIC_THRESHOLD = 90;
    private static final int PAIN_ALERT_THRESHOLD = 7;
    private static final int HEMORRHAGE_BLOOD_LOSS_THRESHOLD_ML = 500;

    /** Tolerance for a device clock slightly ahead of the server. */
    static final java.time.Duration CLOCK_SKEW = java.time.Duration.ofMinutes(5);

    private final PostpartumObservationRepository observationRepository;
    private final PostpartumCarePlanRepository carePlanRepository;
    private final PatientRepository patientRepository;
    private final com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final HospitalRepository hospitalRepository;
    private final StaffRepository staffRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;
    /** QA D605: URGENT alerts reach the on-call team and escalate until acknowledged. */
    private final com.example.hms.service.maternity.ObstetricAlertEscalationService obstetricAlertEscalation;
    private final PostpartumObservationMapper mapper;
    /** Tier 2 item 47: the mental-health screen rides on the schedule. */
    private final com.example.hms.service.pro.ProResponseService proResponseService;
    private final RecordAccessPolicy recordAccessPolicy;
    private final CrossHospitalReachRecorder reachRecorder;
    private final MessageSource messageSource;
    private final com.example.hms.repository.DeliveryRecordRepository deliveryRecordRepository;
    /** r54: the shared severe-blood-pressure rule (obstetric up to 42 days after birth, adult after). */
    private final com.example.hms.service.vitals.SevereHypertension severeHypertension;
    /** QA D2580 (r65): the readings recorded here are charted where the chart reads. */
    private final com.example.hms.service.vitals.MaternityVitalCharting maternityVitalCharting;

    @Override
    public PostpartumObservationResponseDTO recordObservation(UUID patientId,
                                                              PostpartumObservationRequestDTO request,
                                                              UUID recorderUserId) {
        Objects.requireNonNull(patientId, "patientId is required");
        if (request == null) {
            throw new BusinessException("maternity.postpartum.payloadRequired");
        }
        Patient patient = patientRepository.findById(patientId)
            .orElseThrow(() -> new ResourceNotFoundException("patient.notFound", patientId));
        ObstetricEligibility.requireObstetricEligible(patient);

        requireNotInFuture(request);
        PatientHospitalRegistration registration = resolveRegistration(patient, request.getRegistrationId(), request.getHospitalId());
        Hospital hospital = resolveHospital(patient, registration, request.getHospitalId());
        // QA D401: the record is written at the caller's acting hospital (the
        // body's hospital id is a claim), for a patient registered there.
        com.example.hms.security.tenant.TenantOwnership.requireOwnedByActingHospital(hospital, HOSPITAL_NOT_FOUND, hospital.getId());
        patientRegistrationGuard.requireRegisteredAt(patient.getId(), hospital.getId());
        com.example.hms.service.support.DeceasedPatientGuard.refuseCareAfterDeath(patient, request.getObservationTime(), "observationTime");
        requireRecordedDelivery(patient.getId());
        requireObservationFindings(request);
        Staff staff = resolveRecorderStaff(request.getRecordedByStaffId(), recorderUserId, hospital);
        User documentedBy = resolveRecorderUser(recorderUserId);
        PostpartumCarePlan carePlan = resolveCarePlan(patient, hospital, registration, request);
        PostpartumObservation superseded = resolveSupersededObservation(patientId, hospital.getId(), request.getSupersedesObservationId());

        PostpartumObservation observation = buildObservation(patient, hospital, registration, carePlan, staff, documentedBy, superseded, request);
        // QA D762: a check at birth -3 h was accepted and counted toward the
        // immediate-recovery checks. A postpartum check follows the birth.
        if (carePlan.getDeliveryOccurredAt() != null && observation.getObservationTime() != null
            && observation.getObservationTime().isBefore(carePlan.getDeliveryOccurredAt())) {
            throw new com.example.hms.exception.FieldBusinessException("observationTime", "maternity.postpartum.observationTime.beforeBirth");
        }
        AlertEvaluation evaluation = evaluateObservation(observation);

        ScheduleSnapshot snapshot = applyObservationToPlan(carePlan, observation, request, evaluation);
        observation.setSchedulePhaseAtEntry(snapshot.phase());
        observation.setNextDueAtSnapshot(snapshot.nextDueAt());
        observation.setOverdueSinceSnapshot(snapshot.overdueSince());

        PostpartumObservation saved = observationRepository.save(observation);
        carePlanRepository.save(carePlan);
        maternityVitalCharting.chartPostpartumObservation(saved);

        publishAlerts(saved);
        return mapper.toResponse(saved, carePlan);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PostpartumObservationResponseDTO> getRecentObservations(UUID patientId,
                                                                        UUID hospitalId,
                                                                        UUID carePlanId,
                                                                        int limit) {
        int effectiveLimit = Math.clamp(limit <= 0 ? 10 : limit, 1, 100);
        PostpartumCarePlan plan = resolvePlanForRead(patientId, hospitalId, carePlanId);
        List<PostpartumObservation> observations;
        if (plan != null) {
            observations = observationRepository.findByCarePlan_IdOrderByObservationTimeDesc(
                plan.getId(), PageRequest.of(0, effectiveLimit));
        } else if (hospitalId != null) {
            // E9 #59d — with no local care plan the observations follow the
            // patient across the readable hospitals; accounted. A local plan
            // keeps the by-plan read above: the plan is the acting hospital's
            // care-management object, not a record that travels.
            UUID requesterUserId = HospitalContextHolder.getContextOrEmpty().getPrincipalUserId();
            Set<UUID> readable = recordAccessPolicy.readableHospitalIds(requesterUserId, patientId, hospitalId);
            observations = observationRepository.findByPatient_IdAndHospital_IdInOrderByObservationTimeDesc(
                patientId, readable, PageRequest.of(0, effectiveLimit));
            reachRecorder.recordReach(patientId, hospitalId, requesterUserId, null,
                CrossHospitalReachRecorder.reachOf(observations.stream().map(o -> CrossHospitalReachRecorder.hospitalIdOf(o.getHospital())).toList(), hospitalId),
                "Cross-hospital postpartum observation read on the treatment relationship");
        } else {
            observations = observationRepository.findWithinRange(
                patientId, null, null, null, PageRequest.of(0, effectiveLimit));
        }
        return observations.stream()
            .map(o -> mapper.toResponse(o, plan))
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PostpartumObservationResponseDTO> searchObservations(UUID patientId,
                                                                     UUID hospitalId,
                                                                     UUID carePlanId,
                                                                     LocalDateTime from,
                                                                     LocalDateTime to,
                                                                     int page,
                                                                     int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.max(size, 1);
        PostpartumCarePlan plan = resolvePlanForRead(patientId, hospitalId, carePlanId);
        UUID resolvedHospitalId = hospitalId;
        if (resolvedHospitalId == null && plan != null) {
            resolvedHospitalId = plan.getHospital().getId();
        }
        List<PostpartumObservation> observations = observationRepository.findWithinRange(
            patientId,
            resolvedHospitalId,
            from,
            to,
            PageRequest.of(safePage, safeSize)
        );
        return observations.stream()
            .map(o -> mapper.toResponse(o, plan))
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PostpartumScheduleDTO getSchedule(UUID patientId, UUID hospitalId, UUID carePlanId) {
        PostpartumCarePlan plan = resolvePlanForRead(patientId, hospitalId, carePlanId);
        if (plan == null) {
            return PostpartumScheduleDTO.builder()
                .carePlanId(null)
                .phase(null)
                .immediateWindowComplete(false)
                .immediateChecksCompleted(0)
                .immediateCheckTarget(PostpartumCarePlan.IMMEDIATE_WINDOW_MINUTES / PostpartumCarePlan.IMMEDIATE_INTERVAL_MINUTES)
                .frequencyMinutes(null)
                .nextDueAt(null)
                .overdueSince(null)
                .overdue(false)
                .build();
        }
        PostpartumObservationResponseDTO response = mapper.toResponse(
            observationRepository.findFirstByCarePlan_IdOrderByObservationTimeDesc(plan.getId()).orElse(null),
            plan
        );
        PostpartumScheduleDTO schedule;
        if (response != null && response.getSchedule() != null) {
            schedule = response.getSchedule();
        } else {
            boolean overdue = plan.getNextDueAt() != null && plan.getNextDueAt().isBefore(LocalDateTime.now());
            Integer frequency = plan.currentCheckFrequencyMinutes();
            schedule = PostpartumScheduleDTO.builder()
                .carePlanId(plan.getId())
                .phase(plan.getActivePhase())
                .immediateWindowComplete(plan.isImmediateWindowCompleted())
                .immediateChecksCompleted(plan.getImmediateObservationsCompleted())
                .immediateCheckTarget(plan.getImmediateObservationTarget())
                .frequencyMinutes(frequency)
                .nextDueAt(plan.getNextDueAt())
                .overdueSince(plan.getOverdueSince())
                .overdue(overdue)
                .build();
        }
        schedule.setScreening(proResponseService.summaryForCarePlan(plan));
        return schedule;
    }

    private PatientHospitalRegistration resolveRegistration(Patient patient, UUID registrationId, UUID hospitalId) {
        if (registrationId != null) {
            PatientHospitalRegistration registration = registrationRepository.findById(registrationId)
                .orElseThrow(() -> new ResourceNotFoundException("registration.notFound", registrationId));
            if (!registration.getPatient().getId().equals(patient.getId())) {
                throw new com.example.hms.exception.FieldBusinessException("registrationId", "maternity.registration.otherPatient");
            }
            return registration;
        }
        if (hospitalId != null) {
            return registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(patient.getId(), hospitalId)
                .orElse(null);
        }
        return registrationRepository.findByPatientId(patient.getId()).stream()
            .filter(PatientHospitalRegistration::isActive)
            .findFirst()
            .orElse(null);
    }

    private Hospital resolveHospital(Patient patient, PatientHospitalRegistration registration, UUID requestedHospitalId) {
        if (registration != null && registration.getHospital() != null) {
            return registration.getHospital();
        }
        if (requestedHospitalId != null) {
            return hospitalRepository.findClinicalById(requestedHospitalId)
                .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND, requestedHospitalId));
        }
        if (patient.getHospitalId() != null) {
            return hospitalRepository.findClinicalById(patient.getHospitalId())
                .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND, patient.getHospitalId()));
        }
        throw new BusinessException("postpartum.hospital.required");
    }

    private Staff resolveRecorderStaff(UUID staffId, UUID recorderUserId, Hospital hospital) {
        if (staffId != null) {
            Staff staff = staffRepository.findByIdAndActiveTrue(staffId)
                .orElseThrow(() -> new ResourceNotFoundException("staff.not.found.or.inactive", staffId));
            if (hospital != null && staff.getHospital() != null
                && !hospital.getId().equals(staff.getHospital().getId())) {
                throw new com.example.hms.exception.FieldBusinessException("recordedByStaffId", "maternity.recorder.hospitalMismatch");
            }
            // QA D503 class: the recorder is the caller, not a colleague named in the body.
            com.example.hms.security.CallerIdentity.requireCallerUnlessSuperAdmin(staff);
            return staff;
        }
        if (recorderUserId == null) {
            return null;
        }
        if (hospital != null) {
            return staffRepository.findByUserIdAndHospitalId(recorderUserId, hospital.getId()).orElse(null);
        }
        return com.example.hms.service.support.StaffRecords.acting(staffRepository, recorderUserId).orElse(null);
    }

    private User resolveRecorderUser(UUID recorderUserId) {
        if (recorderUserId == null) {
            return null;
        }
        return userRepository.findById(recorderUserId).orElse(null);
    }

    /** How far back a recorded birth still opens postpartum care (QA D517). */
    static final int POSTPARTUM_DELIVERY_LOOKBACK_DAYS = 365;

    /**
     * QA D517: a postpartum observation was accepted for a woman with no
     * recorded delivery, which opened a care plan dated "now" for a birth that
     * never happened. The birth must be on file first (at any hospital: a
     * mother may deliver at one and be followed at another). An existing plan
     * does not count: plans created before this rule had no delivery either.
     */
    private void requireRecordedDelivery(UUID patientId) {
        LocalDateTime since = LocalDateTime.now(java.time.ZoneId.systemDefault()).minusDays(POSTPARTUM_DELIVERY_LOOKBACK_DAYS);
        if (!deliveryRecordRepository.existsByPatient_IdAndBirthDateTimeGreaterThanEqual(patientId, since)) {
            throw new BusinessException("maternity.postpartum.noDelivery");
        }
    }

    private PostpartumCarePlan resolveCarePlan(Patient patient,
                                               Hospital hospital,
                                               PatientHospitalRegistration registration,
                                               PostpartumObservationRequestDTO request) {
        if (request.getCarePlanId() != null) {
            return carePlanRepository.findByIdAndPatient_IdAndHospital_Id(
                    request.getCarePlanId(), patient.getId(), hospital.getId())
                .orElseThrow(() -> new ResourceNotFoundException("postpartum.carePlan.notFound", request.getCarePlanId()));
        }
        Optional<PostpartumCarePlan> existing = carePlanRepository
            .findFirstByPatient_IdAndHospital_IdAndActiveTrueOrderByCreatedAtDesc(patient.getId(), hospital.getId());
        LocalDateTime latestBirth = deliveryRecordRepository
            .findFirstByPatient_IdAndHospital_IdOrderByBirthDateTimeDesc(patient.getId(), hospital.getId())
            .map(com.example.hms.model.labor.DeliveryRecord::getBirthDateTime)
            .orElse(null);
        if (existing.isPresent() && latestBirth != null && existing.get().getDeliveryOccurredAt() != null
            && existing.get().getDeliveryOccurredAt().isBefore(latestBirth)) {
            // QA D215 (D162): the active plan belongs to an earlier delivery.
            // Close it; the new birth starts its own plan in immediate recovery.
            existing.get().markClosed(latestBirth);
            carePlanRepository.save(existing.get());
            existing = Optional.empty();
        }
        if (existing.isPresent()) {
            PostpartumCarePlan plan = existing.get();
            if (plan.getRegistration() == null && registration != null) {
                plan.setRegistration(registration);
            }
            if (plan.getDeliveryOccurredAt() == null) {
                plan.setDeliveryOccurredAt(resolveDeliveryTimestamp(request));
                plan.setNextDueAt(plan.getDeliveryOccurredAt()
                    .plusMinutes(PostpartumCarePlan.IMMEDIATE_INTERVAL_MINUTES));
            }
            return plan;
        }
        PostpartumCarePlan plan = PostpartumCarePlan.builder()
            .patient(patient)
            .hospital(hospital)
            .registration(registration)
            .deliveryOccurredAt(request.getDeliveryOccurredAt() == null && latestBirth != null
                ? latestBirth : resolveDeliveryTimestamp(request))
            .build();
        if (plan.getDeliveryOccurredAt() == null) {
            plan.setDeliveryOccurredAt(LocalDateTime.now());
        }
        plan.setNextDueAt(plan.getDeliveryOccurredAt()
            .plusMinutes(PostpartumCarePlan.IMMEDIATE_INTERVAL_MINUTES));
        return carePlanRepository.save(plan);
    }

    /**
     * QA D268: an observation dated a day ahead closed the immediate-recovery
     * window and moved a haemorrhage patient to 8-hourly checks. A check is
     * recorded when it was done, so a time ahead of the server clock (beyond a
     * small skew between devices) is refused, as is a delivery in the future.
     */
    private static void requireNotInFuture(PostpartumObservationRequestDTO request) {
        LocalDateTime limit = LocalDateTime.now(java.time.ZoneId.systemDefault()).plus(CLOCK_SKEW);
        if (request.getObservationTime() != null && request.getObservationTime().isAfter(limit)) {
            throw new com.example.hms.exception.FieldBusinessException("observationTime", "maternity.postpartum.observationTime.future");
        }
        if (request.getDeliveryOccurredAt() != null && request.getDeliveryOccurredAt().isAfter(limit)) {
            throw new com.example.hms.exception.FieldBusinessException("deliveryOccurredAt", "maternity.postpartum.deliveryTime.future");
        }
        if (request.getOriginalEntryTime() != null && request.getOriginalEntryTime().isAfter(limit)) {
            throw new com.example.hms.exception.FieldBusinessException("originalEntryTime", "maternity.postpartum.observationTime.future");
        }
    }

    private LocalDateTime resolveDeliveryTimestamp(PostpartumObservationRequestDTO request) {
        if (request.getDeliveryOccurredAt() != null) {
            return request.getDeliveryOccurredAt();
        }
        if (request.getObservationTime() != null) {
            return request.getObservationTime();
        }
        return LocalDateTime.now();
    }

    private PostpartumObservation resolveSupersededObservation(UUID patientId, UUID hospitalId, UUID observationId) {
        if (observationId == null) {
            return null;
        }
        return observationRepository.findByIdAndPatient_IdAndHospital_Id(observationId, patientId, hospitalId)
            .orElseThrow(() -> new BusinessException("maternity.postpartum.originalNotFound"));
    }

    @SuppressWarnings("java:S107") // builder method needs all domain objects to construct observation
    private PostpartumObservation buildObservation(Patient patient,
                                                   Hospital hospital,
                                                   PatientHospitalRegistration registration,
                                                   PostpartumCarePlan carePlan,
                                                   Staff staff,
                                                   User documentedBy,
                                                   PostpartumObservation superseded,
                                                   PostpartumObservationRequestDTO request) {
        LocalDateTime observationTime = request.getObservationTime() != null
            ? request.getObservationTime()
            : LocalDateTime.now();
        PostpartumObservation observation = PostpartumObservation.builder()
            .patient(patient)
            .hospital(hospital)
            .registration(registration)
            .carePlan(carePlan)
            .recordedByStaff(staff)
            .documentedBy(documentedBy)
            .observationTime(observationTime)
            .documentedAt(LocalDateTime.now())
            .lateEntry(Boolean.TRUE.equals(request.getLateEntry()))
            .originalEntryTime(request.getOriginalEntryTime())
            .temperatureCelsius(request.getTemperatureCelsius())
            .systolicBpMmHg(request.getSystolicBpMmHg())
            .diastolicBpMmHg(request.getDiastolicBpMmHg())
            .pulseBpm(request.getPulseBpm())
            .respirationsPerMin(request.getRespirationsPerMin())
            .painScore(request.getPainScore())
            .fundusHeightCm(request.getFundusHeightCm())
            .fundusTone(request.getFundusTone())
            .bladderStatus(request.getBladderStatus())
            .lochiaAmount(request.getLochiaAmount())
            .lochiaCharacter(request.getLochiaCharacter())
            .lochiaNotes(request.getLochiaNotes())
            .perineumFindings(request.getPerineumFindings())
            .uterineAtonySuspected(Boolean.TRUE.equals(request.getUterineAtonySuspected()))
            .excessiveBleeding(Boolean.TRUE.equals(request.getExcessiveBleeding()))
            .estimatedBloodLossMl(request.getEstimatedBloodLossMl())
            .uterotonicGiven(Boolean.TRUE.equals(request.getUterotonicGiven()))
            .hemorrhageProtocolActivated(Boolean.TRUE.equals(request.getHemorrhageProtocolActivated()))
            .foulLochiaOdor(Boolean.TRUE.equals(request.getFoulLochiaOdor()))
            .uterineTenderness(Boolean.TRUE.equals(request.getUterineTenderness()))
            .chillsOrRigors(Boolean.TRUE.equals(request.getChillsOrRigors()))
            .moodStatus(request.getMoodStatus())
            .supportStatus(request.getSupportStatus())
            .sleepStatus(request.getSleepStatus())
            .psychosocialNotes(request.getPsychosocialNotes())
            .mentalHealthReferralSuggested(Boolean.TRUE.equals(request.getMentalHealthReferralSuggested()))
            .socialSupportReferralSuggested(Boolean.TRUE.equals(request.getSocialSupportReferralSuggested()))
            .painManagementReferralSuggested(Boolean.TRUE.equals(request.getPainManagementReferralSuggested()))
            .educationNotes(request.getEducationNotes())
            .educationCompleted(Boolean.TRUE.equals(request.getEducationCompleted()))
            .postpartumVisitDate(request.getPostpartumVisitDate())
            .dischargeChecklistComplete(Boolean.TRUE.equals(request.getDischargeChecklistComplete()))
            .rhImmunoglobulinCompleted(Boolean.TRUE.equals(request.getRhImmunoglobulinCompleted()))
            .immunizationsUpdated(Boolean.TRUE.equals(request.getImmunizationsUpdated()))
            .hemorrhageProtocolConfirmed(Boolean.TRUE.equals(request.getHemorrhageProtocolConfirmed()))
            .uterotonicAvailabilityConfirmed(Boolean.TRUE.equals(request.getUterotonicAvailabilityConfirmed()))
            .contactInfoVerified(Boolean.TRUE.equals(request.getContactInfoVerified()))
            .followUpContactMethod(request.getFollowUpContactMethod())
            .dischargeSafetyNotes(request.getDischargeSafetyNotes())
            .signoffName(request.getSignoffName())
            .signoffCredentials(request.getSignoffCredentials())
            .signedAt(request.getSignedAt())
            .supersedesObservation(superseded)
            .build();
        if (request.getEducationTopics() != null) {
            observation.getEducationTopics().addAll(request.getEducationTopics());
        }
        return observation;
    }

    /** Policy 2026-11-20: the one maternal rule set (setter-injected; absent, its published defaults). */
    private com.example.hms.service.vitals.MaternalEarlyWarningRules maternalRules =
        new com.example.hms.service.vitals.MaternalEarlyWarningRules();

    @org.springframework.beans.factory.annotation.Autowired
    void setMaternalRules(com.example.hms.service.vitals.MaternalEarlyWarningRules maternalRules) {
        this.maternalRules = maternalRules;
    }

    private AlertEvaluation evaluateObservation(PostpartumObservation observation) {
        List<PostpartumObservationAlert> alerts = new ArrayList<>();
        boolean escalateMonitoring = false;
        boolean hemorrhageAlert = false;
        boolean infectionAlert = false;

        if (hasHemorrhageIndicators(observation)) {
            alerts.add(buildAlert(PostpartumAlertType.HEMORRHAGE, PostpartumAlertSeverity.URGENT,
                "postpartum-hemorrhage",
                alertText("postpartum-hemorrhage"),
                "Bleeding Assessment"));
            // CR-06 class: the alert asks for the protocol; it does not record that anyone started it.
            escalateMonitoring = true;
            hemorrhageAlert = true;
        }

        if (hasInfectionIndicators(observation)) {
            alerts.add(buildAlert(PostpartumAlertType.INFECTION, PostpartumAlertSeverity.URGENT,
                "postpartum-infection",
                alertText("postpartum-infection"),
                "Infection Screening"));
            escalateMonitoring = true;
            infectionAlert = true;
        }

        // QA D1890, r54 (provisional): severe blood pressure. The shared rule judges it: obstetric
        // (URGENT) up to 42 days after the birth, the adult rule (a recheck warning) after that. It
        // warns: the observation is saved either way.
        com.example.hms.service.vitals.SevereHypertension.Verdict bloodPressure = judgeBloodPressure(observation);
        if (bloodPressure.obstetric()) {
            alerts.add(buildAlert(PostpartumAlertType.HYPERTENSION, PostpartumAlertSeverity.URGENT,
                com.example.hms.service.vitals.SevereHypertension.ALERT_CODE,
                alertText(com.example.hms.service.vitals.SevereHypertension.ALERT_CODE),
                "Blood Pressure"));
        } else if (bloodPressure.adult()) {
            alerts.add(buildAlert(PostpartumAlertType.HYPERTENSION, PostpartumAlertSeverity.CAUTION,
                com.example.hms.service.vitals.SevereHypertension.ADULT_ALERT_CODE,
                alertText(com.example.hms.service.vitals.SevereHypertension.ADULT_ALERT_CODE),
                "Blood Pressure"));
        }

        // Policy 2026-11-20 (provisional, CRADLE add-on): the shock index (pulse ÷ systolic). Severe shock
        // is URGENT and pages the team; the yellow range is a CAUTION. The numbers are the rule set's.
        com.example.hms.service.vitals.MaternalEarlyWarning.HardAlert shock =
            com.example.hms.service.vitals.MaternalEarlyWarning.shockAlert(maternalRules,
                observation.getPulseBpm(), observation.getSystolicBpMmHg());
        if (shock == com.example.hms.service.vitals.MaternalEarlyWarning.HardAlert.SEVERE_SHOCK) {
            alerts.add(buildAlert(PostpartumAlertType.HEMORRHAGE, PostpartumAlertSeverity.URGENT,
                "postpartum-severe-shock",
                alertText("postpartum-severe-shock"),
                "Shock Index"));
            escalateMonitoring = true;
        } else if (shock == com.example.hms.service.vitals.MaternalEarlyWarning.HardAlert.SHOCK) {
            alerts.add(buildAlert(PostpartumAlertType.HEMORRHAGE, PostpartumAlertSeverity.CAUTION,
                "postpartum-shock",
                alertText("postpartum-shock"),
                "Shock Index"));
        }

        if (observation.getPainScore() != null && observation.getPainScore() >= PAIN_ALERT_THRESHOLD) {
            alerts.add(buildAlert(PostpartumAlertType.PAIN, PostpartumAlertSeverity.CAUTION,
                "postpartum-pain",
                alertText("postpartum-pain"),
                "Pain Score"));
            observation.setPainManagementReferralSuggested(true);
        }

        applyPsychosocialFlags(observation);
        if (observation.isMentalHealthReferralSuggested()) {
            alerts.add(buildAlert(PostpartumAlertType.PSYCHOSOCIAL, PostpartumAlertSeverity.CAUTION,
                "postpartum-psychosocial",
                alertText("postpartum-psychosocial"),
                "Psychosocial Screening"));
        }

        alerts.forEach(observation::addAlert);
        return new AlertEvaluation(alerts, escalateMonitoring, hemorrhageAlert, infectionAlert);
    }

    private boolean hasHemorrhageIndicators(PostpartumObservation observation) {
        boolean vitalSignInstability = (observation.getSystolicBpMmHg() != null
            && observation.getSystolicBpMmHg() < HYPOTENSION_SYSTOLIC_THRESHOLD)
            || (observation.getPulseBpm() != null && observation.getPulseBpm() > TACHYCARDIA_THRESHOLD);

        boolean fundusConcern = observation.getFundusTone() != null
            && (observation.getFundusTone() == PostpartumFundusTone.BOGGY
            || observation.getFundusTone() == PostpartumFundusTone.SLIGHTLY_BOGGY
            || observation.getFundusTone() == PostpartumFundusTone.DEVIATED);

        boolean heavyLochia = observation.getLochiaAmount() != null
            && (observation.getLochiaAmount() == PostpartumLochiaAmount.HEAVY
            || observation.getLochiaAmount() == PostpartumLochiaAmount.EXCESSIVE);

        return observation.isExcessiveBleeding()
            || (observation.getEstimatedBloodLossMl() != null
                && observation.getEstimatedBloodLossMl() >= HEMORRHAGE_BLOOD_LOSS_THRESHOLD_ML)
            || observation.isUterineAtonySuspected()
            || fundusConcern
            || heavyLochia
            || vitalSignInstability;
    }

    private boolean hasInfectionIndicators(PostpartumObservation observation) {
        return (observation.getTemperatureCelsius() != null
            && observation.getTemperatureCelsius() >= FEVER_THRESHOLD_C)
            || observation.isFoulLochiaOdor()
            || observation.isUterineTenderness()
            || observation.isChillsOrRigors();
    }

    /**
     * r54: the observation's pressure under the shared rule, at the observation's time and hospital.
     * This path is after a birth by construction, so without the evaluator (a unit built outside
     * Spring) the reading is judged as postpartum; and a mother the rule finds in no scope (under 18,
     * her birth not readable here) is judged by the adult thresholds, which cover anyone who has
     * given birth once past the 42 days (r54 review, provisional).
     */
    private com.example.hms.service.vitals.SevereHypertension.Verdict judgeBloodPressure(PostpartumObservation observation) {
        Integer systolic = observation.getSystolicBpMmHg();
        Integer diastolic = observation.getDiastolicBpMmHg();
        if (severeHypertension == null) {
            return com.example.hms.service.vitals.SevereHypertension.judge(
                com.example.hms.service.vitals.SevereHypertension.Scope.POSTPARTUM, systolic, diastolic, false);
        }
        com.example.hms.service.vitals.SevereHypertension.Verdict verdict = severeHypertension.evaluate(
            observation.getPatient(),
            com.example.hms.service.recordaccess.CrossHospitalReachRecorder.hospitalIdOf(observation.getHospital()),
            systolic, diastolic, observation.getObservationTime(), false);
        if (verdict == null || verdict.scope() == com.example.hms.service.vitals.SevereHypertension.Scope.NONE) {
            return com.example.hms.service.vitals.SevereHypertension.judge(
                com.example.hms.service.vitals.SevereHypertension.Scope.ADULT, systolic, diastolic, false);
        }
        return verdict;
    }

    /**
     * Alert text in the staff locale (QA D226), like the labor alerts: never
     * composed in English in code. QA D1427: this is the stored copy; a reader of
     * the alert gets the sentence in her own language from the mapper.
     */
    private String alertText(String code) {
        return messageSource.getMessage(ALERT_MSG_PREFIX + code, null, NotificationLocales.STAFF);
    }

    private PostpartumObservationAlert buildAlert(PostpartumAlertType type, PostpartumAlertSeverity severity,
                                                  String code, String message, String triggeredBy) {
        // QA D216 (D172/D61): stored, charted and notified text in the staff
        // locale; the English literal is only the fallback.
        return PostpartumObservationAlert.builder()
            .type(type)
            .severity(severity)
            .code(code)
            .message(messageSource.getMessage(ALERT_MSG_PREFIX + code, null, message, NotificationLocales.STAFF))
            .triggeredBy(messageSource.getMessage("postpartum.alert.trigger." + code, null, triggeredBy,
                NotificationLocales.STAFF))
            .build();
    }

    private void applyPsychosocialFlags(PostpartumObservation observation) {
        if (observation.getMoodStatus() == PostpartumMoodStatus.DEPRESSED
            || observation.getMoodStatus() == PostpartumMoodStatus.TEARFUL
            || observation.getMoodStatus() == PostpartumMoodStatus.WITHDRAWN) {
            observation.setMentalHealthReferralSuggested(true);
        }
        if (observation.getSupportStatus() == PostpartumSupportStatus.LIMITED
            || observation.getSupportStatus() == PostpartumSupportStatus.NONE) {
            observation.setSocialSupportReferralSuggested(true);
        }
    }

    private ScheduleSnapshot applyObservationToPlan(PostpartumCarePlan plan,
                                                    PostpartumObservation observation,
                                                    PostpartumObservationRequestDTO request,
                                                    AlertEvaluation evaluation) {
        boolean escalateMonitoring = evaluation.escalateMonitoring();
        plan.setLastObservationAt(observation.getObservationTime());
        if (plan.getDeliveryOccurredAt() == null) {
            plan.setDeliveryOccurredAt(resolveDeliveryTimestamp(request));
        }
        if (plan.getRegistration() == null && observation.getRegistration() != null) {
            plan.setRegistration(observation.getRegistration());
        }

        boolean monitoringCheck = isMonitoringCheck(request);
        LocalDateTime dueBefore = plan.getNextDueAt();
        if (!monitoringCheck) {
            // QA D1181 (round 22): a mood, education or discharge note is
            // recorded, but it checks nothing - it moved the next 15-minute
            // check of a haemorrhaging mother by 15 minutes and cleared
            // "En retard". Only a check moves the clock; a note can at most
            // escalate the shift monitoring, which brings the next check
            // forward, never back.
            applyNonCheckScheduling(plan, observation, request, escalateMonitoring, dueBefore);
        } else if (plan.isImmediatePhase() && !plan.isImmediateWindowCompleted()) {
            // QA D268: a haemorrhage on this plan, now or earlier in the window,
            // keeps the 15-minute checks until the midwife confirms
            // stabilization; the clock and the check count alone do not end them.
            // CR-06 class: indicators keep them whether or not anyone attested the protocol.
            boolean haemorrhageOnPlan = evaluation.hemorrhageDetected()
                || observation.isHemorrhageProtocolActivated()
                || (plan.getId() != null && observationRepository.existsHaemorrhageOnPlan(plan.getId()));
            applyImmediatePhaseScheduling(plan, observation, request, haemorrhageOnPlan);
            // QA D104: a critical alert that closes the immediate window (e.g. a
            // haemorrhage with stabilization confirmed) must land in enhanced
            // monitoring, not in the routine 8-hour shift baseline.
            if ((escalateMonitoring || haemorrhageOnPlan) && plan.isImmediateWindowCompleted()) {
                applyShiftPhaseScheduling(plan, observation, request, true);
            }
        } else {
            applyShiftPhaseScheduling(plan, observation, request, escalateMonitoring);
        }

        applyProtocolFlags(plan, observation);
        applyDischargeFlags(plan, observation);
        applyReferralFlags(plan, observation);
        applyOverdueTracking(plan);

        return new ScheduleSnapshot(plan.getActivePhase(), plan.getNextDueAt(), plan.getOverdueSince());
    }

    /**
     * QA D1151 (round 21): an observation records something. Blank ones were
     * saved with every vital null and counted as the 15-minute checks of a
     * haemorrhaging woman. At least one finding is required: a vital sign,
     * the uterus, the lochia, the perineum, bleeding, a sign of infection
     * (round 22: foul lochia, uterine tenderness, chills were refused as
     * "nothing entered"), the mood, education or a discharge note.
     */
    static void requireObservationFindings(PostpartumObservationRequestDTO request) {
        com.example.hms.service.support.ClinicalContent.requireAny("temperatureCelsius",
            "maternity.postpartum.findingsRequired",
            request.getTemperatureCelsius(), request.getSystolicBpMmHg(), request.getDiastolicBpMmHg(),
            request.getPulseBpm(), request.getRespirationsPerMin(), request.getPainScore(),
            request.getFundusHeightCm(), request.getFundusTone(), request.getBladderStatus(),
            request.getLochiaAmount(), request.getLochiaCharacter(), request.getLochiaNotes(),
            request.getPerineumFindings(), request.getEstimatedBloodLossMl(), request.getExcessiveBleeding(),
            request.getUterineAtonySuspected(), request.getFoulLochiaOdor(), request.getUterineTenderness(),
            request.getChillsOrRigors(), request.getHemorrhageProtocolActivated(),
            request.getStabilizationConfirmed(), request.getMoodStatus(), request.getSupportStatus(),
            request.getSleepStatus(), request.getPsychosocialNotes(), request.getEducationTopics(),
            request.getEducationNotes(), request.getDischargeSafetyNotes());
    }

    /**
     * QA D1151 / D1181: what counts as a monitoring check - a vital sign or an
     * assessment of the uterus or the bleeding. Only a check counts toward the
     * immediate-recovery checks and moves the next-due time. A mood, sleep,
     * support, pain, bladder, perineum, education or discharge entry is
     * recorded but checks nothing. A ticked box counts only when ticked
     * ({@code Boolean.FALSE} is the form's default, not a finding).
     * {@code PostpartumMonitoringCheckGuardTest} classifies every request
     * property, so a new one cannot reach the clock unclassified.
     */
    static boolean isMonitoringCheck(PostpartumObservationRequestDTO request) {
        Object[] checks = {request.getTemperatureCelsius(), request.getSystolicBpMmHg(), request.getDiastolicBpMmHg(),
            request.getPulseBpm(), request.getRespirationsPerMin(), request.getFundusHeightCm(), request.getFundusTone(),
            request.getLochiaAmount(), request.getLochiaCharacter(), request.getEstimatedBloodLossMl(),
            request.getExcessiveBleeding(), request.getUterineAtonySuspected(), request.getUterineTenderness(),
            request.getFoulLochiaOdor()};
        for (Object check : checks) {
            if (com.example.hms.service.support.ClinicalContent.isPresent(check)) {
                return true;
            }
        }
        return false;
    }

    private void applyImmediatePhaseScheduling(PostpartumCarePlan plan,
                                               PostpartumObservation observation,
                                               PostpartumObservationRequestDTO request,
                                               boolean haemorrhageOnPlan) {
        if (isMonitoringCheck(request)) {
            plan.incrementImmediateObservationCount();
        }
        LocalDateTime windowEnd = plan.getDeliveryOccurredAt()
            .plusMinutes(PostpartumCarePlan.IMMEDIATE_WINDOW_MINUTES);
        boolean targetMet = plan.getImmediateObservationsCompleted() >= plan.getImmediateObservationTarget();
        boolean outsideWindow = observation.getObservationTime().isAfter(windowEnd);
        boolean stabilization = Boolean.TRUE.equals(request.getStabilizationConfirmed());
        boolean closes = haemorrhageOnPlan ? stabilization : (targetMet || outsideWindow || stabilization);
        if (closes) {
            plan.setImmediateWindowCompleted(true);
            plan.setStabilizationAchievedAt(observation.getObservationTime());
            plan.markActivePhase(PostpartumSchedulePhase.SHIFT_BASELINE);
            int frequency = sanitizeFrequency(request.getShiftFrequencyMinutes());
            plan.setShiftFrequencyMinutes(frequency);
            plan.setNextDueAt(observation.getObservationTime().plusMinutes(frequency));
        } else {
            plan.setNextDueAt(observation.getObservationTime()
                .plusMinutes(PostpartumCarePlan.IMMEDIATE_INTERVAL_MINUTES));
        }
    }

    /**
     * QA D1181: an observation that is not a monitoring check leaves the
     * immediate-recovery window, the check count and the next-due time as they
     * were. In the shift phase an escalation (a critical alert, or enhanced
     * monitoring asked for) still applies, but the next check can only come
     * earlier than it was due, never later.
     */
    private void applyNonCheckScheduling(PostpartumCarePlan plan,
                                         PostpartumObservation observation,
                                         PostpartumObservationRequestDTO request,
                                         boolean escalateMonitoring,
                                         LocalDateTime dueBefore) {
        if (plan.isImmediatePhase() && !plan.isImmediateWindowCompleted()) {
            return;
        }
        boolean escalation = escalateMonitoring || Boolean.TRUE.equals(request.getEnhancedMonitoring());
        if (!escalation) {
            return;
        }
        applyShiftPhaseScheduling(plan, observation, request, escalateMonitoring);
        LocalDateTime dueAfter = plan.getNextDueAt();
        if (dueBefore != null && (dueAfter == null || dueAfter.isAfter(dueBefore))) {
            plan.setNextDueAt(dueBefore);
        }
    }

    private void applyShiftPhaseScheduling(PostpartumCarePlan plan,
                                           PostpartumObservation observation,
                                           PostpartumObservationRequestDTO request,
                                           boolean escalateMonitoring) {
        int frequency = sanitizeFrequency(request.getShiftFrequencyMinutes() != null
            ? request.getShiftFrequencyMinutes()
            : plan.getShiftFrequencyMinutes());
        boolean enhancedRequested = Boolean.TRUE.equals(request.getEnhancedMonitoring());
        boolean resolveEnhanced = Boolean.TRUE.equals(request.getEnhancedMonitoringResolved());

        if ((enhancedRequested || escalateMonitoring) && plan.getActivePhase() != PostpartumSchedulePhase.DISCHARGE_PLANNING) {
            plan.markActivePhase(PostpartumSchedulePhase.ENHANCED_MONITORING);
            int enhancedFrequency = sanitizeFrequency(request.getEnhancedMonitoringFrequencyMinutes() != null
                ? request.getEnhancedMonitoringFrequencyMinutes()
                : Math.max(PostpartumCarePlan.MIN_SHIFT_FREQUENCY_MINUTES, frequency / 2));
            plan.setShiftFrequencyMinutes(enhancedFrequency);
            plan.setEscalationReason(messageSource.getMessage("postpartum.escalation.critical", null,
                "Critical postpartum alert triggered", NotificationLocales.STAFF));
            plan.setNextDueAt(observation.getObservationTime().plusMinutes(enhancedFrequency));
        } else if (plan.isEnhancedMonitoring() && resolveEnhanced) {
            plan.markActivePhase(PostpartumSchedulePhase.SHIFT_BASELINE);
            plan.setShiftFrequencyMinutes(frequency);
            plan.setEscalationReason(null);
            plan.setNextDueAt(observation.getObservationTime().plusMinutes(frequency));
        } else {
            plan.setShiftFrequencyMinutes(frequency);
            if (plan.getActivePhase() == PostpartumSchedulePhase.DISCHARGE_PLANNING) {
                plan.setNextDueAt(null);
            } else {
                plan.setNextDueAt(observation.getObservationTime().plusMinutes(frequency));
            }
        }
    }

    private void applyProtocolFlags(PostpartumCarePlan plan, PostpartumObservation observation) {
        if (observation.isHemorrhageProtocolConfirmed()) {
            plan.setHemorrhageProtocolConfirmed(true);
        }
        if (observation.isUterotonicAvailabilityConfirmed()) {
            plan.setUterotonicAvailabilityConfirmed(true);
        }
        if (observation.isRhImmunoglobulinCompleted()) {
            plan.setRhImmunoglobulinCompleted(true);
        }
        if (observation.isImmunizationsUpdated()) {
            plan.setImmunizationsUpdated(true);
        }
        if (observation.isContactInfoVerified()) {
            plan.setContactInfoVerified(true);
        }
    }

    private void applyDischargeFlags(PostpartumCarePlan plan, PostpartumObservation observation) {
        if (observation.getFollowUpContactMethod() != null) {
            plan.setFollowUpContactMethod(observation.getFollowUpContactMethod());
        }
        if (observation.getDischargeSafetyNotes() != null) {
            plan.setDischargeSafetyNotes(observation.getDischargeSafetyNotes());
        }
        if (observation.getPostpartumVisitDate() != null) {
            plan.setPostpartumVisitDate(observation.getPostpartumVisitDate());
        }
        if (observation.isDischargeChecklistComplete()) {
            plan.setDischargeChecklistComplete(true);
            plan.markActivePhase(PostpartumSchedulePhase.DISCHARGE_PLANNING);
            plan.markClosed(LocalDateTime.now());
        }
    }

    private void applyReferralFlags(PostpartumCarePlan plan, PostpartumObservation observation) {
        if (observation.isMentalHealthReferralSuggested()) {
            plan.setMentalHealthReferralOutstanding(true);
        }
        if (observation.isSocialSupportReferralSuggested()) {
            plan.setSocialSupportReferralOutstanding(true);
        }
        if (observation.isPainManagementReferralSuggested()) {
            plan.setPainFollowupOutstanding(true);
        }
    }

    private void applyOverdueTracking(PostpartumCarePlan plan) {
        LocalDateTime nextDue = plan.getNextDueAt();
        if (nextDue != null && nextDue.isBefore(LocalDateTime.now())) {
            plan.setOverdueSince(nextDue);
        } else {
            // QA D215: a check due in the future is not overdue; a stale
            // overdueSince from an earlier miss must not survive it.
            plan.setOverdueSince(null);
        }
    }

    private int sanitizeFrequency(Integer candidate) {
        int frequency = candidate == null ? PostpartumCarePlan.DEFAULT_SHIFT_FREQUENCY_MINUTES : candidate;
        if (frequency < PostpartumCarePlan.MIN_SHIFT_FREQUENCY_MINUTES) {
            frequency = PostpartumCarePlan.MIN_SHIFT_FREQUENCY_MINUTES;
        }
        if (frequency > PostpartumCarePlan.MAX_SHIFT_FREQUENCY_MINUTES) {
            frequency = PostpartumCarePlan.MAX_SHIFT_FREQUENCY_MINUTES;
        }
        return frequency;
    }

    private PostpartumCarePlan resolvePlanForRead(UUID patientId, UUID hospitalId, UUID carePlanId) {
        if (carePlanId != null) {
            return carePlanRepository.findByIdAndPatient_IdAndHospital_Id(carePlanId, patientId, hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("postpartum.carePlan.notFound", carePlanId));
        }
        if (hospitalId != null) {
            return carePlanRepository.findFirstByPatient_IdAndHospital_IdAndActiveTrueOrderByCreatedAtDesc(patientId, hospitalId)
                .orElse(null);
        }
        List<PostpartumCarePlan> plans = carePlanRepository.findByPatient_IdAndActiveTrue(patientId);
        return plans.isEmpty() ? null : plans.get(0);
    }

    private void publishAlerts(PostpartumObservation observation) {
        if (observation.getAlerts() == null || observation.getAlerts().isEmpty()) {
            return;
        }
        User documentedBy = observation.getDocumentedBy();
        // QA D605: the team is told even when the documenter is unknown.
        boolean notifyDocumenter = documentedBy != null && documentedBy.getUsername() != null;
        String fullName = observation.getPatient() != null
            ? java.util.Objects.toString(observation.getPatient().getFullName(), "")
            : "";
        observation.getAlerts().stream()
            .filter(alert -> alert.getSeverity() == PostpartumAlertSeverity.URGENT)
            .forEach(alert -> publishUrgentAlert(alert, observation, documentedBy, fullName, notifyDocumenter));
    }

    /** The documenting clinician's own notice, in her language (QA D665). Never throws. */
    private void notifyDocumenter(PostpartumObservationAlert alert, User documentedBy, String fullName, String messageKey,
                                  java.util.List<Object> messageArgs, String measured) {
        // Read by the documenting clinician, in her language (QA D665).
        // QA D216: the type is a translated label, never the raw enum.
        Object typeKey = alert.getType() == null ? ""
            : NotificationLocalizer.key("postpartum.alert.type." + alert.getType().name());
        Object patientArg = fullName.isBlank() ? NotificationLocalizer.key("patient.fallback.generic") : fullName;
        try {
            notificationService.createNotification("postpartum.alert.notification",
                new Object[]{typeKey, patientArg,
                    com.example.hms.service.maternity.ObstetricAlertEscalationWorker.alertMessageArg(
                        messageKey, messageArgs, measured)}, documentedBy.getUsername(), "MATERNITY_ALERT");
        } catch (RuntimeException ex) {
            log.warn("Failed to create postpartum alert notification: {}", ex.getMessage());
        }
    }

    private void publishUrgentAlert(PostpartumObservationAlert alert, PostpartumObservation observation, User documentedBy,
                                    String fullName, boolean notifyDocumenter) {
        // QA D665: the alert sentence travels as its key, rendered per reader.
        String messageKey = alert.getCode() == null ? null : ALERT_MSG_PREFIX + alert.getCode();
        // QA D4105: with what was measured and when; three readings are three distinguishable alerts.
        com.example.hms.service.escalation.UrgentAlertReading reading =
            com.example.hms.service.escalation.UrgentAlertReading.postpartum(
                alert.getType() == null ? null : alert.getType().name(), observation.getSystolicBpMmHg(),
                observation.getDiastolicBpMmHg(), observation.getPulseBpm(), observation.getEstimatedBloodLossMl(),
                observation.getTemperatureCelsius(),
                com.example.hms.service.escalation.UrgentAlertReading.timeOf(observation.getObservationTime(),
                    observation.getHospital()));
        com.example.hms.service.escalation.UrgentAlertReading.Sentence sentence = reading.wrap(messageKey, null);
        String wordedKey = sentence == null ? null : sentence.key();
        java.util.List<Object> wordedArgs = sentence == null ? null : sentence.args();
        String measured = reading.text(messageSource, NotificationLocales.STAFF, alert.getMessage());
        if (notifyDocumenter) {
            notifyDocumenter(alert, documentedBy, fullName, wordedKey, wordedArgs, measured);
        }
        if (obstetricAlertEscalation != null && observation.getHospital() != null && observation.getPatient() != null) {
            // Stored on the escalation row: staff-locale text (the worker re-keys its notifications).
            java.util.Locale locale = NotificationLocales.STAFF;
            String patientName = fullName.isBlank()
                ? messageSource.getMessage("patient.fallback.generic", null, locale) : fullName;
            String typeLabel = alert.getType() == null ? ""
                : messageSource.getMessage("postpartum.alert.type." + alert.getType().name(), null, locale);
            String message = messageSource.getMessage("postpartum.alert.notification",
                new Object[]{typeLabel, patientName, measured}, locale);
            obstetricAlertEscalation.raiseAfterCommit(new com.example.hms.service.maternity.ObstetricAlertEscalationService.UrgentAlert(
                observation.getHospital().getId(), observation.getPatient().getId(), patientName,
                com.example.hms.service.maternity.ObstetricAlertEscalationService.SOURCE_POSTPARTUM, observation.getId(),
                alert.getType() == null ? null : alert.getType().name(), typeLabel, measured,
                documentedBy == null ? null : documentedBy.getId(), message, wordedKey, wordedArgs));
        }
    }

    private record AlertEvaluation(List<PostpartumObservationAlert> alerts,
                                   boolean escalateMonitoring,
                                   boolean hemorrhageDetected,
                                   boolean infectionDetected) {
    }

    private record ScheduleSnapshot(PostpartumSchedulePhase phase,
                                     LocalDateTime nextDueAt,
                                     LocalDateTime overdueSince) {
    }
}
