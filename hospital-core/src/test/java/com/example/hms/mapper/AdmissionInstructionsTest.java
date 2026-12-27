package com.example.hms.mapper;

import com.example.hms.model.Admission;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AdmissionInstructionsTest {
    @Test
    void keepsPriorEntriesAndOmitsClinicalInstructionsWithoutClinicalAccess() {
        var admission = new Admission();
        admission.setCustomOrders(List.of(Map.of("existing", true), Map.of("sourceOrderSetId", "example")));
        assertThat(AdmissionMapper.visibleOrders(admission)).hasSize(1);
        assertThat(AdmissionMapper.visibleOrders(admission).get(0)).containsEntry("existing", true);
        assertThat(admission.getCustomOrders()).hasSize(2);
    }
}
