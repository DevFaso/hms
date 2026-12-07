package com.example.hms.service;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.enums.ImagingReportStatus;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.AppointmentMapper;
import com.example.hms.mapper.ImagingOrderMapper;
import com.example.hms.mapper.ImagingReportMapper;
import com.example.hms.mapper.UltrasoundMapper;
import com.example.hms.model.Appointment;
import com.example.hms.model.Hospital;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.ImagingReport;
import com.example.hms.model.Patient;
import com.example.hms.model.ProcedureOrder;
import com.example.hms.model.UltrasoundOrder;
import com.example.hms.model.UltrasoundReport;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.payload.dto.imaging.ImagingReportResponseDTO;
import com.example.hms.payload.dto.ultrasound.UltrasoundOrderResponseDTO;
import com.example.hms.payload.dto.ultrasound.UltrasoundReportResponseDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.ConsultationRepository;
import com.example.hms.repository.ImagingOrderRepository;
import com.example.hms.repository.ImagingReportRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.ProcedureOrderRepository;
import com.example.hms.repository.UltrasoundOrderRepository;
import com.example.hms.repository.UltrasoundReportRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.CustomUserDetails;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScopeTestSupport;
import com.example.hms.service.impl.ConsultationServiceImpl;
import com.example.hms.service.impl.ImagingOrderServiceImpl;
import com.example.hms.service.impl.ImagingReportServiceImpl;
import com.example.hms.service.impl.ProcedureOrderServiceImpl;
import com.example.hms.service.impl.UltrasoundServiceImpl;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A patient reads only their own rows on every read that takes a patient id,
 * or the id of a row a patient owns, and admits {@code ROLE_PATIENT}.
 *
 * <p>For each read: the patient reads their own; another patient's id answers
 * exactly as an unknown one does — the same exception, key and message on a
 * by-id read, an empty list on a list read — and before any hospital lookup
 * that could answer differently; staff read another patient's rows as before.
 * Every service here runs with the REAL {@link PatientSubjectReadGuard} over a
 * real {@link ControllerAuthUtils}, so the Keycloak case resolves the caller
 * from the {@code appUserId} claim exactly as production does.
 */
@DisplayName("Reads by patient id: a patient reads only their own")
class PatientSubjectReadOwnershipTest {

    private final UUID callerUserId = UUID.randomUUID();
    private final UUID ownPatientId = UUID.randomUUID();
    private final UUID otherPatientId = UUID.randomUUID();
    private final UUID unknownPatientId = UUID.randomUUID();

    /** The guard's own view of the patient table: the caller is linked to one row. */
    private final PatientRepository guardPatients = mock(PatientRepository.class);

    private PatientSubjectReadGuard realGuard() {
        return new PatientSubjectReadGuard(
            new ControllerAuthUtils(ActingScopeTestSupport.resolver()), guardPatients);
    }

    @BeforeEach
    void linkTheCallerToTheirRow() {
        when(guardPatients.existsByIdAndUserId(ownPatientId, callerUserId)).thenReturn(true);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        HospitalContextHolder.clear();
    }

    private void passwordLogin(String... roles) {
        var authorities = Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList();
        var principal = new CustomUserDetails(callerUserId, "caller", "pw", true, authorities);
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(principal, null, authorities));
    }

    /** A Keycloak principal: the HMS user id travels in {@code appUserId}, not the subject. */
    private void keycloakLogin(String... roles) {
        var authorities = Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList();
        Jwt jwt = Jwt.withTokenValue("t")
            .header("alg", "RS256")
            .claim("sub", "keycloak-subject")
            .claim("appUserId", callerUserId.toString())
            .build();
        ActingScopeTestSupport.signInLinked(new JwtAuthenticationToken(jwt, authorities), callerUserId);
    }

    private static Patient patient(UUID id) {
        Patient p = new Patient();
        p.setId(id);
        return p;
    }

    private static Hospital hospital(UUID id) {
        Hospital h = new Hospital();
        h.setId(id);
        return h;
    }

    /** Refusing a real id must be indistinguishable from an unknown one: same type, key, args and message. */
    private static void assertSameNotFound(Executable refused, Executable missing) {
        ResourceNotFoundException a = catchThrowableOfType(refused::execute, ResourceNotFoundException.class);
        ResourceNotFoundException b = catchThrowableOfType(missing::execute, ResourceNotFoundException.class);
        assertThat(a).as("the refused id must answer 404").isNotNull();
        assertThat(b).as("the unknown id must answer 404").isNotNull();
        assertThat(a.getMessageKey()).isEqualTo(b.getMessageKey());
        assertThat(a.getArgs()).isEqualTo(b.getArgs());
        assertThat(a.getMessage()).isEqualTo(b.getMessage());
    }

    // ── GET /consultations/patient/{patientId} ─────────────────────────────

    @Nested
    @ExtendWith(MockitoExtension.class)
    @MockitoSettings(strictness = Strictness.LENIENT)
    @DisplayName("GET /consultations/patient/{patientId}")
    class Consultations {
        @Mock
        private com.example.hms.service.support.PatientRegistrationGuard patientRegistrationGuard;

        @Mock private ConsultationRepository consultationRepository;
        @Mock private RoleValidator roleValidator;
        @Spy private PatientSubjectReadGuard subjectReadGuard = realGuard();
        @InjectMocks private ConsultationServiceImpl service;

        @Test
        @DisplayName("a patient reads their own")
        void patientReadsOwn() {
            passwordLogin("ROLE_PATIENT");
            when(consultationRepository.findByPatient_IdOrderByRequestedAtDesc(ownPatientId)).thenReturn(List.of());

            assertThat(service.getConsultationsForPatient(ownPatientId)).isEmpty();
            verify(consultationRepository).findByPatient_IdOrderByRequestedAtDesc(ownPatientId);
        }

        @Test
        @DisplayName("another patient's id answers as an unknown one: empty, before any lookup")
        void foreignAnswersAsUnknown() {
            passwordLogin("ROLE_PATIENT");

            assertThat(service.getConsultationsForPatient(otherPatientId))
                .isEqualTo(service.getConsultationsForPatient(unknownPatientId))
                .isEmpty();
            verifyNoInteractions(consultationRepository, roleValidator);
        }

        @Test
        @DisplayName("over Keycloak the patient is resolved from appUserId: own yes, another's no")
        void keycloakPatient() {
            keycloakLogin("ROLE_PATIENT");

            service.getConsultationsForPatient(ownPatientId);
            verify(consultationRepository).findByPatient_IdOrderByRequestedAtDesc(ownPatientId);
            assertThat(service.getConsultationsForPatient(otherPatientId)).isEmpty();
            verify(consultationRepository, never()).findByPatient_IdOrderByRequestedAtDesc(otherPatientId);
        }

        @Test
        @DisplayName("staff read another patient's, as before — also a nurse who is a patient")
        void staffUnchanged() {
            passwordLogin("ROLE_NURSE", "ROLE_PATIENT");

            service.getConsultationsForPatient(otherPatientId);
            verify(consultationRepository).findByPatient_IdOrderByRequestedAtDesc(otherPatientId);
        }
    }

    // ── GET /imaging/orders/patient/{patientId} ────────────────────────────

    @Nested
    @ExtendWith(MockitoExtension.class)
    @MockitoSettings(strictness = Strictness.LENIENT)
    @DisplayName("GET /imaging/orders/patient/{patientId}")
    class ImagingOrders {
        @Mock private ImagingOrderRepository imagingOrderRepository;
        @Mock private ImagingOrderMapper imagingOrderMapper;
    @Mock private com.example.hms.service.imaging.ImagingStudyImageService imagingStudyImageService;
        @Mock private RoleValidator roleValidator;
        @Spy private PatientSubjectReadGuard subjectReadGuard = realGuard();
        @InjectMocks private ImagingOrderServiceImpl service;

        @Test
        @DisplayName("a patient reads their own")
        void patientReadsOwn() {
            passwordLogin("ROLE_PATIENT");
            when(imagingOrderRepository.findByPatient_IdOrderByOrderedAtDesc(ownPatientId)).thenReturn(List.of());

            assertThat(service.getOrdersByPatient(ownPatientId, null)).isEmpty();
            verify(imagingOrderRepository).findByPatient_IdOrderByOrderedAtDesc(ownPatientId);
        }

        @Test
        @DisplayName("another patient's id answers as an unknown one: empty, before any lookup")
        void foreignAnswersAsUnknown() {
            passwordLogin("ROLE_PATIENT");

            assertThat(service.getOrdersByPatient(otherPatientId, null))
                .isEqualTo(service.getOrdersByPatient(unknownPatientId, null))
                .isEmpty();
            verifyNoInteractions(imagingOrderRepository, roleValidator);
        }

        @Test
        @DisplayName("staff read another patient's, as before")
        void staffUnchanged() {
            passwordLogin("ROLE_RADIOLOGIST");

            service.getOrdersByPatient(otherPatientId, null);
            verify(imagingOrderRepository).findByPatient_IdOrderByOrderedAtDesc(otherPatientId);
        }

        private com.example.hms.payload.dto.imaging.ImagingOrderResponseDTO withStaffNotes() {
            return com.example.hms.payload.dto.imaging.ImagingOrderResponseDTO.builder()
                .id(UUID.randomUUID()).studyType("CT abdomen").bodyRegion("Abdomen")
                .scheduledDate(java.time.LocalDate.now()).scheduledTime("09:00").appointmentLocation("Salle 2")
                .workflowNotes("appeler le radiologue").duplicateOverrideNote("vu la semaine passée")
                .authorizationNumber("PA-1").contrastAllergyDetails("urticaire").cancellationReason("doublon")
                .sedationNotes("midazolam").build();
        }

        @Test
        @DisplayName("QA D1960: the patient reads the study and the appointment, never the care team's working notes")
        void thePatientReadsThePatientsCopy() {
            passwordLogin("ROLE_PATIENT");
            ImagingOrder own = new ImagingOrder();
            when(imagingOrderRepository.findByPatient_IdOrderByOrderedAtDesc(ownPatientId)).thenReturn(List.of(own));
            when(imagingOrderMapper.toResponseDTO(own)).thenReturn(withStaffNotes());

            assertThat(service.getOrdersByPatient(ownPatientId, null)).singleElement().satisfies(o -> {
                assertThat(o.getStudyType()).isEqualTo("CT abdomen");
                assertThat(o.getAppointmentLocation()).isEqualTo("Salle 2");
                assertThat(o.getWorkflowNotes()).isNull();
                assertThat(o.getDuplicateOverrideNote()).isNull();
                assertThat(o.getAuthorizationNumber()).isNull();
                assertThat(o.getContrastAllergyDetails()).isNull();
                assertThat(o.getCancellationReason()).isNull();
                assertThat(o.getSedationNotes()).isNull();
            });
        }

        @Test
        @DisplayName("QA D1960: staff keep the working notes")
        void staffKeepTheWorkingNotes() {
            passwordLogin("ROLE_RADIOLOGIST");
            ImagingOrder theirs = new ImagingOrder();
            when(imagingOrderRepository.findByPatient_IdOrderByOrderedAtDesc(otherPatientId)).thenReturn(List.of(theirs));
            when(imagingOrderMapper.toResponseDTO(theirs)).thenReturn(withStaffNotes());

            assertThat(service.getOrdersByPatient(otherPatientId, null)).singleElement()
                .satisfies(o -> assertThat(o.getWorkflowNotes()).isEqualTo("appeler le radiologue"));
        }
    }

    // ── GET /imaging/results/{reportId} and /imaging/results/order/{orderId} ─

    @Nested
    @ExtendWith(MockitoExtension.class)
    @MockitoSettings(strictness = Strictness.LENIENT)
    @DisplayName("GET /imaging/results/{reportId} and /order/{orderId}")
    class ImagingReports {
        @Mock private ImagingReportRepository imagingReportRepository;
        @Mock private ImagingOrderRepository imagingOrderRepository;
        @Mock private ImagingReportMapper imagingReportMapper;
        @Mock private RoleValidator roleValidator;
        @Spy private PatientSubjectReadGuard subjectReadGuard = realGuard();
        @InjectMocks private ImagingReportServiceImpl service;

        private final UUID reportId = UUID.randomUUID();
        private final UUID orderId = UUID.randomUUID();
        private final ImagingReportResponseDTO dto = ImagingReportResponseDTO.builder().id(UUID.randomUUID())
            .impression("Pas d'anomalie").lockReason("relecture en cours")
            .statusHistory(List.of(new com.example.hms.payload.dto.imaging.ImagingReportStatusDTO())).build();

        private ImagingOrder orderFor(UUID patientId) {
            ImagingOrder order = new ImagingOrder();
            order.setId(orderId);
            order.setPatient(patient(patientId));
            order.setHospital(hospital(UUID.randomUUID()));
            return order;
        }

        /** A report for that patient's order, as the sign ceremony leaves it or not. */
        private ImagingReport reportFor(UUID patientId, ImagingReportStatus status, boolean signed) {
            ImagingReport report = new ImagingReport();
            report.setId(reportId);
            report.setImagingOrder(orderFor(patientId));
            report.setHospital(report.getImagingOrder().getHospital());
            report.setReportStatus(status);
            report.setSignedAt(signed ? LocalDateTime.now() : null);
            return report;
        }

        private void stub(ImagingReport report) {
            when(imagingReportRepository.findById(reportId)).thenReturn(Optional.of(report));
            when(imagingOrderRepository.findById(orderId)).thenReturn(Optional.of(report.getImagingOrder()));
            when(imagingReportRepository.findFirstByImagingOrder_IdAndLatestVersionIsTrue(orderId))
                .thenReturn(Optional.of(report));
            when(imagingReportMapper.toResponseDTO(report)).thenReturn(dto);
        }

        private void stubNothing() {
            when(imagingReportRepository.findById(reportId)).thenReturn(Optional.empty());
            when(imagingOrderRepository.findById(orderId)).thenReturn(Optional.empty());
        }

        @Test
        @DisplayName("a patient reads their own signed report, by id and by order")
        void patientReadsOwnSignedReport() {
            passwordLogin("ROLE_PATIENT");
            stub(reportFor(ownPatientId, ImagingReportStatus.FINAL, true));

            // QA D1960: the patient's copy, rebuilt from the patient's fields.
            assertThat(service.getReport(reportId)).isNotSameAs(dto).extracting("id", "impression", "lockReason")
                .containsExactly(dto.getId(), "Pas d'anomalie", null);
            assertThat(service.getLatestReportForOrder(orderId)).isNotSameAs(dto)
                .satisfies(r -> assertThat(r.getStatusHistory()).isNull());
        }

        @Test
        @DisplayName("their own DRAFT report answers as a missing one, by id and by order (clinical safety)")
        void ownUnsignedReportAnswersAsMissing() {
            passwordLogin("ROLE_PATIENT");
            stub(reportFor(ownPatientId, ImagingReportStatus.DRAFT, false));
            ResourceNotFoundException byId = catchThrowableOfType(() -> service.getReport(reportId),
                ResourceNotFoundException.class);
            ResourceNotFoundException byOrder = catchThrowableOfType(() -> service.getLatestReportForOrder(orderId),
                ResourceNotFoundException.class);
            // By order, the answer is the order's own "no report yet" one.
            when(imagingReportRepository.findFirstByImagingOrder_IdAndLatestVersionIsTrue(orderId))
                .thenReturn(Optional.empty());
            when(imagingReportRepository.findTopByImagingOrder_IdOrderByReportVersionDesc(orderId))
                .thenReturn(Optional.empty());
            ResourceNotFoundException noReport = catchThrowableOfType(() -> service.getLatestReportForOrder(orderId),
                ResourceNotFoundException.class);
            stubNothing();

            assertSameNotFound(() -> { throw byId; }, () -> service.getReport(reportId));
            assertSameNotFound(() -> { throw byOrder; }, () -> { throw noReport; });
            verifyNoInteractions(imagingReportMapper);
        }

        @Test
        @DisplayName("their own PRELIMINARY, or a signed report later CANCELLED, is not theirs to read either")
        void preliminaryAndVoidedAreNotReleased() {
            passwordLogin("ROLE_PATIENT");
            stub(reportFor(ownPatientId, ImagingReportStatus.PRELIMINARY, false));
            assertThat(catchThrowableOfType(() -> service.getReport(reportId), ResourceNotFoundException.class))
                .isNotNull();
            stub(reportFor(ownPatientId, ImagingReportStatus.CANCELLED, true));
            assertThat(catchThrowableOfType(() -> service.getReport(reportId), ResourceNotFoundException.class))
                .isNotNull();
        }

        @Test
        @DisplayName("another patient's report answers as a missing id, before the hospital check")
        void foreignReportAnswersAsMissing() {
            passwordLogin("ROLE_PATIENT");
            stub(reportFor(otherPatientId, ImagingReportStatus.FINAL, true));
            ResourceNotFoundException first = catchThrowableOfType(() -> service.getReport(reportId),
                ResourceNotFoundException.class);
            stubNothing();

            assertSameNotFound(() -> { throw first; }, () -> service.getReport(reportId));
            verifyNoInteractions(roleValidator, imagingReportMapper);
        }

        @Test
        @DisplayName("another patient's order answers as a missing order, before the hospital check")
        void foreignOrderAnswersAsMissing() {
            passwordLogin("ROLE_PATIENT");
            stub(reportFor(otherPatientId, ImagingReportStatus.FINAL, true));
            ResourceNotFoundException first = catchThrowableOfType(() -> service.getLatestReportForOrder(orderId),
                ResourceNotFoundException.class);
            stubNothing();

            assertSameNotFound(() -> { throw first; }, () -> service.getLatestReportForOrder(orderId));
            verifyNoInteractions(roleValidator, imagingReportMapper);
        }

        @Test
        @DisplayName("staff read another patient's report in any status, as before")
        void staffUnchanged() {
            passwordLogin("ROLE_DOCTOR");
            // A doctor of the report's hospital (QA D2915: the role counts where it is held).
            com.example.hms.testsupport.ImagingRolesHeld.whereverTheTokenNamesThem(roleValidator);
            stub(reportFor(otherPatientId, ImagingReportStatus.DRAFT, false));

            assertThat(service.getReport(reportId)).isSameAs(dto);
            assertThat(service.getLatestReportForOrder(orderId)).isSameAs(dto);
        }
    }

    // ── GET /procedure-orders/{orderId} and /procedure-orders/patient/{patientId} ─

    @Nested
    @ExtendWith(MockitoExtension.class)
    @MockitoSettings(strictness = Strictness.LENIENT)
    @DisplayName("GET /procedure-orders/{orderId} and /patient/{patientId}")
    class ProcedureOrders {
        @Mock private ProcedureOrderRepository procedureOrderRepository;
        @Mock private RoleValidator roleValidator;
        @Spy private PatientSubjectReadGuard subjectReadGuard = realGuard();
        @InjectMocks private ProcedureOrderServiceImpl service;

        private final UUID orderId = UUID.randomUUID();

        private ProcedureOrder orderFor(UUID patientId) {
            ProcedureOrder order = new ProcedureOrder();
            order.setId(orderId);
            order.setPatient(patient(patientId));
            return order;
        }

        @Test
        @DisplayName("a patient reads their own order and list")
        void patientReadsOwn() {
            passwordLogin("ROLE_PATIENT");
            when(procedureOrderRepository.findById(orderId)).thenReturn(Optional.of(orderFor(ownPatientId)));
            when(procedureOrderRepository.findByPatient_IdOrderByOrderedAtDesc(ownPatientId)).thenReturn(List.of());

            assertThat(service.getProcedureOrder(orderId).getId()).isEqualTo(orderId);
            assertThat(service.getProcedureOrdersForPatient(ownPatientId)).isEmpty();
            verify(procedureOrderRepository).findByPatient_IdOrderByOrderedAtDesc(ownPatientId);
        }

        @Test
        @DisplayName("QA D1960: the patient's copy leaves out the clinical notes and why it was cancelled; staff keep them")
        void thePatientReadsThePatientsCopy() {
            ProcedureOrder own = orderFor(ownPatientId);
            own.setProcedureName("Biopsie");
            own.setClinicalNotes("note clinique");
            own.setCancellationReason("raison interne");
            when(procedureOrderRepository.findById(orderId)).thenReturn(Optional.of(own));
            when(procedureOrderRepository.findByPatient_IdOrderByOrderedAtDesc(ownPatientId)).thenReturn(List.of(own));

            passwordLogin("ROLE_PATIENT");
            assertThat(service.getProcedureOrder(orderId)).extracting("procedureName", "clinicalNotes", "cancellationReason")
                .containsExactly("Biopsie", null, null);
            assertThat(service.getProcedureOrdersForPatient(ownPatientId)).singleElement()
                .extracting("clinicalNotes", "cancellationReason").containsExactly(null, null);

            passwordLogin("ROLE_NURSE");
            assertThat(service.getProcedureOrder(orderId).getClinicalNotes()).isEqualTo("note clinique");
        }

        @Test
        @DisplayName("another patient's order answers as a missing id, before the hospital check")
        void foreignOrderAnswersAsMissing() {
            passwordLogin("ROLE_PATIENT");
            when(procedureOrderRepository.findById(orderId)).thenReturn(Optional.of(orderFor(otherPatientId)));
            ResourceNotFoundException first = catchThrowableOfType(() -> service.getProcedureOrder(orderId), ResourceNotFoundException.class);
            when(procedureOrderRepository.findById(orderId)).thenReturn(Optional.empty());

            assertSameNotFound(() -> { throw first; }, () -> service.getProcedureOrder(orderId));
            verifyNoInteractions(roleValidator);
        }

        @Test
        @DisplayName("another patient's list answers as an unknown id: empty, before any lookup")
        void foreignListAnswersAsUnknown() {
            passwordLogin("ROLE_PATIENT");

            assertThat(service.getProcedureOrdersForPatient(otherPatientId))
                .isEqualTo(service.getProcedureOrdersForPatient(unknownPatientId))
                .isEmpty();
            verifyNoInteractions(procedureOrderRepository, roleValidator);
        }

        @Test
        @DisplayName("staff read another patient's, as before")
        void staffUnchanged() {
            passwordLogin("ROLE_NURSE");
            when(procedureOrderRepository.findById(orderId)).thenReturn(Optional.of(orderFor(otherPatientId)));

            assertThat(service.getProcedureOrder(orderId).getId()).isEqualTo(orderId);
            service.getProcedureOrdersForPatient(otherPatientId);
            verify(procedureOrderRepository).findByPatient_IdOrderByOrderedAtDesc(otherPatientId);
        }
    }

    // ── GET /ultrasound/orders/..., /ultrasound/reports/... ─────────────────

    @Nested
    @ExtendWith(MockitoExtension.class)
    @MockitoSettings(strictness = Strictness.LENIENT)
    @DisplayName("GET /ultrasound/orders/{orderId}, /orders/patient/{patientId}, /reports/{reportId}, /reports/order/{orderId}")
    class Ultrasound {
        @Mock private UltrasoundOrderRepository orderRepository;
        @Mock private UltrasoundReportRepository reportRepository;
        @Mock private UltrasoundMapper ultrasoundMapper;
        @Mock private RoleValidator roleValidator;
        @Spy private PatientSubjectReadGuard subjectReadGuard = realGuard();
        @InjectMocks private UltrasoundServiceImpl service;

        private final UUID orderId = UUID.randomUUID();
        private final UUID reportId = UUID.randomUUID();
        private final Hospital hospitalA = hospital(UUID.randomUUID());
        private final Hospital hospitalB = hospital(UUID.randomUUID());

        private UltrasoundOrder orderFor(UUID patientId, Hospital at) {
            UltrasoundOrder order = new UltrasoundOrder();
            order.setId(orderId);
            order.setPatient(patient(patientId));
            order.setHospital(at);
            return order;
        }

        /** A report, released to the patient (reviewed and communicated) or not. */
        private UltrasoundReport reportFor(UltrasoundOrder order, boolean released) {
            UltrasoundReport report = new UltrasoundReport();
            report.setId(reportId);
            report.setUltrasoundOrder(order);
            report.setHospital(order.getHospital());
            report.setReportReviewedByProvider(released);
            report.setPatientNotifiedAt(released ? LocalDateTime.now() : null);
            order.setReport(report);
            return report;
        }

        private void stubRows(UUID patientId, Hospital at, boolean released) {
            UltrasoundOrder order = orderFor(patientId, at);
            UltrasoundReport report = reportFor(order, released);
            when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
            when(orderRepository.findAllByPatientId(patientId)).thenReturn(List.of(order));
            when(reportRepository.findById(reportId)).thenReturn(Optional.of(report));
            when(reportRepository.findByUltrasoundOrderId(orderId)).thenReturn(Optional.of(report));
            when(ultrasoundMapper.toOrderResponseDTO(any())).thenAnswer(inv -> UltrasoundOrderResponseDTO.builder()
                .id(orderId).highRiskNotes("surveillance rapprochée").cancellationReason("raison interne")
                .report(UltrasoundReportResponseDTO.builder().id(reportId).providerReviewNotes("à revoir").build())
                .build());
            when(ultrasoundMapper.toReportResponseDTO(any())).thenAnswer(inv -> UltrasoundReportResponseDTO.builder()
                .id(reportId).providerReviewNotes("à revoir").build());
        }

        private void stubNoRows() {
            when(orderRepository.findById(orderId)).thenReturn(Optional.empty());
            when(reportRepository.findById(reportId)).thenReturn(Optional.empty());
            when(reportRepository.findByUltrasoundOrderId(orderId)).thenReturn(Optional.empty());
        }

        @Test
        @DisplayName("a patient reads their own order, list, and released report by id and by order")
        void patientReadsOwn() {
            passwordLogin("ROLE_PATIENT");
            stubRows(ownPatientId, hospitalB, true);

            assertThat(service.getOrderById(orderId).getReport()).isNotNull();
            assertThat(service.getReportById(reportId).getId()).isEqualTo(reportId);
            assertThat(service.getReportByOrderId(orderId).getId()).isEqualTo(reportId);
            assertThat(service.getOrdersByPatientId(ownPatientId)).singleElement()
                .satisfies(o -> assertThat(o.getReport()).isNotNull());
            // Ownership is the patient's boundary, not the active hospital.
            verifyNoInteractions(roleValidator);
        }

        @Test
        @DisplayName("QA D1960: the patient's copy leaves out the high-risk notes, the cancellation reason and the review notes")
        void thePatientReadsThePatientsCopy() {
            passwordLogin("ROLE_PATIENT");
            stubRows(ownPatientId, hospitalB, true);

            assertThat(service.getOrderById(orderId)).satisfies(o -> {
                assertThat(o.getHighRiskNotes()).isNull();
                assertThat(o.getCancellationReason()).isNull();
                assertThat(o.getReport().getProviderReviewNotes()).isNull();
            });
            assertThat(service.getOrdersByPatientId(ownPatientId)).singleElement()
                .satisfies(o -> assertThat(o.getHighRiskNotes()).isNull());
            assertThat(service.getReportById(reportId).getProviderReviewNotes()).isNull();
            assertThat(service.getReportByOrderId(orderId).getProviderReviewNotes()).isNull();
        }

        @Test
        @DisplayName("their own report not yet reviewed and communicated answers as a missing one (clinical safety)")
        void ownUnreleasedReportAnswersAsMissing() {
            passwordLogin("ROLE_PATIENT");
            stubRows(ownPatientId, hospitalA, false);
            ResourceNotFoundException byId = catchThrowableOfType(() -> service.getReportById(reportId),
                ResourceNotFoundException.class);
            ResourceNotFoundException byOrder = catchThrowableOfType(() -> service.getReportByOrderId(orderId),
                ResourceNotFoundException.class);
            // ...and their own order carries no report until it is released.
            assertThat(service.getOrderById(orderId).getReport()).isNull();
            assertThat(service.getOrdersByPatientId(ownPatientId)).singleElement()
                .satisfies(o -> assertThat(o.getReport()).isNull());
            stubNoRows();

            assertSameNotFound(() -> { throw byId; }, () -> service.getReportById(reportId));
            assertSameNotFound(() -> { throw byOrder; }, () -> service.getReportByOrderId(orderId));
        }

        @Test
        @DisplayName("reviewed but not yet communicated is still not released")
        void reviewedButNotCommunicated() {
            passwordLogin("ROLE_PATIENT");
            stubRows(ownPatientId, hospitalA, false);
            reportRepository.findById(reportId).orElseThrow().setReportReviewedByProvider(true);

            assertThat(catchThrowableOfType(() -> service.getReportById(reportId), ResourceNotFoundException.class))
                .isNotNull();
        }

        @Test
        @DisplayName("another patient's order, report and report-by-order answer as missing ids")
        void foreignByIdAnswersAsMissing() {
            passwordLogin("ROLE_PATIENT");
            stubRows(otherPatientId, hospitalA, true);
            ResourceNotFoundException order = catchThrowableOfType(() -> service.getOrderById(orderId),
                ResourceNotFoundException.class);
            ResourceNotFoundException report = catchThrowableOfType(() -> service.getReportById(reportId),
                ResourceNotFoundException.class);
            ResourceNotFoundException byOrder = catchThrowableOfType(() -> service.getReportByOrderId(orderId),
                ResourceNotFoundException.class);
            stubNoRows();

            assertSameNotFound(() -> { throw order; }, () -> service.getOrderById(orderId));
            assertSameNotFound(() -> { throw report; }, () -> service.getReportById(reportId));
            assertSameNotFound(() -> { throw byOrder; }, () -> service.getReportByOrderId(orderId));
        }

        @Test
        @DisplayName("another patient's list answers as an unknown id: empty, with or without a status")
        void foreignListAnswersAsUnknown() {
            keycloakLogin("ROLE_PATIENT");

            assertThat(service.getOrdersByPatientId(otherPatientId))
                .isEqualTo(service.getOrdersByPatientId(unknownPatientId))
                .isEmpty();
            assertThat(service.getOrdersByPatientIdAndStatus(otherPatientId,
                com.example.hms.enums.UltrasoundOrderStatus.ORDERED)).isEmpty();
            verifyNoInteractions(orderRepository);
        }

        @Test
        @DisplayName("a nurse at hospital A reads A's order and unreleased report, as before")
        void staffAtTheirHospital() {
            passwordLogin("ROLE_NURSE");
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalA.getId());
            stubRows(otherPatientId, hospitalA, false);

            assertThat(service.getOrderById(orderId).getReport()).isNotNull();
            assertThat(service.getReportById(reportId).getId()).isEqualTo(reportId);
            assertThat(service.getReportByOrderId(orderId).getId()).isEqualTo(reportId);
            service.getOrdersByPatientId(otherPatientId);
            verify(orderRepository).findAllByPatientId(otherPatientId);
            // QA D1960: staff at the order's hospital keep the care team's notes.
            assertThat(service.getOrderById(orderId).getHighRiskNotes()).isNotNull();
            assertThat(service.getReportById(reportId).getProviderReviewNotes()).isNotNull();
        }

        @Test
        @DisplayName("a nurse at hospital A is refused B's prenatal order and report by id, exactly as a miss")
        void staffAtAnotherHospitalAnswersAsMissing() {
            passwordLogin("ROLE_NURSE");
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalA.getId());
            stubRows(otherPatientId, hospitalB, true);
            ResourceNotFoundException order = catchThrowableOfType(() -> service.getOrderById(orderId),
                ResourceNotFoundException.class);
            ResourceNotFoundException report = catchThrowableOfType(() -> service.getReportById(reportId),
                ResourceNotFoundException.class);
            ResourceNotFoundException byOrder = catchThrowableOfType(() -> service.getReportByOrderId(orderId),
                ResourceNotFoundException.class);
            stubNoRows();

            assertSameNotFound(() -> { throw order; }, () -> service.getOrderById(orderId));
            assertSameNotFound(() -> { throw report; }, () -> service.getReportById(reportId));
            assertSameNotFound(() -> { throw byOrder; }, () -> service.getReportByOrderId(orderId));
        }

        @Test
        @DisplayName("a super-admin in global view (null scope) reads any hospital's")
        void superAdminGlobalView() {
            passwordLogin("ROLE_SUPER_ADMIN", "ROLE_PATIENT", "ROLE_DOCTOR");
            stubRows(otherPatientId, hospitalB, false);

            assertThat(service.getOrderById(orderId).getId()).isEqualTo(orderId);
            assertThat(service.getReportById(reportId).getId()).isEqualTo(reportId);
        }
    }

    // ── GET /appointments/{id}, /patients/{patientId}, /patients/by-username ─

    @Nested
    @ExtendWith(MockitoExtension.class)
    @MockitoSettings(strictness = Strictness.LENIENT)
    @DisplayName("GET /appointments/{id}, /patients/{patientId}, POST /patients/by-username")
    class Appointments {
        @Mock private AppointmentRepository appointmentRepository;
        @Mock private PatientRepository patientRepository;
        @Mock private UserRepository userRepository;
        @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
        @Mock private AppointmentMapper appointmentMapper;
        @Spy private PatientSubjectReadGuard subjectReadGuard = realGuard();
        @InjectMocks private AppointmentServiceImpl service;

        private static final String CALLER = "patient001";
        private final UUID appointmentId = UUID.randomUUID();
        /** The hospital that registered the caller: they hold a ROLE_PATIENT assignment there. */
        private final Hospital registeredAt = hospital(UUID.randomUUID());
        private User caller;

        @BeforeEach
        void theCallerIsRegisteredAtAHospital() {
            caller = new User();
            caller.setId(callerUserId);
            caller.setUsername(CALLER);
            when(userRepository.findByUsername(CALLER)).thenReturn(Optional.of(caller));
            UserRoleHospitalAssignment assignment = new UserRoleHospitalAssignment();
            assignment.setActive(true);
            assignment.setHospital(registeredAt);
            when(assignmentRepository.findAllByUserId(callerUserId)).thenReturn(List.of(assignment));
            when(appointmentMapper.toAppointmentResponseDTO(any())).thenReturn(new AppointmentResponseDTO());
        }

        private Patient patientRow(UUID id, User user) {
            Patient p = patient(id);
            p.setUser(user);
            return p;
        }

        private Appointment appointmentOf(Patient subject) {
            Appointment a = new Appointment();
            a.setId(appointmentId);
            a.setPatient(subject);
            a.setHospital(registeredAt);
            return a;
        }

        private User otherUser() {
            User u = new User();
            u.setId(UUID.randomUUID());
            u.setUsername("patient002");
            return u;
        }

        @Test
        @DisplayName("a patient reads their own appointment and list")
        void patientReadsOwn() {
            passwordLogin("ROLE_PATIENT");
            Patient own = patientRow(ownPatientId, caller);
            when(appointmentRepository.findById(appointmentId)).thenReturn(Optional.of(appointmentOf(own)));
            when(patientRepository.findById(ownPatientId)).thenReturn(Optional.of(own));
            when(appointmentRepository.findByPatient_Id(ownPatientId)).thenReturn(List.of(appointmentOf(own)));

            assertThat(service.getAppointmentById(appointmentId, Locale.ENGLISH, CALLER)).isNotNull();
            assertThat(service.getAppointmentsByPatientId(ownPatientId, Locale.ENGLISH, CALLER)).hasSize(1);
        }

        @Test
        @DisplayName("another patient's appointment at the caller's own hospital answers as a missing id")
        void foreignAppointmentAnswersAsMissing() {
            passwordLogin("ROLE_PATIENT");
            // Same hospital as the caller's registration: hospital scope alone let this through.
            when(appointmentRepository.findById(appointmentId))
                .thenReturn(Optional.of(appointmentOf(patientRow(otherPatientId, otherUser()))));
            ResourceNotFoundException first = catchThrowableOfType(() -> service.getAppointmentById(appointmentId, Locale.ENGLISH, CALLER), ResourceNotFoundException.class);
            when(appointmentRepository.findById(appointmentId)).thenReturn(Optional.empty());

            assertSameNotFound(() -> { throw first; },
                () -> service.getAppointmentById(appointmentId, Locale.ENGLISH, CALLER));
            verify(appointmentMapper, never()).toAppointmentResponseDTO(any());
        }

        @Test
        @DisplayName("another patient's list at the caller's own hospital answers as an unknown patient id")
        void foreignListAnswersAsUnknown() {
            passwordLogin("ROLE_PATIENT");
            Patient other = patientRow(otherPatientId, otherUser());
            when(patientRepository.findById(otherPatientId)).thenReturn(Optional.of(other));
            when(appointmentRepository.findByPatient_Id(otherPatientId)).thenReturn(List.of(appointmentOf(other)));
            when(patientRepository.findById(unknownPatientId)).thenReturn(Optional.empty());

            ResourceNotFoundException refused = catchThrowableOfType(() -> service.getAppointmentsByPatientId(otherPatientId, Locale.ENGLISH, CALLER), ResourceNotFoundException.class);
            assertThat(refused).isNotNull();
            // The unknown id is refused by the same guard; compare with what the
            // lookup itself answers for a row that does not exist, as staff see it.
            passwordLogin("ROLE_RECEPTIONIST");
            ResourceNotFoundException missing = catchThrowableOfType(() -> service.getAppointmentsByPatientId(unknownPatientId, Locale.ENGLISH, CALLER), ResourceNotFoundException.class);
            // Two different ids, each echoed back as asked: the same key, and the
            // same sentence once the id each caller supplied is masked.
            assertThat(missing).isNotNull();
            assertThat(refused.getMessageKey()).isEqualTo(missing.getMessageKey());
            assertThat(refused.getMessage().replace(otherPatientId.toString(), "<id>"))
                .isEqualTo(missing.getMessage().replace(unknownPatientId.toString(), "<id>"));
            verify(appointmentRepository, never()).findByPatient_Id(otherPatientId);
        }

        @Test
        @DisplayName("another patient's username answers as an unknown username, before any lookup")
        void foreignUsernameAnswersAsUnknown() {
            passwordLogin("ROLE_PATIENT");
            User other = otherUser();
            when(userRepository.findByUsername("patient002")).thenReturn(Optional.of(other));
            when(patientRepository.findByUserId(other.getId()))
                .thenReturn(Optional.of(patientRow(otherPatientId, other)));
            ResourceNotFoundException refused = catchThrowableOfType(() -> service.getAppointmentsByPatientUsername("patient002", Locale.ENGLISH, CALLER), ResourceNotFoundException.class);
            when(userRepository.findByUsername("patient002")).thenReturn(Optional.empty());
            passwordLogin("ROLE_RECEPTIONIST");

            assertSameNotFound(() -> { throw refused; },
                () -> service.getAppointmentsByPatientUsername("patient002", Locale.ENGLISH, CALLER));
            verify(patientRepository, never()).findByUserId(other.getId());
        }

        @Test
        @DisplayName("a patient names themselves in another case and still reads their own (ids, not strings)")
        void ownUsernameInAnotherCase() {
            passwordLogin("ROLE_PATIENT");
            Patient own = patientRow(ownPatientId, caller);
            // The repository resolves usernames case-insensitively.
            when(userRepository.findByUsername("PATIENT001")).thenReturn(Optional.of(caller));
            when(patientRepository.findByUserId(callerUserId)).thenReturn(Optional.of(own));
            when(patientRepository.findById(ownPatientId)).thenReturn(Optional.of(own));
            when(appointmentRepository.findByPatient_Id(ownPatientId)).thenReturn(List.of(appointmentOf(own)));

            assertThat(service.getAppointmentsByPatientUsername("PATIENT001", Locale.ENGLISH, CALLER)).hasSize(1);
        }

        @Test
        @DisplayName("a patient names themselves by username and reads their own")
        void ownUsername() {
            passwordLogin("ROLE_PATIENT");
            Patient own = patientRow(ownPatientId, caller);
            when(patientRepository.findByUserId(callerUserId)).thenReturn(Optional.of(own));
            when(patientRepository.findById(ownPatientId)).thenReturn(Optional.of(own));
            when(appointmentRepository.findByPatient_Id(ownPatientId)).thenReturn(List.of(appointmentOf(own)));

            assertThat(service.getAppointmentsByPatientUsername(CALLER, Locale.ENGLISH, CALLER)).hasSize(1);
        }

        @Test
        @DisplayName("front-desk staff at the hospital read another patient's appointments, as before")
        void staffUnchanged() {
            passwordLogin("ROLE_RECEPTIONIST");
            Patient other = patientRow(otherPatientId, otherUser());
            when(appointmentRepository.findById(appointmentId)).thenReturn(Optional.of(appointmentOf(other)));
            when(patientRepository.findById(otherPatientId)).thenReturn(Optional.of(other));
            when(appointmentRepository.findByPatient_Id(otherPatientId)).thenReturn(List.of(appointmentOf(other)));

            assertThat(service.getAppointmentById(appointmentId, Locale.ENGLISH, CALLER)).isNotNull();
            assertThat(service.getAppointmentsByPatientId(otherPatientId, Locale.ENGLISH, CALLER)).hasSize(1);
        }

        @Test
        @DisplayName("QA D259: staff of another hospital get the same 404 as an unknown id, on read, status change and delete")
        void crossHospitalAnswersAsMissing() {
            passwordLogin("ROLE_RECEPTIONIST");
            Appointment foreign = appointmentOf(patientRow(otherPatientId, otherUser()));
            foreign.setHospital(hospital(UUID.randomUUID()));
            when(appointmentRepository.findById(appointmentId)).thenReturn(Optional.of(foreign));

            assertThatThrownBy(() -> service.getAppointmentById(appointmentId, Locale.ENGLISH, CALLER))
                .isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> service.confirmOrCancelAppointment(appointmentId, "CONFIRM", Locale.ENGLISH, CALLER))
                .isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> service.deleteAppointment(appointmentId, Locale.ENGLISH, CALLER))
                .isInstanceOf(ResourceNotFoundException.class);
            verify(appointmentRepository, never()).delete(any(Appointment.class));
        }
    }
}
