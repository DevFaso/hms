package com.example.hms.mapper;

import com.example.hms.model.Hospital;
import com.example.hms.model.Prescription;
import com.example.hms.payload.dto.PrescriptionResponseDTO;
import com.example.hms.repository.MedicationCatalogItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA R101-02: every reader of an order (the signer, the verifying pharmacist, the chart) is told when its
 * route is not one the catalogue product's form can be given by.
 */
class PrescriptionMapperRouteFormTest {

    private final UUID injectable = UUID.randomUUID();
    private final UUID tablet = UUID.randomUUID();
    private MedicationCatalogItemRepository catalog;
    private PrescriptionMapper mapper;

    @BeforeEach
    void setUp() {
        catalog = mock(MedicationCatalogItemRepository.class);
        mapper = new PrescriptionMapper();
        mapper.setCatalogRepository(catalog);
        List<Object[]> forms = new ArrayList<>();
        forms.add(new Object[] {injectable, "INJECTION"});
        forms.add(new Object[] {tablet, "TABLET"});
        when(catalog.findFormsByIdIn(anyCollection())).thenReturn(forms);
    }

    private static Prescription order(UUID item, String route) {
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        Prescription p = new Prescription();
        p.setId(UUID.randomUUID());
        p.setHospital(hospital);
        p.setMedicationName("Morphine 10 mg/mL");
        p.setMedicationCatalogItemId(item);
        p.setRoute(route);
        return p;
    }

    @Test
    void anInjectableOrderedByMouthIsFlaggedWithItsForm() {
        PrescriptionResponseDTO dto = mapper.toResponseDTO(order(injectable, "PO"));

        assertThat(dto.isRouteFormMismatch()).isTrue();
        assertThat(dto.getMedicationForm()).isEqualTo("INJECTION");
        assertThat(dto.getRoute()).isEqualTo("PO");
    }

    @Test
    void aRouteThatFitsIsNotFlagged() {
        assertThat(mapper.toResponseDTO(order(injectable, "IV")).isRouteFormMismatch()).isFalse();
        assertThat(mapper.toResponseDTO(order(tablet, "PO")).isRouteFormMismatch()).isFalse();
    }

    @Test
    void aFreeTextOrderIsNotJudgedAndReadsNoCatalogue() {
        PrescriptionResponseDTO dto = mapper.toResponseDTO(order(null, "PO"));

        assertThat(dto.isRouteFormMismatch()).isFalse();
        assertThat(dto.getMedicationForm()).isNull();
        verify(catalog, never()).findFormsByIdIn(anyCollection());
    }

    @Test
    void aPageReadsTheFormsInOneStatement() {
        List<PrescriptionResponseDTO> page = mapper.toResponseDTOs(List.of(
            order(injectable, "PO"), order(injectable, "IM"), order(tablet, "IV"), order(null, "PO")));

        assertThat(page).extracting(PrescriptionResponseDTO::isRouteFormMismatch)
            .containsExactly(true, false, true, false);
        verify(catalog, times(1)).findFormsByIdIn(anyCollection());
    }
}
