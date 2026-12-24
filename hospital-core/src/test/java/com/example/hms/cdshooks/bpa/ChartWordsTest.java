package com.example.hms.cdshooks.bpa;

import com.example.hms.model.PatientProblem;
import com.example.hms.model.Prescription;
import com.example.hms.repository.BpaProtocolRepository;
import com.example.hms.cdshooks.rules.OtherHospitalOrders;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.repository.PatientProblemRepository;
import com.example.hms.repository.PatientVitalSignRepository;
import com.example.hms.repository.PrescriptionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** QA R117-J-10: the advisories read a French or Spanish chart, accents and all. */
class ChartWordsTest {

    private final MalariaFeverProtocolRule malaria = new MalariaFeverProtocolRule(mock(BpaProtocolRepository.class));

    @ParameterizedTest
    @ValueSource(strings = {"Artéméther-luméfantrine 20/120 mg", "ARTÉSUNATE injectable", "Méfloquine", "Coartem",
        "Dihydroartémisinine-pipéraquine", "artemether + lumefantrine"})
    void aTreatmentGivenUnderItsFrenchNameIsATreatment(String name) {
        assertThat(malaria.hasActiveAntimalarial(List.of(Prescription.builder().medicationName(name).build()))).isTrue();
    }

    @Test
    void anotherMedicineIsNot() {
        assertThat(malaria.hasActiveAntimalarial(
            List.of(Prescription.builder().medicationName("Paracétamol 500 mg").build()))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Paludisme simple", "Accès palustre à Plasmodium falciparum", "Paludismo"})
    void malariaIsFoundUnderItsFrenchAndSpanishNames(String display) {
        assertThat(malaria.hasActiveMalariaProblem(
            List.of(PatientProblem.builder().problemDisplay(display).build()))).isTrue();
    }

    @Test
    void aTreatmentAnotherHospitalGaveIsATreatmentHere() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        Prescription given = Prescription.builder().medicationName("Artéméther-luméfantrine")
            .status(PrescriptionStatus.DISPENSED).build();
        OtherHospitalOrders others = mock(OtherHospitalOrders.class);
        when(others.read(patientId, hospitalId)).thenReturn(List.of(given));
        BpaRuleEngine engine = new BpaRuleEngine(List.of(), mock(PatientVitalSignRepository.class),
            mock(PatientProblemRepository.class), mock(PrescriptionRepository.class));
        engine.setOtherHospitalOrders(others);

        assertThat(engine.loadActivePrescriptions(patientId, hospitalId)).containsExactly(given);
    }

    /** The class, not the instance: no advisory compares chart text in its own way. */
    @Test
    void everyAdvisoryReadsTheChartThroughChartWords() throws IOException {
        try (Stream<Path> files = Files.list(Path.of("src/main/java/com/example/hms/cdshooks/bpa"))) {
            for (Path file : files.filter(f -> !f.endsWith("ChartWords.java")).toList()) {
                assertThat(Files.readString(file)).as(file.getFileName().toString())
                    .doesNotContain("::contains", "toLowerCase(");
            }
        }
    }
}
