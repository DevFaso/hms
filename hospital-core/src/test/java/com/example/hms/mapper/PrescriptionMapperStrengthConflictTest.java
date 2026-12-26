package com.example.hms.mapper;

import com.example.hms.model.Hospital;
import com.example.hms.model.Prescription;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.payload.dto.PrescriptionResponseDTO;
import com.example.hms.repository.MedicationCatalogItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Owner decision 2026-12-24: every reader of an order (the prescriber, the verifying pharmacist) is told when
 * its name states another strength than its catalogue item, with both strengths. The catalogue is read once for
 * the page.
 */
class PrescriptionMapperStrengthConflictTest {

    private MedicationCatalogItemRepository catalog;
    private PrescriptionMapper mapper;
    private MedicationCatalogItem tablet;
    private UUID hospitalId;

    @BeforeEach
    void setUp() {
        catalog = mock(MedicationCatalogItemRepository.class);
        mapper = new PrescriptionMapper();
        mapper.setCatalogRepository(catalog);
        tablet = new MedicationCatalogItem();
        tablet.setId(UUID.randomUUID());
        tablet.setNameFr("Paracétamol");
        tablet.setGenericName("Paracetamol");
        tablet.setStrength("500");
        tablet.setStrengthUnit("mg");
        hospitalId = UUID.randomUUID();
        when(catalog.findByHospital_IdAndIdIn(org.mockito.ArgumentMatchers.eq(hospitalId),
            org.mockito.ArgumentMatchers.anyCollection())).thenReturn(List.of(tablet));
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
    }

    @org.junit.jupiter.api.AfterEach
    void resetLocale() {
        org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
    }

    private Prescription order(String name, UUID item) {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        Prescription p = new Prescription();
        p.setId(UUID.randomUUID());
        p.setHospital(hospital);
        p.setMedicationName(name);
        p.setMedicationCatalogItemId(item);
        return p;
    }

    @Test
    void aNameAtAnotherStrengthThanItsItemCarriesBothStrengths() {
        PrescriptionResponseDTO dto = mapper.toResponseDTO(order("Paracétamol 1 g", tablet.getId()));

        assertThat(dto.getStrengthInName()).isEqualTo("1000 mg");
        assertThat(dto.getStrengthOfCatalogItem()).isEqualTo("500 mg");
    }

    @Test
    void aNameThatAgreesOrStatesNoStrengthCarriesNothing() {
        assertThat(mapper.toResponseDTO(order("Paracétamol 500 mg", tablet.getId())).getStrengthInName()).isNull();
        assertThat(mapper.toResponseDTO(order("Paracétamol 0,5 g", tablet.getId())).getStrengthOfCatalogItem()).isNull();
        assertThat(mapper.toResponseDTO(order("Paracétamol 1 g", null)).getStrengthInName()).isNull();
    }

    @Test
    void aNameWithoutADigitNeverReadsTheCatalogue() {
        assertThat(mapper.toResponseDTO(order("Paracétamol", tablet.getId())).getStrengthInName()).isNull();

        verify(catalog, never()).findByHospital_IdAndIdIn(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyCollection());
    }

    @Test
    void aPageReadsTheCatalogueOnce() {
        List<PrescriptionResponseDTO> page = mapper.toResponseDTOs(List.of(
            order("Paracétamol 1 g", tablet.getId()), order("Paracétamol 500 mg", tablet.getId()),
            order("Paracétamol 250 mg", tablet.getId())));

        assertThat(page).extracting(PrescriptionResponseDTO::getStrengthInName).containsExactly("1000 mg", null, "250 mg");
        verify(catalog, times(1)).findByHospital_IdAndIdIn(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyCollection());
        verify(catalog, never()).findAllById(anyIterable());
    }

    /** Review: a legacy order identified by its formulary code is warned about as the pharmacy's gate refuses it. */
    @Test
    void anOrderIdentifiedByItsCodeAloneCarriesBothStrengths() {
        tablet.setCode("PARA500");
        when(catalog.findByHospitalIdAndCodeIn(org.mockito.ArgumentMatchers.eq(hospitalId),
            org.mockito.ArgumentMatchers.anyCollection())).thenReturn(List.of(tablet));
        Prescription coded = order("Paracétamol 1 g", null);
        coded.setMedicationCode(" PARA500 ");
        Prescription codedAndAgreeing = order("Paracétamol 500 mg", null);
        codedAndAgreeing.setMedicationCode("PARA500");
        Prescription unknownCode = order("Paracétamol 1 g", null);
        unknownCode.setMedicationCode("RXNORM-161");

        List<PrescriptionResponseDTO> page = mapper.toResponseDTOs(List.of(coded, codedAndAgreeing, unknownCode));

        assertThat(page).extracting(PrescriptionResponseDTO::getStrengthInName).containsExactly("1000 mg", null, null);
        assertThat(page.get(0).getStrengthOfCatalogItem()).isEqualTo("500 mg");
        // The link is not invented: the row still says it has none.
        assertThat(page.get(0).getMedicationCatalogItemId()).isNull();
        verify(catalog, times(1)).findByHospitalIdAndCodeIn(org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.anyCollection());
    }

    /** Review: the item is read at the order's hospital only; another hospital's item under the same id is not it. */
    @Test
    void theItemIsReadAtTheOrdersOwnHospital() {
        Prescription elsewhere = order("Paracétamol 1 g", tablet.getId());
        elsewhere.getHospital().setId(UUID.randomUUID());

        assertThat(mapper.toResponseDTO(elsewhere).getStrengthInName()).isNull();
        verify(catalog, never()).findAllById(anyIterable());
    }
}
