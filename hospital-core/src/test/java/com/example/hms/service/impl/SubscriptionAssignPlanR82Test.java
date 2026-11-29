package com.example.hms.service.impl;

import com.example.hms.enums.OrganizationLifecycleState;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.mapper.SubscriptionMapper;
import com.example.hms.model.Organization;
import com.example.hms.model.platform.OrganizationSubscription;
import com.example.hms.model.platform.SubscriptionPlan;
import com.example.hms.payload.dto.superadmin.OrganizationSubscriptionRequestDTO;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.OrganizationSubscriptionRepository;
import com.example.hms.repository.SubscriptionPlanRepository;
import com.example.hms.service.FeatureFlagService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA r82 D4706: a plan is assigned only to an organization in service, and
 * only with a stated seat count. Both are refused on the field the form
 * shows, and nothing is written.
 */
@DisplayName("SubscriptionServiceImpl.assignPlan (QA r82 D4706)")
class SubscriptionAssignPlanR82Test {

    private SubscriptionPlanRepository planRepository;
    private OrganizationSubscriptionRepository subscriptionRepository;
    private OrganizationRepository organizationRepository;
    private SubscriptionServiceImpl service;

    @BeforeEach
    void setUp() {
        planRepository = mock(SubscriptionPlanRepository.class);
        subscriptionRepository = mock(OrganizationSubscriptionRepository.class);
        organizationRepository = mock(OrganizationRepository.class);
        service = new SubscriptionServiceImpl(planRepository, subscriptionRepository, organizationRepository,
            new SubscriptionMapper(), mock(FeatureFlagService.class));
        when(subscriptionRepository.findByOrganizationIdAndStatus(any(), any())).thenReturn(Optional.empty());
        when(subscriptionRepository.save(any(OrganizationSubscription.class)))
            .thenAnswer(inv -> {
                OrganizationSubscription s = inv.getArgument(0);
                s.setId(UUID.randomUUID());
                return s;
            });
    }

    private Organization organization(boolean active, OrganizationLifecycleState state) {
        Organization o = new Organization();
        o.setId(UUID.randomUUID());
        o.setName("R82PLAT");
        o.setActive(active);
        o.setLifecycleState(state);
        when(organizationRepository.findById(o.getId())).thenReturn(Optional.of(o));
        return o;
    }

    private SubscriptionPlan activePlan() {
        SubscriptionPlan p = SubscriptionPlan.builder()
            .name("Essentiel").tierCode("ESS").currency("XOF").includedSeats(5).active(true).build();
        p.setId(UUID.randomUUID());
        when(planRepository.findByIdForUpdate(p.getId())).thenReturn(Optional.of(p));
        return p;
    }

    @Test
    @DisplayName("an organization whose active flag is off is refused on organizationId")
    void deactivatedOrganizationIsRefused() {
        Organization o = organization(false, OrganizationLifecycleState.ACTIVE);
        OrganizationSubscriptionRequestDTO req = OrganizationSubscriptionRequestDTO.builder()
            .planId(activePlan().getId()).seatLimit(5).build();
        UUID orgId = o.getId();

        assertThatThrownBy(() -> service.assignPlan(orgId, req))
            .isInstanceOf(FieldBusinessException.class)
            .satisfies(ex -> {
                assertThat(((FieldBusinessException) ex).getField()).isEqualTo("organizationId");
                assertThat(((FieldBusinessException) ex).getMessageKey()).isEqualTo("subscription.organization.inactive");
            });
        verify(subscriptionRepository, never()).save(any(OrganizationSubscription.class));
    }

    @ParameterizedTest
    @EnumSource(value = OrganizationLifecycleState.class, names = "ACTIVE", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("a suspended, archived or purged organization is refused even if its flag says active")
    void organizationOutOfServiceIsRefused(OrganizationLifecycleState state) {
        Organization o = organization(true, state);
        OrganizationSubscriptionRequestDTO req = OrganizationSubscriptionRequestDTO.builder()
            .planId(activePlan().getId()).seatLimit(5).build();
        UUID orgId = o.getId();

        assertThatThrownBy(() -> service.assignPlan(orgId, req))
            .isInstanceOf(FieldBusinessException.class)
            .extracting("field").isEqualTo("organizationId");
        verify(subscriptionRepository, never()).save(any(OrganizationSubscription.class));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, -3})
    @DisplayName("a missing (e.g. sent as `seats`), zero or negative seat count is refused on seatLimit")
    void seatLimitIsRequired(Integer seats) {
        Organization o = organization(true, OrganizationLifecycleState.ACTIVE);
        OrganizationSubscriptionRequestDTO req = OrganizationSubscriptionRequestDTO.builder()
            .planId(activePlan().getId()).seatLimit(seats).build();
        UUID orgId = o.getId();

        assertThatThrownBy(() -> service.assignPlan(orgId, req))
            .isInstanceOf(FieldBusinessException.class)
            .satisfies(ex -> {
                assertThat(((FieldBusinessException) ex).getField()).isEqualTo("seatLimit");
                assertThat(((FieldBusinessException) ex).getMessageKey()).isEqualTo("subscription.seatLimit.required");
            });
        verify(subscriptionRepository, never()).save(any(OrganizationSubscription.class));
    }

    @Test
    @DisplayName("an organization in service with a stated seat count gets its ACTIVE subscription")
    void organizationInServiceGetsThePlan() {
        Organization o = organization(true, OrganizationLifecycleState.ACTIVE);
        OrganizationSubscriptionRequestDTO req = OrganizationSubscriptionRequestDTO.builder()
            .planId(activePlan().getId()).seatLimit(1).build();

        var out = service.assignPlan(o.getId(), req);

        assertThat(out.getStatus()).isEqualTo("ACTIVE");
        assertThat(out.getSeatLimit()).isEqualTo(1);
    }
}
