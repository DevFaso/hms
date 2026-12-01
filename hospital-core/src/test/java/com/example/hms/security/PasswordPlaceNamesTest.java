package com.example.hms.security;

import com.example.hms.model.User;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.support.IsolatedReads;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * QA D4801: the establishments' names reach the password rule through a read
 * isolated from the password change's own transaction (review of #1412): a
 * failed read leaves that transaction alone and the rule without the names.
 */
class PasswordPlaceNamesTest {

    private final UserRoleHospitalAssignmentRepository assignments = mock(UserRoleHospitalAssignmentRepository.class);
    private final IsolatedReads isolatedReads = mock(IsolatedReads.class);

    @AfterEach
    void forget() {
        PasswordPolicy.readPlacesWith(null);
    }

    @Test
    void theAccountsEstablishmentsAreReadInTheirOwnTransaction() {
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(1)).run();
            return true;
        }).when(isolatedReads).attempt(anyString(), any());
        User account = new User();
        account.setId(UUID.randomUUID());
        when(assignments.findPlaceNamesOfUser(account.getId())).thenReturn(List.<Object[]>of(
            new Object[] {"Centre Médical Wendpanga", "CMW", "Réseau Wendpanga", null},
            new Object[] {"Centre Médical Wendpanga", "CMW", "Réseau Wendpanga", null}));

        List<String> names = new PasswordPlaceNames(assignments, isolatedReads).of(account);

        assertThat(names).containsExactly("Centre Médical Wendpanga", "CMW", "Réseau Wendpanga");
    }

    @Test
    void aFailedReadGivesNoNames() {
        when(isolatedReads.attempt(anyString(), any())).thenReturn(false);
        User account = new User();
        account.setId(UUID.randomUUID());

        assertThat(new PasswordPlaceNames(assignments, isolatedReads).of(account)).isEmpty();
        verifyNoInteractions(assignments);
    }

    @Test
    void aNewAccountOutsideAHospitalReadsNothing() {
        assertThat(new PasswordPlaceNames(assignments, isolatedReads).of(new User())).isEmpty();
        verifyNoInteractions(isolatedReads, assignments);
    }
}
