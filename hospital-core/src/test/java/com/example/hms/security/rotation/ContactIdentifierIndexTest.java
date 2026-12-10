package com.example.hms.security.rotation;

import com.example.hms.enums.*;
import com.example.hms.model.*;
import com.example.hms.repository.*;
import com.example.hms.security.*;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.index.*;
import com.example.hms.security.context.*;
import com.example.hms.service.AuditEventLogService;
import java.time.LocalDateTime;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

@DataJpaTest
@ActiveProfiles("test")
@Import(EncryptionKeyHolder.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ContactIdentifierIndexTest {
    @Autowired UserRepository users;
    @Autowired UserRecoveryContactRepository recovery;
    @Autowired PhoneOtpChallengeRepository otp;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired jakarta.persistence.EntityManagerFactory entities;
    private UserIndexFixture fixture;
    private final List<UUID> recoveryIds = new ArrayList<>(), otpIds = new ArrayList<>();
    private UUID user;
    @BeforeEach void before() {
        fixture = new UserIndexFixture(users, jdbc);
        fixture.enter(UserIndexFixture.State.NO_KEY);
        user = fixture.user("Test", "Contact", null, UUID.randomUUID() + "@example.test");
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
    }
    @AfterEach void after() {
        for (UUID id : recoveryIds) jdbc.update("DELETE FROM \"security\".user_recovery_contacts WHERE id = ?", id);
        for (UUID id : otpIds) jdbc.update("DELETE FROM \"security\".phone_otp_challenges WHERE id = ?", id);
        fixture.cleanUp(); HospitalContextHolder.clear();
    }
    private UserRecoveryContact contact(RecoveryContactType type, String value) {
        var row = recovery.saveAndFlush(UserRecoveryContact.builder().user(users.findById(user).orElseThrow())
            .contactType(type).contactValue(value).build());
        recoveryIds.add(row.getId()); return row;
    }
    private PhoneOtpChallenge challenge(String phone, PhoneOtpPurpose purpose, boolean consumed) {
        var row = otp.saveAndFlush(PhoneOtpChallenge.builder().phoneNumber(phone).purpose(purpose)
            .requestedByUserId(user).verificationKey("synthetic-token").expiresAt(LocalDateTime.now(java.time.Clock.systemUTC()).plusMinutes(5))
            .consumed(consumed).build());
        otpIds.add(row.getId()); return row;
    }
    private IdentifierIndexRebuildService rebuild(ContactIdentifierIndexPass.Kind kind) {
        return new IdentifierIndexRebuildService(jdbc, transactions, new KeyRings(null), mock(AuditEventLogService.class), 0, false)
            .limitedTo(kind.table());
    }
    @ParameterizedTest @EnumSource(UserIndexFixture.State.class)
    void lookupsRetainPurposeAccountAndCountryBoundariesInEveryDeploymentState(UserIndexFixture.State state) {
        fixture.enter(state);
        var email = contact(RecoveryContactType.EMAIL, "Contact@example.test");
        var phone = contact(RecoveryContactType.PHONE, "+22670123456");
        var bf = challenge("+22670123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, false);
        challenge("+22370123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, false);
        challenge("+22670123456", PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT, false);
        challenge("+22670123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, true);
        assertThat(recovery.findByUserIdAndContactTypeAndContactValueIgnoreCase(user, RecoveryContactType.EMAIL, "contact@EXAMPLE.test"))
            .map(UserRecoveryContact::getId).contains(email.getId());
        assertThat(recovery.findByUserIdAndContactTypeAndContactValueIgnoreCase(UUID.randomUUID(), RecoveryContactType.EMAIL, "contact@example.test")).isEmpty();
        assertThat(recovery.findByUserIdAndContactTypeAndContactValueIgnoreCase(user, RecoveryContactType.PHONE, "00226 70 12 34 56"))
            .map(UserRecoveryContact::getId).contains(phone.getId());
        assertThat(recovery.findByUserIdAndContactTypeAndContactValueIgnoreCase(user, RecoveryContactType.PHONE, "70123456")).isEmpty();
        assertThat(otp.findByPhoneNumberAndPurposeAndConsumedFalse("00226 70 12 34 56", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE))
            .extracting(PhoneOtpChallenge::getId).containsExactly(bf.getId());
        assertThat(otp.findByPhoneNumberAndPurposeAndConsumedFalse("70123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE)).isEmpty();
        String raw = jdbc.queryForObject("SELECT contact_value FROM \"security\".user_recovery_contacts WHERE id = ?", String.class, email.getId());
        assertThat(raw.equals("Contact@example.test")).isEqualTo(state != UserIndexFixture.State.ENCRYPTED);
        assertThat(jdbc.queryForObject("SELECT phone_number FROM \"security\".phone_otp_challenges WHERE id = ?", String.class, bf.getId())
            .equals("+22670123456")).isEqualTo(state != UserIndexFixture.State.ENCRYPTED);
    }
    @Test void aBareNumberHasItsOwnIndexAndMatchesOnlyItsExactStoredForm() {
        fixture.enter(UserIndexFixture.State.ENCRYPTED);
        var bare = contact(RecoveryContactType.PHONE, "70123456");
        var international = contact(RecoveryContactType.PHONE, "+22670123456");
        var bareOtp = challenge("70123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, false);
        var bfOtp = challenge("+22670123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, false);
        challenge("+22370123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, false);
        assertThat(bare.getContactValueBidx()).isNull();
        assertThat(bareOtp.getPhoneNumberBidx()).isNotNull().isNotEqualTo(bfOtp.getPhoneNumberBidx());
        assertThat(recovery.findByUserIdAndContactTypeAndContactValueIgnoreCase(user, RecoveryContactType.PHONE, "70123456"))
            .map(UserRecoveryContact::getId).contains(bare.getId());
        assertThat(recovery.findByUserIdAndContactTypeAndContactValueIgnoreCase(user, RecoveryContactType.PHONE, "+22670123456"))
            .map(UserRecoveryContact::getId).contains(international.getId());
        assertThat(otp.findByPhoneNumberAndPurposeAndConsumedFalse("70123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE))
            .extracting(PhoneOtpChallenge::getId).containsExactly(bareOtp.getId());
        assertThat(otp.findByPhoneNumberAndPurposeAndConsumedFalse("+22670123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE))
            .extracting(PhoneOtpChallenge::getId).containsExactly(bfOtp.getId());
        rebuild(ContactIdentifierIndexPass.Kind.RECOVERY).run(1000, null);
        rebuild(ContactIdentifierIndexPass.Kind.OTP).run(1000, null);
        assertThat(jdbc.queryForObject("SELECT phone_number_bidx FROM \"security\".phone_otp_challenges WHERE id = ?", String.class, bareOtp.getId())).isEqualTo(bareOtp.getPhoneNumberBidx());
    }
    @ParameterizedTest @EnumSource(UserIndexFixture.State.class)
    void codeLookupHydratesOnlyTheLiveMatchingTarget(UserIndexFixture.State state) {
        fixture.enter(UserIndexFixture.State.NO_KEY);
        var target = challenge("+22600001001", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, false);
        var expired = challenge("+22600001001", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, false);
        jdbc.update("UPDATE \"security\".phone_otp_challenges SET expires_at = ? WHERE id = ?",
            java.time.LocalDateTime.now(java.time.Clock.systemUTC()).minusMinutes(1), expired.getId());
        for (int n = 0; n < 205; n++) challenge("+226" + String.format("%08d", n + 2000), PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, false);
        fixture.enter(state);
        var stats = entities.unwrap(org.hibernate.engine.spi.SessionFactoryImplementor.class).getStatistics();
        boolean previous = stats.isStatisticsEnabled(); stats.setStatisticsEnabled(true); stats.clear();
        try {
            assertThat(otp.findByPhoneNumberAndPurposeAndConsumedFalse("+22600001001", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE))
                .extracting(PhoneOtpChallenge::getId).containsExactly(target.getId());
            assertThat(stats.getEntityLoadCount()).isEqualTo(1);
            assertThat(stats.getPrepareStatementCount()).isEqualTo(1);
        } finally { stats.setStatisticsEnabled(previous); }
    }

    @Test void plaintextAndRetainedKeyRowsStayReadableAndRebuildIsIdempotent() {
        var legacy = contact(RecoveryContactType.EMAIL, "legacy@example.test");
        var legacyOtp = challenge("+22370123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, false);
        fixture.enter(UserIndexFixture.State.ENCRYPTED);
        var encrypted = contact(RecoveryContactType.EMAIL, "indexed@example.test");
        var encryptedOtp = challenge("+22670123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, false);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());
        assertThat(recovery.findByUserIdAndContactTypeAndContactValueIgnoreCase(user, RecoveryContactType.EMAIL, "LEGACY@example.test")).isPresent();
        assertThat(otp.findByPhoneNumberAndPurposeAndConsumedFalse("+22370123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE)).extracting(PhoneOtpChallenge::getId).containsExactly(legacyOtp.getId());
        assertThat(otp.findByPhoneNumberAndPurposeAndConsumedFalse("+22670123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE)).extracting(PhoneOtpChallenge::getId).containsExactly(encryptedOtp.getId());
        for (var kind : ContactIdentifierIndexPass.Kind.values()) {
            assertThat(rebuild(kind).run(1000, null).outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
            assertThat(rebuild(kind).run(1000, null).indexed()).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT contact_value_bidx FROM \"security\".user_recovery_contacts WHERE id = ?", String.class, legacy.getId())).startsWith("k2.");
        assertThat(jdbc.queryForObject("SELECT contact_value FROM \"security\".user_recovery_contacts WHERE id = ?", String.class, legacy.getId())).isEqualTo("legacy@example.test");
        jdbc.update("UPDATE \"security\".user_recovery_contacts SET contact_value_bidx = ? WHERE id = ?", "stale.entry", encrypted.getId());
        assertThat(recovery.findByUserIdAndContactTypeAndContactValueIgnoreCase(user, RecoveryContactType.EMAIL, "indexed@example.test")).isPresent();
    }
    @Test void rebuildResumesBeyondAPageWithoutTouchingContactValues() {
        for (int n = 0; n < 203; n++) contact(RecoveryContactType.EMAIL, "page" + n + "@example.test");
        fixture.enter(UserIndexFixture.State.INDEXED);
        var service = rebuild(ContactIdentifierIndexPass.Kind.RECOVERY);
        assertThat(service.run(2, null).indexed()).isEqualTo(2);
        assertThat(service.run(1000, null).indexed()).isEqualTo(201);
        assertThat(service.run(1000, null).indexed()).isZero();
    }
    @Test void usageRetainsOldKeysUntilBothContactIndexesAreRebuilt() {
        fixture.enter(UserIndexFixture.State.ENCRYPTED);
        contact(RecoveryContactType.EMAIL, "usage@example.test");
        challenge("+22670123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, false);
        BlindIndexKeyHolder.setRingForTesting(IndexTestKeys.rotated());
        var scanner = new IdentifierIndexUsageScanner(jdbc, new KeyRings(null));
        var before = scanner.scan("k2");
        assertThat(before.keyIds()).contains("legacy");
        assertThat(before.tables().stream().filter(t -> t.table().equals(ContactIdentifierIndexPass.Kind.OTP.table())).findFirst().orElseThrow().outOfDate()).isEqualTo(1);
        rebuild(ContactIdentifierIndexPass.Kind.RECOVERY).run(1000, null);
        assertThat(scanner.scan("k2").keyIds()).contains("legacy");
        rebuild(ContactIdentifierIndexPass.Kind.OTP).run(1000, null);
        assertThat(scanner.scan("k2").keyIds()).contains("k2").doesNotContain("legacy");
    }
    @Test void aContactChangedAfterThePageWasReadIsLeftForTheNextPass() {
        var row = challenge("+22670123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, false);
        fixture.enter(UserIndexFixture.State.INDEXED);
        var intercepted = org.mockito.Mockito.spy(jdbc);
        org.mockito.Mockito.doAnswer(invocation -> {
            jdbc.update("UPDATE \"security\".phone_otp_challenges SET phone_number = ? WHERE id = ?", "+22370123456", row.getId());
            return invocation.callRealMethod();
        }).when(intercepted).update(org.mockito.ArgumentMatchers.startsWith("UPDATE \"security\".phone_otp_challenges SET phone_number_bidx"),
            org.mockito.ArgumentMatchers.any(Object[].class));
        var pass = new ContactIdentifierIndexPass(intercepted, new org.springframework.transaction.support.TransactionTemplate(transactions),
            ContactIdentifierIndexPass.Kind.OTP, 100, 100, () -> {});
        pass.run();
        assertThat(pass.result().changedMeanwhile()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT phone_number_bidx FROM \"security\".phone_otp_challenges WHERE id = ?", String.class, row.getId())).isNull();
        assertThat(rebuild(ContactIdentifierIndexPass.Kind.OTP).run(100, null).indexed()).isEqualTo(1);
        assertThat(otp.findByPhoneNumberAndPurposeAndConsumedFalse("+22370123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE)).extracting(PhoneOtpChallenge::getId).containsExactly(row.getId());
    }
    @Test void malformedCiphertextMakesThePassIncompleteAndReportsNoValue() {
        var row = challenge("+22670123456", PhoneOtpPurpose.ACCOUNT_PHONE_CHANGE, false);
        jdbc.update("UPDATE \"security\".phone_otp_challenges SET phone_number = ? WHERE id = ?", "gcm1:damaged", row.getId());
        fixture.enter(UserIndexFixture.State.ENCRYPTED);
        var report = rebuild(ContactIdentifierIndexPass.Kind.OTP).run(100, null);
        assertThat(report.outcome()).isEqualTo(IdentifierIndexReport.Outcome.INCOMPLETE);
        assertThat(report.toString()).doesNotContain("gcm1:damaged", row.getId().toString());
    }
}
