package com.example.hms.service.impl;

import com.example.hms.enums.OrganizationType;
import com.example.hms.enums.platform.PlatformServiceStatus;
import com.example.hms.enums.platform.PlatformServiceType;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.Organization;
import com.example.hms.model.platform.OrganizationPlatformService;
import com.example.hms.payload.dto.superadmin.SuperAdminPlatformRegistrySummaryDTO;
import com.example.hms.payload.dto.superadmin.SuperAdminPlatformRegistrySummaryDTO.AutomationTaskDTO;
import com.example.hms.payload.dto.superadmin.SuperAdminPlatformRegistrySummaryDTO.ModuleCardDTO;
import com.example.hms.repository.NotificationRepository;
import com.example.hms.repository.platform.DepartmentPlatformServiceLinkRepository;
import com.example.hms.repository.platform.HospitalPlatformServiceLinkRepository;
import com.example.hms.repository.platform.OrganizationPlatformServiceRepository;
import com.example.hms.utility.MessageUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SuperAdminPlatformRegistryServiceImplTest {

    @Mock
    private OrganizationPlatformServiceRepository organizationPlatformServiceRepository;
    @Mock
    private HospitalPlatformServiceLinkRepository hospitalPlatformServiceLinkRepository;
    @Mock
    private DepartmentPlatformServiceLinkRepository departmentPlatformServiceLinkRepository;
    @Mock
    private NotificationRepository notificationRepository;

    @Spy private MessageSource messageSource = TestMessageSources.bundles();

    @InjectMocks
    private SuperAdminPlatformRegistryServiceImpl service;

    private Organization organization;

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @BeforeEach
    void setUp() {
        // Dashboard copy follows the request locale; pin English for the
        // literal assertions below.
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        organization = Organization.builder()
            .name("Northbridge Health")
            .code("NBH")
            .type(OrganizationType.HOSPITAL_CHAIN)
            .build();
        organization.setId(UUID.randomUUID());
    }

    private OrganizationPlatformService service(PlatformServiceType type, PlatformServiceStatus status, boolean managed) {
        return OrganizationPlatformService.builder()
            .organization(organization)
            .serviceType(type)
            .status(status)
            .managedByPlatform(managed)
            .build();
    }

    private void stubSummaryCounts() {
        when(hospitalPlatformServiceLinkRepository.countByEnabledFalse()).thenReturn(3L);
        when(departmentPlatformServiceLinkRepository.countByEnabledFalse()).thenReturn(2L);
        when(notificationRepository.countByReadFalse()).thenReturn(7L);
        when(notificationRepository.countByReadFalseAndCreatedAtBefore(any(LocalDateTime.class))).thenReturn(2L);
    }

    @Test
    @DisplayName("summary: honest labels, no fabricated last run (D8)")
    void getRegistrySummaryAggregatesMetrics() {
        when(organizationPlatformServiceRepository.findAll()).thenReturn(List.of(
            service(PlatformServiceType.EHR, PlatformServiceStatus.ACTIVE, true),
            service(PlatformServiceType.LIMS, PlatformServiceStatus.PENDING, false),
            service(PlatformServiceType.INVENTORY, PlatformServiceStatus.ACTIVE, true)));
        stubSummaryCounts();

        SuperAdminPlatformRegistrySummaryDTO summary = service.getRegistrySummary();

        assertThat(summary.getAutomationTasks()).extracting(AutomationTaskDTO::getId)
            .containsExactly("unread-notifications", "disabled-links");
        AutomationTaskDTO unread = summary.getAutomationTasks().get(0);
        assertThat(unread.getTitle()).isEqualTo("Unread notifications");
        assertThat(unread.getMetricValue()).isEqualTo("7 unread (2 older than 4 hours)");
        AutomationTaskDTO disabled = summary.getAutomationTasks().get(1);
        assertThat(disabled.getTitle()).isEqualTo("Disabled service links");
        assertThat(disabled.getMetricValue()).isEqualTo("5 disabled");

        assertThat(summary.getActions().getTotalIntegrations()).isEqualTo(3);
        assertThat(summary.getActions().getPendingIntegrations()).isEqualTo(1);
        assertThat(summary.getActions().getDisabledLinks()).isEqualTo(5);
    }

    @Test
    @DisplayName("module cards partition the service types and count what their titles say (D8)")
    void moduleCardsMatchTheirLabels() {
        when(organizationPlatformServiceRepository.findAll()).thenReturn(List.of(
            service(PlatformServiceType.EHR, PlatformServiceStatus.ACTIVE, true),
            service(PlatformServiceType.LIMS, PlatformServiceStatus.PENDING, false),
            service(PlatformServiceType.PEDIATRIC_MESSAGING, PlatformServiceStatus.ACTIVE, false),
            // ANALYTICS used to be counted as a communication provider and
            // INVENTORY as a terminology pack.
            service(PlatformServiceType.ANALYTICS, PlatformServiceStatus.ACTIVE, true),
            service(PlatformServiceType.INVENTORY, PlatformServiceStatus.PENDING, true)));
        stubSummaryCounts();

        List<ModuleCardDTO> modules = service.getRegistrySummary().getModules();

        assertThat(modules).extracting(ModuleCardDTO::getTitle)
            .containsExactly("Clinical modules", "Communication providers", "Operations");
        assertThat(modules.get(0).getActiveIntegrations()).isEqualTo(1);
        assertThat(modules.get(0).getPendingIntegrations()).isEqualTo(1);
        assertThat(modules.get(1).getActiveIntegrations()).isEqualTo(1);
        assertThat(modules.get(1).getPendingIntegrations()).isZero();
        assertThat(modules.get(2).getActiveIntegrations()).isEqualTo(1);
        assertThat(modules.get(2).getPendingIntegrations()).isEqualTo(1);
        assertThat(modules.get(2).getManagedIntegrations()).isEqualTo(2);
        long counted = modules.stream()
            .mapToLong(m -> m.getActiveIntegrations() + m.getPendingIntegrations())
            .sum();
        assertThat(counted).as("every service is counted exactly once").isEqualTo(5);
    }

    @Test
    @DisplayName("summary copy follows the request locale")
    void summaryIsLocalized() {
        LocaleContextHolder.setLocale(Locale.FRENCH);
        when(organizationPlatformServiceRepository.findAll()).thenReturn(List.of());
        stubSummaryCounts();

        SuperAdminPlatformRegistrySummaryDTO summary = service.getRegistrySummary();

        assertThat(summary.getAutomationTasks().get(0).getTitle()).isEqualTo("Notifications non lues");
        assertThat(summary.getModules().get(2).getTitle()).isEqualTo("Opérations");
    }

    @Test
    void snapshotWrapsTheSummary() {
        when(organizationPlatformServiceRepository.findAll()).thenReturn(List.of());
        stubSummaryCounts();

        var snapshot = service.getRegistrySnapshot();

        assertThat(snapshot.getGeneratedAt()).isNotNull();
        assertThat(snapshot.getSummary().getActions().getDisabledLinks()).isEqualTo(5);
    }
}
