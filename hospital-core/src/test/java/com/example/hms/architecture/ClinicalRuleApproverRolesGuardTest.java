package com.example.hms.architecture;

import com.example.hms.config.SecurityConstants;
import com.example.hms.security.ClinicalActor;
import com.example.hms.security.RoleExpansion;
import com.example.hms.service.clinicalrules.ClinicalRuleRegistry;
import com.example.hms.service.clinicalrules.ClinicalRuleSet;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Finding CRU1 (owner's provisional policy, 2026-12-10): a hospital administrator could record the sign-off of a
 * clinical rule naming any staff account, their own included, as its approver.
 *
 * <p>The class this guards: a rule set whose approver is words only, so the account named as approver is never
 * held to them. Every rule set of the registry declares the roles its approver holds; none of them is an
 * administrative role; each is a role the platform knows.
 */
@DisplayName("CRU1: every clinical rule names the roles of its approver, never an administrative one")
class ClinicalRuleApproverRolesGuardTest {

    @Test
    @DisplayName("every rule set of the registry declares a non-empty set of approver roles")
    void everyRuleDeclaresItsApproverRoles() {
        List<String> without = new ArrayList<>();
        for (ClinicalRuleSet rule : ClinicalRuleRegistry.all()) {
            if (rule.approverRoleCodes() == null || rule.approverRoleCodes().isEmpty()) {
                without.add(rule.key().name());
            }
        }
        assertThat(ClinicalRuleRegistry.all()).hasSameSizeAs(ClinicalRuleSetKey.values());
        assertThat(without).as("a rule set with no approver role").isEmpty();
    }

    @Test
    @DisplayName("no rule set accepts the super-admin, the hospital administrator or the organisation administrator")
    void noAdministrativeApprover() {
        List<String> administrative = new ArrayList<>();
        for (ClinicalRuleSet rule : ClinicalRuleRegistry.all()) {
            for (String role : rule.approverRoleCodes()) {
                if (ClinicalActor.ADMIN_ROLES.contains(role) || role.contains("ADMIN")) {
                    administrative.add(rule.key().name() + ": " + role);
                }
            }
        }
        assertThat(ClinicalActor.ADMIN_ROLES).contains(SecurityConstants.ROLE_SUPER_ADMIN,
            SecurityConstants.ROLE_HOSPITAL_ADMIN, SecurityConstants.ROLE_ADMIN);
        assertThat(administrative).as("an administrative role accepted as the approver of a rule").isEmpty();
    }

    @Test
    @DisplayName("every approver role is a role the platform defines, written with its prefix")
    void everyApproverRoleExists() throws IllegalAccessException {
        Set<String> known = new HashSet<>();
        known.add(RoleExpansion.ROLE_PHYSICIAN);
        for (Field field : SecurityConstants.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) && field.getType() == String.class
                    && field.getName().startsWith("ROLE_") && !"ROLE_PREFIX".equals(field.getName())) {
                known.add((String) field.get(null));
            }
        }
        List<String> unknown = new ArrayList<>();
        for (ClinicalRuleSet rule : ClinicalRuleRegistry.all()) {
            for (String role : rule.approverRoleCodes()) {
                if (!known.contains(role)) {
                    unknown.add(rule.key().name() + ": " + role);
                }
            }
        }
        assertThat(unknown).as("an approver role nobody can hold").isEmpty();
    }
}
