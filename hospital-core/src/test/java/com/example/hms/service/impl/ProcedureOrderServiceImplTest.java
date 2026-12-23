package com.example.hms.service.impl;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.enums.ProcedureOrderStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.ProcedureOrder;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.procedure.ProcedureOrderRequestDTO;
import com.example.hms.payload.dto.procedure.ProcedureOrderResponseDTO;
import com.example.hms.payload.dto.procedure.ProcedureOrderUpdateDTO;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.ProcedureOrderRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.PatientSubjectReadGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import java.util.Map;
import java.util.Set;

@ExtendWith(MockitoExtension.class)
class ProcedureOrderServiceImplTest {

    @Mock private ProcedureOrderRepository procedureOrderRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private EncounterRepository encounterRepository;
    @Mock private com.example.hms.utility.RoleValidator roleValidator;
    @Mock private com.example.hms.repository.PatientHospitalRegistrationRepository registrationRepository;
    @Mock private com.example.hms.service.recordaccess.RecordAccessPolicy recordAccessPolicy;
    @Mock private com.example.hms.service.recordaccess.CrossHospitalReachRecorder reachRecorder;

    @InjectMocks private ProcedureOrderServiceImpl service;

    /**
     * The real subject guard. These tests set no authentication, so it waves
     * every read through, as it does for any caller that is not patient-only;
     * the patient cases are in PatientSubjectReadGuardTest and the
     * per-service ownership tests.
     */
    @Spy
    private PatientSubjectReadGuard subjectReadGuard =
        new PatientSubjectReadGuard(mock(ControllerAuthUtils.class), mock(PatientRepository.class));

    private UUID patientId, hospitalId, staffId, orderId;
    private Patient patient;
    private Hospital hospital;
    private Staff staff;

    @BeforeEach
    void setUp() {
        patientId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        staffId = UUID.randomUUID();
        orderId = UUID.randomUUID();
        patient = new Patient(); patient.setId(patientId); patient.setFirstName("Jane"); patient.setLastName("Doe");
        hospital = new Hospital(); hospital.setId(hospitalId); hospital.setName("Test Hospital");
        staff = new Staff(); staff.setId(staffId);
    }

    private ProcedureOrder buildOrder(ProcedureOrderStatus status) {
        ProcedureOrder o = ProcedureOrder.builder()
            .patient(patient).hospital(hospital).orderingProvider(staff)
            .procedureName("Appendectomy").status(status).build();
        o.setId(orderId);
        return o;
    }

    @Test void createProcedureOrder_success() {
        ProcedureOrderRequestDTO r = new ProcedureOrderRequestDTO();
        r.setPatientId(patientId); r.setHospitalId(hospitalId);
        r.setProcedureName("Appendectomy"); r.setProcedureCode("44970");
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> { ProcedureOrder o = i.getArgument(0); o.setId(orderId); return o; });
        ProcedureOrderResponseDTO result = service.createProcedureOrder(r, staffId);
        assertThat(result).isNotNull();
        assertThat(result.getStatus()).isEqualTo(ProcedureOrderStatus.ORDERED);
        assertThat(result.getProcedureName()).isEqualTo("Appendectomy");
    }

    @Test void createProcedureOrder_patientNotFound() {
        ProcedureOrderRequestDTO r = new ProcedureOrderRequestDTO();
        r.setPatientId(patientId); r.setHospitalId(hospitalId);
        when(patientRepository.findById(patientId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.createProcedureOrder(r, staffId)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void createProcedureOrder_atAnotherHospital_answersAsAMissingHospital() {
        ProcedureOrderRequestDTO r = new ProcedureOrderRequestDTO();
        r.setPatientId(patientId); r.setHospitalId(hospitalId);
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
        assertThatThrownBy(() -> service.createProcedureOrder(r, staffId))
            .isInstanceOfSatisfying(ResourceNotFoundException.class, e -> {
                assertThat(e.getMessageKey()).isEqualTo("hospital.notFound");
                assertThat(e.getMessage()).isEqualTo(new ResourceNotFoundException("hospital.notFound", hospitalId).getMessage());
            });
        verify(patientRepository, never()).findById(any());
        verify(procedureOrderRepository, never()).save(any());
    }

    @Test void createProcedureOrder_forAPatientRegisteredElsewhere_answersAsAMissingPatient() {
        ProcedureOrderRequestDTO r = new ProcedureOrderRequestDTO();
        r.setPatientId(patientId); r.setHospitalId(hospitalId);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(false);
        assertThatThrownBy(() -> service.createProcedureOrder(r, staffId))
            .isInstanceOfSatisfying(ResourceNotFoundException.class, e -> {
                assertThat(e.getMessageKey()).isEqualTo("patient.notFound");
                assertThat(e.getMessage()).isEqualTo(new ResourceNotFoundException("patient.notFound", patientId).getMessage());
            });
        verify(patientRepository, never()).findById(any());
        verify(procedureOrderRepository, never()).save(any());
    }

    @Test void createProcedureOrder_atTheActingHospital_forARegisteredPatient_proceeds() {
        ProcedureOrderRequestDTO r = new ProcedureOrderRequestDTO();
        r.setPatientId(patientId); r.setHospitalId(hospitalId);
        r.setProcedureName("Appendectomy");
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> { ProcedureOrder o = i.getArgument(0); o.setId(orderId); return o; });
        assertThat(service.createProcedureOrder(r, staffId).getHospitalId()).isEqualTo(hospitalId);
    }

    @Test void createProcedureOrder_againstAnotherHospitalsEncounter_answersAsAMissingEncounter() {
        ProcedureOrderRequestDTO r = new ProcedureOrderRequestDTO();
        r.setPatientId(patientId); r.setHospitalId(hospitalId); r.setProcedureName("Appendectomy");
        UUID encounterId = UUID.randomUUID();
        r.setEncounterId(encounterId);
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        com.example.hms.model.Hospital elsewhere = new com.example.hms.model.Hospital();
        elsewhere.setId(UUID.randomUUID());
        com.example.hms.model.Encounter foreign = new com.example.hms.model.Encounter();
        foreign.setId(encounterId); foreign.setHospital(elsewhere); foreign.setPatient(patient);

        when(encounterRepository.findById(encounterId)).thenReturn(Optional.empty());
        String missing = org.assertj.core.api.Assertions.catchThrowableOfType(ResourceNotFoundException.class,
            () -> service.createProcedureOrder(r, staffId)).getMessage();
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(foreign));
        String refused = org.assertj.core.api.Assertions.catchThrowableOfType(ResourceNotFoundException.class,
            () -> service.createProcedureOrder(r, staffId)).getMessage();

        assertThat(refused).isEqualTo(missing);
        verify(procedureOrderRepository, never()).save(any());
    }

    @Test void createProcedureOrder_againstThePatientsOwnEncounterHere_attachesIt() {
        ProcedureOrderRequestDTO r = new ProcedureOrderRequestDTO();
        r.setPatientId(patientId); r.setHospitalId(hospitalId); r.setProcedureName("Appendectomy");
        UUID encounterId = UUID.randomUUID();
        r.setEncounterId(encounterId);
        com.example.hms.model.Encounter own = new com.example.hms.model.Encounter();
        own.setId(encounterId); own.setHospital(hospital); own.setPatient(patient);
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(encounterRepository.findById(encounterId)).thenReturn(Optional.of(own));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> { ProcedureOrder o = i.getArgument(0); o.setId(orderId); return o; });

        service.createProcedureOrder(r, staffId);
        org.mockito.ArgumentCaptor<ProcedureOrder> saved = org.mockito.ArgumentCaptor.forClass(ProcedureOrder.class);
        verify(procedureOrderRepository).save(saved.capture());
        assertThat(saved.getValue().getEncounter()).isSameAs(own);
    }

    @Test void createProcedureOrder_resolvesTheOrderingClinicianFromTheirUserId() {
        ProcedureOrderRequestDTO r = new ProcedureOrderRequestDTO();
        r.setPatientId(patientId); r.setHospitalId(hospitalId); r.setProcedureName("Appendectomy");
        UUID callerUserId = UUID.randomUUID();
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(callerUserId)).thenReturn(Optional.empty());
        when(staffRepository.findByUserIdAndHospitalId(callerUserId, hospitalId)).thenReturn(Optional.of(staff));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> { ProcedureOrder o = i.getArgument(0); o.setId(orderId); return o; });

        service.createProcedureOrder(r, callerUserId);

        org.mockito.ArgumentCaptor<ProcedureOrder> saved = org.mockito.ArgumentCaptor.forClass(ProcedureOrder.class);
        verify(procedureOrderRepository).save(saved.capture());
        assertThat(saved.getValue().getOrderingProvider()).isSameAs(staff);
    }

    @Test void getProcedureOrder_success() {
        when(procedureOrderRepository.findById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.ORDERED)));
        ProcedureOrderResponseDTO result = service.getProcedureOrder(orderId);
        assertThat(result).isNotNull();
        assertThat(result.getId()).isEqualTo(orderId);
    }

    @Test void getProcedureOrder_notFound() {
        when(procedureOrderRepository.findById(orderId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getProcedureOrder(orderId)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void getProcedureOrdersForPatient() {
        when(procedureOrderRepository.findByPatient_IdOrderByOrderedAtDesc(patientId)).thenReturn(List.of(buildOrder(ProcedureOrderStatus.ORDERED)));
        assertThat(service.getProcedureOrdersForPatient(patientId)).hasSize(1);
    }

    @Test void getProcedureOrdersForHospital_withStatus() {
        when(procedureOrderRepository.findByHospital_IdAndStatusOrderByScheduledDatetimeAsc(hospitalId, ProcedureOrderStatus.SCHEDULED))
            .thenReturn(List.of(buildOrder(ProcedureOrderStatus.SCHEDULED)));
        assertThat(service.getProcedureOrdersForHospital(hospitalId, ProcedureOrderStatus.SCHEDULED)).hasSize(1);
    }

    @Test void getProcedureOrdersOrderedBy() {
        when(procedureOrderRepository.findByOrderingProvider_IdOrderByOrderedAtDesc(staffId)).thenReturn(List.of());
        assertThat(service.getProcedureOrdersOrderedBy(staffId)).isEmpty();
    }

    @Test void getProcedureOrdersScheduledBetween() {
        LocalDateTime start = LocalDateTime.now(); LocalDateTime end = start.plusDays(7);
        when(procedureOrderRepository.findByHospital_IdAndScheduledDatetimeBetween(hospitalId, start, end)).thenReturn(List.of());
        assertThat(service.getProcedureOrdersScheduledBetween(hospitalId, start, end)).isEmpty();
    }

    @Test void updateProcedureOrder_success() {
        ProcedureOrderUpdateDTO u = new ProcedureOrderUpdateDTO();
        u.setStatus(ProcedureOrderStatus.COMPLETED);
        u.setProcedureConfirmed(true);
        u.setOperativeNote("Review complete");
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.IN_PROGRESS)));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        com.example.hms.service.billing.CancelledOrderBilling billing = mock(com.example.hms.service.billing.CancelledOrderBilling.class);
        service.setCancelledOrderBilling(billing);
        ProcedureOrderResponseDTO r = service.updateProcedureOrder(orderId, u);
        assertThat(r.getStatus()).isEqualTo(ProcedureOrderStatus.COMPLETED);
        // QA R116-P2-01: only a cancellation touches the invoice.
        org.mockito.Mockito.verifyNoInteractions(billing);
    }

    @Test void updateProcedureOrder_completedOrder_throws() {
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.COMPLETED)));
        ProcedureOrderUpdateDTO u = new ProcedureOrderUpdateDTO();
        assertThatThrownBy(() -> service.updateProcedureOrder(orderId, u)).isInstanceOf(BusinessException.class);
    }

    @Test void updateProcedureOrder_cancelledOrder_throws() {
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.CANCELLED)));
        ProcedureOrderUpdateDTO u = new ProcedureOrderUpdateDTO();
        assertThatThrownBy(() -> service.updateProcedureOrder(orderId, u)).isInstanceOf(BusinessException.class);
    }

    @Test void updateProcedureOrder_scheduledDateSetsStatus() {
        ProcedureOrderUpdateDTO u = new ProcedureOrderUpdateDTO();
        u.setScheduledDatetime(LocalDateTime.now().plusDays(3));
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.ORDERED)));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        ProcedureOrderResponseDTO r = service.updateProcedureOrder(orderId, u);
        assertThat(r.getStatus()).isEqualTo(ProcedureOrderStatus.SCHEDULED);
    }

    /**
     * QA D857: DOCTOR_A rescheduled a consented order to 01/01/2020 09:00; the
     * PUT answered 200, the order read "Planifié" for 2020 and offered
     * "Débuter la procédure". A past date is refused and nothing changes.
     */
    @Test void d857_aRescheduleToAPastDateIsRefusedAndChangesNothing() {
        ProcedureOrder consented = buildOrder(ProcedureOrderStatus.SCHEDULED);
        consented.setConsentObtained(true);
        LocalDateTime planned = LocalDateTime.now().plusDays(2);
        consented.setScheduledDatetime(planned);
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(consented));
        ProcedureOrderUpdateDTO u = new ProcedureOrderUpdateDTO();
        u.setScheduledDatetime(LocalDateTime.of(2020, 1, 1, 9, 0));

        assertThatThrownBy(() -> service.updateProcedureOrder(orderId, u))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getMessage()).isEqualTo(new BusinessException("procedureOrder.scheduledInPast").getMessage()));
        assertThat(consented.getScheduledDatetime()).isEqualTo(planned);
        assertThat(consented.getStatus()).isEqualTo(ProcedureOrderStatus.SCHEDULED);
        verify(procedureOrderRepository, never()).save(any());
    }

    /** QA D857: the same date re-sent with a consent update is not a reschedule, and passes. */
    @Test void d857_anUnchangedPastDateDoesNotBlockAConsentUpdate() {
        ProcedureOrder order = buildOrder(ProcedureOrderStatus.SCHEDULED);
        LocalDateTime earlier = LocalDateTime.now().minusHours(3);
        order.setScheduledDatetime(earlier);
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(order));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        ProcedureOrderUpdateDTO u = new ProcedureOrderUpdateDTO();
        u.setScheduledDatetime(earlier);
        u.setSiteMarked(true);

        ProcedureOrderResponseDTO r = service.updateProcedureOrder(orderId, u);

        assertThat(r.getSiteMarked()).isTrue();
    }

    /** QA D857: an order placed with a past planned date is refused too. */
    @Test void d857_anOrderPlacedForAPastDateIsRefused() {
        ProcedureOrderRequestDTO r = new ProcedureOrderRequestDTO();
        r.setPatientId(patientId); r.setHospitalId(hospitalId);
        r.setProcedureName("Appendectomy");
        r.setScheduledDatetime(LocalDateTime.of(2020, 1, 1, 9, 0));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));

        assertThatThrownBy(() -> service.createProcedureOrder(r, staffId)).isInstanceOf(BusinessException.class);
        verify(procedureOrderRepository, never()).save(any());
    }

    /**
     * QA D880: a planned date given at creation left the order "Prescrit"
     * (ORDERED); the same date set later by a reschedule makes it "Planifié".
     */
    @Test void d880_aPlannedDateAtCreationMakesTheOrderScheduled() {
        ProcedureOrderRequestDTO r = new ProcedureOrderRequestDTO();
        r.setPatientId(patientId); r.setHospitalId(hospitalId);
        r.setProcedureName("Appendectomy");
        r.setScheduledDatetime(LocalDateTime.now().plusDays(1).withHour(9).withMinute(0));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> { ProcedureOrder o = i.getArgument(0); o.setId(orderId); return o; });

        ProcedureOrderResponseDTO result = service.createProcedureOrder(r, staffId);

        assertThat(result.getStatus()).isEqualTo(ProcedureOrderStatus.SCHEDULED);
    }

    @Test void cancelProcedureOrder_success() {
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.ORDERED)));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        com.example.hms.service.billing.CancelledOrderBilling billing = mock(com.example.hms.service.billing.CancelledOrderBilling.class);
        service.setCancelledOrderBilling(billing);
        ProcedureOrderResponseDTO r = service.cancelProcedureOrder(orderId, "No longer needed");
        assertThat(r.getStatus()).isEqualTo(ProcedureOrderStatus.CANCELLED);
        assertThat(r.getCancellationReason()).isEqualTo("No longer needed");
        // QA R116-P2-01: the cancelled order leaves its draft invoice in the same transaction.
        verify(billing).orderWithdrawn(com.example.hms.service.billing.BillableOrderType.PROCEDURE_ORDER, orderId, hospitalId);
    }

    @Test void cancelProcedureOrder_alreadyCompleted_throws() {
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.COMPLETED)));
        assertThatThrownBy(() -> service.cancelProcedureOrder(orderId, "r")).isInstanceOf(BusinessException.class);
    }

    @Test void cancelProcedureOrder_alreadyCancelled_throws() {
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.CANCELLED)));
        assertThatThrownBy(() -> service.cancelProcedureOrder(orderId, "r")).isInstanceOf(BusinessException.class);
    }

    /** QA D1098 (round 19): every cancel states why, on both cancel paths. */
    @Test void cancelProcedureOrder_refusesABlankReason_D1098() {
        ProcedureOrder order = buildOrder(ProcedureOrderStatus.ORDERED);
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(order));
        assertThatThrownBy(() -> service.cancelProcedureOrder(orderId, " "))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey()).isEqualTo("order.lifecycle.cancelReasonRequired");
        assertThat(order.getStatus()).isEqualTo(ProcedureOrderStatus.ORDERED);
    }

    @Test void updateProcedureOrder_refusesACancelWithoutAReason_D1098() {
        ProcedureOrder order = buildOrder(ProcedureOrderStatus.SCHEDULED);
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(order));
        ProcedureOrderUpdateDTO u = new ProcedureOrderUpdateDTO();
        u.setStatus(ProcedureOrderStatus.CANCELLED);
        assertThatThrownBy(() -> service.updateProcedureOrder(orderId, u))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).getMessageKey()).isEqualTo("order.lifecycle.cancelReasonRequired");
        assertThat(order.getStatus()).isEqualTo(ProcedureOrderStatus.SCHEDULED);
        verify(procedureOrderRepository, never()).save(any());
    }

    @Test void getPendingConsentOrders() {
        ProcedureOrder o = buildOrder(ProcedureOrderStatus.SCHEDULED);
        o.setConsentObtained(false);
        when(procedureOrderRepository.findByHospital_IdAndStatusAndConsentObtainedFalse(hospitalId, ProcedureOrderStatus.SCHEDULED)).thenReturn(List.of(o));
        assertThat(service.getPendingConsentOrders(hospitalId)).hasSize(1);
    }

    // ── Tenant isolation tests ──

    @Test void getProcedureOrder_crossHospital_throws404() {
        UUID otherHospId = UUID.randomUUID();
        when(procedureOrderRepository.findById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.ORDERED)));
        when(roleValidator.requireActiveHospitalId()).thenReturn(otherHospId);

        assertThatThrownBy(() -> service.getProcedureOrder(orderId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test void getProcedureOrder_sameHospital_success() {
        when(procedureOrderRepository.findById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.ORDERED)));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        ProcedureOrderResponseDTO result = service.getProcedureOrder(orderId);
        assertThat(result).isNotNull();
    }

    @Test void getProcedureOrdersForPatient_scopedToTheReadableSet() {
        UUID activeHospId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(activeHospId))).thenReturn(Set.of(activeHospId));
        when(procedureOrderRepository.findByPatient_IdAndHospital_IdInOrderByOrderedAtDesc(patientId, Set.of(activeHospId))).thenReturn(List.of());

        assertThat(service.getProcedureOrdersForPatient(patientId)).isEmpty();
    }

    @Test void getProcedureOrdersForPatient_followsThePatientAndAccountsTheReach() {
        // E9 #59b — an appendectomy ordered at Hôpital B is on the list at
        // Hôpital A when the policy reads B for this patient; accounted.
        UUID otherHospitalId = UUID.randomUUID();
        Hospital other = new Hospital(); other.setId(otherHospitalId); other.setName("Hôpital B");
        ProcedureOrder foreign = ProcedureOrder.builder()
            .patient(patient).hospital(other).orderingProvider(staff)
            .procedureName("Appendectomy").status(ProcedureOrderStatus.COMPLETED).build();
        foreign.setId(UUID.randomUUID());
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(recordAccessPolicy.readableHospitalIds(any(), eq(patientId), eq(hospitalId))).thenReturn(Set.of(hospitalId, otherHospitalId));
        when(procedureOrderRepository.findByPatient_IdAndHospital_IdInOrderByOrderedAtDesc(patientId, Set.of(hospitalId, otherHospitalId)))
            .thenReturn(List.of(buildOrder(ProcedureOrderStatus.ORDERED), foreign));

        assertThat(service.getProcedureOrdersForPatient(patientId)).extracting(ProcedureOrderResponseDTO::getId)
            .containsExactly(orderId, foreign.getId());
        verify(reachRecorder).recordReach(eq(patientId), eq(hospitalId), any(), isNull(),
            eq(Map.of(otherHospitalId.toString(), 1L)), anyString());
    }

    @Test void getProcedureOrdersForHospital_scopedOverridesParam() {
        UUID activeHospId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(procedureOrderRepository.findByHospital_IdOrderByOrderedAtDesc(activeHospId)).thenReturn(List.of());

        assertThat(service.getProcedureOrdersForHospital(hospitalId, null)).isEmpty();
    }

    @Test void getProcedureOrdersOrderedBy_scopedToHospital() {
        UUID activeHospId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(procedureOrderRepository.findByOrderingProvider_IdAndHospital_IdOrderByOrderedAtDesc(staffId, activeHospId)).thenReturn(List.of());

        assertThat(service.getProcedureOrdersOrderedBy(staffId)).isEmpty();
    }

    @Test void getProcedureOrdersScheduledBetween_scopedOverridesParam() {
        UUID activeHospId = UUID.randomUUID();
        LocalDateTime start = LocalDateTime.now(); LocalDateTime end = start.plusDays(7);
        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(procedureOrderRepository.findByHospital_IdAndScheduledDatetimeBetween(activeHospId, start, end)).thenReturn(List.of());

        assertThat(service.getProcedureOrdersScheduledBetween(hospitalId, start, end)).isEmpty();
    }

    @Test void getPendingConsentOrders_scopedOverridesParam() {
        UUID activeHospId = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(activeHospId);
        when(procedureOrderRepository.findByHospital_IdAndStatusAndConsentObtainedFalse(activeHospId, ProcedureOrderStatus.SCHEDULED)).thenReturn(List.of());

        assertThat(service.getPendingConsentOrders(hospitalId)).isEmpty();
    }

    // ── Product decision 2026-10-28: a procedure order belongs to the clinician who placed it ──

    /** The ordering clinician: a staff record with its own user. */
    private Staff orderer() {
        com.example.hms.model.User user = new com.example.hms.model.User();
        user.setId(UUID.randomUUID());
        staff.setUser(user);
        staff.setHospital(hospital);
        return staff;
    }

    /** Another clinician of the same hospital, signed in. */
    private Staff signInAsColleague() {
        Staff colleague = new Staff();
        colleague.setId(UUID.randomUUID());
        com.example.hms.security.CallerIdentityTestSupport.actAs(colleague, hospital);
        return colleague;
    }

    @org.junit.jupiter.api.AfterEach
    void signOut() {
        com.example.hms.security.CallerIdentityTestSupport.clear();
        com.example.hms.security.context.HospitalContextHolder.clear();
        com.example.hms.utility.MessageUtil.setMessageSource(null);
        org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
    }

    @Test void decision20261028_theOrderingClinicianCancelsTheirOwnOrder() {
        Staff author = orderer();
        com.example.hms.security.CallerIdentityTestSupport.actAs(author, hospital);
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.SCHEDULED)));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        ProcedureOrderResponseDTO r = service.cancelProcedureOrder(orderId, "Patient declined");

        assertThat(r.getStatus()).isEqualTo(ProcedureOrderStatus.CANCELLED);
        assertThat(r.getCancelledAt()).isNotNull();
        assertThat(r.getCancellationReason()).isEqualTo("Patient declined");
    }

    @Test void decision20261028_aColleagueDoctorCannotCancelAnotherDoctorsOrder() {
        Staff author = orderer();
        Staff colleague = signInAsColleague();
        ProcedureOrder order = buildOrder(ProcedureOrderStatus.SCHEDULED);
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(order));
        when(roleValidator.draftsForPhysicianSignature(author.getUser().getId(), hospitalId)).thenReturn(false);

        assertThatThrownBy(() -> service.cancelProcedureOrder(orderId, "r"))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThat(order.getStatus()).isEqualTo(ProcedureOrderStatus.SCHEDULED);
        assertThat(order.getCancelledAt()).isNull();
        verify(procedureOrderRepository, never()).save(any());
        verify(roleValidator, never()).isSigningPhysician(eq(colleague.getUser().getId()), any());
    }

    @Test void decision20261028_aPhysicianOfTheHospitalCancelsANursesOrMidwifesOrder() {
        Staff author = orderer();
        Staff physician = signInAsColleague();
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.ORDERED)));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(roleValidator.draftsForPhysicianSignature(author.getUser().getId(), hospitalId)).thenReturn(true);
        when(roleValidator.isSigningPhysician(physician.getUser().getId(), hospitalId)).thenReturn(true);

        assertThat(service.cancelProcedureOrder(orderId, "Condition improved").getStatus())
            .isEqualTo(ProcedureOrderStatus.CANCELLED);
    }

    @Test void decision20261028_aNurseCannotCancelAColleagueNursesOrder() {
        Staff author = orderer();
        Staff nurse = signInAsColleague();
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.ORDERED)));
        when(roleValidator.draftsForPhysicianSignature(author.getUser().getId(), hospitalId)).thenReturn(true);
        when(roleValidator.isSigningPhysician(nurse.getUser().getId(), hospitalId)).thenReturn(false);

        assertThatThrownBy(() -> service.cancelProcedureOrder(orderId, "r"))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        verify(procedureOrderRepository, never()).save(any());
    }

    @Test void decision20261028_aSuperAdminInGlobalViewCancelsAnyOrder() {
        orderer();
        Staff admin = signInAsColleague();
        com.example.hms.security.tenant.ActingScopeTestSupport.globalSuperAdmin(admin.getUser().getId());
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.ORDERED)));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        assertThat(service.cancelProcedureOrder(orderId, "Entered for the wrong patient").getStatus())
            .isEqualTo(ProcedureOrderStatus.CANCELLED);
    }

    /** The refusal is a translated 403 in every locale the portal speaks, never the key or English in fr/es. */
    @Test void decision20261028_theRefusalIsTranslated() {
        Staff author = orderer();
        signInAsColleague();
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.ORDERED)));
        when(roleValidator.draftsForPhysicianSignature(author.getUser().getId(), hospitalId)).thenReturn(false);
        org.springframework.context.MessageSource bundles = com.example.hms.i18n.TestMessageSources.bundles();
        com.example.hms.utility.MessageUtil.setMessageSource(bundles);
        String english = bundles.getMessage("procedureOrder.cancelForbidden", null, java.util.Locale.ENGLISH);
        for (String tag : List.of("en", "fr", "es")) {
            java.util.Locale locale = java.util.Locale.forLanguageTag(tag);
            org.springframework.context.i18n.LocaleContextHolder.setLocale(locale);
            String expected = bundles.getMessage("procedureOrder.cancelForbidden", null, locale);
            assertThat(expected).as(tag).doesNotContain("procedureOrder.");
            if (!"en".equals(tag)) {
                assertThat(expected).as(tag + " is not the English text").isNotEqualTo(english);
            }
            assertThatThrownBy(() -> service.cancelProcedureOrder(orderId, "r"))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class)
                .hasMessage(expected);
        }
    }

    /** CANCELLED sent through the update is the same decision as POST /cancel: refused for a colleague, nothing applied. */
    @Test void decision20261028_aColleagueCannotCancelThroughTheUpdateEither() {
        Staff author = orderer();
        signInAsColleague();
        ProcedureOrder order = buildOrder(ProcedureOrderStatus.SCHEDULED);
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(order));
        when(roleValidator.draftsForPhysicianSignature(author.getUser().getId(), hospitalId)).thenReturn(false);
        ProcedureOrderUpdateDTO u = new ProcedureOrderUpdateDTO();
        u.setStatus(ProcedureOrderStatus.CANCELLED);
        u.setSiteMarked(true);

        assertThatThrownBy(() -> service.updateProcedureOrder(orderId, u))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        assertThat(order.getStatus()).isEqualTo(ProcedureOrderStatus.SCHEDULED);
        assertThat(order.getSiteMarked()).isFalse();
        verify(procedureOrderRepository, never()).save(any());
    }

    @Test void decision20261028_theAuthorsCancelThroughTheUpdateIsStampedLikePostCancel() {
        Staff author = orderer();
        com.example.hms.security.CallerIdentityTestSupport.actAs(author, hospital);
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.SCHEDULED)));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        ProcedureOrderUpdateDTO u = new ProcedureOrderUpdateDTO();
        u.setStatus(ProcedureOrderStatus.CANCELLED);
        u.setCancellationReason("Patient declined");
        com.example.hms.service.billing.CancelledOrderBilling billing = mock(com.example.hms.service.billing.CancelledOrderBilling.class);
        service.setCancelledOrderBilling(billing);

        ProcedureOrderResponseDTO r = service.updateProcedureOrder(orderId, u);

        verify(billing).orderWithdrawn(com.example.hms.service.billing.BillableOrderType.PROCEDURE_ORDER, orderId, hospitalId);
        assertThat(r.getStatus()).isEqualTo(ProcedureOrderStatus.CANCELLED);
        assertThat(r.getCancelledAt()).isNotNull();
        assertThat(r.getCancellationReason()).isEqualTo("Patient declined");
    }

    /**
     * The care team records execution on a colleague's order: plan it, start
     * it, complete it, postpone it, capture consent, mark the site. No author
     * check is consulted on any of these.
     */
    @Test void decision20261028_theCareTeamRecordsExecutionOnAColleaguesOrder() {
        orderer();
        signInAsColleague();
        when(procedureOrderRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        List<ProcedureOrderUpdateDTO> steps = List.of(
            ProcedureOrderUpdateDTO.builder().scheduledDatetime(LocalDateTime.now().plusDays(1)).build(),
            ProcedureOrderUpdateDTO.builder().consentObtained(true).consentObtainedBy("Witness")
                .consentObtainedAt(LocalDateTime.now()).build(),
            ProcedureOrderUpdateDTO.builder().siteMarked(true).build(),
            ProcedureOrderUpdateDTO.builder().status(ProcedureOrderStatus.PRE_OP_CLEARANCE_PENDING).build(),
            ProcedureOrderUpdateDTO.builder().status(ProcedureOrderStatus.READY_FOR_PROCEDURE).build(),
            ProcedureOrderUpdateDTO.builder().status(ProcedureOrderStatus.IN_PROGRESS).procedureConfirmed(true).checklistConfirmed(true).build(),
            ProcedureOrderUpdateDTO.builder().status(ProcedureOrderStatus.POSTPONED).build(),
            ProcedureOrderUpdateDTO.builder().status(ProcedureOrderStatus.COMPLETED).procedureConfirmed(true).operativeNote("Done").build());
        for (ProcedureOrderUpdateDTO step : steps) {
            when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(buildOrder(
                step.getStatus() == ProcedureOrderStatus.COMPLETED ? ProcedureOrderStatus.IN_PROGRESS : ProcedureOrderStatus.ORDERED)));
            ProcedureOrderResponseDTO r = service.updateProcedureOrder(orderId, step);
            assertThat(r).as(step.toString()).isNotNull();
            if (step.getStatus() != null) {
                assertThat(r.getStatus()).as(step.toString()).isEqualTo(step.getStatus());
            }
        }
        // QA D1081: the response says whether the ORDER's author drafts for a physician's signature
        // (authorIsPhysician); the cancel rule (the caller as signing physician) is still never asked.
        verify(roleValidator, never()).isSigningPhysician(any(), any());
    }

    /**
     * A cancelled order keeps its first cancellation stamp: re-cancelling is
     * refused for everyone (its author included), and there is no way back
     * out of CANCELLED through the update, so nobody can reopen it.
     */
    @Test void decision20261028_aCancelledOrderKeepsItsFirstStampAndCannotBeReopened() {
        Staff author = orderer();
        com.example.hms.security.CallerIdentityTestSupport.actAs(author, hospital);
        ProcedureOrder cancelled = buildOrder(ProcedureOrderStatus.CANCELLED);
        LocalDateTime firstStamp = LocalDateTime.now().minusDays(1);
        cancelled.setCancelledAt(firstStamp);
        cancelled.setCancellationReason("Patient declined");
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(cancelled));

        assertThatThrownBy(() -> service.cancelProcedureOrder(orderId, "Rewritten")).isInstanceOf(BusinessException.class);
        ProcedureOrderUpdateDTO recancel = new ProcedureOrderUpdateDTO();
        recancel.setStatus(ProcedureOrderStatus.CANCELLED);
        recancel.setCancellationReason("Rewritten");
        assertThatThrownBy(() -> service.updateProcedureOrder(orderId, recancel)).isInstanceOf(BusinessException.class);
        ProcedureOrderUpdateDTO reopen = new ProcedureOrderUpdateDTO();
        reopen.setStatus(ProcedureOrderStatus.SCHEDULED);
        assertThatThrownBy(() -> service.updateProcedureOrder(orderId, reopen)).isInstanceOf(BusinessException.class);

        assertThat(cancelled.getStatus()).isEqualTo(ProcedureOrderStatus.CANCELLED);
        assertThat(cancelled.getCancelledAt()).isEqualTo(firstStamp);
        assertThat(cancelled.getCancellationReason()).isEqualTo("Patient declined");
        verify(procedureOrderRepository, never()).save(any());
    }

    @Test void startRequiresChecklistAndConfirmationAndFinishRequiresNote() {
        ProcedureOrder order = buildOrder(ProcedureOrderStatus.SCHEDULED);
        order.setPreProcedureInstructions("Check equipment");
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(order));
        var step = ProcedureOrderUpdateDTO.builder().status(ProcedureOrderStatus.IN_PROGRESS).procedureConfirmed(true).build();
        assertThatThrownBy(() -> service.updateProcedureOrder(orderId, step)).isInstanceOf(BusinessException.class);
        step.setChecklistConfirmed(true);
        step.setProcedureConfirmed(false);
        assertThatThrownBy(() -> service.updateProcedureOrder(orderId, step)).isInstanceOf(BusinessException.class);
        when(procedureOrderRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        step.setProcedureConfirmed(true);
        assertThat(service.updateProcedureOrder(orderId, step).isChecklistConfirmed()).isTrue();
        step.setStatus(ProcedureOrderStatus.COMPLETED);
        step.setOperativeNote("   ");
        assertThatThrownBy(() -> service.updateProcedureOrder(orderId, step)).isInstanceOf(BusinessException.class);
        assertThat(order.getStatus()).isEqualTo(ProcedureOrderStatus.IN_PROGRESS);
        step.setOperativeNote("  Complete  ");
        assertThat(service.updateProcedureOrder(orderId, step).getOperativeNote()).isEqualTo("Complete");
    }

    /* ---- QA r115: the visit of an act, the hand-off to billing, the consent to start ---- */

    private com.example.hms.model.Encounter openVisit() {
        com.example.hms.model.Encounter visit = new com.example.hms.model.Encounter();
        visit.setId(UUID.randomUUID());
        visit.setEncounterDate(LocalDateTime.now());
        when(encounterRepository.findByPatient_IdAndHospital_IdAndStatusNotIn(patientId, hospitalId,
            com.example.hms.enums.EncounterStatus.CLOSED)).thenReturn(List.of(visit));
        return visit;
    }

    @Test void anActThatNamesNoVisitIsFiledOnThePatientsOpenOne() {
        com.example.hms.model.Encounter visit = openVisit();
        ProcedureOrderRequestDTO r = new ProcedureOrderRequestDTO();
        r.setPatientId(patientId); r.setHospitalId(hospitalId); r.setProcedureName("Suture");
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        assertThat(service.createProcedureOrder(r, staffId).getEncounterId()).isEqualTo(visit.getId());
    }

    @Test void anActPlannedForALaterDayIsNotTodaysVisits_oneLaterTodayIs() {
        com.example.hms.model.Encounter visit = new com.example.hms.model.Encounter();
        visit.setId(UUID.randomUUID());
        visit.setEncounterDate(LocalDateTime.now());
        org.mockito.Mockito.lenient().when(encounterRepository.findByPatient_IdAndHospital_IdAndStatusNotIn(any(), any(),
            any())).thenReturn(List.of(visit));
        when(patientRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        ProcedureOrderRequestDTO r = new ProcedureOrderRequestDTO();
        r.setPatientId(patientId); r.setHospitalId(hospitalId); r.setProcedureName("Suture");

        r.setScheduledDatetime(LocalDateTime.now().plusDays(7));
        assertThat(service.createProcedureOrder(r, staffId).getEncounterId()).isNull();
        r.setScheduledDatetime(LocalDateTime.now());
        assertThat(service.createProcedureOrder(r, staffId).getEncounterId()).isEqualTo(visit.getId());
    }

    @Test void theDayAnActIsPlannedForIsReadOnTheHospitalsCalendar() {
        hospital.setTimeZone("Pacific/Kiritimati");
        java.time.ZoneId there = java.time.ZoneId.of("Pacific/Kiritimati");
        LocalDateTime beforeMidnight = java.time.LocalDate.of(2026, 12, 23).atTime(23, 30).atZone(there)
            .withZoneSameInstant(java.time.ZoneId.systemDefault()).toLocalDateTime();

        assertThat(com.example.hms.service.support.PlannedActs.onALaterDay(beforeMidnight.plusHours(1), beforeMidnight,
            hospital)).isTrue();
        assertThat(com.example.hms.service.support.PlannedActs.onALaterDay(beforeMidnight.plusMinutes(10), beforeMidnight,
            hospital)).isFalse();
    }

    @Test void aCompletedActIsHandedToBilling() {
        var events = mock(org.springframework.context.ApplicationEventPublisher.class);
        service.setEventPublisher(events);
        when(procedureOrderRepository.findWithLockById(orderId))
            .thenReturn(Optional.of(buildOrder(ProcedureOrderStatus.IN_PROGRESS)));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        service.updateProcedureOrder(orderId, ProcedureOrderUpdateDTO.builder().status(ProcedureOrderStatus.COMPLETED)
            .procedureConfirmed(true).operativeNote("Done").build());

        verify(events).publishEvent(new com.example.hms.event.BillableOrderServedEvent(
            com.example.hms.service.billing.BillableOrderType.PROCEDURE_ORDER, orderId, hospitalId));
    }

    @Test void anActUnderGeneralAnaesthesiaStartsWithAConsentOrAReasonKeptOnTheOrder() {
        ProcedureOrder order = buildOrder(ProcedureOrderStatus.SCHEDULED);
        order.setRequiresAnesthesia(true);
        order.setAnesthesiaType("Générale");
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(order));
        org.mockito.Mockito.lenient().when(procedureOrderRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        UUID nurse = UUID.randomUUID();
        org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(nurse);
        var start = ProcedureOrderUpdateDTO.builder().status(ProcedureOrderStatus.IN_PROGRESS).procedureConfirmed(true).build();

        assertThatThrownBy(() -> service.updateProcedureOrder(orderId, start))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "procedureOrder.start.consentOrReason");
        assertThat(order.getStatus()).isEqualTo(ProcedureOrderStatus.SCHEDULED);
        verify(procedureOrderRepository, never()).save(any());

        start.setStartWithoutConsentReason("Life-threatening emergency");
        ProcedureOrderResponseDTO started = service.updateProcedureOrder(orderId, start);
        assertThat(started.getStatus()).isEqualTo(ProcedureOrderStatus.IN_PROGRESS);
        assertThat(started.isConsentRequiredToStart()).isTrue();
        assertThat(started.getStartWithoutConsentReason()).isEqualTo("Life-threatening emergency");
        assertThat(order.getStartWithoutConsentBy()).isEqualTo(nurse);
        assertThat(order.getStartWithoutConsentAt()).isNotNull();
    }

    @Test void withTheConsentRecordedTheActStartsAndNoReasonIsAsked() {
        ProcedureOrder order = buildOrder(ProcedureOrderStatus.SCHEDULED);
        order.setRequiresSedation(true);
        order.setConsentObtained(true);
        when(procedureOrderRepository.findWithLockById(orderId)).thenReturn(Optional.of(order));
        when(procedureOrderRepository.save(any())).thenAnswer(i -> i.getArgument(0));

        ProcedureOrderResponseDTO started = service.updateProcedureOrder(orderId, ProcedureOrderUpdateDTO.builder()
            .status(ProcedureOrderStatus.IN_PROGRESS).procedureConfirmed(true).build());

        assertThat(started.getStatus()).isEqualTo(ProcedureOrderStatus.IN_PROGRESS);
        assertThat(started.getStartWithoutConsentReason()).isNull();
    }
}
