package com.example.hms.service.impl;

import com.example.hms.enums.HospitalLifecycleState;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.service.HospitalLifecycleStatusService;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Mirrors {@link OrganizationLifecycleStatusServiceImpl} for the
 * hospital level (MVP-c batch). Same TTL cache, lazy refresh and failure
 * posture — see {@link LifecycleBlockedIdCache}: a failed reload keeps the
 * last good list.
 *
 * <p>Not {@code @Transactional}: the single repository read runs on its
 * own, so a failure reaches the cache's fallback instead of surfacing as a
 * rolled-back transaction.
 */
@Service
public class HospitalLifecycleStatusServiceImpl implements HospitalLifecycleStatusService {

    private static final Set<HospitalLifecycleState> BLOCKED_STATES = EnumSet.of(
        HospitalLifecycleState.SUSPENDED,
        HospitalLifecycleState.ARCHIVED,
        HospitalLifecycleState.PENDING_PURGE,
        HospitalLifecycleState.PURGED
    );

    private final LifecycleBlockedIdCache cache;

    @Autowired
    public HospitalLifecycleStatusServiceImpl(HospitalRepository hospitalRepository,
                                              ObjectProvider<MeterRegistry> meterRegistry) {
        this(hospitalRepository, meterRegistry.getIfAvailable(), System::currentTimeMillis);
    }

    HospitalLifecycleStatusServiceImpl(HospitalRepository hospitalRepository,
                                       MeterRegistry meterRegistry, LongSupplier clock) {
        this.cache = new LifecycleBlockedIdCache("hospital",
            () -> hospitalRepository.findIdsByLifecycleStateIn(BLOCKED_STATES), meterRegistry, clock);
    }

    @Override
    public Set<UUID> getBlockedHospitalIds() {
        return cache.get();
    }

    @Override
    public void invalidate() {
        cache.invalidate();
    }
}
