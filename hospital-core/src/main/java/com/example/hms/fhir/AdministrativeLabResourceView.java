package com.example.hms.fhir;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Reference;

/**
 * QA D5020 review of #1481 (F2), class of D4152: what an administrator (a super-admin, who is a FHIR reader, with
 * no lab-value role of their own where the request acts: {@code ClinicalActor#isAdministrativeLabReader}) reads of
 * a laboratory resource over FHIR. A lab Observation keeps its identity, status, code, subject, dates and
 * performer; its value, interpretation, reference ranges, notes and component values go, and
 * {@code dataAbsentReason} says {@code masked}. A culture's DiagnosticReport keeps its identity, status, code,
 * subject and dates; its conclusion, organisms and susceptibilities (contained), and narrative go.
 *
 * <p>Vital-sign Observations and imaging reports are not lab results and are not touched here.
 */
public final class AdministrativeLabResourceView {

    /** The terminology.hl7.org data-absent-reason code for a value withheld for privacy. */
    static final String DATA_ABSENT_REASON_SYSTEM = "http://terminology.hl7.org/CodeSystem/data-absent-reason";
    static final String MASKED = "masked";

    private AdministrativeLabResourceView() {
    }

    public static Observation labObservation(Observation observation) {
        if (observation == null) {
            return null;
        }
        observation.setValue(null);
        observation.getInterpretation().clear();
        observation.getReferenceRange().clear();
        observation.getNote().clear();
        observation.setText(null);
        for (Observation.ObservationComponentComponent component : observation.getComponent()) {
            component.setValue(null);
            component.getInterpretation().clear();
            component.getReferenceRange().clear();
            component.setDataAbsentReason(masked());
        }
        observation.setDataAbsentReason(masked());
        return observation;
    }

    public static DiagnosticReport cultureReport(DiagnosticReport report) {
        if (report == null) {
            return null;
        }
        report.setConclusion(null);
        report.getConclusionCode().clear();
        report.getContained().clear();
        // The contained organism observations are gone: their local references go with them.
        report.getResult().removeIf(AdministrativeLabResourceView::isLocal);
        report.getPresentedForm().clear();
        report.setText(null);
        return report;
    }

    private static boolean isLocal(Reference reference) {
        return reference != null && reference.getReference() != null && reference.getReference().startsWith("#");
    }

    private static CodeableConcept masked() {
        return new CodeableConcept().addCoding(new Coding(DATA_ABSENT_REASON_SYSTEM, MASKED, "Masked"));
    }
}
