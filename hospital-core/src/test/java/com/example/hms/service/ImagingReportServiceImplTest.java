package com.example.hms.service;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.enums.ImagingModality;
import com.example.hms.enums.ImagingOrderStatus;
import com.example.hms.enums.ImagingReportHistoryEvent;
import com.example.hms.enums.ImagingReportStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.ImagingReportMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.ImagingReport;
import com.example.hms.model.ImagingReportStatusHistory;
import com.example.hms.model.Organization;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.payload.dto.imaging.ImagingReportResponseDTO;
import com.example.hms.payload.dto.imaging.ImagingReportStatusDTO;
import com.example.hms.payload.dto.imaging.ImagingReportStatusUpdateRequestDTO;
import com.example.hms.payload.dto.imaging.ImagingReportUpsertRequestDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.ImagingOrderRepository;
import com.example.hms.repository.ImagingReportRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.impl.ImagingReportServiceImpl;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Contract for the radiology reading room (Tier 2 item 26).
 *
 * <p>The previous version of this file tested {@code createReport} and
 * {@code updateReport} — methods that at the time had no endpoint and could
 * never run in production — and asserted the very behaviours this PR removed:
 * that a caller could name the staff member on a status-history row, and that
 * a request body could set {@code latestVersion} and reach FINAL through the
 * status endpoint. The tests passed and the feature did not exist.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ImagingReportServiceImplTest {

    // QA D1232 (round 24): the refusals are message keys now; the assertions
    // read them in English through the real bundles (set up in setUp).
    @org.junit.jupiter.api.AfterEach
    void resetRefusalLocale() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        com.example.hms.utility.MessageUtil.setMessageSource(null);
        org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
    }

    @Mock
    private ImagingReportRepository imagingReportRepository;
    @Mock
    private ImagingOrderRepository imagingOrderRepository;
    @Mock
    private DepartmentRepository departmentRepository;
    @Mock
    private StaffRepository staffRepository;
    @Mock
    private RoleValidator roleValidator;
    /** Item 27's chain. Its own contract lives in ImagingCriticalNotificationServiceTest. */
    @Mock
    private ImagingCriticalNotificationService criticalNotificationService;
    @Spy
    private ImagingReportMapper imagingReportMapper = new ImagingReportMapper();

    @InjectMocks
    private ImagingReportServiceImpl imagingReportService;

    /**
     * The real subject guard. These tests set no authentication, so it waves
     * every read through, as it does for any caller that is not patient-only;
     * the patient cases are in PatientSubjectReadGuardTest and the
     * per-service ownership tests.
     */
    @Spy
    private PatientSubjectReadGuard subjectReadGuard =
        new PatientSubjectReadGuard(mock(ControllerAuthUtils.class), mock(PatientRepository.class));

    private UUID hospitalId;
    private UUID orderId;
    private UUID reportId;
    private UUID callerUserId;
    private Hospital hospital;
    private ImagingOrder imagingOrder;
    private Staff caller;

    @BeforeEach
    void setUp() {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
        hospitalId = UUID.randomUUID();
        orderId = UUID.randomUUID();
        reportId = UUID.randomUUID();
        callerUserId = UUID.randomUUID();

        Organization organization = new Organization();
        organization.setId(UUID.randomUUID());

        hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setOrganization(organization);

        imagingOrder = new ImagingOrder();
        imagingOrder.setId(orderId);
        imagingOrder.setHospital(hospital);
        imagingOrder.setStatus(ImagingOrderStatus.COMPLETED);

        User user = new User();
        user.setFirstName("Dr.");
        user.setLastName("Radiologist");
        caller = new Staff();
        caller.setId(UUID.randomUUID());
        caller.setHospital(hospital);
        caller.setUser(user);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(callerUserId);
        com.example.hms.testsupport.ImagingRolesHeld.whereverTheTokenNamesThem(roleValidator);
        when(staffRepository.findByUserIdAndHospitalId(callerUserId, hospitalId)).thenReturn(Optional.of(caller));
        when(imagingOrderRepository.findById(orderId)).thenReturn(Optional.of(imagingOrder));
        when(imagingReportRepository.save(any(ImagingReport.class))).thenAnswer(i -> i.getArgument(0));
        doReturn(ImagingReportResponseDTO.builder().build())
            .when(imagingReportMapper).toResponseDTO(any(ImagingReport.class));
    }

    private ImagingReport persistedReport() {
        ImagingReport report = new ImagingReport();
        report.setId(reportId);
        report.setImagingOrder(imagingOrder);
        report.setHospital(hospital);
        report.setReportStatus(ImagingReportStatus.PRELIMINARY);
        report.setStatusHistory(new ArrayList<>());
        when(imagingReportRepository.findById(reportId)).thenReturn(Optional.of(report));
        return report;
    }

    private ImagingReport capturedNewReport(ImagingReport... excluding) {
        ArgumentCaptor<ImagingReport> captor = ArgumentCaptor.forClass(ImagingReport.class);
        verify(imagingReportRepository, atLeastOnce()).save(captor.capture());
        List<ImagingReport> excluded = List.of(excluding);
        return captor.getAllValues().stream()
            .filter(report -> excluded.stream().noneMatch(e -> e == report))
            .reduce((first, second) -> second)
            .orElseThrow();
    }

    // ── Authoring ────────────────────────────────────────────────────────

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = ImagingReportStatus.class,
        names = {"ADDENDUM", "CORRECTED", "AMENDED"})
    void createReportDerivesVersionAndDemotesExistingLatest(ImagingReportStatus revisionKind) {
        ImagingReport existingLatest = new ImagingReport();
        existingLatest.setId(UUID.randomUUID());
        existingLatest.setImagingOrder(imagingOrder);
        existingLatest.setHospital(hospital);
        existingLatest.setReportVersion(1);
        existingLatest.setLatestVersion(true);
        existingLatest.setSignedAt(LocalDateTime.now());
        existingLatest.setFindings("Original signed findings");
        LocalDateTime originalSignature = existingLatest.getSignedAt();

        when(imagingReportRepository.findByReportNumberAndHospital_Id("IR-100", hospitalId)).thenReturn(Optional.empty());
        when(imagingReportRepository.findTopByImagingOrder_IdOrderByReportVersionDesc(orderId))
            .thenReturn(Optional.of(existingLatest));
        when(imagingReportRepository.findFirstByImagingOrder_IdAndLatestVersionIsTrue(orderId))
            .thenReturn(Optional.of(existingLatest));
        when(imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(orderId))
            .thenReturn(List.of(existingLatest));

        imagingReportService.createReport(ImagingReportUpsertRequestDTO.builder()
            .imagingOrderId(orderId)
            .reportNumber("IR-100")
            .findings("Pas de lésion") // QA D1150: a report says what the study showed
            .modality(ImagingModality.MRI)
            .reportStatus(revisionKind)
            .build());

        assertThat(existingLatest.getLatestVersion()).isFalse();
        ImagingReport created = capturedNewReport(existingLatest);
        assertThat(created.getReportVersion()).isEqualTo(2);
        assertThat(created.getReportStatus()).isEqualTo(revisionKind);
        assertThat(created.getSignedAt()).isNull();
        assertThat(existingLatest.getFindings()).isEqualTo("Original signed findings");
        assertThat(existingLatest.getSignedAt()).isEqualTo(originalSignature);
        assertThat(created.getImagingOrder()).isSameAs(imagingOrder);
        assertThat(created.getLatestVersion()).isTrue();
        // Hospital comes from the ORDER; the request can no longer name one.
        assertThat(created.getHospital()).isSameAs(hospital);
        assertThat(created.getCreatedBy()).isEqualTo(callerUserId);
    }

    @Test
    void createReportDefaultsToPreliminaryAndAttributesTheAuthor() {
        when(imagingReportRepository.findTopByImagingOrder_IdOrderByReportVersionDesc(orderId)).thenReturn(Optional.empty());
        when(imagingReportRepository.findFirstByImagingOrder_IdAndLatestVersionIsTrue(orderId)).thenReturn(Optional.empty());

        imagingReportService.createReport(ImagingReportUpsertRequestDTO.builder()
            .imagingOrderId(orderId)
            .findings("No acute intracranial abnormality.")
            .build());

        ImagingReport created = capturedNewReport();
        assertThat(created.getReportStatus()).isEqualTo(ImagingReportStatus.PRELIMINARY);
        assertThat(created.getReportVersion()).isEqualTo(1);
        // Interpreting provider defaults to the authenticated author.
        assertThat(created.getInterpretingProvider()).isSameAs(caller);
    }

    /** R116 RT2-L5 class: a study is not performed before it was ordered; on create and on revision. */
    @Test
    void r116_aPerformedTimeBeforeTheOrderIsRefused() {
        java.time.LocalDateTime orderedAt = java.time.LocalDateTime.now().withSecond(0).withNano(0).minusHours(1);
        imagingOrder.setOrderedAt(orderedAt);
        when(imagingReportRepository.findTopByImagingOrder_IdOrderByReportVersionDesc(orderId)).thenReturn(Optional.empty());
        when(imagingReportRepository.findFirstByImagingOrder_IdAndLatestVersionIsTrue(orderId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> imagingReportService.createReport(ImagingReportUpsertRequestDTO.builder()
            .imagingOrderId(orderId)
            .findings("No acute intracranial abnormality.")
            .performedAt(orderedAt.minusMinutes(1))
            .build()))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getField()).isEqualTo("performedAt"));

        persistedReport();
        assertThatThrownBy(() -> imagingReportService.updateReport(reportId, ImagingReportUpsertRequestDTO.builder()
            .findings("No acute intracranial abnormality.")
            .performedAt(orderedAt.minusDays(1))
            .build()))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getField()).isEqualTo("performedAt"));
        verify(imagingReportRepository, never()).save(any(ImagingReport.class));
    }

    @Test
    void qaD6104_aReportWrittenWithoutANumberIsNumberedAndAGivenNumberIsKept() {
        when(imagingReportRepository.findTopByImagingOrder_IdOrderByReportVersionDesc(orderId)).thenReturn(Optional.empty());
        when(imagingReportRepository.findFirstByImagingOrder_IdAndLatestVersionIsTrue(orderId)).thenReturn(Optional.empty());

        imagingReportService.createReport(ImagingReportUpsertRequestDTO.builder()
            .imagingOrderId(orderId)
            .findings("No acute intracranial abnormality.")
            .build());

        assertThat(capturedNewReport().getReportNumber()).matches("CR-[0-9]{8}-[2-9A-HJ-NP-Z]{5}");
    }

    @Test
    void qaD6104_aNumberTakenInTheHospitalIsNotAssignedTwice() {
        when(imagingReportRepository.findTopByImagingOrder_IdOrderByReportVersionDesc(orderId)).thenReturn(Optional.empty());
        when(imagingReportRepository.findFirstByImagingOrder_IdAndLatestVersionIsTrue(orderId)).thenReturn(Optional.empty());
        when(imagingReportRepository.findByReportNumberAndHospital_Id(org.mockito.ArgumentMatchers.startsWith("CR-"),
            org.mockito.ArgumentMatchers.eq(hospitalId))).thenReturn(Optional.of(new ImagingReport()));

        assertThatThrownBy(() -> imagingReportService.createReport(ImagingReportUpsertRequestDTO.builder()
            .imagingOrderId(orderId)
            .findings("No acute intracranial abnormality.")
            .build()))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "imaging.report.numberRetry");
    }

    @Test
    void createReportRefusesFinalBecauseSigningIsTheOnlyPathToIt() {
        assertThatThrownBy(() -> imagingReportService.createReport(ImagingReportUpsertRequestDTO.builder()
            .imagingOrderId(orderId)
            .reportStatus(ImagingReportStatus.FINAL)
            .build()))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("A final report requires signing");
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> forbiddenAuthoringStatuses() {
        return java.util.stream.Stream.of("en", "fr", "es").flatMap(language ->
            java.util.stream.Stream.of(false, true).flatMap(update ->
                java.util.stream.Stream.of(ImagingReportStatus.FINAL, ImagingReportStatus.CANCELLED, ImagingReportStatus.ERROR)
                    .map(status -> org.junit.jupiter.params.provider.Arguments.of(language, update, status))));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("forbiddenAuthoringStatuses")
    void authoringRefusalsAreLocalizedWithoutChangingTheStatus(String language, boolean update, ImagingReportStatus status) {
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.forLanguageTag(language));
        ImagingReport existing = persistedReport();
        var request = ImagingReportUpsertRequestDTO.builder().imagingOrderId(orderId)
            .findings("User-authored text").reportStatus(status).build();
        String expected = switch (language) {
            case "fr" -> "Ce statut ne peut pas être défini pendant la rédaction";
            case "es" -> "Este estado no se puede establecer al redactar";
            default -> "This status cannot be set while authoring a report";
        };
        assertThatThrownBy(() -> {
            if (update) imagingReportService.updateReport(reportId, request);
            else imagingReportService.createReport(request);
        }).isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, ex -> {
            assertThat(ex.getMessage()).startsWith(expected);
            assertThat(ex.getFieldErrors()).containsEntry("reportStatus", ex.getMessage());
        });
        verify(imagingReportRepository, never()).save(any());
        assertThat(existing.getReportStatus()).isEqualTo(ImagingReportStatus.PRELIMINARY);
    }

    @Test
    void createReportRefusesAFreshPreliminaryOverAnAlreadySignedRead() {
        ImagingReport signed = new ImagingReport();
        signed.setId(UUID.randomUUID());
        signed.setSignedAt(LocalDateTime.now());
        when(imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(orderId)).thenReturn(List.of(signed));

        assertThatThrownBy(() -> imagingReportService.createReport(ImagingReportUpsertRequestDTO.builder()
            .imagingOrderId(orderId)
            .reportStatus(ImagingReportStatus.PRELIMINARY)
            .build()))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("an addendum, a corrected or an amended version");
    }

    @Test
    void updateReportRefusesOnceSigned() {
        ImagingReport report = persistedReport();
        report.setSignedAt(LocalDateTime.now());

        assertThatThrownBy(() -> imagingReportService.updateReport(reportId,
            ImagingReportUpsertRequestDTO.builder().findings("revised").build()))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("can no longer be edited");
    }

    @Test
    void updateReportRefusesToMoveAReportToAnotherOrder() {
        persistedReport();

        assertThatThrownBy(() -> imagingReportService.updateReport(reportId,
            ImagingReportUpsertRequestDTO.builder().imagingOrderId(UUID.randomUUID()).build()))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("cannot be moved to a different imaging order");
    }

    @Test
    void criticalFlagIsSetOnlyAndCannotBeWithdrawn() {
        ImagingReport report = persistedReport();
        LocalDateTime flaggedAt = LocalDateTime.now().minusHours(2);
        report.setCriticalResultFlaggedAt(flaggedAt);

        // QA D1182 (round 22, changed request): an edit carries the read; the
        // flag alone would blank every finding and is now refused.
        imagingReportService.updateReport(reportId,
            ImagingReportUpsertRequestDTO.builder().impression("Normal study.").criticalFinding(Boolean.FALSE).build());

        assertThat(report.getCriticalResultFlaggedAt()).isEqualTo(flaggedAt);
    }

    /** QA D1182 class (round 22): the edit of a read is held to the same findings rule as its create. */
    @Test
    void anEditThatBlanksTheReadIsRefusedAndNothingIsSaved_D1182() {
        ImagingReport report = persistedReport();
        report.setImpression("Normal study.");

        assertThatThrownBy(() -> imagingReportService.updateReport(reportId,
            ImagingReportUpsertRequestDTO.builder().contrastAdministered(Boolean.TRUE).build()))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey()).isEqualTo("imaging.report.findingsRequired");
        verify(imagingReportRepository, never()).save(any(ImagingReport.class));

        imagingReportService.updateReport(reportId, ImagingReportUpsertRequestDTO.builder().findings("Small effusion").build());
        verify(imagingReportRepository).save(report);
    }

    /** QA D1098 (round 19): reports were written and signed FINAL on cancelled orders. */
    @Test
    void noReportIsWrittenRevisedOrSignedOnACancelledOrder_D1098() {
        imagingOrder.setStatus(ImagingOrderStatus.CANCELLED);
        ImagingReport report = persistedReport();
        report.setImpression("Normal study.");

        ImagingReportUpsertRequestDTO create = ImagingReportUpsertRequestDTO.builder()
            .imagingOrderId(orderId).findings("x").build();
        ImagingReportUpsertRequestDTO revise = ImagingReportUpsertRequestDTO.builder().findings("revised").build();
        assertThatThrownBy(() -> imagingReportService.createReport(create))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey()).isEqualTo("imaging.order.cancelled.locked");
        assertThatThrownBy(() -> imagingReportService.updateReport(reportId, revise))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey()).isEqualTo("imaging.order.cancelled.locked");
        assertThatThrownBy(() -> imagingReportService.signReport(reportId))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey()).isEqualTo("imaging.order.cancelled.locked");
        assertThat(report.getSignedAt()).isNull();
        assertThat(imagingOrder.getStatus()).isEqualTo(ImagingOrderStatus.CANCELLED);
    }

    /**
     * QA D4142 (r81): a report was written and signed on an order nobody had checked in or started, which
     * jumped from placed to resulted and skipped the pre-authorisation a routine study needs before it starts.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = ImagingOrderStatus.class,
        names = {"IN_PROGRESS", "COMPLETED", "RESULTS_AVAILABLE", "CANCELLED"},
        mode = org.junit.jupiter.params.provider.EnumSource.Mode.EXCLUDE)
    void d4142_noReportIsWrittenRevisedOrSignedBeforeTheExamStarts(ImagingOrderStatus notStarted) {
        imagingOrder.setStatus(notStarted);
        ImagingReport report = persistedReport();
        report.setImpression("Normal study.");

        ImagingReportUpsertRequestDTO create = ImagingReportUpsertRequestDTO.builder()
            .imagingOrderId(orderId).findings("x").build();
        ImagingReportUpsertRequestDTO revise = ImagingReportUpsertRequestDTO.builder().findings("revised").build();
        assertThatThrownBy(() -> imagingReportService.createReport(create))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey()).isEqualTo("imaging.report.examNotStarted");
        assertThatThrownBy(() -> imagingReportService.updateReport(reportId, revise))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey()).isEqualTo("imaging.report.examNotStarted");
        assertThatThrownBy(() -> imagingReportService.signReport(reportId))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey()).isEqualTo("imaging.report.examNotStarted");
        assertThat(report.getSignedAt()).isNull();
        assertThat(imagingOrder.getStatus()).as("the order does not jump to resulted").isEqualTo(notStarted);
    }

    /**
     * Review round 2 of QA D4140: an order a nurse placed before V465, done before anybody signed it, is reported
     * once a physician of the hospital authorises it, and not before.
     */
    @Test
    void d4140_anOlderNursesCompletedOrderIsReportedOnceAPhysicianAuthorisesIt() {
        UUID nurse = UUID.randomUUID();
        imagingOrder.setStatus(ImagingOrderStatus.COMPLETED);
        imagingOrder.setOrderingProviderUserId(nurse);
        when(roleValidator.draftsForPhysicianSignature(nurse, hospitalId)).thenReturn(true);
        when(imagingReportRepository.findTopByImagingOrder_IdOrderByReportVersionDesc(orderId)).thenReturn(Optional.empty());
        when(imagingReportRepository.findFirstByImagingOrder_IdAndLatestVersionIsTrue(orderId)).thenReturn(Optional.empty());
        ImagingReportUpsertRequestDTO create = ImagingReportUpsertRequestDTO.builder()
            .imagingOrderId(orderId).findings("Pas de lésion").build();

        assertThatThrownBy(() -> imagingReportService.createReport(create))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey()).isEqualTo("imaging.order.awaitingPhysician");

        // A physician of the hospital authorises it (the signature makes them its prescriber).
        imagingOrder.setOrderingProviderUserId(UUID.randomUUID());
        imagingOrder.setProviderSignedAt(java.time.LocalDateTime.now());

        imagingReportService.createReport(create);

        assertThat(capturedNewReport().getFindings()).isEqualTo("Pas de lésion");
    }

    // ── Signing ──────────────────────────────────────────────────────────

    /** QA D1930 (r54): signing a revision keeps its kind; only an original read becomes FINAL. */
    @Test
    void signingKeepsTheReportKind_D1930() {
        for (ImagingReportStatus kind : List.of(ImagingReportStatus.ADDENDUM, ImagingReportStatus.CORRECTED,
                ImagingReportStatus.AMENDED, ImagingReportStatus.PRELIMINARY, ImagingReportStatus.DRAFT)) {
            ImagingReport report = persistedReport();
            report.setReportStatus(kind);
            report.setImpression("Inchangé.");

            imagingReportService.signReport(reportId);

            ImagingReportStatus expected = kind == ImagingReportStatus.PRELIMINARY || kind == ImagingReportStatus.DRAFT
                ? ImagingReportStatus.FINAL : kind;
            assertThat(report.getReportStatus()).as("signed " + kind).isEqualTo(expected);
            assertThat(report.getStatusHistory()).as("history of " + kind)
                .anyMatch(h -> h.getStatus() == expected);
        }
    }

    /** QA D1930 class: an edit cannot turn an addendum into an original read (it would sign FINAL), nor back. */
    @Test
    void anEditKeepsTheReportKind_D1930() {
        ImagingReport report = persistedReport();
        report.setReportStatus(ImagingReportStatus.ADDENDUM);
        report.setFindings("f");
        report.setImpression("i");
        assertThatThrownBy(() -> imagingReportService.updateReport(reportId, ImagingReportUpsertRequestDTO.builder()
                .imagingOrderId(orderId).findings("f").impression("i")
                .reportStatus(ImagingReportStatus.PRELIMINARY).build()))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                e -> assertThat(e.getMessageKey()).isEqualTo("imaging.report.kindFixed"));
        assertThat(report.getReportStatus()).isEqualTo(ImagingReportStatus.ADDENDUM);
    }

    /** QA D1930 class: a read written on a signed study with no status named is not a second original. */
    @Test
    void aReadWithNoStatusOnASignedStudyIsRefused_D1930() {
        ImagingReport signed = new ImagingReport();
        signed.setId(UUID.randomUUID());
        signed.setSignedAt(java.time.LocalDateTime.now());
        signed.setReportStatus(ImagingReportStatus.FINAL);
        when(imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(orderId)).thenReturn(List.of(signed));
        assertThatThrownBy(() -> imagingReportService.createReport(ImagingReportUpsertRequestDTO.builder()
                .imagingOrderId(orderId).findings("f").impression("i").build()))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                e -> assertThat(e.getMessageKey()).isEqualTo("imaging.report.studyAlreadySigned"));
    }

    @Test
    void signStampsServerIdentityDigestAndFinalStatus() {
        ImagingReport report = persistedReport();
        report.setImpression("Acute appendicitis.");

        imagingReportService.signReport(reportId);

        assertThat(report.getReportStatus()).isEqualTo(ImagingReportStatus.FINAL);
        assertThat(report.getSignedBy()).isSameAs(caller);
        assertThat(report.getSignedAt()).isNotNull();
        assertThat(report.getLockedForEditing()).isTrue();
        assertThat(report.getSignatureAlgorithm()).isEqualTo("SHA-256");
        // 64 hex characters — a real SHA-256, not a placeholder.
        assertThat(report.getSignatureValue()).hasSize(64).matches("[0-9a-f]+");
        // The ordering clinician's signal that the read landed.
        assertThat(imagingOrder.getStatus()).isEqualTo(ImagingOrderStatus.RESULTS_AVAILABLE);
    }

    /**
     * r44: the order drawer read "Terminée le —" on a RESULTS_AVAILABLE order
     * whose report was signed at 08:07. Signing fills the order's completion
     * time: the study's own when the report records it, else the signature.
     */
    @Test
    void signFillsTheOrdersCompletionTime_r44() {
        ImagingReport report = persistedReport();
        report.setImpression("Normal chest.");
        imagingOrder.setStatus(ImagingOrderStatus.IN_PROGRESS);

        imagingReportService.signReport(reportId);

        assertThat(imagingOrder.getStatus()).isEqualTo(ImagingOrderStatus.RESULTS_AVAILABLE);
        assertThat(imagingOrder.getCompletedAt()).isNotNull().isEqualTo(report.getSignedAt());
    }

    @Test
    void signUsesTheStudysRecordedCompletionAndKeepsOneAlreadyRecorded_r44() {
        ImagingReport report = persistedReport();
        report.setImpression("Normal chest.");
        LocalDateTime performed = LocalDateTime.of(2026, 11, 13, 7, 40);
        report.setPerformedAt(performed);

        imagingReportService.signReport(reportId);
        assertThat(imagingOrder.getCompletedAt()).isEqualTo(performed);

        // An addendum signed later on the resulted order moves nothing.
        ImagingReport addendum = persistedReport();
        addendum.setImpression("Addendum.");
        imagingReportService.signReport(reportId);
        assertThat(imagingOrder.getCompletedAt()).isEqualTo(performed);
    }

    @Test
    void signRecordsAMissingCompletionOnAnAlreadyResultedOrder_r44() {
        ImagingReport report = persistedReport();
        report.setImpression("Normal chest.");
        imagingOrder.setStatus(ImagingOrderStatus.RESULTS_AVAILABLE);

        imagingReportService.signReport(reportId);

        assertThat(imagingOrder.getCompletedAt()).isEqualTo(report.getSignedAt());
        verify(imagingOrderRepository).save(imagingOrder);
    }

    /** r44 (D1574 class): the history carries a code the portal translates, not English. */
    @Test
    void historyRowsTheServerWritesCarryAnEventCode_r44() {
        ImagingReport report = persistedReport();
        report.setImpression("Normal chest.");

        imagingReportService.signReport(reportId);
        ImagingReportResponseDTO signed = new ImagingReportMapper().toResponseDTO(report);

        assertThat(signed.getStatusHistory())
            .extracting(ImagingReportStatusDTO::getEventCode)
            .contains(ImagingReportHistoryEvent.SIGNED);
        assertThat(ImagingReportHistoryEvent.fromStoredText("Report authored"))
            .isEqualTo(ImagingReportHistoryEvent.AUTHORED);
        assertThat(ImagingReportHistoryEvent.fromStoredText("Duplicate study")).isNull();
    }

    @Test
    void signRefusesWithoutAnImpression() {
        ImagingReport report = persistedReport();
        report.setFindings("Some findings but no conclusion.");

        assertThatThrownBy(() -> imagingReportService.signReport(reportId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("without an impression");
    }

    @Test
    void signRefusesToReissueASignature() {
        ImagingReport report = persistedReport();
        report.setImpression("Acute appendicitis.");
        report.setSignedAt(LocalDateTime.now());

        assertThatThrownBy(() -> imagingReportService.signReport(reportId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("already been signed");
    }

    @Test
    void signRefusesWhenTheCallerHasNoStaffProfileAtThisHospital() {
        ImagingReport report = persistedReport();
        report.setImpression("Acute appendicitis.");
        when(staffRepository.findByUserIdAndHospitalId(callerUserId, hospitalId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> imagingReportService.signReport(reportId))
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void signDoesNotWalkACancelledOrderBackIntoAnActiveState() {
        ImagingReport report = persistedReport();
        report.setImpression("Study aborted, patient could not tolerate.");
        imagingOrder.setStatus(ImagingOrderStatus.CANCELLED);

        // QA D1098 (round 19): the signature itself is now refused on a cancelled
        // order (it used to be accepted, the order merely staying cancelled).
        assertThatThrownBy(() -> imagingReportService.signReport(reportId))
            .isInstanceOf(BusinessException.class);

        assertThat(report.getSignedAt()).isNull();
        assertThat(imagingOrder.getStatus()).isEqualTo(ImagingOrderStatus.CANCELLED);
        verify(imagingOrderRepository, never()).save(any(ImagingOrder.class));
    }

    // ── Critical findings ────────────────────────────────────────────────

    @Test
    void acknowledgeStampsTheAuthenticatedCallerNotARequestParameter() {
        ImagingReport report = persistedReport();
        report.setCriticalResultFlaggedAt(LocalDateTime.now().minusMinutes(5));

        imagingReportService.acknowledgeCriticalResult(reportId);

        assertThat(report.getCriticalResultAcknowledgedBy()).isSameAs(caller);
        assertThat(report.getCriticalResultAcknowledgedAt()).isNotNull();
        ImagingReportStatusHistory history = report.getStatusHistory().get(0);
        assertThat(history.getChangedBy()).isSameAs(caller);
        assertThat(history.getChangedByName()).isEqualTo("Dr. Radiologist");
    }

    @Test
    void r117_acknowledgingTheFindingClosesItsIncidentAtOnce() {
        ImagingReport report = persistedReport();
        report.setCriticalResultFlaggedAt(LocalDateTime.now().minusMinutes(5));

        imagingReportService.acknowledgeCriticalResult(reportId);

        verify(criticalNotificationService).closeAcknowledgedIncident(report);
    }

    @Test
    void r117_acknowledgingTheFindingClosesEveryInBasketCopy() {
        com.example.hms.repository.InBasketItemRepository items =
            org.mockito.Mockito.mock(com.example.hms.repository.InBasketItemRepository.class);
        imagingReportService.setInBasketItems(items);
        ImagingReport report = persistedReport();
        report.setCriticalResultFlaggedAt(LocalDateTime.now().minusMinutes(5));

        imagingReportService.acknowledgeCriticalResult(reportId);

        verify(items).acknowledgeOpenByReference(reportId, "IMAGING_CRITICAL_RESULT", callerUserId,
            report.getCriticalResultAcknowledgedAt());
    }

    @Test
    void acknowledgeRefusesWhenNoCriticalFindingWasEverRaised() {
        persistedReport();

        assertThatThrownBy(() -> imagingReportService.acknowledgeCriticalResult(reportId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("no critical finding to acknowledge");
    }

    @Test
    void acknowledgeRefusesASecondReceipt() {
        ImagingReport report = persistedReport();
        report.setCriticalResultFlaggedAt(LocalDateTime.now().minusMinutes(10));
        report.setCriticalResultAcknowledgedAt(LocalDateTime.now().minusMinutes(1));
        report.setCriticalResultAcknowledgedBy(caller);

        assertThatThrownBy(() -> imagingReportService.acknowledgeCriticalResult(reportId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("already been acknowledged");
    }

    /** QA D4951 (r82): the radiologist who signed a critical finding acknowledged it himself and ended the ladder. */
    @Test
    void d4951_theSignerOfACriticalFindingCannotAcknowledgeIt() {
        ImagingReport report = reportReadBy(UUID.randomUUID(), null);
        report.setCriticalResultFlaggedAt(LocalDateTime.now().minusMinutes(40));
        User signerUser = new User();
        signerUser.setId(callerUserId);
        Staff signer = new Staff();
        signer.setId(UUID.randomUUID());
        signer.setHospital(hospital);
        signer.setUser(signerUser);
        report.setSignedBy(signer);

        assertThatThrownBy(() -> imagingReportService.acknowledgeCriticalResult(reportId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("not by its author");
        assertThat(report.getCriticalResultAcknowledgedAt()).isNull();
        assertThat(report.getCriticalResultAcknowledgedBy()).isNull();
        verify(imagingReportRepository, never()).save(any(ImagingReport.class));
    }

    @Test
    void d4951_theInterpreterOfACriticalFindingCannotAcknowledgeIt() {
        ImagingReport report = reportReadBy(callerUserId, callerUserId);
        report.setCriticalResultFlaggedAt(LocalDateTime.now().minusMinutes(40));

        assertThatThrownBy(() -> imagingReportService.acknowledgeCriticalResult(reportId))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("not by its author");
        assertThat(report.getCriticalResultAcknowledgedAt()).isNull();
    }

    /** Owner decision (review of #1411): in a one-doctor clinic the author who ordered the study acknowledges it. */
    @Test
    void d4951_theAuthorWhoOrderedTheStudyAcknowledgesIt_andItIsRecordedAsHisOwn() {
        ImagingReport report = reportReadBy(callerUserId, callerUserId);
        report.setCriticalResultFlaggedAt(LocalDateTime.now().minusMinutes(40));
        imagingOrder.setOrderingProviderUserId(callerUserId);

        imagingReportService.acknowledgeCriticalResult(reportId);

        assertThat(report.getCriticalResultAcknowledgedBy()).isSameAs(caller);
        assertThat(report.getStatusHistory()).last()
            .satisfies(h -> assertThat(h.getNotes()).startsWith("SELF_ACKNOWLEDGED"));
    }

    @Test
    void d4951_aClinicianWhoDidNotReadTheReportAcknowledgesIt() {
        ImagingReport report = reportReadBy(UUID.randomUUID(), UUID.randomUUID());
        report.setCriticalResultFlaggedAt(LocalDateTime.now().minusMinutes(40));

        imagingReportService.acknowledgeCriticalResult(reportId);

        assertThat(report.getCriticalResultAcknowledgedBy()).isSameAs(caller);
    }

    // ── Administrative status ────────────────────────────────────────────

    @Test
    void updateReportStatusRefusesContentStatesAndFinal() {
        ImagingReportStatusUpdateRequestDTO request = ImagingReportStatusUpdateRequestDTO.builder()
            .status(ImagingReportStatus.FINAL)
            .statusReason("Reviewed and signed")
            .build();

        assertThatThrownBy(() -> imagingReportService.updateReportStatus(reportId, request))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("not an administrative outcome");
    }

    @Test
    void updateReportStatusRequiresAReason() {
        ImagingReportStatusUpdateRequestDTO request = ImagingReportStatusUpdateRequestDTO.builder()
            .status(ImagingReportStatus.CANCELLED)
            .build();

        assertThatThrownBy(() -> imagingReportService.updateReportStatus(reportId, request))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("reason is required");
    }

    @Test
    void updateReportStatusVoidsAnUnsignedReportAndRecordsWho() {
        ImagingReport report = persistedReport();

        imagingReportService.updateReportStatus(reportId, ImagingReportStatusUpdateRequestDTO.builder()
            .status(ImagingReportStatus.CANCELLED)
            .statusReason("Study repeated, this acquisition is unusable")
            .notes("Motion artefact throughout")
            .build());

        assertThat(report.getReportStatus()).isEqualTo(ImagingReportStatus.CANCELLED);
        ImagingReportStatusHistory history = report.getStatusHistory().get(0);
        assertThat(history.getChangedBy()).isSameAs(caller);
        assertThat(history.getStatusReason()).isEqualTo("Study repeated, this acquisition is unusable");
    }

    @Test
    void updateReportStatusRefusesToVoidASignedReport() {
        ImagingReport report = persistedReport();
        report.setSignedAt(LocalDateTime.now());

        assertThatThrownBy(() -> imagingReportService.updateReportStatus(reportId,
            ImagingReportStatusUpdateRequestDTO.builder()
                .status(ImagingReportStatus.CANCELLED)
                .statusReason("Wrong patient")
                .build()))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Supersede it with a corrected report");
    }

    // ── Tenancy ──────────────────────────────────────────────────────────

    @Test
    void aReportAtAnotherHospitalIsNotFoundRatherThanForbidden() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        ImagingReport foreign = new ImagingReport();
        foreign.setId(reportId);
        foreign.setHospital(other);
        when(imagingReportRepository.findById(reportId)).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> imagingReportService.getReport(reportId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void listingRefusesAHospitalIdThatIsNotTheCallersActiveHospital() {
        UUID foreignHospitalId = UUID.randomUUID();

        assertThatThrownBy(() ->
            imagingReportService.getReportsByHospitalAndStatus(foreignHospitalId, ImagingReportStatus.FINAL))
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void superAdminWithNoActiveHospitalMayNameOne() {
        UUID anyHospitalId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(imagingReportRepository.findByHospital_IdAndReportStatusOrderByPerformedAtDesc(
            anyHospitalId, ImagingReportStatus.FINAL)).thenReturn(List.of());

        assertThat(imagingReportService.getReportsByHospitalAndStatus(anyHospitalId, ImagingReportStatus.FINAL))
            .isEmpty();
    }

    // ═══════════════ QA D930 class (round 16 siblings): the report's author ═══════════════

    private ImagingReport reportReadBy(UUID interpreterUserId, UUID filedBy) {
        ImagingReport report = persistedReport();
        report.setImpression("No acute finding");
        if (interpreterUserId != null) {
            User user = new User();
            user.setId(interpreterUserId);
            Staff interpreter = new Staff();
            interpreter.setId(UUID.randomUUID());
            interpreter.setHospital(hospital);
            interpreter.setUser(user);
            report.setInterpretingProvider(interpreter);
        }
        report.setCreatedBy(filedBy);
        return report;
    }

    @Test
    void d930_aColleagueCannotReviseSignOrVoidAnotherCliniciansDraftRead() {
        ImagingReport report = reportReadBy(UUID.randomUUID(), UUID.randomUUID());
        ImagingReportStatusUpdateRequestDTO voidIt = new ImagingReportStatusUpdateRequestDTO();
        voidIt.setStatus(ImagingReportStatus.CANCELLED);
        voidIt.setStatusReason("Wrong patient");

        assertThatThrownBy(() -> imagingReportService.updateReport(reportId, new ImagingReportUpsertRequestDTO()))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThatThrownBy(() -> imagingReportService.signReport(reportId))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThatThrownBy(() -> imagingReportService.updateReportStatus(reportId, voidIt))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThat(report.getSignedBy()).isNull();
        assertThat(report.getReportStatus()).isEqualTo(ImagingReportStatus.PRELIMINARY);
        verify(imagingReportRepository, never()).save(any(ImagingReport.class));
    }

    @Test
    void d930_theInterpretingProviderSignsHerRead() {
        ImagingReport report = reportReadBy(callerUserId, UUID.randomUUID());

        imagingReportService.signReport(reportId);

        assertThat(report.getReportStatus()).isEqualTo(ImagingReportStatus.FINAL);
        assertThat(report.getSignedBy()).isSameAs(caller);
    }

    /** Declared supervision path: the clinician who filed the draft may still revise it after naming the reader. */
    @Test
    void d930_theClinicianWhoFiledTheDraftRevisesIt() {
        ImagingReport report = reportReadBy(UUID.randomUUID(), callerUserId);
        ImagingReportUpsertRequestDTO edit = new ImagingReportUpsertRequestDTO();
        edit.setImpression("Small effusion");

        imagingReportService.updateReport(reportId, edit);

        verify(imagingReportRepository).save(report);
    }

    /** QA D1428 class: a voided read stays voided: no revision, and no status moves it back. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = ImagingReportStatus.class, names = {"CANCELLED", "ERROR"})
    void qaD1428_aVoidedReportIsNotRevised(ImagingReportStatus voided) {
        ImagingReport report = persistedReport();
        report.setReportStatus(voided);
        ImagingReportUpsertRequestDTO revise = ImagingReportUpsertRequestDTO.builder().findings("revised").build();
        ImagingReportStatusUpdateRequestDTO again = ImagingReportStatusUpdateRequestDTO.builder()
            .status(ImagingReportStatus.ERROR).statusReason("again").build();

        assertThatThrownBy(() -> imagingReportService.updateReport(reportId, revise))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey()).isEqualTo("imaging.report.voided.locked");
        assertThatThrownBy(() -> imagingReportService.updateReportStatus(reportId, again))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey()).isEqualTo("imaging.report.voided.locked");
    }

    // ── User decision 2026-11-14: an administrator reads released reports only ──

    private static void signIn(String... authorities) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("u", "n/a",
                java.util.Arrays.stream(authorities)
                    .map(org.springframework.security.core.authority.SimpleGrantedAuthority::new).toList()));
    }

    private ImagingReport version(int number, ImagingReportStatus status, boolean signed) {
        ImagingReport report = new ImagingReport();
        report.setId(UUID.randomUUID());
        report.setImagingOrder(imagingOrder);
        report.setHospital(hospital);
        report.setReportVersion(number);
        report.setReportStatus(status);
        if (signed) {
            report.setSignedAt(LocalDateTime.now());
        }
        return report;
    }

    /** The super-admin as the token carries them: every inherited role, DOCTOR and NURSE among them. */
    private static final String[] SUPER_ADMIN = {"ROLE_SUPER_ADMIN", "ROLE_HOSPITAL_ADMIN", "ROLE_RECEPTIONIST",
        "ROLE_DOCTOR", "ROLE_NURSE", "ROLE_LAB_SCIENTIST", "ROLE_STAFF", "ROLE_PATIENT"};

    @Test
    void missingReportForAnOrderNamesTheStudyRatherThanAReportIdentifier() {
        signIn("ROLE_DOCTOR");
        assertThatThrownBy(() -> imagingReportService.getLatestReportForOrder(orderId))
            .isInstanceOf(ResourceNotFoundException.class)
            .satisfies(error -> {
                ResourceNotFoundException missing = (ResourceNotFoundException) error;
                assertThat(missing.getMessageKey()).isEqualTo("imaging.report.forOrder.notFound");
                assertThat(missing.getArgs()).containsExactly(orderId);
                assertThat(missing.getMessage()).contains("study", orderId.toString());
            });
    }

    @Test
    void adminDecision_everyAdminReadOfAnOrdersReportsLeavesOutWorkInProgress() {
        ImagingReport draft = version(4, ImagingReportStatus.DRAFT, false);
        ImagingReport addendum = version(3, ImagingReportStatus.ADDENDUM, true);
        ImagingReport preliminary = version(2, ImagingReportStatus.PRELIMINARY, false);
        ImagingReport finalRead = version(1, ImagingReportStatus.FINAL, true);
        when(imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(orderId))
            .thenReturn(List.of(draft, addendum, preliminary, finalRead));
        when(imagingReportRepository.findFirstByImagingOrder_IdAndLatestVersionIsTrue(orderId))
            .thenReturn(Optional.of(draft));
        when(imagingReportRepository.findByHospital_IdAndReportStatusOrderByPerformedAtDesc(hospitalId,
            ImagingReportStatus.PRELIMINARY)).thenReturn(List.of(preliminary));
        when(imagingReportRepository.findByHospital_IdAndModalityOrderByPerformedAtDesc(hospitalId,
            ImagingModality.CT)).thenReturn(List.of(draft, finalRead));
        when(imagingReportRepository.findById(draft.getId())).thenReturn(Optional.of(draft));
        when(imagingReportRepository.findById(finalRead.getId())).thenReturn(Optional.of(finalRead));
        doAnswer(inv -> ImagingReportResponseDTO.builder().id(((ImagingReport) inv.getArgument(0)).getId()).build())
            .when(imagingReportMapper).toResponseDTO(any(ImagingReport.class));

        for (String[] admin : List.of(SUPER_ADMIN, new String[] {"ROLE_HOSPITAL_ADMIN"}, new String[] {"ROLE_ADMIN"})) {
            signIn(admin);
            assertThat(imagingReportService.getReportsForOrder(orderId)).extracting(ImagingReportResponseDTO::getId)
                .containsExactly(addendum.getId(), finalRead.getId());
            assertThat(imagingReportService.getLatestReportForOrder(orderId).getId()).isEqualTo(addendum.getId());
            assertThat(imagingReportService.getReportsByHospitalAndStatus(hospitalId, ImagingReportStatus.PRELIMINARY))
                .isEmpty();
            assertThat(imagingReportService.getReportsByHospitalAndModality(hospitalId, ImagingModality.CT))
                .extracting(ImagingReportResponseDTO::getId).containsExactly(finalRead.getId());
            assertThatThrownBy(() -> imagingReportService.getReport(draft.getId()))
                .isInstanceOf(ResourceNotFoundException.class);
            assertThat(imagingReportService.getReport(finalRead.getId()).getId()).isEqualTo(finalRead.getId());
        }

        // The care team reads the work in progress.
        signIn("ROLE_RADIOLOGIST");
        assertThat(imagingReportService.getReportsForOrder(orderId)).hasSize(4);
        assertThat(imagingReportService.getLatestReportForOrder(orderId).getId()).isEqualTo(draft.getId());
        assertThat(imagingReportService.getReport(draft.getId()).getId()).isEqualTo(draft.getId());
    }

    @Test
    void adminDecision_aHospitalAdminOfANeverListsBsReports() {
        UUID hospitalB = UUID.randomUUID();
        signIn("ROLE_HOSPITAL_ADMIN");
        assertThatThrownBy(() -> imagingReportService.getReportsByHospitalAndStatus(hospitalB, ImagingReportStatus.FINAL))
            .isInstanceOf(AccessDeniedException.class);
        verify(imagingReportRepository, never()).findByHospital_IdAndReportStatusOrderByPerformedAtDesc(eq(hospitalB), any());
    }

    // ── QA D2306 (r63): the « À signer » list ──────────────────────────

    @Test
    void toSign_readsTheCallersUnsignedLiveReadsAtTheActiveHospitalOnly() {
        ImagingReport waiting = persistedReport();
        when(imagingReportRepository.findAwaitingSignatureBy(eq(hospitalId), eq(callerUserId), any()))
            .thenReturn(List.of(waiting));

        assertThat(imagingReportService.getReportsAwaitingMySignature()).hasSize(1);

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.Collection<ImagingReportStatus>> closed =
            org.mockito.ArgumentCaptor.forClass(java.util.Collection.class);
        verify(imagingReportRepository).findAwaitingSignatureBy(eq(hospitalId), eq(callerUserId), closed.capture());
        assertThat(closed.getValue()).containsExactlyInAnyOrder(ImagingReportStatus.CANCELLED, ImagingReportStatus.ERROR);
    }

    @Test
    void toSign_aGlobalViewWithNoHospitalHasNothingWaiting() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);

        assertThat(imagingReportService.getReportsAwaitingMySignature()).isEmpty();
        verify(imagingReportRepository, never()).findAwaitingSignatureBy(any(), any(), any());
    }

    // ── Policy rule 3 (2026-11-20, provisional): the imaging technician ──

    @Test
    void policyRule3_aTechnicianReadsOnlyTheReleasedReportsOfExamsTheyPerformed() {
        ImagingReport draft = version(2, ImagingReportStatus.DRAFT, false);
        ImagingReport finalRead = version(1, ImagingReportStatus.FINAL, true);
        when(imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(orderId))
            .thenReturn(List.of(draft, finalRead));
        when(imagingReportRepository.findFirstByImagingOrder_IdAndLatestVersionIsTrue(orderId))
            .thenReturn(Optional.of(draft));
        when(imagingReportRepository.findById(draft.getId())).thenReturn(Optional.of(draft));
        when(imagingReportRepository.findById(finalRead.getId())).thenReturn(Optional.of(finalRead));
        doAnswer(inv -> ImagingReportResponseDTO.builder().id(((ImagingReport) inv.getArgument(0)).getId()).build())
            .when(imagingReportMapper).toResponseDTO(any(ImagingReport.class));
        signIn("ROLE_IMAGING_TECHNICIAN");
        technicianHere();
        UUID finalId = finalRead.getId();
        UUID draftId = draft.getId();

        // An exam somebody else performed (or nobody is recorded for): no report at all.
        imagingOrder.setPerformedByUserId(UUID.randomUUID());
        assertThat(imagingReportService.getReportsForOrder(orderId)).isEmpty();
        assertThatThrownBy(() -> imagingReportService.getLatestReportForOrder(orderId))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> imagingReportService.getReport(finalId))
            .isInstanceOf(ResourceNotFoundException.class);
        imagingOrder.setPerformedByUserId(null);
        assertThatThrownBy(() -> imagingReportService.getReport(finalId))
            .isInstanceOf(ResourceNotFoundException.class);

        // Their own exam: the released reads, never the work in progress.
        imagingOrder.setPerformedByUserId(callerUserId);
        assertThat(imagingReportService.getReportsForOrder(orderId)).extracting(ImagingReportResponseDTO::getId)
            .containsExactly(finalRead.getId());
        assertThat(imagingReportService.getLatestReportForOrder(orderId).getId()).isEqualTo(finalRead.getId());
        assertThat(imagingReportService.getReport(finalRead.getId()).getId()).isEqualTo(finalRead.getId());
        assertThatThrownBy(() -> imagingReportService.getReport(draftId))
            .isInstanceOf(ResourceNotFoundException.class);

        // A technician who is also a nurse reads as the care team does: another performer's exam too,
        // and (QA R115) every report but the draft, which stays with who interprets here.
        signIn("ROLE_IMAGING_TECHNICIAN", "ROLE_NURSE");
        when(roleValidator.readsImagingClinically(callerUserId, hospitalId)).thenReturn(true);
        imagingOrder.setPerformedByUserId(UUID.randomUUID());
        assertThat(imagingReportService.getReportsForOrder(orderId)).extracting(ImagingReportResponseDTO::getId)
            .containsExactly(finalRead.getId());

        // Review of #1243: a nurse's role held at ANOTHER hospital lifts nothing here. A technician
        // here whose token also carries a radiologist's role from elsewhere is still narrowed here.
        when(roleValidator.readsImagingClinically(callerUserId, hospitalId)).thenReturn(false);
        when(roleValidator.interpretsImaging(callerUserId, hospitalId)).thenReturn(false);
        signIn("ROLE_IMAGING_TECHNICIAN", "ROLE_RADIOLOGIST");
        assertThat(imagingReportService.getReportsForOrder(orderId)).isEmpty();
        assertThatThrownBy(() -> imagingReportService.getReport(finalId)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> imagingReportService.getReport(draftId)).isInstanceOf(ResourceNotFoundException.class);

        // One who is also an administrator reads as the administrator: any released report, on
        // every read alike, and still no work in progress.
        signIn("ROLE_IMAGING_TECHNICIAN", "ROLE_HOSPITAL_ADMIN");
        assertThat(imagingReportService.getReportsForOrder(orderId)).extracting(ImagingReportResponseDTO::getId)
            .containsExactly(finalRead.getId());
        assertThat(imagingReportService.getLatestReportForOrder(orderId).getId()).isEqualTo(finalRead.getId());
        assertThat(imagingReportService.getReport(finalRead.getId()).getId()).isEqualTo(finalRead.getId());
        assertThatThrownBy(() -> imagingReportService.getReport(draftId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void policyRule3_theHospitalListsGiveATechnicianNothingOfAnotherPerformer() {
        ImagingReport finalRead = version(1, ImagingReportStatus.FINAL, true);
        when(imagingReportRepository.findByHospital_IdAndReportStatusOrderByPerformedAtDesc(hospitalId,
            ImagingReportStatus.FINAL)).thenReturn(List.of(finalRead));
        imagingOrder.setPerformedByUserId(UUID.randomUUID());
        signIn("ROLE_IMAGING_TECHNICIAN");
        technicianHere();

        assertThat(imagingReportService.getReportsByHospitalAndStatus(hospitalId, ImagingReportStatus.FINAL)).isEmpty();
    }

    // ── QA D2915 (r66): the radiologist's role counts where it is held ──

    private static final Class<com.example.hms.exception.ClientSafeAccessDeniedException> REFUSED =
        com.example.hms.exception.ClientSafeAccessDeniedException.class;

    private void mapsReportsById() {
        doAnswer(inv -> ImagingReportResponseDTO.builder().id(((ImagingReport) inv.getArgument(0)).getId()).build())
            .when(imagingReportMapper).toResponseDTO(any(ImagingReport.class));
    }

    /** A technician at this test's hospital, a radiologist at another, the RADIOLOGIST role picked at login. */
    private void technicianHereRadiologistElsewhereUnderTheRadiologistRole() {
        signIn("ROLE_RADIOLOGIST");
        technicianHere();
        when(roleValidator.interpretsImaging(callerUserId, hospitalId)).thenReturn(false);
        when(roleValidator.readsImagingClinically(callerUserId, hospitalId)).thenReturn(false);
    }

    @Test
    void d2915_aTechnicianAtAWhoIsARadiologistAtB_actingAtAUnderTheRadiologistRole_writesNoReportThere() {
        ImagingReport draft = version(1, ImagingReportStatus.PRELIMINARY, false);
        draft.setCreatedBy(callerUserId);
        draft.setImpression("x");
        when(imagingReportRepository.findById(draft.getId())).thenReturn(Optional.of(draft));
        UUID draftId = draft.getId();
        technicianHereRadiologistElsewhereUnderTheRadiologistRole();
        ImagingReportUpsertRequestDTO write = new ImagingReportUpsertRequestDTO();
        write.setImagingOrderId(orderId);
        write.setFindings("f");
        ImagingReportStatusUpdateRequestDTO voided = new ImagingReportStatusUpdateRequestDTO();
        voided.setStatus(ImagingReportStatus.CANCELLED);
        voided.setStatusReason("x");
        draft.setCriticalResultFlaggedAt(LocalDateTime.now());

        // POST /imaging/results answered 201: a PRELIMINARY report by « radiologue B » on a study of A.
        assertThatThrownBy(() -> imagingReportService.createReport(write)).isInstanceOf(REFUSED);
        assertThatThrownBy(() -> imagingReportService.updateReport(draftId, write)).isInstanceOf(REFUSED);
        assertThatThrownBy(() -> imagingReportService.signReport(draftId)).isInstanceOf(REFUSED);
        assertThatThrownBy(() -> imagingReportService.updateReportStatus(draftId, voided)).isInstanceOf(REFUSED);
        assertThatThrownBy(() -> imagingReportService.acknowledgeCriticalResult(draftId)).isInstanceOf(REFUSED);
        verify(imagingReportRepository, never()).save(any());
        // Nothing waits for the signature of somebody who does not interpret here.
        assertThat(imagingReportService.getReportsAwaitingMySignature()).isEmpty();
        verify(imagingReportRepository, never()).findAwaitingSignatureBy(any(), any(), any());
    }

    @Test
    void d2915_theSameCallerAtA_readsReportsAsTheTechnicianTheyAreThere() {
        ImagingReport finalRead = version(2, ImagingReportStatus.FINAL, true);
        ImagingReport draft = version(1, ImagingReportStatus.PRELIMINARY, false);
        when(imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(orderId))
            .thenReturn(List.of(finalRead, draft));
        when(imagingReportRepository.findById(finalRead.getId())).thenReturn(Optional.of(finalRead));
        when(imagingReportRepository.findById(draft.getId())).thenReturn(Optional.of(draft));
        when(imagingReportRepository.findByHospital_IdAndReportStatusOrderByPerformedAtDesc(hospitalId,
            ImagingReportStatus.FINAL)).thenReturn(List.of(finalRead));
        UUID finalId = finalRead.getId();
        UUID draftId = draft.getId();
        mapsReportsById();
        technicianHereRadiologistElsewhereUnderTheRadiologistRole();

        // An exam another technician performed: GET /imaging/results/hospital/A and that report answered 200.
        imagingOrder.setPerformedByUserId(UUID.randomUUID());
        assertThat(imagingReportService.getReportsByHospitalAndStatus(hospitalId, ImagingReportStatus.FINAL)).isEmpty();
        assertThat(imagingReportService.getReportsForOrder(orderId)).isEmpty();
        assertThatThrownBy(() -> imagingReportService.getReport(finalId)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> imagingReportService.getLatestReportForOrder(orderId))
            .isInstanceOf(ResourceNotFoundException.class);

        // Their own exam: the released read, never the draft.
        imagingOrder.setPerformedByUserId(callerUserId);
        assertThat(imagingReportService.getReport(finalId).getId()).isEqualTo(finalId);
        assertThatThrownBy(() -> imagingReportService.getReport(draftId)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void d2915_theSameCallerActingAtB_whereTheyAreTheRadiologist_writesAndReadsAsOne() {
        // This test's hospital is now B: the radiologist's role is held here, whichever role was picked.
        ImagingReport draft = version(1, ImagingReportStatus.PRELIMINARY, false);
        when(imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(orderId)).thenReturn(List.of(draft));
        when(imagingReportRepository.findById(draft.getId())).thenReturn(Optional.of(draft));
        imagingOrder.setPerformedByUserId(UUID.randomUUID());
        mapsReportsById();
        for (String selected : new String[] {"ROLE_RADIOLOGIST", "ROLE_IMAGING_TECHNICIAN"}) {
            signIn(selected);
            when(roleValidator.interpretsImaging(callerUserId, hospitalId)).thenReturn(true);
            when(roleValidator.readsImagingClinically(callerUserId, hospitalId)).thenReturn(true);

            assertThat(imagingReportService.getReportsForOrder(orderId)).as(selected).hasSize(1);
            assertThat(imagingReportService.getReport(draft.getId()).getId()).as(selected).isEqualTo(draft.getId());
            ImagingReportUpsertRequestDTO write = new ImagingReportUpsertRequestDTO();
            write.setImagingOrderId(orderId);
            write.setFindings("f");
            org.assertj.core.api.Assertions.assertThatCode(() -> imagingReportService.createReport(write))
                .as(selected).doesNotThrowAnyException();
        }
    }

    @Test
    void d2915_anAdministratorWhoIsADoctorElsewhereReadsOnlyReleasedReportsHere() {
        ImagingReport draft = version(1, ImagingReportStatus.PRELIMINARY, false);
        when(imagingReportRepository.findById(draft.getId())).thenReturn(Optional.of(draft));
        UUID draftId = draft.getId();
        // Both roles in the token; the doctor's is held at another hospital.
        signIn("ROLE_HOSPITAL_ADMIN", "ROLE_DOCTOR");
        when(roleValidator.interpretsImaging(callerUserId, hospitalId)).thenReturn(false);
        when(roleValidator.readsImagingClinically(callerUserId, hospitalId)).thenReturn(false);

        assertThatThrownBy(() -> imagingReportService.getReport(draftId)).isInstanceOf(ResourceNotFoundException.class);
    }

    // ── QA R115: a draft is the working copy of who interprets at its hospital ──

    /** A study with a signed read (v1), a preliminary revision (v2) and a draft on top (v3, the latest). */
    private ImagingReport[] aStudyWhoseLatestVersionIsADraft() {
        ImagingReport draft = version(3, ImagingReportStatus.DRAFT, false);
        ImagingReport preliminary = version(2, ImagingReportStatus.PRELIMINARY, false);
        ImagingReport finalRead = version(1, ImagingReportStatus.FINAL, true);
        when(imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(orderId))
            .thenReturn(List.of(draft, preliminary, finalRead));
        when(imagingReportRepository.findFirstByImagingOrder_IdAndLatestVersionIsTrue(orderId))
            .thenReturn(Optional.of(draft));
        when(imagingReportRepository.findByHospital_IdAndReportStatusOrderByPerformedAtDesc(hospitalId,
            ImagingReportStatus.DRAFT)).thenReturn(List.of(draft));
        when(imagingReportRepository.findByHospital_IdAndReportStatusOrderByPerformedAtDesc(hospitalId,
            ImagingReportStatus.PRELIMINARY)).thenReturn(List.of(preliminary));
        when(imagingReportRepository.findByHospital_IdAndModalityOrderByPerformedAtDesc(hospitalId,
            ImagingModality.CT)).thenReturn(List.of(draft, preliminary, finalRead));
        for (ImagingReport report : List.of(draft, preliminary, finalRead)) {
            when(imagingReportRepository.findById(report.getId())).thenReturn(Optional.of(report));
        }
        mapsReportsById();
        return new ImagingReport[] {draft, preliminary, finalRead};
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ROLE_NURSE", "ROLE_MIDWIFE"})
    void r115_theCareTeamThatDoesNotInterpretReadsEveryReportButADraft(String role) {
        ImagingReport[] versions = aStudyWhoseLatestVersionIsADraft();
        UUID draftId = versions[0].getId();
        UUID preliminaryId = versions[1].getId();
        UUID finalId = versions[2].getId();
        signIn(role);

        // By id: the draft answers as a missing report; the preliminary read stays the care team's.
        assertThatThrownBy(() -> imagingReportService.getReport(draftId))
            .isInstanceOf(ResourceNotFoundException.class)
            .extracting(e -> ((ResourceNotFoundException) e).getMessageKey()).isEqualTo("imaging.report.notFound");
        assertThat(imagingReportService.getReport(preliminaryId).getId()).isEqualTo(preliminaryId);
        // The order's versions and its latest: without the draft, falling back to what they may read.
        assertThat(imagingReportService.getReportsForOrder(orderId)).extracting(ImagingReportResponseDTO::getId)
            .containsExactly(preliminaryId, finalId);
        assertThat(imagingReportService.getLatestReportForOrder(orderId).getId()).isEqualTo(preliminaryId);
        // The hospital lists (a role of the token can reach them): no draft either.
        assertThat(imagingReportService.getReportsByHospitalAndStatus(hospitalId, ImagingReportStatus.DRAFT)).isEmpty();
        assertThat(imagingReportService.getReportsByHospitalAndStatus(hospitalId, ImagingReportStatus.PRELIMINARY))
            .extracting(ImagingReportResponseDTO::getId).containsExactly(preliminaryId);
        assertThat(imagingReportService.getReportsByHospitalAndModality(hospitalId, ImagingModality.CT))
            .extracting(ImagingReportResponseDTO::getId).containsExactly(preliminaryId, finalId);
    }

    @Test
    void r115_aStudyWhoseOnlyReportIsADraftHasNoReportForANurse() {
        ImagingReport draft = version(1, ImagingReportStatus.DRAFT, false);
        when(imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(orderId)).thenReturn(List.of(draft));
        when(imagingReportRepository.findFirstByImagingOrder_IdAndLatestVersionIsTrue(orderId))
            .thenReturn(Optional.of(draft));
        signIn("ROLE_NURSE");

        assertThatThrownBy(() -> imagingReportService.getLatestReportForOrder(orderId))
            .isInstanceOf(ResourceNotFoundException.class)
            .extracting(e -> ((ResourceNotFoundException) e).getMessageKey())
            .isEqualTo("imaging.report.forOrder.notFound");
        assertThat(imagingReportService.getReportsForOrder(orderId)).isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ROLE_DOCTOR", "ROLE_RADIOLOGIST"})
    void r115_whoInterpretsAtTheHospitalReadsTheDraft(String role) {
        ImagingReport[] versions = aStudyWhoseLatestVersionIsADraft();
        UUID draftId = versions[0].getId();
        signIn(role);

        assertThat(imagingReportService.getReport(draftId).getId()).isEqualTo(draftId);
        assertThat(imagingReportService.getReportsForOrder(orderId)).hasSize(3);
        assertThat(imagingReportService.getLatestReportForOrder(orderId).getId()).isEqualTo(draftId);
        assertThat(imagingReportService.getReportsByHospitalAndStatus(hospitalId, ImagingReportStatus.DRAFT))
            .extracting(ImagingReportResponseDTO::getId).containsExactly(draftId);
    }

    @Test
    void r115_aNurseHereWhoIsARadiologistElsewhere_underTheRadiologistRole_readsNoDraftHere() {
        ImagingReport[] versions = aStudyWhoseLatestVersionIsADraft();
        UUID draftId = versions[0].getId();
        UUID preliminaryId = versions[1].getId();
        // The token names the radiologist's role, held at another hospital; here the caller is a nurse.
        signIn("ROLE_RADIOLOGIST");
        when(roleValidator.interpretsImaging(callerUserId, hospitalId)).thenReturn(false);
        when(roleValidator.readsImagingClinically(callerUserId, hospitalId)).thenReturn(true);

        assertThatThrownBy(() -> imagingReportService.getReport(draftId)).isInstanceOf(ResourceNotFoundException.class);
        assertThat(imagingReportService.getLatestReportForOrder(orderId).getId()).isEqualTo(preliminaryId);
        assertThat(imagingReportService.getReportsForOrder(orderId)).extracting(ImagingReportResponseDTO::getId)
            .doesNotContain(draftId);
        assertThat(imagingReportService.getReportsByHospitalAndStatus(hospitalId, ImagingReportStatus.DRAFT)).isEmpty();
    }

    @Test
    void r115_aRadiologistHereWhoIsANurseElsewhere_underTheNurseRole_readsTheDraftHere() {
        ImagingReport[] versions = aStudyWhoseLatestVersionIsADraft();
        UUID draftId = versions[0].getId();
        // The token names the nurse's role, held at another hospital; here the caller interprets.
        signIn("ROLE_NURSE");
        when(roleValidator.interpretsImaging(callerUserId, hospitalId)).thenReturn(true);
        when(roleValidator.readsImagingClinically(callerUserId, hospitalId)).thenReturn(true);

        assertThat(imagingReportService.getReport(draftId).getId()).isEqualTo(draftId);
        assertThat(imagingReportService.getLatestReportForOrder(orderId).getId()).isEqualTo(draftId);
    }

    @Test
    void r115_aCareTeamMemberOfAnotherHospitalReadsNothingHere_draftOrNot() {
        ImagingReport[] versions = aStudyWhoseLatestVersionIsADraft();
        UUID draftId = versions[0].getId();
        UUID preliminaryId = versions[1].getId();
        // A nurse and a doctor elsewhere, nothing at this hospital.
        signIn("ROLE_NURSE", "ROLE_DOCTOR");
        when(roleValidator.interpretsImaging(callerUserId, hospitalId)).thenReturn(false);
        when(roleValidator.readsImagingClinically(callerUserId, hospitalId)).thenReturn(false);

        assertThatThrownBy(() -> imagingReportService.getReport(draftId)).isInstanceOf(REFUSED);
        assertThatThrownBy(() -> imagingReportService.getReport(preliminaryId)).isInstanceOf(REFUSED);
        assertThatThrownBy(() -> imagingReportService.getReportsForOrder(orderId)).isInstanceOf(REFUSED);
        assertThatThrownBy(() -> imagingReportService.getLatestReportForOrder(orderId)).isInstanceOf(REFUSED);
    }

    @Test
    void r115_theOrderingNurseReadsADraftThatCarriesACriticalFinding_theAlertSendsHerToIt() {
        ImagingReport[] versions = aStudyWhoseLatestVersionIsADraft();
        ImagingReport draft = versions[0];
        UUID draftId = draft.getId();
        signIn("ROLE_NURSE");
        imagingOrder.setOrderingProviderUserId(callerUserId);

        // Her own order, no critical finding: the draft is not hers to read.
        assertThatThrownBy(() -> imagingReportService.getReport(draftId)).isInstanceOf(ResourceNotFoundException.class);

        draft.setCriticalResultFlaggedAt(LocalDateTime.now());
        assertThat(imagingReportService.getReport(draftId).getId()).isEqualTo(draftId);
        assertThat(imagingReportService.getLatestReportForOrder(orderId).getId()).isEqualTo(draftId);

        // Another nurse's order: the critical draft stays with who interprets.
        imagingOrder.setOrderingProviderUserId(UUID.randomUUID());
        assertThatThrownBy(() -> imagingReportService.getReport(draftId)).isInstanceOf(ResourceNotFoundException.class);
    }

    // ── Review of #1251: the administrator's role counts where it is held ──

    @Test
    void review1251_aHospitalAdminOfAnotherHospitalReadsNoReleasedReportHere_andTheAdminOfThisOneDoes() {
        ImagingReport finalRead = version(1, ImagingReportStatus.FINAL, true);
        when(imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(orderId)).thenReturn(List.of(finalRead));
        when(imagingReportRepository.findById(finalRead.getId())).thenReturn(Optional.of(finalRead));
        when(imagingReportRepository.findByHospital_IdAndReportStatusOrderByPerformedAtDesc(hospitalId,
            ImagingReportStatus.FINAL)).thenReturn(List.of(finalRead));
        UUID finalId = finalRead.getId();
        mapsReportsById();
        // A hospital admin at B, a receptionist here; the admin role was picked at login.
        signIn("ROLE_HOSPITAL_ADMIN");
        when(roleValidator.administersImagingReads(callerUserId, hospitalId)).thenReturn(false);

        assertThatThrownBy(() -> imagingReportService.getReport(finalId)).isInstanceOf(REFUSED);
        assertThatThrownBy(() -> imagingReportService.getLatestReportForOrder(orderId)).isInstanceOf(REFUSED);
        assertThatThrownBy(() -> imagingReportService.getReportsForOrder(orderId)).isInstanceOf(REFUSED);
        assertThatThrownBy(() -> imagingReportService.getReportsByHospitalAndStatus(hospitalId,
            ImagingReportStatus.FINAL)).isInstanceOf(REFUSED);

        // The hospital admin OF this hospital reads its released reports, as before.
        when(roleValidator.administersImagingReads(callerUserId, hospitalId)).thenReturn(true);
        assertThat(imagingReportService.getReport(finalId).getId()).isEqualTo(finalId);
        assertThat(imagingReportService.getReportsForOrder(orderId)).hasSize(1);
        assertThat(imagingReportService.getReportsByHospitalAndStatus(hospitalId, ImagingReportStatus.FINAL)).hasSize(1);
    }

    /** Review of #1243: the technician role is held at this test's hospital. */
    private void technicianHere() {
        when(roleValidator.hasRole(callerUserId, hospitalId, "IMAGING_TECHNICIAN")).thenReturn(true);
    }

    @Test
    void review1243_aTechnicianOfAnotherHospitalReadsNoReportHere() {
        ImagingReport finalRead = version(1, ImagingReportStatus.FINAL, true);
        when(imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(orderId)).thenReturn(List.of(finalRead));
        when(imagingReportRepository.findById(finalRead.getId())).thenReturn(Optional.of(finalRead));
        imagingOrder.setPerformedByUserId(callerUserId);
        UUID finalId = finalRead.getId();
        // The token carries the technician role, held at another hospital, and nothing else that reads imaging.
        signIn("ROLE_IMAGING_TECHNICIAN", "ROLE_RECEPTIONIST");

        assertThatThrownBy(() -> imagingReportService.getReport(finalId))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThatThrownBy(() -> imagingReportService.getLatestReportForOrder(orderId))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThatThrownBy(() -> imagingReportService.getReportsForOrder(orderId))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
    }

    @Test
    void policyRule3_aNewReportTakesWhoPerformedTheExamAndItsRecordFromTheOrder() {
        Staff technician = new Staff();
        technician.setId(UUID.randomUUID());
        technician.setHospital(hospital);
        when(staffRepository.findById(technician.getId())).thenReturn(Optional.of(technician));
        LocalDateTime started = LocalDateTime.of(2026, 11, 20, 9, 30);
        imagingOrder.setPerformedByStaffId(technician.getId());
        imagingOrder.setExamStartedAt(started);
        imagingOrder.setExamContrastAdministered(true);
        imagingOrder.setExamContrastDetails("Iode 80 mL IV");
        imagingOrder.setExamRadiationDoseMgy(new java.math.BigDecimal("0.150"));

        imagingReportService.createReport(ImagingReportUpsertRequestDTO.builder()
            .imagingOrderId(orderId).findings("Pas d'anomalie.").build());

        ImagingReport created = capturedNewReport();
        // The "performed by" no screen ever filled.
        assertThat(created.getPerformedBy()).isSameAs(technician);
        assertThat(created.getPerformedAt()).isEqualTo(started);
        // CR-06 class: what was given is only ever what the report's author submits.
        assertThat(created.getContrastAdministered()).isNull();
        assertThat(created.getContrastDetails()).isNull();
        assertThat(created.getRadiationDoseMgy()).isNull();
    }

    @Test
    void policyRule3_whatTheAuthorSendsIsKeptOverTheExamRecord_andAStaffOfAnotherHospitalIsNotInherited() {
        Hospital elsewhere = new Hospital();
        elsewhere.setId(UUID.randomUUID());
        Staff foreign = new Staff();
        foreign.setId(UUID.randomUUID());
        foreign.setHospital(elsewhere);
        when(staffRepository.findById(foreign.getId())).thenReturn(Optional.of(foreign));
        imagingOrder.setPerformedByStaffId(foreign.getId());
        imagingOrder.setExamContrastAdministered(true);
        imagingOrder.setExamRadiationDoseMgy(new java.math.BigDecimal("0.150"));

        imagingReportService.createReport(ImagingReportUpsertRequestDTO.builder()
            .imagingOrderId(orderId).findings("RAS").contrastAdministered(false)
            .radiationDoseMgy(new java.math.BigDecimal("0.300")).build());

        ImagingReport created = capturedNewReport();
        assertThat(created.getPerformedBy()).isNull();
        assertThat(created.getContrastAdministered()).isFalse();
        assertThat(created.getRadiationDoseMgy()).isEqualByComparingTo("0.300");
    }

    /**
     * QA R116-P5-01: hospital B's chart lists hospital A's study and its report; the report calls
     * answered 404 and the link opened A's order in B's imaging workspace with « Rédiger le compte
     * rendu ». B's care team reads A's RELEASED report, as another hospital's copy (no record number,
     * no trail), on the patient's sharing rules; a write on A's study is answered as a missing one.
     */
    @org.junit.jupiter.api.Nested
    class ReadAcrossHospitals {

        private final com.example.hms.service.recordaccess.RecordAccessPolicy policy =
            mock(com.example.hms.service.recordaccess.RecordAccessPolicy.class);
        private final com.example.hms.service.recordaccess.CrossHospitalReachRecorder recorder =
            mock(com.example.hms.service.recordaccess.CrossHospitalReachRecorder.class);
        private final UUID hereId = UUID.randomUUID();
        private final com.example.hms.model.Patient patient = new com.example.hms.model.Patient();
        private ImagingReport signed;
        private ImagingReport draft;

        @BeforeEach
        void aClinicianOfAnotherHospital() {
            imagingReportService.setRecordAccessPolicy(policy);
            imagingReportService.setReachRecorder(recorder);
            patient.setId(UUID.randomUUID());
            imagingOrder.setPatient(patient);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hereId);
            // The scoped finders answer for the acting hospital only.
            when(imagingOrderRepository.findById(orderId)).thenReturn(Optional.empty());
            when(imagingOrderRepository.findByIdUnscoped(orderId)).thenReturn(Optional.of(imagingOrder));
            when(policy.withheldVisits(any(), any(), any())).thenReturn(List.of());
            signed = new ImagingReport();
            signed.setId(UUID.randomUUID());
            signed.setImagingOrder(imagingOrder);
            signed.setHospital(hospital);
            signed.setReportVersion(1);
            signed.setReportStatus(ImagingReportStatus.FINAL);
            signed.setSignedAt(LocalDateTime.now());
            draft = new ImagingReport();
            draft.setId(UUID.randomUUID());
            draft.setImagingOrder(imagingOrder);
            draft.setHospital(hospital);
            draft.setReportVersion(2);
            draft.setReportStatus(ImagingReportStatus.DRAFT);
            when(imagingReportRepository.findByImagingOrder_IdOrderByReportVersionDesc(orderId))
                .thenReturn(List.of(draft, signed));
            when(imagingReportRepository.findById(any())).thenReturn(Optional.empty());
            when(imagingReportRepository.findByIdUnscoped(signed.getId())).thenReturn(Optional.of(signed));
            when(imagingReportRepository.findByIdUnscoped(draft.getId())).thenReturn(Optional.of(draft));
            doReturn(ImagingReportResponseDTO.builder().id(signed.getId()).patientMrn("TNM8637")
                .impression("Foyer basal droit").hospitalName("Clinique A").build())
                .when(imagingReportMapper).toResponseDTO(signed);
        }

        private void sharing(boolean open) {
            when(policy.readableHospitalIds(callerUserId, patient.getId(), hereId))
                .thenReturn(open ? java.util.Set.of(hereId, hospitalId) : java.util.Set.of(hereId));
        }

        @Test
        void theReleasedReportReadsAcrossAsTheSourceHospitalsCopyAndIsAccounted() {
            sharing(true);

            ImagingReportResponseDTO latest = imagingReportService.getLatestReportForOrder(orderId);
            List<ImagingReportResponseDTO> all = imagingReportService.getReportsForOrder(orderId);
            ImagingReportResponseDTO byId = imagingReportService.getReport(signed.getId());

            assertThat(latest.getImpression()).isEqualTo("Foyer basal droit");
            assertThat(latest.getHospitalName()).isEqualTo("Clinique A");
            assertThat(latest.getPatientMrn()).as("the source hospital's record number").isNull();
            assertThat(all).singleElement().satisfies(r -> assertThat(r.getId()).isEqualTo(signed.getId()));
            assertThat(byId.getPatientMrn()).isNull();
            assertThatThrownBy(() -> imagingReportService.getReport(draft.getId()))
                .isInstanceOf(ResourceNotFoundException.class);
            verify(imagingReportMapper, never()).toResponseDTO(draft);
            verify(recorder, org.mockito.Mockito.times(3)).recordReach(eq(patient.getId()), eq(hereId),
                eq(callerUserId), org.mockito.ArgumentMatchers.isNull(), any(), any());
        }

        @Test
        void aClosedSharingAnswersAsAMissingStudy() {
            sharing(false);

            assertThatThrownBy(() -> imagingReportService.getLatestReportForOrder(orderId))
                .isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> imagingReportService.getReportsForOrder(orderId))
                .isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> imagingReportService.getReport(signed.getId()))
                .isInstanceOf(ResourceNotFoundException.class);
        }

        /** Security pin: B never writes on A's study, sharing open or not. */
        @Test
        void readingAcrossIsNeverWritingAcross() {
            sharing(true);

            assertThatThrownBy(() -> imagingReportService.createReport(ImagingReportUpsertRequestDTO.builder()
                .imagingOrderId(orderId).reportStatus(ImagingReportStatus.PRELIMINARY).findings("x").build()))
                .isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> imagingReportService.updateReport(signed.getId(),
                ImagingReportUpsertRequestDTO.builder().findings("x").build()))
                .isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> imagingReportService.signReport(draft.getId()))
                .isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> imagingReportService.acknowledgeCriticalResult(signed.getId()))
                .isInstanceOf(ResourceNotFoundException.class);
            verify(imagingReportRepository, never()).save(any(ImagingReport.class));
        }
    }

    /** QA R117-D-14: every signature hands the signed report to the notice of the ordering clinician. */
    @Test
    void r117d14_signingTellsTheOrderingClinician() {
        ImagingReport report = persistedReport();
        report.setImpression("Normal chest.");

        imagingReportService.signReport(reportId);

        org.mockito.ArgumentCaptor<ImagingReport> told = org.mockito.ArgumentCaptor.forClass(ImagingReport.class);
        verify(criticalNotificationService).tellOrdererOfSignedReport(told.capture(),
            org.mockito.ArgumentMatchers.eq(callerUserId), org.mockito.ArgumentMatchers.anyBoolean());
        assertThat(told.getValue()).isSameAs(report);
        assertThat(told.getValue().isSigned()).isTrue();
    }

    /** QA R117-D-14: an addendum is a report of its own, signed on its own: its signature tells again. */
    @Test
    void r117d14_signingAnAddendumTellsAgain() {
        ImagingReport addendum = persistedReport();
        addendum.setImpression("Addendum: comparison with the prior study.");
        addendum.setReportStatus(ImagingReportStatus.ADDENDUM);

        imagingReportService.signReport(reportId);

        assertThat(addendum.getReportStatus()).isEqualTo(ImagingReportStatus.ADDENDUM);
        verify(criticalNotificationService).tellOrdererOfSignedReport(addendum, callerUserId, false);
    }

    /**
     * QA R125 (R117-D-14 seen again): a critical finding announced on the preliminary read does not stand for
     * the signature that follows; one first announced by the signature does.
     */
    @Test
    void r125_theSignatureSaysWhetherItsCriticalAlertIsRaisedNow() {
        ImagingReport report = persistedReport();
        report.setImpression("Right pneumothorax.");
        report.setCriticalResultFlaggedAt(java.time.LocalDateTime.now().minusMinutes(40));
        report.setCriticalNotifiedAt(java.time.LocalDateTime.now().minusMinutes(40));

        imagingReportService.signReport(reportId);

        // Announced 40 minutes ago: not raised by this signature, so the signature is told.
        verify(criticalNotificationService).tellOrdererOfSignedReport(report, callerUserId, false);
    }

    @Test
    void r125_aCriticalFindingFirstAnnouncedByTheSignatureStandsForIt() {
        ImagingReport report = persistedReport();
        report.setImpression("Right pneumothorax.");
        report.setCriticalResultFlaggedAt(java.time.LocalDateTime.now());
        // The alert is raised and tells the ordering clinician.
        when(criticalNotificationService.notifyIfCritical(report)).thenReturn(true);

        imagingReportService.signReport(reportId);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(criticalNotificationService);
        order.verify(criticalNotificationService).notifyIfCritical(report);
        order.verify(criticalNotificationService).tellOrdererOfSignedReport(report, callerUserId, true);
    }

    /**
     * Review of #1926: an alert that stamped the report without telling the ordering clinician (the notice
     * failed, or nobody could be resolved) does not stand for the signature.
     */
    @Test
    void aCriticalAlertThatDidNotReachTheOrdererLeavesTheSignatureNotice() {
        ImagingReport report = persistedReport();
        report.setImpression("Right pneumothorax.");
        report.setCriticalResultFlaggedAt(java.time.LocalDateTime.now());
        org.mockito.Mockito.doAnswer(call -> {
            report.setCriticalNotifiedAt(java.time.LocalDateTime.now());
            return false;
        }).when(criticalNotificationService).notifyIfCritical(report);

        imagingReportService.signReport(reportId);

        assertThat(report.getCriticalNotifiedAt()).as("the escalation stamp is kept").isNotNull();
        verify(criticalNotificationService).tellOrdererOfSignedReport(report, callerUserId, false);
    }
}
