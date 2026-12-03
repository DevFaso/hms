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
    private JdbcTemplate db;
    private OwnAccountPhoneService service;

    @BeforeEach void setup() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        db = new JdbcTemplate(source);
        db.execute("create table phones (kind varchar(10) primary key, phone varchar(30))");
        db.update("insert into phones values ('account', ?), ('record', ?)", BEFORE, BEFORE);
        UUID ownId = UUID.randomUUID();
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
        var proxy = new ProxyFactory(new OwnAccountPhoneService(resolver, accounts, records, entities));
        var advice = new TransactionInterceptor();
        advice.setTransactionManager(new DataSourceTransactionManager(source));
        advice.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        proxy.addAdvice(advice);
        service = (OwnAccountPhoneService) proxy.getProxy();
    }

    @Test void deniedRecordChangeRollsBackAccountChange() {
        when(records.updateMyProfile(eq(auth), any())).thenThrow(new IllegalArgumentException("refused"));
        assertThrows(IllegalArgumentException.class, () -> service.update(auth, AFTER));
        assertEquals(2, countPhones(BEFORE));
    }

    @Test void acceptedChangeCommitsBothPhones() {
        when(records.updateMyProfile(eq(auth), any())).thenAnswer(call -> {
            PatientProfileUpdateDTO dto = call.getArgument(1);
            db.update("update phones set phone=? where kind='record'", dto.getPhoneNumberPrimary());
            return null;
        });
        assertEquals(AFTER, service.update(auth, AFTER));
        assertEquals(2, countPhones(AFTER));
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
