package com.example.hms.service.support;

import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.payload.dto.medication.DrugInteractionDTO;
import com.example.hms.repository.MedicationCatalogItemRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;

import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class DrugInteractionNamesTest {
    private final MedicationCatalogItemRepository catalogue = mock(MedicationCatalogItemRepository.class);
    private final DrugInteractionNames names = new DrugInteractionNames(catalogue);

    @AfterEach void resetLocale() { LocaleContextHolder.resetLocaleContext(); }

    @Test
    void namesComeFromTheNationalFrenchCatalogueAndOneBatchServesTheWholeList() {
        LocaleContextHolder.setLocale(Locale.FRENCH);
        var row = DrugInteractionDTO.builder().drug1Code("161").drug1Name("acetaminophen")
            .drug2Code("11289").drug2Name("warfarin").build();
        var paracetamol = MedicationCatalogItem.builder().rxnormCode("161").nameFr("Paracétamol")
            .genericName("Acetaminophen").build();
        var warfarin = MedicationCatalogItem.builder().rxnormCode("11289").nameFr("Warfarine")
            .genericName("Warfarin").build();
        when(catalogue.findActivePlatformByRxnormCodeIn(List.of("161", "11289")))
            .thenReturn(List.of(paracetamol, warfarin));
        names.apply(List.of(row, row));
        assertThat(row.getDisplayDrug1Name()).isEqualTo(paracetamol.getNameFr());
        assertThat(row.getDisplayDrug2Name()).isEqualTo(warfarin.getNameFr());
        assertThat(row.getDrug1Name()).isEqualTo("acetaminophen");
        assertThat(row.getDrug2Name()).isEqualTo("warfarin");
        verify(catalogue, times(1)).findActivePlatformByRxnormCodeIn(List.of("161", "11289"));
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        names.apply(row);
        assertThat(row.getDisplayDrug1Name()).isEqualTo(paracetamol.getGenericName());
    }

    @Test
    void aMissingCatalogueEntryKeepsTheRecordedNameAndAnEmptyListDoesNotQuery() {
        var row = DrugInteractionDTO.builder().drug1Code("unknown").drug1Name("Nom saisi")
            .drug2Code("other").drug2Name("Autre nom saisi").build();
        names.apply(row);
        assertThat(row.getDisplayDrug1Name()).isEqualTo("Nom saisi");
        assertThat(row.getDisplayDrug2Name()).isEqualTo("Autre nom saisi");
        clearInvocations(catalogue);
        assertThat(names.apply(List.of())).isEmpty();
        verifyNoInteractions(catalogue);
    }
}
