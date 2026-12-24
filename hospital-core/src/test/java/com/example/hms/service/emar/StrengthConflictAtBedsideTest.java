package com.example.hms.service.emar;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.MedicationAdministrationStatus;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.clinical.CreateInBasketItemRequest;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.InBasketService;
import com.example.hms.service.pharmacy.DispenseVerificationService;
import com.example.hms.service.pharmacy.ProductStrength;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.i18n.LocaleContextHolder;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Owner decision 2026-12-24: the strength conflict at the bedside. A GIVEN dose of an order whose name and
 * catalogue item state two strengths needs the nurse's reason and the strength given; a controlled one is
 * never given on it; HELD and REFUSED are never asked; the list is read in a batch.
 */
@DisplayName("The strength conflict at the bedside")
class StrengthConflictAtBedsideTest {

    private static final String REASON = "Comprimés de 500 mg seuls disponibles, deux donnés";

    private MedicationCatalogItemRepository catalogue;
    private AuditEventLogService audit;
    private InBasketService notices;
    private StrengthConflictAtBedside bedside;
    private Hospital hospital;
    private MedicationCatalogItem tablet;

    @BeforeEach
    void setUp() {
        catalogue = mock(MedicationCatalogItemRepository.class);
        audit = mock(AuditEventLogService.class);
        notices = mock(InBasketService.class);
        bedside = new StrengthConflictAtBedside(new DispenseVerificationService(Clock.systemUTC(), catalogue), audit);
        bedside.setNotices(notices);
        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        tablet = item("Paracétamol", "500", "mg");
        when(catalogue.findByIdAndHospital_Id(tablet.getId(), hospital.getId())).thenReturn(Optional.of(tablet));
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
    }

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
        com.example.hms.utility.MessageUtil.setMessageSource(null);
    }

    private static MedicationCatalogItem item(String name, String strength, String unit) {
        MedicationCatalogItem item = MedicationCatalogItem.builder().nameFr(name).genericName(name)
            .strength(strength).strengthUnit(unit).build();
        item.setId(UUID.randomUUID());
        return item;
    }

    private Prescription order(String name, UUID itemId) {
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setHospital(hospital);
        rx.setMedicationName(name);
        rx.setMedicationCatalogItemId(itemId);
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        patient.setFirstName("Awa");
        patient.setLastName("Fictive");
        rx.setPatient(patient);
        return rx;
    }

    @Test
    void aGivenDoseOfAConflictingOrderIsRefusedWithoutAReason() {
        Prescription rx = order("Paracétamol 1 g", tablet.getId());

        assertThatThrownBy(() -> bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, null, "500 mg"))
            .isInstanceOfSatisfying(FieldBusinessException.class, refusal -> {
                assertThat(refusal.getField()).isEqualTo(StrengthConflictAtBedside.REASON_FIELD);
                assertThat(refusal.getMessage()).contains("1000 mg").contains("500 mg").contains("prescriber");
            });
        assertThatThrownBy(() -> bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, "   ", "500 mg"))
            .isInstanceOf(FieldBusinessException.class);
    }

    @Test
    void theReasonHasTheMinimumOfAClinicalOverrideAndTheStrengthGivenIsStated() {
        Prescription rx = order("Paracétamol 1 g", tablet.getId());

        assertThatThrownBy(() -> bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, "ok", "500 mg"))
            .isInstanceOfSatisfying(FieldBusinessException.class, refusal -> {
                assertThat(refusal.getField()).isEqualTo(StrengthConflictAtBedside.REASON_FIELD);
                assertThat(refusal.getMessage()).contains("10");
            });
        assertThatThrownBy(() -> bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON, " "))
            .isInstanceOfSatisfying(FieldBusinessException.class, refusal ->
                assertThat(refusal.getField()).isEqualTo(StrengthConflictAtBedside.GIVEN_FIELD));
        assertThatThrownBy(() -> bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON,
            "x".repeat(StrengthConflictAtBedside.GIVEN_MAX + 1)))
            .isInstanceOfSatisfying(FieldBusinessException.class, refusal ->
                assertThat(refusal.getField()).isEqualTo(StrengthConflictAtBedside.GIVEN_FIELD));
    }

    @Test
    void withTheReasonAndTheStrengthGivenTheDoseIsAcknowledged() {
        Prescription rx = order("Paracétamol 1 g", tablet.getId());

        StrengthConflictAtBedside.Acknowledgement ack =
            bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, "  " + REASON + " ", " 500 mg ");

        assertThat(ack.reason()).isEqualTo(REASON);
        assertThat(ack.strengthGiven()).isEqualTo("500 mg");
        assertThat(ack.conflict().item()).isSameAs(tablet);
        assertThat(ack.conflict().strengths().named()).isEqualTo("1000 mg");
        assertThat(ack.conflict().strengths().ofItem()).isEqualTo("500 mg");
    }

    @ParameterizedTest
    @EnumSource(value = MedicationAdministrationStatus.class, names = "GIVEN", mode = EnumSource.Mode.EXCLUDE)
    void aDoseThatIsNotGivenIsNeverAsked(MedicationAdministrationStatus status) {
        Prescription rx = order("Paracétamol 1 g", tablet.getId());
        rx.setControlledSubstance(true);

        assertThat(bedside.requireAcknowledged(rx, status, null, null)).isNull();
    }

    @Test
    void anOrderWhoseNameAndItemAgreeOrThatHasNoItemIsNeverAsked() {
        assertThat(bedside.requireAcknowledged(order("Paracétamol 500 mg", tablet.getId()),
            MedicationAdministrationStatus.GIVEN, null, null)).isNull();
        assertThat(bedside.requireAcknowledged(order("Paracétamol", tablet.getId()),
            MedicationAdministrationStatus.GIVEN, null, null)).isNull();
        assertThat(bedside.requireAcknowledged(order("Paracétamol 1 g", null),
            MedicationAdministrationStatus.GIVEN, null, null)).isNull();
        assertThat(bedside.requireAcknowledged(null, MedicationAdministrationStatus.GIVEN, null, null)).isNull();
    }

    @Test
    void aControlledMedicineTakesTheSamePathUnderAStrongerRefusal() {
        Prescription ticked = order("Paracétamol 1 g", tablet.getId());
        ticked.setControlledSubstance(true);
        MedicationCatalogItem morphine = item("Morphine", "10", "mg");
        morphine.setControlled(true);
        when(catalogue.findByIdAndHospital_Id(morphine.getId(), hospital.getId())).thenReturn(Optional.of(morphine));
        Prescription byItsItem = order("Morphine 30 mg", morphine.getId());

        for (Prescription rx : List.of(ticked, byItsItem)) {
            // Owner decision 2026-12-24: an acknowledgement with a written reason, not a hard block.
            assertThatThrownBy(() -> bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, " ", "10 mg"))
                .isInstanceOfSatisfying(FieldBusinessException.class, refusal -> {
                    assertThat(refusal.getField()).isEqualTo(StrengthConflictAtBedside.REASON_FIELD);
                    assertThat(refusal.getMessage()).contains("controlled medicine").contains("state the strength");
                });
            assertThatThrownBy(() -> bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, "court", "10 mg"))
                .isInstanceOf(FieldBusinessException.class);
            assertThatThrownBy(() -> bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON, " "))
                .isInstanceOfSatisfying(FieldBusinessException.class, refusal ->
                    assertThat(refusal.getField()).isEqualTo(StrengthConflictAtBedside.GIVEN_FIELD));

            StrengthConflictAtBedside.Acknowledgement ack =
                bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON, "10 mg");
            assertThat(ack.conflict().controlled()).isTrue();
            assertThat(ack.reason()).isEqualTo(REASON);
            assertThat(ack.strengthGiven()).isEqualTo("10 mg");
            assertThat(bedside.requireAcknowledged(rx, MedicationAdministrationStatus.HELD, null, null)).isNull();
        }
        // An order that is not controlled is asked in the plain words.
        assertThatThrownBy(() -> bedside.requireAcknowledged(order("Paracétamol 1 g", tablet.getId()),
            MedicationAdministrationStatus.GIVEN, null, null))
            .isInstanceOfSatisfying(FieldBusinessException.class, refusal ->
                assertThat(refusal.getMessage()).doesNotContain("controlled medicine"));
    }

    @Test
    void theAcknowledgementIsKeptOnTheDoseAndAnOverflowIsRefused() {
        Prescription rx = order("Paracétamol 1 g", tablet.getId());
        StrengthConflictAtBedside.Acknowledgement ack =
            bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON, "500 mg");

        String line = StrengthConflictAtBedside.withRecordLine("Donné avec de l'eau", ack, 2000, "note");

        assertThat(line).contains("1000 mg").contains("500 mg").contains(REASON).endsWith("Donné avec de l'eau");
        assertThat(StrengthConflictAtBedside.withRecordLine("note", null, 2000, "note")).isEqualTo("note");
        assertThatThrownBy(() -> StrengthConflictAtBedside.withRecordLine("x".repeat(1990), ack, 2000, "note"))
            .isInstanceOfSatisfying(FieldBusinessException.class, refusal ->
                assertThat(refusal.getField()).isEqualTo("note"));
    }

    @Test
    void theDoseGivenIsAuditedWithoutThePatientsNameAndThePrescriberIsTold() {
        Prescription rx = order("Paracétamol 1 g", tablet.getId());
        UUID prescriber = UUID.randomUUID();
        rx.setStaff(staffOf(prescriber));
        rx.setSignedBy(staffOf(prescriber));
        UUID nurse = UUID.randomUUID();
        UUID doseId = UUID.randomUUID();
        StrengthConflictAtBedside.Acknowledgement ack = bedside.requireAcknowledged(rx,
            MedicationAdministrationStatus.GIVEN, "Seuls des \"500 mg\" en stock,\ndeux donnés", "500 mg");

        bedside.recordAfterCommit(ack, rx, nurse, hospital.getId(), doseId);

        ArgumentCaptor<AuditEventRequestDTO> event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(event.capture());
        assertThat(event.getValue().getEventType())
            .isEqualTo(AuditEventType.MEDICATION_ADMINISTERED_DESPITE_STRENGTH_CONFLICT);
        assertThat(event.getValue().getUserId()).isEqualTo(nurse);
        assertThat(event.getValue().getPatientId()).isEqualTo(rx.getPatient().getId());
        assertThat(event.getValue().getResourceId()).isEqualTo(doseId.toString());
        String details = String.valueOf(event.getValue().getDetails());
        assertThat(details).contains("\"prescriptionId\":\"" + rx.getId() + "\"")
            .contains("\"catalogItemId\":\"" + tablet.getId() + "\"")
            .contains("\"strengthInName\":\"1000 mg\"").contains("\"strengthOfCatalogItem\":\"500 mg\"")
            .contains("\"strengthGiven\":\"500 mg\"").contains("\"controlled\":false")
            // The nurse's free text stays on the dose's notes line: the audit keeps ids and strengths only.
            .doesNotContain("reason").doesNotContain("en stock").doesNotContain("deux donnés")
            .doesNotContain("Awa").doesNotContain("Fictive");
        // The prescriber, who is also the signer, is told once.
        ArgumentCaptor<CreateInBasketItemRequest> notice = ArgumentCaptor.forClass(CreateInBasketItemRequest.class);
        verify(notices, times(1)).createItemInNewTransaction(notice.capture());
        assertThat(notice.getValue().getRecipientUserId()).isEqualTo(prescriber);
        assertThat(notice.getValue().getReferenceId()).isEqualTo(rx.getId());
        assertThat(notice.getValue().getReferenceType()).isEqualTo(StrengthConflictAtBedside.NOTICE_REFERENCE_TYPE);
        assertThat(notice.getValue().getHospitalId()).isEqualTo(hospital.getId());
    }

    @Test
    void nothingIsAuditedOrToldWhenNothingWasAcknowledged() {
        bedside.recordAfterCommit(null, order("Paracétamol 500 mg", tablet.getId()), UUID.randomUUID(),
            hospital.getId(), UUID.randomUUID());

        verify(audit, never()).logEvent(any());
        verify(notices, never()).createItemInNewTransaction(any());
    }

    @Test
    void aFailedNoticeDoesNotUndoTheAuditOrTheOtherNotices() {
        Prescription rx = order("Paracétamol 1 g", tablet.getId());
        rx.setStaff(staffOf(UUID.randomUUID()));
        rx.setSignedBy(staffOf(UUID.randomUUID()));
        when(notices.createItemInNewTransaction(any())).thenThrow(new IllegalStateException("down")).thenReturn(null);
        StrengthConflictAtBedside.Acknowledgement ack =
            bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON, "500 mg");

        bedside.recordAfterCommit(ack, rx, UUID.randomUUID(), hospital.getId(), UUID.randomUUID());

        verify(audit).logEvent(any());
        verify(notices, times(2)).createItemInNewTransaction(any());
    }

    @Test
    void theConflictsOfAWholeListAreReadInOneStatementPerKindNeverOnePerOrder() {
        MedicationCatalogItem syrup = item("Paracétamol sirop", "120", "mg/5 mL");
        syrup.setCode("PARA-SIR");
        Prescription conflicting = order("Paracétamol 1 g", tablet.getId());
        Prescription agreeing = order("Paracétamol 500 mg", tablet.getId());
        Prescription alsoConflicting = order("Paracétamol 250 mg", tablet.getId());
        Prescription noStrength = order("Paracétamol", tablet.getId());
        Prescription unlinked = order("Paracétamol 1 g", null);
        Prescription byCode = order("Paracétamol sirop 250 mg/5 mL", null);
        byCode.setMedicationCode("PARA-SIR");
        when(catalogue.findByHospital_IdAndIdIn(eq(hospital.getId()), anyCollection())).thenReturn(List.of(tablet));
        when(catalogue.findByHospitalIdAndCodeIn(eq(hospital.getId()), anyCollection())).thenReturn(List.of(syrup));

        Map<UUID, ProductStrength.Disagreement> conflicts = bedside.conflictsOf(
            List.of(conflicting, agreeing, alsoConflicting, noStrength, unlinked, byCode));

        assertThat(conflicts).containsOnlyKeys(conflicting.getId(), alsoConflicting.getId(), byCode.getId());
        assertThat(conflicts.get(conflicting.getId()).named()).isEqualTo("1000 mg");
        assertThat(conflicts.get(conflicting.getId()).ofItem()).isEqualTo("500 mg");
        verify(catalogue, times(1)).findByHospital_IdAndIdIn(any(), anyCollection());
        verify(catalogue, times(1)).findByHospitalIdAndCodeIn(any(), anyCollection());
        verify(catalogue, never()).findByIdAndHospital_Id(any(), any());
        verify(catalogue, never()).findByHospitalIdAndCode(any(), any());
        verify(catalogue, never()).findAllById(any());
    }

    @Test
    void theListReadsAnItemAtTheOrdersOwnHospitalAndAgreesWithTheGateOrderByOrder() {
        Prescription here = order("Paracétamol 1 g", tablet.getId());
        Prescription elsewhere = order("Paracétamol 1 g", tablet.getId());
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        elsewhere.setHospital(other);
        when(catalogue.findByHospital_IdAndIdIn(eq(hospital.getId()), anyCollection())).thenReturn(List.of(tablet));
        when(catalogue.findByHospital_IdAndIdIn(eq(other.getId()), anyCollection())).thenReturn(List.of());

        Map<UUID, ProductStrength.Disagreement> conflicts = bedside.conflictsOf(List.of(here, elsewhere));

        assertThat(conflicts).containsOnlyKeys(here.getId());
        // The list and the gate say the same of each order.
        assertThat(bedside.conflictOf(here)).isPresent();
        assertThat(bedside.conflictOf(elsewhere)).isEmpty();
    }

    private static Staff staffOf(UUID userId) {
        User user = new User();
        user.setId(userId);
        Staff staff = new Staff();
        staff.setUser(user);
        return staff;
    }
}
