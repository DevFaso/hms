package com.example.hms.cdshooks.rules;

import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.enums.InteractionSeverity;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.medication.DrugInteraction;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.repository.DrugInteractionRepository;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.repository.PatientVitalSignRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * QA R117-J-09: a medicine another hospital of the shared record ordered is named when it is ordered again here, or
 * interacts with the order written here, and nothing is read that the clinician may not open.
 */
class OtherHospitalOrdersTest {

    private static final UUID HERE = UUID.randomUUID();
    private static final UUID ELSEWHERE = UUID.randomUUID();
    private static final UUID DOCTOR = UUID.randomUUID();
    private static final UUID PATIENT = UUID.randomUUID();

    private final PrescriptionRepository prescriptions = mock(PrescriptionRepository.class);
    private final MedicationCatalogItemRepository catalogue = mock(MedicationCatalogItemRepository.class);
    private final RecordAccessPolicy policy = mock(RecordAccessPolicy.class);
    private final CrossHospitalReachRecorder recorder = mock(CrossHospitalReachRecorder.class);
    private final DrugInteractionRepository interactions = mock(DrugInteractionRepository.class);
    private final OtherHospitalOrders orders = new OtherHospitalOrders(prescriptions, policy, recorder);

    @BeforeEach
    void aDoctorActsHere() {
        HospitalContextHolder.setContext(HospitalContext.builder().principalUserId(DOCTOR).activeHospitalId(HERE).build());
        when(policy.readableHospitalIds(DOCTOR, PATIENT, HERE)).thenReturn(Set.of(HERE, ELSEWHERE));
        when(policy.withheldVisits(DOCTOR, PATIENT, HERE)).thenReturn(List.of());
    }

    @AfterEach
    void clear() {
        HospitalContextHolder.clear();
    }

    private static Prescription order(String name, UUID hospitalId, int daysAgo, String duration) {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setName(ELSEWHERE.equals(hospitalId) ? "Clinique Koulouba" : "Ici");
        Prescription order = Prescription.builder().medicationName(name).medicationCode("C-" + name)
            .status(PrescriptionStatus.DISPENSED).duration(duration).hospital(hospital).build();
        order.setId(UUID.randomUUID());
        order.setCreatedAt(LocalDateTime.now().minusDays(daysAgo));
        return order;
    }

    private void sentElsewhere(Prescription... rows) {
        when(prescriptions.findSentAcrossHospitals(eq(PATIENT), eq(Set.of(ELSEWHERE)), eq(HERE), anyCollection(), any()))
            .thenReturn(new PageImpl<>(List.of(rows)));
    }

    private CdsRuleEngine engine() {
        CdsRuleEngine engine = new CdsRuleEngine(
            List.of(new DuplicateMedicationOrderRule(), new DrugDrugInteractionRule(interactions)),
            prescriptions, catalogue, mock(PatientVitalSignRepository.class));
        engine.setFailFast(true);
        engine.setOtherHospitalOrders(orders);
        return engine;
    }

    private static Patient patient() {
        Patient patient = Patient.builder().build();
        patient.setId(PATIENT);
        return patient;
    }

    private List<CdsCard> propose(String name, String code) {
        return engine().evaluateProposedPrescription(patient(), HERE, name, code, "1", null);
    }

    @Test
    void aMedicineOrderedAtAnotherHospitalIsAPossibleDuplicateThatNamesTheHospital() {
        sentElsewhere(order("Paracétamol 500 mg", ELSEWHERE, 0, "3 jours"));

        List<CdsCard> cards = propose("Paracétamol 500 mg", null);

        assertThat(cards).singleElement().satisfies(card ->
            assertThat(card.detail()).contains("another hospital: Clinique Koulouba"));
        verify(recorder).recordReach(PATIENT, HERE, DOCTOR, null, Map.of(ELSEWHERE.toString(), 1L),
            OtherHospitalOrders.REACH_DESCRIPTION);
    }

    @Test
    void thisHospitalsOwnOrderIsNamedFirstAndTheSharedMatchIsAudited() {
        when(prescriptions.findByPatient_IdAndHospital_Id(PATIENT, HERE))
            .thenReturn(List.of(order("Paracétamol 500 mg", HERE, 1, null)));
        sentElsewhere(order("Paracétamol 500 mg", ELSEWHERE, 0, null));

        assertThat(propose("Paracétamol 500 mg", null)).satisfiesExactly(
            local -> assertThat(local.detail()).doesNotContain("another hospital"),
            shared -> assertThat(shared.detail()).contains("another hospital"));
        verify(recorder).recordReach(PATIENT, HERE, DOCTOR, null, Map.of(ELSEWHERE.toString(), 1L),
            OtherHospitalOrders.REACH_DESCRIPTION);
    }

    /** Each hospital has its own codes: the other order's is read in the catalogue that wrote it. */
    @Test
    void anInteractionIsFoundThroughTheOtherHospitalsCatalogue() {
        sentElsewhere(order("Clarithromycine", ELSEWHERE, 1, "7 jours"));
        when(catalogue.findByHospitalIdAndCode(HERE, "SIMVA"))
            .thenReturn(Optional.of(MedicationCatalogItem.builder().code("SIMVA").rxnormCode("36567").build()));
        when(catalogue.findByHospitalIdAndCodeIn(eq(ELSEWHERE), anyCollection())).thenReturn(
            List.of(MedicationCatalogItem.builder().code("C-Clarithromycine").rxnormCode("2551").build()));
        when(interactions.findByActiveTrue()).thenReturn(List.of(DrugInteraction.builder()
            .drug1Code("2551").drug1Name("clarithromycin").drug2Code("36567").drug2Name("simvastatin")
            .severity(InteractionSeverity.CONTRAINDICATED).active(true).build()));

        assertThat(propose("Simvastatine", "SIMVA")).singleElement().satisfies(card -> {
            assertThat(card.indicator()).isEqualTo(CdsCard.Indicator.CRITICAL);
            assertThat(card.detail()).contains("Clinique Koulouba");
        });
        verify(recorder).recordReach(eq(PATIENT), eq(HERE), eq(DOCTOR), any(), anyMap(), any());
    }

    @Test
    void sharingClosedReadsNothing() {
        when(policy.readableHospitalIds(DOCTOR, PATIENT, HERE)).thenReturn(Set.of(HERE));

        assertThat(orders.read(PATIENT, HERE)).isEmpty();
        verifyNoInteractions(prescriptions);
    }

    /** A hook may pass the patient's first hospital, which the caller does not act at. */
    @Test
    void aHospitalTheCallerDoesNotActAtReadsNothing() {
        assertThat(orders.read(PATIENT, ELSEWHERE)).isEmpty();
        HospitalContextHolder.clear();
        assertThat(orders.read(PATIENT, HERE)).isEmpty();
        verifyNoInteractions(prescriptions, policy);
    }

    @Test
    void anOrderOfAWithheldVisitIsLeftOutInTheQuery() {
        Encounter withheld = new Encounter();
        withheld.setId(UUID.randomUUID());
        when(policy.withheldVisits(DOCTOR, PATIENT, HERE)).thenReturn(List.of(withheld));
        when(prescriptions.findSentAcrossHospitalsOutsideVisits(eq(PATIENT), eq(Set.of(ELSEWHERE)), eq(HERE),
            anyCollection(), eq(Set.of(withheld.getId())), any())).thenReturn(new PageImpl<>(List.of()));

        assertThat(orders.read(PATIENT, HERE)).isEmpty();
        verify(prescriptions, never()).findSentAcrossHospitals(any(), any(), any(), any(), any());
    }

    @Test
    void anotherHospitalsFinishedCourseIsNoLongerTaken() {
        Prescription running = order("Fer", ELSEWHERE, 20, "2 mois");
        Prescription finished = order("Amoxicilline", ELSEWHERE, 20, "7 jours");
        Prescription old = order("Ibuprofène", ELSEWHERE, 20, null);
        Prescription recent = order("Oméprazole", ELSEWHERE, 2, null);
        Prescription withdrawn = order("Quinine", ELSEWHERE, 1, null);
        withdrawn.setStatus(PrescriptionStatus.CANCELLED);
        sentElsewhere(running, finished, old, recent, withdrawn);

        assertThat(orders.read(PATIENT, HERE)).containsExactly(running, recent);
    }

    @Test
    void anOrderStillWaitingAtTheOtherHospitalsPharmacyIsNotOverWhenItsDurationHasPassed() {
        Prescription waiting = order("Warfarine", ELSEWHERE, 20, "3 jours");
        waiting.setStatus(PrescriptionStatus.SIGNED);
        Prescription outOfStock = order("Méthotrexate", ELSEWHERE, 20, "3 jours");
        outOfStock.setStatus(PrescriptionStatus.PENDING_STOCK);
        Prescription taken = order("Ibuprofène", ELSEWHERE, 20, "3 jours");
        sentElsewhere(waiting, outOfStock, taken);

        assertThat(orders.read(PATIENT, HERE)).containsExactly(waiting, outOfStock);
    }
}
