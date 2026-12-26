package com.example.hms.service.pharmacy;

import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.repository.PrescriptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * G6 — the body a prescriber reads, rendered from the real bundle in the
 * staff locale (French), addressed to the prescriber's login.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("PrescriberPharmacyNotificationWriter")
class PrescriberPharmacyNotificationWriterTest {

    @Mock private PrescriptionRepository prescriptionRepository;
    @Mock private com.example.hms.repository.pharmacy.PrescriptionRoutingDecisionRepository routingDecisionRepository;
    @Mock(answer = org.mockito.Answers.CALLS_REAL_METHODS) private com.example.hms.service.RenderingNotificationService notificationService;

    private PrescriberPharmacyNotificationWriter writer;

    private Prescription prescription;
    private final UUID prescriptionId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        writer = new PrescriberPharmacyNotificationWriter(prescriptionRepository, routingDecisionRepository,
                notificationService);

        User account = new User();
        account.setUsername("dr.awa");
        Staff staff = new Staff();
        staff.setUser(account);
        Patient patient = new Patient();
        patient.setFirstName("Aminata");
        patient.setLastName("Diallo");

        prescription = new Prescription();
        prescription.setId(prescriptionId);
        prescription.setMedicationName("Amoxicilline 500 mg");
        prescription.setStaff(staff);
        prescription.setPatient(patient);
        prescription.setPharmacyName("Pharmacie du Marché");
    }

    @Test
    @DisplayName("a full fill reads as a French sentence naming the drug and the patient")
    void dispensed() {
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));

        assertThat(writer.write(prescriptionId, PrescriptionStatus.DISPENSED)).isTrue();

        verify(notificationService).created(
                "Pharmacie : Amoxicilline 500 mg (Aminata Diallo) a été entièrement délivré.",
                "dr.awa", "PHARMACY_EVENT");
        // Review of #1807: it names its prescription, which says at which hospital the inbox shows it.
        verify(notificationService).createNotification(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("dr.awa"),
                org.mockito.ArgumentMatchers.eq("PHARMACY_EVENT"), org.mockito.ArgumentMatchers.eq(prescriptionId));
    }

    @Test
    @DisplayName("QA D3940: a fill of a substitute names the product dispensed")
    void dispensedWithASubstitute() {
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
        com.example.hms.repository.pharmacy.DispenseRepository dispenses =
                mock(com.example.hms.repository.pharmacy.DispenseRepository.class);
        when(dispenses.findSubstitutedProductNames(prescriptionId))
                .thenReturn(java.util.List.of("Amoxicilline 500 mg comprimé"));
        writer.setDispenseRepository(dispenses);

        assertThat(writer.write(prescriptionId, PrescriptionStatus.DISPENSED)).isTrue();

        verify(notificationService).created(
                "Pharmacie : Amoxicilline 500 mg (Aminata Diallo) a été entièrement délivré, remplacé par "
                        + "Amoxicilline 500 mg comprimé.",
                "dr.awa", "PHARMACY_EVENT");
    }

    @Test
    @DisplayName("R117-D-12: the notice of a substituted fill says why, as the pharmacist recorded it")
    void dispensedWithASubstituteSaysWhy() {
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
        com.example.hms.repository.pharmacy.DispenseRepository dispenses =
                mock(com.example.hms.repository.pharmacy.DispenseRepository.class);
        when(dispenses.findSubstitutedProductNames(prescriptionId))
                .thenReturn(java.util.List.of("Amoxicilline 500 mg comprimé"));
        when(dispenses.findSubstitutionReasons(prescriptionId))
                .thenReturn(java.util.List.of(" Gélules en rupture ", ""));
        writer.setDispenseRepository(dispenses);

        assertThat(writer.write(prescriptionId, PrescriptionStatus.DISPENSED)).isTrue();

        verify(notificationService).created(
                "Pharmacie : Amoxicilline 500 mg (Aminata Diallo) a été entièrement délivré, remplacé par "
                        + "Amoxicilline 500 mg comprimé. Motif : Gélules en rupture",
                "dr.awa", "PHARMACY_EVENT");
    }

    @Test
    @DisplayName("a partner outcome names the partner pharmacy")
    void partnerRejected() {
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));

        writer.write(prescriptionId, PrescriptionStatus.PARTNER_REJECTED);

        verify(notificationService).created(
                "Pharmacie : Amoxicilline 500 mg (Aminata Diallo) a été refusé par la pharmacie "
                        + "partenaire Pharmacie du Marché et doit être réorienté.",
                "dr.awa", "PHARMACY_EVENT");
    }

    @Test
    @DisplayName("a clarification request names the medication only — the question stays encrypted on the prescription")
    void pendingClarification() {
        prescription.setClarificationReason("Dose au-dessus du plafond rénal");
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));

        writer.write(prescriptionId, PrescriptionStatus.PENDING_CLARIFICATION);

        verify(notificationService).created(
                "Pharmacie : clarification demandée pour Amoxicilline 500 mg. Voir l’ordonnance.",
                "dr.awa", "PHARMACY_EVENT");
    }

    @Test
    @DisplayName("a failed SMS dispatch tells the prescriber it reached no pharmacy, without naming one")
    void transmissionFailed() {
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));

        assertThat(writer.write(prescriptionId, PrescriptionStatus.TRANSMISSION_FAILED)).isTrue();

        verify(notificationService).created(
                "Pharmacie : le SMS transmettant Amoxicilline 500 mg (Aminata Diallo) à une pharmacie "
                        + "n’a pas pu être envoyé. Renvoyez-le ou orientez l’ordonnance autrement.",
                "dr.awa", "PHARMACY_EVENT");
    }

    @Test
    @DisplayName("the body never exceeds the 255-character notification column")
    void bodyIsCappedToTheColumn() {
        prescription.setMedicationName("X".repeat(300));
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));

        writer.write(prescriptionId, PrescriptionStatus.DISPENSED);

        org.mockito.ArgumentCaptor<String> body = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(notificationService).created(body.capture(), org.mockito.ArgumentMatchers.eq("dr.awa"),
                org.mockito.ArgumentMatchers.eq("PHARMACY_EVENT"));
        assertThat(body.getValue()).hasSize(255)
                .endsWith("\u2026");
    }

    @Test
    @DisplayName("a refusal names the partner from the routing decision — the prescription's pharmacy columns are cleared on rejection")
    void partnerRejectedNamesTheRefusingPartnerFromTheDecision() {
        // partnerRespond(rejected) clears pharmacyName so the work queue
        // groups the row in-house; this writer reads the committed row, so
        // without the decision lookup the prescriber would only ever be told
        // "the partner pharmacy".
        prescription.setPharmacyName(null);
        com.example.hms.model.pharmacy.Pharmacy partner =
                com.example.hms.model.pharmacy.Pharmacy.builder().name("Pharmacie du Marché").build();
        com.example.hms.model.pharmacy.PrescriptionRoutingDecision refusal =
                com.example.hms.model.pharmacy.PrescriptionRoutingDecision.builder()
                        .prescription(prescription)
                        .targetPharmacy(partner)
                        .routingType(com.example.hms.enums.RoutingType.PARTNER)
                        .status(com.example.hms.enums.RoutingDecisionStatus.REJECTED)
                        .build();
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
        when(routingDecisionRepository.findByPrescriptionIdOrderByDecidedAtDesc(prescriptionId))
                .thenReturn(java.util.List.of(refusal));

        writer.write(prescriptionId, PrescriptionStatus.PARTNER_REJECTED);

        verify(notificationService).created(
                "Pharmacie : Amoxicilline 500 mg (Aminata Diallo) a été refusé par la pharmacie "
                        + "partenaire Pharmacie du Marché et doit être réorienté.",
                "dr.awa", "PHARMACY_EVENT");
    }

    @Test
    @DisplayName("falls back to generic words when the partner or the patient has no name")
    void fallbacks() {
        prescription.setPharmacyName(null);
        prescription.setPatient(null);
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));

        writer.write(prescriptionId, PrescriptionStatus.PARTNER_ACCEPTED);

        verify(notificationService).created(
                "Pharmacie : Amoxicilline 500 mg (patient) a été accepté par la pharmacie partenaire "
                        + "la pharmacie partenaire.",
                "dr.awa", "PHARMACY_EVENT");
    }

    @Test
    @DisplayName("writes nothing when the prescription is gone or the prescriber has no account")
    void skipsWhenUnresolvable() {
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.empty());
        assertThat(writer.write(prescriptionId, PrescriptionStatus.DISPENSED)).isFalse();

        prescription.getStaff().setUser(null);
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
        assertThat(writer.write(prescriptionId, PrescriptionStatus.DISPENSED)).isFalse();

        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("a timed-out offer says the partner did not reply — not that it refused — and names it from the decision")
    void partnerTimedOut() {
        // The sweep clears the pharmacy columns as a refusal does, so the
        // partner's name comes from the (REJECTED) decision.
        prescription.setPharmacyName(null);
        com.example.hms.model.pharmacy.Pharmacy partner =
                com.example.hms.model.pharmacy.Pharmacy.builder().name("Pharmacie du Marché").build();
        com.example.hms.model.pharmacy.PrescriptionRoutingDecision timedOut =
                com.example.hms.model.pharmacy.PrescriptionRoutingDecision.builder()
                        .prescription(prescription)
                        .targetPharmacy(partner)
                        .routingType(com.example.hms.enums.RoutingType.PARTNER)
                        .status(com.example.hms.enums.RoutingDecisionStatus.REJECTED)
                        .build();
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
        when(routingDecisionRepository.findByPrescriptionIdOrderByDecidedAtDesc(prescriptionId))
                .thenReturn(java.util.List.of(timedOut));

        assertThat(writer.writePartnerTimedOut(prescriptionId)).isTrue();

        verify(notificationService).created(
                "Pharmacie : la pharmacie partenaire Pharmacie du Marché n’a pas répondu à temps pour "
                        + "Amoxicilline 500 mg (Aminata Diallo) ; l’ordonnance doit être réorientée.",
                "dr.awa", "PHARMACY_EVENT");
    }

    @Test
    @DisplayName("a dispense of a withdrawn order names the partner and asks the prescriber to check with the patient")
    void partnerDispensedAfterWithdrawal() {
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));

        assertThat(writer.writePartnerDispensedAfterWithdrawal(prescriptionId)).isTrue();

        verify(notificationService).created(
                "Pharmacie : la pharmacie partenaire Pharmacie du Marché signale avoir délivré "
                        + "Amoxicilline 500 mg (Aminata Diallo), qui avait été retiré. Vérifiez auprès du patient.",
                "dr.awa", "PHARMACY_EVENT");
    }
}
