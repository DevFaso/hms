package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1732 (rounds 6 and 7): a deactivation hands over a practitioner's appointments and weekly templates
 * under the staff row's write lock. A write that checked the practitioner first and took the lock (or none)
 * afterwards could put work on someone deactivated in between: a booking, a reassignment, a template edit or
 * reactivation. And an edit that saved a whole appointment read before the hand-over wrote the old flag back.
 *
 * <p>The class: in the services that write that work, a practitioner check outside the lock, and an
 * appointment row without an optimistic version. Each method there that checks a practitioner must do it
 * under the lock ({@code requireUnderLock} or {@code requireIfChangedUnderLock}); a plain check may stand only as
 * an early refusal in a method that also checks under the lock.
 */
@DisplayName("Review of #1732: practitioners are checked under the staff lock where their work is handed over")
class PractitionerCheckUnderLockGuardTest {

    private static final Path SERVICE = Path.of("src/main/java/com/example/hms/service");
    /**
     * The writers of the work a deactivation hands over: appointments (staff desk, patient portal) and templates;
     * review of #1739: slots, department heads, consultations and referrals, which name a practitioner too.
     */
    private static final List<Path> HANDED_OVER_WRITERS = List.of(
        SERVICE.resolve("AppointmentServiceImpl.java"),
        SERVICE.resolve("impl/PatientPortalServiceImpl.java"),
        SERVICE.resolve("scheduling/SessionTemplateServiceImpl.java"),
        SERVICE.resolve("scheduling/SlotInventoryServiceImpl.java"),
        SERVICE.resolve("DepartmentServiceImpl.java"),
        SERVICE.resolve("impl/ConsultationServiceImpl.java"),
        SERVICE.resolve("impl/GeneralReferralServiceImpl.java"));

    private static final Pattern PLAIN_CHECK = Pattern.compile("ActivePractitionerGuard\\.(require|requireIfChanged|requireAt)\\(");
    private static final Pattern METHOD_START = Pattern.compile(
        "(?m)^    (?=\\S)(?:(?:public|private|protected|static|final|synchronized|default)[ \\t]+)*"
            + "(?:<[^>\\n]+>[ \\t]+)?[\\w<>\\[\\],?.]+(?:[ \\t]*,[ \\t]*[\\w<>\\[\\]?.]+)*[ \\t]+(\\w+)[ \\t]*\\(");

    @Test
    @DisplayName("every practitioner check in a hand-over writer runs under the staff lock")
    void everyCheckRunsUnderTheLock() throws IOException {
        List<String> outsideTheLock = new ArrayList<>();
        int underLock = 0;
        for (Path file : HANDED_OVER_WRITERS) {
            String src = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
            underLock += countOf(src, "UnderLock(staffRepository");
            Matcher check = PLAIN_CHECK.matcher(src);
            while (check.find()) {
                String body = enclosingBody(src, check.start());
                if (body == null || !body.contains("UnderLock(staffRepository")) {
                    outsideTheLock.add(file.getFileName() + "#" + enclosingName(src, check.start()));
                }
            }
        }
        assertThat(underLock).as("the scan must see the locked checks, or it scans nothing").isGreaterThanOrEqualTo(14);
        assertThat(outsideTheLock)
            .as("checks the practitioner without the staff lock a deactivation holds: use "
                + "ActivePractitionerGuard.requireUnderLock / requireIfChangedUnderLock (QA r111 P3-01)"
                + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    @DisplayName("a visit moved to a new date or time is checked against its practitioner, kept or not (round 14)")
    void aMoveChecksThePractitionerEvenWhenKept() throws IOException {
        String appointments = SourceScan.stripComments(Files.readString(
            SERVICE.resolve("AppointmentServiceImpl.java"), StandardCharsets.UTF_8));
        assertThat(SourceScan.methodBody(appointments, "updateAppointment"))
            .as("the desk edit (and the prenatal reschedule, which goes through it) checks the practitioner of any "
                + "move, not only a change of practitioner (review of #1732, round 14)")
            .contains("boolean moved = movesTheVisit(request, existing, staff);")
            // Review of #1734: handing the visit to another patient is new work too, and keeps no exemption.
            .contains("boolean newWork = moved || !samePatient;")
            .contains("boolean keptInPlace = !newWork")
            .contains("ActivePractitionerGuard.requireUnderLock(staffRepository, staff, hospital.getId(), FIELD_STAFF_ID)")
            .doesNotContain("requireIfChangedUnderLock(");
        String portal = SourceScan.stripComments(Files.readString(
            SERVICE.resolve("impl/PatientPortalServiceImpl.java"), StandardCharsets.UTF_8));
        assertThat(SourceScan.methodBody(portal, "rescheduleMyAppointment"))
            .as("the patient's own reschedule keeps the practitioner: it is checked under the lock too")
            .contains("ActivePractitionerGuard.requireUnderLock(");
        String prenatal = SourceScan.stripComments(Files.readString(
            SERVICE.resolve("PrenatalSchedulingServiceImpl.java"), StandardCharsets.UTF_8));
        assertThat(SourceScan.methodBody(prenatal, "reschedulePrenatalAppointment"))
            .as("the prenatal reschedule lands through the desk edit, which checks the move")
            .contains("appointmentService.updateAppointment(");
    }

    @Test
    @DisplayName("an appointment edit read before the hand-over cannot write the old flag back")
    void appointmentsAreVersionedAndTheHandOverBumpsTheVersion() throws IOException, NoSuchFieldException {
        Field version = com.example.hms.model.Appointment.class.getDeclaredField("version");
        assertThat(version.isAnnotationPresent(jakarta.persistence.Version.class)).isTrue();

        String repository = Files.readString(Path.of("src/main/java/com/example/hms/repository/AppointmentRepository.java"),
            StandardCharsets.UTF_8);
        int at = repository.indexOf("int flagForReassignment(");
        assertThat(at).isPositive();
        String query = repository.substring(repository.lastIndexOf("@Query", at), at);
        assertThat(query).contains("a.version = a.version + 1");
    }

    @Test
    @DisplayName("template edits read the template under its practitioner's lock, and generation re-checks under it")
    void templateWritesAndGenerationRunUnderTheLock() throws IOException {
        String templates = SourceScan.stripComments(Files.readString(
            SERVICE.resolve("scheduling/SessionTemplateServiceImpl.java"), StandardCharsets.UTF_8));
        List<String> readOutsideTheLock = new ArrayList<>();
        for (int at = templates.indexOf("loadScoped(id)"); at >= 0; at = templates.indexOf("loadScoped(id)", at + 1)) {
            if (!"loadScopedUnderStaffLock".equals(enclosingName(templates, at))) {
                readOutsideTheLock.add(enclosingName(templates, at));
            }
        }
        assertThat(readOutsideTheLock)
            .as("an existing template is read only after its practitioner is locked (loadScopedUnderStaffLock): "
                + "an edit that waited for a deactivation must not save an older active copy back (review of #1732)")
            .isEmpty();
        assertThat(templates)
            .as("only the acting hospital's staff are looked up and locked (review of #1732, round 12)")
            .contains("findStaffIdByIdAndHospitalId(id, hospitalId)").contains("existsByIdAndHospital_Id(requestedStaffId, hospitalId)")
            .doesNotContain("findStaffIdById(id)").contains("staffRepository.findLockedById(staffId)")
            .as("both practitioners of a transfer are locked in one fixed order, with every record they have (review of #1732, round 10; of #1788)")
            .contains("staffRepository.lockAllOfSamePeople(practitioners)").doesNotContain("staffRepository::findLockedById")
            .as("all in one go: a template that changed hands meanwhile is refused (409), never re-locked while a "
                + "lock is held out of order (review of #1732, round 11)")
            .contains("OptimisticLockingFailureException(\"concurrent.modification\")")
            .doesNotContain("attempt <");

        String slots = SourceScan.stripComments(Files.readString(
            SERVICE.resolve("scheduling/SlotInventoryServiceImpl.java"), StandardCharsets.UTF_8));
        // The « Générer » button and the nightly job share one generation, and it holds the re-check.
        assertThat(SourceScan.methodBody(slots, "generate")).contains("materialise(hospitalId, start, end)");
        assertThat(SourceScan.methodBody(slots, "generateRollingHorizon")).contains("materialise(hospitalId, start, end)");
        assertThat(SourceScan.methodBody(slots, "materialise")).contains("stillGenerates(template)");
        assertThat(SourceScan.methodBody(slots, "stillGenerates"))
            .as("generation re-checks the practitioner and the template under the lock (review of #1732)")
            .contains("findLockedById(").contains("isActivePractitionerNow(")
            .as("and that the practitioner is still at the template's hospital (review of #1739)")
            .contains("belongsToHospitalNow(staffId, template.getHospital().getId())")
            .as("and that the template is still this practitioner's (review of #1732, round 10)")
            .contains("isActiveForStaffNow(template.getId(), staffId)")
            .as("and slices the template as it stands now, not the copy listed before the lock (round 11)")
            .contains("entityManager.refresh(template)");
    }

    @Test
    @DisplayName("Review of #1739: the obstetric referral's acknowledgement checks the obstetrician under the lock")
    void obgynAcknowledgementRunsUnderTheLock() throws IOException {
        String obgyn = SourceScan.stripComments(Files.readString(
            SERVICE.resolve("impl/ObgynReferralServiceImpl.java"), StandardCharsets.UTF_8));
        assertThat(SourceScan.methodBody(obgyn, "acknowledgeReferral"))
            .as("its refusal is an unknown user (404), so it asks the guard's boolean form, under the lock")
            .contains("ActivePractitionerGuard.servesNowUnderLock(staffRepository, obgynStaff.getId(), referralHospitalId)");
    }

    private static int countOf(String src, String token) {
        int n = 0;
        for (int i = src.indexOf(token); i >= 0; i = src.indexOf(token, i + 1)) {
            n++;
        }
        return n;
    }

    private static String enclosingName(String src, int offset) {
        Matcher start = METHOD_START.matcher(src);
        String name = null;
        while (start.find() && start.start() < offset) {
            name = start.group(1);
        }
        return name;
    }

    private static String enclosingBody(String src, int offset) {
        Matcher start = METHOD_START.matcher(src);
        int from = -1;
        while (start.find() && start.start() < offset) {
            from = start.start();
        }
        if (from < 0) {
            return null;
        }
        int open = src.indexOf('{', from);
        int depth = 0;
        for (int i = open; i >= 0 && i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return src.substring(from, i + 1);
            }
        }
        return null;
    }
}
