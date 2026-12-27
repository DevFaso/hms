package com.example.hms.service.impl;

import com.example.hms.enums.platform.PlatformServiceStatus;
import com.example.hms.enums.platform.PlatformServiceType;
import com.example.hms.model.platform.OrganizationPlatformService;
import com.example.hms.payload.dto.superadmin.PlatformRegistrySnapshotDTO;
import com.example.hms.payload.dto.superadmin.SuperAdminPlatformRegistrySummaryDTO;
import com.example.hms.payload.dto.superadmin.SuperAdminPlatformRegistrySummaryDTO.ActionPanelDTO;
import com.example.hms.payload.dto.superadmin.SuperAdminPlatformRegistrySummaryDTO.AutomationStatus;
import com.example.hms.payload.dto.superadmin.SuperAdminPlatformRegistrySummaryDTO.AutomationTaskDTO;
import com.example.hms.payload.dto.superadmin.SuperAdminPlatformRegistrySummaryDTO.ModuleCardDTO;
import com.example.hms.repository.NotificationRepository;
import com.example.hms.repository.platform.DepartmentPlatformServiceLinkRepository;
import com.example.hms.repository.platform.HospitalPlatformServiceLinkRepository;
import com.example.hms.repository.platform.OrganizationPlatformServiceRepository;
import com.example.hms.service.SuperAdminPlatformRegistryService;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Service
@RequiredArgsConstructor
@Transactional
public class SuperAdminPlatformRegistryServiceImpl implements SuperAdminPlatformRegistryService {

    /*
     * D8 — the module cards partition the service types, so every service is
     * counted in exactly one card and each card counts what its title says.
     * Before, "Communications" counted ANALYTICS and "Terminology packs"
     * counted INVENTORY (there is no terminology service type at all); the
     * third card is now named for what it holds.
     */
    private static final Set<PlatformServiceType> CLINICAL_TYPES = EnumSet.of(
        PlatformServiceType.EHR,
        PlatformServiceType.LIMS,
        PlatformServiceType.ORTHO_IMAGING,
        PlatformServiceType.REMOTE_MONITORING,
        PlatformServiceType.RESP_TELEMED,
        PlatformServiceType.CLINICAL_ANALYTICS);
    private static final Set<PlatformServiceType> COMMUNICATION_TYPES = EnumSet.of(
        PlatformServiceType.PEDIATRIC_MESSAGING);
    private static final Set<PlatformServiceType> OPERATIONS_TYPES = EnumSet.of(
        PlatformServiceType.BILLING,
        PlatformServiceType.INVENTORY,
        PlatformServiceType.ANALYTICS);

    /** "Now" for the stale-notification cut-off and the snapshot stamp: the server's local time. */
    private static final ZoneId SERVER_ZONE = ZoneId.systemDefault();

    private final OrganizationPlatformServiceRepository organizationPlatformServiceRepository;
    private final HospitalPlatformServiceLinkRepository hospitalPlatformServiceLinkRepository;
    private final DepartmentPlatformServiceLinkRepository departmentPlatformServiceLinkRepository;
    private final NotificationRepository notificationRepository;
    private final MessageSource messageSource;

    @Override
    @Transactional(Transactional.TxType.SUPPORTS)
    public SuperAdminPlatformRegistrySummaryDTO getRegistrySummary() {
        List<OrganizationPlatformService> services = organizationPlatformServiceRepository.findAll();
        long disabledHospitalLinks = hospitalPlatformServiceLinkRepository.countByEnabledFalse();
        long disabledDepartmentLinks = departmentPlatformServiceLinkRepository.countByEnabledFalse();
        long disabledLinks = disabledHospitalLinks + disabledDepartmentLinks;

        LocalDateTime now = LocalDateTime.now(SERVER_ZONE);
        long unreadNotifications = notificationRepository.countByReadFalse();
        long staleNotifications = notificationRepository.countByReadFalseAndCreatedAtBefore(now.minusHours(4));

        // Every string below is read by the super-admin who requested the
        // summary, so the request locale applies.
        Locale locale = LocaleContextHolder.getLocale();

        ModuleCardDTO clinical = buildModule("platform.module.clinical", services, CLINICAL_TYPES, locale);
        ModuleCardDTO communications = buildModule("platform.module.communications", services, COMMUNICATION_TYPES, locale);
        ModuleCardDTO operations = buildModule("platform.module.operations", services, OPERATIONS_TYPES, locale);

        // D8: each task reports a metric this system really holds, under a
        // name that says what it is. None of them is a job that runs, so none
        // carries a "last run" time (the old values were now-5min / now-12min).
        List<AutomationTaskDTO> automation = List.of(
            buildAutomationTask(new AutomationTaskInput(
                "unread-notifications",
                text("platform.automation.unreadNotifications.title", locale),
                text("platform.automation.unreadNotifications.description", locale),
                unreadNotifications,
                staleNotifications,
                Thresholds.of(10, 30),
                text("platform.automation.unreadNotifications.metricLabel", locale),
                text("platform.automation.unreadNotifications.metricValue", locale,
                    unreadNotifications, staleNotifications),
                text(unreadNotifications > 30
                    ? "platform.automation.unreadNotifications.nextAction.critical"
                    : "platform.automation.unreadNotifications.nextAction.normal", locale)
            ), locale),
            buildAutomationTask(new AutomationTaskInput(
                "disabled-links",
                text("platform.automation.disabledLinks.title", locale),
                text("platform.automation.disabledLinks.description", locale),
                disabledLinks,
                disabledLinks,
                Thresholds.of(5, 15),
                text("platform.automation.disabledLinks.metricLabel", locale),
                text("platform.automation.disabledLinks.metricValue", locale, disabledLinks),
                text(disabledLinks > 15
                    ? "platform.automation.disabledLinks.nextAction.critical"
                    : "platform.automation.disabledLinks.nextAction.normal", locale)
            ), locale)
        );

        ActionPanelDTO actions = ActionPanelDTO.builder()
            .totalIntegrations(services.size())
            .pendingIntegrations(services.stream().filter(s -> s.getStatus() == PlatformServiceStatus.PENDING).count())
            .disabledLinks(disabledLinks)
            .build();

        return SuperAdminPlatformRegistrySummaryDTO.builder()
            .modules(List.of(clinical, communications, operations))
            .automationTasks(automation)
            .actions(actions)
            .build();
    }

    @Override
    @Transactional(Transactional.TxType.SUPPORTS)
    public PlatformRegistrySnapshotDTO getRegistrySnapshot() {
        return PlatformRegistrySnapshotDTO.builder()
            .generatedAt(LocalDateTime.now(SERVER_ZONE))
            .summary(getRegistrySummary())
            .build();
    }

    private String text(String key, Locale locale, Object... args) {
        return messageSource.getMessage(key, args, locale);
    }

    /**
     * @param moduleKey message-key prefix; {@code .title} and
     *                  {@code .description} are resolved under it
     */
    private ModuleCardDTO buildModule(String moduleKey, List<OrganizationPlatformService> services,
                                      Set<PlatformServiceType> types, Locale locale) {
        List<OrganizationPlatformService> scoped = services.stream()
            .filter(service -> types.contains(service.getServiceType()))
            .toList();
        long active = scoped.stream().filter(service -> service.getStatus() == PlatformServiceStatus.ACTIVE).count();
        long pending = scoped.stream().filter(service -> service.getStatus() == PlatformServiceStatus.PENDING).count();
        long managed = scoped.stream().filter(OrganizationPlatformService::isManagedByPlatform).count();

        return ModuleCardDTO.builder()
            .title(text(moduleKey + ".title", locale))
            .description(text(moduleKey + ".description", locale))
            .meta(text("platform.module.meta.counts", locale,
                String.valueOf(active), String.valueOf(pending), String.valueOf(managed)))
            .activeIntegrations(active)
            .pendingIntegrations(pending)
            .managedIntegrations(managed)
            .build();
    }

    private AutomationTaskDTO buildAutomationTask(AutomationTaskInput input, Locale locale) {
        AutomationStatus status = evaluateStatus(input.metric(), input.secondaryMetric(), input.thresholds());
        return AutomationTaskDTO.builder()
            .id(input.id())
            .title(input.title())
            .description(input.description())
            .status(status)
            .statusLabel(toStatusLabel(status, locale))
            .metricLabel(input.metricLabel())
            .metricValue(input.metricValue())
            .nextAction(input.nextAction())
            .build();
    }

    private AutomationStatus evaluateStatus(long metric, long secondaryMetric, Thresholds thresholds) {
        long effective = Math.max(metric, secondaryMetric);
        if (effective >= thresholds.critical) {
            return AutomationStatus.BLOCKED;
        }
        if (effective >= thresholds.warning) {
            return AutomationStatus.AT_RISK;
        }
        return AutomationStatus.ON_TRACK;
    }

    private String toStatusLabel(AutomationStatus status, Locale locale) {
        return text("platform.automation.status." + status.name(), locale);
    }

    private record Thresholds(long warning, long critical) {
        static Thresholds of(long warning, long critical) {
            return new Thresholds(warning, critical);
        }
    }

    private record AutomationTaskInput(
        String id,
        String title,
        String description,
        long metric,
        long secondaryMetric,
        Thresholds thresholds,
        String metricLabel,
        String metricValue,
        String nextAction
    ) {}
}
