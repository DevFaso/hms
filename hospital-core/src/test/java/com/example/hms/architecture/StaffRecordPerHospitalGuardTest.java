package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1772: a person has one staff record per hospital (V743). Code that takes a record by account alone
 * answers whichever comes first, so someone working at two hospitals would act at one through the record of the
 * other. {@code StaffRecords} is the one place that chooses; the reads of ALL of a person's records are listed.
 */
@DisplayName("A staff record is chosen by person and hospital")
class StaffRecordPerHospitalGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Pattern BY_ACCOUNT = Pattern.compile(
        "\\w*[sS]taffRepo(?:sitory)?[.]findByUserId\\(|findFirstByUserIdOrderByCreatedAtAsc\\(");
    private static final Pattern STAFF_LIST = Pattern.compile("List<Staff>\\s+(\\w+)");

    /** Every read by account alone, counted, and why it means all of the person's records. */
    private static final Map<String, Integer> ALL_RECORDS = Map.of(
        // The one chooser (its fallback for someone with no record at the hospital), and the declaration.
        "service/support/StaffRecords.java", 1,
        "repository/StaffRepository.java", 1,
        // Sign-in and session: every record, narrowed to the session's by SessionStaffRecord.
        "controller/AuthController.java", 1,
        "service/AuthBootstrapServiceImpl.java", 1,
        // Is this account staff at this hospital: any record.
        "service/PatientAccountLinkGuard.java", 1,
        // Lists the person's records the caller may see.
        "service/StaffServiceImpl.java", 3,
        // The account itself is deleted, restored or handed over: all its records follow.
        "service/UserServiceImpl.java", 4);

    /** A first record taken where it is in order. */
    private static final Map<String, Integer> FIRST_IN_ORDER = Map.of(
        // Named by e-mail and not at this hospital: only the person is read, then their record here.
        "service/EncounterServiceImpl.java", 1,
        // The staff of one hospital, refused when several match (and a list of registrations of the same name).
        "service/impl/SuperAdminLabOrderServiceImpl.java", 2);

    @Test
    @DisplayName("no other code takes a staff record by account alone")
    void recordsAreChosenInOnePlace() throws IOException {
        assertThat(count(BY_ACCOUNT)).as("choose the record with StaffRecords.at / acting / pick, which say at which "
            + "hospital; a read of all the person's records is counted here with its reason" + SourceScan.MANDATE)
            .isEqualTo(new TreeMap<>(ALL_RECORDS));
    }

    @Test
    @DisplayName("no code takes the first of a list of staff records")
    void theFirstRecordIsNobodysChoice() throws IOException {
        Map<String, Integer> found = new TreeMap<>();
        for (Map.Entry<String, String> file : sources().entrySet()) {
            Matcher list = STAFF_LIST.matcher(file.getValue());
            java.util.Set<String> names = new java.util.TreeSet<>();
            while (list.find()) {
                names.add(list.group(1));
            }
            for (String name : names) {
                Matcher first = Pattern.compile("\\b" + name + "[.](?:get\\(0\\)|getFirst\\(\\)|stream\\(\\)\\s*[.]findFirst)")
                    .matcher(file.getValue());
                while (first.find()) {
                    found.merge(file.getKey(), 1, Integer::sum);
                }
            }
        }
        assertThat(found).as("StaffRecords.pick chooses" + SourceScan.MANDATE).isEqualTo(FIRST_IN_ORDER);
    }

    @Test
    @DisplayName("an overlap check reads the clinician's bookings at every hospital")
    void aPersonIsInOnePlaceAtATime() throws IOException {
        assertThat(count(Pattern.compile("findByStaff_IdAndAppointmentDate\\("))).as("a check that a clinician is free reads "
            + "ClinicianBookings.onDay" + SourceScan.MANDATE).isEqualTo(new TreeMap<>(Map.of(
                "repository/AppointmentRepository.java", 1,
                "service/support/ClinicianBookings.java", 1,
                // Today's list and today's count of the record of this hospital: shown, not checked.
                "service/DoctorWorklistServiceImpl.java", 1,
                "service/ClinicalDashboardServiceImpl.java", 1)));
        assertThat(count(Pattern.compile("ClinicianBookings\\s*\\.onDay\\("))).as("only a display reads the bookings without "
            + "the lock; a write calls ClinicianBookings.toBook" + SourceScan.MANDATE).isEqualTo(new TreeMap<>(Map.of(
                // The open slots searched.
                "service/scheduling/SlotInventoryServiceImpl.java", 1,
                // The time check of the booking form.
                "service/AppointmentServiceImpl.java", 1,
                // The open slots offered, and the clinician picked among them, who is checked again to book.
                "service/impl/PatientPortalServiceImpl.java", 2)));
        // Every booking checks the clinician here: all their records are locked before the check, or two hospitals
        // book the same minute at once.
        assertThat(count(Pattern.compile("staffRepository\\.lockAllOfSamePerson\\(staffId\\);\\s+"
            + "staffRepository\\.findLockedById\\(staffId\\);"))).as("servesNowUnderLock locks the person's records"
            + SourceScan.MANDATE).isEqualTo(Map.of("service/support/ActivePractitionerGuard.java", 1));
    }

    private static Map<String, Integer> count(Pattern pattern) throws IOException {
        Map<String, Integer> found = new TreeMap<>();
        for (Map.Entry<String, String> file : sources().entrySet()) {
            int hits = (int) pattern.matcher(file.getValue()).results().count();
            if (hits > 0) {
                found.put(file.getKey(), hits);
            }
        }
        return found;
    }

    private static Map<String, String> sources() throws IOException {
        Map<String, String> sources = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                sources.put(MAIN.relativize(file).toString().replace('\\', '/'),
                    SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8)));
            }
        }
        return sources;
    }
}
