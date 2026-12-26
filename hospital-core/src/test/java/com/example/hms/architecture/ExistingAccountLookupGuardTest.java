package com.example.hms.architecture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1246 (findings 2 and round 2): an administrator's form that finds
 * an EXISTING account by something typed (a username, an e-mail, a phone, a
 * licence number) and then attaches a role to it is a way to reach any account
 * of the platform. An organisation admin named a patient by phone number on
 * {@code POST /assignments}, and another organisation's clinician by licence
 * number on {@code POST /users/admin-register}, which also echoed their
 * contact details, forced their password and restored a deleted account.
 *
 * <p>QA D4020: a hospital admin did the same on {@code POST /assignments} with
 * any account of another hospital. Both lookups are now held to one rule for
 * every caller but the super-admin ({@code UserAccountAccess.holderReach}: an
 * account that already holds a staff assignment where the caller registers
 * staff). This keeps it so: the platform-wide licence lookup has ONE caller,
 * each of the two lookups is followed, in its own method, by the check that
 * holds it, and every {@code /assignments} write that creates a row goes
 * through the one method that applies it.
 */
class ExistingAccountLookupGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");

    private static String read(String relative) throws IOException {
        return Files.readString(MAIN.resolve(relative), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    /** {@code file -> number of calls} of a method across the main sources, the repository's own declaration aside. */
    private static Map<String, Integer> callers(String call, String declaredIn) throws IOException {
        Pattern pattern = Pattern.compile(Pattern.quote(call) + "\\s*\\(");
        Map<String, Integer> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            List<Path> sources = files.filter(p -> p.toString().endsWith(".java")).toList();
            assertThat(sources).as("the main sources were read").hasSizeGreaterThan(1000);
            for (Path source : sources) {
                String name = MAIN.relativize(source).toString().replace('\\', '/');
                if (name.equals(declaredIn)) {
                    continue;
                }
                Matcher matcher = pattern.matcher(Files.readString(source, StandardCharsets.UTF_8));
                int calls = 0;
                while (matcher.find()) {
                    calls++;
                }
                if (calls > 0) {
                    found.put(name, calls);
                }
            }
        }
        return found;
    }

    @Test
    @DisplayName("the platform-wide licence lookup has one caller, and that caller holds the match before it uses it")
    void theLicenceLookupIsHeldWhereItIsMade() throws IOException {
        assertThat(callers("findUserIdByLicense", "repository/StaffRepository.java"))
            .as("StaffRepository.findUserIdByLicense finds a clinician of ANY hospital: a new caller must hold the"
                + " match to UserAccountAccess (who may attach it, what is echoed), as admin-register does")
            .containsExactly(Map.entry("service/UserServiceImpl.java", 1));

        String service = read("service/UserServiceImpl.java");
        int lookup = service.indexOf("staffRepository.findUserIdByLicense(");
        int held = service.indexOf("requireMayAttachByLicence(existingByLicense.get()", lookup);
        int used = service.indexOf("existingByIdentity.or(() -> existingByLicense)", lookup);
        assertThat(held).as("the match is held to requireMayAttachByLicence").isGreaterThan(lookup);
        assertThat(used).as("...before the account it found is used").isGreaterThan(held);
        // What the rule is made of: the organisation's own staff, and no restore of a deleted account.
        String rule = service.substring(service.indexOf("private void requireMayAttachByLicence("));
        rule = rule.substring(0, rule.indexOf("\n    }\n"));
        assertThat(rule).contains("accountAccess.holderReach()")
            .contains(".mayName(assignmentRepository.findByUserId(held.getId()))")
            .contains("held.isDeleted()");
        // The answer about an account the caller does not administer is the confirmation only.
        assertThat(service).contains("attachedByLicence && !administersAttached")
            .contains("? confirmationOnly(mapped)");
    }

    @Test
    @DisplayName("the holder a new assignment names is held to the same rule, right after it is found")
    void theAssignmentHolderIsHeldWhereItIsFound() throws IOException {
        String service = read("service/UserRoleHospitalAssignmentServiceImpl.java");
        int found = service.indexOf("User user = resolveUser(dto);");
        assertThat(found).as("createAssignment resolves the holder").isPositive();
        String next = service.substring(found, found + 200);
        assertThat(next).as("...and holds it before anything is done with it")
            .contains("if (adminRequest) {\n            requireHolderInCallersReach(user);");
        String rule = service.substring(service.indexOf("private void requireHolderInCallersReach("));
        rule = rule.substring(0, rule.indexOf("\n    }\n"));
        assertThat(rule).contains("UserAccountAccess.HolderReach reach = accountAccess.holderReach();")
            .contains("!reach.mayName(holderRows)")
            // A patient-only account only when it is the caller's own hospital's patient.
            .contains("(accountAccess.isPatientOnly(holder, holderRows) && !reach.isOwnPatient(holderRows))")
            .contains("throw holderNotFound();");
        // Unknown, out of reach and patient-only: one answer, nothing typed echoed back.
        String answer = service.substring(service.indexOf("private static ResourceNotFoundException holderNotFound()"));
        answer = answer.substring(0, answer.indexOf("\n    }\n"));
        assertThat(answer).contains("new ResourceNotFoundException(MSG_HOLDER_UNAVAILABLE)");
    }

    /** The body of the first method whose declaration starts with {@code declaration}. */
    private static String body(String source, String declaration) {
        int start = source.indexOf(declaration);
        assertThat(start).as(declaration + " is declared").isNotNegative();
        String rest = source.substring(start);
        return rest.substring(0, rest.indexOf("\n    }\n"));
    }

    @Test
    @DisplayName("QA D4020: every /assignments write that creates a row, or invites its holder again, is held to the holder")
    void everyAssignmentWriteGoesThroughTheHolderCheck() throws IOException {
        String service = read("service/UserRoleHospitalAssignmentServiceImpl.java");
        // The one place a NEW row is built from a request: the mapper's toEntity, in createAssignment.
        assertThat(Pattern.compile("mapper\\.toEntity\\(").matcher(service).results().count())
            .as("a second place that builds an assignment row would skip the holder check")
            .isEqualTo(1);
        String create = body(service, "private UserRoleHospitalAssignment createAssignment(");
        int held = create.indexOf("requireHolderInCallersReach(user);");
        assertThat(held).as("createAssignment holds the holder").isPositive()
            .isLessThan(create.indexOf("mapper.toEntity("))
            .isLessThan(create.indexOf("eventPublisher.publishEvent("));
        // Single, multi-scope and bulk all create through createAssignment as an admin request.
        for (String entry : List.of("public UserRoleHospitalAssignmentResponseDTO assignRole(",
                "public UserRoleAssignmentBatchResponseDTO assignRoleToMultipleScopes(",
                "private BulkImportOutcome handleBulkImportRow(")) {
            assertThat(body(service, entry)).as(entry + " creates through createAssignment as an admin request")
                .containsPattern("createAssignment\\([^;]*,\\s*true\\)");
        }
        // Outside the service no row is built by hand, but in the dev seeder; inside it, by hand only for an
        // invitation its person accepted (V755, held below by theInvitationIsTheOnlyWayPastTheHolderCheck).
        Map<String, Integer> builders = callers("UserRoleHospitalAssignment.builder",
            "mapper/UserRoleHospitalAssignmentMapper.java");
        assertThat(builders)
            .as("a new place that builds assignment rows must go through the holder check")
            .containsOnlyKeys("bootstrap/DevSyntheticDataSeeder.java", "service/UserRoleHospitalAssignmentServiceImpl.java")
            .containsEntry("service/UserRoleHospitalAssignmentServiceImpl.java", 1);
        assertThat(body(service, "public UUID grantAcceptedStaffInvitation("))
            .as("the one hand-built row of the service is the accepted invitation's")
            .contains("UserRoleHospitalAssignment.builder()");
        assertThat(callers("new UserRoleHospitalAssignment", "model/UserRoleHospitalAssignment.java"))
            .as("nor with its constructor").isEmpty();
        // A re-invitation (update, new code, resend, reveal, confirm) is held to the holder too.
        for (String entry : List.of("public UserRoleHospitalAssignmentResponseDTO updateAssignment(",
                "public UserRoleHospitalAssignmentResponseDTO regenerateAssignmentCode(",
                "public void resendNotifications(",
                "public com.example.hms.payload.dto.AssignmentActivationCodeDTO revealActivationCode(",
                "public UserRoleHospitalAssignmentResponseDTO confirmAssignment(")) {
            assertThat(body(service, entry)).as(entry + " finds its row through findReinvitable")
                .contains("findReinvitable(").doesNotContain("findChangeable(");
        }
        // A scoped listing's search matches a holder's identity only where the caller may see it.
        String listing = body(service, "public Page<UserRoleHospitalAssignmentResponseDTO> getAllAssignments(Pageable pageable,\n");
        assertThat(listing).as("the scoped listing searches with the caller's holder reach")
            .contains("buildAssignmentSpec(null, active, search, assignmentCode, reach)")
            .contains("toListingPage(assignmentRepository.findAll(specification, pageable), reach)");
        assertThat(body(service, "private Specification<UserRoleHospitalAssignment> buildAssignmentSpec("))
            .contains("matchesSearch(trimmedSearch,\n                    reach.hospitals(), reach.patientHospitals())");
    }

    /**
     * V755 (owner decision 2026-12-22): the one way an account outside a hospital admin's reach gets a role at the
     * admin's hospital is an invitation its person ACCEPTS from their own account. The admin's request names the
     * account by an exact identifier and answers one constant sentence, whatever matched; the row is created only
     * from the invitee's acceptance of their own open invitation; the admin's list never names a person who has
     * not accepted.
     */
    @Test
    @DisplayName("V755: the invitation its person accepts is the only way past the holder check, and it reveals nothing")
    void theInvitationIsTheOnlyWayPastTheHolderCheck() throws IOException {
        assertThat(callers("grantAcceptedStaffInvitation", "service/UserRoleHospitalAssignmentServiceImpl.java"))
            .as("only the invitee's acceptance creates a row from an invitation")
            .containsOnlyKeys("service/UserRoleHospitalAssignmentService.java", "service/StaffInvitationService.java")
            .containsEntry("service/StaffInvitationService.java", 1);
        String invitations = read("service/StaffInvitationService.java");
        String accept = body(invitations, "public StaffInvitationReceivedDTO accept(");
        assertThat(accept.indexOf("openInvitationOfCaller(invitationId, now)"))
            .as("the acceptance is the caller's own open invitation, checked before the row is created")
            .isPositive()
            .isLessThan(accept.indexOf("assignmentService.grantAcceptedStaffInvitation("));
        String own = body(invitations, "private StaffInvitation openInvitationOfCaller(");
        assertThat(own).contains("ImpersonationContextHolder.isImpersonating()")
            .contains("invitations.findForAnswer(invitationId, me)")
            .contains("invitation.isOpenAt(now)");

        // The admin's request: one answer, whatever the lookup found; nothing it found is returned.
        String invite = body(invitations, "public MessageResponse invite(");
        assertThat(Pattern.compile("\\breturn\\b").matcher(invite).results().count())
            .as("invite answers in one place").isEqualTo(1);
        assertThat(invite).contains("return new MessageResponse(MessageUtil.resolve(MSG_SENT));");
        assertThat(invite).as("invite looks nothing up itself: it answers what attempt decided")
            .contains("attempt(request)").doesNotContain("eligibleInvitee(", "accountLookup");
        // The one refusal it reads from there is the sender's limit, decided before the lookup.
        String attempt = body(invitations, "private Attempt attempt(");
        int lookup = attempt.indexOf("eligibleInvitee(");
        assertThat(lookup).as("the account is looked up in attempt").isPositive();
        assertThat(attempt.lastIndexOf("throw ")).as("every refusal comes before the account lookup").isLessThan(lookup);
        assertThat(attempt.indexOf("return new Attempt(adminId, hospitalId, null,"))
            .as("the limit is decided before the account lookup").isPositive().isLessThan(lookup);
        assertThat(attempt.substring(lookup)).as("after it there is one way out, the same whatever it found")
            .containsOnlyOnce("return ").contains("return new Attempt(adminId, hospitalId, saved.getId(), details);");
        assertThat(callers("accountLookup.find", "service/support/AccountIdentifierLookup.java"))
            .as("the exact-identifier lookup's callers each hold what they found")
            .containsOnlyKeys("service/ExistingAccountPatientRegistrationService.java",
                "service/recordaccess/GuardianAccessService.java", "service/StaffInvitationService.java");

        // The admin's list names the person only once they accepted.
        String sentView = body(invitations, "private StaffInvitationSentDTO toSentView(");
        assertThat(sentView).contains("invitation.getStatus() == StaffInvitationStatus.ACCEPTED");
        assertThat(read("payload/dto/assignment/StaffInvitationSentDTO.java"))
            .as("no invitee id, e-mail, phone or username in the admin's view")
            .doesNotContain("inviteeUserId", "email", "phone", "username");
    }
}
