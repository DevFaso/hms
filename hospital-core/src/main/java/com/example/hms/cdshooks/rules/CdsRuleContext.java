package com.example.hms.cdshooks.rules;

import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.service.pharmacy.InteractingDrug;
import com.example.hms.persistence.JpaProxyUtils;

import java.util.List;
import java.util.UUID;

/**
 * Immutable input handed to every {@link CdsRule}. Carries the proposed
 * medication order and enough patient context for the rules to decide
 * without re-querying the database.
 *
 * <p>Constructed by {@link CdsRuleEngine}; never built directly by a
 * rule. Records are public so Mockito can spy / verify in tests without
 * accessor reflection probes.
 *
 * @param patient                  the patient receiving the proposed order
 *                                 (loaded unscoped — multi-hospital safe)
 * @param hospitalId               hospital scope of the order, used by rules
 *                                 that need to reach back to the catalog
 * @param proposedMedicationName   free-text name from the prescription DTO
 * @param proposedMedicationCode   internal formulary code (may be null)
 * @param proposedRxnormCode       resolved RxNorm code if the medication
 *                                 was matched against the catalog (may be
 *                                 null when the prescription is for a
 *                                 freetext medication)
 * @param proposedDoseMg           parsed numeric dose in mg (may be null
 *                                 when the dose string is non-numeric or
 *                                 uses a different unit)
 * @param proposedCatalogItem      catalog row matched for the proposed
 *                                 medication, used by the pediatric rule
 *                                 to read pediatric_max_dose_mg_per_kg
 *                                 (may be null)
 * @param patientWeightKg          most recent recorded weight in kg, when
 *                                 available (may be null — pediatric rule
 *                                 then degrades to advisory)
 * @param activePrescriptions      the patient's other orders, of this hospital and, still
 *                                 running, of those the caller may read ({@link OtherHospitalOrders}):
 *                                 in force or proposed (QA D1523), read ONLY by
 *                                 the duplicate-order and DDI rules, never by an
 *                                 exposure total or a dose limit
 * @param activePrescriptionRxnorms RxNorm codes already resolved for the
 *                                 active prescriptions (parallel to
 *                                 activePrescriptions order, with nulls
 *                                 where a prescription could not be
 *                                 mapped to a catalog item)
 * @param proposedFrequency        round 18 (QA D935): the order's free-text
 *                                 frequency, read by the paediatric daily
 *                                 checks (may be null)
 * @param proposedDoseUnits        round 18: the dose as a count of units
 *                                 (tablets) when it is written that way
 *                                 ("2 cp"), for weight-band drugs (may be null)
 * @param patientWeightRecordedAt  round 18: when {@code patientWeightKg} was
 *                                 recorded; an older weight is flagged (may
 *                                 be null when unknown)
 * @param proposedPrnDosesPerDay   QA D1397: the most doses a day an as-needed
 *                                 order allows, from its minimum interval
 *                                 (24 / interval); {@code null} for any other
 * @param paracetamolFacts         what the adult paracetamol check reads beyond
 *                                 the order; {@link ParacetamolFacts#NONE} for
 *                                 another drug or a child
 * @param proposedRoute            CR-01: the route and formulation of THIS order, never
 *                                 null and never the catalogue item's route standing in
 *                                 for it; {@link OrderedRoute#NOT_STATED} when none was
 *                                 given, which a dose rule reads as "cannot assess"
 * @param activeCatalogItems       QA R117-D-01: the catalogue item of each order of
 *                                 {@code activePrescriptions}, in the same order, null where none is known
 */
public record CdsRuleContext(
    Patient patient,
    UUID hospitalId,
    String proposedMedicationName,
    String proposedMedicationCode,
    String proposedRxnormCode,
    Double proposedDoseMg,
    MedicationCatalogItem proposedCatalogItem,
    Double patientWeightKg,
    List<Prescription> activePrescriptions,
    List<String> activePrescriptionRxnorms,
    String proposedFrequency,
    Double proposedDoseUnits,
    java.time.LocalDateTime patientWeightRecordedAt,
    Double proposedPrnDosesPerDay,
    ParacetamolFacts paracetamolFacts,
    OrderedRoute proposedRoute,
    List<MedicationCatalogItem> activeCatalogItems
) {

    /** A context whose other orders have no known catalogue item. */
    public CdsRuleContext(Patient patient, UUID hospitalId, String proposedMedicationName,
                          String proposedMedicationCode, String proposedRxnormCode, Double proposedDoseMg,
                          MedicationCatalogItem proposedCatalogItem, Double patientWeightKg,
                          List<Prescription> activePrescriptions, List<String> activePrescriptionRxnorms,
                          String proposedFrequency, Double proposedDoseUnits,
                          java.time.LocalDateTime patientWeightRecordedAt, Double proposedPrnDosesPerDay,
                          ParacetamolFacts paracetamolFacts, OrderedRoute proposedRoute) {
        this(patient, hospitalId, proposedMedicationName, proposedMedicationCode, proposedRxnormCode,
            proposedDoseMg, proposedCatalogItem, patientWeightKg, activePrescriptions,
            activePrescriptionRxnorms, proposedFrequency, proposedDoseUnits, patientWeightRecordedAt,
            proposedPrnDosesPerDay, paracetamolFacts, proposedRoute, List.of());
    }

    /** A context with no route: {@link OrderedRoute#NOT_STATED}, so no route-bound limit is judged. */
    public CdsRuleContext(Patient patient, UUID hospitalId, String proposedMedicationName,
                          String proposedMedicationCode, String proposedRxnormCode, Double proposedDoseMg,
                          MedicationCatalogItem proposedCatalogItem, Double patientWeightKg,
                          List<Prescription> activePrescriptions, List<String> activePrescriptionRxnorms,
                          String proposedFrequency, Double proposedDoseUnits,
                          java.time.LocalDateTime patientWeightRecordedAt, Double proposedPrnDosesPerDay,
                          ParacetamolFacts paracetamolFacts) {
        this(patient, hospitalId, proposedMedicationName, proposedMedicationCode, proposedRxnormCode,
            proposedDoseMg, proposedCatalogItem, patientWeightKg, activePrescriptions,
            activePrescriptionRxnorms, proposedFrequency, proposedDoseUnits, patientWeightRecordedAt,
            proposedPrnDosesPerDay, paracetamolFacts, OrderedRoute.NOT_STATED);
    }

    /**
     * QA R117-J-09: the name of the hospital that wrote {@code order} when it is not this one, else {@code null}. The
     * hospital of an order written here is LAZY and is never loaded: its id is read off the proxy.
     */
    String otherHospitalOf(Prescription order) {
        UUID wroteIt = order == null ? null : JpaProxyUtils.idOf(order.getHospital());
        return hospitalId == null || wroteIt == null || wroteIt.equals(hospitalId) ? null : order.getHospital().getName();
    }

    /**
     * Whether {@link #proposedCatalogItem} is the ordered product: linked, coded, or the one item the typed name
     * names. False when it stands for products the order is not linked to (QA R101-02), kept for the strictest
     * dose limit only: it says nothing about the strength or the form that will be given.
     */
    public boolean productIdentified() {
        return proposedRoute == null || proposedRoute.formIdentified();
    }

    boolean holdsAnotherHospitalsOrder() {
        return activePrescriptions.stream().anyMatch(order -> otherHospitalOf(order) != null);
    }

    /** This context for an order written with this route and formulation. */
    public CdsRuleContext withRoute(String route, String formulation) {
        return new CdsRuleContext(patient, hospitalId, proposedMedicationName, proposedMedicationCode,
            proposedRxnormCode, proposedDoseMg, proposedCatalogItem, patientWeightKg, activePrescriptions,
            activePrescriptionRxnorms, proposedFrequency, proposedDoseUnits, patientWeightRecordedAt,
            proposedPrnDosesPerDay, paracetamolFacts, OrderedRoute.of(route, formulation), activeCatalogItems);
    }

    /** The context of an order the adult paracetamol check does not read. */
    public CdsRuleContext(Patient patient, UUID hospitalId, String proposedMedicationName,
                          String proposedMedicationCode, String proposedRxnormCode, Double proposedDoseMg,
                          MedicationCatalogItem proposedCatalogItem, Double patientWeightKg,
                          List<Prescription> activePrescriptions, List<String> activePrescriptionRxnorms,
                          String proposedFrequency, Double proposedDoseUnits,
                          java.time.LocalDateTime patientWeightRecordedAt, Double proposedPrnDosesPerDay) {
        this(patient, hospitalId, proposedMedicationName, proposedMedicationCode, proposedRxnormCode,
            proposedDoseMg, proposedCatalogItem, patientWeightKg, activePrescriptions,
            activePrescriptionRxnorms, proposedFrequency, proposedDoseUnits, patientWeightRecordedAt,
            proposedPrnDosesPerDay, ParacetamolFacts.NONE);
    }

    /** The context of an order with no as-needed interval. */
    public CdsRuleContext(Patient patient, UUID hospitalId, String proposedMedicationName,
                          String proposedMedicationCode, String proposedRxnormCode, Double proposedDoseMg,
                          MedicationCatalogItem proposedCatalogItem, Double patientWeightKg,
                          List<Prescription> activePrescriptions, List<String> activePrescriptionRxnorms,
                          String proposedFrequency, Double proposedDoseUnits,
                          java.time.LocalDateTime patientWeightRecordedAt) {
        this(patient, hospitalId, proposedMedicationName, proposedMedicationCode, proposedRxnormCode,
            proposedDoseMg, proposedCatalogItem, patientWeightKg, activePrescriptions,
            activePrescriptionRxnorms, proposedFrequency, proposedDoseUnits, patientWeightRecordedAt, null);
    }

    /** The context without frequency, unit count or weight date (rules and callers before round 18). */
    public CdsRuleContext(Patient patient, UUID hospitalId, String proposedMedicationName,
                          String proposedMedicationCode, String proposedRxnormCode, Double proposedDoseMg,
                          MedicationCatalogItem proposedCatalogItem, Double patientWeightKg,
                          List<Prescription> activePrescriptions, List<String> activePrescriptionRxnorms) {
        this(patient, hospitalId, proposedMedicationName, proposedMedicationCode, proposedRxnormCode,
            proposedDoseMg, proposedCatalogItem, patientWeightKg, activePrescriptions,
            activePrescriptionRxnorms, null, null, null);
    }

    /** Defensive copy + null guards to keep the record fully immutable. */
    public CdsRuleContext {
        paracetamolFacts = paracetamolFacts == null ? ParacetamolFacts.NONE : paracetamolFacts;
        proposedRoute = proposedRoute == null ? OrderedRoute.NOT_STATED : proposedRoute;
        activePrescriptions = activePrescriptions == null
            ? List.of() : List.copyOf(activePrescriptions);
        activePrescriptionRxnorms = activePrescriptionRxnorms == null
            ? List.of() : java.util.Collections.unmodifiableList(
                new java.util.ArrayList<>(activePrescriptionRxnorms));
        activeCatalogItems = activeCatalogItems == null
            ? List.of() : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(activeCatalogItems));
    }

    /** QA R117-D-01: the proposed drug as the interaction list reads it. */
    InteractingDrug proposedDrug() {
        return InteractingDrug.of(proposedMedicationName, proposedMedicationCode, proposedCatalogItem, proposedRxnormCode);
    }

    /** The drug of the other order at {@code index}; its RxNorm alone at a position with no order. */
    InteractingDrug activeDrug(int index) {
        Prescription order = index < activePrescriptions.size() ? activePrescriptions.get(index) : null;
        return InteractingDrug.of(order == null ? null : order.getMedicationName(),
            order == null ? null : order.getMedicationCode(),
            index < activeCatalogItems.size() ? activeCatalogItems.get(index) : null,
            index < activePrescriptionRxnorms.size() ? activePrescriptionRxnorms.get(index) : null);
    }

    /** Convenience: lower-cased medication name for substring comparisons. */
    public String proposedMedicationNameLower() {
        return proposedMedicationName == null
            ? "" : proposedMedicationName.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
