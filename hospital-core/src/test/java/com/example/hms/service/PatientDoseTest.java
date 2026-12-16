package com.example.hms.service;

import com.example.hms.model.Prescription;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PatientDoseTest {
    @Test
    void showsBothEndsOfThePrescribedRangeWithoutCalculatingASingleIntake() {
        Prescription rx = new Prescription();
        rx.setMedicationName("Produit 500 mg Comprimé");
        rx.setDosage("1-2");
        assertThat(PatientDose.display(rx)).isEqualTo("1-2");
        rx.setDoseUnit("comprimés");
        assertThat(PatientDose.display(rx)).isEqualTo("1-2 comprimés");
        assertThat(rx.getDosage()).isEqualTo("1-2");
        rx.setDosage("1–2 comprimés si besoin");
        assertThat(PatientDose.display(rx)).isEqualTo("1–2 comprimés si besoin");
    }

    @Test
    void usesTheProductStrengthForEitherConvention() {
        String label = "Produit 20/120 mg Comprimé";
        for (String dose : new String[]{"4 comprimés (80/480 mg)", "4 comprimés (20/120 mg)", "4 comprimés"}) {
            assertThat(PatientDose.display(label, dose)).isEqualTo("4 comprimés de 20/120 mg");
        }
        assertThat(PatientDose.display("Produit 500mg", "1 comprimé")).isEqualTo("1 comprimé de 500 mg");
        assertThat(PatientDose.display("Produit 500 mg GÉLULE", "2 GÉLULES")).isEqualTo("2 GÉLULES de 500 mg");
        assertThat(PatientDose.display("Product 500 mg tablet", "2 tablets")).isEqualTo("2 tablets of 500 mg");
        assertThat(PatientDose.display("Producto 500 mg", "1 comprimido")).isEqualTo("1 comprimido de 500 mg");
    }

    @Test
    void neverReinterpretsUncertainOrConflictingInstructions() {
        for (String name : new String[]{"Produit", "Produit 20/120 mg/5 ml", "Produit 20/120 mg gélule",
                "Produit 80/120 mg", "Produit 10 mg + 20/120 mg", "Produit 20/120 g"}) {
            String dose = "4 comprimés (80/480 mg)";
            assertThat(PatientDose.display(name, dose)).isEqualTo(dose);
        }
        for (String dose : new String[]{"4 comprimés (20/480 mg)", "2 comprimés si besoin", "500 mg", "1/2 comprimé"}) {
            assertThat(PatientDose.display("Produit 20/120 mg", dose)).isEqualTo(dose);
        }
        Prescription rx = new Prescription();
        rx.setMedicationName("Produit 500 mg");
        rx.setDosage("1");
        rx.setDoseUnit("comprimé");
        assertThat(PatientDose.display(rx)).isEqualTo("1 comprimé de 500 mg");
        assertThat(rx.getDosage()).isEqualTo("1");
    }
}
