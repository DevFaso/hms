package com.example.hms.architecture;

import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.assertj.core.api.Assertions.assertThat;

/** Complements the all-sender inventory in PatientMessageGateGuardTest, without excluding a sender. */
class PatientRecipientVerificationGuardTest {
    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    @Test void everyPatientTransportChokePointChecksRecipientOwnership() throws Exception {
        String gate = Files.readString(MAIN.resolve("service/notification/PatientMessageGate.java"));
        assertThat(gate.split("verified\\(patient, notice", -1)).hasSize(5);
        assertThat(gate).contains("verification.allows(patient, channel, recipient)", "ledger.recordUnverified(");
        assertThat(gate).contains("currentCheck.isVerified(patientId, NotificationChannel.SMS, phone)");
        assertThat(Files.readString(MAIN.resolve("service/notification/PatientRecipientCurrentCheck.java")))
            .contains("Propagation.REQUIRES_NEW", "verification.allows(patient, channel, recipient)");
        assertThat(gate).contains("VerifiedPatientMailScope.run(patient.getId(), to");
        assertThat(Files.readString(MAIN.resolve("service/notification/PatientNotificationRenderer.java")))
            .contains("verification.allows(patient, row.getChannel(), recipient)", "RECIPIENT_UNVERIFIED");
        assertThat(Files.readString(MAIN.resolve("service/mail/MailOutboxDispatchService.java")))
            .contains("getClinicalPatientId()", "verification.allows(patient", "RecipientUnverified");
        assertThat(Files.readString(MAIN.resolve("service/mail/MailOutboxService.java")))
            .contains("VerifiedPatientMailScope.current()", "setClinicalPatientId", "setVerifiedPatientRecipient");
    }
    @Test void challengeContainsOnlySecurityContentAndTheContactChangesClearProof() throws Exception {
        String service = Files.readString(MAIN.resolve("service/notification/PatientRecipientChallengeService.java"));
        assertThat(service).contains("encoder.encode(code)", "patients.lockByIdUnscoped", "noRollbackFor = BusinessException.class");
        assertThat(service).contains("Propagation.NOT_SUPPORTED", "PROPAGATION_REQUIRES_NEW", "email.sendWithAttachment(");
        assertThat(service).doesNotContain("email.sendHtml(");
        assertThat(service).doesNotContain("getFullName", "getMedical", "getDiagnosis", "log.");
        String patient = Files.readString(MAIN.resolve("model/Patient.java"));
        assertThat(patient).contains("verifiedSmsRecipient = null", "verifiedEmailRecipient = null");
        try (var files = Files.walk(MAIN)) {
            var scopes = files.filter(path -> path.toString().endsWith(".java"))
                .filter(path -> {
                    try { return Files.readString(path).contains("VerifiedPatientMailScope.run("); }
                    catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                }).map(path -> path.getFileName().toString()).toList();
            assertThat(scopes).containsExactly("PatientMessageGate.java");
        }
    }
    @Test void securityChallengeHasOnlyTheTwoAuthorizedControllerEntryPoints() throws Exception {
        try (var files = Files.walk(MAIN)) {
            var callers = files.filter(path -> path.toString().endsWith(".java"))
                .filter(path -> !path.getFileName().toString().equals("PatientRecipientChallengeService.java"))
                .filter(path -> {
                    try { return Files.readString(path).contains("PatientRecipientChallengeService"); }
                    catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                }).map(path -> path.getFileName().toString()).sorted().toList();
            assertThat(callers).containsExactly("PatientRecipientVerificationController.java",
                "PatientSelfRecipientVerificationController.java");
        }
        String staff = Files.readString(MAIN.resolve("controller/PatientRecipientVerificationController.java"));
        assertThat(staff).contains("registrations.findByPatientIdAndHospitalIdAndActiveTrue(patientId, scope).isEmpty()",
            "authUtils.resolveHospitalScope(auth, hospitalId, null, true)",
            "authorize(patientId, hospitalId, auth)");
        String self = Files.readString(MAIN.resolve("controller/PatientSelfRecipientVerificationController.java"));
        assertThat(self.split(java.util.regex.Pattern.quote("portal.resolvePatientId(auth)"), -1)).hasSize(4);
        assertThat(self).doesNotContain("@PathVariable UUID patientId", "@RequestParam UUID patientId");
    }
    /** A contact proved on the account is proved on the holder's own record, by the one class that may say so. */
    @Test void selfVerificationOfAnAccountContactReachesTheHoldersOwnRecordOnly() throws Exception {
        String phone = Files.readString(MAIN.resolve("service/OwnAccountPhoneService.java"));
        assertThat(phone.split(java.util.regex.Pattern.quote("recipientProof.phoneProven(id, target)"), -1)).hasSize(3);
        // Inside the REQUIRES_NEW writes: the address, its proof and the record's proof commit together.
        assertThat(Files.readString(MAIN.resolve("service/EmailChangeWrites.java")))
            .contains("proveOnOwnRecord(userId, email);", "proveOnOwnRecord(userId, user.getEmail());",
                "recipientProof.emailProven(userId, email)",
                // A constraint failure of the proof is not an address collision for the caller.
                "catch (org.springframework.dao.DataIntegrityViolationException notTheAddress)");
        assertThat(Files.readString(MAIN.resolve("service/OwnEmailChangeService.java"))).doesNotContain("recipientProof");
        String proof = Files.readString(MAIN.resolve("service/notification/OwnContactRecipientProof.java"));
        // The audit row is written in the proof's own transaction, never after it and never best-effort.
        assertThat(proof).contains("audit.logRequiredEvent(").doesNotContain("afterCommit", "audit.logEvent(");
        assertThat(proof).contains("patients.findIdsByUserId(accountId)", "patients.lockByIdUnscoped(id)",
            "ownedBy(patient, accountId)", "samePhone(patient.getPhoneNumberPrimary(), provenPhone)");
        // It proves a contact; it never moves one, and reads no consent or channel choice.
        assertThat(proof).doesNotContain(".setPhoneNumberPrimary(", ".setEmail(", "ConsentRepository", "PreferenceRepository");
        try (var files = Files.walk(MAIN)) {
            var writers = files.filter(path -> path.toString().endsWith(".java"))
                .filter(path -> {
                    try { return Files.readString(path).contains(".setVerifiedSmsRecipient("); }
                    catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                }).map(path -> path.getFileName().toString()).sorted().toList();
            assertThat(writers).containsExactly("OwnContactRecipientProof.java", "PatientRecipientChallengeService.java");
        }
    }
}
