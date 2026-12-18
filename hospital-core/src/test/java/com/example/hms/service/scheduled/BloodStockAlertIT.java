package com.example.hms.service.scheduled;

import com.example.hms.model.User;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.repository.BloodUnitRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.InBasketService;
import com.example.hms.service.transfusion.BloodStockThresholds;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@org.testcontainers.junit.jupiter.Testcontainers
class BloodStockAlertIT {
    @org.testcontainers.junit.jupiter.Container
    private static final org.testcontainers.postgresql.PostgreSQLContainer POSTGRES =
        new org.testcontainers.postgresql.PostgreSQLContainer("postgres:16-alpine");

    private static final BloodStockThresholds THRESHOLDS = new BloodStockThresholds(2, 7);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T12:00:00Z"), ZoneOffset.UTC);

    /** One database per test: the schema the occurrences need, as the migration creates it. */
    private static DriverManagerDataSource database() {
        var source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var db = new JdbcTemplate(source);
        db.execute("DROP SCHEMA IF EXISTS clinical CASCADE");
        db.execute("DROP SCHEMA IF EXISTS hospital CASCADE");
        db.execute("CREATE SCHEMA clinical");
        db.execute("CREATE SCHEMA hospital");
        db.execute("CREATE TABLE hospital.hospitals(id uuid primary key)");
        db.execute("CREATE TABLE clinical.incompatible_release_decisions(id uuid primary key)");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V493__repeat_incompatible_monitoring.sql"))
            .execute(source);
        return source;
    }

    /** The occurrences as the application wires them: behind their transactional proxy. */
    private static BloodStockAlertOccurrences occurrences(DataSource source, PlatformTransactionManager transactions) {
        var proxy = new ProxyFactory(new BloodStockAlertOccurrences(new JdbcTemplate(source)));
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor((TransactionManager) transactions,
            new AnnotationTransactionAttributeSource()));
        return (BloodStockAlertOccurrences) proxy.getProxy();
    }

    private static BloodUnitRepository.StockLevel group(UUID hospital) {
        var group = mock(BloodUnitRepository.StockLevel.class);
        when(group.getHospitalId()).thenReturn(hospital);
        when(group.getProduct()).thenReturn("PACKED_RED_CELLS");
        when(group.getAbo()).thenReturn("O");
        when(group.getRh()).thenReturn("NEGATIVE");
        return group;
    }

    private static UUID filed(JdbcTemplate db, UUID hospital) {
        var rows = db.queryForList("SELECT occurrence_id FROM clinical.blood_stock_alert_occurrences WHERE hospital_id = ?",
            UUID.class, hospital);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Test
    void recoveredStockFallingToTheSameLevelReachesTheSameRecipientAgain() {
        var source = database();
        var db = new JdbcTemplate(source);
        var hospital = UUID.randomUUID();
        db.update("INSERT INTO hospital.hospitals VALUES (?)", hospital);
        var stock = mock(BloodUnitRepository.class);
        var group = group(hospital);
        when(group.getAvailable()).thenReturn(2L);
        var today = LocalDate.now(CLOCK);
        when(stock.findStockLevels(today, today.plusDays(7))).thenReturn(List.of(group));
        var assignments = mock(UserRoleHospitalAssignmentRepository.class);
        var user = new User();
        user.setId(UUID.randomUUID());
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(eq(hospital), anySet())).thenReturn(List.of(user));
        var inbox = mock(InBasketService.class);
        var transactions = new DataSourceTransactionManager(source);
        var scheduler = new BloodStockAlertScheduler(stock, assignments, inbox, CLOCK, occurrences(source, transactions),
            new TransactionTemplate(transactions), THRESHOLDS);
        scheduler.sweep();
        scheduler.sweep();
        var shortage = filed(db, hospital);
        assertThat(shortage).isNotNull();

        // The shortage ends, and the withdrawal of its alert fails once.
        when(group.getAvailable()).thenReturn(5L);
        when(inbox.removeOpenItemsForReference(any(), eq("BLOOD_STOCK_ALERT")))
            .thenThrow(new IllegalStateException("temporary")).thenReturn(1);
        scheduler.sweep();
        assertThat(filed(db, hospital)).as("the recovery is rolled back with the failed withdrawal").isEqualTo(shortage);

        // The retry withdraws the same alert and only then clears the occurrence.
        scheduler.sweep();
        verify(inbox, times(2)).removeOpenItemsForReference(shortage, "BLOOD_STOCK_ALERT");
        assertThat(filed(db, hospital)).isNull();
        scheduler.sweep();
        verify(inbox, times(2)).removeOpenItemsForReference(any(), eq("BLOOD_STOCK_ALERT"));
        verify(inbox, times(2)).createItem(any());

        when(group.getAvailable()).thenReturn(2L);
        scheduler.sweep();
        scheduler.sweep();
        var items = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inbox, times(4)).createItem(items.capture());
        var refs = items.getAllValues().stream().map(CreateInBasketItemRequest::getReferenceId).toList();
        assertThat(refs.get(0)).isNotNull().isEqualTo(refs.get(1)).isEqualTo(shortage);
        assertThat(refs.get(2)).isNotNull().isNotEqualTo(refs.get(0)).isEqualTo(refs.get(3));
        assertThat(items.getAllValues()).allMatch(item -> user.getId().equals(item.getRecipientUserId()));
    }

    @Test
    void aNewRiskWhoseWithdrawalFailsKeepsTheOldAlertUntilTheRetryReplacesIt() {
        var source = database();
        var db = new JdbcTemplate(source);
        var hospital = UUID.randomUUID();
        var other = UUID.randomUUID();
        db.update("INSERT INTO hospital.hospitals VALUES (?), (?)", hospital, other);
        var stock = mock(BloodUnitRepository.class);
        var group = group(hospital);
        when(group.getAvailable()).thenReturn(1L);
        var otherGroup = group(other);
        when(otherGroup.getAvailable()).thenReturn(0L);
        var today = LocalDate.now(CLOCK);
        when(stock.findStockLevels(today, today.plusDays(7))).thenReturn(List.of(group, otherGroup));
        var assignments = mock(UserRoleHospitalAssignmentRepository.class);
        var user = new User();
        user.setId(UUID.randomUUID());
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(any(), anySet())).thenReturn(List.of(user));
        var inbox = mock(InBasketService.class);
        var transactions = new DataSourceTransactionManager(source);
        var scheduler = new BloodStockAlertScheduler(stock, assignments, inbox, CLOCK, occurrences(source, transactions),
            new TransactionTemplate(transactions), THRESHOLDS);
        scheduler.sweep();
        var lowOnly = filed(db, hospital);
        var otherAlert = filed(db, other);

        // A unit now expires too: a new risk, a new occurrence, and the low-only alert must go.
        when(group.getExpiring()).thenReturn(1L);
        when(inbox.removeOpenItemsForReference(lowOnly, "BLOOD_STOCK_ALERT"))
            .thenThrow(new IllegalStateException("temporary")).thenReturn(1);
        scheduler.sweep();
        assertThat(filed(db, hospital)).as("the rotation is rolled back with the failed withdrawal").isEqualTo(lowOnly);
        assertThat(db.queryForObject("SELECT near_expiry FROM clinical.blood_stock_alert_occurrences WHERE hospital_id = ?",
            Boolean.class, hospital)).isFalse();

        scheduler.sweep();
        var both = filed(db, hospital);
        assertThat(both).isNotNull().isNotEqualTo(lowOnly);
        verify(inbox, times(2)).removeOpenItemsForReference(lowOnly, "BLOOD_STOCK_ALERT");
        var items = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(inbox, atLeastOnce()).createItem(items.capture());
        var forHospital = items.getAllValues().stream().filter(item -> hospital.equals(item.getHospitalId()))
            .map(CreateInBasketItemRequest::getReferenceId).toList();
        assertThat(forHospital).as("the failed sweep filed nothing under a rolled-back occurrence")
            .containsExactly(lowOnly, both);
        var forOther = items.getAllValues().stream().filter(item -> other.equals(item.getHospitalId()))
            .map(CreateInBasketItemRequest::getReferenceId).toList();
        assertThat(forOther).as("the other hospital's alert is not held by the failure").containsExactly(otherAlert,
            otherAlert, otherAlert);
    }

    @Test
    void theOccurrencesRefuseToChangeOutsideATransaction() {
        var source = database();
        var occurrences = occurrences(source, new DataSourceTransactionManager(source));
        var group = group(UUID.randomUUID());
        assertThatThrownBy(() -> occurrences.observe(group, THRESHOLDS))
            .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> occurrences.recover(group, THRESHOLDS))
            .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> occurrences.current(group))
            .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void reportsDepletedAndExpiringGroupsWithinTheirOwnHospital() throws ReflectiveOperationException {
        var db = new JdbcTemplate(database());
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
