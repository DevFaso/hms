package com.example.hms.security;

import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;

import java.util.Collection;
import java.util.List;

/**
 * QA D5204: whether an account must complete its sign-in with a second factor is decided from
 * EVERY role it holds (its active assignments and legacy roles, {@link EffectiveRoles#codes}),
 * never from the role picked for the session. An account that administers one hospital is asked
 * for its code whichever role it signs in with, and a session it continues on refresh is held to
 * the same rule.
 *
 * <p>Takes the account, not a role list, so no caller can hand it a narrowed set;
 * {@code ActingHospitalRolesGuardTest} fails if {@code app.mfa.required-roles} is read anywhere else.
 */
public final class SecondFactorRule {

    private SecondFactorRule() {
    }

    /**
     * Whether a role the account holds (widened as every request widens it: a surgeon or physician
     * is a doctor) is one of {@code requiredRoles}.
     */
    public static boolean requiredFor(User user, Collection<UserRoleHospitalAssignment> assignments,
                                      List<String> requiredRoles) {
        if (user == null || requiredRoles == null || requiredRoles.isEmpty()) {
            return false;
        }
        return RoleExpansion.expand(EffectiveRoles.codes(user, assignments).stream()
                .map(SecondFactorRule::prefixed)
                .toList()).stream()
            .anyMatch(role -> requiredRoles.stream().anyMatch(role::equalsIgnoreCase));
    }

    private static String prefixed(String code) {
        String trimmed = code.trim();
        return trimmed.regionMatches(true, 0, "ROLE_", 0, 5) ? trimmed : "ROLE_" + trimmed;
    }
}
