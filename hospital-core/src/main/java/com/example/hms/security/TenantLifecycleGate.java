package com.example.hms.security;

import com.example.hms.enums.HospitalLifecycleState;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.service.HospitalLifecycleStatusService;
import com.example.hms.service.OrganizationLifecycleStatusService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Tenant lifecycle gate (MVP-2, hospital level MVP-c): a request whose caller
 * is attached to a SUSPENDED / ARCHIVED / PENDING_PURGE / PURGED organisation
 * or hospital is refused with 423.
 *
 * <p>Its semantics are deliberately NOT the acting hospital (design §3.6): it
 * refuses when <b>any</b> permitted hospital or organisation is blocked, so a
 * user with one suspended hospital cannot keep working at their others. It
 * runs on BOTH auth paths from the shared live computation, which closes D14:
 * a Keycloak user at a suspended hospital used to keep working.
 *
 * <p>A verified super-admin passes — they manage the blocked tenants.
 *
 * <p>The refused caller is told why ({@link #noticeFor}): the suspension
 * window tells the super-admin that the reason typed there is shown to the
 * staff who try to sign in. Only a suspended hospital the caller holds is
 * named, with that reason; any other block gets the general sentence.
 */
@Slf4j
@Component
public class TenantLifecycleGate {

    private final OrganizationLifecycleStatusService organizationLifecycleStatusService;
    private final HospitalLifecycleStatusService hospitalLifecycleStatusService;
    /** Read on a refusal only, to name the suspended hospital. Absent in a hand-built gate. */
    private final ObjectProvider<HospitalRepository> hospitalRepositoryProvider;

    @Autowired
    public TenantLifecycleGate(OrganizationLifecycleStatusService organizationLifecycleStatusService,
                               HospitalLifecycleStatusService hospitalLifecycleStatusService,
                               ObjectProvider<HospitalRepository> hospitalRepositoryProvider) {
        this.organizationLifecycleStatusService = organizationLifecycleStatusService;
        this.hospitalLifecycleStatusService = hospitalLifecycleStatusService;
        this.hospitalRepositoryProvider = hospitalRepositoryProvider;
    }

    /** A gate that refuses the same requests and names nothing. */
    public TenantLifecycleGate(OrganizationLifecycleStatusService organizationLifecycleStatusService,
                               HospitalLifecycleStatusService hospitalLifecycleStatusService) {
        this(organizationLifecycleStatusService, hospitalLifecycleStatusService, null);
    }

    /** True when the request must be answered 423. */
    public boolean isBlocked(HospitalContext context) {
        if (context.isSuperAdmin()) {
            return false;
        }
        return isBlockedByOrganization(context) || !blockedHospitalsOf(context).isEmpty();
    }

    /**
     * What a caller this gate refuses is told; asked only once
     * {@link #isBlocked} said yes. Never empty-handed: when no
     * suspended hospital of the caller can be named (an organisation block, an
     * archived hospital, a failed read), the general notice.
     *
     * <p>The hospital named is one the caller works at (a role other than
     * PATIENT), and the reason is the one its suspension was recorded with:
     * nothing of another tenant. The suspension window promises the reason to
     * the staff; someone only treated there is refused the same and is told
     * the general notice.
     */
    public TenantBlockNotice noticeFor(HospitalContext context) {
        HospitalRepository repository =
            hospitalRepositoryProvider == null ? null : hospitalRepositoryProvider.getIfAvailable();
        if (repository == null || context == null) {
            return TenantBlockNotice.general();
        }
        try {
            // Sorted, so several suspended hospitals always name the same one.
            Set<UUID> worksAt = context.getStaffHospitalIds();
            for (UUID hospitalId : blockedHospitalsOf(context)) {
                if (!worksAt.contains(hospitalId)) {
                    continue;
                }
                Optional<HospitalRepository.LifecycleNotice> row = repository.findLifecycleNoticeById(hospitalId);
                if (row.isPresent() && row.get().getLifecycleState() == HospitalLifecycleState.SUSPENDED) {
                    return TenantBlockNotice.hospitalSuspended(row.get().getName(), row.get().getSuspensionReason());
                }
            }
        } catch (RuntimeException failure) {
            // The refusal itself must still be written.
            log.warn("[LIFECYCLE] Could not read the suspended hospital to name it: {}", failure.getMessage());
        }
        return TenantBlockNotice.general();
    }

    private boolean isBlockedByOrganization(HospitalContext context) {
        Set<UUID> permitted = context.getPermittedOrganizationIds();
        UUID active = context.getActiveOrganizationId();
        if (permitted.isEmpty() && active == null) {
            return false;
        }
        Set<UUID> blocked = organizationLifecycleStatusService.getBlockedOrganizationIds();
        return !blocked.isEmpty()
            && (containsAny(blocked, permitted) || (active != null && blocked.contains(active)));
    }

    /** The caller's hospitals (held, or acted at) that are blocked. */
    private Set<UUID> blockedHospitalsOf(HospitalContext context) {
        Set<UUID> permitted = context.getPermittedHospitalIds();
        // The acting hospital is checked too: a verified super-admin never
        // reaches here, so it is always one of the permitted set in practice,
        // but a context built by hand (tests, worker threads) may name only it.
        UUID active = context.getActiveHospitalId();
        if (permitted.isEmpty() && active == null) {
            return Set.of();
        }
        Set<UUID> blocked = hospitalLifecycleStatusService.getBlockedHospitalIds();
        if (blocked.isEmpty()) {
            return Set.of();
        }
        Set<UUID> mine = new TreeSet<>();
        for (UUID id : permitted) {
            if (blocked.contains(id)) {
                mine.add(id);
            }
        }
        if (active != null && blocked.contains(active)) {
            mine.add(active);
        }
        return mine;
    }

    private static boolean containsAny(Set<UUID> haystack, Set<UUID> needles) {
        for (UUID id : needles) {
            if (haystack.contains(id)) {
                return true;
            }
        }
        return false;
    }
}
