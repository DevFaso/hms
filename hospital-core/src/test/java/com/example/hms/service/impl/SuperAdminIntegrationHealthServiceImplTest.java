package com.example.hms.service.impl;

import com.example.hms.enums.integration.IntegrationHealthStatus;
import com.example.hms.enums.platform.PlatformServiceType;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.IntegrationHealthSnapshotMapper;
import com.example.hms.model.Organization;
import com.example.hms.model.integration.IntegrationHealthSnapshot;
import com.example.hms.payload.dto.superadmin.IntegrationHealthRowDTO;
import com.example.hms.payload.dto.superadmin.IntegrationHealthSummaryDTO;
import com.example.hms.repository.IntegrationHealthSnapshotRepository;
import com.example.hms.service.integration.eligibility.EligibilityProvider;
import com.example.hms.service.integration.eligibility.StubEligibilityProvider;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.repository.integration.IntegrationHealthEventRepository;
import com.example.hms.service.integration.health.IntegrationHealthActionService;
import com.example.hms.service.integration.health.IntegrationHealthRecorder;
import com.example.hms.service.platform.discovery.IntegrationDescriptor;
import com.example.hms.service.platform.discovery.PlatformIntegrationAdapter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("SuperAdminIntegrationHealthServiceImpl")
class SuperAdminIntegrationHealthServiceImplTest {

    private IntegrationHealthSnapshotRepository repository;
    private IntegrationHealthSnapshotMapper mapper;
    private SuperAdminIntegrationHealthServiceImpl service;
    private IntegrationHealthActionService actionService;
    private FakeAdapter ehrAdapter;
    private Organization organizationA;
    private Organization organizationB;
    private final List<IntegrationHealthSnapshot> snapshots = new ArrayList<>();

    @BeforeEach
    void setUp() {
        repository = mock(IntegrationHealthSnapshotRepository.class);
        snapshots.clear();
        when(repository.findAllByOrderByIntegrationIdAscLastStatusAsc())
            .thenAnswer(inv -> List.copyOf(snapshots));
        when(repository.findByIntegrationIdOrderByLastStatusAscUpdatedAtDesc(org.mockito.ArgumentMatchers.anyString()))
            .thenAnswer(inv -> {
                String id = inv.getArgument(0);
                return snapshots.stream().filter(s -> id.equals(s.getIntegrationId())).toList();
            });
        mapper = new IntegrationHealthSnapshotMapper();
        ehrAdapter = new FakeAdapter("ehr", PlatformServiceType.EHR, "EHR Sandbox");
        EligibilityProvider eligibility = new StubEligibilityProvider();
        actionService = new IntegrationHealthActionService(List.of(), List.of(),
            mock(IntegrationHealthRecorder.class), mock(IntegrationHealthEventRepository.class));
        service = new SuperAdminIntegrationHealthServiceImpl(
            List.of(ehrAdapter), List.of(eligibility), repository, mapper,
            actionService, TestMessageSources.bundles());
        organizationA = new Organization();
        organizationA.setId(UUID.randomUUID());
        organizationA.setName("Korle Bu Polyclinic Group");
        organizationB = new Organization();
        organizationB.setId(UUID.randomUUID());
        organizationB.setName("Faso Mutuelle Network");
    }

    @Test
    @DisplayName("inventory lists every adapter + eligibility row even when no snapshots exist")
    void inventoryListsAllRegistered() {
        IntegrationHealthSummaryDTO summary = service.getInventory();

        assertThat(summary.getTotalIntegrations()).isEqualTo(2);
        assertThat(summary.getNoHistoryCount()).isEqualTo(2);
        assertThat(summary.getIntegrations())
            .extracting(IntegrationHealthRowDTO::getIntegrationId)
            .containsExactlyInAnyOrder("ehr", "eligibility");
        for (IntegrationHealthRowDTO row : summary.getIntegrations()) {
            assertThat(row.getRolledUpStatus()).isEqualTo(IntegrationHealthStatus.NO_HISTORY);
            assertThat(row.getOrganizations()).isEmpty();
        }
    }

    @Test
    @DisplayName("inventory rolls up to FAILING when any org snapshot is failing")
    void rolledUpStatusPicksWorst() {
        snapshots.add(snapshot("ehr", organizationA,
            IntegrationHealthStatus.HEALTHY, 5, 0));
        snapshots.add(snapshot("ehr", organizationB,
            IntegrationHealthStatus.FAILING, 1, 4));

        IntegrationHealthSummaryDTO summary = service.getInventory();

        IntegrationHealthRowDTO ehrRow = summary.getIntegrations().stream()
            .filter(r -> "ehr".equals(r.getIntegrationId()))
            .findFirst().orElseThrow();
        assertThat(ehrRow.getRolledUpStatus()).isEqualTo(IntegrationHealthStatus.FAILING);
        assertThat(ehrRow.getOrganizations()).hasSize(2);
        assertThat(summary.getFailingCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("QA D4702 (r82): a connector with nothing behind it is neither failing nor healthy, whatever was stored")
    void aStubConnectorHasNoHealthToReport() {
        // The eligibility row runs on the built-in reference provider only: nothing is connected.
        snapshots.add(snapshot("eligibility", organizationA, IntegrationHealthStatus.HEALTHY, 5, 0));
        snapshots.add(snapshot("eligibility", organizationB, IntegrationHealthStatus.FAILING, 0, 3));

        IntegrationHealthSummaryDTO summary = service.getInventory();

        IntegrationHealthRowDTO eligibilityRow = summary.getIntegrations().stream()
            .filter(r -> "eligibility".equals(r.getIntegrationId()))
            .findFirst().orElseThrow();
        assertThat(eligibilityRow.isStub()).isTrue();
        assertThat(eligibilityRow.getRolledUpStatus()).isEqualTo(IntegrationHealthStatus.NO_HISTORY);
        assertThat(summary.getFailingCount()).isZero();
        assertThat(summary.getHealthyCount()).isZero();
        assertThat(summary.getNoHistoryCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("no eligibility provider registered (the default): the row stays listed as not connected, never healthy")
    void withNoProviderTheEligibilityRowIsStillListedAsNotConnected() {
        service = new SuperAdminIntegrationHealthServiceImpl(
            List.of(ehrAdapter), List.of(), repository, mapper, actionService, TestMessageSources.bundles());
        // Health stored while the simulation answered everything.
        snapshots.add(snapshot("eligibility", organizationA, IntegrationHealthStatus.HEALTHY, 5, 0));

        IntegrationHealthRowDTO row = service.getInventory().getIntegrations().stream()
            .filter(r -> "eligibility".equals(r.getIntegrationId()))
            .findFirst().orElseThrow();

        assertThat(row.isStub()).isTrue();
        assertThat(row.getRolledUpStatus()).isEqualTo(IntegrationHealthStatus.NO_HISTORY);
        assertThat(service.isListed("eligibility")).isTrue();
        assertThat(service.getIntegration("eligibility").isStub()).isTrue();
        assertThat(service.configurationCheck("eligibility")).get()
            .satisfies(probe -> {
                assertThat(probe.ok()).isFalse();
                assertThat(probe.message())
                    .isEqualTo(com.example.hms.service.integration.health.IntegrationDiagnosticText.NOT_CONNECTED);
            });
    }

    @Test
    @DisplayName("a provider that is not a simulation is a connected insurer: the row is no longer a stub")
    void aRealProviderIsNotAStub() {
        EligibilityProvider insurer = new EligibilityProvider() {
            @Override public boolean supports(com.example.hms.enums.EligibilityScheme scheme) { return true; }
            @Override public com.example.hms.service.integration.eligibility.EligibilityProviderResult checkCoverage(
                    com.example.hms.service.integration.eligibility.EligibilityProviderRequest r) {
                throw new IllegalStateException("must not call");
            }
            @Override public com.example.hms.service.integration.eligibility.EligibilityProviderResult requestPriorAuth(
                    com.example.hms.service.integration.eligibility.EligibilityProviderRequest r) {
                throw new IllegalStateException("must not call");
            }
        };
        service = new SuperAdminIntegrationHealthServiceImpl(
            List.of(ehrAdapter), List.of(insurer, new StubEligibilityProvider()), repository, mapper,
            actionService, TestMessageSources.bundles());

        assertThat(service.getIntegration("eligibility").isStub()).isFalse();
        assertThat(service.configurationCheck("eligibility")).get()
            .satisfies(probe -> assertThat(probe.ok()).isTrue());
    }

    @Test
    @DisplayName("QA D4702 (r82): a stored failure that only said « not configured » is not counted as failing")
    void aStoredConfigurationStateFailureIsNotFailing() {
        IntegrationHealthSnapshot stored = snapshot("ehr", organizationA, IntegrationHealthStatus.FAILING, 0, 4);
        stored.setLastErrorMessage(com.example.hms.service.integration.health.IntegrationDiagnosticText.NOT_CONNECTED);
        snapshots.add(stored);

        IntegrationHealthSummaryDTO summary = service.getInventory();

        IntegrationHealthRowDTO ehrRow = summary.getIntegrations().stream()
            .filter(r -> "ehr".equals(r.getIntegrationId()))
            .findFirst().orElseThrow();
        assertThat(ehrRow.getRolledUpStatus()).isEqualTo(IntegrationHealthStatus.NO_HISTORY);
        assertThat(ehrRow.getOrganizations().get(0).getStatus()).isEqualTo(IntegrationHealthStatus.NO_HISTORY);
        assertThat(summary.getFailingCount()).isZero();
    }

    @Test
    @DisplayName("getIntegration returns one row with snapshot history; unknown id throws 404")
    void getIntegrationDrillDown() {
        snapshots.add(snapshot("eligibility", organizationA,
            IntegrationHealthStatus.HEALTHY, 7, 0));

        IntegrationHealthRowDTO row = service.getIntegration("eligibility");

        assertThat(row.getIntegrationId()).isEqualTo("eligibility");
        assertThat(row.getOrganizations()).hasSize(1);
        assertThat(row.getOrganizations().get(0).getOrganizationName())
            .isEqualTo("Korle Bu Polyclinic Group");

        assertThatThrownBy(() -> service.getIntegration("does-not-exist"))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("QA D874: the eligibility row is described in the caller's language, with no class name")
    void eligibilityRowIsLocalized() {
        org.springframework.context.i18n.LocaleContextHolder.setLocale(Locale.FRENCH);
        try {
            IntegrationHealthRowDTO row = service.getIntegration("eligibility");
            assertThat(row.getDisplayName()).isEqualTo("Éligibilité à l’assurance et accord préalable");
            assertThat(row.getProvider()).isEqualTo("Connecteur assureur")
                .doesNotContain("Stub").doesNotContain("Provider");
            assertThat(row.getCapabilities())
                .containsExactly("Vérification de la couverture", "Demande d’accord préalable");
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    @DisplayName("QA D851: every listed integration is known to isListed; an unlisted id is not")
    void isListedCoversEveryInventoryRow() {
        for (IntegrationHealthRowDTO row : service.getInventory().getIntegrations()) {
            assertThat(service.isListed(row.getIntegrationId())).as(row.getIntegrationId()).isTrue();
        }
        assertThat(service.isListed("does-not-exist")).isFalse();
        assertThat(service.isListed(null)).isFalse();
    }

    @Test
    @DisplayName("QA D4300: every listed integration can be tested; a re-sync only where one is registered")
    void rowsCarryActionSupport() {
        for (IntegrationHealthRowDTO row : service.getInventory().getIntegrations()) {
            assertThat(row.isProbeSupported()).as(row.getIntegrationId()).isTrue();
            assertThat(row.isResyncSupported()).as(row.getIntegrationId()).isFalse();
        }
    }

    private IntegrationHealthSnapshot snapshot(String integrationId,
                                               Organization org,
                                               IntegrationHealthStatus status,
                                               int successes,
                                               int failures) {
        return IntegrationHealthSnapshot.builder()
            .integrationId(integrationId)
            .organization(org)
            .lastStatus(status)
            .successCount24h(successes)
            .failureCount24h(failures)
            .lastSuccessAt(successes > 0 ? LocalDateTime.now() : null)
            .lastFailureAt(failures > 0 ? LocalDateTime.now() : null)
            .build();
    }

    /**
     * Minimal adapter that returns a deterministic descriptor — keeps the test
     * isolated from {@link com.example.hms.service.platform.discovery.adapter.AbstractToggleableIntegrationAdapter}
     * and its config-properties wiring.
     */
    private static final class FakeAdapter implements PlatformIntegrationAdapter {
        private final String id;
        private final PlatformServiceType type;
        private final String displayName;

        FakeAdapter(String id, PlatformServiceType type, String displayName) {
            this.id = id;
            this.type = type;
            this.displayName = displayName;
        }

        @Override public PlatformServiceType getServiceType() { return type; }

        @Override public IntegrationDescriptor describe(Locale locale) {
            return IntegrationDescriptor.builder()
                .id(id)
                .serviceType(type)
                .displayName(displayName)
                .provider("test")
                .enabled(true)
                .capabilities(List.of("test cap"))
                .build();
        }
    }

    @org.junit.jupiter.api.Test
    void elapsedDayFollowsTheRecorderClock() {
        var zone = java.time.ZoneId.of("Europe/Paris");
        var start = java.time.LocalDateTime.of(2026, 3, 28, 12, 0);
        var sample = IntegrationHealthSnapshot.builder().countsWindowStartedAt(start)
            .successCount24h(5).failureCount24h(3).build();
        var clock = java.time.Clock.fixed(start.plusDays(1).atZone(zone).toInstant(), zone);
        var before = new IntegrationHealthSnapshotMapper(clock).toDto(sample);
        org.assertj.core.api.Assertions.assertThat(before.getFailureCount24h()).isEqualTo(3);
        var after = new IntegrationHealthSnapshotMapper(java.time.Clock.offset(clock, java.time.Duration.ofHours(1)))
            .toDto(sample);
        org.assertj.core.api.Assertions.assertThat(after.getSuccessCount24h()).isZero();
    }

    @org.junit.jupiter.api.Test
    void expiredCountsAreZeroWithoutAnotherMessage() {
        var sample = IntegrationHealthSnapshot.builder().countsWindowStartedAt(java.time.LocalDateTime.now().minusDays(2))
            .successCount24h(5).failureCount24h(3).build();
        var row = new IntegrationHealthSnapshotMapper().toDto(sample);
        org.assertj.core.api.Assertions.assertThat(row.getSuccessCount24h()).isZero();
        org.assertj.core.api.Assertions.assertThat(row.getFailureCount24h()).isZero();
    }
}
