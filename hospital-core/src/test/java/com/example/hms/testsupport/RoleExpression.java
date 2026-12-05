package com.example.hms.testsupport;

import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.expression.EvaluationException;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.method.HandlerMethod;

import java.util.Set;

/**
 * Evaluates a handler's {@code @PreAuthorize} (method first, then class) for one
 * authority, with the role functions of Spring Security's expression root.
 * Answers {@link #YES}, {@link #NO}, {@link #NONE} when the handler declares no
 * expression (the URL rules in SecurityConfig decide), or {@link #CUSTOM} when
 * the expression calls something beyond the roles and only runtime can tell.
 */
public final class RoleExpression {

    public static final String YES = "YES";
    public static final String NO = "NO";
    public static final String NONE = "NONE";
    public static final String CUSTOM = "CUSTOM";

    private static final ExpressionParser PARSER = new SpelExpressionParser();

    private RoleExpression() {
    }

    public static String admits(HandlerMethod handler, String authority) {
        return admits(handler, Set.of(authority));
    }

    /**
     * The same for a caller holding every one of {@code authorities}: a super-admin's request runs with the roles
     * {@code RoleExpansion#SUPER_ADMIN_INHERITS} adds (review of #1481), which one authority alone cannot show.
     */
    public static String admits(HandlerMethod handler, java.util.Collection<String> authorities) {
        PreAuthorize annotation = AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(), PreAuthorize.class);
        if (annotation == null) {
            annotation = AnnotatedElementUtils.findMergedAnnotation(handler.getBeanType(), PreAuthorize.class);
        }
        if (annotation == null) {
            return NONE;
        }
        try {
            Boolean result = PARSER.parseExpression(annotation.value())
                .getValue(new StandardEvaluationContext(new Root(Set.copyOf(authorities))), Boolean.class);
            return Boolean.TRUE.equals(result) ? YES : NO;
        } catch (EvaluationException | org.springframework.expression.ParseException e) {
            return CUSTOM;
        }
    }

    /** The functions a role expression calls; a getter or bean reference beyond them raises, and reads as CUSTOM. */
    public static final class Root {
        private final Set<String> authorities;

        Root(Set<String> authorities) {
            this.authorities = authorities;
        }

        public boolean hasAuthority(String wanted) {
            return authorities.contains(wanted);
        }

        public boolean hasAnyAuthority(String... wanted) {
            for (String one : wanted) {
                if (authorities.contains(one)) {
                    return true;
                }
            }
            return false;
        }

        public boolean hasRole(String wanted) {
            return authorities.contains(wanted.startsWith("ROLE_") ? wanted : "ROLE_" + wanted);
        }

        public boolean hasAnyRole(String... wanted) {
            for (String one : wanted) {
                if (hasRole(one)) {
                    return true;
                }
            }
            return false;
        }

        /**
         * The caller holding this one authority, for a gate that reads the authentication itself
         * ({@code T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, ...)}).
         */
        public org.springframework.security.core.Authentication getAuthentication() {
            return new org.springframework.security.authentication.TestingAuthenticationToken(
                "role-expression", "n/a", authorities.toArray(String[]::new));
        }

        public boolean isAuthenticated() {
            return true;
        }

        public boolean permitAll() {
            return true;
        }

        public boolean denyAll() {
            return false;
        }
    }
}
