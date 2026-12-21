package com.example.hms.architecture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class PlatformAuditGuardTest {
    private static final Path SOURCE = Path.of("src/main/java/com/example/hms");

    @Test
    void platformMutationsNameTheActionAndBusinessTarget() throws IOException {
        var plans = source("service/impl/SubscriptionServiceImpl");
        var senders = source("service/platform/impl/MllpAllowedSenderServiceImpl");
        var lifecycle = source("service/impl/HospitalLifecycleServiceImpl");
        for (String source : List.of(plans, senders, lifecycle, source("service/impl/OrganizationRegionServiceImpl"),
                source("controller/SuperAdminSubscriptionController"), source("controller/MllpAllowedSenderController"))) {
            assertThat(source).doesNotContain("AuditEventType.CREATE", "AuditEventType.UPDATE", "AuditEventType.DELETE",
                "getRequestURI(", "getServletPath(", "POST /", "DELETE /", "PUT /", "PATCH /");
        }
        assertThat(plans).contains("PLAN_CREATED", "PLAN_UPDATED", "PLAN_DEACTIVATED", "PLAN_REACTIVATED",
            "PLAN_ASSIGNED", "SUBSCRIPTION_UPDATED", "SUBSCRIPTION_ENDED", "organization.getName()");
        assertThat(senders).contains("HL7_SENDER_ADDED", "HL7_SENDER_UPDATED", "HL7_SENDER_DEACTIVATED",
            "sender.getSendingApplication()", "sender.getSendingFacility()");
        assertThat(lifecycle).contains("PROVIDER_SUSPENDED", "PROVIDER_RESTORED", "hospital.getName()");
        assertThat(source("security/audit/WriteAuditInterceptor")).contains("PlatformAudit.target(request)",
            ".resourceName(target)", "Platform target: ");
    }

    private static String source(String path) throws IOException {
        return Files.readString(SOURCE.resolve(path + ".java"));
    }
}
