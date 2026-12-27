package com.example.hms.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.model.User;
import com.example.hms.payload.dto.UpdateUserRequestDTO;
import com.example.hms.payload.dto.UserResponseDTO;
import com.example.hms.payload.dto.portal.PatientProfileUpdateDTO;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

class OwnAccountPhoneServiceTest {
    private static final String BEFORE = "+22600000001";
    private static final String AFTER = "+22600000002";
    private final Authentication auth = mock(Authentication.class);
    private final PatientPortalService records = mock(PatientPortalService.class);
    private final User account = User.builder().isActive(true).build();
    private final PhoneVerificationService verification = mock(PhoneVerificationService.class);
    private final com.example.hms.repository.UserRepository users = mock(com.example.hms.repository.UserRepository.class);
    private final com.example.hms.repository.PatientRepository patients = mock(com.example.hms.repository.PatientRepository.class);
    private final com.example.hms.service.notification.OwnContactRecipientProof recipientProof =
        mock(com.example.hms.service.notification.OwnContactRecipientProof.class);
    private final UUID ownId = UUID.randomUUID();
    private final UUID challenge = UUID.randomUUID();
    private JdbcTemplate db;
    private JdbcTemplate otherConnection;
    private OwnAccountPhoneService service;

    @BeforeEach void setup() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        db = new JdbcTemplate(source);
        otherConnection = new JdbcTemplate(new DriverManagerDataSource(source.getUrl()));
        db.execute("create table phones (kind varchar(10) primary key, phone varchar(30))");
        db.update("insert into phones values ('account', ?), ('record', ?)", BEFORE, BEFORE);
        account.setPhoneNumber(BEFORE);
        when(verification.requestAccountPhone(eq(AFTER), eq(ownId), anyBoolean())).thenReturn(
                new PhoneVerificationService.ChallengeView(challenge, "??02", null, false));
        var resolver = mock(ControllerAuthUtils.class);
        when(resolver.resolveUserId(auth)).thenReturn(Optional.of(ownId));
        var entities = mock(EntityManager.class);
        when(entities.find(User.class, ownId, LockModeType.PESSIMISTIC_WRITE)).thenReturn(account);
        var accounts = mock(UserService.class);
        when(accounts.updateUser(eq(ownId), any())).thenAnswer(call -> {
            UpdateUserRequestDTO dto = call.getArgument(1);
            db.update("update phones set phone=? where kind='account'", dto.getPhoneNumber());
            return UserResponseDTO.builder().phoneNumber(dto.getPhoneNumber()).build();
        });
        var proxy = new ProxyFactory(new OwnAccountPhoneService(resolver, accounts, records, entities, verification, users, patients, recipientProof));
        var advice = new TransactionInterceptor();
        advice.setTransactionManager(new DataSourceTransactionManager(source));
        advice.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        proxy.addAdvice(advice);
        service = (OwnAccountPhoneService) proxy.getProxy();
    }

    @Test void currentVerificationProvesTheContactWithoutChangingEitherPhoneOrOptingIn() {
        when(verification.requestAccountPhone(eq(BEFORE), eq(ownId), anyBoolean())).thenReturn(
            new PhoneVerificationService.ChallengeView(challenge, "masked", null, false));
        assertEquals(challenge, service.requestCurrentVerification(auth).challengeId());
        assertNull(account.getLoginVerifiedPhone());
        service.confirmCurrentVerification(auth, challenge, "012345");
        verify(verification).confirmAccountPhone(challenge, "012345", ownId, BEFORE);
        assertEquals(BEFORE, account.getLoginVerifiedPhone());
        verify(recipientProof).phoneProven(ownId, BEFORE);
        assertFalse(account.isLoginByPhone());
        assertEquals(2, countPhones(BEFORE));
        verifyNoInteractions(records);
    }

    @Test void requestingANewNumberLeavesBothNumbersUnchanged() {
        assertEquals(new OwnAccountPhoneService.PhoneState(BEFORE, challenge), service.update(auth, AFTER));
        verify(verification).requestAccountPhone(AFTER, ownId, true);
        assertEquals(2, countPhones(BEFORE));
        verifyNoInteractions(records);
    }

    @Test void deniedRecordChangeRollsBackAccountChange() {
        when(records.updateMyProfile(eq(auth), any())).thenThrow(new IllegalArgumentException("refused"));
        assertThrows(IllegalArgumentException.class, () -> service.confirm(auth, AFTER, challenge, "012345"));
        assertEquals(2, countPhones(BEFORE));
        verify(verification, never()).notifyPreviousNumber(anyString());
    }

    @Test void acceptedChangeCommitsBothPhones() {
        when(records.updateMyProfile(eq(auth), any())).thenAnswer(call -> {
            PatientProfileUpdateDTO dto = call.getArgument(1);
            db.update("update phones set phone=? where kind='record'", dto.getPhoneNumberPrimary());
            return null;
        });
        assertEquals(AFTER, service.confirm(auth, AFTER, challenge, "012345").phoneNumber());
        verify(verification).confirmAccountPhone(challenge, "012345", ownId, AFTER);
        verify(verification).notifyPreviousNumber(BEFORE);
        verify(recipientProof).phoneProven(ownId, AFTER);
        assertEquals(2, countPhones(AFTER));
    }

    @Test void failedOldNumberNoticeDoesNotUndoTheChangeAndIsSentOnlyAfterCommit() {
        when(records.updateMyProfile(eq(auth), any())).thenAnswer(call -> {
            PatientProfileUpdateDTO dto = call.getArgument(1);
            db.update("update phones set phone=? where kind='record'", dto.getPhoneNumberPrimary());
            return null;
        });
        doAnswer(call -> {
            assertEquals(2, otherConnection.queryForObject(
                "select count(*) from phones where phone=?", Integer.class, AFTER),
                "the notice must go out after the change is committed and visible to others");
            throw new IllegalStateException("recipient not allowed");
        }).when(verification).notifyPreviousNumber(BEFORE);
        assertEquals(AFTER, service.confirm(auth, AFTER, challenge, "012345").phoneNumber());
        verify(verification).notifyPreviousNumber(BEFORE);
        assertEquals(2, countPhones(AFTER));
    }

    @Test void incorrectCodeLeavesBothNumbersAlone() {
        doThrow(new com.example.hms.exception.BusinessException("phoneVerification.code.invalid"))
                .when(verification).confirmAccountPhone(challenge, "999999", ownId, AFTER);
        assertThrows(com.example.hms.exception.BusinessException.class,
                () -> service.confirm(auth, AFTER, challenge, "999999"));
        assertEquals(2, countPhones(BEFORE));
        verifyNoInteractions(records, recipientProof);
        verify(verification, never()).notifyPreviousNumber(anyString());
    }

    @Test void numberClaimedByAnotherAccountGetsNeutralChallengeAndCannotBeSaved() {
        when(users.existsByPhoneNumberInAndIdNot(anyCollection(), eq(ownId))).thenReturn(true);
        assertEquals(new OwnAccountPhoneService.PhoneState(BEFORE, challenge), service.update(auth, AFTER));
        verify(verification).requestAccountPhone(AFTER, ownId, false);
        assertThrows(com.example.hms.exception.FieldBusinessException.class,
                () -> service.confirm(auth, AFTER, challenge, "012345"));
        assertEquals(2, countPhones(BEFORE));
        verifyNoInteractions(records);
        verify(verification, never()).notifyPreviousNumber(anyString());
    }

    @Test void disabledAccountCannotChangeEitherPhone() {
        account.setActive(false);
        assertClosedAccountRefused();
    }

    @Test void deletedAccountCannotChangeEitherPhone() {
        account.setDeleted(true);
        assertClosedAccountRefused();
    }

    private void assertClosedAccountRefused() {
        assertThrows(org.springframework.security.access.AccessDeniedException.class, () -> service.update(auth, AFTER));
        assertEquals(2, countPhones(BEFORE));
        verifyNoInteractions(records);
    }

    private int countPhones(String phone) {
        return db.queryForObject("select count(*) from phones where phone=?", Integer.class, phone);
    }
}
