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
    void theStrengthGivenIsReadAsAStrengthAndOnlyThatReadingIsKept() {
        Prescription rx = order("Paracétamol 1 g", tablet.getId());

        for (String notAStrength : List.of("deux comprimés", "500", "Awa Fictive", "2 comprimés de 500 mg", "mg",
                // Review: the whole text is one strength, or it is refused. Nothing is dropped and the rest kept:
                // a measure that is not understood, a word before or after, a second strength, a zero.
                "5 mg/drop", "5 mg/goutte", "5 mg/kg", "5 mg par ml", "Awa 500 mg", "pas 500 mg", "500 mg Doliprane",
                "500 mg environ", "500 mg 250 mg", "500 mg ou 1 g", "500 mg, 1 g", "0 mg", "0/125 mg", "1.000 mg",
                "500 mg/5 ml/h", "500 mg x 2",
                // What a concentration is per is not zero, and an amount « per » a larger mass reads two ways:
                // it is stated again, never recorded as two ingredients (« 5/1000 mg »).
                "500 mg/0 ml", "120 mg/0 ml", "5 mg/0 g", "5 mg/0,0 ml", "5 mg/1 g", "5 mg / 1 g", "5 mg/2 g",
                "5 \u00b5g/1 mg", "5 mcg/1 g", "125 mg/1 g", "5 mg/mg", "5 \u00b5g/mg", "5 mg/1 kg")) {
            assertThatThrownBy(() -> bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON,
                notAStrength)).as(notAStrength)
                .isInstanceOfSatisfying(FieldBusinessException.class, refusal -> {
                    assertThat(refusal.getField()).isEqualTo(StrengthConflictAtBedside.GIVEN_FIELD);
                    assertThat(refusal.getMessage()).contains("500 mg");
                });
        }
        // What is kept is the reading, as it is written for no particular reader.
        assertThat(bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON,
            "  500 mg ").strengthGiven()).isEqualTo("500 mg");
        // A thousand written with a space, as an order's own name writes it.
        assertThat(bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON,
            "1 000 mg").strengthGiven()).isEqualTo("1000 mg");
        assertThat(bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON,
            "100\u00a0000 UI").strengthGiven()).isEqualTo("100000 ui");
        assertThat(bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON,
            "500/125 mg").strengthGiven()).isEqualTo("500/125 mg");
        // A concentration per a mass is kept as one, and a combination written largest first stays one.
        assertThat(bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON,
            "5 mg/g").strengthGiven()).isEqualTo("5 mg/g");
        assertThat(bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON,
            "1 g/125 mg").strengthGiven()).isEqualTo("1000/125 mg");
        assertThat(bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON,
            "500 mg + 125 mg").strengthGiven()).isEqualTo("500/125 mg");
        assertThat(bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON,
            "0,5 g").strengthGiven()).isEqualTo("500 mg");
        assertThat(bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON,
            "120 mg/5 mL").strengthGiven()).isEqualTo("120 mg/5 ml");
    }

    @Test
    void theLineOfTheDoseIsFoundAgainForTheHistoryInWhateverLanguageItWasWritten() {
        Prescription rx = order("Paracétamol 1 g", tablet.getId());
        StrengthConflictAtBedside.Acknowledgement ack =
            bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON, "500 mg");
        LocaleContextHolder.setLocale(Locale.FRENCH);
        String written = StrengthConflictAtBedside.withRecordLine("Donné avec de l'eau", ack, 2000, "note");
        LocaleContextHolder.setLocale(Locale.ENGLISH);

        String line = StrengthConflictAtBedside.recordLineOf(written);

        // The line is the first of the notes, shown as it was written, whatever the reader's language.
        assertThat(line).startsWith("Écart de dosage").contains("500 mg").contains(REASON)
            .doesNotContain("Donné avec de l'eau");
        assertThat(StrengthConflictAtBedside.recordLineOf(null)).isNull();
        assertThat(StrengthConflictAtBedside.recordLineOf("  ")).isNull();
    }

    /** Review: a reason typed on several lines is all kept, on the one line of the dose. */
    @Test
    void aReasonTypedOnSeveralLinesIsKeptWholeOnTheLineOfTheDose() {
        Prescription rx = order("Paracétamol 1 g", tablet.getId());

        StrengthConflictAtBedside.Acknowledgement ack = bedside.requireAcknowledged(rx,
            MedicationAdministrationStatus.GIVEN, "Seuls des 500 mg en stock\r\n  deux donnés \n\nprescripteur appelé", "500 mg");

        assertThat(ack.reason()).isEqualTo("Seuls des 500 mg en stock deux donnés prescripteur appelé");
        String written = StrengthConflictAtBedside.withRecordLine("Donné avec de l'eau", ack, 2000, "note");
        assertThat(StrengthConflictAtBedside.recordLineOf(written)).contains("Seuls des 500 mg en stock")
            .contains("deux donnés").contains("prescripteur appelé").doesNotContain("Donné avec de l'eau");
        assertThat(written.lines().count()).isEqualTo(2);
        // Line breaks are no reason: ten characters are still asked.
        assertThatThrownBy(() -> bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN,
            "stock\n\n\n\n\n\nbas", "500 mg"))
            .isInstanceOfSatisfying(FieldBusinessException.class, refusal ->
                assertThat(refusal.getField()).isEqualTo(StrengthConflictAtBedside.REASON_FIELD));
    }

    /**
     * Review: an actor who acts at no hospital (a super-admin with a care role). The audit is written at the
     * order's hospital, as the notice is, so the dose history, which reads the audit there, finds it.
     */
    @Test
    void theAuditOfAnActorWithNoHospitalIsWrittenAtTheOrdersHospital() {
        Prescription rx = order("Paracétamol 1 g", tablet.getId());
        rx.setStaff(staffOf(UUID.randomUUID()));
        StrengthConflictAtBedside.Acknowledgement ack =
            bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON, "500 mg");

        bedside.recordAfterCommit(ack, rx, UUID.randomUUID(), null, UUID.randomUUID());

        ArgumentCaptor<AuditEventRequestDTO> event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(event.capture());
        assertThat(event.getValue().getHospitalId()).isEqualTo(hospital.getId());
        // The acting hospital, when there is one, is still the one written.
        UUID acting = UUID.randomUUID();
        bedside.recordAfterCommit(ack, rx, UUID.randomUUID(), acting, UUID.randomUUID());
        verify(audit, times(2)).logEvent(event.capture());
        assertThat(event.getValue().getHospitalId()).isEqualTo(acting);
    }

    /** The rest of a dose's notes after the acknowledgement's line: shown as the note, so nothing is read twice. */
    @Test
    void theRestOfTheNoteIsWhatFollowsTheLine() {
        assertThat(StrengthConflictAtBedside.afterRecordLine("ligne\nDonné avec de l'eau\nrevu à 10 h"))
            .isEqualTo("Donné avec de l'eau\nrevu à 10 h");
        assertThat(StrengthConflictAtBedside.afterRecordLine("ligne seule")).isNull();
        assertThat(StrengthConflictAtBedside.afterRecordLine(" ")).isNull();
        assertThat(StrengthConflictAtBedside.afterRecordLine(null)).isNull();
    }

    /** Review: which doses were acknowledged is asked of the audit, for the whole list at once, at the hospital. */
    @Test
    void theAcknowledgedDosesAreThoseTheAuditRecordedAtTheHospital() {
        com.example.hms.repository.AuditEventLogRepository rows = mock(com.example.hms.repository.AuditEventLogRepository.class);
        UUID acknowledged = UUID.randomUUID();
        UUID ordinary = UUID.randomUUID();
        when(rows.findResourceIdsOfEventAtHospital(AuditEventType.MEDICATION_ADMINISTERED_DESPITE_STRENGTH_CONFLICT,
            "MEDICATION_ADMINISTRATION", java.util.Set.of(acknowledged.toString(), ordinary.toString()), hospital.getId()))
            .thenReturn(List.of(acknowledged.toString(), UUID.randomUUID().toString()));

        // No audit rows to read, no hospital, no dose: nothing is said to be acknowledged, and nothing is asked.
        assertThat(bedside.acknowledgedAmong(List.of(acknowledged), hospital.getId())).isEmpty();
        bedside.setAuditRows(rows);
        assertThat(bedside.acknowledgedAmong(List.of(acknowledged, ordinary), null)).isEmpty();
        assertThat(bedside.acknowledgedAmong(List.of(), hospital.getId())).isEmpty();
        verify(rows, never()).findResourceIdsOfEventAtHospital(any(), any(), any(), any());

        // One statement for the list; an id that was not asked is not answered.
        assertThat(bedside.acknowledgedAmong(List.of(acknowledged, ordinary), hospital.getId()))
            .containsExactly(acknowledged);
        verify(rows, times(1)).findResourceIdsOfEventAtHospital(any(), any(), any(), any());
    }

    /** The in-basket's own rule: one item per reference, type and recipient, whatever its status. */
    private com.example.hms.service.InBasketService inBasketWithItsDeduplication(List<com.example.hms.model.InBasketItem> filed) {
        com.example.hms.repository.InBasketItemRepository items = mock(com.example.hms.repository.InBasketItemRepository.class);
        com.example.hms.repository.UserRepository users = mock(com.example.hms.repository.UserRepository.class);
        com.example.hms.repository.HospitalRepository hospitals = mock(com.example.hms.repository.HospitalRepository.class);
        when(items.existsByReferenceIdAndReferenceTypeAndRecipientUser_Id(any(), any(), any())).thenAnswer(call ->
            filed.stream().anyMatch(item -> item.getReferenceId().equals(call.getArgument(0))
                && item.getReferenceType().equals(call.getArgument(1))
                && item.getRecipientUser().getId().equals(call.getArgument(2))));
        when(items.save(any(com.example.hms.model.InBasketItem.class))).thenAnswer(call -> {
            filed.add(call.getArgument(0));
            return call.getArgument(0);
        });
        when(users.findById(any())).thenAnswer(call -> {
            com.example.hms.model.User user = new com.example.hms.model.User();
            user.setId(call.getArgument(0));
            return Optional.of(user);
        });
        when(hospitals.findClinicalById(hospital.getId())).thenReturn(Optional.of(hospital));
        return new com.example.hms.service.impl.InBasketServiceImpl(items, users, hospitals,
            mock(com.example.hms.repository.PatientRepository.class),
            mock(com.example.hms.repository.EncounterRepository.class),
            mock(com.example.hms.mapper.InBasketMapper.class),
            mock(com.example.hms.repository.LabResultRepository.class), null);
    }

    @Test
    void everyDoseGivenIsToldNotOnlyTheFirstOfTheOrder() {
        List<com.example.hms.model.InBasketItem> filed = new java.util.ArrayList<>();
        bedside.setNotices(inBasketWithItsDeduplication(filed));
        Prescription rx = order("Paracétamol 1 g", tablet.getId());
        UUID prescriber = UUID.randomUUID();
        rx.setStaff(staffOf(prescriber));
        UUID firstDose = UUID.randomUUID();
        UUID secondDose = UUID.randomUUID();

        bedside.recordAfterCommit(bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON, "500 mg"),
            rx, UUID.randomUUID(), hospital.getId(), firstDose);
        // The second dose, at another strength, and with no acting hospital on the call.
        bedside.recordAfterCommit(bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON, "250 mg"),
            rx, UUID.randomUUID(), null, secondDose);
        // The same dose told again is the one case that files nothing more.
        bedside.recordAfterCommit(bedside.requireAcknowledged(rx, MedicationAdministrationStatus.GIVEN, REASON, "250 mg"),
            rx, UUID.randomUUID(), hospital.getId(), secondDose);

        assertThat(filed).extracting(com.example.hms.model.InBasketItem::getReferenceId)
            .containsExactly(firstDose, secondDose);
        assertThat(filed).allSatisfy(item -> {
            assertThat(item.getRecipientUser().getId()).isEqualTo(prescriber);
            assertThat(item.getReferenceType()).isEqualTo(StrengthConflictAtBedside.NOTICE_REFERENCE_TYPE);
            assertThat(item.getHospital()).isSameAs(hospital);
        });
        assertThat(filed.get(1).getBody()).contains("250 mg");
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
        assertThat(notice.getValue().getReferenceId()).as("the dose, not the order").isEqualTo(doseId);
        // The notice states both strengths and the one given; the nurse's free text stays on the dose's line.
        assertThat(notice.getValue().getBodyArgs()).contains("1000 mg", "500 mg")
            .noneMatch(arg -> String.valueOf(arg).contains("en stock") || String.valueOf(arg).contains("deux donnés"));
        for (java.util.Locale language : java.util.List.of(java.util.Locale.ENGLISH, java.util.Locale.FRENCH,
                java.util.Locale.forLanguageTag("es"))) {
            String body = com.example.hms.utility.MessageUtil.resolveOrNull(language, StrengthConflictAtBedside.NOTICE_BODY_KEY,
                notice.getValue().getBodyArgs());
            assertThat(body).as(language.toString()).contains("1000 mg").contains("500 mg")
                .doesNotContain("{").doesNotContain("en stock").doesNotContain("deux donnés");
        }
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
