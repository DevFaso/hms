package com.example.hms.security;

import com.example.hms.security.context.HospitalContext;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Design Q10, option A, applied by both auth filters: the authorities of the
 * request agree with the LIVE super-admin signal, so every
 * {@code @PreAuthorize} expression and {@code SecurityConfig} matcher that
 * names SUPER_ADMIN becomes live at once. The rule itself is
 * {@link RoleExpansion#reconcile}.
 *
 * <p>QA D5204: then the roles follow the hospital the request acts at
 * ({@link ActingHospitalRoles#authoritiesAt}): a role the caller holds only at
 * another hospital is no authority of this request.
 */
public final class SuperAdminAuthorities {

    private SuperAdminAuthorities() {
    }

    /**
     * The request attribute holding the authorities the filter started from, before any narrowing:
     * a later {@link #reconcileAt} (a controller naming the hospital) starts from them again, so a
     * role narrowed away for one hospital comes back for the one finally acted at.
     */
    static final String SESSION_AUTHORITIES = SuperAdminAuthorities.class.getName() + ".sessionAuthorities";

    /**
     * {@code authentication} when its authorities already agree with
     * {@code context}; otherwise an equivalent token carrying the reconciled
     * authorities. Only the two token types the filters produce are rebuilt;
     * any other is returned as is. The filters call this once per request.
     */
    public static Authentication reconcile(Authentication authentication, HospitalContext context) {
        if (authentication == null) {
            return null;
        }
        List<String> current = authoritiesOf(authentication);
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        if (request != null) {
            request.setAttribute(SESSION_AUTHORITIES, current, RequestAttributes.SCOPE_REQUEST);
        }
        return rebuilt(authentication, current, context);
    }

    /**
     * The authorities the session's token carried when the auth filter received it, before this
     * request's narrowing: the request attribute {@link #reconcile} recorded, else (no request, or
     * the filter has not run yet) {@code authentication}'s current authorities.
     */
    public static List<String> sessionAuthoritiesOf(Authentication authentication) {
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        Object started = request == null ? null
            : request.getAttribute(SESSION_AUTHORITIES, RequestAttributes.SCOPE_REQUEST);
        if (started instanceof List<?> list) {
            List<String> authorities = new java.util.ArrayList<>();
            list.forEach(item -> authorities.add(String.valueOf(item)));
            return authorities;
        }
        return authentication == null ? List.of() : authoritiesOf(authentication);
    }

    /**
     * {@link #reconcile} again for a request whose hospital changed after the filter
     * ({@code ActingScopeResolver.narrowTo}): from the authorities the filter started from, never
     * from the already narrowed ones. Without them (no request, a test), from the current ones.
     */
    public static Authentication reconcileAt(Authentication authentication, HospitalContext context) {
        if (authentication == null) {
            return null;
        }
        return rebuilt(authentication, sessionAuthoritiesOf(authentication), context);
    }

    private static List<String> authoritiesOf(Authentication authentication) {
        return authentication.getAuthorities().stream()
            .map(GrantedAuthority::getAuthority)
            .toList();
    }

    private static Authentication rebuilt(Authentication authentication, List<String> source, HospitalContext context) {
        boolean verifiedSuperAdmin = context.isSuperAdmin();
        Set<String> reconciled = ActingHospitalRoles.authoritiesAt(
            RoleExpansion.reconcile(source, verifiedSuperAdmin, context.getAssignedRoles()), context, verifiedSuperAdmin);
        if (reconciled.equals(new java.util.LinkedHashSet<>(authoritiesOf(authentication)))) {
            return authentication;
        }
        List<GrantedAuthority> authorities = reconciled.stream()
            .<GrantedAuthority>map(SimpleGrantedAuthority::new)
            .toList();
        AbstractAuthenticationToken rebuilt = switch (authentication) {
            case JwtAuthenticationToken jwt -> new JwtAuthenticationToken(jwt.getToken(), authorities, jwt.getName());
            // Keep the credentials: on the legacy path they are the bearer itself,
            // and ProviderMfaGate reads the second factor from it.
            case UsernamePasswordAuthenticationToken password -> UsernamePasswordAuthenticationToken.authenticated(
                password.getPrincipal(), Objects.requireNonNullElse(password.getCredentials(), ""), authorities);
            default -> null;
        };
        if (rebuilt == null) {
            return authentication;
        }
        rebuilt.setDetails(authentication.getDetails());
        return rebuilt;
    }
}
