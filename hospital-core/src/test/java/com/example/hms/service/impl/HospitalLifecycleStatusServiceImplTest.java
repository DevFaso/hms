package com.example.hms.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.hms.repository.HospitalRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Mirrors {@code OrganizationLifecycleStatusServiceImplTest} for the
 * hospital-level cache (MVP-c batch).
 */
@ExtendWith(MockitoExtension.class)
class HospitalLifecycleStatusServiceImplTest {

    @Mock private HospitalRepository hospitalRepository;
    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private HospitalLifecycleStatusServiceImpl service;

    private UUID hospitalA;
    private UUID hospitalB;

    @BeforeEach
    void setUp() {
        service = new HospitalLifecycleStatusServiceImpl(hospitalRepository, meters, clock::get);
        hospitalA = UUID.randomUUID();
        hospitalB = UUID.randomUUID();
    }

    @Test
    void firstReadHitsRepositoryAndReturnsBlockedSet() {
        when(hospitalRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenReturn(List.of(hospitalA, hospitalB));

        Set<UUID> result = service.getBlockedHospitalIds();

        assertThat(result).containsExactlyInAnyOrder(hospitalA, hospitalB);
        verify(hospitalRepository, times(1)).findIdsByLifecycleStateIn(anyCollection());
    }

    @Test
    void subsequentReadsHitTheCacheAndDoNotQueryAgain() {
        when(hospitalRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenReturn(List.of(hospitalA));

        service.getBlockedHospitalIds();
        service.getBlockedHospitalIds();
        service.getBlockedHospitalIds();

        verify(hospitalRepository, times(1)).findIdsByLifecycleStateIn(anyCollection());
    }

    @Test
    void invalidateForcesReloadOnNextRead() {
        when(hospitalRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenReturn(List.of(hospitalA))
            .thenReturn(List.of(hospitalA, hospitalB));

        Set<UUID> first = service.getBlockedHospitalIds();
        service.invalidate();
        Set<UUID> second = service.getBlockedHospitalIds();

        assertThat(first).containsExactly(hospitalA);
        assertThat(second).containsExactlyInAnyOrder(hospitalA, hospitalB);
        verify(hospitalRepository, times(2)).findIdsByLifecycleStateIn(anyCollection());
    }

    @Test
    void isBlockedDelegatesToCachedSet() {
        when(hospitalRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenReturn(List.of(hospitalA));

        assertThat(service.isBlocked(hospitalA)).isTrue();
        assertThat(service.isBlocked(hospitalB)).isFalse();
        assertThat(service.isBlocked(null)).isFalse();
    }

    @Test
    void aFailedReloadKeepsTheLastGoodListSoASuspendedTenantStaysRefused() {
        when(hospitalRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenReturn(List.of(hospitalA))
            .thenThrow(new RuntimeException("DB down"));

        assertThat(service.isBlocked(hospitalA)).isTrue();
        clock.addAndGet(LifecycleBlockedIdCache.TTL_MILLIS + 1);

        assertThat(service.getBlockedHospitalIds()).containsExactly(hospitalA);
        assertThat(service.isBlocked(hospitalA)).isTrue();
        assertThat(failures()).isEqualTo(1.0);
    }

    @Test
    void aFailedReloadAfterInvalidateKeepsTheLastGoodList() {
        when(hospitalRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenReturn(List.of(hospitalA))
            .thenThrow(new RuntimeException("DB down"));

        service.getBlockedHospitalIds();
        service.invalidate();

        assertThat(service.getBlockedHospitalIds()).containsExactly(hospitalA);
    }

    @Test
    void aFailedReloadIsRetriedSoonerThanTheTtlAndThenRecovers() {
        when(hospitalRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenReturn(List.of(hospitalA))
            .thenThrow(new RuntimeException("DB down"))
            .thenReturn(List.of(hospitalA, hospitalB));

        service.getBlockedHospitalIds();
        clock.addAndGet(LifecycleBlockedIdCache.TTL_MILLIS + 1);
        service.getBlockedHospitalIds();
        service.getBlockedHospitalIds();
        verify(hospitalRepository, times(2)).findIdsByLifecycleStateIn(anyCollection());

        clock.addAndGet(LifecycleBlockedIdCache.RETRY_AFTER_FAILURE_MILLIS);
        assertThat(service.getBlockedHospitalIds()).containsExactlyInAnyOrder(hospitalA, hospitalB);
        verify(hospitalRepository, times(3)).findIdsByLifecycleStateIn(anyCollection());
    }

    @Test
    void beforeAnyGoodLoadAFailureRefusesNobodyAndRetriesSoon() {
        when(hospitalRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenThrow(new RuntimeException("DB down"))
            .thenReturn(List.of(hospitalA));

        assertThat(service.getBlockedHospitalIds()).isEmpty();
        assertThat(failures()).isEqualTo(1.0);

        clock.addAndGet(LifecycleBlockedIdCache.RETRY_AFTER_FAILURE_MILLIS);
        assertThat(service.isBlocked(hospitalA)).isTrue();
    }

    private double failures() {
        return meters.get(LifecycleBlockedIdCache.FAILURE_METRIC).tag("level", "hospital").counter().count();
    }
}
