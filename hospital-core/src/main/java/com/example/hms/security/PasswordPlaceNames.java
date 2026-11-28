package com.example.hms.security;

import com.example.hms.model.User;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.tenant.ActingScopeResolver;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * QA D4801: tells {@link PasswordPolicy} the names and codes of the
 * establishments and organisations an account works in, so a password built
 * on them ("Wendpanga1") is refused like one built on the person's own name.
 * An account not saved yet is being created in the establishment the request
 * acts for.
 */
@Component
public class PasswordPlaceNames {

    private final UserRoleHospitalAssignmentRepository assignments;
    private final com.example.hms.service.support.IsolatedReads isolatedReads;

    public PasswordPlaceNames(UserRoleHospitalAssignmentRepository assignments,
                              com.example.hms.service.support.IsolatedReads isolatedReads) {
        this.assignments = assignments;
        this.isolatedReads = isolatedReads;
        PasswordPolicy.readPlacesWith(this::of);
    }

    /**
     * The names and codes for {@code account}; empty when none is known. The
     * read runs in its own read-only transaction (IsolatedReads): a failure
     * leaves the password change's own transaction untouched, and the rest of
     * the rule still applies.
     */
    List<String> of(User account) {
        List<Object[]> rows = new ArrayList<>();
        UUID accountId = account == null ? null : account.getId();
        UUID actingHospital = accountId != null ? null : ActingScopeResolver.pinnedHospitalIdOrNull();
        if (accountId == null && actingHospital == null) {
            return List.of();
        }
        isolatedReads.attempt("password place names", () -> rows.addAll(accountId != null
            ? assignments.findPlaceNamesOfUser(accountId)
            : assignments.findPlaceNamesOfHospital(actingHospital)));
        List<String> names = new ArrayList<>();
        for (Object[] row : rows) {
            for (Object value : row) {
                if (value instanceof String text && !text.isBlank() && !names.contains(text)) {
                    names.add(text);
                }
            }
        }
        return names;
    }
}
