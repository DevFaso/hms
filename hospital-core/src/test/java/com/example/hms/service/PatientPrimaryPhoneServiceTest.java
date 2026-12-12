package com.example.hms.service;

import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.service.PatientPrimaryPhoneService.AccountSync;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** D-SMS-1: the record's primary phone and the sign-in account's phone move together, or the desk is told. */
@ExtendWith(MockitoExtension.class)
class PatientPrimaryPhoneServiceTest {

    private static final String OLD = "+22670000001";
    private static final String NEW = "+22670000002";

    @Mock private UserRepository users;
    @Mock private PatientRepository patients;
    @Mock private PatientAccountLinkGuard accountLinkGuard;
    @Mock private PhoneVerificationService phoneVerification;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private RoleValidator roleValidator;

    private PatientPrimaryPhoneService service;
    private User account;
    private Patient patient;

    @BeforeEach
    void setUp() {
        service = new PatientPrimaryPhoneService(users, patients, accountLinkGuard, phoneVerification,
            auditEventLogService, roleValidator);
        account = new User();
        account.setId(UUID.randomUUID());
        account.setPhoneNumber(OLD);
        // Registered, its activation still pending: the one state in which a desk edit moves the account.
        account.setActive(false);
        patient = new Patient();
        patient.setId(UUID.randomUUID());
        patient.setUser(account);
        patient.setPhoneNumberPrimary(OLD);
    }

    @Test
    @DisplayName("a desk edit moves the account's sign-in phone with the record's, audits it and tells the old number")
    void staffEditMovesTheAccount() {
        account.setLoginVerifiedPhone(OLD);
        when(accountLinkGuard.isStaffAccount(account)).thenReturn(false);
        when(users.existsByPhoneNumberInAndIdNot(anyCollection(), eq(account.getId()))).thenReturn(false);

        AccountSync outcome = service.writeByStaff(patient, NEW);

        assertThat(outcome).isEqualTo(AccountSync.SYNCED);
        assertThat(outcome.consistent()).isTrue();
        assertThat(patient.getPhoneNumberPrimary()).isEqualTo(NEW);
        assertThat(account.getPhoneNumber()).isEqualTo(NEW);
        verify(users).save(account);
        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getSubjectUserId()).isEqualTo(account.getId());
        // Ids only: the audit row never carries a number.
        assertThat(audit.getValue().getEventDescription()).isEqualTo("Sign-in phone updated from the patient record");
        assertThat(audit.getValue().getDetails()).isNull();
        verify(phoneVerification).notifyPreviousNumber(OLD);
    }

    @Test
    @DisplayName("a desk edit takes the account's other records that carried the same number with it")
    void theAccountsOtherRecordsFollow() {
        Patient elsewhere = new Patient();
        elsewhere.setId(UUID.randomUUID());
        elsewhere.setUser(account);
        elsewhere.setPhoneNumberPrimary(OLD);
        when(users.existsByPhoneNumberInAndIdNot(anyCollection(), eq(account.getId()))).thenReturn(false);
        when(patients.findAllOfAccount(account.getId())).thenReturn(List.of(patient, elsewhere));

        assertThat(service.writeByStaff(patient, NEW)).isEqualTo(AccountSync.SYNCED);

        assertThat(elsewhere.getPhoneNumberPrimary()).isEqualTo(NEW);
        verify(patients).save(elsewhere);
        verify(patients, never()).save(patient);
    }

    @Test
    @DisplayName("a number another account holds: the record is saved, the account keeps its own, the desk is told")
    void numberOnAnotherAccountLeavesTheAccountAlone() {
        when(users.existsByPhoneNumberInAndIdNot(anyCollection(), eq(account.getId()))).thenReturn(true);

        AccountSync outcome = service.writeByStaff(patient, NEW);

        assertThat(outcome).isEqualTo(AccountSync.PHONE_ON_ANOTHER_ACCOUNT);
        assertThat(outcome.consistent()).isFalse();
        assertThat(patient.getPhoneNumberPrimary()).isEqualTo(NEW);
        assertThat(account.getPhoneNumber()).isEqualTo(OLD);
        verify(users, never()).save(any());
        verifyNoInteractions(phoneVerification, auditEventLogService);
    }

    @Test
    @DisplayName("the account of a member of staff is never moved from the patient record")
    void staffAccountIsNotMoved() {
        when(accountLinkGuard.isStaffAccount(account)).thenReturn(true);

        assertThat(service.writeByStaff(patient, NEW)).isEqualTo(AccountSync.STAFF_ACCOUNT);

        assertThat(patient.getPhoneNumberPrimary()).isEqualTo(NEW);
        assertThat(account.getPhoneNumber()).isEqualTo(OLD);
        verify(users, never()).save(any());
    }

    @Test
    @DisplayName("an unchanged or cleared number, or a record with no live account, attempts nothing")
    void nothingToDo() {
        assertThat(service.writeByStaff(patient, OLD)).isEqualTo(AccountSync.NOT_ATTEMPTED);
        assertThat(service.writeByStaff(patient, null)).isEqualTo(AccountSync.NOT_ATTEMPTED);
        assertThat(patient.getPhoneNumberPrimary()).isNull();
        account.setDeleted(true);
        assertThat(service.writeByStaff(patient, NEW)).isEqualTo(AccountSync.NOT_ATTEMPTED);
        patient.setUser(null);
        assertThat(service.writeByStaff(patient, OLD)).isEqualTo(AccountSync.NOT_ATTEMPTED);
        assertThat(account.getPhoneNumber()).isEqualTo(OLD);
        verifyNoInteractions(users, accountLinkGuard);
    }

    @Test
    @DisplayName("a national number the facility rule could not place is kept on the record only, never given a calling code")
    void notASignInNumber() {
        assertThat(service.writeByStaff(patient, "700010")).isEqualTo(AccountSync.NOT_A_SIGN_IN_NUMBER);

        assertThat(patient.getPhoneNumberPrimary()).isEqualTo("700010");
        assertThat(account.getPhoneNumber()).isEqualTo(OLD);
    }

    @Test
    @DisplayName("the account already carries the number (a child's account given it earlier): nothing is rewritten")
    void accountAlreadyCarriesIt() {
        account.setPhoneNumber(NEW);

        assertThat(service.writeByStaff(patient, NEW)).isEqualTo(AccountSync.SYNCED);

        verify(users, never()).save(any());
        verifyNoInteractions(phoneVerification);
    }

    @Test
    @DisplayName("an activated account keeps its sign-in phone: the record is saved and the desk is told")
    void anActivatedAccountIsNeverMovedFromTheRecord() {
        account.setActive(true);

        AccountSync outcome = service.writeByStaff(patient, NEW);

        assertThat(outcome).isEqualTo(AccountSync.ACCOUNT_ACTIVE_VERIFY_REQUIRED);
        assertThat(outcome.consistent()).isFalse();
        assertThat(patient.getPhoneNumberPrimary()).isEqualTo(NEW);
        assertThat(account.getPhoneNumber()).isEqualTo(OLD);
        verify(users, never()).save(any());
        verifyNoInteractions(phoneVerification, auditEventLogService);
    }

    @Test
    @DisplayName("an account that was in use and then switched off, or has signed in, counts as activated")
    void anAccountOnceInUseIsNotAwaitingActivation() {
        account.setDeactivatedByAdminAt(java.time.LocalDateTime.now());
        assertThat(service.writeByStaff(patient, NEW)).isEqualTo(AccountSync.ACCOUNT_ACTIVE_VERIFY_REQUIRED);

        account.setDeactivatedByAdminAt(null);
        account.setLastLoginAt(java.time.LocalDateTime.now());
        patient.setPhoneNumberPrimary(OLD);
        assertThat(service.writeByStaff(patient, NEW)).isEqualTo(AccountSync.ACCOUNT_ACTIVE_VERIFY_REQUIRED);

        assertThat(account.getPhoneNumber()).isEqualTo(OLD);
        verify(users, never()).save(any());
    }

    @Test
    @DisplayName("an account that signs in with a number the record never carried keeps it, and the desk is told")
    void accountWithItsOwnNumberKeepsIt() {
        account.setPhoneNumber("+22670000009");

        AccountSync outcome = service.writeByStaff(patient, NEW);

        assertThat(outcome).isEqualTo(AccountSync.ACCOUNT_HAS_ITS_OWN_NUMBER);
        assertThat(outcome.consistent()).isFalse();
        assertThat(patient.getPhoneNumberPrimary()).isEqualTo(NEW);
        assertThat(account.getPhoneNumber()).isEqualTo("+22670000009");
        verify(users, never()).save(any());
        verifyNoInteractions(phoneVerification, auditEventLogService);
    }

    @Test
    @DisplayName("a previous number its holder never proved is not texted")
    void previousNumberNeverInUseIsNotTold() {
        when(users.existsByPhoneNumberInAndIdNot(anyCollection(), eq(account.getId()))).thenReturn(false);

        assertThat(service.writeByStaff(patient, NEW)).isEqualTo(AccountSync.SYNCED);

        assertThat(account.getPhoneNumber()).isEqualTo(NEW);
        verify(auditEventLogService).logEvent(any());
        verifyNoInteractions(phoneVerification);
    }

    @Test
    @DisplayName("a failed notice or audit never undoes the write")
    void sideEffectsNeverFailTheWrite() {
        account.setLoginVerifiedPhone(OLD);
        when(users.existsByPhoneNumberInAndIdNot(anyCollection(), eq(account.getId()))).thenReturn(false);
        doThrow(new IllegalStateException("down")).when(phoneVerification).notifyPreviousNumber(OLD);
        doThrow(new IllegalStateException("down")).when(auditEventLogService).logEvent(any());

        assertThat(service.writeByStaff(patient, NEW)).isEqualTo(AccountSync.SYNCED);
        assertThat(account.getPhoneNumber()).isEqualTo(NEW);
    }

    @Test
    @DisplayName("an account given no phone on purpose (a dependant) is not handed the record's contact number")
    void accountWithoutPhoneKeepsNone() {
        account.setPhoneNumber(null);

        assertThat(service.writeByStaff(patient, NEW)).isEqualTo(AccountSync.ACCOUNT_HAS_ITS_OWN_NUMBER);

        assertThat(patient.getPhoneNumberPrimary()).isEqualTo(NEW);
        assertThat(account.getPhoneNumber()).isNull();
        verify(users, never()).save(any());
        verifyNoInteractions(phoneVerification);
    }

    @Test
    @DisplayName("an older record kept as national digits: the account that carries that number still follows")
    void olderStoredFormsAreTheSameNumber() {
        patient.setPhoneNumberPrimary(OLD.substring(4));
        when(users.existsByPhoneNumberInAndIdNot(anyCollection(), eq(account.getId()))).thenReturn(false);

        assertThat(service.writeByStaff(patient, NEW)).isEqualTo(AccountSync.SYNCED);
        assertThat(account.getPhoneNumber()).isEqualTo(NEW);
    }

    @Test
    @DisplayName("the same number resent in its international form is not a change: nothing is announced")
    void sameNumberInAnotherFormIsNotAChange() {
        patient.setPhoneNumberPrimary(OLD.substring(4));

        assertThat(service.writeByStaff(patient, OLD)).isEqualTo(AccountSync.NOT_ATTEMPTED);

        assertThat(patient.getPhoneNumberPrimary()).isEqualTo(OLD);
        verifyNoInteractions(users, phoneVerification, auditEventLogService);
    }

    @Test
    @DisplayName("the account's phone changed: a record that carried it as national digits follows too")
    void recordInAnOlderFormFollowsTheAccount() {
        patient.setPhoneNumberPrimary(OLD.substring(4));
        when(patients.findAllOfAccount(account.getId())).thenReturn(List.of(patient));
        account.setPhoneNumber(NEW);

        service.followAccount(account, OLD);

        assertThat(patient.getPhoneNumberPrimary()).isEqualTo(NEW);
    }

    @Test
    @DisplayName("the account's phone changed: a record that carried the previous number, or none, follows")
    void recordFollowsTheAccount() {
        Patient blank = new Patient();
        blank.setId(UUID.randomUUID());
        when(patients.findAllOfAccount(account.getId())).thenReturn(List.of(patient, blank));
        account.setPhoneNumber(NEW);

        service.followAccount(account, OLD);

        assertThat(patient.getPhoneNumberPrimary()).isEqualTo(NEW);
        assertThat(blank.getPhoneNumberPrimary()).isEqualTo(NEW);
        verify(patients).save(patient);
        verify(patients).save(blank);
    }

    @Test
    @DisplayName("the account's phone changed: a record that carried another number (a parent's) keeps it")
    void recordWithAnotherNumberKeepsIt() {
        patient.setPhoneNumberPrimary("+22670000009");
        when(patients.findAllOfAccount(account.getId())).thenReturn(List.of(patient));
        account.setPhoneNumber(NEW);

        service.followAccount(account, OLD);

        assertThat(patient.getPhoneNumberPrimary()).isEqualTo("+22670000009");
        verify(patients, never()).save(any());
    }

    @Test
    @DisplayName("an account with no patient record, or with its phone cleared, moves nothing")
    void followAccountWithNothingToFollow() {
        when(patients.findAllOfAccount(account.getId())).thenReturn(List.of());
        service.followAccount(account, OLD);
        account.setPhoneNumber(null);
        service.followAccount(account, OLD);

        // The tenant-scoped finders would leave a record at another hospital behind.
        verify(patients, never()).findAllById(any());
        verify(patients, never()).save(any());
    }

    @Test
    @DisplayName("the record-only and new-record entry points write the record and nothing else")
    void recordOnlyWrites() {
        PatientPrimaryPhoneService.writeRecordOnly(patient, NEW);
        assertThat(patient.getPhoneNumberPrimary()).isEqualTo(NEW);
        assertThat(account.getPhoneNumber()).isEqualTo(OLD);
        Patient fresh = new Patient();
        PatientPrimaryPhoneService.onNewRecord(fresh, OLD);
        assertThat(fresh.getPhoneNumberPrimary()).isEqualTo(OLD);
    }
}
