package com.example.hms.service.impl;

import com.example.hms.enums.OrganizationLifecycleState;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.service.OrganizationLifecycleStatusService;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Tiny in-memory TTL cache over {@link OrganizationRepository#findIdsByLifecycleStateIn}.
 *
 * <p>The set is small in practice (~tens of orgs total, with a handful in
 * non-active states) so a single-snapshot model is appropriate. Refresh is
 * lazy: callers see a stale snapshot until the TTL elapses, at which point
 * the next read triggers a DB hit. Lifecycle transitions call
 * {@link #invalidate} to make the next read see the new state immediately.
 * A failed reload keeps the last good list — see {@link LifecycleBlockedIdCache}.
 *
 * <p>Not {@code @Transactional}: the single repository read runs on its
 * own, so a failure reaches the cache's fallback instead of surfacing as a
 * rolled-back transaction.
 */
@Service
public class OrganizationLifecycleStatusServiceImpl implements OrganizationLifecycleStatusService {

    private static final Set<OrganizationLifecycleState> BLOCKED_STATES = EnumSet.of(
        OrganizationLifecycleState.SUSPENDED,
        OrganizationLifecycleState.ARCHIVED,
        OrganizationLifecycleState.PENDING_PURGE,
        OrganizationLifecycleState.PURGED
    );

    private final LifecycleBlockedIdCache cache;

    @Autowired
    public OrganizationLifecycleStatusServiceImpl(OrganizationRepository organizationRepository,
                                                  ObjectProvider<MeterRegistry> meterRegistry) {
        this(organizationRepository, meterRegistry.getIfAvailable(), System::currentTimeMillis);
    }

    OrganizationLifecycleStatusServiceImpl(OrganizationRepository organizationRepository,
                                           MeterRegistry meterRegistry, LongSupplier clock) {
        this.cache = new LifecycleBlockedIdCache("organization",
            () -> organizationRepository.findIdsByLifecycleStateIn(BLOCKED_STATES), meterRegistry, clock);
    }

    @Override
    public Set<UUID> getBlockedOrganizationIds() {
        return cache.get();
    }

    @Override
    public void invalidate() {
        cache.invalidate();
    }
}
