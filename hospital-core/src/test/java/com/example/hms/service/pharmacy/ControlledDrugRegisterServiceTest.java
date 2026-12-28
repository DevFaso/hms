package com.example.hms.service.pharmacy;

import com.example.hms.enums.StockTransactionType;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.payload.dto.pharmacy.ControlledRegisterDTO;
import com.example.hms.payload.dto.pharmacy.ControlledRegisterDrugDTO;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA D967: the controlled-drug register - per drug, a running balance from
 * the ledger, the patient and prescriber of a dispense and of a return booked
 * against it, the recorder and the witness; scoped to the caller's hospital;
 * exported in French.
 */
class ControlledDrugRegisterServiceTest {

    private final MessageSource previous =
            (MessageSource) ReflectionTestUtils.getField(MessageUtil.class, "messageSource");
    private final PharmacyRepository pharmacies = mock(PharmacyRepository.class);
    private final InventoryItemRepository items = mock(InventoryItemRepository.class);
    private final StockTransactionRepository ledger = mock(StockTransactionRepository.class);
    private final DispenseRepository dispenses = mock(DispenseRepository.class);
    private final PrescriptionRepository prescriptions = mock(PrescriptionRepository.class);
    private final RoleValidator roleValidator = mock(RoleValidator.class);
    private final com.example.hms.repository.MedicationAdministrationRecordRepository administrations =
            mock(com.example.hms.repository.MedicationAdministrationRecordRepository.class);
    private final com.example.hms.repository.UserRepository users =
            mock(com.example.hms.repository.UserRepository.class);
    private final ControlledDrugRegisterService service = new ControlledDrugRegisterService(
            pharmacies, items, ledger, dispenses, prescriptions, roleValidator, administrations, users);

    private final UUID hospitalId = UUID.randomUUID();
    // The period is the current month on the hospital's clock: "covers today" is
    // read against the real date, so a fixed month turns this test red when it ends.
    private final LocalDate to = LocalDate.now(com.example.hms.utility.HospitalTime.zoneOf(null))
            .with(java.time.temporal.TemporalAdjusters.lastDayOfMonth());
    private final LocalDate from = to.withDayOfMonth(1);
    private Pharmacy pharmacy;
    private InventoryItem morphine;
    private InventoryItem paracetamol;
    private Prescription rx;
    private User pharmacist;
    private User witness;

    @BeforeEach
    void setUp() {
        ReloadableResourceBundleMessageSource messageSource = new ReloadableResourceBundleMessageSource();
        messageSource.setBasenames(com.example.hms.config.MessageBundles.basenames());
        messageSource.setDefaultEncoding("UTF-8");
        messageSource.setFallbackToSystemLocale(false);
        messageSource.setAlwaysUseMessageFormat(true);
        MessageUtil.setMessageSource(messageSource);
        LocaleContextHolder.setLocale(Locale.FRENCH);

        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        pharmacy = Pharmacy.builder().hospital(hospital).name("Pharmacie centrale").build();
        pharmacy.setId(UUID.randomUUID());
        morphine = item("Morphine", true);
        paracetamol = item("Paracétamol", false);

        Patient patient = new Patient();
        patient.setFirstName("Awa");
        patient.setLastName("Sanou");
        User doctor = user("Issa", "Kaboré");
        Staff staff = new Staff();
        staff.setUser(doctor);
        rx = new Prescription();
        // A prescription always has its hospital (NOT NULL); the register shows only its own hospital's.
        rx.setHospital(hospital);
        rx.setId(UUID.randomUUID());
        rx.setPatient(patient);
        rx.setStaff(staff);
        pharmacist = user("Mariam", "Traoré");
        witness = user("Paul", "Zongo");

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(pharmacies.findById(pharmacy.getId())).thenReturn(Optional.of(pharmacy));
        when(items.findAllWithCatalogItemByPharmacyId(pharmacy.getId())).thenReturn(List.of(morphine, paracetamol));
    }

    @AfterEach
    void tearDown() {
        MessageUtil.setMessageSource(previous);
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void eachControlledDrugCarriesItsRunningBalanceAndThePeopleOfEveryMovement() {
        stubLedger();

        ControlledRegisterDTO register = service.register(pharmacy.getId(), null, from, to);

        assertThat(register.drugs()).extracting(ControlledRegisterDrugDTO::medicationName)
                .containsExactly("Morphine 10 mg");
        ControlledRegisterDrugDTO drug = register.drugs().get(0);
        assertThat(drug.openingBalance()).isEqualByComparingTo("70");
        assertThat(drug.entries()).extracting(e -> e.balanceAfter().stripTrailingZeros().toPlainString())
                .containsExactly("90", "88", "89");
        var dispense = drug.entries().get(1);
        assertThat(dispense.movementType()).isEqualTo("DISPENSE");
        assertThat(dispense.quantity()).isEqualByComparingTo("-2");
        assertThat(dispense.patientName()).isEqualTo("Awa Sanou");
        assertThat(dispense.prescriberName()).isEqualTo("Issa Kaboré");
        assertThat(dispense.recordedBy()).isEqualTo("Mariam Traoré");
        assertThat(dispense.witnessedBy()).isEqualTo("Paul Zongo");
        assertThat(dispense.lotNumber()).isEqualTo("R16-MOR-01");
        assertThat(dispense.reason()).isEqualTo("Délivrance sur ordonnance");
        var back = drug.entries().get(2);
        assertThat(back.patientName()).isEqualTo("Awa Sanou");
        assertThat(drug.closingBalance()).isEqualByComparingTo("89");
    }

    /**
     * Review of #975: the shelf count is today's, so it is reported only when
     * the period reaches today; a register of a past quarter compares nothing
     * and flags no false discrepancy.
     */
    @Test
    void theShelfCountIsReportedOnlyWhenThePeriodCoversToday() {
        stubLedger();

        ControlledRegisterDrugDTO current = service.register(pharmacy.getId(), null, from, to).drugs().get(0);
        assertThat(current.quantityOnHand()).isEqualByComparingTo("89");

        LocalDate pastFrom = from.minusMonths(6);
        LocalDate pastTo = to.minusMonths(6);
        ControlledRegisterDrugDTO past = service.register(pharmacy.getId(), null, pastFrom, pastTo).drugs().get(0);
        assertThat(past.quantityOnHand()).isNull();
        assertThat(past.closingBalance()).isNotNull();
    }

    @Test
    void anotherHospitalsPharmacyIsNotFoundAndItsLedgerIsNeverRead() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        UUID pharmacyId = pharmacy.getId();
        assertThatThrownBy(() -> service.register(pharmacyId, null, from, to))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(ledger, never()).findRegisterRows(any(), any(), any(), any());
    }

    @Test
    void aDrugThatIsNotControlledHasNoRegister() {
        UUID pharmacyId = pharmacy.getId();
        UUID itemId = paracetamol.getId();
        assertThatThrownBy(() -> service.register(pharmacyId, itemId, from, to))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    /** Review of #975: both ends of the period count, and exactly 366 days is still a register. */
    @Test
    void aPeriodOfExactly366DaysIsAccepted() {
        stubLedger();
        LocalDate day366 = from.plusDays(365);

        assertThat(service.register(pharmacy.getId(), null, from, day366).drugs()).isNotEmpty();
    }

    /**
     * Sonar S2259 (round 30): a missing start or end ends at the refusal, named
     * by field, before the period checks read either end.
     */
    @Test
    void aMissingEndOfThePeriodIsRefusedByFieldBeforeAnyPeriodCheck() {
        UUID pharmacyId = pharmacy.getId();
        assertThatThrownBy(() -> service.register(pharmacyId, null, from, null))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .extracting("messageKey").isEqualTo("pharmacy.register.toRequired");
        assertThatThrownBy(() -> service.register(pharmacyId, null, null, to))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .extracting("messageKey").isEqualTo("pharmacy.register.fromRequired");
        assertThatThrownBy(() -> service.register(pharmacyId, null, null, null))
                .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                    e -> assertThat(e.getFieldErrors()).containsOnlyKeys("from", "to"));
    }

    @Test
    void aBackwardsOrOverlongPeriodIsRefused() {
        UUID pharmacyId = pharmacy.getId();
        LocalDate overlong = from.plusDays(400);
        assertThatThrownBy(() -> service.register(pharmacyId, null, to, from))
                .isInstanceOf(BusinessException.class)
                .extracting("messageKey").isEqualTo("pharmacy.register.periodInvalid");
        assertThatThrownBy(() -> service.register(pharmacyId, null, from, overlong))
                .isInstanceOf(BusinessException.class)
                .extracting("messageKey").isEqualTo("pharmacy.register.periodTooLong");
        // Both ends count: 366 days is the longest period, 367 is refused.
        LocalDate day367 = from.plusDays(366);
        assertThatThrownBy(() -> service.register(pharmacyId, null, from, day367))
                .isInstanceOf(BusinessException.class)
                .extracting("messageKey").isEqualTo("pharmacy.register.periodTooLong");
    }

    @Test
    void theCsvIsInFrenchWithOneLinePerMovement() {
        stubLedger();

        String csv = new String(service.exportCsv(pharmacy.getId(), null, from, to), StandardCharsets.UTF_8);

        assertThat(csv).startsWith("﻿Médicament;Date et heure;Mouvement;Quantité;Lot;Solde;Patient;"
                + "Prescripteur;Saisi par;Témoin;Motif")
                .contains("Morphine 10 mg;;Solde d’ouverture;;;70")
                .containsPattern(";Dispensation;-2;R16-MOR-01;88;([^;\\r\\n]+;){4}");
        assertThat(csv.split("\r\n")).hasSize(5);
    }

    @Test
    void thePdfIsTheRegisterInFrench() throws Exception {
        stubLedger();

        byte[] pdf = service.exportPdf(pharmacy.getId(), null, from, to);

        try (PDDocument doc = PDDocument.load(pdf)) {
            String text = new PDFTextStripper().getText(doc);
            assertThat(text).contains("Registre des stupéfiants").contains("Pharmacie centrale")
                    .contains("Morphine 10 mg").contains("Awa Sanou").contains("Paul Zongo");
        }
    }

    /**
     * Review of #975: an id typed into an adjustment, transfer or return reason
     * never names a patient on the register; only the system-written dispense
     * reason (and the validated dispense reference) do.
     */
    @Test
    void aPrescriptionIdTypedIntoAReasonNamesNobody() {
        StockTransaction typed = StockTransaction.builder().transactionType(StockTransactionType.ADJUSTMENT)
                .reason("DAMAGE: for prescription " + UUID.randomUUID()).build();
        StockTransaction returned = StockTransaction.builder().transactionType(StockTransactionType.RETURN)
                .reason("RETURN for prescription " + UUID.randomUUID()).referenceId(UUID.randomUUID()).build();
        UUID rxId = UUID.randomUUID();
        StockTransaction dispensed = StockTransaction.builder().transactionType(StockTransactionType.DISPENSE)
                .reason("Dispense for prescription " + rxId).build();

        assertThat(ControlledDrugRegisterService.systemPrescriptionIdOf(typed)).isNull();
        assertThat(ControlledDrugRegisterService.systemPrescriptionIdOf(returned)).isNull();
        assertThat(ControlledDrugRegisterService.systemPrescriptionIdOf(dispensed)).isEqualTo(rxId);
    }

    /** Review of #975: another hospital's prescription is not shown on this register. */
    @Test
    void aPrescriptionOfAnotherHospitalIsNotShown() {
        stubLedger();
        com.example.hms.model.Hospital elsewhere = new com.example.hms.model.Hospital();
        elsewhere.setId(UUID.randomUUID());
        rx.setHospital(elsewhere);

        ControlledRegisterDrugDTO drug = service.register(pharmacy.getId(), null, from, to).drugs().get(0);

        assertThat(drug.entries()).isNotEmpty().allSatisfy(e -> {
            assertThat(e.patientName()).isNull();
            assertThat(e.prescriberName()).isNull();
        });
    }

    @Test
    void aCellThatLooksLikeAFormulaIsNeutralised() {
        assertThat(ControlledDrugRegisterService.csvCell("=HYPERLINK(\"x\")")).isEqualTo("\"'=HYPERLINK(\"\"x\"\")\"");
        assertThat(ControlledDrugRegisterService.csvCell("-2")).isEqualTo("-2");
        // Review of #975: a leading tab is a formula trigger in spreadsheet imports too.
        assertThat(ControlledDrugRegisterService.csvCell("\t=HYPERLINK(\"x\")")).startsWith("\"'\t=");
        assertThat(ControlledDrugRegisterService.csvCell("\r+1")).startsWith("\"'\r+");
        assertThat(ControlledDrugRegisterService.csvCell("a;b")).isEqualTo("\"a;b\"");
    }

    @Test
    void theLedgersEnglishReasonsReadInFrench() {
        assertThat(ControlledDrugRegisterService.reasonText(Locale.FRENCH, "RETURN ref D-1234")).isEqualTo("Retour, réf. D-1234");
        assertThat(ControlledDrugRegisterService.reasonText(Locale.FRENCH, "DAMAGE: ampoule cassée"))
                .isEqualTo("Détérioré : ampoule cassée");
        assertThat(ControlledDrugRegisterService.reasonText(Locale.FRENCH, "Stock receipt: lot L1")).isEqualTo("Réception, lot L1");
        assertThat(ControlledDrugRegisterService.reasonText(Locale.FRENCH, "Comptage du soir")).isEqualTo("Comptage du soir");
    }

    /**
     * QA D1051: the register printed "Retour, réf. lot LOT-A-R17-01b 2026-10-28
     * 23:58" (a raw ISO minute, and "lot" untranslated in Spanish) and
     * "Damaged : ..." with a French space in English and Spanish.
     */
    @Test
    void aReturnAgainstAFillAndAnAdjustmentReadInTheReadersLanguage_D1051() {
        String fr = ControlledDrugRegisterService.reasonText(Locale.FRENCH, "RETURN ref LOT-A-R17-01b 2026-10-28T23:58");
        assertThat(fr).startsWith("Retour, réf. lot LOT-A-R17-01b délivré le ").doesNotContain("2026-10-28");
        String legacy = ControlledDrugRegisterService.reasonText(Locale.forLanguageTag("es"),
                "RETURN ref lot LOT-A-R17-01b 2026-10-28 23:58");
        assertThat(legacy).startsWith("Devolución, ref. lote LOT-A-R17-01b").doesNotContain("2026-10-28")
                .doesNotContain(" lot ");
        assertThat(ControlledDrugRegisterService.reasonText(Locale.ENGLISH, "DAMAGE: broken vial"))
                .doesNotContain(" : ").contains(": broken vial");
        assertThat(ControlledDrugRegisterService.reasonText(Locale.FRENCH, "RETURN ref QA-RET-001"))
                .isEqualTo("Retour, réf. QA-RET-001");
    }

    /**
     * QA D1084: the return reason printed the fill minute as stored (server
     * UTC, 17:09) while the row time was shown local (13:09). It is now on the
     * hospital wall clock, and the screen also gets the lot and the stored
     * minute to word it on the reader clock, as the row time is.
     */
    @Test
    void aReturnReasonNamesTheFillTimeOnTheHospitalClock_D1084() {
        java.time.ZoneId hospitalZone = java.time.ZoneId.of(
                "Asia/Tokyo".equals(java.time.ZoneId.systemDefault().getId()) ? "America/Santo_Domingo" : "Asia/Tokyo");
        java.time.LocalDateTime stored = java.time.LocalDateTime.of(2026, 10, 30, 17, 9);
        java.time.LocalDateTime local = stored.atZone(java.time.ZoneId.systemDefault())
                .withZoneSameInstant(hospitalZone).toLocalDateTime();
        // QA D1266: French joins the date and the time with a comma ("31/10/2026, 06:09").
        String expectedTime = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy, HH:mm").format(local);

        String fr = ControlledDrugRegisterService.reasonText(Locale.FRENCH, "RETURN ref LOT-A-R18-01b 2026-10-30T17:09", hospitalZone);

        assertThat(fr).endsWith(expectedTime);
        ControlledDrugRegisterService.FillRef fill = ControlledDrugRegisterService.fillRef("RETURN ref LOT-A-R18-01b 2026-10-30T17:09");
        assertThat(fill.lot()).isEqualTo("LOT-A-R18-01b");
        assertThat(fill.at()).isEqualTo(stored);
        assertThat(ControlledDrugRegisterService.fillRef("RETURN ref QA-RET-001")).isNull();
    }

    /**
     * QA D3415 (r70): a controlled return goes to quarantine (RETURN then QUARANTINE, the stock balance unchanged)
     * and its destruction moves only the quarantine; both read in French, with the quarantine balance.
     */
    @Test
    void aQuarantinedReturnAndItsDestructionAreInTheRegister() throws Exception {
        when(ledger.sumByItemAndTypeBefore(eq(List.of(morphine.getId())), any())).thenReturn(List.<Object[]>of(
                new Object[] {morphine.getId(), StockTransactionType.RECEIPT, new BigDecimal("20")},
                new Object[] {morphine.getId(), StockTransactionType.QUARANTINE, new BigDecimal("2")},
                new Object[] {morphine.getId(), StockTransactionType.DESTRUCTION, new BigDecimal("1")}));
        StockLot lot = StockLot.builder().inventoryItem(morphine).lotNumber("R70-MOR-01").build();
        UUID dispenseId = UUID.randomUUID();
        StockTransaction back = tx(StockTransactionType.RETURN, "1", "RETURN ref D-abcdef12", lot, 1);
        back.setReferenceId(dispenseId);
        StockTransaction aside = tx(StockTransactionType.QUARANTINE, "1", StockQuarantine.REASON_PREFIX + "INTACT",
                lot, 2);
        aside.setReferenceId(dispenseId);
        aside.setWitnessedByUser(witness);
        StockTransaction destroyed = tx(StockTransactionType.DESTRUCTION, "2",
                QuarantineDestructionService.REASON_PREFIX + "incinéré", lot, 3);
        destroyed.setWitnessedByUser(witness);
        when(ledger.findRegisterRows(eq(List.of(morphine.getId())), any(), any(), any()))
                .thenReturn(List.of(back, aside, destroyed));
        Dispense dispense = new Dispense();
        dispense.setId(dispenseId);
        dispense.setPrescription(rx);
        when(dispenses.findAllById(any())).thenReturn(List.of(dispense));

        ControlledRegisterDrugDTO drug = service.register(pharmacy.getId(), null, from, to).drugs().get(0);

        assertThat(drug.openingBalance()).isEqualByComparingTo("18");
        assertThat(drug.entries()).extracting(e -> e.balanceAfter().stripTrailingZeros().toPlainString())
                .containsExactly("19", "18", "18");
        var quarantined = drug.entries().get(1);
        assertThat(quarantined.patientName()).isEqualTo("Awa Sanou");
        assertThat(quarantined.quarantineQuantity()).isEqualByComparingTo("1");
        assertThat(quarantined.quarantineAfter()).isEqualByComparingTo("2");
        assertThat(quarantined.reason()).isEqualTo("Mis en quarantaine, pas remis en vente (intact)");
        var destruction = drug.entries().get(2);
        assertThat(destruction.quantity()).isEqualByComparingTo("0");
        assertThat(destruction.quarantineQuantity()).isEqualByComparingTo("-2");
        assertThat(destruction.reason()).isEqualTo("Détruit : incinéré");
        assertThat(drug.entries().get(0).quarantineQuantity()).isNull();
        assertThat(drug.inQuarantine()).isEqualByComparingTo("0");

        byte[] pdf = service.exportPdf(pharmacy.getId(), null, from, to);
        try (PDDocument doc = PDDocument.load(pdf)) {
            assertThat(new PDFTextStripper().getText(doc)).contains("Destruction").contains("Quarantaine");
        }
        // Review of #1285 (Rex): the export keeps the destroyed amount, from the quarantine.
        String csv = new String(service.exportCsv(pharmacy.getId(), null, from, to),
                java.nio.charset.StandardCharsets.UTF_8);
        assertThat(csv).contains("0 (quarantaine -2, puis 0)").contains("-1 (quarantaine +1, puis 2)");
    }

    @Test
    void frenchExportsUseDecimalCommasForMovementsAndBalances() throws Exception {
        when(ledger.sumByItemAndTypeBefore(eq(List.of(morphine.getId())), any())).thenReturn(List.<Object[]>of(
                new Object[] {morphine.getId(), StockTransactionType.RECEIPT, new BigDecimal("3.25")}));
        when(ledger.findRegisterRows(eq(List.of(morphine.getId())), any(), any(), any()))
                .thenReturn(List.of(tx(StockTransactionType.RECEIPT, "0.50", null, null, 1)));

        String csv = new String(service.exportCsv(pharmacy.getId(), null, from, to),
                java.nio.charset.StandardCharsets.UTF_8);
        assertThat(csv).contains(";3,25;").contains(";0,5;;3,75;");
        try (PDDocument doc = PDDocument.load(service.exportPdf(pharmacy.getId(), null, from, to))) {
            assertThat(new PDFTextStripper().getText(doc)).contains("3,25", "0,5", "3,75");
        }
    }

    @Test
    void theQuarantineBalanceIsPrintedWhenUnitsWaitForDestruction() throws Exception {
        when(ledger.sumByItemAndTypeBefore(eq(List.of(morphine.getId())), any())).thenReturn(List.<Object[]>of(
                new Object[] {morphine.getId(), StockTransactionType.QUARANTINE, new BigDecimal("3")}));
        when(ledger.findRegisterRows(eq(List.of(morphine.getId())), any(), any(), any())).thenReturn(List.of());

        byte[] pdf = service.exportPdf(pharmacy.getId(), null, from, to);

        try (PDDocument doc = PDDocument.load(pdf)) {
            assertThat(new PDFTextStripper().getText(doc)).contains("En quarantaine en fin de période : 3");
        }
    }

    @Test
    void aCancelledFillNotPutBackOnSaleReadsInFrench() {
        assertThat(ControlledDrugRegisterService.reasonText(Locale.FRENCH,
                PreparedFillVoider.NOT_FOR_SALE_PREFIX + ": DAMAGED"))
                .isEqualTo("Délivrance annulée, pas remise en vente");
        assertThat(ControlledDrugRegisterService.reasonText(Locale.FRENCH, StockQuarantine.REASON_PREFIX + "ODD"))
                .isEqualTo("Mis en quarantaine, pas remis en vente (ODD)");
        assertThat(ControlledDrugRegisterService.quarantineReasonText(Locale.FRENCH, "RETURN ref X")).isNull();
    }

    private void stubLedger() {
        when(ledger.sumByItemAndTypeBefore(eq(List.of(morphine.getId())), any())).thenReturn(List.of(
                new Object[] {morphine.getId(), StockTransactionType.RECEIPT, new BigDecimal("100")},
                new Object[] {morphine.getId(), StockTransactionType.DISPENSE, new BigDecimal("30")}));
        StockLot lot = StockLot.builder().inventoryItem(morphine).lotNumber("R16-MOR-01").build();
        StockTransaction receipt = tx(StockTransactionType.RECEIPT, "20", "Stock receipt: lot R16-MOR-01", lot, 1);
        StockTransaction fill = tx(StockTransactionType.DISPENSE, "2", "Dispense for prescription " + rx.getId(), lot, 2);
        fill.setWitnessedByUser(witness);
        UUID dispenseId = UUID.randomUUID();
        StockTransaction back = tx(StockTransactionType.RETURN, "1", "RETURN ref D-abcdef12", lot, 3);
        back.setReferenceId(dispenseId);
        back.setWitnessedByUser(witness);
        when(ledger.findRegisterRows(eq(List.of(morphine.getId())), any(), any(), any()))
                .thenReturn(List.of(receipt, fill, back));
        when(prescriptions.findAllById(any())).thenReturn(List.of(rx));
        Dispense dispense = new Dispense();
        dispense.setId(dispenseId);
        dispense.setPrescription(rx);
        when(dispenses.findAllById(any())).thenReturn(List.of(dispense));
    }

    private StockTransaction tx(StockTransactionType type, String qty, String reason, StockLot lot, int hour) {
        StockTransaction t = StockTransaction.builder().inventoryItem(morphine).transactionType(type)
                .quantity(new BigDecimal(qty)).reason(reason).stockLot(lot).performedByUser(pharmacist).build();
        t.setId(UUID.randomUUID());
        t.setCreatedAt(from.plusDays(26).atTime(hour, 0));
        return t;
    }

    private InventoryItem item(String name, boolean controlled) {
        MedicationCatalogItem med = new MedicationCatalogItem();
        med.setId(UUID.randomUUID());
        med.setNameFr(name);
        med.setStrength("10");
        med.setStrengthUnit("mg");
        med.setControlled(controlled);
        InventoryItem item = InventoryItem.builder().pharmacy(pharmacy).medicationCatalogItem(med)
                .quantityOnHand(new BigDecimal("89")).unit("ampoule").build();
        item.setId(UUID.randomUUID());
        return item;
    }

    private static User user(String first, String last) {
        User u = new User();
        u.setId(UUID.randomUUID());
        u.setFirstName(first);
        u.setLastName(last);
        return u;
    }

    /** QA R97-28: the discarded remainder of a dose is a register line that moves no stock and reads balanced. */
    @Test
    void aDiscardedRemainderMovesNoStockAndReadsGivenPlusDiscardedEqualsDrawn() {
        assertThat(ControlledDrugRegisterService.signed(
            com.example.hms.enums.StockTransactionType.ADMINISTRATION_WASTE, new java.math.BigDecimal("0.50")))
            .isEqualByComparingTo("0");
        String reason = "Administration waste for prescription " + java.util.UUID.randomUUID() + ": drawn 1.00, given 0.50";
        assertThat(ControlledDrugRegisterService.reasonText(Locale.FRENCH, reason))
            .isEqualTo("Reste jeté à l’administration : 0,5 (prélevé 1, administré 0,5)");
        com.example.hms.model.pharmacy.StockTransaction row = new com.example.hms.model.pharmacy.StockTransaction();
        row.setTransactionType(com.example.hms.enums.StockTransactionType.ADMINISTRATION_WASTE);
        row.setReason(reason);
        assertThat(ControlledDrugRegisterService.systemPrescriptionIdOf(row)).isNotNull();
        // A person's words on another movement never put a patient on the register.
        row.setTransactionType(com.example.hms.enums.StockTransactionType.ADJUSTMENT);
        assertThat(ControlledDrugRegisterService.systemPrescriptionIdOf(row)).isNull();
    }

    /** A dose of {@code order} with half an ampoule discarded and no ledger row, given by Fanta Diallo. */
    private com.example.hms.model.MedicationAdministrationRecord wasteOf(Prescription order, String medicine) {
        com.example.hms.model.MedicationAdministrationRecord dose = new com.example.hms.model.MedicationAdministrationRecord();
        dose.setId(UUID.randomUUID());
        dose.setAdministeredAt(from.atTime(9, 30));
        dose.setMedicationName(medicine);
        dose.setPrescription(order);
        dose.setPatient(order.getPatient());
        dose.setWitnessUser(witness);
        Staff nurse = new Staff();
        nurse.setUser(user("Fanta", "Diallo"));
        dose.setAdministeredByStaff(nurse);
        dose.setQuantityDrawn(new java.math.BigDecimal("1.00"));
        dose.setWasteQuantity(new java.math.BigDecimal("0.50"));
        return dose;
    }

    /** The names query answers for the accounts asked, as names only. */
    private void stubNames() {
        when(users.findClinicalActorNames(any())).thenAnswer(call -> {
            java.util.Collection<UUID> ids = call.getArgument(0);
            List<com.example.hms.repository.UserRepository.ClinicalActorName> found = new java.util.ArrayList<>();
            for (UUID id : ids) {
                boolean isWitness = id.equals(witness.getId());
                com.example.hms.repository.UserRepository.ClinicalActorName name =
                    mock(com.example.hms.repository.UserRepository.ClinicalActorName.class);
                when(name.getId()).thenReturn(id);
                when(name.getFirstName()).thenReturn(isWitness ? "Paul" : "Fanta");
                when(name.getLastName()).thenReturn(isWitness ? "Zongo" : "Diallo");
                found.add(name);
            }
            return found;
        });
    }

    /**
     * Review of #1638: a quantity discarded at administration that no lot could be attributed to is listed on
     * the register, the CSV and the PDF, read from the administration, with no lot and no balance. Drawn, given
     * and discarded each carry the unit on the exports, as on the screen.
     */
    @Test
    void aDiscardedQuantityWithNoLotIsListedForReconciliationOnTheScreenTheCsvAndThePdf() throws Exception {
        stubLedger();
        stubNames();
        rx.setQuantityUnit("mL");
        com.example.hms.model.MedicationAdministrationRecord dose = wasteOf(rx, "Morphine");
        when(administrations.findWasteWithoutLedgerRow(eq(hospitalId), eq(from.atStartOfDay()),
            eq(to.plusDays(1).atStartOfDay()), any())).thenReturn(List.of(dose));

        var register = service.register(pharmacy.getId(), null, from, to);

        assertThat(register.truncated()).isFalse();
        assertThat(register.unattributedWaste()).singleElement().satisfies(w -> {
            assertThat(w.administrationId()).isEqualTo(dose.getId());
            assertThat(w.unit()).isEqualTo("mL");
            assertThat(w.quantityDiscarded()).isEqualByComparingTo("0.5");
            assertThat(w.quantityGiven().add(w.quantityDiscarded())).isEqualByComparingTo(w.quantityDrawn());
            assertThat(w.patientName()).isEqualTo("Awa Sanou");
            assertThat(w.administeredBy()).isEqualTo("Fanta Diallo");
            assertThat(w.witnessedBy()).isEqualTo("Paul Zongo");
        });
        String csv = new String(service.exportCsv(pharmacy.getId(), null, from, to), StandardCharsets.UTF_8);
        assertThat(csv).contains(";Reste jeté à l’administration, sans lot attribué;0,5 mL;;;")
            .contains("Prélevé 1 mL, administré 0,5 mL. Aucun lot unique n’a pu être attribué : à rapprocher avec l’unité de soins.");
        try (PDDocument doc = PDDocument.load(service.exportPdf(pharmacy.getId(), null, from, to))) {
            String text = new PDFTextStripper().getText(doc).replaceAll("\\s+", " ");
            assertThat(text).contains("sans lot attribué").contains("Fanta Diallo")
                .contains("0,5 mL").contains("Prélevé 1 mL").contains("administré 0,5 mL");
        }
    }

    /**
     * Review of #1638: a register asked for one drug reads only the waste written on that drug's catalogue
     * entry, on the screen, the CSV and the PDF; the other drug's patient never appears, and the hospital-wide
     * read is not made.
     */
    @Test
    void aRegisterAskedForOneDrugNeverListsTheUnattributedWasteOfAnother() throws Exception {
        stubLedger();
        stubNames();
        InventoryItem fentanyl = item("Fentanyl", true);
        when(items.findAllWithCatalogItemByPharmacyId(pharmacy.getId())).thenReturn(List.of(morphine, fentanyl));
        Patient other = new Patient();
        other.setFirstName("Moussa");
        other.setLastName("Ouattara");
        Prescription fentanylOrder = new Prescription();
        fentanylOrder.setId(UUID.randomUUID());
        fentanylOrder.setPatient(other);
        when(administrations.findWasteWithoutLedgerRow(any(), any(), any(), any()))
            .thenReturn(List.of(wasteOf(rx, "Morphine"), wasteOf(fentanylOrder, "Fentanyl")));
        when(administrations.findWasteWithoutLedgerRowOfCatalogItem(eq(hospitalId),
            eq(morphine.getMedicationCatalogItem().getId()), any(), any(), any()))
            .thenReturn(List.of(wasteOf(rx, "Morphine")));
        when(administrations.findWasteWithoutLedgerRowOfCatalogItem(eq(hospitalId),
            eq(fentanyl.getMedicationCatalogItem().getId()), any(), any(), any()))
            .thenReturn(List.of(wasteOf(fentanylOrder, "Fentanyl")));

        var register = service.register(pharmacy.getId(), morphine.getId(), from, to);
        String csv = new String(service.exportCsv(pharmacy.getId(), morphine.getId(), from, to), StandardCharsets.UTF_8);
        String pdf;
        try (PDDocument doc = PDDocument.load(service.exportPdf(pharmacy.getId(), morphine.getId(), from, to))) {
            pdf = new PDFTextStripper().getText(doc);
        }

        assertThat(register.unattributedWaste()).singleElement()
            .satisfies(w -> assertThat(w.patientName()).isEqualTo("Awa Sanou"));
        assertThat(csv).contains("sans lot attribué").doesNotContain("Ouattara").doesNotContain("Fentanyl");
        assertThat(pdf).contains("sans lot attribué").doesNotContain("Ouattara").doesNotContain("Fentanyl");
        org.mockito.Mockito.verify(administrations, org.mockito.Mockito.never())
            .findWasteWithoutLedgerRow(any(), any(), any(), any());
        // Every drug asked for: both are listed.
        assertThat(service.register(pharmacy.getId(), null, from, to).unattributedWaste()).hasSize(2);
    }

    /**
     * Review of #1638: one row more than the cap is asked for, so a cut list of unattributed waste is said,
     * whether or not the ledger rows were cut, and also when the pharmacy holds no controlled item.
     */
    @Test
    void moreUnattributedWasteThanTheCapIsReportedAsCut() {
        stubLedger();
        com.example.hms.model.MedicationAdministrationRecord dose = wasteOf(rx, "Morphine");
        List<com.example.hms.model.MedicationAdministrationRecord> tooMany =
            java.util.Collections.nCopies(ControlledDrugRegisterService.MAX_ROWS + 1, dose);
        org.mockito.ArgumentCaptor<org.springframework.data.domain.Pageable> page =
            org.mockito.ArgumentCaptor.forClass(org.springframework.data.domain.Pageable.class);
        when(administrations.findWasteWithoutLedgerRow(eq(hospitalId), any(), any(), page.capture()))
            .thenReturn(tooMany);

        var register = service.register(pharmacy.getId(), null, from, to);

        assertThat(page.getValue().getPageSize()).isEqualTo(ControlledDrugRegisterService.MAX_ROWS + 1);
        assertThat(register.truncated()).isTrue();
        assertThat(register.unattributedWaste()).hasSize(ControlledDrugRegisterService.MAX_ROWS);
        // The ledger itself was complete: its balances are still given.
        assertThat(register.drugs()).singleElement().satisfies(d -> assertThat(d.closingBalance()).isNotNull());

        when(items.findAllWithCatalogItemByPharmacyId(pharmacy.getId())).thenReturn(List.of(paracetamol));
        assertThat(service.register(pharmacy.getId(), null, from, to).truncated()).isTrue();

        when(administrations.findWasteWithoutLedgerRow(eq(hospitalId), any(), any(), any()))
            .thenReturn(java.util.Collections.nCopies(ControlledDrugRegisterService.MAX_ROWS, dose));
        assertThat(service.register(pharmacy.getId(), null, from, to).truncated()).isFalse();
    }

    /** A pharmacy with no controlled item still lists what was discarded at its hospital. */
    @Test
    void thePharmacyWithNoControlledItemStillListsTheUnattributedWasteOfItsHospital() {
        when(items.findAllWithCatalogItemByPharmacyId(pharmacy.getId())).thenReturn(List.of(paracetamol));
        com.example.hms.model.MedicationAdministrationRecord dose = new com.example.hms.model.MedicationAdministrationRecord();
        dose.setMedicationName("Morphine");
        dose.setWasteQuantity(new java.math.BigDecimal("0.50"));
        when(administrations.findWasteWithoutLedgerRow(eq(hospitalId), any(), any(), any())).thenReturn(List.of(dose));

        var register = service.register(pharmacy.getId(), null, from, to);

        assertThat(register.drugs()).isEmpty();
        assertThat(register.unattributedWaste()).singleElement().satisfies(w -> {
            assertThat(w.medicationName()).isEqualTo("Morphine");
            assertThat(w.quantityGiven()).isNull();
        });
    }
}
