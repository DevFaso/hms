package com.example.hms.architecture;

import com.example.hms.controller.InBasketController;
import com.example.hms.controller.LabOrderController;
import com.example.hms.controller.TransfusionController;
import com.example.hms.security.RoleExpansion;
import com.example.hms.service.LabResultServiceImpl;
import com.example.hms.service.impl.TransfusionServiceImpl;
import com.example.hms.service.maternity.ObstetricAlertEscalationWorker;
import com.example.hms.service.support.EmergencyReleasePolicy;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D1461 (round 35): the urgent review of a serologically incompatible release was filed for each
 * lab director, and the lab director could not open the In-Basket. The item was stored, nobody read
 * it, and nothing said so.
 *
 * <p>Every class that files an item names the roles it files for; each of those roles must get through
 * the controller, the portal's route and the portal's nav link. A new sender fails here until it is
 * added to {@link #RECIPIENTS}. The role sets are read from the code that picks the recipients, so a
 * sender that widens its circle fails here too.
 */
class InBasketRecipientGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Path ROUTES = Path.of("../hospital-portal/src/app/app.routes.ts");
    private static final Path SHELL = Path.of("../hospital-portal/src/app/shell/shell.ts");

    private static final Pattern FILES_AN_ITEM = Pattern.compile(
        "\\.createItem(?:InNewTransaction)?\\(|InBasketItem\\.builder\\(|inBasketItemRepository\\.save\\("
            // QA R117: a notice handed to StaffNoticeDelivery is filed there, for the readers its sender picks.
            + "|StaffNoticeDelivery\\.Notice[;(]");
    private static final Pattern QUOTED_ROLE = Pattern.compile("'(?:ROLE_)?([A-Z_]+)'");

    /** Every class that files an item, by file name, and whom. */
    private static final Map<String, Set<String>> RECIPIENTS = Map.ofEntries(
        // The requester, who ordered it; the nurse who ran the bag; the lab directors; the authoriser.
        Map.entry("TransfusionServiceImpl.java", union(
            rolesOf(constant(TransfusionController.class, "PRESCRIBER")),
            rolesOf(constant(TransfusionController.class, "BEDSIDE")),
            codes(setConstant(TransfusionServiceImpl.class, "LAB_DIRECTOR_ROLE_CODES")),
            // QA D4178: the lab managers recover an issued bag when the hospital has no lab director.
            codes(setConstant(TransfusionServiceImpl.class, "LAB_MANAGER_ROLE_CODES")),
            codes(EmergencyReleasePolicy.INCOMPATIBLE_AUTHORISER_ROLE_CODES))),
        // Stock alerts go to the laboratory staff assigned to the hospital holding the units.
        Map.entry("BloodStockAlertScheduler.java", codes(setConstant(
            com.example.hms.service.scheduled.BloodStockAlertScheduler.class, "ROLES"))),
        // QA D3351: the hospital's biologists, for a positive antibody screen and a crossmatch afterwards.
        Map.entry("PositiveAntibodyScreenService.java",
            codes(com.example.hms.service.support.PositiveAntibodyScreenPolicy.BIOLOGIST_ROLE_CODES)),
        // V380: an emergency O positive release, for the hospital's biologists (the review, the overdue
        // countersignature), the physician named and the clinician who asked for the blood (the
        // countersignature, the follow-up of the exposure).
        // V381: a release despite an incompatible crossmatch, for whoever may countersign it (a physician, the
        // laboratory director), whoever watches the patient afterwards, and the laboratory directors.
        Map.entry("IncompatibleReleaseNotices.java", union(
            codes(com.example.hms.service.support.IncompatibleReleaseAuthority.AUTHORISER_ROLE_CODES),
            codes(com.example.hms.service.transfusion.IncompatibleReleaseNotices.MONITOR_ROLE_CODES),
            codes(com.example.hms.service.transfusion.IncompatibleReleaseNotices.DIRECTOR_ROLE_CODES))),
        Map.entry("OPositiveReleaseNotices.java", union(
            rolesOf(constant(TransfusionController.class, "PRESCRIBER")),
            codes(com.example.hms.service.support.OPositiveReleaseAuthority.BIOLOGIST_ROLE_CODES),
            codes(com.example.hms.service.support.OPositiveReleaseAuthority.HIGH_RISK_DECIDER_ROLE_CODES))),
        // QA D4308: platform items (a provider to verify, an integration failing, a webhook switched off, a
        // hospital administrator's request), for the platform administrators.
        Map.entry("PlatformInbox.java", Set.of("SUPER_ADMIN")),
        // The clinician who ordered the test.
        Map.entry("LabResultServiceImpl.java", labOrderers()),
        Map.entry("LabSpecimenRejectionNotifier.java", labOrderers()),
        // The obstetric team, then the ward.
        Map.entry("ObstetricAlertEscalationWorker.java", union(
            codes(setConstant(ObstetricAlertEscalationWorker.class, "FIRST_NOTICE_ROLES")),
            codes(setConstant(ObstetricAlertEscalationWorker.class, "REMINDER_ROLES")),
            // K4: the covering clinician, the médecin-chef, the laboratory director of a transfusion alert.
            codes(setConstant(ObstetricAlertEscalationWorker.class, "LADDER_ROLES")))),
        // The urgent dispute of a death: the administrators of both hospitals, who decide it.
        Map.entry("DeathDisputeServiceImpl.java", codes(setConstant(com.example.hms.service.impl.DeathDisputeServiceImpl.class, "ADMIN_ROLE_CODES"))),
        // The treating clinicians of a running treatment, who assess it.
        // A held order's prescriber, who may have drafted it as a nurse or a midwife, and with nobody known the
        // hospital's doctors.
        Map.entry("OrderReviewAfterCommit.java", union(
            rolesOf(constant(TransfusionController.class, "PRESCRIBER")),
            rolesOf(constant(TransfusionController.class, "BEDSIDE")),
            codes(setConstant(com.example.hms.service.impl.OrderReviewAfterCommit.class, "FALLBACK_ROLE_CODES")))),
        // The review after an urgent dose exception (CR-01): the pharmacy, else a physician.
        Map.entry("PrescriptionServiceImpl.java", union(
            codes(setConstant(com.example.hms.service.PrescriptionServiceImpl.class, "URGENT_REVIEW_PHARMACY_ROLES")),
            codes(setConstant(com.example.hms.service.PrescriptionServiceImpl.class, "URGENT_REVIEW_PHYSICIAN_ROLES")))),
        // Policy 4: an allergy conflict held at the eMAR or the pharmacy, for the order's prescriber, its
        // signer and the encounter's clinician (who may be a nurse or a midwife).
        Map.entry("CurrentAllergyRecheck.java", union(
            rolesOf(constant(TransfusionController.class, "PRESCRIBER")),
            rolesOf(constant(TransfusionController.class, "BEDSIDE")))),
        // Provisional rule 2026-12-24: a dose given despite a strength conflict, told to the same readers as the
        // allergy conflict: the order's prescriber, its signer and the encounter's clinician.
        Map.entry("StrengthConflictAtBedside.java", union(
            rolesOf(constant(TransfusionController.class, "PRESCRIBER")),
            rolesOf(constant(TransfusionController.class, "BEDSIDE")))),
        // Provisional platform rule: a closed visit's unsigned note, for its author only, who wrote it as one
        // of the roles the note endpoint admits.
        Map.entry("UnsignedNoteFollowUp.java", noteAuthors()),
        // QA r129 A-01: a closed visit's unsigned prescription, for its prescriber, or for the visit's signing
        // physician when a nurse or a midwife drafted it.
        Map.entry("UnsignedPrescriptionFollowUp.java", rolesOf(constant(TransfusionController.class, "PRESCRIBER"))),
        // QA D1592: a baby a delivery could not register, for the delivering hospital's reception.
        Map.entry("NewbornRegistrationService.java", codes(setConstant(
            com.example.hms.service.maternity.NewbornRegistrationService.class, "PENDING_ROLE_CODES"))),
        // QA D1802: a death certificate a corrected birth outcome contradicts, for whoever may amend a certificate.
        Map.entry("StillbirthCertificateConflicts.java", codes(setConstant(
            com.example.hms.service.maternity.StillbirthCertificateConflicts.class, "REVIEWER_ROLE_CODES"))),
        // r53 (provisional rule 2026-11-14): a minor's labour admission, for the hospital's doctors, surgeons and
        // midwives (the safeguarding task) and its doctors and surgeons (the senior obstetric review).
        Map.entry("SafeguardingReviewWorker.java", union(
            codes(setConstant(com.example.hms.service.safeguarding.SafeguardingReviewWorker.class, "SAFEGUARDING_ROLE_CODES")),
            codes(setConstant(com.example.hms.service.safeguarding.SafeguardingReviewWorker.class, "SENIOR_REVIEW_ROLE_CODES")))),
        // Provisional rule 1 (2026-11-15): an urgent imaging study done without its pre-authorisation number,
        // for the hospital's billing staff, who obtain the authorisation afterwards.
        Map.entry("ImagingPreAuthorisationFollowUp.java", codes(setConstant(
            com.example.hms.service.imaging.ImagingPreAuthorisationFollowUp.class, "BILLING_ROLE_CODES"))),
        // QA D4140 (provisional): a nurse's or a midwife's imaging request waits for the hospital's physicians.
        Map.entry("ImagingAuthorisationRequestFollowUp.java", codes(setConstant(
            com.example.hms.service.imaging.ImagingAuthorisationRequestFollowUp.class, "PHYSICIAN_ROLE_CODES"))),
        // Policy rule 2 (2026-11-20, provisional): a newborn a midwife placed in a NICU cot, for the hospital's
        // physicians, who review it.
        Map.entry("MidwifeNewbornCare.java", codes(setConstant(
            com.example.hms.service.maternity.MidwifeNewbornCare.class, "PHYSICIAN_ROLE_CODES"))),
        // Policy rule 6 (V345): an urgency override of a fill's billing to review, and a third-party cover to
        // check, for the hospital's billing staff.
        Map.entry("DispenseBillingDeferralFollowUp.java", codes(setConstant(
            com.example.hms.service.pharmacy.DispenseBillingDeferralFollowUp.class, "BILLING_ROLE_CODES"))),
        // QA D4086 (r82): a staff chat message, for its recipient when they hold a role that reads the
        // whole in-basket.
        Map.entry("ChatInBasketNotifier.java", codes(setConstant(
            com.example.hms.service.ChatInBasketNotifier.class, "INBOX_READER_ROLE_CODES"))),
        // QA R117: an emergency blood request and a transfusion reaction, for the blood bank of the hospital, who
        // asked for the blood and the doctor of the stay, or the doctor covering.
        Map.entry("BloodBankNotices.java", union(
            codes(com.example.hms.service.transfusion.BloodBankNotices.BLOOD_BANK_ROLE_CODES),
            codes(com.example.hms.service.transfusion.BloodBankNotices.CLINICIAN_ROLE_CODES),
            codes(com.example.hms.service.lab.CriticalResultRecipients.DOCTOR_ROLES))),
        // QA R117: a critical imaging finding, for who ordered the study and who covers for them.
        Map.entry("ImagingCriticalNotificationService.java", codes(setConstant(
            com.example.hms.service.ImagingCriticalNotificationService.class, "IN_BASKET_ROLE_CODES"))),
        // QA R117: a patient handed over, for the colleague who takes them.
        Map.entry("NurseTaskServiceImpl.java", codes(setConstant(
            com.example.hms.service.impl.NurseTaskServiceImpl.class, "HANDOFF_RECIPIENT_ROLE_CODES"))),
        // The delivery and the store: every sender above reaches them.
        Map.entry("StaffNoticeDelivery.java", Set.of()),
        Map.entry("InBasketServiceImpl.java", Set.of()));

    /**
     * QA D4086 (r82): a chat message reaches the inbox of everybody who reads the whole in-basket. The
     * notifier's list holds every reader role of the controller except the hospital administrator (who,
     * with no other role, reads only the dispute reviews) and the super-admin (not a chat recipient).
     */
    @Test
    void theChatNotifierFilesForEveryRoleThatReadsTheWholeInBasket() {
        Set<String> readers = new TreeSet<>(rolesOf(constant(InBasketController.class, "READERS")));
        readers.removeAll(Set.of("HOSPITAL_ADMIN", "SUPER_ADMIN"));
        Set<String> chat = codes(setConstant(com.example.hms.service.ChatInBasketNotifier.class,
            "INBOX_READER_ROLE_CODES"));
        assertThat(chat)
            .as("a role that reads the whole in-basket is missing from ChatInBasketNotifier.INBOX_READER_ROLE_CODES"
                + SourceScan.MANDATE)
            .containsExactlyInAnyOrderElementsOf(readers);
    }

    /** The exception to E9 #67 stays one exception: no other sender files an item for a hospital administrator. */
    @Test
    void onlyTheDisputeReviewIsFiledForAHospitalAdministrator() {
        List<String> senders = new ArrayList<>();
        RECIPIENTS.forEach((sender, roles) -> {
            if (roles.stream().anyMatch(role -> role.contains("HOSPITAL_ADMIN"))) {
                senders.add(sender);
            }
        });
        org.assertj.core.api.Assertions.assertThat(senders).containsExactly("DeathDisputeServiceImpl.java");
    }

    @Test
    void everyClassThatFilesAnItemIsListedWithItsRecipients() throws IOException {
        List<String> senders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (FILES_AN_ITEM.matcher(code).find()) {
                    senders.add(file.getFileName().toString());
                }
            }
        }
        assertThat(senders)
            .as("a class files an in-basket item: name the roles it files for in RECIPIENTS (QA D1461)"
                + SourceScan.MANDATE)
            .containsExactlyInAnyOrderElementsOf(RECIPIENTS.keySet());
    }

    @Test
    void everyMappingOfTheControllerAdmitsEveryRecipient() {
        List<String> shut = new ArrayList<>();
        for (Method method : InBasketController.class.getDeclaredMethods()) {
            PreAuthorize guard = method.getAnnotation(PreAuthorize.class);
            if (guard == null) {
                continue;
            }
            Set<String> admitted = rolesOf(guard.value());
            RECIPIENTS.forEach((sender, roles) -> roles.stream()
                .filter(role -> !admits(admitted, role))
                .forEach(role -> shut.add(method.getName() + " shuts out " + role + ", filed by " + sender)));
        }
        assertThat(shut)
            .as("an in-basket item is filed for a role that cannot read it (QA D1461)" + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    void thePortalRouteAndNavLinkAdmitEveryRecipient() throws IOException {
        Set<String> route = rolesAfter(ROUTES, "path: 'in-basket'");
        Set<String> nav = rolesAfter(SHELL, "route: '/in-basket'");
        List<String> shut = new ArrayList<>();
        RECIPIENTS.forEach((sender, roles) -> roles.forEach(role -> {
            if (!admits(route, role)) {
                shut.add("the route shuts out " + role + ", filed by " + sender);
            }
            if (!admits(nav, role)) {
                shut.add("the nav link hides from " + role + ", filed by " + sender);
            }
        }));
        assertThat(shut)
            .as("an in-basket item is filed for a role the portal does not take there (QA D1461)"
                + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    void theLabDirectorIsARecipientTheGuardReads() {
        assertThat(RECIPIENTS.get("TransfusionServiceImpl.java"))
            .contains("LAB_DIRECTOR", "DOCTOR", "NURSE", "MIDWIFE");
        assertThat(RECIPIENTS.get("LabResultServiceImpl.java")).contains("DOCTOR", "NURSE");
        assertThat(RECIPIENTS.get("ObstetricAlertEscalationWorker.java"))
            .contains("DOCTOR", "MIDWIFE", "NURSE");
        assertThat(LabResultServiceImpl.class).isNotNull();
    }

    /** QA D1802: the reconciliation goes to exactly whoever may amend a death certificate, the super-admin aside. */
    @Test
    void theStillbirthConflictGoesToWhoeverMayAmendACertificate() {
        Set<String> amenders = new TreeSet<>(rolesOf(constant(com.example.hms.controller.MortalityController.class,
            "RECORDER")));
        amenders.remove("SUPER_ADMIN");
        assertThat(RECIPIENTS.get("StillbirthCertificateConflicts.java")).isEqualTo(amenders);
    }

    /** A physician or a surgeon IS a doctor (RoleExpansion), on the server and in the portal. */
    private static boolean admits(Set<String> admitted, String role) {
        return admitted.contains(role)
            || (admitted.contains("DOCTOR") && RoleExpansion.expand(List.of("ROLE_" + role)).contains("ROLE_DOCTOR"));
    }

    private static Set<String> noteAuthors() {
        for (Method method : com.example.hms.controller.EncounterController.class.getDeclaredMethods()) {
            if ("upsertEncounterNote".equals(method.getName())) {
                return rolesOf(method.getAnnotation(PreAuthorize.class).value());
            }
        }
        throw new IllegalStateException("EncounterController#upsertEncounterNote is gone");
    }

    private static Set<String> labOrderers() {
        for (Method method : LabOrderController.class.getDeclaredMethods()) {
            if ("createLabOrder".equals(method.getName())) {
                return rolesOf(method.getAnnotation(PreAuthorize.class).value());
            }
        }
        throw new IllegalStateException("LabOrderController#createLabOrder is gone");
    }

    private static Set<String> rolesAfter(Path file, String anchor) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        int at = text.indexOf(anchor);
        assertThat(at).as(anchor + " in " + file).isNotNegative();
        int open = text.indexOf("roles: [", at);
        return rolesOf(text.substring(open, text.indexOf(']', open)));
    }

    private static Set<String> rolesOf(String expression) {
        Set<String> roles = new TreeSet<>();
        Matcher matcher = QUOTED_ROLE.matcher(expression);
        while (matcher.find()) {
            roles.add(matcher.group(1));
        }
        return roles;
    }

    private static Set<String> codes(Collection<String> roles) {
        Set<String> out = new TreeSet<>();
        roles.forEach(role -> out.add(role.replaceFirst("^ROLE_", "")));
        return out;
    }

    @SafeVarargs
    private static Set<String> union(Set<String>... sets) {
        Set<String> out = new TreeSet<>();
        Arrays.stream(sets).forEach(out::addAll);
        return out;
    }

    private static String constant(Class<?> type, String name) {
        return (String) read(type, name);
    }

    @SuppressWarnings("unchecked")
    private static Collection<String> setConstant(Class<?> type, String name) {
        return (Collection<String>) read(type, name);
    }

    private static Object read(Class<?> type, String name) {
        try {
            Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(type.getSimpleName() + "#" + name + " is gone: the guard reads whom it picks", e);
        }
    }
}
