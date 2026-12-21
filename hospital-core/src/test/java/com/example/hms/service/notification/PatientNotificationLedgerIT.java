package com.example.hms.service.notification;

import com.example.hms.BaseIT;
import com.example.hms.enums.NotificationChannel;
import com.example.hms.enums.NotificationDeliveryStatus;
import com.example.hms.enums.PatientNotificationEvent;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientNotificationDelivery;
import com.example.hms.model.User;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientNotificationDeliveryRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.service.EmailService;
import com.example.hms.service.SmsService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.test.web.client.MockRestServiceServer;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The delivery ledger against the test database (V312; EntitySchemaValidationIT checks the migration): the
 * idempotency key is enforced by the database, the claim is exclusive, the manual retry is scoped
 * to the hospital, and one sweep round trip through the real queries. SMS and mail transports are
 * mocks: nothing is ever sent.
 *
 * <p>The real {@code PatientNotificationDispatchScheduler} sweeps every 30 s in this same Spring context,
 * with the real clock. A row due now could be claimed by it between the save and the test's own claim,
 * and the test then saw its first claim lose (2026-11-21 CI flake; the sweep's claim and the test's were
 * still exclusive, exactly one won). So every row here falls due an hour from now ({@link #dueAt}), which
 * the scheduler never lists while the test runs, and the test claims, requeues and sweeps "at" that time.
 */
@DisplayName("Patient notification ledger (database)")
class PatientNotificationLedgerIT extends BaseIT {

    private static final AtomicInteger SEQ = new AtomicInteger((int) (System.nanoTime() % 100_000));

    @Autowired private PatientNotificationDeliveryRepository repository;
    @Autowired private PatientRepository patientRepository;
    @Autowired private HospitalRepository hospitalRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PatientChannelConsent consent;
    @Autowired private PatientNotificationRenderer renderer;
    @Autowired private SmsService smsService;
    @Autowired private EmailService emailService;
    @Autowired private PatientNotificationProperties properties;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Clock clock;
    @Autowired private com.example.hms.repository.PatientHospitalRegistrationRepository registrations;
    @Autowired private com.example.hms.repository.NotificationPreferenceRepository preferences;
    @Autowired private com.example.hms.repository.AppointmentRepository appointments;
    @Autowired private com.example.hms.repository.ImagingReportRepository imagingReports;
    @Autowired private com.example.hms.repository.UltrasoundReportRepository ultrasoundReports;
    @Autowired private com.example.hms.service.i18n.PatientLocaleResolver localeResolver;
    @Autowired private org.springframework.context.MessageSource messageSource;

    private Hospital hospital;
    private Hospital otherHospital;
    private Patient patient;
    private User account;
    /** When this test's rows fall due: an hour ahead, out of reach of the scheduled sweep. */
    private LocalDateTime dueAt;

    @BeforeEach
    void seed() {
        dueAt = LocalDateTime.now(clock).plusHours(1).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        hospital = hospital();
        otherHospital = hospital();
        int n = SEQ.incrementAndGet();
        account = userRepository.save(User.builder()
            .username("pnd-it-user-" + n)
            .passwordHash("noop")
            .email("pnd-it-user-" + n + "@hospital.test")
            .firstName("Awa")
            .lastName("PND-IT-" + n)
            .phoneNumber("+22671" + String.format("%06d", n % 1_000_000))
            .build());
        patient = patientRepository.save(Patient.builder()
            .user(account)
            .firstName("Awa")
            .lastName("PND-IT-" + n)
            .dateOfBirth(java.time.LocalDate.of(1990, 1, 1))
            .gender("FEMALE")
            .phoneNumberPrimary("+22670" + String.format("%06d", n % 1_000_000))
            .email("pnd-it-" + n + "@patient.test")
            .hospitalId(hospital.getId())
            .build());
    }

    private Hospital hospital() {
        int n = SEQ.incrementAndGet();
        return hospitalRepository.save(Hospital.builder()
            .name("PND-IT Hospital " + n)
            .code("PND" + n)
            .city("Ouagadougou")
            .country("Burkina Faso")
            .address("1 Main St")
            .phoneNumber("+22656" + String.format("%06d", n % 1_000_000))
            .email("pnd" + n + "@hospital.test")
            .build());
    }

    @AfterEach
    void clean() {
        jdbc.update("delete from clinical.patient_notification_deliveries where patient_id = ?", patient.getId());
        jdbc.update("delete from clinical.patient_hospital_registrations where patient_id = ?", patient.getId());
        patientRepository.deleteById(patient.getId());
        userRepository.deleteById(account.getId());
        hospitalRepository.deleteById(hospital.getId());
        hospitalRepository.deleteById(otherHospital.getId());
    }

    private PatientNotificationLedger ledgerWithRealTransports() {
        SmsService sms = Mockito.mock(SmsService.class);
        Mockito.when(sms.deliversRealSms()).thenReturn(true);
        EmailService mail = Mockito.mock(EmailService.class);
        Mockito.when(mail.deliversRealEmail()).thenReturn(true);
        return new PatientNotificationLedger(repository, patientRepository, consent, sms, mail, clock,
            transactionManager);
    }

    @Test
    void provenanceProjectsOnlyTheAccountAtTheDeliveryHospitalEvenAfterRegistrationCloses() {
        assertThat(patientRepository.findNotificationAccountScoped(patient.getId(), hospital.getId())).isEmpty();
        registrations.saveAndFlush(com.example.hms.model.PatientHospitalRegistration.builder()
            .patient(patient).hospital(hospital).mrn("cdx-" + UUID.randomUUID())
            .registrationDate(java.time.LocalDate.now(clock)).active(false).build());
        assertThat(patientRepository.findNotificationAccountScoped(patient.getId(), hospital.getId())).contains(account.getId());
        assertThat(patientRepository.findNotificationAccountScoped(patient.getId(), otherHospital.getId())).isEmpty();
        assertThat(patientRepository.findNotificationAccountScoped(UUID.randomUUID(), hospital.getId())).isEmpty();
    }

    @Autowired private com.example.hms.repository.RoleRepository roleRepository;
    @Autowired private com.example.hms.repository.UserRoleHospitalAssignmentRepository assignmentRepository;

    @Test
    @DisplayName("QA r73 D3700: a recorder's name is read only for staff of the reader's hospital (PostgreSQL)")
    void recorderNamesAreReadOnlyForStaffOfTheReadersHospital() {
        int n = SEQ.incrementAndGet();
        User receptionist = userRepository.saveAndFlush(User.builder()
            .username("pnd-it-desk-" + n).passwordHash("noop").email("pnd-it-desk-" + n + "@hospital.test")
            .firstName("Test").lastName("Accueil").phoneNumber("+22672" + String.format("%06d", n % 1_000_000))
            .build());
        var desk = roleRepository.findByCode("ROLE_RECEPTIONIST").orElseGet(() -> roleRepository.save(
            com.example.hms.model.Role.builder().name("RECEPTIONIST").code("ROLE_RECEPTIONIST").build()));
        var patientRole = roleRepository.findByCode("ROLE_PATIENT").orElseGet(() -> roleRepository.save(
            com.example.hms.model.Role.builder().name("PATIENT").code("ROLE_PATIENT").build()));
        var deskAtA = assignmentRepository.saveAndFlush(com.example.hms.model.UserRoleHospitalAssignment.builder()
            .assignmentCode("PND-DESK-" + n).startDate(java.time.LocalDate.now(clock)).registeredBy(receptionist)
            .user(receptionist).hospital(hospital).role(desk).assignedAt(LocalDateTime.now(clock)).active(true).build());
        // A patient's own role at the hospital does not make the patient "staff" there.
        var patientAtA = assignmentRepository.saveAndFlush(com.example.hms.model.UserRoleHospitalAssignment.builder()
            .assignmentCode("PND-PAT-" + n).startDate(java.time.LocalDate.now(clock)).registeredBy(account)
            .user(account).hospital(hospital).role(patientRole).assignedAt(LocalDateTime.now(clock)).active(true).build());
        try {
            var ids = List.of(receptionist.getId(), account.getId());
            assertThat(userRepository.findStaffActorNamesAtHospital(ids, hospital.getId()))
                .extracting(com.example.hms.repository.UserRepository.ClinicalActorName::getId)
                .containsExactly(receptionist.getId());
            assertThat(userRepository.findStaffActorNamesAtHospital(ids, otherHospital.getId())).isEmpty();

            var labels = new ConsentRecorderLabels(userRepository);
            var atB = new com.example.hms.payload.dto.notification.PatientNotificationDeliveryDTO();
            labels.forStaffViewer(ids, otherHospital.getId()).apply(atB, receptionist.getId(), account.getId());
            assertThat(atB.getConsentRecordedByKind()).isEqualTo("OTHER_FACILITY");
            assertThat(atB.getConsentRecordedByName()).isNull();
            var atA = new com.example.hms.payload.dto.notification.PatientNotificationDeliveryDTO();
            labels.forStaffViewer(ids, hospital.getId()).apply(atA, receptionist.getId(), account.getId());
            assertThat(atA.getConsentRecordedByKind()).isEqualTo("STAFF");
            assertThat(atA.getConsentRecordedByName()).isEqualTo("Test Accueil");
        } finally {
            assignmentRepository.deleteAll(List.of(deskAtA, patientAtA));
            userRepository.deleteById(receptionist.getId());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void aCommittedConsentChangeCannotRewriteTheRefusalThatQueuedTheTrace(boolean enabledAfterDecision) throws Exception {
        registrations.saveAndFlush(com.example.hms.model.PatientHospitalRegistration.builder()
            .patient(patient).hospital(hospital).mrn("cdx-" + UUID.randomUUID())
            .registrationDate(java.time.LocalDate.now(clock)).active(true).build());
        UUID originalActor = account.getId();
        LocalDateTime originalTime = LocalDateTime.of(2026, 11, 23, 8, 0);
        UUID laterActor = UUID.randomUUID();
        for (NotificationChannel channel : List.of(NotificationChannel.SMS, NotificationChannel.EMAIL)) {
            var choice = com.example.hms.model.NotificationPreference.builder().user(account)
                .notificationType(com.example.hms.enums.NotificationType.LAB_RESULT).channel(channel).build();
            choice.recordChoice(false, originalActor, originalTime);
            preferences.saveAndFlush(choice);
        }
        PatientRepository hookedPatients = Mockito.mock(PatientRepository.class,
            org.mockito.AdditionalAnswers.delegatesTo(patientRepository));
        var changed = new java.util.concurrent.atomic.AtomicBoolean();
        Mockito.doAnswer(call -> {
            if (changed.compareAndSet(false, true)) {
                TransactionTemplate operatorWrite = new TransactionTemplate(transactionManager);
                operatorWrite.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                operatorWrite.executeWithoutResult(status -> {
                    userRepository.lockForNotificationPreferences(account.getId()).orElseThrow();
                    var choices = preferences.findByUser_IdAndNotificationType(account.getId(),
                        com.example.hms.enums.NotificationType.LAB_RESULT);
                    choices.forEach(choice -> choice.recordChoice(enabledAfterDecision, laterActor, originalTime.plusMinutes(1)));
                    preferences.saveAllAndFlush(choices);
                });
            }
            return patientRepository.findNotificationAccountScoped(patient.getId(), hospital.getId());
        }).when(hookedPatients).findNotificationAccountScoped(patient.getId(), hospital.getId());
        SmsService sms = Mockito.mock(SmsService.class);
        EmailService mail = Mockito.mock(EmailService.class);
        Mockito.when(sms.deliversRealSms()).thenReturn(true);
        Mockito.when(mail.deliversRealEmail()).thenReturn(true);
        var ledger = new PatientNotificationLedger(repository, hookedPatients, consent, sms, mail, clock, transactionManager);
        try {
            UUID subject = UUID.randomUUID();
            assertThat(ledger.enqueue(PatientNotificationEvent.LAB_RESULT_AVAILABLE, hospital.getId(), patient.getId(), subject))
                .isEmpty();
            var traces = repository.findAll().stream().filter(row -> subject.equals(row.getSubjectId())).toList();
            assertThat(changed).isTrue();
            assertThat(traces).hasSize(2).allSatisfy(row -> {
                assertThat(row.getStatus()).isEqualTo(NotificationDeliveryStatus.SKIPPED);
                assertThat(row.getErrorCode()).isEqualTo("OPTED_OUT");
                assertThat(row.getConsentRecordedBy()).isEqualTo(originalActor);
                assertThat(row.getConsentRecordedAt()).isEqualTo(originalTime);
            });
            assertAdminEndpointShowsOriginalRefusal(originalActor);
            Mockito.verify(sms).deliversRealSms();
            Mockito.verify(mail).deliversRealEmail();
            Mockito.verifyNoMoreInteractions(sms, mail);
        } finally {
            jdbc.update("delete from security.notification_preferences where user_id=?", account.getId());
        }
    }

    private void assertAdminEndpointShowsOriginalRefusal(UUID originalActor) throws Exception {
        // Real HTTP controller, admin search and database; only the caller's pinned scope is supplied.
        var scope = Mockito.mock(com.example.hms.security.tenant.ActingScopeResolver.class);
        Mockito.when(scope.requirePinned()).thenReturn(hospital.getId());
        var admin = new PatientNotificationDeliveryAdminService(repository, patientRepository,
            new ConsentRecorderLabels(userRepository),
            Mockito.mock(com.example.hms.repository.AppointmentRepository.class),
            Mockito.mock(com.example.hms.repository.BillingInvoiceRepository.class),
            Mockito.mock(com.example.hms.repository.LabOrderRepository.class), scope,
            Mockito.mock(com.example.hms.utility.RoleValidator.class), clock);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
            new com.example.hms.controller.PatientNotificationDeliveryController(admin)).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/patient-notification-deliveries").param("status", "SKIPPED"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$.data.content.length()").value(2))
            // QA r73 D3700: the refusal is the patient's own; the reader gets a kind, never an account id.
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$.data.content[*].consentRecordedByKind")
                .value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("PATIENT"))))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$.data.content[0].consentRecordedBy").doesNotExist())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(originalActor.toString()))))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$.data.content[*].consentRecordedAt")
                .value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.startsWith("2026-11-23T08:00"))));
    }

    @Test
    @DisplayName("queued twice, stored once per channel; nothing of the message, number or address on disk")
    void queuedOncePerChannel() {
        PatientNotificationLedger ledger = ledgerWithRealTransports();
        UUID orderId = UUID.randomUUID();

        assertThat(ledger.enqueue(PatientNotificationEvent.LAB_RESULT_AVAILABLE, hospital.getId(), patient.getId(),
            orderId)).containsExactly(NotificationChannel.SMS, NotificationChannel.EMAIL);
        assertThat(ledger.enqueue(PatientNotificationEvent.LAB_RESULT_AVAILABLE, hospital.getId(), patient.getId(),
            orderId)).isEmpty();

        List<String> rows = repository.findAll().stream()
            .filter(r -> r.getPatientId().equals(patient.getId()))
            .map(r -> String.join("|", r.getEventType().name(), String.valueOf(r.getSubjectId()),
                r.getChannel().name(), r.getIdempotencyKey(), r.getStatus().name(), String.valueOf(r.getErrorCode())))
            .toList();
        assertThat(rows).hasSize(2).allSatisfy(row -> assertThat(row)
            .doesNotContain(patient.getPhoneNumberPrimary().substring(4))
            .doesNotContain("@patient.test"));
        List<String> columns = jdbc.queryForList("select lower(column_name) from information_schema.columns "
            + "where lower(table_schema) = 'clinical' and lower(table_name) = 'patient_notification_deliveries'",
            String.class);
        assertThat(columns).contains("idempotency_key", "error_code")
            .doesNotContain("phone", "phone_number", "email", "recipient", "body", "message");
    }

    @Test
    @DisplayName("the database refuses a second row with the same key")
    void theKeyIsUnique() {
        UUID subject = UUID.randomUUID();
        repository.saveAndFlush(row(subject, hospital.getId()));

        PatientNotificationDelivery duplicate = row(subject, hospital.getId());
        assertThatThrownBy(() -> repository.saveAndFlush(duplicate))
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("of two claims on one due row exactly one wins")
    void theClaimIsExclusive() {
        PatientNotificationDelivery saved = repository.saveAndFlush(row(UUID.randomUUID(), hospital.getId()));
        LocalDateTime now = dueAt.plusSeconds(1);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        List<NotificationDeliveryStatus> open = PatientNotificationDispatchService.OPEN;

        Integer first = tx.execute(s -> repository.claim(saved.getId(), open, 5, now, now.plusMinutes(5)));
        Integer second = tx.execute(s -> repository.claim(saved.getId(), open, 5, now, now.plusMinutes(5)));

        assertThat(first).isEqualTo(1);
        assertThat(second).isZero();
    }

    @Test
    @DisplayName("an outcome is written only by the sweep that still holds the claim")
    void theOutcomeNeedsTheClaimToken() {
        PatientNotificationDelivery saved = repository.saveAndFlush(row(UUID.randomUUID(), hospital.getId()));
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        List<NotificationDeliveryStatus> open = PatientNotificationDispatchService.OPEN;
        LocalDateTime firstClaim = dueAt;
        LocalDateTime secondClaim = firstClaim.plusMinutes(6);
        tx.execute(s -> repository.claim(saved.getId(), open, 5, firstClaim, firstClaim.plusMinutes(5)));
        // The first send outlived its lease: a second sweep claimed the row again.
        tx.execute(s -> repository.claim(saved.getId(), open, 5, secondClaim, secondClaim.plusMinutes(5)));

        Integer stale = tx.execute(s -> repository.markFailure(saved.getId(), firstClaim, open,
            NotificationDeliveryStatus.FAILED, "OUTCOME_UNKNOWN", firstClaim, firstClaim));
        Integer current = tx.execute(s -> repository.markSent(saved.getId(), secondClaim, open,
            NotificationDeliveryStatus.SENT, secondClaim));

        assertThat(stale).as("the first sweep lost its claim and writes nothing").isZero();
        assertThat(current).isEqualTo(1);
        PatientNotificationDelivery reloaded = repository.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(NotificationDeliveryStatus.SENT);
        assertThat(reloaded.getErrorCode()).isNull();
    }

    @Test
    @DisplayName("a FAILED row is requeued only from its own hospital, and only once")
    void requeueIsScopedAndOnce() {
        PatientNotificationDelivery row = row(UUID.randomUUID(), hospital.getId());
        row.setStatus(NotificationDeliveryStatus.FAILED);
        row.setAttempts(5);
        row.setErrorCode("PROVIDER_UNREACHABLE");
        PatientNotificationDelivery saved = repository.saveAndFlush(row);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        // Requeued "at" dueAt: back in the queue, but not yet due for the scheduled sweep.
        LocalDateTime now = dueAt;
        UUID admin = UUID.randomUUID();

        Integer foreign = tx.execute(s -> repository.requeueFailed(saved.getId(), otherHospital.getId(),
            NotificationDeliveryStatus.FAILED, NotificationDeliveryStatus.PENDING, now, admin, 0));
        Integer own = tx.execute(s -> repository.requeueFailed(saved.getId(), hospital.getId(),
            NotificationDeliveryStatus.FAILED, NotificationDeliveryStatus.PENDING, now, admin, 0));
        Integer again = tx.execute(s -> repository.requeueFailed(saved.getId(), hospital.getId(),
            NotificationDeliveryStatus.FAILED, NotificationDeliveryStatus.PENDING, now, admin, 0));

        assertThat(foreign).isZero();
        assertThat(own).isEqualTo(1);
        assertThat(again).isZero();
        PatientNotificationDelivery reloaded = repository.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(NotificationDeliveryStatus.PENDING);
        assertThat(reloaded.getAttempts()).isZero();
        assertThat(reloaded.getManualRetries()).isEqualTo(1);
        assertThat(reloaded.getLastRetriedBy()).isEqualTo(admin);
        assertThat(repository.findByIdAndHospitalId(saved.getId(), otherHospital.getId())).isEmpty();
        assertThat(repository.searchForHospital(otherHospital.getId(),
            List.of(NotificationDeliveryStatus.values()), PageRequest.of(0, 10)).getContent()).isEmpty();
        assertThat(repository.countByStatusForHospital(hospital.getId())).isNotEmpty();

        // A delayed copy of the first HTTP request must not win after the worker fails again.
        reloaded.setStatus(NotificationDeliveryStatus.FAILED);
        reloaded.setErrorCode("PROVIDER_UNREACHABLE");
        repository.saveAndFlush(reloaded);
        Integer replay = tx.execute(s -> repository.requeueFailed(saved.getId(), hospital.getId(),
            NotificationDeliveryStatus.FAILED, NotificationDeliveryStatus.PENDING, now, admin, 0));
        assertThat(replay).isZero();
        Integer freshGeneration = tx.execute(s -> repository.requeueFailed(saved.getId(), hospital.getId(),
            NotificationDeliveryStatus.FAILED, NotificationDeliveryStatus.PENDING, now, admin, 1));
        assertThat(freshGeneration).isEqualTo(1);
    }

    @Test
    @DisplayName("one sweep round trip: a result that no longer exists is SKIPPED and nothing is sent")
    void sweepRoundTrip() {
        // Satisfy the current-recipient proof so this test reaches its withdrawn-subject check.
        patient.setVerifiedSmsRecipient(patient.getPhoneNumberPrimary());
        patient.setVerifiedEmailRecipient(patient.getEmail());
        patientRepository.saveAndFlush(patient);
        PatientNotificationDelivery saved = repository.saveAndFlush(row(UUID.randomUUID(), hospital.getId()));
        // The production service and queries, on a clock that has reached dueAt.
        PatientNotificationDispatchService sweepAtDueTime = new PatientNotificationDispatchService(repository,
            renderer, smsService, emailService, properties,
            Clock.offset(clock, java.time.Duration.ofHours(1).plusSeconds(1)), transactionManager);

        sweepAtDueTime.dispatchPending();

        PatientNotificationDelivery reloaded = repository.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(NotificationDeliveryStatus.SKIPPED);
        assertThat(reloaded.getErrorCode()).isEqualTo("SUBJECT_WITHDRAWN");
        // QA r111 P3-10: the sweep's claim is not an attempt when nothing is sent: none is shown.
        assertThat(reloaded.getAttempts()).isZero();
        assertThat(reloaded.getLastAttemptAt()).isNull();
    }

    @Test
    @DisplayName("review of #1735: a retry skipped by the sweep keeps its real attempt and that attempt's time")
    void aSkippedRetryKeepsItsRealAttemptTime() {
        patient.setVerifiedSmsRecipient(patient.getPhoneNumberPrimary());
        patient.setVerifiedEmailRecipient(patient.getEmail());
        patientRepository.saveAndFlush(patient);
        java.time.LocalDateTime realAttemptAt = dueAt.minusHours(2).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        PatientNotificationDelivery retry = row(UUID.randomUUID(), hospital.getId());
        retry.setStatus(NotificationDeliveryStatus.RETRYING);
        retry.setAttempts(1);
        retry.setLastAttemptAt(realAttemptAt);
        PatientNotificationDelivery saved = repository.saveAndFlush(retry);
        PatientNotificationDispatchService sweepAtDueTime = new PatientNotificationDispatchService(repository,
            renderer, smsService, emailService, properties,
            Clock.offset(clock, java.time.Duration.ofHours(1).plusSeconds(1)), transactionManager);

        sweepAtDueTime.dispatchPending();

        PatientNotificationDelivery reloaded = repository.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(NotificationDeliveryStatus.SKIPPED);
        assertThat(reloaded.getAttempts()).isEqualTo(1);
        assertThat(reloaded.getLastAttemptAt()).isEqualTo(realAttemptAt);
    }

    @Test
    @DisplayName("skipped reason counts include all pages of only the selected hospital")
    void skippedReasonCountsStayWithinHospital() {
        PatientNotificationDelivery own = row(UUID.randomUUID(), hospital.getId());
        own.setStatus(NotificationDeliveryStatus.SKIPPED);
        own.setErrorCode("RECIPIENT_UNVERIFIED");
        PatientNotificationDelivery foreign = row(UUID.randomUUID(), otherHospital.getId());
        foreign.setStatus(NotificationDeliveryStatus.SKIPPED);
        foreign.setErrorCode("RECIPIENT_UNVERIFIED");
        PatientNotificationDelivery failed = row(UUID.randomUUID(), hospital.getId());
        failed.setStatus(NotificationDeliveryStatus.FAILED);
        failed.setErrorCode("RECIPIENT_UNVERIFIED");
        PatientNotificationDelivery unspecified = row(UUID.randomUUID(), hospital.getId());
        unspecified.setStatus(NotificationDeliveryStatus.SKIPPED);
        repository.saveAllAndFlush(List.of(own, foreign, failed, unspecified));

        assertThat(repository.countReasonsForHospital(hospital.getId(), NotificationDeliveryStatus.SKIPPED))
            .hasSize(2).anySatisfy(count -> {
                assertThat(count[0]).isEqualTo("RECIPIENT_UNVERIFIED");
                assertThat(count[1]).isEqualTo(1L);
            }).anySatisfy(count -> {
                assertThat(count[0]).isNull();
                assertThat(count[1]).isEqualTo(1L);
            });
    }

    @Test
    @DisplayName("K3: a simulated provider failure goes RETRYING, then FAILED after the last attempt, through the "
        + "real gateway and sweep; the same event queued again adds no row, and an operator retry reuses the row")
    void simulatedProviderFailureEndsFailedWithoutDuplicates() {
        String phone = patient.getPhoneNumberPrimary();
        // A real IKODDI gateway with the dev QA switch on: the allowlist and the simulation both list the number.
        RestClient.Builder builder = RestClient.builder().baseUrl("https://ikoddi.test/api/v1");
        MockRestServiceServer provider = MockRestServiceServer.bindTo(builder).build();
        com.example.hms.service.integration.SmsRecipientAllowlist allowlist =
            com.example.hms.service.integration.SmsRecipientAllowlist.parse(phone, "IKODDI");
        SmsService simulatedSms = new com.example.hms.service.IkoddiSmsServiceImpl(
            com.example.hms.service.integration.SimulatedSmsGateways.ikoddi(builder.build(), allowlist,
                com.example.hms.service.integration.SmsSimulatedFailures.parse(phone, allowlist,
                    new String[] {"dev"}, "IKODDI")),
            Mockito.mock(com.example.hms.service.AuditEventLogService.class));
        EmailService noMail = Mockito.mock(EmailService.class);
        // Queued "an hour from now", out of reach of the scheduled sweep running in this context.
        Clock queueClock = Clock.offset(clock, java.time.Duration.ofHours(1));
        PatientNotificationLedger ledger = new PatientNotificationLedger(repository, patientRepository, consent,
            simulatedSms, noMail, queueClock, transactionManager);
        UUID orderId = UUID.randomUUID();

        assertThat(ledger.enqueue(PatientNotificationEvent.LAB_RESULT_AVAILABLE, hospital.getId(), patient.getId(),
            orderId)).containsExactly(NotificationChannel.SMS);
        assertThat(ledger.enqueue(PatientNotificationEvent.LAB_RESULT_AVAILABLE, hospital.getId(), patient.getId(),
            orderId)).as("the identical event again").isEmpty();
        PatientNotificationDelivery queued = smsRowsFor(orderId).get(0);

        PatientNotificationRenderer renders = Mockito.mock(PatientNotificationRenderer.class,
            org.mockito.AdditionalAnswers.delegatesTo(renderer));
        Mockito.doReturn(new PatientNotificationRenderer.Prepared(NotificationChannel.SMS, phone, null, "texte"))
            .when(renders).prepare(Mockito.eq(queued.getId()), Mockito.any(), Mockito.any());
        int max = properties.getMaxAttempts();
        for (int attempt = 1; attempt <= max; attempt++) {
            // Each sweep runs two hours after the last one: past any backoff (capped at an hour).
            sweepAt(renders, simulatedSms, attempt);
            PatientNotificationDelivery reloaded = repository.findById(queued.getId()).orElseThrow();
            assertThat(reloaded.getAttempts()).isEqualTo(attempt);
            assertThat(reloaded.getErrorCode()).isEqualTo("PROVIDER_UNREACHABLE");
            assertThat(reloaded.getStatus()).isEqualTo(attempt < max
                ? NotificationDeliveryStatus.RETRYING : NotificationDeliveryStatus.FAILED);
        }
        assertThat(ledger.enqueue(PatientNotificationEvent.LAB_RESULT_AVAILABLE, hospital.getId(), patient.getId(),
            orderId)).as("a FAILED row is not queued again").isEmpty();

        // The operator retry puts the same row back; it fails again as RETRYING, still one row.
        LocalDateTime requeuedAt = LocalDateTime.now(clock).plusHours(1 + 2L * max)
            .truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        Integer requeued = new TransactionTemplate(transactionManager).execute(status -> repository.requeueFailed(
            queued.getId(), hospital.getId(), NotificationDeliveryStatus.FAILED, NotificationDeliveryStatus.PENDING,
            requeuedAt, UUID.randomUUID(), 0));
        assertThat(requeued).isEqualTo(1);
        sweepAt(renders, simulatedSms, max + 1);
        PatientNotificationDelivery retried = repository.findById(queued.getId()).orElseThrow();
        assertThat(retried.getStatus()).isEqualTo(NotificationDeliveryStatus.RETRYING);
        assertThat(retried.getErrorCode()).isEqualTo("PROVIDER_UNREACHABLE");
        assertThat(retried.getManualRetries()).isEqualTo(1);
        assertThat(smsRowsFor(orderId)).hasSize(1);
        provider.verify(); // not one request reached the provider
    }

    private static final String SIMULATED = "+22600000901";
    private static final String NOT_SIMULATED = "+22600000902";

    /** The SMS transport, gateway and verification of a dev deployment with {@link #SIMULATED} on the list. */
    private record SimulatedDev(SmsService sms, PatientRecipientVerification verification,
                                MockRestServiceServer provider) {
    }

    private SimulatedDev simulatedDev() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://ikoddi.test/api/v1");
        MockRestServiceServer provider = MockRestServiceServer.bindTo(builder).build();
        com.example.hms.service.integration.SmsRecipientAllowlist allowlist =
            com.example.hms.service.integration.SmsRecipientAllowlist.parse(SIMULATED + "," + NOT_SIMULATED, "IKODDI");
        com.example.hms.service.integration.IkoddiGateway gateway =
            com.example.hms.service.integration.SimulatedSmsGateways.ikoddi(builder.build(), allowlist,
                com.example.hms.service.integration.SmsSimulatedFailures.parse(SIMULATED, allowlist,
                    new String[] {"dev"}, "IKODDI"));
        SmsService sms = new com.example.hms.service.IkoddiSmsServiceImpl(gateway,
            Mockito.mock(com.example.hms.service.AuditEventLogService.class));
        PatientRecipientVerification verification = new PatientRecipientVerification(
            new org.springframework.beans.factory.support.StaticListableBeanFactory(
                java.util.Map.of("smsGateway", gateway))
                .getBeanProvider(com.example.hms.service.integration.SimulatedSmsFailureCheck.class));
        return new SimulatedDev(sms, verification, provider);
    }

    /** The production renderer with {@code verification}; the lab result {@code orderId} reads as released. */
    private PatientNotificationRenderer rendererWith(PatientRecipientVerification verification, UUID orderId) {
        com.example.hms.repository.LabOrderRepository orders =
            Mockito.mock(com.example.hms.repository.LabOrderRepository.class);
        com.example.hms.model.LabOrder order = new com.example.hms.model.LabOrder();
        order.setStatus(com.example.hms.enums.LabOrderStatus.COMPLETED);
        Mockito.when(orders.findById(orderId)).thenReturn(java.util.Optional.of(order));
        com.example.hms.repository.LabResultRepository results =
            Mockito.mock(com.example.hms.repository.LabResultRepository.class);
        com.example.hms.model.LabResult released = new com.example.hms.model.LabResult();
        released.setReleased(true);
        Mockito.when(results.findByLabOrder_Id(orderId)).thenReturn(List.of(released));
        return new PatientNotificationRenderer(repository, patientRepository, hospitalRepository, appointments,
            orders, results, imagingReports, ultrasoundReports, consent, localeResolver, messageSource, clock,
            properties, verification);
    }

    private PatientNotificationLedger queueingLedger(SmsService sms) {
        // Queued "an hour from now", out of reach of the scheduled sweep running in this context.
        return new PatientNotificationLedger(repository, patientRepository, consent, sms,
            Mockito.mock(EmailService.class), Clock.offset(clock, java.time.Duration.ofHours(1)), transactionManager);
    }

    @Test
    @DisplayName("K3: an unverified number on the simulated-failure list passes verification in the real renderer, "
        + "goes RETRYING, then FAILED after the last attempt; the identical event adds no row")
    void simulatedNumberPassesVerificationAndEndsFailed() {
        patient.setPhoneNumberPrimary(SIMULATED);
        patient = patientRepository.saveAndFlush(patient);
        assertThat(patient.getVerifiedSmsRecipient()).as("never verified").isNull();
        SimulatedDev dev = simulatedDev();
        PatientNotificationLedger ledger = queueingLedger(dev.sms());
        UUID orderId = UUID.randomUUID();
        PatientNotificationRenderer renders = rendererWith(dev.verification(), orderId);

        assertThat(ledger.enqueue(PatientNotificationEvent.LAB_RESULT_AVAILABLE, hospital.getId(), patient.getId(),
            orderId)).containsExactly(NotificationChannel.SMS);
        assertThat(ledger.enqueue(PatientNotificationEvent.LAB_RESULT_AVAILABLE, hospital.getId(), patient.getId(),
            orderId)).as("the identical event again").isEmpty();
        PatientNotificationDelivery queued = smsRowsFor(orderId).get(0);
        int max = properties.getMaxAttempts();
        for (int attempt = 1; attempt <= max; attempt++) {
            sweepAt(renders, dev.sms(), attempt);
            PatientNotificationDelivery reloaded = repository.findById(queued.getId()).orElseThrow();
            assertThat(reloaded.getErrorCode()).as("attempt " + attempt).isEqualTo("PROVIDER_UNREACHABLE");
            assertThat(reloaded.getAttempts()).isEqualTo(attempt);
            assertThat(reloaded.getStatus()).isEqualTo(attempt < max
                ? NotificationDeliveryStatus.RETRYING : NotificationDeliveryStatus.FAILED);
        }
        assertThat(ledger.enqueue(PatientNotificationEvent.LAB_RESULT_AVAILABLE, hospital.getId(), patient.getId(),
            orderId)).as("the identical event after FAILED").isEmpty();
        assertThat(smsRowsFor(orderId)).hasSize(1);
        dev.provider().verify(); // not one request reached the provider
    }

    @Test
    @DisplayName("K3: with the simulated-failure list set, an unverified number not on it is still SKIPPED as "
        + "RECIPIENT_UNVERIFIED")
    void unverifiedNumberOffTheSimulatedListIsStillSkipped() {
        patient.setPhoneNumberPrimary(NOT_SIMULATED);
        patient = patientRepository.saveAndFlush(patient);
        SimulatedDev dev = simulatedDev();
        UUID orderId = UUID.randomUUID();

        assertThat(queueingLedger(dev.sms()).enqueue(PatientNotificationEvent.LAB_RESULT_AVAILABLE, hospital.getId(),
            patient.getId(), orderId)).containsExactly(NotificationChannel.SMS);
        sweepAt(rendererWith(dev.verification(), orderId), dev.sms(), 1);

        PatientNotificationDelivery row = smsRowsFor(orderId).get(0);
        assertThat(row.getStatus()).isEqualTo(NotificationDeliveryStatus.SKIPPED);
        assertThat(row.getErrorCode()).isEqualTo("RECIPIENT_UNVERIFIED");
        dev.provider().verify();
    }

    // QA R115-P3-01: the sweep's skip, on every reason and with every nullable parameter. On H2 the statement always
    // passed; PatientNotificationLedgerPostgresIT replays these on the engine that refused it.

    @Test
    @DisplayName("R115-P3-01: the skip statement takes no earlier attempt, an earlier attempt, and a refusal's recorder")
    void theSkipStatementBindsEveryNullableParameter() {
        LocalDateTime claimedAt = dueAt.plusMinutes(1);
        LocalDateTime realAttempt = dueAt.minusHours(2);
        LocalDateTime consentAt = dueAt.minusDays(3);
        PatientNotificationDelivery first = repository.saveAndFlush(claimedRow(1, claimedAt));
        PatientNotificationDelivery retry = repository.saveAndFlush(claimedRow(2, claimedAt));
        PatientNotificationDelivery refused = repository.saveAndFlush(claimedRow(1, claimedAt));
        PatientNotificationDelivery noCode = repository.saveAndFlush(claimedRow(2, claimedAt));
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        // No earlier attempt and no refusal: three nulls in one statement (the dev failure).
        assertThat(skipIn(tx, first.getId(), claimedAt, "RECIPIENT_UNVERIFIED", null, null, null)).isEqualTo(1);
        assertThat(skipIn(tx, retry.getId(), claimedAt, "SUBJECT_WITHDRAWN", realAttempt, null, null)).isEqualTo(1);
        assertThat(skipIn(tx, refused.getId(), claimedAt, "OPTED_OUT", null, account.getId(), consentAt)).isEqualTo(1);
        assertThat(skipIn(tx, noCode.getId(), claimedAt, null, realAttempt, account.getId(), consentAt)).isEqualTo(1);

        PatientNotificationDelivery never = repository.findById(first.getId()).orElseThrow();
        assertThat(never.getStatus()).isEqualTo(NotificationDeliveryStatus.SKIPPED);
        assertThat(never.getErrorCode()).isEqualTo("RECIPIENT_UNVERIFIED");
        assertThat(never.getAttempts()).isZero();
        assertThat(never.getLastAttemptAt()).isNull();
        assertThat(never.getConsentRecordedBy()).isNull();
        assertThat(never.getConsentRecordedAt()).isNull();
        PatientNotificationDelivery retried = repository.findById(retry.getId()).orElseThrow();
        assertThat(retried.getAttempts()).isEqualTo(1);
        assertThat(retried.getLastAttemptAt()).isEqualTo(realAttempt);
        PatientNotificationDelivery optedOut = repository.findById(refused.getId()).orElseThrow();
        assertThat(optedOut.getAttempts()).isZero();
        assertThat(optedOut.getLastAttemptAt()).isNull();
        assertThat(optedOut.getConsentRecordedBy()).isEqualTo(account.getId());
        assertThat(optedOut.getConsentRecordedAt()).isEqualTo(consentAt);
        PatientNotificationDelivery uncoded = repository.findById(noCode.getId()).orElseThrow();
        assertThat(uncoded.getStatus()).isEqualTo(NotificationDeliveryStatus.SKIPPED);
        assertThat(uncoded.getErrorCode()).isNull();
        assertThat(uncoded.getLastAttemptAt()).isEqualTo(realAttempt);
        // A claim that moved on changes nothing, with the same nulls.
        PatientNotificationDelivery stale = repository.saveAndFlush(claimedRow(1, claimedAt));
        assertThat(skipIn(tx, stale.getId(), claimedAt.minusMinutes(10), "RECIPIENT_UNVERIFIED", null, null, null)).isZero();
        assertThat(repository.findById(stale.getId()).orElseThrow().getStatus())
            .isEqualTo(NotificationDeliveryStatus.RETRYING);
    }

    @Test
    @DisplayName("R115-P3-01: the sweep closes an unverified contact as SKIPPED at once, and never retries it")
    void theSweepSkipsAnUnverifiedContact() {
        assertThat(patient.getVerifiedSmsRecipient()).as("never verified").isNull();
        PatientNotificationDelivery saved = repository.saveAndFlush(row(UUID.randomUUID(), hospital.getId()));

        sweepTwice(renderer);

        assertSkippedWithoutAnAttempt(saved.getId(), "RECIPIENT_UNVERIFIED");
    }

    @Test
    @DisplayName("R115-P3-01: the sweep closes a patient's opt-out as SKIPPED with who recorded it")
    void theSweepSkipsAnOptOut() {
        registrations.saveAndFlush(com.example.hms.model.PatientHospitalRegistration.builder()
            .patient(patient).hospital(hospital).mrn("r115-" + UUID.randomUUID())
            .registrationDate(java.time.LocalDate.now(clock)).active(true).build());
        LocalDateTime refusedAt = LocalDateTime.of(2026, 12, 20, 9, 30);
        var choice = com.example.hms.model.NotificationPreference.builder().user(account)
            .notificationType(com.example.hms.enums.NotificationType.LAB_RESULT).channel(NotificationChannel.SMS)
            .build();
        choice.recordChoice(false, account.getId(), refusedAt);
        preferences.saveAndFlush(choice);
        try {
            PatientNotificationDelivery saved = repository.saveAndFlush(row(UUID.randomUUID(), hospital.getId()));

            sweepTwice(renderer);

            PatientNotificationDelivery reloaded = assertSkippedWithoutAnAttempt(saved.getId(), "OPTED_OUT");
            assertThat(reloaded.getConsentRecordedBy()).isEqualTo(account.getId());
            assertThat(reloaded.getConsentRecordedAt()).isEqualTo(refusedAt);
        } finally {
            jdbc.update("delete from security.notification_preferences where user_id=?", account.getId());
        }
    }

    @Test
    @DisplayName("R115-P3-01: the sweep closes the reminder of a cancelled visit as SKIPPED, first attempt or retry")
    void theSweepSkipsACancelledVisit() {
        patient.setVerifiedSmsRecipient(patient.getPhoneNumberPrimary());
        patientRepository.saveAndFlush(patient);
        UUID visitId = UUID.randomUUID();
        UUID retriedVisitId = UUID.randomUUID();
        com.example.hms.repository.AppointmentRepository cancelledVisits =
            Mockito.mock(com.example.hms.repository.AppointmentRepository.class);
        for (UUID id : List.of(visitId, retriedVisitId)) {
            com.example.hms.model.Appointment cancelled = new com.example.hms.model.Appointment();
            cancelled.setStatus(com.example.hms.enums.AppointmentStatus.CANCELLED);
            cancelled.setAppointmentDate(java.time.LocalDate.now(clock).plusDays(2));
            cancelled.setStartTime(java.time.LocalTime.of(9, 0));
            Mockito.when(cancelledVisits.findById(id)).thenReturn(java.util.Optional.of(cancelled));
        }
        PatientNotificationRenderer renders = new PatientNotificationRenderer(repository, patientRepository,
            hospitalRepository, cancelledVisits, Mockito.mock(com.example.hms.repository.LabOrderRepository.class),
            Mockito.mock(com.example.hms.repository.LabResultRepository.class), imagingReports, ultrasoundReports,
            consent, localeResolver, messageSource, clock, properties, new PatientRecipientVerification());
        PatientNotificationDelivery saved = repository.saveAndFlush(
            rowOf(PatientNotificationEvent.APPOINTMENT_REMINDER, visitId));
        LocalDateTime realAttempt = dueAt.minusHours(2);
        PatientNotificationDelivery retry = rowOf(PatientNotificationEvent.APPOINTMENT_REMINDER, retriedVisitId);
        retry.setStatus(NotificationDeliveryStatus.RETRYING);
        retry.setAttempts(1);
        retry.setLastAttemptAt(realAttempt);
        PatientNotificationDelivery savedRetry = repository.saveAndFlush(retry);

        sweepTwice(renders);

        assertSkippedWithoutAnAttempt(saved.getId(), "SUBJECT_WITHDRAWN");
        PatientNotificationDelivery retried = repository.findById(savedRetry.getId()).orElseThrow();
        assertThat(retried.getStatus()).isEqualTo(NotificationDeliveryStatus.SKIPPED);
        assertThat(retried.getErrorCode()).isEqualTo("SUBJECT_WITHDRAWN");
        assertThat(retried.getAttempts()).as("the real attempt, not the claim").isEqualTo(1);
        assertThat(retried.getLastAttemptAt()).isEqualTo(realAttempt);
    }

    /** Two sweeps, the second well past any lease or backoff: a skip the first one recorded is final. */
    private void sweepTwice(PatientNotificationRenderer renders) {
        for (int hours : new int[] {1, 6}) {
            new PatientNotificationDispatchService(repository, renders, smsService, emailService, properties,
                Clock.offset(clock, java.time.Duration.ofHours(hours).plusSeconds(1)), transactionManager)
                .dispatchPending();
        }
    }

    private PatientNotificationDelivery assertSkippedWithoutAnAttempt(UUID id, String code) {
        PatientNotificationDelivery reloaded = repository.findById(id).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(NotificationDeliveryStatus.SKIPPED);
        assertThat(reloaded.getErrorCode()).isEqualTo(code);
        assertThat(reloaded.getAttempts()).as("nothing was sent").isZero();
        assertThat(reloaded.getLastAttemptAt()).isNull();
        return reloaded;
    }

    private int skipIn(TransactionTemplate tx, UUID id, LocalDateTime claimedAt, String code,
                       LocalDateTime attemptBeforeClaim, UUID consentBy, LocalDateTime consentAt) {
        Integer updated = tx.execute(status -> repository.markSkipped(id, claimedAt,
            PatientNotificationDispatchService.OPEN, NotificationDeliveryStatus.SKIPPED, code, attemptBeforeClaim,
            consentBy, consentAt, claimedAt.plusSeconds(1)));
        return updated == null ? -1 : updated;
    }

    private PatientNotificationDelivery claimedRow(int attempts, LocalDateTime claimedAt) {
        PatientNotificationDelivery row = row(UUID.randomUUID(), hospital.getId());
        row.setStatus(NotificationDeliveryStatus.RETRYING);
        row.setAttempts(attempts);
        row.setLastAttemptAt(claimedAt);
        row.setNextAttemptAt(claimedAt.plusMinutes(5));
        return row;
    }

    private PatientNotificationDelivery rowOf(PatientNotificationEvent event, UUID subject) {
        return PatientNotificationDelivery.builder()
            .hospitalId(hospital.getId())
            .patientId(patient.getId())
            .eventType(event)
            .subjectId(subject)
            .channel(NotificationChannel.SMS)
            .idempotencyKey(PatientNotificationDelivery.keyOf(event, subject, NotificationChannel.SMS))
            .nextAttemptAt(dueAt)
            .build();
    }

    private void sweepAt(PatientNotificationRenderer renders, SmsService sms, int attempt) {
        new PatientNotificationDispatchService(repository, renders, sms, emailService, properties,
            Clock.offset(clock, java.time.Duration.ofHours(1 + 2L * attempt)), transactionManager)
            .dispatchPending();
    }

    private List<PatientNotificationDelivery> smsRowsFor(UUID subject) {
        return repository.findAll().stream()
            .filter(r -> subject.equals(r.getSubjectId()) && r.getChannel() == NotificationChannel.SMS)
            .toList();
    }

    private PatientNotificationDelivery row(UUID subject, UUID hospitalId) {
        return PatientNotificationDelivery.builder()
            .hospitalId(hospitalId)
            .patientId(patient.getId())
            .eventType(PatientNotificationEvent.LAB_RESULT_AVAILABLE)
            .subjectId(subject)
            .channel(NotificationChannel.SMS)
            .idempotencyKey(PatientNotificationDelivery.keyOf(PatientNotificationEvent.LAB_RESULT_AVAILABLE, subject,
                NotificationChannel.SMS))
            .nextAttemptAt(dueAt)
            .build();
    }
}
