package com.example.hms.fhir;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Narrative;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D5020, review of #1481 (F2): what an administrator reads of a lab Observation or a culture's
 * DiagnosticReport over FHIR.
 */
class AdministrativeLabResourceViewTest {

    private static Observation potassium() {
        Observation observation = new Observation();
        observation.setId("Observation/lab-1");
        observation.setStatus(Observation.ObservationStatus.FINAL);
        observation.setCode(new CodeableConcept().addCoding(new Coding("http://loinc.org", "2823-3", "Potassium")));
        observation.setSubject(new Reference("Patient/p-1"));
        observation.setValue(new Quantity().setValue(6.9).setUnit("mmol/L"));
        observation.addInterpretation(new CodeableConcept().addCoding(new Coding(null, "HH", "Critical high")));
        observation.addReferenceRange().setText("3.5-5.0");
        observation.addNote().setText("hémolysé ?");
        observation.getText().setStatus(Narrative.NarrativeStatus.GENERATED);
        Observation.ObservationComponentComponent component = observation.addComponent();
        component.setCode(new CodeableConcept().setText("K"));
        component.setValue(new StringType("6.9"));
        component.addReferenceRange().setText("3.5-5.0");
        return observation;
    }

    @Test
    void aLabObservationKeepsWhatAndForWhomAndLosesTheValue() {
        Observation admin = AdministrativeLabResourceView.labObservation(potassium());

        assertThat(admin.getIdElement().getIdPart()).isEqualTo("lab-1");
        assertThat(admin.getStatus()).isEqualTo(Observation.ObservationStatus.FINAL);
        assertThat(admin.getCode().getCodingFirstRep().getCode()).isEqualTo("2823-3");
        assertThat(admin.getSubject().getReference()).isEqualTo("Patient/p-1");
        assertThat(admin.hasValue()).isFalse();
        assertThat(admin.hasInterpretation()).isFalse();
        assertThat(admin.hasReferenceRange()).isFalse();
        assertThat(admin.hasNote()).isFalse();
        assertThat(admin.hasText()).isFalse();
        assertThat(admin.getDataAbsentReason().getCodingFirstRep().getCode()).isEqualTo("masked");
        assertThat(admin.getComponentFirstRep().hasValue()).isFalse();
        assertThat(admin.getComponentFirstRep().hasReferenceRange()).isFalse();
        assertThat(admin.getComponentFirstRep().getDataAbsentReason().getCodingFirstRep().getCode())
            .isEqualTo("masked");
        assertThat(AdministrativeLabResourceView.labObservation(null)).isNull();
    }

    @Test
    void aCultureReportKeepsItsRoutingFactsAndLosesTheOrganismsAndConclusion() {
        DiagnosticReport report = new DiagnosticReport();
        report.setId("DiagnosticReport/micro-1");
        report.setStatus(DiagnosticReport.DiagnosticReportStatus.FINAL);
        report.setSubject(new Reference("Patient/p-1"));
        report.setConclusion("E. coli > 10^5 UFC/mL");
        report.addConclusionCode().setText("E. coli");
        Observation organism = new Observation();
        organism.setId("org-1");
        report.addContained(organism);
        report.addResult(new Reference("#org-1"));
        report.addResult(new Reference("Observation/lab-2"));
        report.addPresentedForm().setTitle("rapport.pdf");

        DiagnosticReport admin = AdministrativeLabResourceView.cultureReport(report);

        assertThat(admin.getIdElement().getIdPart()).isEqualTo("micro-1");
        assertThat(admin.getStatus()).isEqualTo(DiagnosticReport.DiagnosticReportStatus.FINAL);
        assertThat(admin.getSubject().getReference()).isEqualTo("Patient/p-1");
        assertThat(admin.hasConclusion()).isFalse();
        assertThat(admin.hasConclusionCode()).isFalse();
        assertThat(admin.hasContained()).isFalse();
        assertThat(admin.hasPresentedForm()).isFalse();
        assertThat(admin.getResult()).extracting(Reference::getReference).containsExactly("Observation/lab-2");
        assertThat(AdministrativeLabResourceView.cultureReport(null)).isNull();
    }
}
