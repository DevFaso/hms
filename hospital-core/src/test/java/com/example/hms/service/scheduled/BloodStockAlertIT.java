package com.example.hms.service.scheduled;

import com.example.hms.model.User;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.repository.BloodUnitRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.InBasketService;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@org.testcontainers.junit.jupiter.Testcontainers
class BloodStockAlertIT {
    @org.testcontainers.junit.jupiter.Container
    private static final org.testcontainers.postgresql.PostgreSQLContainer POSTGRES =
        new org.testcontainers.postgresql.PostgreSQLContainer("postgres:16-alpine");

    @Test
    void recoveredStockFallingToTheSameLevelReachesTheSameRecipientAgain() {
        var source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var db = new JdbcTemplate(source);
        db.execute("CREATE SCHEMA IF NOT EXISTS clinical");
        db.execute("CREATE SCHEMA hospital");
        db.execute("CREATE TABLE hospital.hospitals(id uuid primary key)");
        db.execute("CREATE TABLE clinical.incompatible_release_decisions(id uuid primary key)");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V493__repeat_incompatible_monitoring.sql"))
            .execute(source);
        var hospital = UUID.randomUUID();
        db.update("INSERT INTO hospital.hospitals VALUES (?)", hospital);
        var stock = mock(BloodUnitRepository.class);
        var group = mock(BloodUnitRepository.StockLevel.class);
        when(group.getHospitalId()).thenReturn(hospital);
        when(group.getProduct()).thenReturn("RBC");
        when(group.getAbo()).thenReturn("O");
        when(group.getRh()).thenReturn("NEGATIVE");
        when(group.getAvailable()).thenReturn(2L);
        var clock = Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC);
        var today = LocalDate.now(clock);
        when(stock.findStockLevels(today, today.plusDays(7))).thenReturn(List.of(group));
        var assignments = mock(UserRoleHospitalAssignmentRepository.class);
        var user = new User();
        user.setId(UUID.randomUUID());
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(eq(hospital), anySet())).thenReturn(List.of(user));
        var inbox = mock(InBasketService.class);
        var scheduler = new BloodStockAlertScheduler(stock, assignments, inbox, clock, new BloodStockAlertOccurrences(db),
            new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(source)));
        scheduler.sweep();
        scheduler.sweep();
        when(group.getAvailable()).thenReturn(5L);
        when(inbox.removeOpenItemsForReference(any(), eq("BLOOD_STOCK_ALERT")))
            .thenThrow(new IllegalStateException("temporary")).thenReturn(1);
        org.assertj.core.api.Assertions.assertThatThrownBy(scheduler::sweep).isInstanceOf(IllegalStateException.class);
        scheduler.sweep();
        verify(inbox, times(2)).removeOpenItemsForReference(any(), eq("BLOOD_STOCK_ALERT"));
        verify(inbox, times(2)).createItem(any());
        when(group.getAvailable()).thenReturn(2L);
        scheduler.sweep();
        scheduler.sweep();
        var items = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inbox, times(4)).createItem(items.capture());
        var refs = items.getAllValues().stream().map(CreateInBasketItemRequest::getReferenceId).toList();
        assertThat(refs.get(0)).isNotNull().isEqualTo(refs.get(1));
        assertThat(refs.get(2)).isNotNull().isNotEqualTo(refs.get(0)).isEqualTo(refs.get(3));
        assertThat(items.getAllValues()).allMatch(item -> user.getId().equals(item.getRecipientUserId()));
    }

    @Test
    void reportsDepletedAndExpiringGroupsWithinTheirOwnHospital() throws ReflectiveOperationException {
        var db = new JdbcTemplate(new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        db.execute("CREATE SCHEMA IF NOT EXISTS clinical");
        db.execute("""
            CREATE TABLE clinical.blood_units(id int, hospital_id int, product_type varchar, abo_group varchar,
                rh_factor varchar, status varchar, expires_on date)
            """);
        db.execute("CREATE TABLE clinical.transfusion_administrations(blood_unit_id int)");
        db.execute("""
            INSERT INTO clinical.blood_units VALUES
            (1,1,'RBC','A','POSITIVE','AVAILABLE','2026-12-08'),
            (2,1,'RBC','A','POSITIVE','RETURNED','2026-12-09'),
            (3,1,'RBC','A','POSITIVE','AVAILABLE','2026-12-20'),
            (4,2,'RBC','A','POSITIVE','AVAILABLE','2026-12-01'),
            (5,2,'RBC','A','POSITIVE','CROSSMATCHED','2026-12-07'),
            (6,2,'RBC','A','POSITIVE','RETURNED','2026-12-07'),
            (7,3,'RBC','A','POSITIVE','AVAILABLE','2026-12-09'),
            (8,3,'RBC','A','POSITIVE','AVAILABLE','2026-12-09'),
            (9,3,'RBC','A','POSITIVE','AVAILABLE','2026-12-09'),
            (10,3,'RBC','O','NEGATIVE','AVAILABLE','2026-12-10')
            """);
        db.update("INSERT INTO clinical.transfusion_administrations VALUES (6)");
        var query = BloodUnitRepository.class.getMethod("findStockLevels", LocalDate.class, LocalDate.class)
            .getAnnotation(Query.class).value();
        var rows = new NamedParameterJdbcTemplate(db).query(query, Map.of("today", LocalDate.of(2026, 12, 1),
            "through", LocalDate.of(2026, 12, 8)), (rs, index) ->
            rs.getInt("hospitalId") + "/" + rs.getInt("available") + "/" + rs.getInt("expiring"));
        assertThat(rows).containsExactlyInAnyOrder("1/3/1", "2/0/0", "3/1/0", "3/3/0");
    }
}
