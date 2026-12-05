package com.example.hms.service.scheduled;

import com.example.hms.repository.BloodUnitRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@org.testcontainers.junit.jupiter.Testcontainers
class BloodStockAlertIT {
    @org.testcontainers.junit.jupiter.Container
    private static final org.testcontainers.postgresql.PostgreSQLContainer POSTGRES =
        new org.testcontainers.postgresql.PostgreSQLContainer("postgres:16-alpine");

    @Test
    void reportsDepletedAndExpiringGroupsWithinTheirOwnHospital() throws ReflectiveOperationException {
        var db = new JdbcTemplate(new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        db.execute("CREATE SCHEMA clinical");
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
        var query = BloodUnitRepository.class.getMethod("findStockAlerts", LocalDate.class, LocalDate.class, int.class)
            .getAnnotation(Query.class).value();
        var rows = new NamedParameterJdbcTemplate(db).query(query, Map.of("today", LocalDate.of(2026, 12, 1),
            "through", LocalDate.of(2026, 12, 8), "minimum", 2), (rs, index) ->
            rs.getInt("hospitalId") + "/" + rs.getInt("available") + "/" + rs.getInt("expiring"));
        assertThat(rows).containsExactlyInAnyOrder("1/3/1", "2/0/0", "3/1/0");
    }
}
