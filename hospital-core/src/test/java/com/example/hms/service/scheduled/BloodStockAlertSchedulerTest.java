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
        var scheduler = new BloodStockAlertScheduler(stock, assignments, inbox, clock, occurrences);
        var group = mock(BloodUnitRepository.StockLevel.class);
        var hospital = UUID.randomUUID();
        when(group.getHospitalId()).thenReturn(hospital);
        when(group.getProduct()).thenReturn("RBC");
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
        assertThat(item.getBodyArgs()).containsExactly(2L, 1L, 7);
        assertThat(captor.getAllValues().getFirst().getReferenceId()).isEqualTo(item.getReferenceId());
    }
}
