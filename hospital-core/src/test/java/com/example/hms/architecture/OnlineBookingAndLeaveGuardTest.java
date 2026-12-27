package com.example.hms.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.hms.repository.scheduling.AppointmentSlotRepository;
import com.example.hms.testsupport.SourceScan;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;

/**
 * Two settings that were saved and changed nothing, kept true on every path:
 *
 * <ul>
 *   <li>"Online booking" on a visit type: a patient is offered, and takes, only the slots of a type that has it
 *       on (or of no type). Every patient read of the slot inventory goes through the four patient methods of
 *       {@code AppointmentSlotPolicy}; the search the desk and the waitlist share is never narrowed.</li>
 *   <li>Approved staff leave: no path gives the clinician a new visit inside it. Every method that builds an
 *       appointment, and every one that asks whether a clinician is available, reads the leave.</li>
 * </ul>
 */
class OnlineBookingAndLeaveGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");
    private static final Path MIGRATIONS = Paths.get("src/main/resources/db/migration");

    /** What reads a clinician's approved leave before a booking, a move or an offer. */
    private static final List<String> LEAVE_CHECKS = List.of(
        "requireNotOnApprovedLeave(", "onApprovedLeave(", "requirePublishedFreeSlot(", "requireNotOnLeave(");

    @Test
    void everyPatientReadOfTheSlotsAsksWhetherAPatientMayBookThem() {
        String policy = SourceScan.stripComments(read(MAIN.resolve("service/scheduling/AppointmentSlotPolicy.java")));
        for (String method : List.of("requirePublishedFreeSlot", "offerableAt", "openOn", "hasSlotOutsideLeave")) {
            assertThat(SourceScan.methodBody(policy, method))
                .as("AppointmentSlotPolicy.%s is a patient's read: it keeps to slots a patient may book", method)
                .isNotNull().contains("patientMayBook");
        }
        // The departments with something to book: the patient query, then the leave over each clinician's slots.
        assertThat(SourceScan.methodBody(policy, "departmentsWithOpenSlots"))
            .contains("findPatientOpenSlotSpans(", "hasSlotOutsideLeave(");
        assertThat(SourceScan.methodBody(policy, "hasSlotOutsideLeave")).contains("ApprovedLeave.covers(");
    }

    @Test
    void thePatientQueryCarriesTheRuleAndTheSharedSearchDoesNot() throws NoSuchMethodException {
        String patientQuery = AppointmentSlotRepository.class.getMethod("findPatientOpenSlotSpans",
            java.util.UUID.class, java.time.LocalDateTime.class, java.time.LocalDateTime.class)
            .getAnnotation(Query.class).value();
        assertThat(patientQuery).contains(AppointmentSlotRepository.PATIENT_MAY_BOOK, "LEFT JOIN s.visitType vt",
            AppointmentSlotRepository.SERVED_HERE);
        assertThat(AppointmentSlotRepository.PATIENT_MAY_BOOK).contains("vt.id IS NULL", "vt.patientBookable = true");
        // The desk and the waitlist offer every visit type: their search is not narrowed.
        String shared = java.util.Arrays.stream(AppointmentSlotRepository.class.getMethods())
            .filter(m -> m.getName().equals("searchOpen")).findFirst().orElseThrow()
            .getAnnotation(Query.class).value();
        assertThat(shared).doesNotContain("patientBookable");
    }

    @Test
    void noPatientServiceReadsTheSlotInventoryPastThePolicy() {
        for (String file : List.of("service/impl/PatientPortalServiceImpl.java")) {
            String src = SourceScan.stripComments(read(MAIN.resolve(file)));
            assertThat(src).as("%s reads slots through AppointmentSlotPolicy only", file)
                .doesNotContain("AppointmentSlotRepository", "searchOpen(", "slotInventoryService.searchOpen",
                    "findByDepartment_IdAndStartAt(", "findFirstByStaff_IdAndStartAt(");
        }
        // The slot inventory's own endpoints are the desk's: no patient role is admitted there.
        assertThat(SourceScan.stripComments(read(MAIN.resolve("controller/SlotInventoryController.java"))))
            .doesNotContain("ROLE_PATIENT").doesNotContain("'PATIENT'");
    }

    @Test
    void existingVisitTypesWereSwitchedOnOnceSoNothingDisappeared() {
        String sql = read(MIGRATIONS.resolve("V790__visit_types_bookable_online_backfill.sql"));
        assertThat(sql).contains("UPDATE clinical.visit_types", "SET patient_bookable = TRUE");
        assertThat(read(MIGRATIONS.resolve("changelog.xml")))
            .contains("path=\"V790__visit_types_bookable_online_backfill.sql\"");
    }

    @Test
    void whoeverAsksWhetherAClinicianIsAvailableIsToldOfTheirApprovedLeave() {
        String availability = SourceScan.stripComments(read(MAIN.resolve("service/StaffAvailabilityServiceImpl.java")));
        assertThat(SourceScan.methodBody(availability, "availableAt"))
            .contains("ApprovedLeave.covers(", "ApprovedLeave.touching(");
        assertThat(SourceScan.methodBody(availability, "isStaffAvailable")).contains("availableAt(");
        // The endpoint's answer reads the leave at the hospital it checked, never at one read a second time.
        assertThat(SourceScan.methodBody(availability, "isStaffAvailableAtActingHospital"))
            .contains("actingHospitalIdOrNullForGlobal()", "availableAt(staffId, servedHospitalId,")
            .doesNotContain("isStaffAvailable(");
        // One reading of a leave (APPROVED only, part-day hours, the hospital it was asked at).
        String rule = read(MAIN.resolve("service/support/ApprovedLeave.java"));
        assertThat(rule).contains("Set.of(StaffLeaveStatus.APPROVED)", "hospitalId.equals(leave.getHospital().getId())");
    }

    @Test
    void everyMethodThatBuildsAnAppointmentReadsTheApprovedLeave() {
        List<String> unchecked = new ArrayList<>();
        int seen = 0;
        for (Path file : javaFiles()) {
            String rel = MAIN.relativize(file).toString().replace('\\', '/');
            // Mapping is not booking; the FHIR mapper builds HAPI's own Appointment; the seeder writes dev fixtures.
            if (rel.startsWith("mapper/") || rel.startsWith("fhir/") || rel.startsWith("model/")
                    || rel.equals("bootstrap/DevSyntheticDataSeeder.java")) {
                continue;
            }
            String src = SourceScan.stripComments(read(file));
            for (String token : List.of("new Appointment(", "Appointment.builder(")) {
                for (int at = src.indexOf(token); at >= 0; at = src.indexOf(token, at + 1)) {
                    if (at > 0 && (Character.isJavaIdentifierPart(src.charAt(at - 1)) || src.charAt(at - 1) == '.')
                            && !src.startsWith("model.", Math.max(0, at - 6))) {
                        continue; // another type whose name ends in Appointment
                    }
                    seen++;
                    if (!readsTheLeave(src, enclosingMethod(src, at))) {
                        unchecked.add(rel + ":" + SourceScan.lineOf(src, at));
                    }
                }
            }
        }
        assertThat(seen).as("appointment builders found (desk, portal, slot, referral, follow-up)")
            .isGreaterThanOrEqualTo(5);
        assertThat(unchecked)
            .as("an appointment is built with no read of the clinician's approved leave: call "
                + "AppointmentSlotPolicy.requireNotOnApprovedLeave (staff) or requirePublishedFreeSlot (patient)")
            .isEmpty();
    }

    @Test
    void everyMoveOfAVisitReadsTheApprovedLeave() {
        String desk = SourceScan.stripComments(read(MAIN.resolve("service/AppointmentServiceImpl.java")));
        // The booking and the move. (No status brings a visit back to a time still ahead: a cancelled visit is
        // final, and a missed one is past.)
        // Each reads the leave under the practitioner's lock, which a leave approval takes too: an approval
        // that commits while the booking waits is seen.
        for (String method : List.of("createAppointment", "updateAppointment")) {
            String body = SourceScan.methodBody(desk, method);
            assertThat(body).as(method).contains("slotPolicy.requireNotOnApprovedLeave(");
            assertThat(body.indexOf("ActivePractitionerGuard.requireUnderLock(")).as(method + " locks first")
                .isBetween(0, body.indexOf("slotPolicy.requireNotOnApprovedLeave("));
        }
        // The staff answer names the clinician and the leave: a patient on the same endpoint is not given it.
        String create = SourceScan.methodBody(desk, "createAppointment");
        int leaveRefusal = create.indexOf("slotPolicy.requireNotOnApprovedLeave(");
        assertThat(create.substring(create.lastIndexOf("if (", leaveRefusal), leaveRefusal))
            .as("the leave is named to staff only").contains("if (isStaffOrAdmin)");
        String referral = SourceScan.methodBody(
            SourceScan.stripComments(read(MAIN.resolve("service/impl/GeneralReferralServiceImpl.java"))),
            "createAppointmentForReferral");
        assertThat(referral.indexOf("ClinicianBookings.toBook(")).as("the referral locks the provider first")
            .isBetween(0, referral.indexOf("slotPolicy.onApprovedLeave("));
        String approval = SourceScan.stripComments(read(MAIN.resolve("service/StaffSchedulingServiceImpl.java")));
        assertThat(SourceScan.methodBody(approval, "cancelOverlappingShiftsForLeave"))
            .as("a leave approval holds the staff row's lock").contains("staffRepository.findLockedById(");
        assertThat(SourceScan.methodBody(approval, "decideLeave")).contains("cancelOverlappingShiftsForLeave(");
        assertThat(SourceScan.methodBody(desk, "bookingTimeRefusal")).contains("slotPolicy.onApprovedLeave(");
        String portal = SourceScan.stripComments(read(MAIN.resolve("service/impl/PatientPortalServiceImpl.java")));
        assertThat(SourceScan.methodBody(portal, "rescheduleMyAppointment")).contains("requirePublishedFreeSlot(");
        // The published slot a patient takes is refused inside the leave.
        String policy = SourceScan.stripComments(read(MAIN.resolve("service/scheduling/AppointmentSlotPolicy.java")));
        assertThat(SourceScan.methodBody(policy, "requirePublishedFreeSlot")).contains("onApprovedLeave(");
    }

    @Test
    void theScanSeesABuilderWithNoLeaveRead() {
        String src = """
            class X {
                void book() {
                    repo.save(Appointment.builder().build());
                }
                void checked() {
                    slotPolicy.requireNotOnApprovedLeave(a, b, c, d, e);
                    repo.save(Appointment.builder().build());
                }
                void viaHelper() {
                    guard();
                    repo.save(new Appointment());
                }
                private void guard() {
                    if (slotPolicy.onApprovedLeave(a, b, c, d)) { return; }
                }
            }
            """;
        assertThat(readsTheLeave(src, enclosingMethod(src, src.indexOf("Appointment.builder(")))).isFalse();
        assertThat(readsTheLeave(src, enclosingMethod(src, src.lastIndexOf("Appointment.builder(")))).isTrue();
        assertThat(readsTheLeave(src, enclosingMethod(src, src.indexOf("new Appointment(")))).isTrue();
    }

    /** The method body reads the leave itself, or calls a helper of the same file that does (to a fixpoint). */
    private static boolean readsTheLeave(String src, String body) {
        java.util.Set<String> visited = new java.util.HashSet<>();
        java.util.Deque<String> bodies = new java.util.ArrayDeque<>(List.of(body));
        while (!bodies.isEmpty()) {
            String next = bodies.pop();
            if (LEAVE_CHECKS.stream().anyMatch(next::contains)) {
                return true;
            }
            for (String name : unqualifiedCalls(next)) {
                if (visited.add(name)) {
                    String helper = SourceScan.methodBody(src, name);
                    if (helper != null) {
                        bodies.push(helper);
                    }
                }
            }
        }
        return false;
    }

    /** The names called with no receiver in {@code body}: {@code name(} not preceded by a dot. */
    private static java.util.Set<String> unqualifiedCalls(String body) {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        for (int open = body.indexOf('('); open >= 0; open = body.indexOf('(', open + 1)) {
            int start = open;
            while (start > 0 && Character.isJavaIdentifierPart(body.charAt(start - 1))) {
                start--;
            }
            if (start < open && (start == 0 || body.charAt(start - 1) != '.')) {
                names.add(body.substring(start, open));
            }
        }
        return names;
    }

    /** The body of the method (declared at class level, four spaces in) around {@code index}. */
    private static String enclosingMethod(String src, int index) {
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("\\n    (?:public|private|protected|static|void|[A-Z])[^\\n;=(]*+\\(").matcher(src);
        int start = -1;
        while (m.find() && m.start() < index) {
            start = m.start();
        }
        int open = SourceScan.indexOfOutsideLiterals(src, '{', Math.max(start, 0));
        return src.substring(open, SourceScan.closingBrace(src, open) + 1);
    }

    private static List<Path> javaFiles() {
        try (Stream<Path> files = Files.walk(MAIN)) {
            return files.filter(p -> p.toString().endsWith(".java")).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
