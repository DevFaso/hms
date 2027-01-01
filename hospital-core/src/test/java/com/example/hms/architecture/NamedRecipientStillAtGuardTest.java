package com.example.hms.architecture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A person named on a record (its prescriber, its responsible doctor, a department head, a panel provider) is told
 * about it while their staff record, account and role are switched on AND the staff record is still at the record's
 * hospital: {@code ActivePractitionerGuard.stillAt}. {@code ActivePractitionerGuard.isActive} alone says nothing
 * of the hospital; a staff record that moved keeps its id and stays active where it went.
 *
 * <ol>
 *   <li>Each service that picks a named person to tell does it through {@code stillAt}.</li>
 *   <li>Every other use of {@code isActive} in the services is listed here with what it decides. A new one fails
 *       until somebody says whether it picks a person to tell (then it is {@code stillAt}) or not.</li>
 * </ol>
 */
@DisplayName("A person named on a record is picked through ActivePractitionerGuard.stillAt")
class NamedRecipientStillAtGuardTest {

    private static final Path SERVICES = Path.of("src/main/java/com/example/hms/service");
    private static final Pattern IS_ACTIVE = Pattern.compile("ActivePractitionerGuard(?:\\.|::)isActive\\b");
    private static final Pattern STILL_AT = Pattern.compile("ActivePractitionerGuard\\.stillAt\\(");

    /** The services that tell a person named on a record, with the number of places each checks them. */
    private static final Map<String, Integer> NAMED_RECIPIENT_SITES = Map.ofEntries(
        Map.entry("notification/ReferralNotices.java", 1),
        Map.entry("notification/DischargeNotices.java", 1),
        Map.entry("notification/ConsultationNotices.java", 1),
        Map.entry("UnsignedPrescriptionFollowUp.java", 1),
        Map.entry("impl/PatientEducationServiceImpl.java", 1),
        Map.entry("CriticalValueNotificationService.java", 1),
        Map.entry("EncounterServiceImpl.java", 1),
        Map.entry("LabResultServiceImpl.java", 1),
        Map.entry("allergy/CurrentAllergyRecheck.java", 1),
        Map.entry("emar/StrengthConflictAtBedside.java", 1),
        Map.entry("impl/MicroCultureServiceImpl.java", 1),
        Map.entry("impl/MortalityServiceImpl.java", 1),
        Map.entry("impl/OrderReviewHoldServiceImpl.java", 2),
        Map.entry("lab/LabResultReleaseNotifier.java", 1),
        Map.entry("lab/LabSpecimenRejectionNotifier.java", 1),
        Map.entry("pro/ProScreeningEscalationService.java", 1),
        Map.entry("vitals/MaternalEarlyWarningService.java", 2),
        Map.entry("vitals/News2CareTeam.java", 2),
        Map.entry("vitals/News2EscalationService.java", 1));

    /** Uses of {@code isActive} that do not pick a person to tell about a record: file, count, what it decides. */
    private static final Map<String, Use> NOT_A_NAMED_RECIPIENT = Map.of(
        "AppointmentServiceImpl.java", new Use(2, "whether a practitioner's own hours can be read for a booking"),
        "EncounterServiceImpl.java", new Use(2,
            "new work at checkout (a follow-up, a recall), after the hospital of the staff record was compared"),
        "StaffDeactivationEffects.java", new Use(1, "which staff rows hand their work over"),
        "StaffSchedulingServiceImpl.java", new Use(1, "whether a shift may be given to a staff member"),
        "impl/ObgynReferralServiceImpl.java", new Use(1, "a referral's obstetrician, read by hospital first"),
        "impl/OnCallScheduleServiceImpl.java", new Use(1, "who may be put on the on-call rota"),
        "impl/PatientPortalServiceImpl.java", new Use(1, "providers a patient may book, read by hospital first"),
        "vitals/News2CareTeam.java", new Use(1,
            "on-call and on-shift names, kept only when they are in the hospital's own role holders"));

    private record Use(int count, String decides) {
    }

    @Test
    void everyNamedRecipientSiteAsksStillAt() throws IOException {
        Map<String, Integer> found = count(STILL_AT);
        assertThat(found)
            .as("services picking a person named on a record through ActivePractitionerGuard.stillAt: a site that "
                + "went back to isActive, or a new site, is to be decided here")
            .containsExactlyInAnyOrderEntriesOf(NAMED_RECIPIENT_SITES);
    }

    @Test
    void everyOtherUseOfIsActiveIsListedWithWhatItDecides() throws IOException {
        Map<String, Integer> expected = new TreeMap<>();
        NOT_A_NAMED_RECIPIENT.forEach((file, use) -> {
            assertThat(use.decides()).as(file).isNotBlank();
            expected.put(file, use.count());
        });
        assertThat(count(IS_ACTIVE))
            .as("ActivePractitionerGuard.isActive does not look at the hospital: to tell a person named on a record "
                + "use stillAt(staff, the record's hospital); otherwise list the use here with what it decides")
            .containsExactlyInAnyOrderEntriesOf(expected);
    }

    /** Occurrences per service file, by its path under the service package (forward slashes), the guard aside. */
    private static Map<String, Integer> count(Pattern pattern) throws IOException {
        Map<String, Integer> counts = new TreeMap<>();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(SERVICES)) {
            files = walk.filter(path -> path.toString().endsWith(".java")).toList();
        }
        assertThat(files).as("service sources found").isNotEmpty();
        for (Path file : files) {
            String name = SERVICES.relativize(file).toString().replace('\\', '/');
            if (name.equals("support/ActivePractitionerGuard.java")) {
                continue;
            }
            Matcher matcher = pattern.matcher(Files.readString(file, StandardCharsets.UTF_8));
            int n = 0;
            while (matcher.find()) {
                n++;
            }
            if (n > 0) {
                counts.put(name, n);
            }
        }
        return counts;
    }
}
