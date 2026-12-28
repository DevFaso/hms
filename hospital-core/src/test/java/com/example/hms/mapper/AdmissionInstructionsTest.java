package com.example.hms.mapper;

import com.example.hms.model.Admission;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AdmissionInstructionsTest {
    @Test
    void clinicianCanReadInstructions() {
        var admission = new Admission();
        admission.setCustomOrders(List.of(Map.of("sourceOrderSetId", "example", "type", "DIET")));
        var context = org.springframework.security.core.context.SecurityContextHolder.getContext();
        var prior = context.getAuthentication();
        try {
            context.setAuthentication(new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                "clinician", null, List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_DOCTOR"))));
            assertThat(AdmissionMapper.visibleOrders(admission)).isEqualTo(admission.getCustomOrders());
        } finally {
            context.setAuthentication(prior);
        }
    }

    @Test
    void keepsPriorEntriesAndOmitsClinicalInstructionsWithoutClinicalAccess() {
        var admission = new Admission();
        admission.setCustomOrders(List.of(Map.of("existing", true), Map.of("sourceOrderSetId", "example")));
        assertThat(AdmissionMapper.visibleOrders(admission)).hasSize(1);
        assertThat(AdmissionMapper.visibleOrders(admission).get(0)).containsEntry("existing", true);
        assertThat(admission.getCustomOrders()).hasSize(2);
    }
}
