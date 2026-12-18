package com.example.hms.service.scheduled;

import com.example.hms.model.User;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.repository.BloodUnitRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.InBasketService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class BloodStockAlertSchedulerTest {
    @Test
    void sendsFacilityAlertWithStableReferenceOnRepeatedSweep() {
        var stock = mock(BloodUnitRepository.class);
        var assignments = mock(UserRoleHospitalAssignmentRepository.class);
        var inbox = mock(InBasketService.class);
        var clock = Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC);
        var occurrences = mock(BloodStockAlertOccurrences.class);
        var scheduler = new BloodStockAlertScheduler(stock, assignments, inbox, clock, occurrences,
            org.springframework.transaction.support.TransactionOperations.withoutTransaction());
        var group = mock(BloodUnitRepository.StockLevel.class);
        var hospital = UUID.randomUUID();
        when(group.getHospitalId()).thenReturn(hospital);
        when(group.getProduct()).thenReturn("PACKED_RED_CELLS");
        when(group.getAbo()).thenReturn("A");
        when(group.getRh()).thenReturn("POSITIVE");
        when(group.getAvailable()).thenReturn(2L);
        when(group.getExpiring()).thenReturn(1L);
        var today = LocalDate.now(clock);
        when(occurrences.observe(group, 2)).thenReturn(UUID.randomUUID());
        when(stock.findStockLevels(today, today.plusDays(7))).thenReturn(List.of(group));
        var user = new User();
        user.setId(UUID.randomUUID());
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(eq(hospital), anySet())).thenReturn(List.of(user));
        scheduler.sweep();
        scheduler.sweep();
        var captor = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inbox, times(2)).createItem(captor.capture());
        var item = captor.getValue();
        assertThat(item.getHospitalId()).isEqualTo(hospital);
        assertThat(item.getRecipientUserId()).isEqualTo(user.getId());
        assertThat(item.getBodyKey()).isEqualTo("transfusion.stock.alert.body.both");
        assertThat(captor.getAllValues().getFirst().getReferenceId()).isEqualTo(item.getReferenceId());
    }

    @Test
    void withdrawsTheOpenAlertWhenTheShortageEnds() {
        var stock = mock(BloodUnitRepository.class);
        var inbox = mock(InBasketService.class);
        var clock = Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC);
        var occurrences = mock(BloodStockAlertOccurrences.class);
        var scheduler = new BloodStockAlertScheduler(stock, mock(UserRoleHospitalAssignmentRepository.class), inbox, clock, occurrences,
            org.springframework.transaction.support.TransactionOperations.withoutTransaction());
        var group = mock(BloodUnitRepository.StockLevel.class);
        var ended = UUID.randomUUID();
        when(occurrences.recover(group, 2)).thenReturn(ended);
        var today = LocalDate.now(clock);
        when(stock.findStockLevels(today, today.plusDays(7))).thenReturn(List.of(group));
        scheduler.sweep();
        verify(inbox).removeOpenItemsForReference(ended, "BLOOD_STOCK_ALERT");
        verify(inbox, never()).createItem(any());
        verify(occurrences, never()).observe(any(), anyInt());
    }

    @Test
    void leavesNoOpenAlertAfterTheFullTransition() {
        var stock = mock(BloodUnitRepository.class);
        var assignments = mock(UserRoleHospitalAssignmentRepository.class);
        var inbox = mock(InBasketService.class);
        var clock = Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC);
        var occurrences = mock(BloodStockAlertOccurrences.class);
        var scheduler = new BloodStockAlertScheduler(stock, assignments, inbox, clock, occurrences,
            org.springframework.transaction.support.TransactionOperations.withoutTransaction());
        var hospital = UUID.randomUUID();
        var low = group(hospital, 2, 0);
        var lowAndExpiring = group(hospital, 2, 1);
        var recovered = group(hospital, 5, 0);
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var today = LocalDate.now(clock);
        when(stock.findStockLevels(today, today.plusDays(7))).thenReturn(List.of(low), List.of(lowAndExpiring), List.of(recovered));
        when(occurrences.current(any())).thenReturn(null, first);
        when(occurrences.observe(low, 2)).thenReturn(first);
        when(occurrences.observe(lowAndExpiring, 2)).thenReturn(second);
        when(occurrences.recover(recovered, 2)).thenReturn(second);
        var user = new User();
        user.setId(UUID.randomUUID());
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(eq(hospital), anySet())).thenReturn(List.of(user));
        scheduler.sweep();
        scheduler.sweep();
        scheduler.sweep();
        verify(inbox).removeOpenItemsForReference(first, "BLOOD_STOCK_ALERT");
        verify(inbox).removeOpenItemsForReference(second, "BLOOD_STOCK_ALERT");
        verify(inbox, times(2)).createItem(any());
    }

    private static BloodUnitRepository.StockLevel group(UUID hospital, long available, long expiring) {
        var group = mock(BloodUnitRepository.StockLevel.class);
        when(group.getHospitalId()).thenReturn(hospital);
        when(group.getProduct()).thenReturn("WHOLE_BLOOD");
        when(group.getAbo()).thenReturn("A");
        when(group.getRh()).thenReturn("POSITIVE");
        when(group.getAvailable()).thenReturn(available);
        when(group.getExpiring()).thenReturn(expiring);
        return group;
    }
}
