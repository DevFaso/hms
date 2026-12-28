package com.example.hms.service.imaging;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.ImagingOrderStatus;
import com.example.hms.enums.ImagingReportStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.ImagingReport;
import com.example.hms.model.ImagingStudyImage;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.imaging.ImagingStudyImageDTO;
import com.example.hms.repository.ImagingOrderRepository;
import com.example.hms.repository.ImagingReportRepository;
import com.example.hms.repository.ImagingStudyImageRepository;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.FileUploadService;
import com.example.hms.service.PatientSubjectReadGuard;
import com.example.hms.storage.StoredObject;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Key images on an imaging study (V316): read as the report is read, locked
 * by the signature, removed only by their uploader or a radiologist, and
 * audited by ids.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ImagingStudyImageServiceTest {

    @Mock private ImagingStudyImageRepository imageRepository;
    @Mock private ImagingOrderRepository orderRepository;
    @Mock private ImagingReportRepository reportRepository;
    @Mock private FileUploadService fileUploadService;
    @Mock private RoleValidator roleValidator;
    @Mock private PatientSubjectReadGuard subjectReadGuard;
    @Mock private AuditEventLogService auditEventLogService;

    @InjectMocks
    private ImagingStudyImageService service;

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID callerId = UUID.randomUUID();
    private ImagingOrder order;
    private Patient patient;
    private final List<ImagingReport> reports = new ArrayList<>();
    private final List<ImagingStudyImage> images = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        patient = new Patient();
        patient.setId(UUID.randomUUID());
        order = new ImagingOrder();
        order.setId(UUID.randomUUID());
        order.setHospital(hospital);
        order.setPatient(patient);
        order.setStatus(ImagingOrderStatus.COMPLETED);

        when(orderRepository.findById(order.getId())).thenReturn(Optional.of(order));
        when(reportRepository.findByImagingOrder_IdOrderByReportVersionDesc(order.getId())).thenReturn(reports);
        when(imageRepository.findByImagingOrder_IdOrderByCreatedAtAsc(order.getId())).thenReturn(images);
        when(imageRepository.save(any())).thenAnswer(inv -> {
            ImagingStudyImage saved = inv.getArgument(0);
            saved.setId(UUID.randomUUID());
            return saved;
        });
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(callerId);
        com.example.hms.testsupport.ImagingRolesHeld.whereverTheTokenNamesThem(roleValidator);
        // The department's radiologist is one AT the study's hospital (QA D2915).
        when(roleValidator.hasRole(callerId, hospitalId, "RADIOLOGIST")).thenAnswer(call -> {
            org.springframework.security.core.Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();
            return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_RADIOLOGIST".equals(authority.getAuthority()));
        });
        when(fileUploadService.uploadImagingImage(any())).thenReturn(new FileUploadService.StoredFileDescriptor(
            "/uploads/imaging-images/" + UUID.randomUUID() + ".png", null, null, "image/png", 12, "abc"));
        when(fileUploadService.openStoredFile(anyString(), eq(FileUploadService.IMAGING_IMAGES_PATH)))
            .thenAnswer(inv -> new StoredObject(new ByteArrayInputStream(new byte[] {1}), 1));
        as("ROLE_DOCTOR");
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
    }

    private static void as(String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("u", "n/a",
            Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()));
    }

    private ImagingReport report(boolean signed, ImagingReportStatus status) {
        ImagingReport report = new ImagingReport();
        report.setId(UUID.randomUUID());
        report.setImagingOrder(order);
        report.setReportStatus(status);
        if (signed) {
            report.setSignedAt(LocalDateTime.now());
        }
        reports.add(report);
        return report;
    }

    private ImagingStudyImage image(ImagingReport report, UUID uploadedBy) {
        ImagingStudyImage image = ImagingStudyImage.builder()
            .imagingOrder(order).imagingReport(report).hospitalId(hospitalId)
            .storageKey("/uploads/imaging-images/" + UUID.randomUUID() + ".jpg")
            .contentType("image/jpeg").sizeBytes(10).caption("lesion").uploadedByUserId(uploadedBy).build();
        image.setId(UUID.randomUUID());
        image.setCreatedAt(java.time.LocalDateTime.of(2026, 1, 1, 0, 0).plusSeconds(images.size()));
        images.add(image);
        when(imageRepository.findById(image.getId())).thenReturn(Optional.of(image));
        return image;
    }

    private void anotherHospital() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
    }

    private static MockMultipartFile png() {
        return new MockMultipartFile("file", "jean-dupont-thorax.png", "image/png", new byte[] {1, 2});
    }

    private List<AuditEventRequestDTO> audits() {
        ArgumentCaptor<AuditEventRequestDTO> captor = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, org.mockito.Mockito.atLeastOnce()).logEvent(captor.capture());
        return captor.getAllValues();
    }

    /** The count queries' predicates (see ImagingStudyImageRepository), applied to the in-memory images. */
    private void countQueriesOverTheImages() {
        when(imageRepository.countWorklistAll(any())).thenAnswer(call -> grouped(call.getArgument(0), "ALL"));
        when(imageRepository.countWorklistStudyOrReleasedReport(any()))
            .thenAnswer(call -> grouped(call.getArgument(0), "STUDY_OR_RELEASED_REPORT"));
        when(imageRepository.countWorklistStudyOnly(any())).thenAnswer(call -> grouped(call.getArgument(0), "STUDY_ONLY"));
        when(imageRepository.countWorklistReleased(any())).thenAnswer(call -> grouped(call.getArgument(0), "RELEASED"));
    }

    private List<Object[]> grouped(java.util.Collection<UUID> orderIds, String rule) {
        java.util.Map<UUID, Long> counts = new java.util.HashMap<>();
        for (ImagingStudyImage image : images) {
            UUID orderId = image.getImagingOrder().getId();
            if (!orderIds.contains(orderId) || image.isWithdrawn()) continue;
            ImagingReport r = image.getImagingReport();
            boolean studyReleased = reports.stream().anyMatch(ImagingReport::isReleasedToPatient);
            boolean counted = switch (rule) {
                case "ALL" -> true;
                case "STUDY_OR_RELEASED_REPORT" -> r == null || r.isReleasedToPatient();
                case "STUDY_ONLY" -> r == null;
                default -> r != null ? r.isReleasedToPatient() : studyReleased;
            };
            if (counted) counts.merge(orderId, 1L, Long::sum);
        }
        List<Object[]> rows = new ArrayList<>();
        counts.forEach((id, n) -> rows.add(new Object[] {id, n}));
        return rows;
    }

    @Test
    void worklistCountsMatchReadableListAcrossStaffRolesAndNeverCountWithdrawnImages() {
        ImagingReport draft = report(false, ImagingReportStatus.PRELIMINARY);
        ImagingReport released = report(true, ImagingReportStatus.FINAL);
        image(draft, callerId);
        image(released, callerId);
        image(null, callerId);
        ImagingStudyImage withdrawn = image(null, callerId);
        withdrawn.setWithdrawnAt(LocalDateTime.now());
        countQueriesOverTheImages();
        when(roleValidator.hasRole(callerId, hospitalId, "IMAGING_TECHNICIAN")).thenAnswer(call ->
            SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                .anyMatch(authority -> "ROLE_IMAGING_TECHNICIAN".equals(authority.getAuthority())));
        int roleIndex = 0;
        long[] expectedCounts = {3L, 3L, 1L, 2L, 2L};
        for (String[] roles : List.of(new String[]{"ROLE_DOCTOR"}, new String[]{"ROLE_RADIOLOGIST"},
                new String[]{"ROLE_IMAGING_TECHNICIAN"}, new String[]{"ROLE_HOSPITAL_ADMIN"},
                new String[]{"ROLE_IMAGING_TECHNICIAN", "ROLE_HOSPITAL_ADMIN"})) {
            as(roles);
            assertThat(service.visibleImageCounts(List.of(order)).get(order.getId())).isEqualTo(expectedCounts[roleIndex++]);
            assertThat(service.visibleImageCounts(List.of(order)).get(order.getId()))
                .as("same visible images as the drawer for %s", Arrays.toString(roles))
                .isEqualTo((long) service.list(order.getId()).size());
        }
    }

    @Test
    void worklistCountsCheckEveryReachBeforeAnyCountQuery() {
        anotherHospital();
        assertThatThrownBy(() -> service.visibleImageCounts(List.of(order)))
            .isInstanceOf(ResourceNotFoundException.class);
        org.mockito.Mockito.verifyNoInteractions(imageRepository);
    }

    @Test
    void worklistCountsAreOneAggregateQueryAndKeepZeroForAnEmptyStudy() {
        ImagingOrder other = new ImagingOrder();
        other.setId(UUID.randomUUID());
        other.setHospital(order.getHospital());
        other.setPatient(patient);
        assertThat(service.visibleImageCounts(List.of(order, other)))
            .containsEntry(order.getId(), 0L).containsEntry(other.getId(), 0L);
        verify(imageRepository).countWorklistAll(List.of(order.getId(), other.getId()));
        verify(imageRepository, never()).findByImagingOrder_IdOrderByCreatedAtAsc(any());
        verify(reportRepository, never()).findByImagingOrder_IdIn(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void worklistCountsBindOnlyTheRenderedIdsInChunksUnderTheBindLimit() {
        List<ImagingOrder> rendered = new ArrayList<>();
        for (int i = 0; i < 2 * ImagingStudyImageService.WORKLIST_COUNT_CHUNK + 1; i++) {
            ImagingOrder study = new ImagingOrder();
            study.setId(UUID.randomUUID());
            study.setHospital(order.getHospital());
            rendered.add(study);
        }
        UUID counted = rendered.get(ImagingStudyImageService.WORKLIST_COUNT_CHUNK + 5).getId();
        when(imageRepository.countWorklistAll(any())).thenAnswer(call ->
            ((java.util.Collection<UUID>) call.getArgument(0)).contains(counted)
                ? List.<Object[]>of(new Object[] {counted, 4L}) : List.<Object[]>of());

        var counts = service.visibleImageCounts(rendered);

        ArgumentCaptor<java.util.Collection<UUID>> bound = ArgumentCaptor.forClass(java.util.Collection.class);
        verify(imageRepository, org.mockito.Mockito.times(3)).countWorklistAll(bound.capture());
        assertThat(bound.getAllValues()).extracting(java.util.Collection::size)
            .containsExactly(ImagingStudyImageService.WORKLIST_COUNT_CHUNK, ImagingStudyImageService.WORKLIST_COUNT_CHUNK, 1);
        assertThat(bound.getAllValues().stream().flatMap(java.util.Collection::stream).toList())
            .containsExactlyElementsOf(rendered.stream().map(ImagingOrder::getId).toList());
        assertThat(counts).hasSize(rendered.size()).containsEntry(counted, 4L);
        assertThat(counts.values().stream().mapToLong(Long::longValue).sum()).isEqualTo(4L);
    }

    @Test
    void worklistCountsResolveActualAssignmentQueriesOncePerHospital() {
        var assignments = org.mockito.Mockito.mock(com.example.hms.repository.UserRoleHospitalAssignmentRepository.class);
        var resolver = org.mockito.Mockito.mock(com.example.hms.security.tenant.ActingScopeResolver.class);
        var user = new com.example.hms.model.User();
        user.setId(callerId);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            user, "unused", List.of(new SimpleGrantedAuthority("ROLE_DOCTOR"))));
        when(resolver.current()).thenReturn(new com.example.hms.security.tenant.ActingScope.Global(callerId));
        when(assignments.existsActiveByUserAndHospitalAndAnyRoleCode(eq(callerId), any(), any()))
            .thenReturn(true);
        var actualRoles = new RoleValidator(assignments, resolver);
        var reader = new ImagingStudyImageService(imageRepository, orderRepository, reportRepository,
            fileUploadService, actualRoles, subjectReadGuard, auditEventLogService);
        UUID secondHospitalId = UUID.randomUUID();
        Hospital secondHospital = new Hospital();
        secondHospital.setId(secondHospitalId);
        List<ImagingOrder> orders = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            ImagingOrder study = new ImagingOrder();
            study.setId(UUID.randomUUID());
            study.setHospital(i % 2 == 0 ? order.getHospital() : secondHospital);
            orders.add(study);
        }

        assertThat(reader.visibleImageCounts(orders)).hasSize(40).allSatisfy((id, count) -> assertThat(count).isZero());

        verify(assignments).existsActiveByUserAndHospitalAndAnyRoleCode(eq(callerId), eq(hospitalId), any());
        verify(assignments).existsActiveByUserAndHospitalAndAnyRoleCode(eq(callerId), eq(secondHospitalId), any());
        org.mockito.Mockito.verifyNoMoreInteractions(assignments);
        verify(resolver).current();
        verify(imageRepository).countWorklistAll(any());
    }

    @Test
    void worklistCountsKeepTechnicianPerformedByChecksPerStudy() {
        as("ROLE_IMAGING_TECHNICIAN");
        when(roleValidator.hasRole(callerId, hospitalId, "IMAGING_TECHNICIAN")).thenReturn(true);
        order.setPerformedByUserId(callerId);
        ImagingOrder other = new ImagingOrder();
        other.setId(UUID.randomUUID());
        other.setHospital(order.getHospital());
        other.setPerformedByUserId(UUID.randomUUID());
        ImagingReport released = report(true, ImagingReportStatus.FINAL);
        image(released, callerId);
        ImagingStudyImage theirs = image(released, callerId);
        theirs.setImagingOrder(other);
        countQueriesOverTheImages();

        assertThat(service.visibleImageCounts(List.of(order, other)))
            .containsEntry(order.getId(), 1L).containsEntry(other.getId(), 0L);
        verify(imageRepository).countWorklistStudyOrReleasedReport(List.of(order.getId()));
        verify(imageRepository).countWorklistStudyOnly(List.of(other.getId()));
        verify(roleValidator).hasRole(callerId, hospitalId, "IMAGING_TECHNICIAN");
    }

    @Test
    void worklistPatientOwnershipRemainsPerStudyBeforeAnyCountQuery() {
        as("ROLE_PATIENT");
        when(subjectReadGuard.isPatientOnly(any())).thenReturn(true);
        when(subjectReadGuard.callerOwns(patient)).thenReturn(true);
        Patient somebodyElse = new Patient();
        somebodyElse.setId(UUID.randomUUID());
        ImagingOrder other = new ImagingOrder();
        other.setId(UUID.randomUUID());
        other.setHospital(order.getHospital());
        other.setPatient(somebodyElse);
        assertThatThrownBy(() -> service.visibleImageCounts(List.of(order, other)))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(subjectReadGuard).callerOwns(patient);
        verify(subjectReadGuard).callerOwns(somebodyElse);
        org.mockito.Mockito.verifyNoInteractions(imageRepository);
    }

    @Nested
    @DisplayName("reading follows the report")
    class Reading {

        @Test
        void listsByCaptionThenTimeAndIdWithBlanksLast() {
            var blank = image(null, callerId);
            blank.setCaption(" ");
            var last = image(null, callerId);
            last.setCaption("beta");
            var later = image(null, callerId);
            later.setCaption(" ALPHA ");
            var first = image(null, callerId);
            first.setCaption("alpha");
            var second = image(null, callerId);
            second.setCaption("Alpha");
            var time = java.time.LocalDateTime.of(2026, 1, 1, 8, 0);
            later.setCreatedAt(time.plusMinutes(1));
            first.setCreatedAt(time);
            second.setCreatedAt(time);
            first.setId(new UUID(0, 1));
            second.setId(new UUID(0, 2));
            java.util.Collections.swap(images, 3, 4);
            assertThat(service.list(order.getId())).extracting(ImagingStudyImageDTO::id)
                .containsExactly(first.getId(), second.getId(), later.getId(), last.getId(), blank.getId());
        }

        @Test
        void aClinicianInScopeSeesEveryImageIncludingWorkInProgress() {
            ImagingReport draft = report(false, ImagingReportStatus.PRELIMINARY);
            image(draft, callerId);
            image(null, callerId);

            assertThat(service.list(order.getId())).hasSize(2);
        }

        @Test
        void anotherHospitalIsAMissingStudyForListBytesUploadAndDelete() {
            ImagingStudyImage image = image(null, callerId);
            anotherHospital();

            assertThatThrownBy(() -> service.list(order.getId())).isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> service.readContent(image.getId())).isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> service.upload(order.getId(), null, png(), null))
                .isInstanceOf(ResourceNotFoundException.class);
            UUID imageId = image.getId();
            assertThatThrownBy(() -> service.delete(imageId, "Duplicate")).isInstanceOf(ResourceNotFoundException.class);
            verify(fileUploadService, never()).openStoredFile(anyString(), anyString());
            verify(auditEventLogService, never()).logEvent(any());
        }

        @Test
        void anAdministratorSeesReleasedImagesOnly() {
            as("ROLE_HOSPITAL_ADMIN");
            ImagingReport draft = report(false, ImagingReportStatus.PRELIMINARY);
            ImagingStudyImage onDraft = image(draft, callerId);
            ImagingStudyImage onStudy = image(null, callerId);

            assertThat(service.list(order.getId())).isEmpty();
            assertThatThrownBy(() -> service.readContent(onDraft.getId())).isInstanceOf(ResourceNotFoundException.class);

            report(true, ImagingReportStatus.FINAL);
            assertThat(service.list(order.getId())).extracting(ImagingStudyImageDTO::id)
                .containsExactly(onStudy.getId());
            assertThat(service.list(order.getId())).allMatch(dto -> !dto.deletable());
        }

        @Test
        void thePatientReadsTheirOwnReleasedImagesOnly() {
            as("ROLE_PATIENT");
            when(subjectReadGuard.isPatientOnly(any())).thenReturn(true);
            when(subjectReadGuard.callerOwns(patient)).thenReturn(true);
            ImagingReport addendumDraft = report(false, ImagingReportStatus.PRELIMINARY);
            ImagingReport signed = report(true, ImagingReportStatus.FINAL);
            ImagingStudyImage released = image(signed, callerId);
            ImagingStudyImage unreleased = image(addendumDraft, callerId);

            List<ImagingStudyImageDTO> seen = service.list(order.getId());
            assertThat(seen).extracting(ImagingStudyImageDTO::id).containsExactly(released.getId());
            assertThat(seen.get(0).uploadedByUserId()).as("no staff id for the patient").isNull();
            assertThat(service.readContent(released.getId()).imageId()).isEqualTo(released.getId());
            assertThatThrownBy(() -> service.readContent(unreleased.getId())).isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        void anotherPatientIsAMissingStudyEvenInTheSameHospital() {
            as("ROLE_PATIENT");
            when(subjectReadGuard.isPatientOnly(any())).thenReturn(true);
            when(subjectReadGuard.callerOwns(patient)).thenReturn(false);
            ImagingStudyImage image = image(report(true, ImagingReportStatus.FINAL), callerId);

            assertThatThrownBy(() -> service.list(order.getId())).isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> service.readContent(image.getId())).isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        void staffReadingTheirOwnStudyElsewhereReadItAsItsPatient() {
            anotherHospital();
            when(subjectReadGuard.ownsAsItsPatient(patient)).thenReturn(true);
            image(report(false, ImagingReportStatus.PRELIMINARY), callerId);
            ImagingStudyImage released = image(report(true, ImagingReportStatus.FINAL), callerId);

            assertThat(service.list(order.getId())).extracting(ImagingStudyImageDTO::id)
                .containsExactly(released.getId());
        }

        @Test
        void aVoidedReportReleasesNothing() {
            as("ROLE_PATIENT");
            when(subjectReadGuard.isPatientOnly(any())).thenReturn(true);
            when(subjectReadGuard.callerOwns(patient)).thenReturn(true);
            image(report(true, ImagingReportStatus.CANCELLED), callerId);

            assertThat(service.list(order.getId())).isEmpty();
        }

        @Test
        void everyReadOfTheBytesIsAuditedByIdsOnly() {
            ImagingStudyImage image = image(null, callerId);

            service.readContent(image.getId());

            AuditEventRequestDTO audit = audits().get(0);
            assertThat(audit.getEventType()).isEqualTo(AuditEventType.DATA_ACCESS);
            assertThat(audit.getEntityType()).isEqualTo("IMAGING_STUDY_IMAGE");
            assertThat(audit.getResourceId()).isEqualTo(image.getId().toString());
            assertThat(audit.getPatientId()).isEqualTo(patient.getId());
            assertThat(audit.getHospitalId()).isEqualTo(hospitalId);
            assertThat(audit.getEventDescription()).doesNotContain("lesion").doesNotContain(".jpg");
        }
    }

    @Nested
    @DisplayName("uploading")
    class Uploading {

        @Test
        void onTheStudyBeforeAnyReportIsSigned() throws IOException {
            ImagingStudyImageDTO dto = service.upload(order.getId(), null, png(), "  vue de face  ");

            assertThat(dto.imagingReportId()).isNull();
            assertThat(dto.caption()).isEqualTo("vue de face");
            assertThat(dto.deletable()).isTrue();
            AuditEventRequestDTO audit = audits().get(0);
            assertThat(audit.getEventType()).isEqualTo(AuditEventType.IMAGING_IMAGE_UPLOADED);
            assertThat(audit.getEventDescription()).doesNotContain("jean-dupont").doesNotContain("vue de face");
        }

        @Test
        void onAnUnsignedReport() throws IOException {
            ImagingReport draft = report(false, ImagingReportStatus.PRELIMINARY);

            assertThat(service.upload(order.getId(), draft.getId(), png(), null).imagingReportId())
                .isEqualTo(draft.getId());
        }

        @Test
        void aSignedReportTakesNoNewImage() {
            ImagingReport signed = report(true, ImagingReportStatus.FINAL);

            assertThatThrownBy(() -> service.upload(order.getId(), signed.getId(), png(), null))
                .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("imaging.image.reportSigned");
        }

        @Test
        void aSignedStudyTakesMoreImagesOnAnAddendumOnly() throws IOException {
            report(true, ImagingReportStatus.FINAL);
            ImagingReport addendum = report(false, ImagingReportStatus.PRELIMINARY);

            assertThatThrownBy(() -> service.upload(order.getId(), null, png(), null))
                .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("imaging.image.studySigned");
            assertThat(service.upload(order.getId(), addendum.getId(), png(), null).imagingReportId())
                .isEqualTo(addendum.getId());
        }

        @Test
        void aReportOfAnotherStudyIsMissing() {
            UUID foreignReport = UUID.randomUUID();

            assertThatThrownBy(() -> service.upload(order.getId(), foreignReport, png(), null))
                .isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        void aCancelledOrderTakesNoImage() {
            order.setStatus(ImagingOrderStatus.CANCELLED);

            assertThatThrownBy(() -> service.upload(order.getId(), null, png(), null))
                .isInstanceOf(BusinessException.class);
        }

        /** QA D4142 (r81): an image belongs to an exam that took place; none on an order nobody started. */
        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(value = ImagingOrderStatus.class,
            names = {"DRAFT", "ORDERED", "PENDING_AUTHORIZATION", "SCHEDULED"})
        void d4142_anOrderWhoseExamNeverStartedTakesNoImage(ImagingOrderStatus notStarted) {
            order.setStatus(notStarted);

            assertThatThrownBy(() -> service.upload(order.getId(), null, png(), null))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .extracting("messageKey").isEqualTo("imaging.report.examNotStarted");
            verify(imageRepository, never()).save(any());
        }

        /** QA D4140 (r81): nor on a nurse's request no physician has authorised. */
        @Test
        void d4140_aRequestWaitingForAPhysicianTakesNoImage() {
            order.setStatus(ImagingOrderStatus.IN_PROGRESS);
            order.setPhysicianAuthorisationRequired(true);

            assertThatThrownBy(() -> service.upload(order.getId(), null, png(), null))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .extracting("messageKey").isEqualTo("imaging.order.awaitingPhysician");
            verify(imageRepository, never()).save(any());
        }

        @Test
        void aStudyHoldsABoundedNumberOfImages() {
            when(imageRepository.countByImagingOrder_Id(order.getId()))
                .thenReturn((long) ImagingStudyImageService.MAX_IMAGES_PER_STUDY);

            assertThatThrownBy(() -> service.upload(order.getId(), null, png(), null))
                .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("imaging.image.tooMany");
        }

        @Test
        void aRowThatDoesNotLandRemovesTheStoredBytes() throws IOException {
            org.mockito.Mockito.doThrow(new IllegalStateException("db down")).when(imageRepository).save(any());

            assertThatThrownBy(() -> service.upload(order.getId(), null, png(), null))
                .isInstanceOf(IllegalStateException.class);
            verify(fileUploadService).deleteStoredFile(anyString(), eq(FileUploadService.IMAGING_IMAGES_PATH));
        }
    }

    @Nested
    @DisplayName("removing")
    class Removing {

        @Test
        void theUploaderRemovesTheirImageBeforeSigning() throws IOException {
            ImagingStudyImage image = image(report(false, ImagingReportStatus.PRELIMINARY), callerId);

            assertThatThrownBy(() -> service.delete(image.getId(), "   "))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
            service.delete(image.getId(), "Duplicate");

            verify(imageRepository).delete(image);
            verify(fileUploadService).deleteStoredFile(image.getStorageKey(), FileUploadService.IMAGING_IMAGES_PATH);
            assertThat(audits()).singleElement().satisfies(entry -> {
                assertThat(entry.getEventType()).isEqualTo(AuditEventType.IMAGING_IMAGE_DELETED);
                assertThat(entry.getDetails()).isEqualTo(java.util.Map.of("reason", "Duplicate"));
                assertThat(entry.getEventDescription()).doesNotContain("Duplicate");
            });
        }

        @Test
        void aRadiologistRemovesAColleaguesImage() throws IOException {
            as("ROLE_RADIOLOGIST");
            ImagingStudyImage image = image(null, UUID.randomUUID());

            service.delete(image.getId(), "Duplicate");

            verify(imageRepository).delete(image);
        }

        @Test
        void anotherDoctorDoesNotRemoveAColleaguesImage() throws IOException {
            ImagingStudyImage image = image(null, UUID.randomUUID());

            UUID imageId = image.getId();
            assertThatThrownBy(() -> service.delete(imageId, "Duplicate")).isInstanceOf(ClientSafeAccessDeniedException.class);
            verify(imageRepository, never()).delete(any());
            verify(fileUploadService, never()).deleteStoredFile(anyString(), anyString());
        }

        @Test
        void aSignedReportsImagesAreLocked() throws IOException {
            as("ROLE_RADIOLOGIST");
            ImagingStudyImage onReport = image(report(true, ImagingReportStatus.FINAL), callerId);
            ImagingStudyImage onStudy = image(null, callerId);

            UUID onReportId = onReport.getId();
            assertThatThrownBy(() -> service.delete(onReportId, "Duplicate"))
                .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("imaging.image.locked");
            UUID onStudyId = onStudy.getId();
            assertThatThrownBy(() -> service.delete(onStudyId, "Duplicate"))
                .as("the signed report interpreted the study's images too")
                .isInstanceOf(BusinessException.class).extracting("messageKey").isEqualTo("imaging.image.locked");
            assertThat(service.list(order.getId())).allMatch(ImagingStudyImageDTO::locked)
                .noneMatch(ImagingStudyImageDTO::deletable);
            verify(fileUploadService, never()).deleteStoredFile(anyString(), anyString());
        }
    }

    @Nested
    @DisplayName("QA D2464 / D2466 (r64): withdrawal after signing, caption correction")
    class WithdrawalAndCaption {

        private ImagingReport signedBy(UUID signerUserId) {
            ImagingReport signed = report(true, ImagingReportStatus.FINAL);
            com.example.hms.model.User user = new com.example.hms.model.User();
            user.setId(signerUserId);
            com.example.hms.model.Staff staff = new com.example.hms.model.Staff();
            staff.setUser(user);
            signed.setSignedBy(staff);
            return signed;
        }

        @Test
        void aRadiologistWithdrawsALockedImageWithAReasonAndEveryReaderStopsSeeingIt() throws IOException {
            as("ROLE_RADIOLOGIST");
            ImagingStudyImage wrong = image(signedBy(UUID.randomUUID()), UUID.randomUUID());
            ImagingStudyImage kept = image(null, callerId);

            service.withdraw(wrong.getId(), "  Mauvais patient  ");

            assertThat(wrong.isWithdrawn()).isTrue();
            assertThat(wrong.getWithdrawalReason()).isEqualTo("Mauvais patient");
            assertThat(wrong.getWithdrawnByUserId()).isEqualTo(callerId);
            verify(fileUploadService, never()).deleteStoredFile(anyString(), anyString());
            assertThat(service.list(order.getId())).extracting(ImagingStudyImageDTO::id).containsExactly(kept.getId());
            assertThatThrownBy(() -> service.readContent(wrong.getId())).isInstanceOf(ResourceNotFoundException.class);
            as("ROLE_HOSPITAL_ADMIN");
            assertThat(service.list(order.getId())).extracting(ImagingStudyImageDTO::id).containsExactly(kept.getId());
            AuditEventRequestDTO audit = audits().stream()
                .filter(a -> a.getEventType() == AuditEventType.IMAGING_IMAGE_WITHDRAWN).findFirst().orElseThrow();
            assertThat(audit.getEventDescription()).doesNotContain("Mauvais");
        }

        @Test
        void theSignerOfTheReportWithdrawsAndAnotherDoctorDoesNot() {
            ImagingStudyImage mine = image(signedBy(callerId), UUID.randomUUID());
            ImagingStudyImage theirs = image(signedBy(UUID.randomUUID()), callerId);

            service.withdraw(mine.getId(), "Image floue, refaite");
            assertThat(mine.isWithdrawn()).isTrue();
            assertThatThrownBy(() -> service.withdraw(theirs.getId(), "raison"))
                .isInstanceOf(ClientSafeAccessDeniedException.class);
            assertThat(theirs.isWithdrawn()).isFalse();
        }

        @Test
        void aReasonIsRequiredAndAnUnlockedImageIsRemovedInstead() {
            as("ROLE_RADIOLOGIST");
            ImagingStudyImage locked = image(signedBy(callerId), callerId);
            ImagingStudyImage unlocked = image(report(false, ImagingReportStatus.PRELIMINARY), callerId);

            assertThatThrownBy(() -> service.withdraw(locked.getId(), "   "))
                .isInstanceOf(BusinessException.class).extracting("messageKey")
                .isEqualTo("imaging.image.withdrawReasonRequired");
            assertThatThrownBy(() -> service.withdraw(unlocked.getId(), "raison"))
                .isInstanceOf(BusinessException.class).extracting("messageKey")
                .isEqualTo("imaging.image.withdrawNotLocked");
            assertThat(locked.isWithdrawn()).isFalse();
        }

        @Test
        void anotherHospitalsImageIsMissing() {
            as("ROLE_RADIOLOGIST");
            ImagingStudyImage image = image(signedBy(callerId), callerId);
            anotherHospital();

            assertThatThrownBy(() -> service.withdraw(image.getId(), "raison"))
                .isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> service.updateCaption(image.getId(), "x"))
                .isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        void theUploaderCorrectsTheCaptionEvenAfterSigningAndItIsAudited() {
            ImagingStudyImage image = image(signedBy(UUID.randomUUID()), callerId);

            ImagingStudyImageDTO dto = service.updateCaption(image.getId(), " Coupe longitudinale du rein droit ");

            assertThat(dto.caption()).isEqualTo("Coupe longitudinale du rein droit");
            assertThat(image.getCaptionUpdatedByUserId()).isEqualTo(callerId);
            assertThat(audits()).extracting(AuditEventRequestDTO::getEventType)
                .contains(AuditEventType.IMAGING_IMAGE_CAPTION_UPDATED);
        }

        @Test
        void anotherDoctorDoesNotCorrectAColleaguesCaption() {
            ImagingStudyImage image = image(null, UUID.randomUUID());

            assertThatThrownBy(() -> service.updateCaption(image.getId(), "x"))
                .isInstanceOf(ClientSafeAccessDeniedException.class);
        }
    }

    /** Policy rule 3 (2026-11-20, provisional): the imaging technician and the study's key images. */
    @org.junit.jupiter.api.Nested
    class TheImagingTechnician {

        private static final String TECHNICIAN = "ROLE_IMAGING_TECHNICIAN";

        /** Review of #1243: the role is held at the study's hospital, where it counts. */
        @BeforeEach
        void aTechnicianOfTheStudysHospital() {
            when(roleValidator.hasRole(callerId, hospitalId, "IMAGING_TECHNICIAN")).thenReturn(true);
        }

        @Test
        void aTechnicianOfAnotherHospitalNeitherReadsNorWritesAnImageHere() throws IOException {
            ImagingStudyImage onStudy = image(null, callerId);
            UUID imageId = onStudy.getId();
            when(roleValidator.hasRole(callerId, hospitalId, "IMAGING_TECHNICIAN")).thenReturn(false);
            as(TECHNICIAN, "ROLE_RECEPTIONIST");

            assertThatThrownBy(() -> service.list(order.getId()))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            assertThatThrownBy(() -> service.readContent(imageId))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            assertThatThrownBy(() -> service.upload(order.getId(), null, png(), "face"))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            assertThatThrownBy(() -> service.updateCaption(imageId, "autre"))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            assertThatThrownBy(() -> service.delete(imageId, "Duplicate"))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            verify(fileUploadService, never()).uploadImagingImage(any());
            assertThat(onStudy.getCaption()).isEqualTo("lesion");
        }

        @Test
        void aTechnicianHereWhoIsADoctorElsewhereStillNeverAttachesToAReport() {
            // The token carries the doctor's role from another hospital; here they are a technician.
            ImagingReport draft = report(false, ImagingReportStatus.PRELIMINARY);
            UUID draftId = draft.getId();
            as(TECHNICIAN, "ROLE_DOCTOR");
            // The doctor's role is held at another hospital: not here.
            when(roleValidator.interpretsImaging(callerId, hospitalId)).thenReturn(false);
            when(roleValidator.readsImagingClinically(callerId, hospitalId)).thenReturn(false);

            assertThatThrownBy(() -> service.upload(order.getId(), draftId, png(), "face"))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        }

        @Test
        void attachesToTheStudyAndNeverToAReport() throws IOException {
            as(TECHNICIAN);
            ImagingStudyImageDTO onStudy = service.upload(order.getId(), null, png(), "face");
            assertThat(onStudy.imagingReportId()).isNull();

            ImagingReport draft = report(false, ImagingReportStatus.PRELIMINARY);
            UUID draftId = draft.getId();
            assertThatThrownBy(() -> service.upload(order.getId(), draftId, png(), "face"))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        }

        @Test
        void seesTheStudysImagesBeforeAnyRelease_whateverAdminRoleTheyAlsoHold() {
            image(null, callerId);
            as(TECHNICIAN);
            assertThat(service.list(order.getId())).hasSize(1);
            as(TECHNICIAN, "ROLE_HOSPITAL_ADMIN");
            assertThat(service.list(order.getId())).hasSize(1);
        }

        @Test
        void neverReadsADraftReportsAttachment_norAReleasedOneOfAnExamSomebodyElsePerformed() {
            // Rex review of #1243 (P1): the technician's reach must not open a report's attachments.
            ImagingStudyImage onStudy = image(null, UUID.randomUUID());
            ImagingStudyImage onDraft = image(report(false, ImagingReportStatus.PRELIMINARY), UUID.randomUUID());
            ImagingStudyImage onFinal = image(report(true, ImagingReportStatus.FINAL), UUID.randomUUID());
            UUID draftImageId = onDraft.getId();
            UUID finalImageId = onFinal.getId();
            as(TECHNICIAN);

            // An exam somebody else performed: the study's own images only.
            order.setPerformedByUserId(UUID.randomUUID());
            assertThat(service.list(order.getId())).extracting(ImagingStudyImageDTO::id)
                .containsExactly(onStudy.getId());
            assertThatThrownBy(() -> service.readContent(draftImageId)).isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> service.readContent(finalImageId)).isInstanceOf(ResourceNotFoundException.class);
            assertThat(service.readContent(onStudy.getId()).imageId()).isEqualTo(onStudy.getId());

            // Their own exam: the released report's image too, never the draft's.
            order.setPerformedByUserId(callerId);
            assertThat(service.list(order.getId())).extracting(ImagingStudyImageDTO::id)
                .containsExactly(onStudy.getId(), onFinal.getId());
            assertThatThrownBy(() -> service.readContent(draftImageId)).isInstanceOf(ResourceNotFoundException.class);
            assertThat(service.readContent(finalImageId).imageId()).isEqualTo(finalImageId);

            // Beside an administrative role: any released report's image, still no draft's.
            order.setPerformedByUserId(UUID.randomUUID());
            as(TECHNICIAN, "ROLE_HOSPITAL_ADMIN");
            assertThat(service.list(order.getId())).extracting(ImagingStudyImageDTO::id)
                .containsExactly(onStudy.getId(), onFinal.getId());
            assertThatThrownBy(() -> service.readContent(draftImageId)).isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        void readsWhatBecameOfAStudysImage_andOfAReportsOnlyWhereTheyReadTheReport() {
            ImagingStudyImage onStudy = image(null, callerId);
            onStudy.setWithdrawnAt(LocalDateTime.now());
            onStudy.setWithdrawalReason("mauvaise incidence");
            ImagingStudyImage onFinal = image(report(true, ImagingReportStatus.FINAL), UUID.randomUUID());
            onFinal.setWithdrawnAt(LocalDateTime.now());
            onFinal.setWithdrawalReason("mauvais patient");
            as(TECHNICIAN);

            order.setPerformedByUserId(UUID.randomUUID());
            assertThat(service.withdrawn(order.getId())).hasSize(1);
            order.setPerformedByUserId(callerId);
            assertThat(service.withdrawn(order.getId())).hasSize(2);
        }

        @Test
        void correctsTheirCaptionAndRemovesTheirImageUntilTheSignature_thenNeither() {
            ImagingStudyImage own = image(null, callerId);
            as(TECHNICIAN);
            assertThat(service.list(order.getId()).get(0).captionEditable()).isTrue();
            assertThat(service.list(order.getId()).get(0).deletable()).isTrue();
            UUID ownId = own.getId();
            service.updateCaption(ownId, "profil");
            assertThat(own.getCaption()).isEqualTo("profil");
            // The fixture's save answer re-ids what it saves: keep the id the lookups are stubbed on.
            own.setId(ownId);

            // A signed report locks the study's images: the caption is the signed record's now.
            report(true, ImagingReportStatus.FINAL);
            ImagingStudyImageDTO locked = service.list(order.getId()).get(0);
            assertThat(locked.captionEditable()).isFalse();
            assertThat(locked.deletable()).isFalse();
            assertThat(locked.withdrawable()).isFalse();
            assertThatThrownBy(() -> service.updateCaption(ownId, "autre"))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            assertThat(own.getCaption()).isEqualTo("profil");
            assertThatThrownBy(() -> service.delete(ownId, "Duplicate")).isInstanceOf(BusinessException.class)
                .isNotInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
            // Withdrawing after the signature is a radiologist's or the signer's.
            assertThatThrownBy(() -> service.withdraw(ownId, "mauvaise image"))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            assertThat(own.isWithdrawn()).isFalse();
        }

        @Test
        void d2915_aTechnicianHereUnderTheRadiologistRoleOfAnotherHospitalIsNoRadiologistHere() throws IOException {
            ImagingStudyImage colleagues = image(null, UUID.randomUUID());
            ImagingReport draft = report(false, ImagingReportStatus.PRELIMINARY);
            ImagingStudyImage onDraft = image(draft, UUID.randomUUID());
            UUID draftId = draft.getId();
            // The token names the radiologist role only (picked at login); it is held at another hospital.
            as("ROLE_RADIOLOGIST");
            when(roleValidator.interpretsImaging(callerId, hospitalId)).thenReturn(false);
            when(roleValidator.readsImagingClinically(callerId, hospitalId)).thenReturn(false);
            when(roleValidator.hasRole(callerId, hospitalId, "RADIOLOGIST")).thenReturn(false);

            // Not the department's radiologist here: a colleague's image is not theirs to remove or caption.
            assertThatThrownBy(() -> service.delete(colleagues.getId(), "Duplicate")).isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            assertThatThrownBy(() -> service.updateCaption(colleagues.getId(), "x")).isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            // A technician adds nothing to a report and reads no draft's attachment.
            assertThatThrownBy(() -> service.upload(order.getId(), draftId, png(), "face")).isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            assertThat(service.list(order.getId())).extracting(ImagingStudyImageDTO::id)
                .containsExactly(colleagues.getId()).doesNotContain(onDraft.getId());
            // After the signature, the signed record is not theirs to change.
            report(true, ImagingReportStatus.FINAL);
            assertThatThrownBy(() -> service.withdraw(colleagues.getId(), "mauvais patient")).isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            assertThat(colleagues.isWithdrawn()).isFalse();
            verify(imageRepository, never()).delete(any());

            // The technician's own work still goes through: an image on the study.
            reports.clear();
            assertThat(service.upload(order.getId(), null, png(), "face")).isNotNull();
        }

        @Test
        void review1251_aHospitalAdminOfAnotherHospitalSeesNoImageHere_andTheAdminOfThisOneSeesTheReleasedOnes() {
            ImagingStudyImage onStudy = image(null, UUID.randomUUID());
            UUID imageId = onStudy.getId();
            report(true, ImagingReportStatus.FINAL);
            // A hospital admin at B, a receptionist here; the admin role was picked at login.
            when(roleValidator.hasRole(callerId, hospitalId, "IMAGING_TECHNICIAN")).thenReturn(false);
            as("ROLE_HOSPITAL_ADMIN");
            when(roleValidator.administersImagingReads(callerId, hospitalId)).thenReturn(false);

            assertThatThrownBy(() -> service.list(order.getId())).isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            assertThatThrownBy(() -> service.readContent(imageId)).isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            assertThatThrownBy(() -> service.withdrawn(order.getId())).isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);

            when(roleValidator.administersImagingReads(callerId, hospitalId)).thenReturn(true);
            assertThat(service.list(order.getId())).extracting(ImagingStudyImageDTO::id).containsExactly(imageId);
        }

        @Test
        void d2915_whereTheRadiologistsRoleIsHeldTheDepartmentsDecisionsAreTheirs() {
            ImagingStudyImage colleagues = image(null, UUID.randomUUID());
            ImagingStudyImage toWithdraw = image(null, UUID.randomUUID());
            UUID withdrawId = toWithdraw.getId();
            // Whichever role the token names: a radiologist of the study's hospital.
            as(TECHNICIAN);
            when(roleValidator.interpretsImaging(callerId, hospitalId)).thenReturn(true);
            when(roleValidator.readsImagingClinically(callerId, hospitalId)).thenReturn(true);
            when(roleValidator.hasRole(callerId, hospitalId, "RADIOLOGIST")).thenReturn(true);

            service.updateCaption(colleagues.getId(), "corrigée");
            assertThat(colleagues.getCaption()).isEqualTo("corrigée");
            report(true, ImagingReportStatus.FINAL);
            service.withdraw(withdrawId, "mauvais patient");
            assertThat(toWithdraw.isWithdrawn()).isTrue();
        }

        @Test
        void aDoctorWhoIsAlsoATechnicianKeepsTheUploadersCaptionAfterSigning() {
            ImagingStudyImage own = image(null, callerId);
            report(true, ImagingReportStatus.FINAL);
            as(TECHNICIAN, "ROLE_DOCTOR");
            // A doctor at this hospital too: the wider role is held here.
            when(roleValidator.interpretsImaging(callerId, hospitalId)).thenReturn(true);
            service.updateCaption(own.getId(), "corrigée");
            assertThat(own.getCaption()).isEqualTo("corrigée");
        }
    }

    /**
     * QA R116-P5-01: the chart of hospital B listed hospital A's study (report and image count) while
     * its key images answered 404. B's care team reads A's RELEASED images, read-only, on the
     * patient's sharing rules, and every read is accounted; a closed sharing or a write is refused.
     */
    @Nested
    class ReadAcrossHospitals {

        private final com.example.hms.service.recordaccess.RecordAccessPolicy policy =
            org.mockito.Mockito.mock(com.example.hms.service.recordaccess.RecordAccessPolicy.class);
        private final com.example.hms.service.recordaccess.CrossHospitalReachRecorder recorder =
            org.mockito.Mockito.mock(com.example.hms.service.recordaccess.CrossHospitalReachRecorder.class);
        private final UUID hereId = UUID.randomUUID();

        @BeforeEach
        void readerAtAnotherHospital() {
            service.setRecordAccessPolicy(policy);
            service.setReachRecorder(recorder);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hereId);
            // The scoped finder answers for the acting hospital only.
            when(orderRepository.findById(order.getId())).thenReturn(Optional.empty());
            when(orderRepository.findByIdUnscoped(order.getId())).thenReturn(Optional.of(order));
            when(policy.withheldVisits(any(), any(), any())).thenReturn(List.of());
        }

        private void sharing(boolean open) {
            when(policy.readableHospitalIds(callerId, patient.getId(), hereId))
                .thenReturn(open ? java.util.Set.of(hereId, hospitalId) : java.util.Set.of(hereId));
        }

        @Test
        void theCareTeamOfAnotherHospitalReadsTheReleasedImagesReadOnlyAndIsAccounted() {
            sharing(true);
            report(true, ImagingReportStatus.FINAL);
            ImagingStudyImage onStudy = image(null, UUID.randomUUID());
            ImagingReport draft = report(false, ImagingReportStatus.PRELIMINARY);
            image(draft, UUID.randomUUID());

            List<com.example.hms.payload.dto.imaging.ImagingStudyImageDTO> listed = service.list(order.getId());

            assertThat(listed).singleElement().satisfies(dto -> {
                assertThat(dto.id()).isEqualTo(onStudy.getId());
                assertThat(dto.uploadedByUserId()).isNull();
                assertThat(dto.deletable()).isFalse();
                assertThat(dto.captionEditable()).isFalse();
                assertThat(dto.withdrawable()).isFalse();
            });
            assertThat(service.readContent(onStudy.getId()).imageId()).isEqualTo(onStudy.getId());
            verify(recorder, org.mockito.Mockito.atLeast(2)).recordReach(eq(patient.getId()), eq(hereId),
                eq(callerId), org.mockito.ArgumentMatchers.isNull(), any(), anyString());
        }

        @Test
        void aClosedSharingAnswersAsAMissingStudy() {
            sharing(false);
            report(true, ImagingReportStatus.FINAL);
            ImagingStudyImage onStudy = image(null, UUID.randomUUID());

            assertThatThrownBy(() -> service.list(order.getId())).isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> service.readContent(onStudy.getId())).isInstanceOf(ResourceNotFoundException.class);
            verify(recorder, never()).recordReach(any(), any(), any(), any(), any(), anyString());
        }

        @Test
        void anAdministratorOfAnotherHospitalNeverReadsAcross() {
            sharing(true);
            as("ROLE_HOSPITAL_ADMIN");
            report(true, ImagingReportStatus.FINAL);
            image(null, UUID.randomUUID());

            assertThatThrownBy(() -> service.list(order.getId())).isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        void readingAcrossIsNeverWritingAcross() throws IOException {
            sharing(true);
            report(true, ImagingReportStatus.FINAL);
            ImagingStudyImage onStudy = image(null, callerId);
            UUID imageId = onStudy.getId();

            assertThatThrownBy(() -> service.upload(order.getId(), null, png(), "face"))
                .isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> service.updateCaption(imageId, "autre"))
                .isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> service.delete(imageId, "Duplicate")).isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> service.withdraw(imageId, "erreur")).isInstanceOf(ResourceNotFoundException.class);
            verify(fileUploadService, never()).uploadImagingImage(any());
        }
    }
}
