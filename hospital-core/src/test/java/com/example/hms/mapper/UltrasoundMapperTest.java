package com.example.hms.mapper;

import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.UltrasoundOrder;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UltrasoundMapperTest {
    @Test
    void usesOnlyTheOrderingHospitalsNumber() {
        Hospital site = new Hospital();
        site.setId(UUID.randomUUID());
        Patient patient = mock(Patient.class);
        when(patient.getId()).thenReturn(UUID.randomUUID());
        var order = UltrasoundOrder.builder().hospital(site).patient(patient).build();
        var mapper = new UltrasoundMapper();
        assertThat(mapper.toOrderResponseDTO(order).getPatientMrn()).isNull();
        when(patient.getMrnForHospital(site.getId())).thenReturn("A1");
        assertThat(mapper.toOrderResponseDTO(order).getPatientMrn()).isEqualTo("A1");
    }
}
