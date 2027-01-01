package com.example.hms.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.hms.model.StaffAvailability;
import com.example.hms.repository.StaffAvailabilityRepository;
import com.example.hms.testsupport.SourceScan;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.data.jpa.repository.Query;

/**
 * A staff record keeps its id when it moves to another hospital, and what the hospital it left planned for it
 * stays on it. A day record (day off, or working hours) is therefore one hospital's: it is read, checked for a
 * duplicate and unique per hospital, staff record and date. Matched by staff record and date alone, the hospital
 * the record joined could not enter its own day for a date the other one had used.
 *
 * <p>Kept true for the whole class: every query of the day records names the hospital, every caller passes it,
 * and no unique key of any entity pairs a staff record with a date without the hospital, unless listed with its
 * reason.
 */
@DisplayName("A staff record's day (day off, hours) is read, checked and unique per hospital")
class DayAvailabilityPerHospitalGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");
    private static final Path MIGRATIONS = Paths.get("src/main/resources/db/migration");

    /** Queries of the day records that name no hospital, with the reason. */
    private static final Map<String, String> EVERY_HOSPITAL = Map.of(
        "findAllByOrderByDateDesc", "the super-admin's list with no hospital chosen: every hospital's rows");

    /**
     * Unique keys that pair a staff record with a date and no hospital, with the reason. Empty is the aim: a
     * key added here still stops the hospital a record moved to from planning a date the other one used.
     */
    private static final Map<String, String> STAFF_AND_DATE_KEYS_WITHOUT_HOSPITAL = Map.of(
        "StaffShift.uq_staff_shift_unique_slot",
        "known and reported with V791, not changed there: no migration creates it (it exists in the test schema "
            + "only), and the service's overlap check, which reads live shifts, is the rule that decides");

    @Test
    void everyQueryOfTheDayRecordsNamesTheHospital() {
        List<String> unscoped = new ArrayList<>();
        Set<String> seen = new TreeSet<>();
        for (Method method : StaffAvailabilityRepository.class.getDeclaredMethods()) {
            if (method.isSynthetic()) {
                continue;
            }
            seen.add(method.getName());
            Query query = method.getAnnotation(Query.class);
            boolean named = query != null
                ? query.value().contains(".id = :hospitalId")
                : method.getName().contains("Hospital_Id");
            boolean passed = Arrays.stream(method.getParameters())
                .anyMatch(p -> p.getType() == java.util.UUID.class) && named;
            if (!passed && !EVERY_HOSPITAL.containsKey(method.getName())) {
                unscoped.add(method.getName());
            }
        }
        assertThat(unscoped)
            .as("a day record is one hospital's: the query names the hospital it reads, or is listed with its reason")
            .isEmpty();
        // No stale entry in the list of queries that read every hospital; and by staff record and date alone, the
        // reading this guard exists for: gone, not merely unused.
        assertThat(seen)
            .containsAll(EVERY_HOSPITAL.keySet())
            .doesNotContain("findByStaff_IdAndDate", "existsByStaff_IdAndDate");
    }

    @Test
    void everyCallerPassesTheHospitalItActsFor() {
        String availability = SourceScan.stripComments(read(MAIN.resolve("service/StaffAvailabilityServiceImpl.java")));
        // The duplicate check: the hospital the day is entered at, checked just above against the staff record.
        assertThat(SourceScan.methodBody(availability, "create"))
            .contains("existsByStaff_IdAndHospital_IdAndDate(dto.staffId(), hospital.getId(), dto.date())");
        // Whether the person is available: the day of the hospital whose leave was just read.
        assertThat(SourceScan.methodBody(availability, "availableAt"))
            .contains("findByStaff_IdAndHospital_IdAndDate(staffId, servedHospitalId, date)");
        // And the night that began the day before, at the same hospital.
        assertThat(SourceScan.methodBody(availability, "insideTheNightBefore"))
            .contains("findByStaff_IdAndHospital_IdAndDate(staffId, servedHospitalId, date.minusDays(1))");

        String scheduling = SourceScan.stripComments(read(MAIN.resolve("service/StaffSchedulingServiceImpl.java")));
        String shiftCheck = SourceScan.methodBody(scheduling, "ensureAvailabilityCoversShift");
        // A shift is checked against the day of the shift's hospital, and so is the day after an overnight shift.
        assertThat(shiftCheck)
            .contains("findByStaff_IdAndHospital_IdAndDate(staff.getId(), dto.hospitalId(), dto.shiftDate())",
                "findByStaff_IdAndHospital_IdAndDate(staff.getId(), dto.hospitalId(), day.plusDays(1))");
        // The day a shift provisions is written at the staff record's hospital, which is the shift's.
        assertThat(SourceScan.methodBody(scheduling, "provisionAvailabilityForShift"))
            .contains(".hospital(staff.getHospital())");
        // And only once every check of the shift has passed: a refused shift leaves no hours behind for its day.
        String window = SourceScan.methodBody(scheduling, "validateShiftWindow");
        assertThat(shiftCheck).doesNotContain("provisionAvailabilityForShift(");
        assertThat(window.indexOf("provisionAvailabilityForShift("))
            .isGreaterThan(window.indexOf("ensureNoLeaveConflict("))
            .isGreaterThan(window.indexOf("ensureAvailabilityCoversShift("));
    }

    @Test
    void theDayRecordIsUniquePerHospitalStaffRecordAndDateInTheModelAndTheDatabase() {
        UniqueConstraint[] keys = StaffAvailability.class.getAnnotation(Table.class).uniqueConstraints();
        assertThat(keys).hasSize(1);
        assertThat(keys[0].name()).isEqualTo("uq_staff_availability_hospital_staff_date");
        assertThat(keys[0].columnNames()).containsExactly("hospital_id", "staff_id", "date");

        String sql = read(MIGRATIONS.resolve("V791__staff_availability_unique_per_hospital.sql"));
        assertThat(sql).contains("CREATE UNIQUE INDEX IF NOT EXISTS uq_staff_availability_hospital_staff_date",
            "ON hospital.staff_availability (hospital_id, staff_id, date)",
            // A hospital's duplicates of a day are kept aside before they leave the table.
            "INSERT INTO hospital.staff_availability_v791_duplicates");
        // One DO block: split on ';' it would not run.
        assertThat(read(MIGRATIONS.resolve("changelog.xml")).replaceAll("\\s+", " "))
            .contains("<sqlFile path=\"V791__staff_availability_unique_per_hospital.sql\" "
                + "relativeToChangelogFile=\"true\" splitStatements=\"false\"");
    }

    @Test
    void noUniqueKeyPairsAStaffRecordWithADateWithoutTheHospital() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Entity.class));
        Set<String> found = new TreeSet<>();
        int entities = 0;
        for (BeanDefinition candidate : scanner.findCandidateComponents("com.example.hms.model")) {
            Class<?> entity = Class.forName(candidate.getBeanClassName());
            Table table = entity.getAnnotation(Table.class);
            entities++;
            if (table == null) {
                continue;
            }
            for (UniqueConstraint key : table.uniqueConstraints()) {
                if (staffAndDateWithoutHospital(Arrays.asList(key.columnNames()))) {
                    found.add(entity.getSimpleName() + "." + key.name());
                }
            }
            for (Index index : table.indexes()) {
                List<String> columns = Arrays.stream(index.columnList().split(","))
                    .map(c -> c.trim().split("\\s+")[0]).toList();
                if (index.unique() && staffAndDateWithoutHospital(columns)) {
                    found.add(entity.getSimpleName() + "." + index.name());
                }
            }
        }
        assertThat(entities).as("the entities were scanned").isGreaterThan(100);
        assertThat(found)
            .as("a key on a staff record and a date is per hospital (add hospital_id), or listed with its reason; "
                + "and the list holds nothing that is no longer true")
            .containsExactlyInAnyOrderElementsOf(STAFF_AND_DATE_KEYS_WITHOUT_HOSPITAL.keySet());
    }

    /** A staff record's column and a calendar date's, and no hospital. A date-time ({@code _at}) is not a day. */
    private static boolean staffAndDateWithoutHospital(List<String> columns) {
        List<String> names = columns.stream().map(c -> c.toLowerCase(Locale.ROOT)).toList();
        boolean staff = names.stream().anyMatch(c -> c.equals("staff_id") || c.endsWith("_staff_id"));
        boolean date = names.stream().anyMatch(c -> c.equals("date") || c.endsWith("_date") || c.endsWith("_day"));
        return staff && date && !names.contains("hospital_id");
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
