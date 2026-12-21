package com.example.hms.service.impl;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.SubscriptionMapper;
import com.example.hms.model.Organization;
import com.example.hms.model.platform.OrganizationSubscription;
import com.example.hms.model.platform.SubscriptionPlan;
import com.example.hms.payload.dto.superadmin.OrganizationSubscriptionRequestDTO;
import com.example.hms.payload.dto.superadmin.OrganizationSubscriptionResponseDTO;
import com.example.hms.payload.dto.superadmin.SubscriptionPlanRequestDTO;
import com.example.hms.payload.dto.superadmin.SubscriptionPlanResponseDTO;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.OrganizationSubscriptionRepository;
import com.example.hms.repository.SubscriptionPlanRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("SubscriptionServiceImpl (MVP-6)")
class SubscriptionServiceImplTest {

    private SubscriptionPlanRepository planRepository;
    private OrganizationSubscriptionRepository subscriptionRepository;
    private OrganizationRepository organizationRepository;
    private SubscriptionMapper mapper;
    private SubscriptionServiceImpl service;
    private com.example.hms.service.FeatureFlagService featureFlagService;

    private SubscriptionPlanRequestDTO r81Request(String featureKeys) {
        return SubscriptionPlanRequestDTO.builder()
            .name("R81").tierCode("R81").monthlyPriceCents(100L).currency("XOF").includedSeats(1)
            .featureKeys(featureKeys).build();
    }

    @org.junit.jupiter.api.Test
    @DisplayName("QA D4070: a feature key the platform does not have is refused on its field, on create and on update")
    void unknownFeatureKeyIsRefused() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> service.createPlan(r81Request("ff.platform.billing, cle_bidon")))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .satisfies(ex -> org.assertj.core.api.Assertions.assertThat(
                ((com.example.hms.exception.FieldBusinessException) ex).getField()).isEqualTo("featureKeys"));

        SubscriptionPlan stored = plan("R81", true);
        when(planRepository.findByIdForUpdate(stored.getId())).thenReturn(java.util.Optional.of(stored));
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> service.updatePlan(stored.getId(), r81Request("autre clé avec espaces")))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
        org.assertj.core.api.Assertions.assertThat(stored.getFeatureKeys()).isEqualTo("feature.a,feature.b");
    }

    @org.junit.jupiter.api.Test
    @DisplayName("QA D4070: known keys are stored once, in the catalogue's spelling, in both columns the gate reads")
    void knownFeatureKeysAreStoredInBothColumns() {
        org.mockito.ArgumentCaptor<SubscriptionPlan> saved = org.mockito.ArgumentCaptor.forClass(SubscriptionPlan.class);

        service.createPlan(r81Request(" FF.Platform.Billing ,feature.a, feature.a"));

        org.mockito.Mockito.verify(planRepository).save(saved.capture());
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getFeatureKeys())
            .isEqualTo("ff.platform.billing,feature.a");
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getFeatureKeysJson())
            .isEqualTo("[\"ff.platform.billing\",\"feature.a\"]");
    }

    @org.junit.jupiter.api.Test
    @DisplayName("QA D4310 / D4071: a deactivated plan is reactivated, and a plan says how many organizations use it")
    void reactivatesAndCountsUsage() {
        SubscriptionPlan stored = plan("OLD", false);
        when(planRepository.findByIdForUpdate(stored.getId())).thenReturn(java.util.Optional.of(stored));
        when(subscriptionRepository.countByPlanIdAndStatus(stored.getId(), OrganizationSubscription.Status.ACTIVE))
            .thenReturn(3L);

        var dto = service.reactivatePlan(stored.getId());

        org.assertj.core.api.Assertions.assertThat(stored.isActive()).isTrue();
        org.assertj.core.api.Assertions.assertThat(dto.isActive()).isTrue();
        org.assertj.core.api.Assertions.assertThat(dto.getActiveOrganizationCount()).isEqualTo(3L);
    }

    @BeforeEach
    void setUp() {
        planRepository = mock(SubscriptionPlanRepository.class);
        subscriptionRepository = mock(OrganizationSubscriptionRepository.class);
        organizationRepository = mock(OrganizationRepository.class);
        mapper = new SubscriptionMapper();
        featureFlagService = mock(com.example.hms.service.FeatureFlagService.class);
        when(featureFlagService.catalogueKeys())
            .thenReturn(java.util.List.of("feature.a", "feature.b", "ff.platform.billing", "a", "b", "only.this"));
        service = new SubscriptionServiceImpl(
            planRepository, subscriptionRepository, organizationRepository, mapper, featureFlagService);

        when(planRepository.save(any(SubscriptionPlan.class)))
            .thenAnswer(inv -> {
                SubscriptionPlan p = inv.getArgument(0);
                if (p.getId() == null) {
                    p.setId(UUID.randomUUID());
                }
                return p;
            });
        when(subscriptionRepository.save(any(OrganizationSubscription.class)))
            .thenAnswer(inv -> {
                OrganizationSubscription s = inv.getArgument(0);
                if (s.getId() == null) {
                    s.setId(UUID.randomUUID());
                }
                return s;
            });
    }

    private SubscriptionPlan plan(String tier, boolean active) {
        SubscriptionPlan plan = SubscriptionPlan.builder()
            .name(tier + " Plan")
            .tierCode(tier)
            .description("desc")
            .monthlyPriceCents(1000L)
            .currency("USD")
            .includedSeats(5)
            .featureKeys("feature.a,feature.b")
            .active(active)
            .build();
        plan.setId(UUID.randomUUID());
        return plan;
    }

    private Organization org(String name) {
        Organization o = new Organization();
        o.setId(UUID.randomUUID());
        o.setName(name);
        return o;
    }

    @Test
    @DisplayName("listPlans(activeOnly=true) delegates to findByActiveTrue")
    void listActiveOnly() {
        SubscriptionPlan p = plan("PRO", true);
        when(planRepository.findByActiveTrue()).thenReturn(List.of(p));

        List<SubscriptionPlanResponseDTO> out = service.listPlans(true);

        assertThat(out).hasSize(1);
        assertThat(out.get(0).getTierCode()).isEqualTo("PRO");
        verify(planRepository, never()).findAll();
    }

    @Test
    @DisplayName("listPlans(activeOnly=false) returns full catalogue")
    void listAll() {
        when(planRepository.findAll()).thenReturn(List.of(plan("PRO", true), plan("BASIC", false)));

        assertThat(service.listPlans(false)).hasSize(2);
    }

    @Test
    @DisplayName("QA CX-005: a tier code another plan holds is refused on its field, whatever its case")
    void createPlanDuplicateTierCode() {
        SubscriptionPlanRequestDTO req = SubscriptionPlanRequestDTO.builder().currency("USD").includedSeats(1).build();
        req.setName("Clinic");
        req.setTierCode("CLINIC");
        when(planRepository.existsByTierCodeIgnoreCase("CLINIC")).thenReturn(true);

        assertThatThrownBy(() -> service.createPlan(req))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getFieldErrors()).containsOnlyKeys("tierCode"));
        verify(planRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA CX-005: editing a plan keeps its own tier code; a code another plan holds is refused")
    void updatePlanDuplicateTierCode() {
        UUID id = UUID.randomUUID();
        SubscriptionPlan plan = SubscriptionPlan.builder().name("Clinic").tierCode("CLINIC").currency("USD").active(true).build();
        when(planRepository.findByIdForUpdate(id)).thenReturn(Optional.of(plan));

        SubscriptionPlanRequestDTO own = SubscriptionPlanRequestDTO.builder().currency("USD").includedSeats(1).build();
        own.setName("Clinic renamed");
        own.setTierCode("clinic");
        when(planRepository.save(any(SubscriptionPlan.class))).thenAnswer(inv -> inv.getArgument(0));
        service.updatePlan(id, own);
        verify(planRepository, never()).existsByTierCodeIgnoreCase(any());

        SubscriptionPlanRequestDTO taken = SubscriptionPlanRequestDTO.builder().currency("USD").includedSeats(1).build();
        taken.setName("Clinic");
        taken.setTierCode("HOSPITAL");
        when(planRepository.existsByTierCodeIgnoreCase("HOSPITAL")).thenReturn(true);
        assertThatThrownBy(() -> service.updatePlan(id, taken))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getFieldErrors()).containsOnlyKeys("tierCode"));
    }

    @Test
    @DisplayName("createPlan persists with defaults applied")
    void createPlanDefaults() {
        SubscriptionPlanRequestDTO req = SubscriptionPlanRequestDTO.builder().currency("USD")
            .name("Pro")
            .tierCode("PRO")
            .monthlyPriceCents(2000L)
            .includedSeats(10)
            .build();

        SubscriptionPlanResponseDTO out = service.createPlan(req);

        ArgumentCaptor<SubscriptionPlan> captor = ArgumentCaptor.forClass(SubscriptionPlan.class);
        verify(planRepository).save(captor.capture());
        SubscriptionPlan saved = captor.getValue();
        assertThat(saved.getCurrency()).isEqualTo("USD");
        assertThat(saved.getFeatureKeys()).isEmpty();
        assertThat(saved.isActive()).isTrue();
        assertThat(out.getTierCode()).isEqualTo("PRO");
    }

    @Test
    @DisplayName("createPlan honours explicit currency / featureKeys / active flag")
    void createPlanExplicitFields() {
        SubscriptionPlanRequestDTO req = SubscriptionPlanRequestDTO.builder()
            .name("Basic")
            .tierCode("BASIC")
            .monthlyPriceCents(0L)
            .includedSeats(2)
            .currency("XOF")
            .featureKeys("a,b")
            .active(false)
            .build();

        service.createPlan(req);

        ArgumentCaptor<SubscriptionPlan> captor = ArgumentCaptor.forClass(SubscriptionPlan.class);
        verify(planRepository).save(captor.capture());
        SubscriptionPlan saved = captor.getValue();
        assertThat(saved.getCurrency()).isEqualTo("XOF");
        assertThat(saved.getFeatureKeys()).isEqualTo("a,b");
        assertThat(saved.isActive()).isFalse();
    }

    @Test
    @DisplayName("updatePlan throws ResourceNotFound for unknown id")
    void updatePlanMissing() {
        UUID id = UUID.randomUUID();
        SubscriptionPlanRequestDTO req = new SubscriptionPlanRequestDTO();
        when(planRepository.findByIdForUpdate(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updatePlan(id, req))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("updatePlan applies partial fields and preserves the rest")
    void updatePlanApplies() {
        SubscriptionPlan existing = plan("PRO", true);
        when(planRepository.findByIdForUpdate(existing.getId())).thenReturn(Optional.of(existing));

        SubscriptionPlanRequestDTO req = SubscriptionPlanRequestDTO.builder().currency("USD")
            .name("Pro v2")
            .tierCode("PRO")
            .monthlyPriceCents(1500L)
            .includedSeats(7)
            .build();

        SubscriptionPlanResponseDTO out = service.updatePlan(existing.getId(), req);

        assertThat(out.getName()).isEqualTo("Pro v2");
        assertThat(out.getCurrency()).isEqualTo("USD");
        assertThat(out.isActive()).isTrue();
    }

    @Test
    @DisplayName("updatePlan deactivates when active=false")
    void updatePlanDeactivate() {
        SubscriptionPlan existing = plan("PRO", true);
        when(planRepository.findByIdForUpdate(existing.getId())).thenReturn(Optional.of(existing));

        SubscriptionPlanRequestDTO req = SubscriptionPlanRequestDTO.builder()
            .name("Pro")
            .tierCode("PRO")
            .monthlyPriceCents(1500L)
            .includedSeats(7)
            .currency("EUR")
            .featureKeys("only.this")
            .active(false)
            .build();

        SubscriptionPlanResponseDTO out = service.updatePlan(existing.getId(), req);

        assertThat(out.isActive()).isFalse();
        assertThat(out.getCurrency()).isEqualTo("EUR");
        assertThat(out.getFeatureKeys()).isEqualTo("only.this");
    }

    @Test
    @DisplayName("deactivatePlan flips active flag")
    void deactivatePlan() {
        SubscriptionPlan p = plan("PRO", true);
        when(planRepository.findByIdForUpdate(p.getId())).thenReturn(Optional.of(p));

        service.deactivatePlan(p.getId());

        assertThat(p.isActive()).isFalse();
        verify(planRepository).save(p);
    }

    @Test
    @DisplayName("QA D850: a plan an organization is subscribed to cannot be deactivated (409), nothing saved")
    void deactivatePlanInUseIsRefused() {
        SubscriptionPlan p = plan("ESS81562", true);
        when(planRepository.findByIdForUpdate(p.getId())).thenReturn(Optional.of(p));
        when(subscriptionRepository.countByPlanIdAndStatus(p.getId(), OrganizationSubscription.Status.ACTIVE))
            .thenReturn(1L);
        UUID planId = p.getId();

        assertThatThrownBy(() -> service.deactivatePlan(planId))
            .isInstanceOf(ConflictException.class)
            .hasMessageStartingWith("planId:");
        assertThat(p.isActive()).isTrue();
        verify(planRepository, never()).save(any(SubscriptionPlan.class));
    }

    @Test
    @DisplayName("QA D850: deactivate, edit and assign load the plan through the row-locking finder, never a plain findById")
    void planLoadsTakeTheRowLock() {
        SubscriptionPlan p = plan("ESS81562", true);
        Organization o = org("Clinique");
        when(planRepository.findByIdForUpdate(p.getId())).thenReturn(Optional.of(p));
        when(organizationRepository.findById(o.getId())).thenReturn(Optional.of(o));
        when(subscriptionRepository.findByOrganizationIdAndStatus(
            o.getId(), OrganizationSubscription.Status.ACTIVE)).thenReturn(Optional.empty());

        service.assignPlan(o.getId(), OrganizationSubscriptionRequestDTO.builder()
            .planId(p.getId()).seatLimit(5).build());
        service.updatePlan(p.getId(), SubscriptionPlanRequestDTO.builder().currency("USD")
            .name("Essentiel").tierCode("ESS81562").monthlyPriceCents(1000L).includedSeats(5).build());
        service.deactivatePlan(p.getId());

        // Without the lock, an assign and a deactivate racing at READ COMMITTED
        // both commit and leave an ACTIVE subscription on an inactive plan.
        verify(planRepository, times(3)).findByIdForUpdate(p.getId());
        verify(planRepository, never()).findById(any());
    }

    @Test
    @DisplayName("QA D850: deactivating through an edit (active=false) is held to the same rule")
    void updatePlanDeactivateInUseIsRefused() {
        SubscriptionPlan p = plan("ESS81562", true);
        when(planRepository.findByIdForUpdate(p.getId())).thenReturn(Optional.of(p));
        when(subscriptionRepository.countByPlanIdAndStatus(p.getId(), OrganizationSubscription.Status.ACTIVE))
            .thenReturn(2L);
        SubscriptionPlanRequestDTO req = SubscriptionPlanRequestDTO.builder().currency("USD")
            .name("Essentiel").tierCode("ESS81562").monthlyPriceCents(1000L).includedSeats(5)
            .active(false).build();
        UUID planId = p.getId();

        assertThatThrownBy(() -> service.updatePlan(planId, req))
            .isInstanceOf(ConflictException.class);
        assertThat(p.isActive()).isTrue();
        verify(planRepository, never()).save(any(SubscriptionPlan.class));
    }

    @Test
    @DisplayName("QA D850: an edit that keeps the plan active is not blocked by its subscriptions")
    void updatePlanKeepingActiveIsAllowedWhileInUse() {
        SubscriptionPlan p = plan("PRO", true);
        when(planRepository.findByIdForUpdate(p.getId())).thenReturn(Optional.of(p));
        SubscriptionPlanRequestDTO req = SubscriptionPlanRequestDTO.builder().currency("USD")
            .name("Pro v3").tierCode("PRO").monthlyPriceCents(1000L).includedSeats(5).active(true).build();

        assertThat(service.updatePlan(p.getId(), req).getName()).isEqualTo("Pro v3");
        // QA D4071: the answer now carries how many organizations use the plan, so the
        // usage is counted once for the response; what must not happen is the refusal.
        verify(subscriptionRepository, org.mockito.Mockito.atMost(1)).countByPlanIdAndStatus(any(), any());
    }

    @Test
    @DisplayName("QA D865: currency 'ZZZZ' is refused on the currency field")
    void unknownCurrencyIsRefused() {
        for (String bad : new String[]{"ZZZZ", "ZZZ", "F CFA", "12"}) {
            SubscriptionPlanRequestDTO req = SubscriptionPlanRequestDTO.builder().includedSeats(1)
                .name("Devise bizarre").tierCode("CUR").monthlyPriceCents(100L).currency(bad).build();
            assertThatThrownBy(() -> service.createPlan(req))
                .as(bad)
                .isInstanceOf(FieldBusinessException.class)
                .extracting(ex -> ((FieldBusinessException) ex).getField())
                .isEqualTo("currency");
        }
        verify(planRepository, never()).save(any(SubscriptionPlan.class));
    }

    @Test
    @DisplayName("QA D865: a lower-case ISO code is stored upper-case")
    void currencyIsNormalised() {
        SubscriptionPlanRequestDTO req = SubscriptionPlanRequestDTO.builder().includedSeats(1)
            .name("Essentiel").tierCode("ESS").monthlyPriceCents(2_500_000L).currency(" xof ").build();

        assertThat(service.createPlan(req).getCurrency()).isEqualTo("XOF");
    }

    @Test
    @DisplayName("QA D865: F CFA has no centimes, so a fractional franc price is refused")
    void xofPriceMustBeWholeFrancs() {
        SubscriptionPlanRequestDTO req = SubscriptionPlanRequestDTO.builder().includedSeats(1)
            .name("Essentiel").tierCode("ESS").monthlyPriceCents(2_500_050L).currency("XOF").build();

        assertThatThrownBy(() -> service.createPlan(req))
            .isInstanceOf(FieldBusinessException.class)
            .extracting(ex -> ((FieldBusinessException) ex).getField())
            .isEqualTo("monthlyPriceCents");
        SubscriptionPlanRequestDTO euro = SubscriptionPlanRequestDTO.builder().includedSeats(1)
            .name("Euro").tierCode("EUR1").monthlyPriceCents(4_999L).currency("EUR").build();
        assertThat(service.createPlan(euro).getMonthlyPriceCents()).isEqualTo(4_999L);
    }

    @Test
    @DisplayName("deactivatePlan throws ResourceNotFound for unknown id")
    void deactivatePlanMissing() {
        UUID id = UUID.randomUUID();
        when(planRepository.findByIdForUpdate(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deactivatePlan(id))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("assignPlan rejects when plan is not active")
    void assignInactivePlanRejected() {
        Organization o = org("Korle Bu");
        SubscriptionPlan p = plan("PRO", false);
        when(organizationRepository.findById(o.getId())).thenReturn(Optional.of(o));
        when(planRepository.findByIdForUpdate(p.getId())).thenReturn(Optional.of(p));

        OrganizationSubscriptionRequestDTO req = OrganizationSubscriptionRequestDTO.builder()
            .planId(p.getId())
            .seatLimit(5)
            .build();
        UUID orgId = o.getId();

        assertThatThrownBy(() -> service.assignPlan(orgId, req))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getMessageKey())
            .isEqualTo("subscription.plan.inactive");
    }

    @Test
    @DisplayName("assignPlan creates an ACTIVE subscription when no prior exists")
    void assignNoPrior() {
        Organization o = org("Korle Bu");
        SubscriptionPlan p = plan("PRO", true);
        when(organizationRepository.findById(o.getId())).thenReturn(Optional.of(o));
        when(planRepository.findByIdForUpdate(p.getId())).thenReturn(Optional.of(p));
        when(subscriptionRepository.findByOrganizationIdAndStatus(
            o.getId(), OrganizationSubscription.Status.ACTIVE))
            .thenReturn(Optional.empty());

        OrganizationSubscriptionRequestDTO req = OrganizationSubscriptionRequestDTO.builder()
            .planId(p.getId())
            .seatLimit(20)
            .billingPeriod(OrganizationSubscription.BillingPeriod.ANNUAL)
            .build();

        OrganizationSubscriptionResponseDTO out = service.assignPlan(o.getId(), req);

        assertThat(out.getStatus()).isEqualTo("ACTIVE");
        assertThat(out.getBillingPeriod()).isEqualTo("ANNUAL");
        assertThat(out.getOrganizationId()).isEqualTo(o.getId());
        // Only one save (the new subscription); no prior to cancel.
        verify(subscriptionRepository, times(1)).save(any(OrganizationSubscription.class));
    }

    @Test
    @DisplayName("assignPlan cancels the existing ACTIVE row before saving the new one")
    void assignSupersedesExisting() {
        Organization o = org("Korle Bu");
        SubscriptionPlan oldPlan = plan("BASIC", true);
        SubscriptionPlan newPlan = plan("PRO", true);
        OrganizationSubscription existing = OrganizationSubscription.builder()
            .organization(o).plan(oldPlan).seatLimit(2)
            .status(OrganizationSubscription.Status.ACTIVE)
            .billingPeriod(OrganizationSubscription.BillingPeriod.MONTHLY)
            .build();
        existing.setId(UUID.randomUUID());

        when(organizationRepository.findById(o.getId())).thenReturn(Optional.of(o));
        when(planRepository.findByIdForUpdate(newPlan.getId())).thenReturn(Optional.of(newPlan));
        when(subscriptionRepository.findByOrganizationIdAndStatus(
            o.getId(), OrganizationSubscription.Status.ACTIVE))
            .thenReturn(Optional.of(existing));

        OrganizationSubscriptionRequestDTO req = OrganizationSubscriptionRequestDTO.builder()
            .planId(newPlan.getId())
            .seatLimit(10)
            .build();

        service.assignPlan(o.getId(), req);

        assertThat(existing.getStatus()).isEqualTo(OrganizationSubscription.Status.CANCELLED);
        assertThat(existing.getEndsAt()).isNotNull();
        // Cancel flushed first, then persist new (QA CX-011: the partial unique index).
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(subscriptionRepository);
        order.verify(subscriptionRepository).saveAndFlush(existing);
        order.verify(subscriptionRepository).save(any(OrganizationSubscription.class));
    }

    @Test
    @DisplayName("QA D4311: assigning the plan, seats and period an organization already has is refused on planId, and nothing is written")
    void assignTheSamePlanAgainIsRefused() {
        Organization o = org("Korle Bu");
        SubscriptionPlan p = plan("PRO", true);
        OrganizationSubscription existing = OrganizationSubscription.builder()
            .organization(o).plan(p).seatLimit(10)
            .status(OrganizationSubscription.Status.ACTIVE)
            .billingPeriod(OrganizationSubscription.BillingPeriod.MONTHLY)
            .build();
        when(organizationRepository.findById(o.getId())).thenReturn(Optional.of(o));
        when(planRepository.findByIdForUpdate(p.getId())).thenReturn(Optional.of(p));
        when(subscriptionRepository.findByOrganizationIdAndStatus(
            o.getId(), OrganizationSubscription.Status.ACTIVE)).thenReturn(Optional.of(existing));
        OrganizationSubscriptionRequestDTO req = OrganizationSubscriptionRequestDTO.builder()
            .planId(p.getId()).seatLimit(10).build();
        UUID orgId = o.getId();

        assertThatThrownBy(() -> service.assignPlan(orgId, req))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("field").isEqualTo("planId");
        assertThat(existing.getStatus()).isEqualTo(OrganizationSubscription.Status.ACTIVE);
        verify(subscriptionRepository, never()).save(any(OrganizationSubscription.class));
    }

    @Test
    @DisplayName("QA D4070 / D4700: the plan picker lists the modules a plan sells, then the platform's flags")
    void featureKeyCatalogueIsThePlatforms() {
        assertThat(service.listFeatureKeyCatalogue())
            .startsWith(com.example.hms.service.subscription.PlanModuleCatalogue.KEYS.toArray(String[]::new))
            .containsAll(featureFlagService.catalogueKeys())
            .contains("lab", "billing", "pharmacy", "imaging", "maternity")
            .doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("QA D4700 (r82): a plan naming the modules it sells is saved as read (was 400 'unknown')")
    void aPlanNamingModulesIsSaved() {
        SubscriptionPlan stored = plan("R80", true);
        stored.setFeatureKeys("lab,billing,pharmacy,imaging,maternity");
        when(planRepository.findByIdForUpdate(stored.getId())).thenReturn(Optional.of(stored));
        SubscriptionPlanRequestDTO request = SubscriptionPlanRequestDTO.builder()
            .name(stored.getName()).tierCode(stored.getTierCode()).description("desc")
            .monthlyPriceCents(1000L).currency("USD").includedSeats(5)
            .featureKeys("lab,billing,pharmacy,imaging,maternity,ff.platform.billing").build();

        service.updatePlan(stored.getId(), request);

        assertThat(stored.getFeatureKeys()).isEqualTo("lab,billing,pharmacy,imaging,maternity,ff.platform.billing");
    }

    @Test
    @DisplayName("QA D4700 (r82): reactivating a plan with a key the catalogue lacks is refused, as an edit is")
    void reactivatingAPlanWithAnUnknownKeyIsRefused() {
        SubscriptionPlan stored = plan("R81_BAD", false);
        stored.setFeatureKeys("lab,zzz-inexistant");
        when(planRepository.findByIdForUpdate(stored.getId())).thenReturn(Optional.of(stored));
        UUID id = stored.getId();

        assertThatThrownBy(() -> service.reactivatePlan(id))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .extracting("field").isEqualTo("featureKeys");
        assertThat(stored.isActive()).isFalse();
        verify(planRepository, never()).save(any(SubscriptionPlan.class));
    }

    @Test
    @DisplayName("assignPlan defaults billingPeriod to MONTHLY when null")
    void assignDefaultsBillingPeriod() {
        Organization o = org("Korle Bu");
        SubscriptionPlan p = plan("PRO", true);
        when(organizationRepository.findById(o.getId())).thenReturn(Optional.of(o));
        when(planRepository.findByIdForUpdate(p.getId())).thenReturn(Optional.of(p));
        when(subscriptionRepository.findByOrganizationIdAndStatus(any(), any()))
            .thenReturn(Optional.empty());

        OrganizationSubscriptionRequestDTO req = OrganizationSubscriptionRequestDTO.builder()
            .planId(p.getId())
            .seatLimit(5)
            .build();

        OrganizationSubscriptionResponseDTO out = service.assignPlan(o.getId(), req);

        assertThat(out.getBillingPeriod()).isEqualTo("MONTHLY");
    }

    @Test
    @DisplayName("assignPlan throws ResourceNotFound when organization is missing")
    void assignMissingOrg() {
        UUID orgId = UUID.randomUUID();
        when(organizationRepository.findById(orgId)).thenReturn(Optional.empty());

        OrganizationSubscriptionRequestDTO req = OrganizationSubscriptionRequestDTO.builder()
            .planId(UUID.randomUUID()).seatLimit(1).build();

        assertThatExceptionOfType(ResourceNotFoundException.class)


            .isThrownBy(() -> service.assignPlan(orgId, req))


            .satisfies(e -> assertThat(e.getMessageKey()).isEqualTo("organization.notFound"));
    }

    @Test
    @DisplayName("assignPlan throws ResourceNotFound when plan is missing")
    void assignMissingPlan() {
        Organization o = org("Korle Bu");
        when(organizationRepository.findById(o.getId())).thenReturn(Optional.of(o));
        when(planRepository.findByIdForUpdate(any())).thenReturn(Optional.empty());

        OrganizationSubscriptionRequestDTO req = OrganizationSubscriptionRequestDTO.builder()
            .planId(UUID.randomUUID()).seatLimit(1).build();
        UUID orgId = o.getId();

        assertThatThrownBy(() -> service.assignPlan(orgId, req))
            .isInstanceOf(ResourceNotFoundException.class)
            .hasFieldOrPropertyWithValue("messageKey", "subscription.plan.notFound");
    }

    @Test
    @DisplayName("cancel marks the subscription as CANCELLED with endsAt populated")
    void cancelHappyPath() {
        Organization o = org("Korle Bu");
        SubscriptionPlan p = plan("PRO", true);
        OrganizationSubscription sub = OrganizationSubscription.builder()
            .organization(o).plan(p).seatLimit(5)
            .status(OrganizationSubscription.Status.ACTIVE)
            .billingPeriod(OrganizationSubscription.BillingPeriod.MONTHLY)
            .build();
        sub.setId(UUID.randomUUID());
        when(subscriptionRepository.findById(sub.getId())).thenReturn(Optional.of(sub));

        OrganizationSubscriptionResponseDTO out = service.cancel(o.getId(), sub.getId());

        assertThat(out.getStatus()).isEqualTo("CANCELLED");
        assertThat(sub.getEndsAt()).isNotNull();
    }

    @Test
    @DisplayName("cancel rejects when subscription belongs to a different organization")
    void cancelCrossTenantRejected() {
        Organization owner = org("Korle Bu");
        Organization stranger = org("Faso Mutuelle");
        OrganizationSubscription sub = OrganizationSubscription.builder()
            .organization(owner).plan(plan("PRO", true)).seatLimit(5)
            .status(OrganizationSubscription.Status.ACTIVE)
            .billingPeriod(OrganizationSubscription.BillingPeriod.MONTHLY)
            .build();
        sub.setId(UUID.randomUUID());
        when(subscriptionRepository.findById(sub.getId())).thenReturn(Optional.of(sub));
        UUID strangerOrgId = stranger.getId();
        UUID subId = sub.getId();

        assertThatThrownBy(() -> service.cancel(strangerOrgId, subId))
            .isInstanceOf(BusinessException.class)
            .extracting(ex -> ((BusinessException) ex).getMessageKey())
            .isEqualTo("subscription.notInOrganization");
    }

    @Test
    @DisplayName("cancel throws ResourceNotFound for unknown subscription id")
    void cancelMissing() {
        UUID subId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        when(subscriptionRepository.findById(subId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.cancel(orgId, subId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("listForOrganization returns mapped DTOs")
    void listForOrganization() {
        Organization o = org("Korle Bu");
        OrganizationSubscription sub = OrganizationSubscription.builder()
            .organization(o).plan(plan("PRO", true)).seatLimit(5)
            .status(OrganizationSubscription.Status.ACTIVE)
            .billingPeriod(OrganizationSubscription.BillingPeriod.MONTHLY)
            .build();
        sub.setId(UUID.randomUUID());
        when(subscriptionRepository.findByOrganizationId(o.getId())).thenReturn(List.of(sub));

        List<OrganizationSubscriptionResponseDTO> out = service.listForOrganization(o.getId());

        assertThat(out).hasSize(1);
        assertThat(out.get(0).getStatus()).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("getActiveForOrganization returns null when no active row exists")
    void getActiveAbsent() {
        UUID orgId = UUID.randomUUID();
        when(subscriptionRepository.findByOrganizationIdAndStatus(
            orgId, OrganizationSubscription.Status.ACTIVE))
            .thenReturn(Optional.empty());

        assertThat(service.getActiveForOrganization(orgId)).isNull();
    }

    @Test
    @DisplayName("getActiveForOrganization returns the mapped active subscription when present")
    void getActivePresent() {
        Organization o = org("Korle Bu");
        OrganizationSubscription sub = OrganizationSubscription.builder()
            .organization(o).plan(plan("PRO", true)).seatLimit(5)
            .status(OrganizationSubscription.Status.ACTIVE)
            .billingPeriod(OrganizationSubscription.BillingPeriod.MONTHLY)
            .build();
        sub.setId(UUID.randomUUID());
        when(subscriptionRepository.findByOrganizationIdAndStatus(
            o.getId(), OrganizationSubscription.Status.ACTIVE))
            .thenReturn(Optional.of(sub));

        OrganizationSubscriptionResponseDTO out = service.getActiveForOrganization(o.getId());

        assertThat(out).isNotNull();
        assertThat(out.getOrganizationId()).isEqualTo(o.getId());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"-1,1,XOF,monthlyPriceCents","0,0,XOF,includedSeats","0,2,,currency"})
    void refusesInvalidPlanValues(long price, int seats, String currency, String field) {
        var request = SubscriptionPlanRequestDTO.builder().monthlyPriceCents(price).includedSeats(seats)
            .currency(currency).build();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.createPlan(request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class).hasFieldOrPropertyWithValue("field", field);
    }
}
