package com.example.hms.service;

import com.example.hms.enums.LabOrderStatus;
import com.example.hms.model.LabOrder;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.service.lab.LabResultReleaseNotifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * R116-P2-02: a reflex order the validated parent result no longer justifies is cancelled the way every order
 * is cancelled (CANCELLED with its reason, the prescriber told, so it leaves the bill), decided on its committed
 * status under the lock, and only while nothing was collected for it.
 */
@ExtendWith(MockitoExtension.class)
class LabOrderReflexCancelTest {

    @Mock private LabOrderRepository labOrderRepository;
    @Mock private LabResultReleaseNotifier resultReleaseNotifier;
    @Mock private com.example.hms.service.billing.CancelledOrderBilling cancelledOrderBilling;

    @InjectMocks
    private LabOrderServiceImpl labOrderService;

    private LabOrder reflex;

    @BeforeEach
    void setUp() {
        reflex = new LabOrder();
        reflex.setId(UUID.randomUUID());
        reflex.setReflexParentOrderId(UUID.randomUUID());
        reflex.setReflexParentOrderNumber("LAB-000037");
        com.example.hms.model.Hospital hospital = new com.example.hms.model.Hospital();
        hospital.setId(UUID.randomUUID());
        reflex.setHospital(hospital);
        labOrderService.setCancelledOrderBilling(cancelledOrderBilling);
        org.mockito.Mockito.lenient().when(labOrderRepository.findWithLockById(reflex.getId()))
            .thenReturn(Optional.of(reflex));
    }

    @ParameterizedTest
    @EnumSource(value = LabOrderStatus.class, names = {"ORDERED", "PENDING"})
    @DisplayName("before collection: cancelled with its reason, saved, and the prescriber told")
    void aReflexOrderNothingWasCollectedForIsCancelled(LabOrderStatus committed) {
        when(labOrderRepository.findStatusById(reflex.getId())).thenReturn(committed);
        when(labOrderRepository.save(any(LabOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        boolean cancelled = labOrderService.cancelReflexOrderNoLongerIndicated(reflex.getId(), "  Motif  ");

        assertThat(cancelled).isTrue();
        assertThat(reflex.getStatus()).isEqualTo(LabOrderStatus.CANCELLED);
        assertThat(reflex.getCancellationReason()).isEqualTo("Motif");
        assertThat(reflex.getCancelledAt()).isNotNull();
        verify(labOrderRepository).save(reflex);
        // No person cancelled it, so the prescriber is always told.
        verify(resultReleaseNotifier).prescriberOrderWithdrawn(same(reflex), anyBoolean(), isNull());
        // QA R116-P2-01: in the same transaction, the order leaves its invoice.
        verify(cancelledOrderBilling).orderWithdrawn(com.example.hms.service.billing.BillableOrderType.LAB_ORDER,
            reflex.getId(), reflex.getHospital().getId());
    }

    @ParameterizedTest
    @EnumSource(value = LabOrderStatus.class, names = {"COLLECTED", "RECEIVED", "IN_PROGRESS", "RESULTED",
        "COMPLETED", "CANCELLED"})
    @DisplayName("once a specimen exists (or the order is closed) nothing changes and the caller is told so")
    void aReflexOrderWithASpecimenIsLeftAlone(LabOrderStatus committed) {
        reflex.setStatus(LabOrderStatus.ORDERED);
        when(labOrderRepository.findStatusById(reflex.getId())).thenReturn(committed);

        boolean cancelled = labOrderService.cancelReflexOrderNoLongerIndicated(reflex.getId(), "Motif");

        assertThat(cancelled).isFalse();
        assertThat(reflex.getCancellationReason()).isNull();
        verify(labOrderRepository, never()).save(any());
        verify(resultReleaseNotifier, never()).prescriberOrderWithdrawn(any(), anyBoolean(), any());
        verify(cancelledOrderBilling, never()).orderWithdrawn(any(), any(), any());
    }

    @Test
    @DisplayName("an order a person placed is never cancelled by this path")
    void anOrderWithoutAReflexParentIsNotCancelled() {
        reflex.setReflexParentOrderId(null);

        assertThat(labOrderService.cancelReflexOrderNoLongerIndicated(reflex.getId(), "Motif")).isFalse();
        verify(labOrderRepository, never()).save(any());
    }

    @Test
    @DisplayName("an order that no longer exists cancels nothing")
    void aMissingOrderCancelsNothing() {
        UUID gone = UUID.randomUUID();
        when(labOrderRepository.findWithLockById(gone)).thenReturn(Optional.empty());

        assertThat(labOrderService.cancelReflexOrderNoLongerIndicated(gone, "Motif")).isFalse();
        verify(labOrderRepository, never()).save(any());
    }

    @Test
    @DisplayName("the reason is kept within the column's limit")
    void aLongReasonIsKeptWithinTheColumn() {
        when(labOrderRepository.findStatusById(reflex.getId())).thenReturn(LabOrderStatus.ORDERED);
        when(labOrderRepository.save(any(LabOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThat(labOrderService.cancelReflexOrderNoLongerIndicated(reflex.getId(), "x".repeat(1200))).isTrue();
        assertThat(reflex.getCancellationReason()).hasSize(1000);
    }

    @Test
    @DisplayName("the in-memory status is used when the committed one cannot be read")
    void anUnreadableCommittedStatusFallsBackToTheLoadedOne() {
        reflex.setStatus(LabOrderStatus.PENDING);
        when(labOrderRepository.findStatusById(reflex.getId())).thenReturn(null);
        when(labOrderRepository.save(any(LabOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThat(labOrderService.cancelReflexOrderNoLongerIndicated(reflex.getId(), "Motif")).isTrue();
        assertThat(reflex.getStatus()).isEqualTo(LabOrderStatus.CANCELLED);
    }
}
