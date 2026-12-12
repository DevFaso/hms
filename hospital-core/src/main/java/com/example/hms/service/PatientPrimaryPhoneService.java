package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.utility.PhoneNumbers;
import com.example.hms.utility.RoleValidator;
import com.example.hms.utility.TransactionCallbacks;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * The one place a patient's primary phone is written (D-SMS-1, 2026-12-12).
 *
 * <p>A patient has two phone numbers that mean the same thing to the person: the primary phone of the record
 * (clinical notices, the desk) and the phone of the linked sign-in account (activation codes, password-reset
 * links, sign-in by phone). They were written by separate code, so a number corrected at the desk never reached
 * the account and the activation SMS kept going to the old one. Every writer goes through this class
 * ({@code PatientPrimaryPhoneWriterGuardTest} fails on a direct {@code setPhoneNumberPrimary}), and each entry
 * point says which of the two numbers it moves:
 *
 * <ul>
 *   <li>{@link #writeByStaff} — a desk or clinician edit of the record. An account still waiting for its
 *       activation follows in the same transaction (its activation message must reach the corrected number);
 *       an activated account never does ({@link AccountSync#ACCOUNT_ACTIVE_VERIFY_REQUIRED}: its holder
 *       confirms a new number with a code, or an administrator changes it). It also does not follow when it cannot: a number is not unique across records (a child carries the mother's)
 *       but is unique across accounts, so when another account holds it the record is still saved, the account
 *       keeps its number and the caller is told ({@link AccountSync#PHONE_ON_ANOTHER_ACCOUNT}). The account of a
 *       member of staff who is also a patient is never moved from the patient record: its phone is an
 *       administrator's to change, on the account.</li>
 *   <li>{@link #writeRecordOnly} — a write with no proof that the caller holds the number and no staff
 *       behind it (the patient's own profile and pre-check-in, a FHIR client). The record changes; the sign-in
 *       phone moves only through the verified flow ({@code OwnAccountPhoneService}: a code sent to the new
 *       number), which then writes the record with the same value.</li>
 *   <li>{@link #onNewRecord} — a record being created; its account is created beside it by the registration.</li>
 *   <li>{@link #followAccount} — the other direction: an administrator (or the holder, after the verified
 *       flow) changed the account's phone. The record follows when it carried the account's previous number
 *       or none; a record that deliberately carried another number (a parent's) keeps it.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PatientPrimaryPhoneService {

    /** What happened to the linked account's phone when staff wrote the record's. */
    public enum AccountSync {
        /** Nothing to do: the number did not change, was cleared, or the record has no live account. */
        NOT_ATTEMPTED(true),
        /** The account now carries the number (or already did). */
        SYNCED(true),
        /** Another account holds the number: the record is saved, the account keeps its own. */
        PHONE_ON_ANOTHER_ACCOUNT(false),
        /** The linked account belongs to a member of staff: its phone is changed on the account. */
        STAFF_ACCOUNT(false),
        /**
         * The account signs in with a number the record never carried (the holder's own, proved by a code,
         * beside a parent's contact number on the record), or was given none on purpose (a dependant): a
         * desk edit of the record does not replace it, an administrator changes it on the account.
         */
        ACCOUNT_HAS_ITS_OWN_NUMBER(false),
        /**
         * The account is already activated: its sign-in phone changes only when its holder confirms the
         * new number with a code (their own settings), or an administrator changes it on the account.
         */
        ACCOUNT_ACTIVE_VERIFY_REQUIRED(false),
        /** The number cannot be written in international form, so it cannot be a sign-in phone. */
        NOT_A_SIGN_IN_NUMBER(false);

        private final boolean consistent;

        AccountSync(boolean consistent) {
            this.consistent = consistent;
        }

        /** False when the record and the account now carry different numbers and the desk must be told. */
        public boolean consistent() {
            return consistent;
        }
    }

    private final UserRepository users;
    private final PatientRepository patients;
    private final PatientAccountLinkGuard accountLinkGuard;
    private final PhoneVerificationService phoneVerification;
    private final AuditEventLogService auditEventLogService;
    private final RoleValidator roleValidator;

    /**
     * A staff edit: {@code phone}, already in the record's stored form ({@code PhoneNumbers.normalizeFacilityPhone}:
     * international whenever the number can be placed), becomes the record's primary phone and, when it changed,
     * the linked account's sign-in phone. Runs in the caller's transaction.
     */
    public AccountSync writeByStaff(Patient patient, String phone) {
        String previous = patient.getPhoneNumberPrimary();
        patient.setPhoneNumberPrimary(phone);
        // The same number in another stored form (an older record kept as national digits) is not a change.
        if (phone == null || phone.isBlank() || sameNumber(previous, phone)) {
            return AccountSync.NOT_ATTEMPTED;
        }
        User account = patient.getUser();
        if (account == null || account.getId() == null || account.isDeleted()) {
            return AccountSync.NOT_ATTEMPTED;
        }
        // A national number kept as its digits (a country the facility rule cannot place) is never given
        // a calling code here: guessing one would sign the account in with a stranger's number.
        String e164 = phone.startsWith("+") ? PhoneNumbers.toE164(phone, PhoneNumbers.DEFAULT_CALLING_CODE) : null;
        if (e164 == null) {
            return AccountSync.NOT_A_SIGN_IN_NUMBER;
        }
        String accountPrevious = account.getPhoneNumber();
        if (sameNumber(e164, accountPrevious)) {
            return AccountSync.SYNCED;
        }
        if (accountLinkGuard.isStaffAccount(account)) {
            return AccountSync.STAFF_ACCOUNT;
        }
        // Only an account still waiting for its activation follows a desk edit: that is the number its
        // activation message must reach. Once activated, the holder confirms a new number themselves.
        if (!awaitingActivation(account)) {
            return AccountSync.ACCOUNT_ACTIVE_VERIFY_REQUIRED;
        }
        // The account follows the record only when it carried the record's previous number. A sign-in
        // number the holder set apart from the record stays theirs, and an account given none on purpose
        // (a dependant registered under a guardian's number) is not handed the record's contact number:
        // an administrator changes those on the account.
        if (!sameNumber(accountPrevious, previous)) {
            return AccountSync.ACCOUNT_HAS_ITS_OWN_NUMBER;
        }
        if (users.existsByPhoneNumberInAndIdNot(PhoneNumbers.accountLookupForms(e164), account.getId())) {
            return AccountSync.PHONE_ON_ANOTHER_ACCOUNT;
        }
        // Read before the setter drops the proof. A number its holder never proved is not told: on an
        // account not yet activated it may be a stranger's, mistyped at registration.
        boolean previousWasInUse = accountPrevious.equals(account.getLoginVerifiedPhone());
        // Through the entity: the setter drops the sign-in-by-phone proof of the old number, and the
        // converter and the blind-index listener write the encrypted column and its unique entry.
        account.setPhoneNumber(e164);
        users.save(account);
        // The account's other records (another hospital's) that carried the same number follow it too.
        followAccount(account, accountPrevious);
        recordAccountPhoneMoved(account.getId(), patient.getId(), previousWasInUse ? accountPrevious : null);
        return AccountSync.SYNCED;
    }

    /** A write that moves the record alone (see the class comment for who). */
    public static void writeRecordOnly(Patient patient, String phone) {
        patient.setPhoneNumberPrimary(phone);
    }

    /** The primary phone of a record that is being created. */
    public static void onNewRecord(Patient patient, String phone) {
        patient.setPhoneNumberPrimary(phone);
    }

    /**
     * The account's phone was changed (already set on {@code account}); its patient record follows when it
     * carried {@code previousAccountPhone} or no number at all. Runs in the caller's transaction.
     */
    public void followAccount(User account, String previousAccountPhone) {
        String current = account.getPhoneNumber();
        if (account.getId() == null || current == null || current.isBlank()) {
            return;
        }
        // Every record of the account, whatever hospital the caller is working at: the right to change
        // the account was decided on the account, and a record left behind is the drift this class ends.
        List<Patient> records = patients.findAllOfAccount(account.getId());
        if (records.isEmpty()) {
            return;
        }
        for (Patient patient : records) {
            String recorded = patient.getPhoneNumberPrimary();
            boolean carriedTheAccountNumber = recorded == null || recorded.isBlank()
                || sameNumber(recorded, previousAccountPhone);
            if (carriedTheAccountNumber && !current.equals(recorded)) {
                patient.setPhoneNumberPrimary(current);
                patients.save(patient);
            }
        }
    }

    /**
     * A sign-in phone moved by someone other than its holder is recorded and, once committed, said to the
     * previous number (the notice the holder's own change already sends). Ids only: never a number.
     */
    private void recordAccountPhoneMoved(UUID accountId, UUID patientId, String previousPhone) {
        UUID actorId = currentActor();
        TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .userId(actorId)
                    .eventType(AuditEventType.USER_UPDATE)
                    .eventDescription("Sign-in phone updated from the patient record")
                    .subjectUserId(accountId)
                    .resourceId(accountId.toString())
                    .entityType("USER")
                    .status(AuditStatus.SUCCESS)
                    .build());
            } catch (RuntimeException ex) {
                log.warn("Sign-in phone change of account {} (patient {}) not audited: {}", accountId, patientId,
                    ex.getClass().getSimpleName());
            }
            if (previousPhone == null || previousPhone.isBlank()) {
                return;
            }
            try {
                phoneVerification.notifyPreviousNumber(previousPhone);
            } catch (RuntimeException ex) {
                log.warn("Previous number of account {} not told of the phone change: {}", accountId,
                    ex.getClass().getSimpleName());
            }
        });
    }

    /**
     * Whether two stored phones are one number: equal, or equal in one of the forms a number was stored
     * in over time (international, its digits, the national digits). Never true for a missing one.
     */
    static boolean sameNumber(String one, String other) {
        if (one == null || other == null || one.isBlank() || other.isBlank()) {
            return false;
        }
        if (one.equals(other)) {
            return true;
        }
        Set<String> forms = PhoneNumbers.accountLookupForms(one);
        return PhoneNumbers.accountLookupForms(other).stream().anyMatch(forms::contains);
    }

    /**
     * Whether the account has never been in its holder's hands: not active, never signed in, and not one
     * an administrator switched off after it was in use.
     */
    static boolean awaitingActivation(User account) {
        return !account.isActive() && account.getLastLoginAt() == null
            && account.getDeactivatedByAdminAt() == null;
    }

    private UUID currentActor() {
        try {
            return roleValidator.getCurrentUserId();
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
