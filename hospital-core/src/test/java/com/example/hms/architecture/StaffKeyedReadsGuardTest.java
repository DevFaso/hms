package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1788, third round: a person has one staff record per hospital (V743), and a record can move to another
 * hospital. A query that matches the RECORD then shows one hospital's patients at another, and leaves work
 * unanswered where it was done; a check that compares two records refuses, or admits, the wrong person. Every query
 * for a clinician's work matches the person ({@code StaffRepository.PERSON}) at one hospital, and every check
 * compares the account ({@code CallerIdentity.sameUser}). The fields are read from the model, so a new one is
 * covered by itself. What may match a record is listed with its reason.
 */
@DisplayName("A clinician's work is read by person and hospital, never by staff record alone")
class StaffKeyedReadsGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");
    private static final Pattern STAFF_FIELD = Pattern.compile("(?:private|protected)\\s+Staff\\s+(\\w+)\\s*;");
    private static final Pattern DECLARATION = Pattern.compile("\\b(\\w+)\\s*\\(([^()]*(?:\\([^()]*\\)[^()]*)*)\\)\\s*;");

    /** Queries that match a record, or a column of the same name that holds an account. */
    private static final Map<String, String> QUERIES = new LinkedHashMap<>();
    /** Checks that compare two records. */
    private static final Map<String, String> CHECKS = new LinkedHashMap<>();

    static {
        QUERIES.put("AppointmentRepository.findByStaffId",
            "the super-admin reading every hospital, or no hospital named; at a hospital the person is matched");
        QUERIES.put("AppointmentRepository.findByStaff_Id",
            "the super-admin reading every hospital, or no hospital named; at a hospital the person is matched");
        QUERIES.put("AppointmentRepository.flagForReassignment",
            "the record being deactivated or moved away, at its hospital");
        QUERIES.put("AppointmentRepository.findUpcomingForStaff",
            "the record being deactivated or moved away, at its hospital");
        QUERIES.put("AppointmentRepository.findByCreatedBy_Id",
            "an account, not a staff record");
        QUERIES.put("AppointmentRepository.findByHospital_IdAndCreatedBy_Id",
            "an account, not a staff record");
        QUERIES.put("AuditEventLogRepository.matchesSelfBooking",
            "an account, not a staff record");
        QUERIES.put("DepartmentRepository.existsByHeadOfDepartmentId",
            "the department names its head by record, of its own hospital");
        QUERIES.put("DepartmentRepository.existsByHeadOfDepartment_Id",
            "the department names its head by record, of its own hospital");
        QUERIES.put("DepartmentRepository.findHeadOfDepartmentIdsIn",
            "the department names its head by record, of its own hospital");
        QUERIES.put("DepartmentRepository.clearHeadOfDepartment",
            "the department names its head by record, of its own hospital");
        QUERIES.put("DepartmentRepository.existsHeadInHospital",
            "the department names its head by record, of its own hospital");
        QUERIES.put("StaffRepository.findInDepartmentsHeadedBy",
            "the department names its head by record, of its own hospital");
        QUERIES.put("DischargeSummaryRepository.findByDischargingProvider_IdOrderByDischargeDateDesc",
            "the super-admin reading every hospital, or no hospital named; at a hospital the person is matched");
        QUERIES.put("EncounterNoteRepository.existsByEncounter_IdAndAuthor_Id",
            "an account, not a staff record");
        QUERIES.put("EncounterNoteRepository.findUnsignedByAuthorAtHospital",
            "an account, not a staff record");
        QUERIES.put("EncounterNoteRepository.findUnsignedByAuthor",
            "an account, not a staff record");
        QUERIES.put("EncounterRepository.findByStaff_Id",
            "the super-admin reading every hospital, or no hospital named; at a hospital the person is matched");
        QUERIES.put("EncounterRepository.findFirstByPatient_IdAndStaff_IdAndHospital_IdOrderByEncounterDateDesc",
            "the visit a new order is filed under, at one hospital: another record's visit is not reused");
        QUERIES.put("GeneralReferralRepository.findByReferringProviderIdOrderByCreatedAtDesc",
            "the super-admin reading every hospital, or no hospital named; at a hospital the person is matched");
        QUERIES.put("GeneralReferralRepository.findByReceivingProviderIdOrderByCreatedAtDesc",
            "the super-admin reading every hospital, or no hospital named; at a hospital the person is matched");
        QUERIES.put("InvoicePayerShareRepository.decide",
            "an account, not a staff record");
        QUERIES.put("InvoicePayerShareRepository.rejectWhole",
            "an account, not a staff record");
        QUERIES.put("InvoiceRefundRepository.decide",
            "an account, not a staff record");
        QUERIES.put("InvoiceRefundRepository.markCancelled",
            "an account, not a staff record");
        QUERIES.put("DispenseBillingDeferralRepository.findFirstByHospitalIdAndPrescriptionIdAndKindAndRequestedByAndReviewedAtIsNullOrderByRequestedAtDesc",
            "an account, not a staff record");
        QUERIES.put("OnCallScheduleRepository.findActiveByStaffIdAt",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("OnCallScheduleRepository.findByStaff_IdOrderByStartTimeDesc",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("OnCallScheduleRepository.findOverlapping",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("PrescriptionRepository.findByStaff_Id",
            "the super-admin reading every hospital, or no hospital named; at a hospital the person is matched");
        QUERIES.put("PrescriptionRepository.findByStaff_IdAndStatusIn",
            "the super-admin reading every hospital, or no hospital named; at a hospital the person is matched");
        QUERIES.put("PrescriptionRepository.keepSigningCredentials",
            "the licence is the one of this record: copied onto the orders signed with it, before the record changes it");
        QUERIES.put("ProcedureOrderRepository.findByOrderingProvider_IdOrderByOrderedAtDesc",
            "the super-admin reading every hospital, or no hospital named; at a hospital the person is matched");
        QUERIES.put("StaffAvailabilityRepository.findByStaff_IdAndHospital_IdAndDate",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("StaffAvailabilityRepository.existsByStaff_IdAndHospital_IdAndDate",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("StaffLeaveRequestRepository.existsOverlappingLeave",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("StaffLeaveRequestRepository.findTouchingOfStaff",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("StaffLeaveRequestRepository.findOverlapping",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("StaffLeaveRequestRepository.findLeavesOverlappingDate",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("StaffShiftRepository.findLiveShiftsBetween",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("StaffShiftRepository.findByStaff_IdAndShiftDateBetweenOrderByShiftDateAscStartTimeAsc",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("StaffShiftRepository.findLiveShiftsOfDay",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("StaffShiftRepository.findActiveShiftsBetween",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("StaffShiftRepository.findByStaff_IdAndShiftDateInAndStatusIn",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("StaffShiftRepository.findUpcomingScheduled",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("StaffShiftRepository.cancelUpcomingScheduled",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("AppointmentSlotRepository.existsByStaff_IdAndStartAt",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("AppointmentSlotRepository.findFirstByStaff_IdAndStartAt",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("AppointmentSlotRepository.findByStaff_IdAndSlotDate",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("AppointmentSlotRepository.findByStaff_IdAndStartAtAfterAndStatusInOrderByStartAtAsc",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("AppointmentSlotRepository.findByStaff_IdAndHospital_IdAndStartAtAfterAndStatusInOrderByStartAtAsc",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("AppointmentSlotRepository.searchOpen",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("SessionTemplateRepository.findByStaff_IdAndActiveTrue",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("SessionTemplateRepository.findByStaff_IdAndHospital_IdAndActiveTrue",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("StaffCredentialRenewalRepository.findByStaffIdOrderByRecordedAtDesc",
            "the licence renewals of one record, no patient");
        QUERIES.put("SessionTemplateRepository.isActiveForStaffNow",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("SessionTemplateRepository.stopActiveTemplates",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("AppointmentSlotRepository.blockFreeSlots",
            "planning of one record: dates and shifts, no patient");
        QUERIES.put("PaymentTransactionRepository.findReceivedByCashier",
            "an account, not a staff record");
        QUERIES.put("ImagingReportRepository.findAwaitingSignatureBy",
            "an account, not a staff record");
        CHECKS.put("service/DischargeApprovalServiceImpl.java",
            "1 another record named in the request must be the author's own (ownRecord)");
        CHECKS.put("service/DischargeSummaryServiceImpl.java",
            "1 another record named in the request must be the author's own (ownRecord)");
        CHECKS.put("model/Encounter.java",
            "1 the visit of an appointment keeps its record; a record that moves has its appointments reassigned");
        CHECKS.put("service/AppointmentServiceImpl.java",
            "2 whether an edit names another record: who is told, and whether the slot is checked again");
        CHECKS.put("service/EncounterServiceImpl.java",
            "2 one by account (the note's author); one keeps the assignment while an edit names the same record");
        CHECKS.put("service/LabOrderServiceImpl.java",
            "1 keeps the assignment while an edit names the same record");
        CHECKS.put("service/PrescriptionServiceImpl.java",
            "2 whether an edit changes the prescription; whether it keeps the record its author wrote it under");
        CHECKS.put("service/ReceptionServiceImpl.java",
            "1 the desk filters one hospital's list by the record it picked");
        CHECKS.put("service/ResultReviewServiceImpl.java",
            "1 by account: the note's author");
        CHECKS.put("service/StaffSchedulingServiceImpl.java",
            "3 two by account (who asked for the leave); one the head of a department of the hospital");
        CHECKS.put("service/TreatmentPlanServiceImpl.java",
            "1 an edit naming another record is then checked by account");
        CHECKS.put("service/impl/ConsultationServiceImpl.java",
            "1 whether an edit names another consultant");
        CHECKS.put("service/impl/FamilyHistoryServiceImpl.java",
            "1 whether an edit names another record");
        CHECKS.put("service/impl/ImmunizationServiceImpl.java",
            "1 whether an edit names another record");
        CHECKS.put("service/impl/SocialHistoryServiceImpl.java",
            "1 whether an edit names another record");
        CHECKS.put("service/pharmacy/RenewalAlertRouting.java",
            "1 the head of a department of the hospital");
        CHECKS.put("service/pharmacy/StockCountService.java",
            "2 by account: who counted");
    }

    @Test
    @DisplayName("queries")
    void aQueryMatchesThePerson() throws IOException {
        Set<String> fields = staffFields();
        assertThat(fields).as("the model's staff fields").contains("staff", "consultant", "orderingStaff")
            .hasSizeGreaterThan(20);
        String any = alternatives(fields);
        Pattern jpql = Pattern.compile("\\b\\w+\\.(?:" + any + ")(?:\\.id)?\\s*(?:=|<>|IN\\b)\\s*\\(?\\s*:\\w+",
            Pattern.CASE_INSENSITIVE);
        Pattern derived = Pattern.compile("(?:By|And|Or|_)(?:" + alternatives(fields.stream()
            .map(StaffKeyedReadsGuardTest::capitalised).collect(Collectors.toSet()))
            + ")(?:_?Id)?(?:In|Not)?(?=And|Or(?!der)|OrderBy|$)");
        Set<String> found = new TreeSet<>();
        for (Map.Entry<String, String> file : sources("repository").entrySet()) {
            String repository = file.getKey().substring(file.getKey().lastIndexOf('/') + 1).replace(".java", "");
            String source = file.getValue();
            Matcher method = DECLARATION.matcher(source);
            int from = source.indexOf('{');
            while (method.find()) {
                String before = source.substring(Math.max(0, Math.min(from, method.start())), method.start());
                boolean keyed = before.contains("@Query") || before.contains(".Query(") ? matchesARecord(jpql, any, before)
                    : derived.matcher(method.group(1)).find();
                if (keyed) {
                    found.add(repository + "." + method.group(1));
                }
                from = method.end();
            }
        }
        assertThat(found).as("a query matches a staff record. Match the person (StaffRepository.PERSON) at one hospital,"
            + " or list it here with the reason the record is right" + SourceScan.MANDATE)
            .isEqualTo(new TreeSet<>(QUERIES.keySet()));
    }

    /** A query written in pieces is read as one. */
    private static final Pattern JOINED = Pattern.compile("\"\\s*+\\+\\s*+\"");

    /** Queries that read the hospital from the staff record, with the reason that is right. */
    private static final Map<String, String> HOSPITAL_OF_THE_RECORD = Map.of(
        "AppointmentRepository.findByStaff_IdAndAppointmentDate", "when they are taken, at the record's own hospital",
        "AppointmentRepository.findOfSamePersonElsewhere", "when they are taken, everywhere else: the other half",
        "AppointmentSlotRepository.searchOpen", "a slot is offered only while its practitioner is still of its hospital",
        "OnCallScheduleRepository.findByHospitalAndWindow", "a rota has no hospital: it is of whoever is on it",
        "SessionTemplateRepository.findStaffIdByIdAndHospitalId", "both, at the hospital given: no other's row is locked",        "StaffRepository.findHospitalIdNow", "the record's hospital is what is asked, under its lock");

    @Test
    @DisplayName("the hospital is the request's, never read from the record inside the query")
    void theHospitalIsGiven() throws IOException {
        Pattern subquery = Pattern.compile("SELECT\\s+(\\w+)\\.hospital(?:\\.id)?\\s+FROM\\s+Staff\\s+\\1\\b|(?:,|\\bJOIN)\\s*Staff\\s+\\w+\\b"
            + "|\\b\\w+\\.(?:" + alternatives(staffFields()) + ")\\.hospital(?:\\.id)?\\s*(?:=|<>|IN\\b)");
        Set<String> found = new TreeSet<>();
        for (Map.Entry<String, String> file : sources("repository").entrySet()) {
            String repository = file.getKey().substring(file.getKey().lastIndexOf('/') + 1).replace(".java", "");
            Matcher method = DECLARATION.matcher(file.getValue());
            int from = file.getValue().indexOf('{');
            while (method.find()) {
                String before = JOINED.matcher(file.getValue().substring(Math.max(0, Math.min(from, method.start())),
                    method.start())).replaceAll("");
                if (subquery.matcher(before).find()) {
                    found.add(repository + "." + method.group(1));
                }
                from = method.end();
            }
        }
        // In a service ", Staff x" is a parameter: only what no Java says.
        Pattern written = Pattern.compile("\\bJOIN\\s+Staff\\s+\\w+\\b|\\b\\w+\\.(?:" + alternatives(staffFields())
            + ")\\.hospital(?:\\.id)?\\s*(?:=|<>|IN\\b)");
        for (String query : List.of("\"SELECT x FROM X x JOIN Staff s ON s.id = x.id\"",
                "\"WHERE x.staff.\"\n + \"hospital.id = :h\"")) {
            assertThat(written.matcher(JOINED.matcher(query).replaceAll("")).find()).as(query).isTrue();
        }
        sources("service").forEach((file, source) -> {
            if (written.matcher(JOINED.matcher(source).replaceAll("")).find()) {
                found.add(file);
            }
        });
        assertThat(found).as("a query takes its hospital from a staff record, which another request may be moving, and"
            + " which is not where the caller acts. Pass the acting hospital (StaffRecords.work)" + SourceScan.MANDATE)
            .isEqualTo(new TreeSet<>(HOSPITAL_OF_THE_RECORD.keySet()));
    }

    @Test
    @DisplayName("queries written in services")
    void aQueryOutsideARepositoryMatchesThePerson() throws IOException {
        String any = alternatives(staffFields());
        Pattern jpql = Pattern.compile("\\b\\w+\\.(?:" + any + ")\\.id\\s*(?:=|<>|IN\\b)\\s*\\(?\\s*:");
        Set<String> found = new TreeSet<>();
        sources("service").forEach((file, source) -> {
            if (matchesARecord(jpql, any, source)) {
                found.add(file);
            }
        });
        assertThat(found).as("a query in a service matches a staff record" + SourceScan.MANDATE).isEmpty();
    }

    @Test
    @DisplayName("checks")
    void aCheckComparesTheAccount() throws IOException {
        Pattern getter = Pattern.compile("\\.get(?:" + alternatives(staffFields().stream()
            .map(StaffKeyedReadsGuardTest::capitalised).collect(Collectors.toSet())) + ")\\(\\)\\.getId\\(\\)");
        Map<String, Integer> found = new TreeMap<>();
        for (String root : List.of("service", "controller", "security", "model")) {
            sources(root).forEach((file, source) -> {
                Set<Integer> statements = new TreeSet<>();
                Matcher use = getter.matcher(source);
                while (use.find()) {
                    int start = Math.max(source.lastIndexOf(';', use.start()),
                        Math.max(source.lastIndexOf('{', use.start()), source.lastIndexOf('}', use.start())));
                    int end = Stream.of(";", "{", "}").mapToInt(mark -> source.indexOf(mark, use.end()))
                        .filter(at -> at > 0).min().orElse(source.length());
                    String statement = source.substring(start + 1, end);
                    if (statement.contains("equals(") && !statement.contains("sameUser")) {
                        statements.add(start);
                    }
                }
                if (!statements.isEmpty()) {
                    found.put(file, statements.size());
                }
            });
        }
        Map<String, Integer> listed = new TreeMap<>();
        CHECKS.forEach((file, why) -> listed.put(file, Integer.parseInt(why.substring(0, why.indexOf(' ')))));
        assertThat(found).as("a check compares staff records. Compare the account (CallerIdentity.sameUser), or list it"
            + " here with the number of checks and the reason" + SourceScan.MANDATE).isEqualTo(listed);
    }

    /** The field compared itself, or a staff record joined under a name of its own and compared by it. */
    private static boolean matchesARecord(Pattern jpql, String fields, String query) {
        if (jpql.matcher(query).find()) {
            return true;
        }
        return Pattern.compile("\\bJOIN\\s+(?:FETCH\\s+)?\\w+\\.(?:" + fields + ")\\s+(?:AS\\s+)?(\\w+)\\b", Pattern.CASE_INSENSITIVE)
            .matcher(query).results().map(join -> join.group(1))
            .anyMatch(name -> Pattern.compile("\\b" + name + "\\.id\\s*(?:=|<>|IN\\b)\\s*\\(?\\s*:").matcher(query).find());
    }

    private static Set<String> staffFields() throws IOException {
        Set<String> fields = new TreeSet<>();
        sources("model").values().forEach(source -> STAFF_FIELD.matcher(source).results()
            .forEach(field -> fields.add(field.group(1))));
        return fields;
    }

    /** Longest first: {@code staff} never hides {@code staffMember}. */
    private static String alternatives(Set<String> names) {
        return names.stream().sorted(Comparator.comparingInt(String::length).reversed()
            .thenComparing(Comparator.naturalOrder())).collect(Collectors.joining("|"));
    }

    private static String capitalised(String name) {
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private static Map<String, String> sources(String root) throws IOException {
        try (Stream<Path> files = Files.walk(MAIN.resolve(root))) {
            Map<String, String> read = new TreeMap<>();
            files.filter(file -> file.toString().endsWith(".java")).forEach(file -> {
                try {
                    read.put(MAIN.relativize(file).toString().replace('\\', '/'),
                        SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8)));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            return read;
        }
    }
}
