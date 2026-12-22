package com.example.hms.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.hms.repository.OrganizationRepository;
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

@ExtendWith(MockitoExtension.class)
class OrganizationLifecycleStatusServiceImplTest {

    @Mock
    private OrganizationRepository organizationRepository;

    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private OrganizationLifecycleStatusServiceImpl service;

    private UUID orgA;
    private UUID orgB;

    @BeforeEach
    void setUp() {
        service = new OrganizationLifecycleStatusServiceImpl(organizationRepository, meters, clock::get);
        orgA = UUID.randomUUID();
        orgB = UUID.randomUUID();
    }

    @Test
    void firstReadHitsTheRepositoryAndReturnsTheBlockedSet() {
        when(organizationRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenReturn(List.of(orgA, orgB));

        Set<UUID> result = service.getBlockedOrganizationIds();

        assertThat(result).containsExactlyInAnyOrder(orgA, orgB);
        verify(organizationRepository, times(1)).findIdsByLifecycleStateIn(anyCollection());
    }

    @Test
    void subsequentReadsHitTheCacheAndDoNotQueryAgain() {
        when(organizationRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenReturn(List.of(orgA));

        service.getBlockedOrganizationIds();
        service.getBlockedOrganizationIds();
        service.getBlockedOrganizationIds();

        verify(organizationRepository, times(1)).findIdsByLifecycleStateIn(anyCollection());
    }

    @Test
    void invalidateForcesAReloadOnNextRead() {
        when(organizationRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenReturn(List.of(orgA))
            .thenReturn(List.of(orgA, orgB));

        Set<UUID> first = service.getBlockedOrganizationIds();
        service.invalidate();
        Set<UUID> second = service.getBlockedOrganizationIds();

        assertThat(first).containsExactly(orgA);
        assertThat(second).containsExactlyInAnyOrder(orgA, orgB);
        verify(organizationRepository, times(2)).findIdsByLifecycleStateIn(anyCollection());
    }

    @Test
    void isBlockedDelegatesToTheCachedSet() {
        when(organizationRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenReturn(List.of(orgA));

        assertThat(service.isBlocked(orgA)).isTrue();
        assertThat(service.isBlocked(orgB)).isFalse();
        assertThat(service.isBlocked(null)).isFalse();
    }

    @Test
    void aFailedReloadKeepsTheLastGoodListSoASuspendedTenantStaysRefused() {
        when(organizationRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenReturn(List.of(orgA))
            .thenThrow(new RuntimeException("DB down"));

        assertThat(service.isBlocked(orgA)).isTrue();
        clock.addAndGet(LifecycleBlockedIdCache.TTL_MILLIS + 1);

        assertThat(service.getBlockedOrganizationIds()).containsExactly(orgA);
        assertThat(service.isBlocked(orgA)).isTrue();
        assertThat(failures()).isEqualTo(1.0);
    }

    @Test
    void aFailedReloadAfterInvalidateKeepsTheLastGoodList() {
        when(organizationRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenReturn(List.of(orgA))
            .thenThrow(new RuntimeException("DB down"));

        service.getBlockedOrganizationIds();
        service.invalidate();

        assertThat(service.getBlockedOrganizationIds()).containsExactly(orgA);
    }

    @Test
    void aFailedReloadIsRetriedSoonerThanTheTtlAndThenRecovers() {
        when(organizationRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenReturn(List.of(orgA))
            .thenThrow(new RuntimeException("DB down"))
            .thenReturn(List.of(orgA, orgB));

        service.getBlockedOrganizationIds();
        clock.addAndGet(LifecycleBlockedIdCache.TTL_MILLIS + 1);
        service.getBlockedOrganizationIds();
        service.getBlockedOrganizationIds();
        verify(organizationRepository, times(2)).findIdsByLifecycleStateIn(anyCollection());

        clock.addAndGet(LifecycleBlockedIdCache.RETRY_AFTER_FAILURE_MILLIS);
        assertThat(service.getBlockedOrganizationIds()).containsExactlyInAnyOrder(orgA, orgB);
        verify(organizationRepository, times(3)).findIdsByLifecycleStateIn(anyCollection());
    }

    @Test
    void beforeAnyGoodLoadAFailureRefusesNobodyAndRetriesSoon() {
        when(organizationRepository.findIdsByLifecycleStateIn(anyCollection()))
            .thenThrow(new RuntimeException("DB down"))
            .thenReturn(List.of(orgA));

        assertThat(service.getBlockedOrganizationIds()).isEmpty();
        assertThat(failures()).isEqualTo(1.0);

        clock.addAndGet(LifecycleBlockedIdCache.RETRY_AFTER_FAILURE_MILLIS);
        assertThat(service.isBlocked(orgA)).isTrue();
    }

    private double failures() {
        return meters.get(LifecycleBlockedIdCache.FAILURE_METRIC).tag("level", "organization").counter().count();
    }
}
