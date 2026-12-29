package com.example.hms.mapper;

import com.example.hms.service.integration.health.IntegrationDiagnosticText;
import org.springframework.context.i18n.LocaleContextHolder;
import com.example.hms.enums.integration.IntegrationHealthStatus;
import com.example.hms.model.Organization;
import com.example.hms.model.integration.IntegrationHealthSnapshot;
import com.example.hms.payload.dto.superadmin.IntegrationHealthOrgEntryDTO;
import org.springframework.stereotype.Component;

@Component
public class IntegrationHealthSnapshotMapper {

    private final java.time.Clock clock;

    public IntegrationHealthSnapshotMapper() {
        this(java.time.Clock.systemDefaultZone());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public IntegrationHealthSnapshotMapper(java.time.Clock clock) {
        this.clock = clock;
    }


    public IntegrationHealthOrgEntryDTO toDto(IntegrationHealthSnapshot snapshot) {
        if (snapshot == null) {
            return null;
        }
        var start = snapshot.getCountsWindowStartedAt();
        boolean expired = start != null && com.example.hms.service.integration.health.IntegrationHealthRecorder
            .expired(start, java.time.LocalDateTime.now(clock), clock.getZone());
        Organization org = snapshot.getOrganization();
        return IntegrationHealthOrgEntryDTO.builder()
            .organizationId(org == null ? null : org.getId())
            .organizationName(org == null ? null : org.getName())
            .status(snapshot.getLastStatus() == null
                ? IntegrationHealthStatus.NO_HISTORY
                : snapshot.getLastStatus())
            .lastSuccessAt(snapshot.getLastSuccessAt())
            .lastFailureAt(snapshot.getLastFailureAt())
            // QA D4303: read in the caller's language, never as stored.
            .lastErrorMessage(IntegrationDiagnosticText.localize(
                snapshot.getLastErrorMessage(), LocaleContextHolder.getLocale()))
            .successCount24h(expired || snapshot.getSuccessCount24h() == null ? 0 : snapshot.getSuccessCount24h())
            .failureCount24h(expired || snapshot.getFailureCount24h() == null ? 0 : snapshot.getFailureCount24h())
            .updatedAt(snapshot.getUpdatedAt())
            .build();
    }
}
