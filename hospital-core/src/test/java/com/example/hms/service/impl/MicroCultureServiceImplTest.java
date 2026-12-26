package com.example.hms.service.impl;

import com.example.hms.enums.LabOrderStatus;
import com.example.hms.enums.MicroCultureStatus;
import com.example.hms.enums.MicroGrowthResult;
import com.example.hms.enums.MicroSusceptibilityInterpretation;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabOrder;
import com.example.hms.model.MicroCultureResult;
import com.example.hms.model.MicroIsolate;
import com.example.hms.model.MicroSusceptibility;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.payload.dto.MicroCultureRequestDTO;
import com.example.hms.payload.dto.MicroCultureResponseDTO;
import com.example.hms.payload.dto.MicroCultureUpdateDTO;
import com.example.hms.payload.dto.MicroIsolateRequestDTO;
import com.example.hms.payload.dto.MicroSusceptibilityRequestDTO;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.LabSpecimenRepository;
import com.example.hms.repository.MicroCultureResultRepository;
import com.example.hms.repository.MicroIsolateRepository;
import com.example.hms.repository.MicroSusceptibilityRepository;
import com.example.hms.service.support.PatientChartAccess;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.example.hms.i18n.TestMessageSources;

/**
 * Microbiology culture reports (P3 #19): tenancy is 404-not-403 on reads AND
 * writes, the PRELIMINARY→FINAL→CORRECTED lifecycle never silently unlocks,
 * and a finalized growth report notifies the ordering provider.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MicroCultureServiceImplTest {

    // QA D1232 (round 24): the refusals are message keys now; the assertions
    // read them in English through the real bundles (set up in setUp).
    @org.junit.jupiter.api.AfterEach
    void resetRefusalLocale() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        com.example.hms.utility.MessageUtil.setMessageSource(null);
        org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
    }

    @Mock private MicroCultureResultRepository cultureRepository;
    @Mock private MicroIsolateRepository isolateRepository;
    @Mock private MicroSusceptibilityRepository susceptibilityRepository;
    @Mock private LabOrderRepository labOrderRepository;
    @Mock private com.example.hms.repository.LabResultRepository labResultRepository;
    @Mock private LabSpecimenRepository specimenRepository;
    @Mock private PatientChartAccess patientChartAccess;
    @Mock private StaffRepository staffRepository;
    @Mock private UserRepository userRepository;
    @Mock(answer = org.mockito.Answers.CALLS_REAL_METHODS) private com.example.hms.service.RenderingNotificationService notificationService;

    @Mock private jakarta.persistence.EntityManager entityManager;
    private MicroCultureServiceImpl service;

    private UUID hospitalId;
    @org.mockito.Mock private com.example.hms.repository.MicroCultureCorrectionRepository correctionRepository;
    private UUID orderId;
    private UUID cultureId;
    private Hospital hospital;
    private Patient patient;
    private LabOrder order;
    private MicroCultureResult culture;

    /** QA D3902: the caller, by their own roles (no hospital context: their authorities as they are). */
    private static void actAs(String... roles) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("caller", "n/a",
                java.util.Arrays.stream(roles)
                    .map(org.springframework.security.core.authority.SimpleGrantedAuthority::new).toList()));
    }

    @BeforeEach
    void setUp() {
        // Corrections of a final report are the laboratory scientist's (QA D3902); tests that
        // check who is refused switch the caller themselves.
        actAs("ROLE_LAB_SCIENTIST");
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
        service = new MicroCultureServiceImpl(
            cultureRepository, isolateRepository, susceptibilityRepository, correctionRepository,
            labOrderRepository, labResultRepository, specimenRepository, patientChartAccess,
            staffRepository, userRepository, notificationService,
            TestMessageSources.bundles(), java.time.Clock.systemDefaultZone(), entityManager);

        hospitalId = UUID.randomUUID();
        hospital = new Hospital();
        hospital.setId(hospitalId);

        patient = Patient.builder()
            .firstName("Awa").lastName("Kaboré")
            .dateOfBirth(LocalDate.of(1990, 5, 1))
            .build();
        patient.setId(UUID.randomUUID());
        PatientHospitalRegistration registration = new PatientHospitalRegistration();
        registration.setHospital(hospital);
        registration.setActive(true);
        patient.setHospitalRegistrations(Set.of(registration));

        User orderingUser = new User();
        orderingUser.setUsername("dr.traore");
        Staff orderingStaff = Staff.builder().user(orderingUser).build();

        orderId = UUID.randomUUID();
        order = LabOrder.builder()
            .hospital(hospital)
            .patient(patient)
            .orderingStaff(orderingStaff)
            .status(LabOrderStatus.IN_PROGRESS)
            .build();
        order.setLabTestDefinition(com.example.hms.model.LabTestDefinition.builder().culture(true)
            .approvalStatus(com.example.hms.enums.LabTestDefinitionApprovalStatus.ACTIVE).build());
        order.setId(orderId);

        cultureId = UUID.randomUUID();
        culture = MicroCultureResult.builder()
            .labOrder(order)
            .patient(patient)
            .hospital(hospital)
            .status(MicroCultureStatus.PRELIMINARY)
            .build();
        culture.setId(cultureId);

        when(labOrderRepository.findById(orderId)).thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findStatusById(orderId)).thenAnswer(call -> order.getStatus());
        org.mockito.Mockito.lenient().when(labOrderRepository.findWithLockByIdAndHospitalId(orderId, hospitalId)).thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(labOrderRepository.findStatusByIdAndHospitalId(orderId, hospitalId)).thenAnswer(call -> order.getStatus());
        when(cultureRepository.findById(cultureId)).thenReturn(Optional.of(culture));
        when(cultureRepository.save(any(MicroCultureResult.class))).thenAnswer(i -> i.getArgument(0));
        when(isolateRepository.save(any(MicroIsolate.class))).thenAnswer(i -> i.getArgument(0));
        when(susceptibilityRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(isolateRepository.findByCultureResult_IdOrderByIsolateNumberAscCreatedAtAsc(any()))
            .thenReturn(List.of());
        when(susceptibilityRepository.findByIsolate_IdInOrderByAntibioticNameAsc(any()))
            .thenReturn(List.of());
        when(isolateRepository.countByCultureResult_Id(any())).thenReturn(0L);
        when(staffRepository.findByUserIdAndHospitalId(any(), any())).thenReturn(Optional.empty());
        when(userRepository.findById(any(UUID.class))).thenReturn(Optional.empty());
        when(patientChartAccess.require(eq(patient.getId()), any())).thenReturn(patient);
    }

    private MicroIsolate storedIsolate() {
        MicroIsolate isolate = MicroIsolate.builder()
            .cultureResult(culture)
            .isolateNumber(1)
            .organismName("Escherichia coli")
            .build();
        isolate.setId(UUID.randomUUID());
        return isolate;
    }

    /* ── create ────────────────────────────────────────────────────────── */

    @Test
    void d3904_creatinineCannotOpenACultureAndAFreeTextCategoryCannotOverrideTheFlag() {
        order.setLabTestDefinition(com.example.hms.model.LabTestDefinition.builder()
            .name("Créatinine").testCode("CREAT").category("Microbiologie").culture(false).build());
        MicroCultureRequestDTO request = MicroCultureRequestDTO.builder().labOrderId(orderId).build();
        assertThatThrownBy(() -> service.createCulture(hospitalId, null, request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo("micro.culture.cultureOrderRequired");
        verify(cultureRepository, never()).save(any());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
        try {
            assertThatThrownBy(() -> service.createCulture(hospitalId, null, request))
                .hasMessageContaining("rapport de culture et antibiogramme");
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
        }
        order.setLabTestDefinition(null);
        assertThatThrownBy(() -> service.createCulture(hospitalId, null, request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("messageKey").isEqualTo("micro.culture.cultureOrderRequired");
        verify(cultureRepository, never()).save(any());
    }

    @Test
    void creatingAnotherPreliminaryCultureReopensACompletedOrderUnderItsLock() {
        order.setStatus(LabOrderStatus.COMPLETED);
        service.createCulture(hospitalId, null, MicroCultureRequestDTO.builder().labOrderId(orderId).build());
        var sequence = org.mockito.Mockito.inOrder(labOrderRepository, cultureRepository);
        sequence.verify(labOrderRepository).findById(orderId);
        sequence.verify(labOrderRepository).findWithLockByIdAndHospitalId(orderId, hospitalId);
        sequence.verify(labOrderRepository).findStatusByIdAndHospitalId(orderId, hospitalId);
        sequence.verify(cultureRepository).save(any(MicroCultureResult.class));
        sequence.verify(labOrderRepository).updateStatusFromInHospital(orderId, hospitalId, LabOrderStatus.COMPLETED, LabOrderStatus.RESULTED);
    }

    /** R117-D-06: the rule of a result entered by hand; the report made a never-collected order « resulted ». */
    @Test
    void r117_noCultureReportOnAnOrderWhoseSpecimenWasNeverCollected() {
        MicroCultureRequestDTO request = MicroCultureRequestDTO.builder().labOrderId(orderId).build();
        for (LabOrderStatus waiting : List.of(LabOrderStatus.ORDERED, LabOrderStatus.PENDING)) {
            order.setStatus(waiting);
            assertThatThrownBy(() -> service.createCulture(hospitalId, null, request))
                .extracting("messageKey").isEqualTo("labresult.specimen.required");
        }
        com.example.hms.model.LabSpecimen rejected = new com.example.hms.model.LabSpecimen();
        rejected.setStatus(com.example.hms.enums.LabSpecimenStatus.REJECTED);
        when(specimenRepository.findByLabOrder_Id(orderId)).thenReturn(List.of(rejected));
        assertThatThrownBy(() -> service.createCulture(hospitalId, null, request))
            .extracting("messageKey").isEqualTo("labresult.specimen.rejected");
        verify(cultureRepository, never()).save(any());
        verify(labOrderRepository, never()).updateStatusFromInHospital(any(), any(), any(), any());

        order.setStatus(LabOrderStatus.COLLECTED);
        assertThat(service.createCulture(hospitalId, null, request).getLabOrderId()).isEqualTo(orderId);
    }

    /** R116 RT2-L5 class: a culture specimen is not collected before its order, on create or on update. */
    @Test
    void r116_aCollectionBeforeTheOrderIsRefused() {
        java.time.LocalDateTime orderedAt = java.time.LocalDateTime.now().withSecond(0).withNano(0).minusHours(2);
        order.setOrderDatetime(orderedAt);
        MicroCultureRequestDTO request = MicroCultureRequestDTO.builder()
            .labOrderId(orderId).collectedAt(orderedAt.minusMinutes(1)).build();
        assertThatThrownBy(() -> service.createCulture(hospitalId, null, request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("field").isEqualTo("collectedAt");

        com.example.hms.payload.dto.MicroCultureUpdateDTO update =
            new com.example.hms.payload.dto.MicroCultureUpdateDTO();
        update.setCollectedAt(orderedAt.minusMinutes(30));
        assertThatThrownBy(() -> service.updateCulture(cultureId, hospitalId, update))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("field").isEqualTo("collectedAt");
        verify(cultureRepository, never()).save(any());

        // The same minute as the order is not « before » it: a form time carries no seconds.
        MicroCultureRequestDTO sameMinute = MicroCultureRequestDTO.builder()
            .labOrderId(orderId).collectedAt(orderedAt).build();
        order.setOrderDatetime(orderedAt.plusSeconds(42));
        assertThat(service.createCulture(hospitalId, null, sameMinute).getLabOrderId()).isEqualTo(orderId);
    }

    /** Owner decision: accepted with a reason, kept with the time, dropped with it, and said on the audit row. */
    @Test
    void aCollectionBeforeTheOrderIsAcceptedWithItsReason() {
        java.time.LocalDateTime orderedAt = java.time.LocalDateTime.now().withSecond(0).withNano(0).minusHours(2);
        order.setOrderDatetime(orderedAt);
        var web = new org.springframework.mock.web.MockHttpServletRequest();
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
            new org.springframework.web.context.request.ServletRequestAttributes(web));
        try {
            MicroCultureResponseDTO created = service.createCulture(hospitalId, null, MicroCultureRequestDTO.builder()
                .labOrderId(orderId).collectedAt(orderedAt.minusMinutes(20))
                .collectedBeforeOrderReason(" Drawn on arrival ").build());
            assertThat(created.getCollectedBeforeOrderReason()).isEqualTo("Drawn on arrival");
            var audited = (com.example.hms.security.audit.WriteAuditDetail.Detail)
                web.getAttribute(com.example.hms.security.audit.WriteAuditDetail.class.getName());
            assertThat(audited.details()).containsEntry("collectedBeforeOrder", true)
                .containsEntry("reason", "Drawn on arrival");
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }

        com.example.hms.payload.dto.MicroCultureUpdateDTO update =
            new com.example.hms.payload.dto.MicroCultureUpdateDTO();
        update.setCollectedAt(orderedAt.minusMinutes(30));
        update.setCollectedBeforeOrderReason("Ward round");
        assertThat(service.updateCulture(cultureId, hospitalId, update).getCollectedBeforeOrderReason())
            .isEqualTo("Ward round");
        // The same time sent again needs no second reason; an ordinary time takes the reason away.
        update.setCollectedBeforeOrderReason(null);
        assertThat(service.updateCulture(cultureId, hospitalId, update).getCollectedBeforeOrderReason())
            .isEqualTo("Ward round");
        update.setCollectedAt(orderedAt.plusMinutes(5));
        assertThat(service.updateCulture(cultureId, hospitalId, update).getCollectedBeforeOrderReason()).isNull();
    }

    @Test
    void createAttachesTheCultureToTheOrder() {
        MicroCultureRequestDTO request = MicroCultureRequestDTO.builder()
            .labOrderId(orderId)
            .specimenSource("Blood — peripheral")
            .build();

        MicroCultureResponseDTO created = service.createCulture(hospitalId, null, request);

        assertThat(created.getLabOrderId()).isEqualTo(orderId);
        assertThat(created.getStatus()).isEqualTo(MicroCultureStatus.PRELIMINARY);
        assertThat(created.getPatientId()).isEqualTo(patient.getId());
    }

    /** QA D291: the culture showed the order's UUID; its code is the readable order number. */
    @Test
    void theCultureCarriesTheOrdersReadableNumber() {
        order.setOrderNumber("LAB-000042");
        MicroCultureRequestDTO request = MicroCultureRequestDTO.builder().labOrderId(orderId).build();

        assertThat(service.createCulture(hospitalId, null, request).getLabOrderCode()).isEqualTo("LAB-000042");
    }

    @Test
    void createRefusesWithoutHospitalScope() {
        MicroCultureRequestDTO request = MicroCultureRequestDTO.builder().labOrderId(orderId).build();

        assertThatThrownBy(() -> service.createCulture(null, null, request))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("active hospital");
    }

    @Test
    void createReturns404ForAForeignHospitalsOrder() {
        UUID foreignScope = UUID.randomUUID();
        MicroCultureRequestDTO request = MicroCultureRequestDTO.builder().labOrderId(orderId).build();

        // 404-not-403: the message must not reveal the order exists elsewhere.
        assertThatThrownBy(() -> service.createCulture(foreignScope, null, request))
            .isInstanceOf(ResourceNotFoundException.class)
            .hasFieldOrPropertyWithValue("messageKey", "labOrder.notFound");
    }

    @Test
    void createRefusesACancelledOrder() {
        order.setStatus(LabOrderStatus.CANCELLED);
        MicroCultureRequestDTO request = MicroCultureRequestDTO.builder().labOrderId(orderId).build();

        assertThatThrownBy(() -> service.createCulture(hospitalId, null, request))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("cancelled");
    }

    @Test
    void createRefusesAnOrderVoidedAsEnteredInError() {
        // QA D820.
        order.setStatus(LabOrderStatus.ENTERED_IN_ERROR);
        MicroCultureRequestDTO request = MicroCultureRequestDTO.builder().labOrderId(orderId).build();

        assertThatThrownBy(() -> service.createCulture(hospitalId, null, request))
            .isInstanceOf(BusinessException.class);
    }

    /* ── lifecycle ─────────────────────────────────────────────────────── */

    @Test
    void aDraftCultureVersionCannotStartAReportEvenForAnExistingOrder() {
        order.getLabTestDefinition().setApprovalStatus(com.example.hms.enums.LabTestDefinitionApprovalStatus.DRAFT);
        var request = MicroCultureRequestDTO.builder().labOrderId(orderId).build();
        assertThatThrownBy(() -> service.createCulture(hospitalId, null, request))
            .hasFieldOrPropertyWithValue("messageKey", "micro.culture.orderDefinitionUnapproved");
    }

    @Test
    void retirementDoesNotStopResultingThePreviouslyOrderedVersion() {
        order.getLabTestDefinition().setApprovalStatus(com.example.hms.enums.LabTestDefinitionApprovalStatus.RETIRED);
        order.getLabTestDefinition().setActive(false);
        service.createCulture(hospitalId, null, MicroCultureRequestDTO.builder().labOrderId(orderId).build());
        verify(cultureRepository).save(any(MicroCultureResult.class));
    }

    @Test
    void finalizeRequiresAGrowthResult() {
        assertThatThrownBy(() -> service.finalizeCulture(cultureId, hospitalId, null))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("growth result is required");
    }

    @Test
    void finalizeOfAGrowthReportRequiresAnIsolate() {
        culture.setGrowthResult(MicroGrowthResult.GROWTH);
        when(isolateRepository.countByCultureResult_Id(cultureId)).thenReturn(0L);

        assertThatThrownBy(() -> service.finalizeCulture(cultureId, hospitalId, null))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("at least one isolate");
    }

    @Test
    void d3905_finalCultureCompletesItsOrderUsingTheCommittedStatus() {
        culture.setGrowthResult(MicroGrowthResult.NO_GROWTH);
        when(labOrderRepository.findStatusByIdAndHospitalId(orderId, hospitalId)).thenReturn(LabOrderStatus.RECEIVED);
        when(cultureRepository.findByLabOrder_IdAndHospital_IdOrderByCreatedAtDesc(orderId, hospitalId)).thenReturn(List.of(culture));
        when(labResultRepository.findByLabOrder_IdAndLabOrder_Hospital_Id(orderId, hospitalId)).thenReturn(List.of());
        service.finalizeCulture(cultureId, hospitalId, null);
        verify(labOrderRepository).findWithLockByIdAndHospitalId(orderId, hospitalId);
        verify(labOrderRepository).updateStatusFromInHospital(orderId, hospitalId, LabOrderStatus.RECEIVED, LabOrderStatus.COMPLETED);
    }

    @Test
    void legacyCultureOnNonCultureOrderCanFinalizeWithoutCompletingTheOrder() {
        culture.setGrowthResult(MicroGrowthResult.NO_GROWTH);
        order.getLabTestDefinition().setCulture(false);
        assertThat(service.finalizeCulture(cultureId, hospitalId, null).getStatus()).isEqualTo(MicroCultureStatus.FINAL);
        verify(labOrderRepository, never()).updateStatusFromInHospital(any(), any(), any(), any());
    }

    @Test
    void linkedOrderOutsideVerifiedHospitalCannotBeCompleted() {
        culture.setGrowthResult(MicroGrowthResult.NO_GROWTH);
        when(labOrderRepository.findWithLockByIdAndHospitalId(orderId, hospitalId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.finalizeCulture(cultureId, hospitalId, null))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(labOrderRepository, never()).updateStatusFromInHospital(any(), any(), any(), any());
        verify(labOrderRepository, never()).findWithLockById(orderId);
    }

    @Test
    void cultureFinalizationWaitsForTheOrdinaryResultToBeReleased() {
        culture.setGrowthResult(MicroGrowthResult.NO_GROWTH);
        var ordinary = com.example.hms.model.LabResult.builder().labOrder(order).released(false).build();
        ordinary.setId(UUID.randomUUID());
        when(labOrderRepository.findStatusByIdAndHospitalId(orderId, hospitalId)).thenReturn(LabOrderStatus.RECEIVED);
        when(cultureRepository.findByLabOrder_IdAndHospital_IdOrderByCreatedAtDesc(orderId, hospitalId)).thenReturn(List.of(culture));
        when(labResultRepository.findByLabOrder_IdAndLabOrder_Hospital_Id(orderId, hospitalId)).thenReturn(List.of(ordinary));
        service.finalizeCulture(cultureId, hospitalId, null);
        verify(labOrderRepository, never()).updateStatusFromInHospital(any(), any(), any(), any());
        ordinary.setReleased(true);
        culture.setStatus(MicroCultureStatus.PRELIMINARY);
        service.finalizeCulture(cultureId, hospitalId, null);
        verify(labOrderRepository).updateStatusFromInHospital(orderId, hospitalId, LabOrderStatus.RECEIVED, LabOrderStatus.COMPLETED);
    }

    @Test
    void d3905_anotherPreliminaryCultureKeepsTheOrderOpen() {
        culture.setGrowthResult(MicroGrowthResult.NO_GROWTH);
        when(labOrderRepository.findStatusByIdAndHospitalId(orderId, hospitalId)).thenReturn(LabOrderStatus.RECEIVED);
        MicroCultureResult pending = MicroCultureResult.builder().status(MicroCultureStatus.PRELIMINARY).build();
        when(cultureRepository.findByLabOrder_IdAndHospital_IdOrderByCreatedAtDesc(orderId, hospitalId)).thenReturn(List.of(culture, pending));
        when(labResultRepository.findByLabOrder_IdAndLabOrder_Hospital_Id(orderId, hospitalId)).thenReturn(List.of());
        service.finalizeCulture(cultureId, hospitalId, null);
        verify(labOrderRepository, never()).updateStatusFromInHospital(any(), any(), any(), any());
    }

    @Test
    void d3905_voidedAndCancelledOrdersNeverReopen() {
        culture.setGrowthResult(MicroGrowthResult.NO_GROWTH);
        for (LabOrderStatus terminal : List.of(LabOrderStatus.CANCELLED, LabOrderStatus.ENTERED_IN_ERROR)) {
            culture.setStatus(MicroCultureStatus.PRELIMINARY);
            when(labOrderRepository.findStatusByIdAndHospitalId(orderId, hospitalId)).thenReturn(terminal);
            service.finalizeCulture(cultureId, hospitalId, null);
        }
        verify(labOrderRepository, never()).updateStatusFromInHospital(any(), any(), any(), any());
    }

    @Test
    void finalizeStampsTheReportFinal() {
        culture.setGrowthResult(MicroGrowthResult.NO_GROWTH);
        UUID actor = UUID.randomUUID();

        MicroCultureResponseDTO finalized = service.finalizeCulture(cultureId, hospitalId, actor);

        assertThat(finalized.getStatus()).isEqualTo(MicroCultureStatus.FINAL);
        assertThat(culture.getFinalizedAt()).isNotNull();
        assertThat(culture.getFinalizedByUserId()).isEqualTo(actor);
        // No growth — nobody is paged about a negative.
        verify(notificationService, never()).created(anyString(), anyString(), anyString());
    }

    @Test
    void finalizeRefusesAnAlreadyFinalReport() {
        culture.setStatus(MicroCultureStatus.FINAL);

        assertThatThrownBy(() -> service.finalizeCulture(cultureId, hospitalId, null))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("already final");
    }

    @Test
    void finalizedGrowthNotifiesTheOrderingProvider() {
        culture.setGrowthResult(MicroGrowthResult.GROWTH);
        MicroIsolate isolate = storedIsolate();
        when(isolateRepository.countByCultureResult_Id(cultureId)).thenReturn(1L);
        when(isolateRepository.findByCultureResult_IdOrderByIsolateNumberAscCreatedAtAsc(cultureId))
            .thenReturn(List.of(isolate));

        service.finalizeCulture(cultureId, hospitalId, null);

        verify(notificationService).created(
            org.mockito.ArgumentMatchers.contains("Escherichia coli"),
            eq("dr.traore"),
            eq("POSITIVE_CULTURE_RESULT"));
    }

    /** QA r81 D4175: a report names the other reports of its order, and says whether a later one exists. */
    @Test
    void aReportNamesTheOtherReportsOfItsOrder() {
        culture.setStatus(MicroCultureStatus.CORRECTED);
        culture.setGrowthResult(MicroGrowthResult.GROWTH);
        MicroCultureResult later = MicroCultureResult.builder()
            .labOrder(order).patient(patient).hospital(hospital)
            .status(MicroCultureStatus.FINAL).growthResult(MicroGrowthResult.NO_GROWTH).build();
        later.setId(UUID.randomUUID());
        when(cultureRepository.findByLabOrder_IdAndHospital_IdOrderByCreatedAtDesc(orderId, hospitalId))
            .thenReturn(List.of(later, culture));

        MicroCultureResponseDTO dto = service.getCulture(cultureId, hospitalId);

        assertThat(dto.getLatestOnOrder()).isFalse();
        assertThat(dto.getOtherReportsOnOrder()).singleElement()
            .satisfies(other -> {
                assertThat(other.getId()).isEqualTo(later.getId());
                assertThat(other.getGrowthResult()).isEqualTo(MicroGrowthResult.NO_GROWTH);
            });
    }

    /** QA r81 D4156: the notice mentions susceptibilities only when the isolates carry some. */
    @Test
    void positiveCultureNoticeMentionsSusceptibilitiesOnlyWhenThereAreSome() {
        culture.setGrowthResult(MicroGrowthResult.GROWTH);
        MicroIsolate isolate = storedIsolate();
        when(isolateRepository.countByCultureResult_Id(cultureId)).thenReturn(1L);
        when(isolateRepository.findByCultureResult_IdOrderByIsolateNumberAscCreatedAtAsc(cultureId))
            .thenReturn(List.of(isolate));
        when(susceptibilityRepository.findByIsolate_IdInOrderByAntibioticNameAsc(any()))
            .thenReturn(List.of(com.example.hms.model.MicroSusceptibility.builder().isolate(isolate).build()));

        service.finalizeCulture(cultureId, hospitalId, null);

        verify(notificationService).createNotification(eq("microculture.positive.notification"), any(),
            eq("dr.traore"), eq("POSITIVE_CULTURE_RESULT"));
    }

    @Test
    void positiveCultureNoticeWithoutSusceptibilitiesDoesNotClaimAny() {
        culture.setGrowthResult(MicroGrowthResult.GROWTH);
        MicroIsolate isolate = storedIsolate();
        when(isolateRepository.countByCultureResult_Id(cultureId)).thenReturn(1L);
        when(isolateRepository.findByCultureResult_IdOrderByIsolateNumberAscCreatedAtAsc(cultureId))
            .thenReturn(List.of(isolate));

        service.finalizeCulture(cultureId, hospitalId, null);

        verify(notificationService).createNotification(eq("microculture.positive.notification.noSusceptibility"), any(),
            eq("dr.traore"), eq("POSITIVE_CULTURE_RESULT"));
    }

    @Test
    void aVoidedOrdersCultureTakesNoChangeAndNotifiesNobody() {
        // QA D820, self-review of #960: the order was voided as entered in error
        // after a PRELIMINARY growth culture was started. Already loaded in the
        // persistence context, so the entity restriction does not stand between
        // the request and the row: the service must refuse every change itself.
        culture.setGrowthResult(MicroGrowthResult.GROWTH);
        when(isolateRepository.countByCultureResult_Id(cultureId)).thenReturn(1L);
        when(isolateRepository.findByCultureResult_IdOrderByIsolateNumberAscCreatedAtAsc(cultureId))
            .thenReturn(List.of(storedIsolate()));
        order.setStatus(LabOrderStatus.ENTERED_IN_ERROR);
        MicroCultureUpdateDTO update = MicroCultureUpdateDTO.builder().gramStain("GPC in clusters").build();
        MicroIsolateRequestDTO isolate = MicroIsolateRequestDTO.builder().organismName("Klebsiella").build();

        assertThatThrownBy(() -> service.finalizeCulture(cultureId, hospitalId, null))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.updateCulture(cultureId, hospitalId, update))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.addIsolate(cultureId, hospitalId, isolate))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.getCulture(cultureId, hospitalId))
            .isInstanceOf(ResourceNotFoundException.class);

        assertThat(culture.getStatus()).isEqualTo(MicroCultureStatus.PRELIMINARY);
        assertThat(culture.getGramStain()).isNull();
        verify(cultureRepository, never()).save(any(MicroCultureResult.class));
        verify(isolateRepository, never()).save(any(MicroIsolate.class));
        verify(notificationService, never()).created(anyString(), anyString(), anyString());
    }

    @Test
    void mutationAfterFinalDemandsACorrectionReason() {
        culture.setStatus(MicroCultureStatus.FINAL);
        MicroCultureUpdateDTO update = MicroCultureUpdateDTO.builder().gramStain("GPC in clusters").build();

        assertThatThrownBy(() -> service.updateCulture(cultureId, hospitalId, update))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("correction reason");
    }

    @Test
    void correctionWithAReasonMarksTheReportCorrected() {
        culture.setStatus(MicroCultureStatus.FINAL);
        MicroCultureUpdateDTO update = MicroCultureUpdateDTO.builder()
            .gramStain("GPC in clusters")
            .correctionReason("Stain re-read by senior scientist")
            .build();

        MicroCultureResponseDTO corrected = service.updateCulture(cultureId, hospitalId, update);

        assertThat(corrected.getStatus()).isEqualTo(MicroCultureStatus.CORRECTED);
        assertThat(culture.getCorrectedAt()).isNotNull();
        assertThat(culture.getCorrectionReason()).isEqualTo("Stain re-read by senior scientist");
    }

    /**
     * QA D3902: a final antibiogram is the laboratory's. A doctor, nurse or midwife (whatever reached
     * the service), a technician and the quality manager cannot change it, even with a reason:
     * nothing is written, no correction row, the report stays FINAL.
     */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "ROLE_DOCTOR", "ROLE_NURSE", "ROLE_MIDWIFE", "ROLE_LAB_TECHNICIAN", "ROLE_QUALITY_MANAGER"})
    void onlyTheLaboratorysValidatingTierChangesAFinalReport_D3902(String role) {
        actAs(role);
        culture.setStatus(MicroCultureStatus.FINAL);
        MicroIsolate isolate = storedIsolate();
        when(isolateRepository.findById(isolate.getId())).thenReturn(Optional.of(isolate));
        MicroSusceptibility row = MicroSusceptibility.builder().isolate(isolate)
            .antibioticName("Ciprofloxacine").interpretation(MicroSusceptibilityInterpretation.SUSCEPTIBLE).build();
        row.setId(UUID.randomUUID());
        when(susceptibilityRepository.findById(row.getId())).thenReturn(Optional.of(row));
        String reason = "Lecture corrigee";

        List<org.assertj.core.api.ThrowableAssert.ThrowingCallable> changes = List.of(
            () -> service.updateCulture(cultureId, hospitalId,
                MicroCultureUpdateDTO.builder().notes("x").correctionReason(reason).build()),
            () -> service.addIsolate(cultureId, hospitalId, MicroIsolateRequestDTO.builder()
                .organismName("Klebsiella").correctionReason(reason).build()),
            () -> service.updateIsolate(cultureId, isolate.getId(), hospitalId, MicroIsolateRequestDTO.builder()
                .organismName("Klebsiella").correctionReason(reason).build()),
            () -> service.deleteIsolate(cultureId, isolate.getId(), hospitalId, reason),
            () -> service.addSusceptibility(cultureId, isolate.getId(), hospitalId, MicroSusceptibilityRequestDTO
                .builder().antibioticName("Imipeneme").interpretation(MicroSusceptibilityInterpretation.SUSCEPTIBLE)
                .correctionReason(reason).build()),
            () -> service.deleteSusceptibility(cultureId, isolate.getId(), row.getId(), hospitalId, reason));
        for (org.assertj.core.api.ThrowableAssert.ThrowingCallable change : changes) {
            assertThatThrownBy(change)
                .isInstanceOf(com.example.hms.exception.UnauthorizedAccessException.class)
                .hasMessage("micro.culture.correctionLabOnly");
        }

        assertThat(culture.getStatus()).isEqualTo(MicroCultureStatus.FINAL);
        verify(correctionRepository, never()).save(any());
        verify(isolateRepository, never()).save(any());
        verify(isolateRepository, never()).delete(any());
        verify(susceptibilityRepository, never()).save(any());
        verify(susceptibilityRepository, never()).delete(any());
    }

    @Test
    void aTechnicianStillEntersAPreliminaryReport_D3902() {
        actAs("ROLE_LAB_TECHNICIAN");

        MicroCultureResponseDTO saved = service.updateCulture(cultureId, hospitalId,
            MicroCultureUpdateDTO.builder().gramStain("BGN").build());

        assertThat(saved.getStatus()).isEqualTo(MicroCultureStatus.PRELIMINARY);
        assertThat(culture.getGramStain()).isEqualTo("BGN");
    }

    @Test
    void aScientistsCorrectionIsRecordedAndNamedOnTheReport_D3902() {
        UUID scientist = UUID.randomUUID();
        culture.setStatus(MicroCultureStatus.FINAL);
        User user = new User();
        user.setId(scientist);
        user.setFirstName("Test");
        user.setLastName("Biologiste A");
        when(userRepository.findById(scientist)).thenReturn(Optional.of(user));
        when(correctionRepository.findByCultureResult_IdOrderByCorrectedAtDesc(cultureId)).thenReturn(List.of(
            com.example.hms.model.MicroCultureCorrection.builder().cultureResult(culture)
                .correctedAt(java.time.LocalDateTime.now()).correctedByUserId(scientist).reason("Relu").build()));

        MicroCultureResponseDTO corrected = service.updateCulture(cultureId, hospitalId,
            MicroCultureUpdateDTO.builder().notes("Relu").correctionReason("Relu").build());

        assertThat(corrected.getStatus()).isEqualTo(MicroCultureStatus.CORRECTED);
        assertThat(corrected.getCorrectedByName()).isEqualTo("Test Biologiste A");
        verify(correctionRepository).save(any(com.example.hms.model.MicroCultureCorrection.class));
    }

    /* ── isolates + susceptibilities ───────────────────────────────────── */

    @Test
    void isolateOnANoGrowthReportIsRefused() {
        culture.setGrowthResult(MicroGrowthResult.NO_GROWTH);
        MicroIsolateRequestDTO request = MicroIsolateRequestDTO.builder()
            .organismName("Escherichia coli").build();

        assertThatThrownBy(() -> service.addIsolate(cultureId, hospitalId, request))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("no-growth");
    }

    @Test
    void duplicateAntibioticOnAnIsolateIsRefused() {
        MicroIsolate isolate = storedIsolate();
        when(isolateRepository.findById(isolate.getId())).thenReturn(Optional.of(isolate));
        when(susceptibilityRepository.existsByIsolate_IdAndAntibioticNameIgnoreCase(
            isolate.getId(), "Amoxicillin")).thenReturn(true);
        MicroSusceptibilityRequestDTO request = MicroSusceptibilityRequestDTO.builder()
            .antibioticName("Amoxicillin")
            .interpretation(MicroSusceptibilityInterpretation.RESISTANT)
            .build();
        UUID isolateId = isolate.getId();

        assertThatThrownBy(() -> service.addSusceptibility(cultureId, isolateId, hospitalId, request))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("already recorded");
    }

    @Test
    void isolateOfAnotherCultureIs404() {
        MicroIsolate foreign = MicroIsolate.builder()
            .cultureResult(MicroCultureResult.builder().build())
            .organismName("Klebsiella pneumoniae")
            .build();
        foreign.getCultureResult().setId(UUID.randomUUID());
        foreign.setId(UUID.randomUUID());
        when(isolateRepository.findById(foreign.getId())).thenReturn(Optional.of(foreign));
        MicroIsolateRequestDTO request = MicroIsolateRequestDTO.builder()
            .organismName("Klebsiella pneumoniae").build();
        UUID foreignIsolateId = foreign.getId();

        assertThatThrownBy(() -> service.updateIsolate(cultureId, foreignIsolateId, hospitalId, request))
            .isInstanceOf(ResourceNotFoundException.class)
            .hasFieldOrPropertyWithValue("messageKey", "microculture.isolate.notFound");
    }

    /* ── reads ─────────────────────────────────────────────────────────── */

    @Test
    void cultureReadIs404ForAForeignScope() {
        UUID foreignScope = UUID.randomUUID();

        assertThatThrownBy(() -> service.getCulture(cultureId, foreignScope))
            .isInstanceOf(ResourceNotFoundException.class)
            .hasFieldOrPropertyWithValue("messageKey", "microculture.culture.notFound");
    }

    @Test
    void patientListIs404WhenTheScopedCallerHasNoRegistration() {
        UUID foreignScope = UUID.randomUUID();
        UUID patientId = patient.getId();
        // The scope decision lives in PatientChartAccess (tested there, including
        // that unknown and unregistered are indistinguishable); this asserts the
        // culture list propagates it instead of returning an empty list.
        when(patientChartAccess.require(patientId, foreignScope))
            .thenThrow(new ResourceNotFoundException("patient.notFound", patientId));

        assertThatThrownBy(() -> service.getForPatient(patientId, foreignScope))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void hospitalListRequiresScope() {
        assertThatThrownBy(() -> service.getForHospital(null, null,
            org.springframework.data.domain.PageRequest.of(0, 20)))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("active hospital");
    }

    /* ── happy paths (the guards above are only half the service) ──────── */

    @Test
    void createLinksTheSpecimenWhenItBelongsToTheOrder() {
        com.example.hms.model.LabSpecimen specimen = com.example.hms.model.LabSpecimen.builder()
            .labOrder(order)
            .accessionNumber("ACC-20260822-00001")
            .build();
        specimen.setId(UUID.randomUUID());
        when(specimenRepository.findById(specimen.getId())).thenReturn(Optional.of(specimen));
        MicroCultureRequestDTO request = MicroCultureRequestDTO.builder()
            .labOrderId(orderId)
            .specimenId(specimen.getId())
            .build();

        MicroCultureResponseDTO created = service.createCulture(hospitalId, null, request);

        assertThat(created.getSpecimenId()).isEqualTo(specimen.getId());
        assertThat(created.getSpecimenAccessionNumber()).isEqualTo("ACC-20260822-00001");
    }

    @Test
    void createRefusesASpecimenFromAnotherOrder() {
        LabOrder otherOrder = LabOrder.builder().hospital(hospital).patient(patient).build();
        otherOrder.setId(UUID.randomUUID());
        com.example.hms.model.LabSpecimen specimen = com.example.hms.model.LabSpecimen.builder()
            .labOrder(otherOrder)
            .build();
        specimen.setId(UUID.randomUUID());
        when(specimenRepository.findById(specimen.getId())).thenReturn(Optional.of(specimen));
        MicroCultureRequestDTO request = MicroCultureRequestDTO.builder()
            .labOrderId(orderId)
            .specimenId(specimen.getId())
            .build();

        assertThatThrownBy(() -> service.createCulture(hospitalId, null, request))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("different lab order");
    }

    @Test
    void addIsolateNumbersItselfAfterTheExistingOnes() {
        culture.setGrowthResult(MicroGrowthResult.GROWTH);
        when(isolateRepository.countByCultureResult_Id(cultureId)).thenReturn(2L);
        MicroIsolateRequestDTO request = MicroIsolateRequestDTO.builder()
            .organismName("  Staphylococcus aureus  ")
            .growthQuantity("moderate")
            .build();

        service.addIsolate(cultureId, hospitalId, request);

        org.mockito.ArgumentCaptor<MicroIsolate> captor =
            org.mockito.ArgumentCaptor.forClass(MicroIsolate.class);
        verify(isolateRepository).save(captor.capture());
        assertThat(captor.getValue().getIsolateNumber()).isEqualTo(3);
        assertThat(captor.getValue().getOrganismName()).isEqualTo("Staphylococcus aureus");
        assertThat(captor.getValue().getGrowthQuantity()).isEqualTo("moderate");
    }

    @Test
    void updateIsolateRewritesItsFields() {
        MicroIsolate isolate = storedIsolate();
        when(isolateRepository.findById(isolate.getId())).thenReturn(Optional.of(isolate));
        MicroIsolateRequestDTO request = MicroIsolateRequestDTO.builder()
            .organismName("Escherichia coli (ESBL)")
            .organismCode("ESBL-EC")
            .isolateNumber(2)
            .build();

        service.updateIsolate(cultureId, isolate.getId(), hospitalId, request);

        assertThat(isolate.getOrganismName()).isEqualTo("Escherichia coli (ESBL)");
        assertThat(isolate.getOrganismCode()).isEqualTo("ESBL-EC");
        assertThat(isolate.getIsolateNumber()).isEqualTo(2);
    }

    @Test
    void deleteIsolateRemovesItsSusceptibilityRowsExplicitly() {
        MicroIsolate isolate = storedIsolate();
        when(isolateRepository.findById(isolate.getId())).thenReturn(Optional.of(isolate));
        MicroSusceptibility row = MicroSusceptibility.builder()
            .isolate(isolate)
            .antibioticName("Amoxicillin")
            .interpretation(MicroSusceptibilityInterpretation.RESISTANT)
            .build();
        row.setId(UUID.randomUUID());
        when(susceptibilityRepository.findByIsolate_IdInOrderByAntibioticNameAsc(List.of(isolate.getId())))
            .thenReturn(List.of(row));

        service.deleteIsolate(cultureId, isolate.getId(), hospitalId, null);

        // The H2 test schema carries no ON DELETE CASCADE, so the service
        // must delete the children itself.
        verify(susceptibilityRepository).deleteAll(List.of(row));
        verify(isolateRepository).delete(isolate);
    }

    @Test
    void addSusceptibilityStoresTheRow() {
        MicroIsolate isolate = storedIsolate();
        when(isolateRepository.findById(isolate.getId())).thenReturn(Optional.of(isolate));
        MicroSusceptibilityRequestDTO request = MicroSusceptibilityRequestDTO.builder()
            .antibioticName(" Ciprofloxacin ")
            .method(com.example.hms.enums.MicroSusceptibilityMethod.MIC)
            .micValue("<=0.25")
            .interpretation(MicroSusceptibilityInterpretation.SUSCEPTIBLE)
            .build();

        service.addSusceptibility(cultureId, isolate.getId(), hospitalId, request);

        org.mockito.ArgumentCaptor<MicroSusceptibility> captor =
            org.mockito.ArgumentCaptor.forClass(MicroSusceptibility.class);
        verify(susceptibilityRepository).save(captor.capture());
        assertThat(captor.getValue().getAntibioticName()).isEqualTo("Ciprofloxacin");
        assertThat(captor.getValue().getMicValue()).isEqualTo("<=0.25");
        assertThat(captor.getValue().getInterpretation())
            .isEqualTo(MicroSusceptibilityInterpretation.SUSCEPTIBLE);
    }

    @Test
    void deleteSusceptibilityIs404ForARowOfAnotherIsolate() {
        MicroIsolate isolate = storedIsolate();
        when(isolateRepository.findById(isolate.getId())).thenReturn(Optional.of(isolate));
        MicroIsolate otherIsolate = storedIsolate();
        MicroSusceptibility foreignRow = MicroSusceptibility.builder()
            .isolate(otherIsolate)
            .antibioticName("Amoxicillin")
            .interpretation(MicroSusceptibilityInterpretation.RESISTANT)
            .build();
        foreignRow.setId(UUID.randomUUID());
        when(susceptibilityRepository.findById(foreignRow.getId())).thenReturn(Optional.of(foreignRow));
        UUID isolateId = isolate.getId();
        UUID rowId = foreignRow.getId();

        assertThatThrownBy(() -> service.deleteSusceptibility(cultureId, isolateId, rowId, hospitalId, null))
            .isInstanceOf(ResourceNotFoundException.class)
            .hasFieldOrPropertyWithValue("messageKey", "microculture.susceptibility.notFound");
    }

    @Test
    void deleteSusceptibilityRemovesTheRow() {
        MicroIsolate isolate = storedIsolate();
        when(isolateRepository.findById(isolate.getId())).thenReturn(Optional.of(isolate));
        MicroSusceptibility row = MicroSusceptibility.builder()
            .isolate(isolate)
            .antibioticName("Amoxicillin")
            .interpretation(MicroSusceptibilityInterpretation.RESISTANT)
            .build();
        row.setId(UUID.randomUUID());
        when(susceptibilityRepository.findById(row.getId())).thenReturn(Optional.of(row));

        service.deleteSusceptibility(cultureId, isolate.getId(), row.getId(), hospitalId, null);

        verify(susceptibilityRepository).delete(row);
    }

    @Test
    void dtoAssemblesTheFullReportTree() {
        order.setLabTestDefinition(com.example.hms.model.LabTestDefinition.builder().culture(true)
            .name("Blood Culture").build());
        hospital.setName("CHU Ouaga");
        User reporterUser = new User();
        reporterUser.setFirstName("Fatou");
        reporterUser.setLastName("Zongo");
        Staff reporter = Staff.builder().user(reporterUser).build();
        culture.setReportedByStaff(reporter);
        UUID finalizerId = UUID.randomUUID();
        User finalizer = new User();
        finalizer.setFirstName("Ali");
        finalizer.setLastName("Sanou");
        when(userRepository.findById(finalizerId)).thenReturn(Optional.of(finalizer));
        culture.setFinalizedByUserId(finalizerId);

        MicroIsolate isolate = storedIsolate();
        MicroSusceptibility row = MicroSusceptibility.builder()
            .isolate(isolate)
            .antibioticName("Ciprofloxacin")
            .interpretation(MicroSusceptibilityInterpretation.SUSCEPTIBLE)
            .build();
        row.setId(UUID.randomUUID());
        when(isolateRepository.findByCultureResult_IdOrderByIsolateNumberAscCreatedAtAsc(cultureId))
            .thenReturn(List.of(isolate));
        when(susceptibilityRepository.findByIsolate_IdInOrderByAntibioticNameAsc(List.of(isolate.getId())))
            .thenReturn(List.of(row));

        MicroCultureResponseDTO dto = service.getCulture(cultureId, hospitalId);

        assertThat(dto.getLabTestName()).isEqualTo("Blood Culture");
        assertThat(dto.getHospitalName()).isEqualTo("CHU Ouaga");
        assertThat(dto.getReportedByName()).isEqualTo("Fatou Zongo");
        assertThat(dto.getFinalizedByName()).isEqualTo("Ali Sanou");
        assertThat(dto.getIsolates()).hasSize(1);
        assertThat(dto.getIsolates().get(0).getOrganismName()).isEqualTo("Escherichia coli");
        assertThat(dto.getIsolates().get(0).getSusceptibilities()).hasSize(1);
        assertThat(dto.getIsolates().get(0).getSusceptibilities().get(0).getAntibioticName())
            .isEqualTo("Ciprofloxacin");
    }

    @Test
    void hospitalListMapsThePage() {
        when(cultureRepository.findForHospital(eq(hospitalId), eq(null), any()))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(culture)));

        org.springframework.data.domain.Page<MicroCultureResponseDTO> page =
            service.getForHospital(hospitalId, null, org.springframework.data.domain.PageRequest.of(0, 20));

        assertThat(page.getContent()).hasSize(1);
        assertThat(page.getContent().get(0).getId()).isEqualTo(cultureId);
    }

    @Test
    void patientListReturnsNewestFirstFromTheRepository() {
        when(cultureRepository.findForPatient(patient.getId(), hospitalId)).thenReturn(List.of(culture));

        List<MicroCultureResponseDTO> list = service.getForPatient(patient.getId(), hospitalId);

        assertThat(list).hasSize(1);
        assertThat(list.get(0).getId()).isEqualTo(cultureId);
    }

    @Test
    void preliminaryUpdateAppliesFieldsWithoutACorrectionStamp() {
        MicroCultureUpdateDTO update = MicroCultureUpdateDTO.builder()
            .specimenSource("Urine — midstream")
            .gramStain("GNR")
            .growthResult(MicroGrowthResult.GROWTH)
            .notes("Repeat requested")
            .collectedAt(java.time.LocalDateTime.now().minusHours(2))
            .build();

        MicroCultureResponseDTO updated = service.updateCulture(cultureId, hospitalId, update);

        assertThat(updated.getStatus()).isEqualTo(MicroCultureStatus.PRELIMINARY);
        assertThat(culture.getSpecimenSource()).isEqualTo("Urine — midstream");
        assertThat(culture.getGramStain()).isEqualTo("GNR");
        assertThat(culture.getGrowthResult()).isEqualTo(MicroGrowthResult.GROWTH);
        assertThat(culture.getCorrectedAt()).isNull();
    }

    @Test
    void markingNoGrowthWhileIsolatesExistIsRefused() {
        when(isolateRepository.countByCultureResult_Id(cultureId)).thenReturn(1L);
        MicroCultureUpdateDTO update = MicroCultureUpdateDTO.builder()
            .growthResult(MicroGrowthResult.NO_GROWTH)
            .build();

        assertThatThrownBy(() -> service.updateCulture(cultureId, hospitalId, update))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("Remove the isolates first");
    }

    @Test
    void positiveFinalizeWithNoResolvableOrderingUserSkipsNotificationQuietly() {
        order.setOrderingStaff(Staff.builder().build()); // staff row with no user account
        culture.setGrowthResult(MicroGrowthResult.GROWTH);
        when(isolateRepository.countByCultureResult_Id(cultureId)).thenReturn(1L);

        MicroCultureResponseDTO finalized = service.finalizeCulture(cultureId, hospitalId, null);

        // Best-effort by policy: the clinical write must survive a
        // notification dead end.
        assertThat(finalized.getStatus()).isEqualTo(MicroCultureStatus.FINAL);
        verify(notificationService, never()).created(anyString(), anyString(), anyString());
    }

    /* ── QA CX-009: a validated report says what its organisms say ─────── */

    private MicroIsolate onlyIsolate() {
        MicroIsolate isolate = MicroIsolate.builder().cultureResult(culture).isolateNumber(1)
            .organismName("Escherichia coli").build();
        isolate.setId(UUID.randomUUID());
        when(isolateRepository.findById(isolate.getId())).thenReturn(Optional.of(isolate));
        when(isolateRepository.findByCultureResult_IdOrderByIsolateNumberAscCreatedAtAsc(cultureId))
            .thenReturn(List.of(isolate));
        when(isolateRepository.countByCultureResult_Id(cultureId)).thenReturn(1L);
        return isolate;
    }

    @Test
    void removingTheLastIsolateOfAValidatedGrowthReportIsRefusedOnTheOutcome_CX009() {
        culture.setStatus(MicroCultureStatus.CORRECTED);
        culture.setGrowthResult(MicroGrowthResult.GROWTH);
        UUID isolateId = onlyIsolate().getId();

        assertThatThrownBy(() -> service.deleteIsolate(cultureId, isolateId, hospitalId, "Mauvais germe"))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                refused -> assertThat(refused.getField()).isEqualTo("growthResult"))
            .hasMessageContaining("only organism");
        verify(isolateRepository, never()).delete(any(MicroIsolate.class));
    }

    @Test
    void aPreliminaryReportStillRemovesItsLastIsolateFreely_CX009() {
        culture.setGrowthResult(MicroGrowthResult.GROWTH);
        MicroIsolate isolate = onlyIsolate();

        service.deleteIsolate(cultureId, isolate.getId(), hospitalId, null);

        verify(isolateRepository).delete(isolate);
        verify(correctionRepository, never()).save(any());
    }

    @Test
    void mixedFloraOrContaminatedNeedNoOrganism_CX009() {
        for (MicroGrowthResult outcome : List.of(MicroGrowthResult.MIXED_FLORA, MicroGrowthResult.CONTAMINATED)) {
            culture.setStatus(MicroCultureStatus.FINAL);
            culture.setGrowthResult(outcome);
            MicroIsolate isolate = onlyIsolate();

            service.deleteIsolate(cultureId, isolate.getId(), hospitalId, "Correction");

            verify(isolateRepository).delete(isolate);
            org.mockito.Mockito.clearInvocations(isolateRepository);
        }
    }

    @Test
    void removingASusceptibilityOfTheOnlyIsolateIsNotRefused_CX009() {
        culture.setStatus(MicroCultureStatus.FINAL);
        culture.setGrowthResult(MicroGrowthResult.GROWTH);
        MicroIsolate isolate = onlyIsolate();
        MicroSusceptibility row = MicroSusceptibility.builder().isolate(isolate).antibioticName("Ciprofloxacin").build();
        row.setId(UUID.randomUUID());
        when(susceptibilityRepository.findById(row.getId())).thenReturn(Optional.of(row));

        MicroCultureResponseDTO after =
            service.deleteSusceptibility(cultureId, isolate.getId(), row.getId(), hospitalId, "Mauvaise ligne");

        verify(susceptibilityRepository).delete(row);
        assertThat(after.getStatus()).isEqualTo(MicroCultureStatus.CORRECTED);
    }

    @Test
    void removeIsolatesIsAcceptedOnlyWithAValidatedNoGrowth_CX009() {
        MicroCultureUpdateDTO onPreliminary = MicroCultureUpdateDTO.builder()
            .growthResult(MicroGrowthResult.NO_GROWTH).removeIsolates(Boolean.TRUE).build();
        assertThatThrownBy(() -> service.updateCulture(cultureId, hospitalId, onPreliminary))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);

        culture.setStatus(MicroCultureStatus.FINAL);
        culture.setGrowthResult(MicroGrowthResult.GROWTH);
        MicroCultureUpdateDTO wrongOutcome = MicroCultureUpdateDTO.builder()
            .growthResult(MicroGrowthResult.CONTAMINATED).removeIsolates(Boolean.TRUE).correctionReason("r").build();
        assertThatThrownBy(() -> service.updateCulture(cultureId, hospitalId, wrongOutcome))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
        verify(isolateRepository, never()).delete(any(MicroIsolate.class));
    }

    @Test
    void aCorrectionThatMakesAReportPositiveNotifiesTheOrderingProvider_CX009() {
        culture.setStatus(MicroCultureStatus.FINAL);
        culture.setGrowthResult(MicroGrowthResult.NO_GROWTH);

        service.addIsolate(cultureId, hospitalId, MicroIsolateRequestDTO.builder()
            .organismName("Escherichia coli").correctionReason("Pousse tardive").build());

        assertThat(culture.getGrowthResult()).isEqualTo(MicroGrowthResult.GROWTH);
        // QA r81 D4156: the isolate has no susceptibility, so the notice does not claim any.
        verify(notificationService).createNotification(eq("microculture.positive.notification.noSusceptibility"), any(),
            eq("dr.traore"), eq("POSITIVE_CULTURE_RESULT"));
    }

    @Test
    void aCorrectionThatWithdrawsAPositiveNotifiesTheOrderingProvider_CX009() {
        culture.setStatus(MicroCultureStatus.FINAL);
        culture.setGrowthResult(MicroGrowthResult.GROWTH);
        onlyIsolate();

        service.updateCulture(cultureId, hospitalId, MicroCultureUpdateDTO.builder()
            .growthResult(MicroGrowthResult.NO_GROWTH).removeIsolates(Boolean.TRUE)
            .correctionReason("Contamination").build());

        verify(notificationService).createNotification(eq("microculture.corrected.notification"), any(),
            eq("dr.traore"), eq("CORRECTED_CULTURE_RESULT"));
    }

    @Test
    void anUnchangedOutcomeNotifiesNobody_CX009() {
        culture.setStatus(MicroCultureStatus.FINAL);
        culture.setGrowthResult(MicroGrowthResult.GROWTH);
        onlyIsolate();

        service.updateCulture(cultureId, hospitalId, MicroCultureUpdateDTO.builder()
            .growthResult(MicroGrowthResult.GROWTH).notes("note").correctionReason("Note").build());

        verify(notificationService, never()).createNotification(anyString(), any(), anyString(), anyString());
    }

    @Test
    void everyCorrectionLeavesWhatTheReportSaidBefore_CX009() {
        culture.setStatus(MicroCultureStatus.FINAL);
        culture.setGrowthResult(MicroGrowthResult.GROWTH);
        culture.setGramStain("BGN");
        onlyIsolate();

        service.updateCulture(cultureId, hospitalId, MicroCultureUpdateDTO.builder()
            .gramStain("CGP").correctionReason("Relecture").build());

        org.mockito.ArgumentCaptor<com.example.hms.model.MicroCultureCorrection> row =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.model.MicroCultureCorrection.class);
        verify(correctionRepository).save(row.capture());
        assertThat(row.getValue().getStatusBefore()).isEqualTo(MicroCultureStatus.FINAL);
        assertThat(row.getValue().getGramStainBefore()).isEqualTo("BGN");
        assertThat(row.getValue().getIsolatesBefore()).contains("Escherichia coli");
        assertThat(row.getValue().getReason()).isEqualTo("Relecture");
    }
}
