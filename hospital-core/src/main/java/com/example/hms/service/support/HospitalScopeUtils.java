package com.example.hms.service.support;

import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.security.context.HospitalContext;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Utility helpers for resolving effective hospital scopes from {@link HospitalContext}.
 */
public final class HospitalScopeUtils {

    private HospitalScopeUtils() {
    }

    /**
     * The hospitals this request reads and manages: the one it acts at
     * ({@link ActingScopeResolver#actsAtAnotherHospital}); for a caller of
     * several hospitals who selected none, those where they work. A
     * super-admin in global view has none here.
     */
    public static Set<UUID> resolveScope(HospitalContext context) {
        if (ActingScopeResolver.actsAtAnotherHospital(context)) {
            LinkedHashSet<UUID> acting = new LinkedHashSet<>();
            acting.add(ActingScopeResolver.pinnedHospitalIdOf(context));
            return acting;
        }
        return heldHospitals(context);
    }

    /**
     * Every hospital where the caller works, plus the one the request is
     * pinned to, whichever is acted at: for the caller's own workplaces (the
     * hospital records themselves), never for a hospital's patients, staff or
     * stock.
     */
    public static Set<UUID> heldHospitals(HospitalContext context) {
        // r81: never a hospital where a staff caller is only a patient (outside the patient portal).
        LinkedHashSet<UUID> scope = new LinkedHashSet<>(ActingScopeResolver.workingHospitalIds(context));
        UUID activeHospitalId = ActingScopeResolver.pinnedHospitalIdOf(context);
        if (activeHospitalId != null) {
            scope.add(activeHospitalId);
        }
        scope.removeIf(Objects::isNull);
        return scope;
    }

    /**
     * Determine if a given hospitalId is within the current scope.
     */
    public static boolean isHospitalAccessible(HospitalContext context, UUID hospitalId) {
        if (hospitalId == null) {
            return false;
        }
        return resolveScope(context).contains(hospitalId);
    }
}
