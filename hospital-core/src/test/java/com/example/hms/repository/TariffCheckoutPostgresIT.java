package com.example.hms.repository;

import com.example.hms.enums.ImagingModality;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.PriceListCategory;
import com.example.hms.enums.PriceListLinkType;
import com.example.hms.event.EncounterCheckedOutEvent;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.Admission;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.Patient;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.billing.PriceListItemDTO;
import com.example.hms.payload.dto.billing.PriceListItemRequestDTO;
import com.example.hms.payload.dto.billing.PriceListPriceRequestDTO;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.InvoiceNumberAllocator;
import com.example.hms.service.billing.BedDaysChargeSource;
import com.example.hms.service.billing.ConsultationChargeSource;
import com.example.hms.service.billing.EncounterCheckoutChargeListener;
import com.example.hms.service.billing.ImagingOrderChargeSource;
import com.example.hms.service.billing.LabOrderChargeSource;
import com.example.hms.service.billing.PriceListLinks;
import com.example.hms.service.billing.PriceListService;
import com.example.hms.service.billing.ProcedureOrderChargeSource;
import com.example.hms.service.billing.TariffResolver;
import com.example.hms.service.billing.TransfusionChargeSource;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Billing-money plan PR 3 on real PostgreSQL built by Liquibase (V302 + V303): a checkout prices its draft from the
 * hospital's price list through the share-locked lookup, a replayed checkout event opens nothing new, a later price
 * never touches a posted line and prices the next day's visit, a version an invoice line copied is never corrected,
 * and the V303 constraints hold. The clinical side of the visit (encounter, orders, stay) is in memory; foreign keys
 * are off for the billing rows, whose patient and hospital say nothing here.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@org.springframework.context.annotation.Import(com.example.hms.security.EncryptionKeyHolder.class)
@org.junit.jupiter.api.Timeout(180)
class TariffCheckoutPostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_tariff_checkout")
        .withUsername("hms_test_user")
        .withPassword("hms_test_pass");

    @DynamicPropertySource
    static void realDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        registry.add("spring.liquibase.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");
    }

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-15T09:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 15);

    @Autowired private PriceListItemRepository items;
    @Autowired private PriceListPriceRepository prices;
    @Autowired private InvoiceItemRepository invoiceLines;
    @Autowired private InvoiceAdjustmentRepository adjustments;
    @Autowired private com.example.hms.repository.CountedCareRechargeRepository recharges;
    @Autowired private com.example.hms.repository.InvoiceLineRemovalRepository removals;
    @Autowired private BillingInvoiceRepository invoices;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;

    private final LabTestDefinitionRepository labTests = mock(LabTestDefinitionRepository.class);
    private final TreatmentRepository treatments = mock(TreatmentRepository.class);
    private final RoleValidator roles = mock(RoleValidator.class);
    private final ActingScopeResolver scope = mock(ActingScopeResolver.class);
    private final AuditEventLogService audit = mock(AuditEventLogService.class);
    private final EncounterRepository encounters = mock(EncounterRepository.class);
    private final EncounterTreatmentRepository given = mock(EncounterTreatmentRepository.class);
    private final LabOrderRepository labOrders = mock(LabOrderRepository.class);
    private final ImagingOrderRepository imaging = mock(ImagingOrderRepository.class);
    private final ProcedureOrderRepository procedures = mock(ProcedureOrderRepository.class);
    private final TransfusionRequestRepository transfusions = mock(TransfusionRequestRepository.class);
    private final BloodUnitRepository units = mock(BloodUnitRepository.class);
    private final AdmissionRepository admissions = mock(AdmissionRepository.class);
    private final UserRoleHospitalAssignmentRepository assignments = mock(UserRoleHospitalAssignmentRepository.class);
    private final InvoiceNumberAllocator numbers = mock(InvoiceNumberAllocator.class);

    private PriceListService service;
    private TariffResolver resolver;
    private EncounterCheckoutChargeListener listener;
    private TransactionTemplate tx;
    private UUID hospitalA;
    private UUID hospitalB;
    private UUID actor;
    private UUID tdrId;

    @BeforeEach
    void setUp() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.FRENCH);
        for (String table : List.of("billing.price_list_items", "billing.price_list_prices",
                "billing.billing_invoices", "billing.invoice_items", "security.user_role_hospital_assignment")) {
            jdbc.execute("ALTER TABLE " + table + " DISABLE TRIGGER ALL");
        }
        hospitalA = UUID.randomUUID();
        hospitalB = UUID.randomUUID();
        actor = UUID.randomUUID();
        tdrId = UUID.nameUUIDFromBytes(("TWP-TDR" + hospitalA).getBytes(StandardCharsets.UTF_8));
        tx = new TransactionTemplate(transactions);
        service = new PriceListService(items, prices, new PriceListLinks(labTests, treatments), invoiceLines, labTests,
            treatments, mock(UserRepository.class), mock(com.example.hms.repository.HospitalRepository.class), roles, scope, audit, CLOCK, "Africa/Ouagadougou");
        resolver = new TariffResolver(items, prices, CLOCK, "Africa/Ouagadougou");
        listener = new EncounterCheckoutChargeListener(encounters, invoices, treatments, assignments, numbers, resolver,
            List.of(new ConsultationChargeSource(given,
                new com.example.hms.service.billing.ConsultationFeeDecision(null, null, null, null, null, null)), new LabOrderChargeSource(labOrders, null),
                new ImagingOrderChargeSource(imaging), new ProcedureOrderChargeSource(procedures),
                new TransfusionChargeSource(transfusions, units,
                org.mockito.Mockito.mock(com.example.hms.repository.TransfusionAdministrationRepository.class)), new BedDaysChargeSource(admissions, com.example.hms.service.billing.BedStayFixtures.inBedTheWholeStay())));
        when(scope.requirePinned()).thenReturn(hospitalA);
        when(roles.requireActiveHospitalId()).thenReturn(hospitalA);
        when(roles.getCurrentUserId()).thenReturn(actor);
        when(roles.canMaintainPriceList(eq(actor), any())).thenReturn(true);
        when(roles.canReadPriceList(eq(actor), any())).thenReturn(true);
        when(labTests.findLiveGlobalByCode(anyString())).thenReturn(List.of());
        when(labTests.findLiveByCodeAtHospital(anyString(), any())).thenReturn(List.of());
        LabTestDefinition tdr = new LabTestDefinition();
        tdr.setId(tdrId);
        tdr.setTestCode("TWP-TDR");
        tdr.setName("TDR paludisme");
        tdr.setActive(true);
        tdr.setHospital(hospital(hospitalA));
        when(labTests.findLiveByCodeAtHospital("TWP-TDR", hospitalA)).thenReturn(List.of(tdr));
        when(treatments.findByHospital_Id(any())).thenReturn(List.of());
        when(given.findByEncounter_Id(any())).thenReturn(List.of());
        when(numbers.next(any(), any())).thenAnswer(call -> "TWP-" + UUID.randomUUID().toString().substring(0, 12));
    }

    private static Hospital hospital(UUID id) {
        Hospital hospital = new Hospital();
        hospital.setId(id);
        return hospital;
    }

    private <T> T inTx(Supplier<T> call) {
        return tx.execute(status -> call.get());
    }

    private PriceListItemDTO item(String code, PriceListCategory category, String price, PriceListLinkType link,
                                  String key) {
        return inTx(() -> service.create(PriceListItemRequestDTO.builder().code(code).label(code + " (grille)")
            .category(category).unitPrice(new BigDecimal(price)).linkType(link).linkKey(key).build()));
    }

    /** The test clinic's grid at hospital A (plan, PR 3 acceptance 1). */
    private void grid() {
        item("CS-GEN", PriceListCategory.CONSULTATION, "2000", PriceListLinkType.SYSTEM, "CONSULTATION_DEFAULT");
        item("LAB-TDR", PriceListCategory.LAB_TEST, "1500", PriceListLinkType.LAB_TEST_DEFINITION, "TWP-TDR");
        item("RX-THORAX", PriceListCategory.IMAGING, "7500", PriceListLinkType.IMAGING_STUDY, "xray:Radio Thorax");
        item("HOSP-JOUR", PriceListCategory.BED_DAY, "5000", PriceListLinkType.SYSTEM, "BED_DAY");
    }

    /** A visit at {@code hospitalId}: one consultation, a TDR, a chest X-ray and three nights. */
    private Encounter visit(UUID hospitalId) {
        Hospital hospital = hospital(hospitalId);
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        Encounter encounter = new Encounter();
        encounter.setId(UUID.randomUUID());
        // A row read from the database carries its version; this one is detached, as the listener's re-read is.
        encounter.setVersion(0L);
        encounter.setHospital(hospital);
        encounter.setPatient(patient);
        when(encounters.findByIdAndHospital_Id(encounter.getId(), hospitalId)).thenReturn(Optional.of(encounter));
        // The line's owner is merged with the line, so its row exists (with a role row; FK checks are off).
        UUID role = UUID.randomUUID();
        jdbc.update("INSERT INTO security.roles (id, code, name, created_at, updated_at) VALUES (?, ?, ?, now(), now())",
            role, "ROLE_T_" + role.toString().substring(0, 8), "Caisse " + role.toString().substring(0, 8));
        UserRoleHospitalAssignment desk = new UserRoleHospitalAssignment();
        desk.setId(UUID.randomUUID());
        desk.setHospital(hospital);
        jdbc.update("""
            INSERT INTO security.user_role_hospital_assignment (id, user_id, role_id, hospital_id, is_active,
                assigned_at, created_at, updated_at)
            VALUES (?, ?, ?, ?, true, now(), now(), now())
            """, desk.getId(), UUID.randomUUID(), role, hospitalId);
        when(assignments.findFirstByHospital_IdAndRole_CodeInAndActiveTrueOrderByCreatedAtAsc(eq(hospitalId), anyList()))
            .thenReturn(Optional.of(desk));

        LabTestDefinition tdr = new LabTestDefinition();
        tdr.setId(tdrId);
        tdr.setName("TDR paludisme");
        LabOrder order = new LabOrder();
        order.setId(UUID.randomUUID());
        order.setLabTestDefinition(tdr);
        when(labOrders.findIdsByEncounterIdAndStatusNotIn(eq(encounter.getId()), any())).thenReturn(List.of(order.getId()));
        when(labOrders.findAllById(List.of(order.getId()))).thenReturn(List.of(order));
        ImagingOrder chest = new ImagingOrder();
        chest.setModality(ImagingModality.XRAY);
        chest.setStudyType("Radio thorax");
        when(imaging.findByEncounterIdAndStatusNotIn(eq(encounter.getId()), any())).thenReturn(List.of(chest));
        UUID admissionId = UUID.randomUUID();
        encounter.setAdmissionId(admissionId);
        Admission stay = new Admission();
        stay.setHospital(hospital);
        stay.setAdmissionDateTime(LocalDateTime.of(2026, 11, 12, 10, 0));
        stay.setActualDischargeDateTime(LocalDateTime.of(2026, 11, 15, 8, 0));
        when(admissions.findById(admissionId)).thenReturn(Optional.of(stay));
        return encounter;
    }

    private Optional<UUID> checkOut(Encounter encounter, LocalDateTime at) {
        EncounterCheckedOutEvent event = new EncounterCheckedOutEvent(encounter.getId(), "ENC-" + at.toLocalDate(),
            encounter.getPatient().getId(), encounter.getHospital().getId(), null, null, "INPATIENT", at);
        return inTx(() -> listener.chargeVisit(event).map(com.example.hms.model.BaseEntity::getId));
    }

    private List<Map<String, Object>> linesOf(UUID invoiceId) {
        return jdbc.queryForList("""
            SELECT item_description, quantity, unit_price, total_price, price_source, price_list_item_id,
                   price_list_price_id, text_code
              FROM billing.invoice_items WHERE billing_invoice_id = ? ORDER BY item_description
            """, invoiceId);
    }

    @Test
    @DisplayName("acceptance 1: the checkout draft is priced from the list; a replay opens nothing; a later price leaves it and prices the next visit")
    void aCheckoutIsPricedFromTheList() {
        grid();
        Encounter first = visit(hospitalA);

        UUID draft = checkOut(first, LocalDateTime.of(2026, 11, 15, 12, 0)).orElseThrow();

        List<Map<String, Object>> lines = linesOf(draft);
        assertThat(lines).extracting(row -> row.get("item_description"), row -> row.get("price_source"))
            .containsExactly(
                org.assertj.core.groups.Tuple.tuple("CS-GEN (grille)", "TARIFF"),
                org.assertj.core.groups.Tuple.tuple("HOSP-JOUR (grille)", "TARIFF"),
                org.assertj.core.groups.Tuple.tuple("LAB-TDR (grille)", "TARIFF"),
                org.assertj.core.groups.Tuple.tuple("RX-THORAX (grille)", "TARIFF"));
        assertThat(lines).allSatisfy(row -> {
            assertThat(row.get("price_list_price_id")).isNotNull();
            assertThat(row.get("text_code")).isNull();
        });
        BigDecimal total = lines.stream().map(row -> (BigDecimal) row.get("total_price"))
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(total).isEqualByComparingTo("26000");
        assertThat(jdbc.queryForObject("SELECT status FROM billing.billing_invoices WHERE id = ?", String.class, draft))
            .isEqualTo(InvoiceStatus.DRAFT.name());

        // The checkout event delivered again: still one invoice, the same prices.
        assertThat(checkOut(first, LocalDateTime.of(2026, 11, 15, 12, 0))).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.billing_invoices WHERE encounter_id = ?",
            Integer.class, first.getId())).isEqualTo(1);
        assertThat(linesOf(draft)).isEqualTo(lines);

        // D-4: the consultation goes to 2 500 from tomorrow. The posted draft keeps 2 000 ...
        UUID consultation = jdbc.queryForObject(
            "SELECT id FROM billing.price_list_items WHERE hospital_id = ? AND code = 'CS-GEN'", UUID.class, hospitalA);
        inTx(() -> service.addPrice(consultation, PriceListPriceRequestDTO.builder().unitPrice(new BigDecimal("2500"))
            .effectiveFrom(TODAY.plusDays(1)).changeReason("Hausse").build()));
        assertThat(linesOf(draft)).isEqualTo(lines);
        // ... and the next day's visit takes 2 500.
        UUID second = checkOut(visit(hospitalA), LocalDateTime.of(2026, 11, 16, 12, 0)).orElseThrow();
        assertThat(linesOf(second)).filteredOn(row -> "CS-GEN (grille)".equals(row.get("item_description")))
            .extracting(row -> (BigDecimal) row.get("unit_price"))
            .singleElement().satisfies(price -> assertThat(price).isEqualByComparingTo("2500"));
    }

    /** QA r126 A-01: the visit as it is when its consultation is paid at the desk: nothing ordered, no stay. */
    private Encounter visitBeforeTheDoctor() {
        Encounter visit = visit(hospitalA);
        visit.setAdmissionId(null);
        when(labOrders.findIdsByEncounterIdAndStatusNotIn(eq(visit.getId()), any())).thenReturn(List.of());
        when(imaging.findByEncounterIdAndStatusNotIn(eq(visit.getId()), any())).thenReturn(List.of());
        listener.setItemRepository(invoiceLines);
        listener.setPriceListItemRepository(items);
        return visit;
    }

    /** The doctor then orders a TDR and a chest X-ray on the visit; each order has its id. */
    private UUID[] theDoctorOrders(Encounter visit) {
        LabTestDefinition tdr = new LabTestDefinition();
        tdr.setId(tdrId);
        tdr.setName("TDR paludisme");
        LabOrder test = new LabOrder();
        test.setId(UUID.randomUUID());
        test.setLabTestDefinition(tdr);
        when(labOrders.findIdsByEncounterIdAndStatusNotIn(eq(visit.getId()), any())).thenReturn(List.of(test.getId()));
        when(labOrders.findAllById(List.of(test.getId()))).thenReturn(List.of(test));
        ImagingOrder chest = new ImagingOrder();
        chest.setId(UUID.randomUUID());
        chest.setModality(ImagingModality.XRAY);
        chest.setStudyType("Radio thorax");
        when(imaging.findByEncounterIdAndStatusNotIn(eq(visit.getId()), any())).thenReturn(List.of(chest));
        return new UUID[] {test.getId(), chest.getId()};
    }

    private List<Map<String, Object>> invoicesOf(Encounter visit) {
        return jdbc.queryForList("""
            SELECT id, status, total_amount, notes_code FROM billing.billing_invoices
             WHERE encounter_id = ? ORDER BY created_at, id
            """, visit.getId());
    }

    @Test
    @DisplayName("QA r126 A-01: care done after a prepaid consultation goes on a further draft; the paid invoice is untouched; a replay adds nothing")
    void careDoneAfterAnIssuedInvoiceIsBilledOnAFurtherDraft() {
        grid();
        Encounter visit = visitBeforeTheDoctor();
        LocalDateTime at = LocalDateTime.of(2026, 11, 15, 12, 0);
        // The consultation, billed from the list and paid before the doctor saw the patient.
        UUID prepaid = checkOut(visit, at).orElseThrow();
        jdbc.update("UPDATE billing.billing_invoices SET status = 'PAID', amount_paid = total_amount WHERE id = ?",
            prepaid);
        List<Map<String, Object>> prepaidLines = linesOf(prepaid);
        assertThat(prepaidLines).extracting(row -> row.get("item_description")).containsExactly("CS-GEN (grille)");
        UUID[] orders = theDoctorOrders(visit);

        // The visit is closed: before the fix it was left alone, and the test and the X-ray reached no invoice.
        UUID further = checkOut(visit, at).orElseThrow();

        assertThat(further).isNotEqualTo(prepaid);
        assertThat(linesOf(further)).extracting(row -> row.get("item_description"), row -> row.get("price_source"))
            .containsExactly(
                org.assertj.core.groups.Tuple.tuple("LAB-TDR (grille)", "TARIFF"),
                org.assertj.core.groups.Tuple.tuple("RX-THORAX (grille)", "TARIFF"));
        assertThat(jdbc.queryForList("""
            SELECT source_order_id FROM billing.invoice_items WHERE billing_invoice_id = ?
            """, UUID.class, further)).containsExactlyInAnyOrder(orders);
        assertThat(invoicesOf(visit)).extracting(row -> row.get("id"), row -> row.get("status"),
                row -> row.get("notes_code"))
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple(prepaid, "PAID", "billing.checkout.draftNote"),
                org.assertj.core.groups.Tuple.tuple(further, "DRAFT", "billing.checkout.furtherDraftNote"));
        assertThat(jdbc.queryForObject("SELECT total_amount FROM billing.billing_invoices WHERE id = ?",
            BigDecimal.class, further)).isEqualByComparingTo("9000");
        // An issued invoice is never modified.
        assertThat(linesOf(prepaid)).isEqualTo(prepaidLines);
        assertThat(jdbc.queryForObject("SELECT total_amount FROM billing.billing_invoices WHERE id = ?",
            BigDecimal.class, prepaid)).isEqualByComparingTo("2000");

        // The event delivered again: nothing is billed twice, no third invoice.
        List<Map<String, Object>> furtherLines = linesOf(further);
        assertThat(checkOut(visit, at)).isEmpty();
        assertThat(invoicesOf(visit)).hasSize(2);
        assertThat(linesOf(further)).isEqualTo(furtherLines);

        // The further draft cancelled by the cashier bills nothing: the orders are due again, the consultation is not.
        jdbc.update("UPDATE billing.billing_invoices SET status = 'CANCELLED' WHERE id = ?", further);
        UUID again = checkOut(visit, at).orElseThrow();
        assertThat(linesOf(again)).extracting(row -> row.get("item_description"))
            .containsExactly("LAB-TDR (grille)", "RX-THORAX (grille)");
    }

    /**
     * QA r127: a paid invoice of the visit's patient that names no visit and bills one TDR from the list, as a
     * cashier makes it beside the visit. Built by a checkout of a stand-in visit, then stripped of its visit and of
     * its order link.
     */
    private UUID paidBesideTheVisit(Encounter visit) {
        Encounter standIn = visitBeforeTheDoctor();
        standIn.setPatient(visit.getPatient());
        theDoctorOrders(standIn);
        when(imaging.findByEncounterIdAndStatusNotIn(eq(standIn.getId()), any())).thenReturn(List.of());
        UUID beside = checkOut(standIn, LocalDateTime.of(2026, 11, 15, 9, 0)).orElseThrow();
        jdbc.update("DELETE FROM billing.invoice_items WHERE billing_invoice_id = ? AND item_description <> ?",
            beside, "LAB-TDR (grille)");
        jdbc.update("""
            UPDATE billing.invoice_items SET source_order_id = NULL, source_order_type = NULL
             WHERE billing_invoice_id = ?
            """, beside);
        jdbc.update("""
            UPDATE billing.billing_invoices
               SET encounter_id = NULL, status = 'PAID', total_amount = 1500, amount_paid = 1500, patient_id = ?
             WHERE id = ?
            """, visit.getPatient().getId(), beside);
        return beside;
    }

    @Test
    @DisplayName("QA r127: a test paid on an invoice that names no visit is not billed again at checkout; the paid line is recorded as that visit's and never counted for another")
    void careAlreadyPaidOnAnInvoiceNamingNoVisitIsNotBilledAgain() {
        grid();
        Encounter visit = visitBeforeTheDoctor();
        visit.setEncounterDate(LocalDateTime.now().minusHours(3));
        LocalDateTime at = LocalDateTime.of(2026, 11, 15, 12, 0);
        UUID beside = paidBesideTheVisit(visit);
        String besideNumber = jdbc.queryForObject(
            "SELECT invoice_number FROM billing.billing_invoices WHERE id = ?", String.class, beside);
        UUID paidLine = jdbc.queryForObject(
            "SELECT id FROM billing.invoice_items WHERE billing_invoice_id = ?", UUID.class, beside);
        theDoctorOrders(visit);
        UUID patientId = visit.getPatient().getId();
        LocalDateTime dayStart = LocalDateTime.now().toLocalDate().atStartOfDay();

        // What the checkout may count: never a draft's line (it can still be removed), a cancelled invoice's, one
        // written before the visit's day, another patient's or another hospital's.
        assertThat(inTx(() -> invoiceLines.findIssuedLinesNamingNoVisit(patientId, hospitalA, visit.getId(),
            dayStart, LocalDateTime.now().plusMinutes(1)))).extracting(com.example.hms.model.BaseEntity::getId)
            .containsExactly(paidLine);
        assertThat(inTx(() -> invoiceLines.findIssuedLinesNamingNoVisit(patientId, hospitalA, visit.getId(),
            LocalDateTime.now().plusDays(1), LocalDateTime.now().plusDays(2)))).isEmpty();
        assertThat(inTx(() -> invoiceLines.findIssuedLinesNamingNoVisit(UUID.randomUUID(), hospitalA, visit.getId(),
            dayStart, LocalDateTime.now().plusMinutes(1)))).isEmpty();
        assertThat(inTx(() -> invoiceLines.findIssuedLinesNamingNoVisit(patientId, hospitalB, visit.getId(),
            dayStart, LocalDateTime.now().plusMinutes(1)))).isEmpty();
        for (String status : List.of("DRAFT", "CANCELLED")) {
            jdbc.update("UPDATE billing.billing_invoices SET status = ? WHERE id = ?", status, beside);
            assertThat(inTx(() -> invoiceLines.findIssuedLinesNamingNoVisit(patientId, hospitalA, visit.getId(),
                dayStart, LocalDateTime.now().plusMinutes(1)))).as(status).isEmpty();
        }
        jdbc.update("UPDATE billing.billing_invoices SET status = 'PAID' WHERE id = ?", beside);

        // The visit is closed: before the fix the TDR was billed a second time on its draft.
        UUID draft = checkOut(visit, at).orElseThrow();

        assertThat(linesOf(draft)).extracting(row -> row.get("item_description"))
            .containsExactly("CS-GEN (grille)", "RX-THORAX (grille)");
        // The draft says what is already invoiced, and where.
        assertThat(jdbc.queryForMap("SELECT notes_code, notes FROM billing.billing_invoices WHERE id = ?", draft))
            .containsEntry("notes_code", "billing.checkout.furtherDraftNote")
            .satisfies(row -> assertThat((String) row.get("notes")).contains(besideNumber));
        // The paid line is this visit's from now on; nothing else of the paid invoice moved.
        assertThat(jdbc.queryForObject("SELECT counted_for_encounter_id FROM billing.invoice_items WHERE id = ?",
            UUID.class, paidLine)).isEqualTo(visit.getId());
        assertThat(jdbc.queryForMap("SELECT status, total_amount FROM billing.billing_invoices WHERE id = ?", beside))
            .containsEntry("status", "PAID")
            .satisfies(row -> assertThat((BigDecimal) row.get("total_amount")).isEqualByComparingTo("1500"));

        // The event delivered again: still counted for this visit, nothing added.
        assertThat(checkOut(visit, at)).isEmpty();
        assertThat(linesOf(draft)).hasSize(2);

        // Never a charge lost: another visit of the same patient the same day orders a TDR too. The paid line was
        // counted once, so this one is billed.
        Encounter second = visitBeforeTheDoctor();
        second.setPatient(visit.getPatient());
        second.setEncounterDate(LocalDateTime.now().minusHours(1));
        theDoctorOrders(second);
        UUID secondDraft = checkOut(second, at).orElseThrow();
        assertThat(linesOf(secondDraft)).extracting(row -> row.get("item_description"))
            .containsExactly("CS-GEN (grille)", "LAB-TDR (grille)", "RX-THORAX (grille)");
        assertThat(jdbc.queryForObject("SELECT counted_for_encounter_id FROM billing.invoice_items WHERE id = ?",
            UUID.class, paidLine)).isEqualTo(visit.getId());
        theClaimIsFirstComeAndGivenBackOnlyByItsVisit(paidLine, visit.getId(), second.getId());
    }

    @Test
    @DisplayName("Review of #1947: an invoice naming no visit that is being cancelled while the visit is closed is waited for, then not counted: the care is billed")
    void anInvoiceCancelledWhileTheVisitIsClosedIsNotCounted() throws Exception {
        grid();
        Encounter visit = visitBeforeTheDoctor();
        visit.setEncounterDate(LocalDateTime.now().minusHours(3));
        UUID beside = paidBesideTheVisit(visit);
        UUID paidLine = jdbc.queryForObject(
            "SELECT id FROM billing.invoice_items WHERE billing_invoice_id = ?", UUID.class, beside);
        theDoctorOrders(visit);

        // The cancellation as the service does it: the invoice row locked, then its status written. It commits
        // only after the checkout has begun.
        java.util.concurrent.CountDownLatch locked = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicLong cancelledAt = new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.ExecutorService cashier = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            java.util.concurrent.Future<?> cancellation = cashier.submit(() -> tx.executeWithoutResult(status -> {
                jdbc.queryForList("SELECT id FROM billing.billing_invoices WHERE id = ? FOR UPDATE", beside);
                jdbc.update("UPDATE billing.billing_invoices SET status = 'CANCELLED' WHERE id = ?", beside);
                locked.countDown();
                try {
                    // Held open for a moment: nothing ever counts this latch down.
                    assertThat(new java.util.concurrent.CountDownLatch(1)
                        .await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)).isFalse();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                cancelledAt.set(System.nanoTime());
            }));
            assertThat(locked.await(20, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

            UUID draft = checkOut(visit, LocalDateTime.of(2026, 11, 15, 12, 0)).orElseThrow();
            long chargedAt = System.nanoTime();
            cancellation.get(20, java.util.concurrent.TimeUnit.SECONDS);

            assertThat(cancelledAt.get()).isPositive();
            assertThat(chargedAt).as("the checkout waited for the cancellation").isGreaterThan(cancelledAt.get());
            // Before the fix: the TDR was left out (its paid line still read as issued) and the invoice then
            // cancelled, so nobody was billed for it.
            assertThat(linesOf(draft)).extracting(row -> row.get("item_description"))
                .containsExactly("CS-GEN (grille)", "LAB-TDR (grille)", "RX-THORAX (grille)");
            assertThat(jdbc.queryForObject("SELECT counted_for_encounter_id FROM billing.invoice_items WHERE id = ?",
                UUID.class, paidLine)).isNull();
        } finally {
            cashier.shutdownNow();
        }
    }

    /** Whoever owns the lines is the one a removal made by the system is kept under. */
    private void theOwnerOfTheLinesIsAUser() {
        assignments.findFirstByHospital_IdAndRole_CodeInAndActiveTrueOrderByCreatedAtAsc(hospitalA, List.of())
            .ifPresent(desk -> {
                com.example.hms.model.User cashier = new com.example.hms.model.User();
                cashier.setId(actor);
                desk.setUser(cashier);
            });
    }

    /** QA r128: the visit as it is read once closed, and the listener charging in its own transaction, as deployed. */
    private com.example.hms.service.billing.CountedCare countedCareOf(Encounter visit, LocalDateTime closedAt) {
        visit.setStatus(com.example.hms.enums.EncounterStatus.COMPLETED);
        visit.setCheckoutTimestamp(closedAt);
        visit.setCode("ENC-" + closedAt.toLocalDate());
        jdbc.execute("ALTER TABLE billing.invoice_adjustments DISABLE TRIGGER ALL");
        jdbc.execute("ALTER TABLE billing.counted_care_recharges DISABLE TRIGGER ALL");
        jdbc.execute("ALTER TABLE billing.invoice_line_removals DISABLE TRIGGER ALL");
        listener.setRemovalRepository(removals);
        theOwnerOfTheLinesIsAUser();
        listener.setAdjustmentRepository(adjustments);
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(listener, "setTransactionManager", transactions);
        return new com.example.hms.service.billing.CountedCare(invoiceLines, adjustments, listener, recharges,
            transactions);
    }

    /** The cancellation as the service does it: the invoice locked, its status written, then {@code CountedCare} asked. */
    private void cancel(UUID invoiceId, com.example.hms.service.billing.CountedCare countedCare) {
        tx.executeWithoutResult(status -> {
            com.example.hms.model.BillingInvoice invoice = invoices.findLockedAtHospital(invoiceId, hospitalA)
                .orElseThrow();
            invoice.setStatus(InvoiceStatus.CANCELLED);
            countedCare.afterCancelled(invoices.saveAndFlush(invoice));
        });
    }

    private List<String> careBilledLive(Encounter visit) {
        return jdbc.queryForList("""
            SELECT i.item_description FROM billing.invoice_items i
              JOIN billing.billing_invoices b ON b.id = i.billing_invoice_id
             WHERE b.encounter_id = ? AND b.status <> 'CANCELLED' ORDER BY i.item_description
            """, String.class, visit.getId());
    }

    @Test
    @DisplayName("QA r128: the invoice naming no visit is cancelled AFTER the checkout counted it: the test goes on the visit's draft, once, and nothing else is billed again")
    void careCountedOnAnInvoiceCancelledAfterCheckoutIsBilledOnTheVisitsDraft() {
        grid();
        Encounter visit = visitBeforeTheDoctor();
        visit.setEncounterDate(LocalDateTime.now().minusHours(3));
        LocalDateTime at = LocalDateTime.of(2026, 11, 15, 12, 0);
        UUID beside = paidBesideTheVisit(visit);
        String besideNumber = jdbc.queryForObject(
            "SELECT invoice_number FROM billing.billing_invoices WHERE id = ?", String.class, beside);
        theDoctorOrders(visit);
        UUID draft = checkOut(visit, at).orElseThrow();
        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "RX-THORAX (grille)");
        com.example.hms.service.billing.CountedCare countedCare = countedCareOf(visit, at);

        // Before the fix nothing looked at the visit again: the TDR was on no invoice and on no list.
        cancel(beside, countedCare);

        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "LAB-TDR (grille)", "RX-THORAX (grille)");
        assertThat(invoicesOf(visit)).as("the visit's own draft took the line").hasSize(1);
        assertThat(jdbc.queryForObject("SELECT total_amount FROM billing.billing_invoices WHERE id = ?",
            BigDecimal.class, draft)).isEqualByComparingTo("11000");
        // Running-app check of #1949: the draft names the cancelled invoice whose care it took (it used to go back
        // to the plain note, and nothing said where the new line came from).
        assertThat(jdbc.queryForMap("SELECT notes_code, notes FROM billing.billing_invoices WHERE id = ?", draft))
            .containsEntry("notes_code", "billing.checkout.draftAlsoNoLongerCoveredNote")
            .satisfies(row -> assertThat((String) row.get("notes")).contains(besideNumber));

        // Never twice: asked again for the same lines, and the checkout delivered again, add nothing.
        UUID paidLine = jdbc.queryForObject(
            "SELECT id FROM billing.invoice_items WHERE billing_invoice_id = ?", UUID.class, beside);
        assertThat(inTx(() -> listener.chargeNoLongerCounted(visit.getId(), hospitalA, Map.of(paidLine, 1)))).isEmpty();
        assertThat(checkOut(visit, at)).isEmpty();
        assertThat(careBilledLive(visit)).hasSize(3);
    }

    @Test
    @DisplayName("QA r128: cancelled after the visit's invoice was issued: a further draft bills the test alone and names the invoice that no longer covers it; care the cashier took off the visit is not brought back")
    void careCountedOnAnInvoiceCancelledAfterTheVisitWasIssuedGoesOnAFurtherDraft() {
        grid();
        Encounter visit = visitBeforeTheDoctor();
        visit.setEncounterDate(LocalDateTime.now().minusHours(3));
        LocalDateTime at = LocalDateTime.of(2026, 11, 15, 12, 0);
        UUID beside = paidBesideTheVisit(visit);
        String besideNumber = jdbc.queryForObject(
            "SELECT invoice_number FROM billing.billing_invoices WHERE id = ?", String.class, beside);
        theDoctorOrders(visit);
        UUID first = checkOut(visit, at).orElseThrow();
        // The cashier takes the X-ray off the draft (billed by hand elsewhere), then issues it.
        jdbc.update("DELETE FROM billing.invoice_items WHERE billing_invoice_id = ? AND item_description = ?",
            first, "RX-THORAX (grille)");
        jdbc.update("UPDATE billing.billing_invoices SET status = 'SENT', total_amount = 2000 WHERE id = ?", first);
        com.example.hms.service.billing.CountedCare countedCare = countedCareOf(visit, at);

        cancel(beside, countedCare);

        List<Map<String, Object>> ofVisit = invoicesOf(visit);
        assertThat(ofVisit).hasSize(2);
        UUID further = (UUID) ofVisit.stream().filter(row -> !first.equals(row.get("id"))).findFirst().orElseThrow()
            .get("id");
        // Only what the cancelled line covered: the X-ray, which the visit had left to bill before, is not this
        // call's to bring back.
        assertThat(linesOf(further)).extracting(row -> row.get("item_description")).containsExactly("LAB-TDR (grille)");
        assertThat(jdbc.queryForMap("SELECT status, notes_code, notes FROM billing.billing_invoices WHERE id = ?", further))
            .containsEntry("status", "DRAFT")
            .containsEntry("notes_code", "billing.checkout.noLongerCoveredDraftNote")
            .satisfies(row -> assertThat((String) row.get("notes")).contains(besideNumber));
        assertThat(jdbc.queryForObject("SELECT status FROM billing.billing_invoices WHERE id = ?", String.class, first))
            .as("the issued invoice is untouched").isEqualTo("SENT");
    }

    @Test
    @DisplayName("QA r128: a credit note takes the counted test off its line AFTER the checkout: the test is billed on the visit's draft; a credit note that takes no act off bills nothing")
    void careCountedOnALineCreditedAfterCheckoutIsBilled() {
        grid();
        Encounter visit = visitBeforeTheDoctor();
        visit.setEncounterDate(LocalDateTime.now().minusHours(3));
        LocalDateTime at = LocalDateTime.of(2026, 11, 15, 12, 0);
        UUID beside = paidBesideTheVisit(visit);
        UUID paidLine = jdbc.queryForObject(
            "SELECT id FROM billing.invoice_items WHERE billing_invoice_id = ?", UUID.class, beside);
        theDoctorOrders(visit);
        checkOut(visit, at).orElseThrow();
        com.example.hms.service.billing.CountedCare countedCare = countedCareOf(visit, at);

        // 500 of 1 500 off one act: the act is still billed, so the visit has nothing more to bill.
        credit(beside, paidLine, "500", countedCare);
        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "RX-THORAX (grille)");

        // The rest of the line: the act is no longer billed there.
        credit(beside, paidLine, "1000", countedCare);
        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "LAB-TDR (grille)", "RX-THORAX (grille)");

        // The invoice, credited in full, is then cancelled: the care is on the visit's draft already.
        cancel(beside, countedCare);
        assertThat(careBilledLive(visit)).hasSize(3);
    }

    /** The reversal as the service does it: the invoice locked, {@code CountedCare} asked, then the credit note reversed. */
    private void reverse(UUID invoiceId, String amount, com.example.hms.service.billing.CountedCare countedCare) {
        tx.executeWithoutResult(status -> {
            invoices.findLockedAtHospital(invoiceId, hospitalA).orElseThrow();
            com.example.hms.model.InvoiceAdjustment creditNote = adjustments
                .findByInvoice_IdOrderByCreatedAtAsc(invoiceId).stream()
                .filter(a -> a.isLive() && a.getAmount().compareTo(new BigDecimal(amount)) == 0)
                .findFirst().orElseThrow();
            countedCare.requireReversalBillsNothingTwice(creditNote);
            creditNote.setReversedAt(LocalDateTime.now());
            adjustments.saveAndFlush(creditNote);
        });
    }

    private BigDecimal creditedLive(UUID lineId) {
        return adjustments.creditNotesByInvoiceItem(List.of(lineId)).getOrDefault(lineId, BigDecimal.ZERO);
    }

    @Test
    @DisplayName("Review of #1949: a credit note that took the counted test off its line is not reversed once the visit bills it (both invoices would bill it); one that took no act off is reversed as before")
    void aCreditNoteWhoseCareTheVisitBillsNowIsNotReversed() {
        grid();
        Encounter visit = visitBeforeTheDoctor();
        visit.setEncounterDate(LocalDateTime.now().minusHours(3));
        LocalDateTime at = LocalDateTime.of(2026, 11, 15, 12, 0);
        UUID beside = paidBesideTheVisit(visit);
        UUID paidLine = jdbc.queryForObject(
            "SELECT id FROM billing.invoice_items WHERE billing_invoice_id = ?", UUID.class, beside);
        theDoctorOrders(visit);
        checkOut(visit, at).orElseThrow();
        com.example.hms.service.billing.CountedCare countedCare = countedCareOf(visit, at);

        // Part of the act's price: the act stayed billed there, so giving the amount back bills nothing twice.
        credit(beside, paidLine, "500", countedCare);
        reverse(beside, "500", countedCare);
        assertThat(creditedLive(paidLine)).isEqualByComparingTo("0");

        // The whole line: the act left it and the visit's draft took it.
        credit(beside, paidLine, "1500", countedCare);
        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "LAB-TDR (grille)", "RX-THORAX (grille)");

        // Before the fix the reversal went through: the paid line and the visit's draft both billed the test.
        assertThatThrownBy(() -> reverse(beside, "1500", countedCare))
            .isInstanceOfSatisfying(com.example.hms.exception.BusinessException.class, refused ->
                assertThat(refused.getMessageKey()).isEqualTo("billing.adjustment.reversalCareRebilled"))
            .hasMessageContaining("avoir");
        assertThat(creditedLive(paidLine)).as("the credit note stands").isEqualByComparingTo("1500");
        assertThat(careBilledLive(visit)).as("the test is billed once, on the visit").hasSize(3);

        // The visit's draft cancelled since does not change it: the cashier bills on a new invoice what is owed.
        jdbc.update("UPDATE billing.billing_invoices SET status = 'CANCELLED' WHERE encounter_id = ?", visit.getId());
        assertThatThrownBy(() -> reverse(beside, "1500", countedCare))
            .isInstanceOf(com.example.hms.exception.BusinessException.class);
    }

    private List<Map<String, Object>> owed() {
        return jdbc.queryForList(
            "SELECT charged_at, attempts, acts_before FROM billing.counted_care_recharges WHERE hospital_id = ?",
            hospitalA);
    }

    @Test
    @DisplayName("Review of #1949: the charge that follows a cancellation fails: it stays owed, and the sweep bills the test on the visit's draft, once")
    void aFailedChargeStaysOwedAndIsMadeAgain() {
        grid();
        Encounter visit = visitBeforeTheDoctor();
        visit.setEncounterDate(LocalDateTime.now().minusHours(3));
        LocalDateTime at = LocalDateTime.of(2026, 11, 15, 12, 0);
        UUID beside = paidBesideTheVisit(visit);
        theDoctorOrders(visit);
        checkOut(visit, at).orElseThrow();
        com.example.hms.service.billing.CountedCare countedCare = countedCareOf(visit, at);
        Optional<UserRoleHospitalAssignment> desk = assignments
            .findFirstByHospital_IdAndRole_CodeInAndActiveTrueOrderByCreatedAtAsc(hospitalA, List.of());
        // Nobody can own the lines when the charge runs: it fails after the cancellation has committed.
        when(assignments.findFirstByHospital_IdAndRole_CodeInAndActiveTrueOrderByCreatedAtAsc(eq(hospitalA), anyList()))
            .thenReturn(Optional.empty());

        cancel(beside, countedCare);

        assertThat(jdbc.queryForObject("SELECT status FROM billing.billing_invoices WHERE id = ?", String.class, beside))
            .as("the cancellation stands").isEqualTo("CANCELLED");
        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "RX-THORAX (grille)");
        // Before the fix this was a log line: nothing recorded that the visit was owed the test.
        assertThat(owed()).singleElement().satisfies(row -> {
            assertThat(row.get("charged_at")).isNull();
            assertThat(row.get("attempts")).isEqualTo(1);
            assertThat(row.get("acts_before")).isEqualTo(1);
        });

        // Still failing: tried again, counted, and still owed.
        LocalDateTime later = LocalDateTime.now().plusHours(1);
        assertThat(countedCare.chargeAllOwed(later)).isZero();
        assertThat(owed()).singleElement().satisfies(row -> assertThat(row.get("attempts")).isEqualTo(2));
        // A charge that has just failed is not tried again at once.
        assertThat(countedCare.chargeAllOwed(LocalDateTime.now().plusMinutes(10))).isZero();
        assertThat(owed()).singleElement().satisfies(row -> assertThat(row.get("attempts")).isEqualTo(2));

        when(assignments.findFirstByHospital_IdAndRole_CodeInAndActiveTrueOrderByCreatedAtAsc(eq(hospitalA), anyList()))
            .thenReturn(desk);
        assertThat(countedCare.chargeAllOwed(later.plusHours(1))).isEqualTo(1);

        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "LAB-TDR (grille)", "RX-THORAX (grille)");
        assertThat(owed()).singleElement().satisfies(row -> assertThat(row.get("charged_at")).isNotNull());
        // Never twice: nothing is owed any more, and a charge asked again bills nothing.
        assertThat(countedCare.chargeAllOwed(later.plusHours(3))).isZero();
        assertThat(countedCare.chargeOwed(hospitalA, visit.getId())).isTrue();
        assertThat(careBilledLive(visit)).hasSize(3);
    }

    @Test
    @DisplayName("Review of #1949: the server stops between the credit note's commit and the charge: the sweep makes the charge; a draft the cashier then cancels is not brought back")
    void aChargeThatNeverRanIsMadeByTheSweep() {
        grid();
        Encounter visit = visitBeforeTheDoctor();
        visit.setEncounterDate(LocalDateTime.now().minusHours(3));
        LocalDateTime at = LocalDateTime.of(2026, 11, 15, 12, 0);
        UUID beside = paidBesideTheVisit(visit);
        UUID paidLine = jdbc.queryForObject(
            "SELECT id FROM billing.invoice_items WHERE billing_invoice_id = ?", UUID.class, beside);
        theDoctorOrders(visit);
        checkOut(visit, at).orElseThrow();
        com.example.hms.service.billing.CountedCare countedCare = countedCareOf(visit, at);
        // What the credit note's transaction leaves when nothing runs after its commit: the credit note and the row.
        tx.executeWithoutResult(status -> {
            com.example.hms.model.BillingInvoice invoice = invoices.findLockedAtHospital(beside, hospitalA).orElseThrow();
            adjustments.saveAndFlush(com.example.hms.model.InvoiceAdjustment.builder().invoice(invoice)
                .invoiceItem(invoiceLines.findById(paidLine).orElseThrow())
                .type(com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE)
                .amount(new BigDecimal("1500")).reason("r128").build());
            recharges.saveAndFlush(com.example.hms.model.CountedCareRecharge.builder().hospitalId(hospitalA)
                .encounterId(visit.getId()).invoiceItemId(paidLine).actsBefore(1).build());
        });
        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "RX-THORAX (grille)");

        // Not before the charge that follows the commit has had its time.
        assertThat(countedCare.chargeAllOwed(LocalDateTime.now())).isZero();
        assertThat(countedCare.chargeAllOwed(LocalDateTime.now().plusMinutes(10))).isEqualTo(1);

        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "LAB-TDR (grille)", "RX-THORAX (grille)");
        assertThat(owed()).singleElement().satisfies(row -> {
            assertThat(row.get("charged_at")).isNotNull();
            assertThat(row.get("attempts")).isEqualTo(0);
        });
        // The cashier cancels the visit's draft: the charge was made, so no sweep bills the care again.
        jdbc.update("UPDATE billing.billing_invoices SET status = 'CANCELLED' WHERE encounter_id = ?", visit.getId());
        assertThat(countedCare.chargeAllOwed(LocalDateTime.now().plusHours(2))).isZero();
        assertThat(careBilledLive(visit)).isEmpty();
    }

    /** A corrected invoice naming no visit, issued as the service does it: locked, issued, then {@code CountedCare} asked. */
    private UUID issueCorrected(Encounter visit, com.example.hms.service.billing.CountedCare countedCare) {
        UUID corrected = paidBesideTheVisit(visit);
        theOwnerOfTheLinesIsAUser();
        tx.executeWithoutResult(status -> countedCare.afterIssued(
            invoices.findLockedAtHospital(corrected, hospitalA).orElseThrow()));
        return corrected;
    }

    private UUID countedFor(UUID invoiceId) {
        return jdbc.queryForObject(
            "SELECT counted_for_encounter_id FROM billing.invoice_items WHERE billing_invoice_id = ?", UUID.class,
            invoiceId);
    }

    @Test
    @DisplayName("Running-app check of #1949: a counted invoice is cancelled, then a corrected one is issued: the test leaves the visit's draft, the removal is kept and the draft names the corrected invoice; billed once")
    void aCorrectedInvoiceIssuedAfterTheCancellationTakesTheCareOffTheDraft() {
        grid();
        Encounter visit = visitBeforeTheDoctor();
        visit.setEncounterDate(LocalDateTime.now().minusHours(3));
        LocalDateTime at = LocalDateTime.of(2026, 11, 15, 12, 0);
        UUID beside = paidBesideTheVisit(visit);
        theDoctorOrders(visit);
        UUID draft = checkOut(visit, at).orElseThrow();
        com.example.hms.service.billing.CountedCare countedCare = countedCareOf(visit, at);
        assertThat(cancelTelling(beside, countedCare)).as("the visit the cashier is told about")
            .containsExactly(visit.getId());
        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "LAB-TDR (grille)", "RX-THORAX (grille)");

        // What the invoice screen tells the cashier to do. Before the fix the test stayed on the draft as well.
        UUID corrected = issueCorrected(visit, countedCare);

        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "RX-THORAX (grille)");
        assertThat(countedFor(corrected)).as("the corrected line is the visit's").isEqualTo(visit.getId());
        String correctedNumber = jdbc.queryForObject(
            "SELECT invoice_number FROM billing.billing_invoices WHERE id = ?", String.class, corrected);
        assertThat(jdbc.queryForMap(
            "SELECT status, total_amount, notes_code, notes FROM billing.billing_invoices WHERE id = ?", draft))
            .containsEntry("status", "DRAFT").containsEntry("notes_code", "billing.checkout.furtherDraftNote")
            .satisfies(row -> {
                assertThat((BigDecimal) row.get("total_amount")).isEqualByComparingTo("9500");
                assertThat((String) row.get("notes")).contains(correctedNumber);
            });
        assertThat(jdbc.queryForList(
            "SELECT item_description, quantity, reason FROM billing.invoice_line_removals WHERE invoice_id = ?", draft))
            .singleElement().satisfies(row -> {
                assertThat(row.get("item_description")).isEqualTo("LAB-TDR (grille)");
                assertThat(row.get("quantity")).isEqualTo(1);
                assertThat((String) row.get("reason")).contains(correctedNumber);
            });
        assertThat(owed()).as("nothing left owed").allSatisfy(row -> assertThat(row.get("charged_at")).isNotNull());
        // Never twice, and nothing comes back: said again, and the checkout delivered again, change nothing.
        assertThat(inTx(() -> listener.takeOffDraftWhatIsBilledElsewhere(visit.getId(), hospitalA))).isZero();
        assertThat(checkOut(visit, at)).isEmpty();
        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "RX-THORAX (grille)");

        // The corrected invoice is cancelled in its turn: it was counted, so the test goes back on the draft.
        cancel(corrected, countedCare);
        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "LAB-TDR (grille)", "RX-THORAX (grille)");
    }

    @Test
    @DisplayName("Running-app check of #1949: the corrected invoice is issued first and the counted one cancelled after: the corrected one is counted, nothing goes on the visit's draft; billed once")
    void aCorrectedInvoiceIssuedBeforeTheCancellationIsCounted() {
        grid();
        Encounter visit = visitBeforeTheDoctor();
        visit.setEncounterDate(LocalDateTime.now().minusHours(3));
        LocalDateTime at = LocalDateTime.of(2026, 11, 15, 12, 0);
        UUID beside = paidBesideTheVisit(visit);
        theDoctorOrders(visit);
        checkOut(visit, at).orElseThrow();
        com.example.hms.service.billing.CountedCare countedCare = countedCareOf(visit, at);
        UUID corrected = issueCorrected(visit, countedCare);
        assertThat(countedFor(corrected)).as("written after the checkout: not yet the visit's").isNull();

        // Before the fix the charge read only what was written before the checkout, and billed the test again.
        cancel(beside, countedCare);

        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "RX-THORAX (grille)");
        assertThat(countedFor(corrected)).isEqualTo(visit.getId());
        assertThat(owed()).allSatisfy(row -> assertThat(row.get("charged_at")).isNotNull());
    }

    @Test
    @DisplayName("Running-app check of #1949: the counted line is credited, then a corrected invoice is issued; and the other order: the test is billed once either way")
    void aCorrectedInvoiceAroundACreditNoteBillsTheCareOnce() {
        grid();
        Encounter visit = visitBeforeTheDoctor();
        visit.setEncounterDate(LocalDateTime.now().minusHours(3));
        LocalDateTime at = LocalDateTime.of(2026, 11, 15, 12, 0);
        UUID beside = paidBesideTheVisit(visit);
        UUID paidLine = jdbc.queryForObject(
            "SELECT id FROM billing.invoice_items WHERE billing_invoice_id = ?", UUID.class, beside);
        theDoctorOrders(visit);
        checkOut(visit, at).orElseThrow();
        com.example.hms.service.billing.CountedCare countedCare = countedCareOf(visit, at);

        credit(beside, paidLine, "1500", countedCare);
        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "LAB-TDR (grille)", "RX-THORAX (grille)");
        UUID corrected = issueCorrected(visit, countedCare);
        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "RX-THORAX (grille)");

        // The other order, on the corrected invoice itself: a second corrected one issued, then the first credited.
        UUID second = issueCorrected(visit, countedCare);
        UUID correctedLine = jdbc.queryForObject(
            "SELECT id FROM billing.invoice_items WHERE billing_invoice_id = ?", UUID.class, corrected);
        credit(corrected, correctedLine, "1500", countedCare);
        assertThat(careBilledLive(visit)).containsExactly("CS-GEN (grille)", "RX-THORAX (grille)");
        assertThat(countedFor(second)).isEqualTo(visit.getId());
    }

    /** {@link #cancel}, answering the visits the service names to the cashier. */
    private List<UUID> cancelTelling(UUID invoiceId, com.example.hms.service.billing.CountedCare countedCare) {
        return tx.execute(status -> {
            com.example.hms.model.BillingInvoice invoice = invoices.findLockedAtHospital(invoiceId, hospitalA)
                .orElseThrow();
            invoice.setStatus(InvoiceStatus.CANCELLED);
            return countedCare.afterCancelled(invoices.saveAndFlush(invoice));
        });
    }

    /** The credit note as the service writes it: asked before, written, asked after, under the invoice's lock. */
    private void credit(UUID invoiceId, UUID lineId, String amount, com.example.hms.service.billing.CountedCare countedCare) {
        tx.executeWithoutResult(status -> {
            com.example.hms.model.BillingInvoice invoice = invoices.findLockedAtHospital(invoiceId, hospitalA)
                .orElseThrow();
            com.example.hms.model.InvoiceItem line = invoiceLines.findById(lineId).orElseThrow();
            Integer before = countedCare.actsCounted(line);
            adjustments.saveAndFlush(com.example.hms.model.InvoiceAdjustment.builder().invoice(invoice)
                .invoiceItem(line).type(com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE)
                .amount(new BigDecimal(amount)).reason("r128").build());
            countedCare.afterCredited(invoice, line, before);
        });
    }

    @Test
    @DisplayName("QA r128: a checkout that adds to the draft the visit already has names the counted invoice in its note, as a new draft does")
    void anExistingDraftNamesTheInvoiceCountedAsANewDraftDoes() {
        grid();
        Encounter visit = visitBeforeTheDoctor();
        visit.setEncounterDate(LocalDateTime.now().minusHours(3));
        LocalDateTime at = LocalDateTime.of(2026, 11, 15, 12, 0);
        // The visit already has its draft (the consultation), with the plain note.
        UUID draft = checkOut(visit, at).orElseThrow();
        assertThat(jdbc.queryForObject("SELECT notes_code FROM billing.billing_invoices WHERE id = ?", String.class, draft))
            .isEqualTo("billing.checkout.draftNote");
        UUID beside = paidBesideTheVisit(visit);
        String besideNumber = jdbc.queryForObject(
            "SELECT invoice_number FROM billing.billing_invoices WHERE id = ?", String.class, beside);
        theDoctorOrders(visit);

        assertThat(checkOut(visit, at)).contains(draft);

        assertThat(linesOf(draft)).extracting(row -> row.get("item_description"))
            .containsExactly("CS-GEN (grille)", "RX-THORAX (grille)");
        // Before the fix the note stayed the plain one: nothing said why the TDR was absent.
        assertThat(jdbc.queryForMap("SELECT notes_code, notes FROM billing.billing_invoices WHERE id = ?", draft))
            .containsEntry("notes_code", "billing.checkout.furtherDraftNote")
            .satisfies(row -> assertThat((String) row.get("notes")).contains(besideNumber));

        // A note the cashier typed is the cashier's: it is kept.
        jdbc.update("UPDATE billing.billing_invoices SET notes = 'A revoir', notes_code = NULL, notes_args = NULL WHERE id = ?", draft);
        jdbc.update("DELETE FROM billing.invoice_items WHERE billing_invoice_id = ? AND item_description = ?",
            draft, "RX-THORAX (grille)");
        jdbc.update("UPDATE billing.billing_invoices SET total_amount = 2000 WHERE id = ?", draft);
        assertThat(checkOut(visit, at)).contains(draft);
        assertThat(jdbc.queryForObject("SELECT notes FROM billing.billing_invoices WHERE id = ?", String.class, draft))
            .isEqualTo("A revoir");
    }

    /** The claim on a line naming no visit: first come, first served; given back only by the visit that holds it. */
    private void theClaimIsFirstComeAndGivenBackOnlyByItsVisit(UUID paidLine, UUID holder, UUID other) {
        String claimed = "SELECT counted_for_encounter_id FROM billing.invoice_items WHERE id = ?";
        assertThat(inTx(() -> invoiceLines.countForEncounter(paidLine, hospitalA, other))).isZero();
        assertThat(inTx(() -> invoiceLines.countForEncounter(paidLine, hospitalA, holder))).isEqualTo(1);
        assertThat(inTx(() -> invoiceLines.countForEncounter(paidLine, hospitalB, holder))).isZero();
        // Review of #1947: given back only by the visit that holds it, in its own hospital; then it can be counted
        // for the other visit.
        assertThat(inTx(() -> invoiceLines.releaseFromEncounter(paidLine, hospitalA, other))).isZero();
        assertThat(inTx(() -> invoiceLines.releaseFromEncounter(paidLine, hospitalB, holder))).isZero();
        assertThat(jdbc.queryForObject(claimed, UUID.class, paidLine)).isEqualTo(holder);
        assertThat(inTx(() -> invoiceLines.releaseFromEncounter(paidLine, hospitalA, holder))).isEqualTo(1);
        assertThat(jdbc.queryForObject(claimed, UUID.class, paidLine)).isNull();
        assertThat(inTx(() -> invoiceLines.countForEncounter(paidLine, hospitalA, other))).isEqualTo(1);
    }

    @Test
    @DisplayName("QA r126 A-01: the rest joins the visit's draft that can still take a line: one invoice, each line once")
    void theRestJoinsTheVisitsOpenDraft() {
        grid();
        Encounter visit = visitBeforeTheDoctor();
        LocalDateTime at = LocalDateTime.of(2026, 11, 15, 12, 0);
        UUID draft = checkOut(visit, at).orElseThrow();
        theDoctorOrders(visit);

        assertThat(checkOut(visit, at)).contains(draft);

        assertThat(invoicesOf(visit)).hasSize(1);
        assertThat(linesOf(draft)).extracting(row -> row.get("item_description"))
            .containsExactly("CS-GEN (grille)", "LAB-TDR (grille)", "RX-THORAX (grille)");
        assertThat(jdbc.queryForObject("SELECT total_amount FROM billing.billing_invoices WHERE id = ?",
            BigDecimal.class, draft)).isEqualByComparingTo("11000");
        assertThat(checkOut(visit, at)).isEmpty();
        assertThat(linesOf(draft)).hasSize(3);
    }

    @Test
    @DisplayName("hospital B's visit is never priced by A's list, and a null hospital reads no list")
    void anotherHospitalIsNeverPricedByThisList() {
        grid();

        UUID draftB = checkOut(visit(hospitalB), LocalDateTime.of(2026, 11, 15, 12, 0)).orElseThrow();

        assertThat(linesOf(draftB)).extracting(row -> row.get("price_source")).containsOnly("UNPRICED");
        assertThat(inTx(() -> resolver.resolve(null, PriceListLinkType.SYSTEM, "CONSULTATION_DEFAULT", TODAY)))
            .isEmpty();
        assertThat(inTx(() -> resolver.resolve(hospitalA, PriceListLinkType.SYSTEM, "CONSULTATION_DEFAULT", TODAY)))
            .isPresent();
    }

    @Test
    @DisplayName("#1179 review: a PROCEDURE_CODE link is stored in upper case and found from the order's own spelling")
    void aProcedureCodeIsNormalisedOnBothSides() {
        item("PROC-SUT", PriceListCategory.PROCEDURE, "3000", PriceListLinkType.PROCEDURE_CODE, "  sut-01 ");

        assertThat(jdbc.queryForObject("SELECT link_key FROM billing.price_list_items WHERE code = 'PROC-SUT' "
            + "AND hospital_id = ?", String.class, hospitalA)).isEqualTo("SUT-01");
        assertThat(inTx(() -> resolver.resolve(hospitalA, PriceListLinkType.PROCEDURE_CODE, "Sut-01", TODAY)))
            .isPresent();
    }

    @Test
    @DisplayName("#1179 review: a same-day correction is refused once an invoice line copied the version")
    void anInvoicedVersionIsNeverCorrected() {
        TariffResolver liveResolver = new TariffResolver(items, prices, Clock.systemDefaultZone(), "Africa/Ouagadougou");
        PriceListService liveService = new PriceListService(items, prices, new PriceListLinks(labTests, treatments),
            invoiceLines, labTests, treatments, mock(UserRepository.class), mock(com.example.hms.repository.HospitalRepository.class), roles, scope, audit,
            Clock.systemDefaultZone(), "Africa/Ouagadougou");
        PriceListItemDTO item = inTx(() -> liveService.create(PriceListItemRequestDTO.builder().code("CS-GEN")
            .label("Consultation").category(PriceListCategory.CONSULTATION).unitPrice(new BigDecimal("2000"))
            .linkType(PriceListLinkType.SYSTEM).linkKey("CONSULTATION_DEFAULT").build()));
        TariffResolver.Tariff tariff = inTx(() -> liveResolver.resolve(hospitalA, PriceListLinkType.SYSTEM,
            "CONSULTATION_DEFAULT", liveResolver.today())).orElseThrow();
        UUID invoice = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO billing.billing_invoices (id, patient_id, hospital_id, invoice_number, invoice_date, due_date,
                total_amount, amount_paid, status, check_in_copay, created_at, updated_at)
            VALUES (?, ?, ?, ?, current_date, current_date + 30, 2000, 0, 'DRAFT', false, now(), now())
            """, invoice, UUID.randomUUID(), hospitalA, "TWP-" + invoice.toString().substring(0, 8));
        jdbc.update("""
            INSERT INTO billing.invoice_items (id, billing_invoice_id, item_description, quantity, item_category,
                unit_price, total_price, assignment_id, price_source, price_list_item_id, price_list_price_id,
                created_at, updated_at)
            VALUES (?, ?, 'Consultation', 1, 'SERVICE', 2000, 2000, ?, 'TARIFF', ?, ?, now(), now())
            """, UUID.randomUUID(), invoice, UUID.randomUUID(), tariff.itemId(), tariff.priceId());

        assertThatThrownBy(() -> inTx(() -> liveService.addPrice(item.getId(), PriceListPriceRequestDTO.builder()
            .unitPrice(new BigDecimal("2200")).changeReason("Erreur de saisie").replaceScheduled(true).build())))
            .isInstanceOfSatisfying(FieldBusinessException.class, e -> {
                assertThat(e.getField()).isEqualTo("effectiveFrom");
                assertThat(e.getMessage()).contains("déjà été facturé");
            });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.price_list_prices WHERE item_id = ?",
            Integer.class, item.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("QA r117 M-05: the day report lists the prices that were changed, not a line added at the list's price")
    void aLineAddedAtTheListsPriceIsNotAPriceChanged() {
        UUID invoice = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO billing.billing_invoices (id, patient_id, hospital_id, invoice_number, invoice_date, due_date,
                total_amount, amount_paid, status, check_in_copay, created_at, updated_at)
            VALUES (?, ?, ?, ?, current_date, current_date + 30, 0, 0, 'DRAFT', false, now(), now())
            """, invoice, UUID.randomUUID(), hospitalA, "TWP-" + invoice.toString().substring(0, 8));
        String line = """
            INSERT INTO billing.invoice_items (id, billing_invoice_id, item_description, quantity, item_category,
                unit_price, total_price, assignment_id, price_source, price_list_item_id, price_list_price_id,
                tariff_unit_price, override_reason, created_at, updated_at)
            VALUES (?, ?, ?, 1, 'SERVICE', 1000, 1000, ?, ?, ?, ?, ?, 'Test', now(), now())
            """;
        jdbc.update(line, UUID.randomUUID(), invoice, "Au prix de la grille", UUID.randomUUID(), "TARIFF",
            UUID.randomUUID(), UUID.randomUUID(), null);
        jdbc.update(line, UUID.randomUUID(), invoice, "Prix changé", UUID.randomUUID(), "MANUAL",
            UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("2000"));
        jdbc.update(line, UUID.randomUUID(), invoice, "Sans prix de grille", UUID.randomUUID(), "MANUAL",
            null, null, null);

        LocalDateTime now = LocalDateTime.now();
        assertThat(invoiceLines.findPricedByHandBetween(hospitalA, now.minusDays(1), now.plusDays(1)))
            .extracting(com.example.hms.model.InvoiceItem::getItemDescription)
            .containsExactlyInAnyOrder("Prix changé", "Sans prix de grille");
    }

    @Test
    @DisplayName("V303: the provenance columns hold their rules in the database")
    void theV303ConstraintsHold() {
        UUID invoice = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO billing.billing_invoices (id, patient_id, hospital_id, invoice_number, invoice_date, due_date,
                total_amount, amount_paid, status, check_in_copay, created_at, updated_at)
            VALUES (?, ?, ?, ?, current_date, current_date + 30, 0, 0, 'DRAFT', false, now(), now())
            """, invoice, UUID.randomUUID(), hospitalA, "TWP-" + invoice.toString().substring(0, 8));
        String line = """
            INSERT INTO billing.invoice_items (id, billing_invoice_id, item_description, quantity, item_category,
                unit_price, total_price, assignment_id, price_source, price_list_item_id, price_list_price_id,
                tariff_unit_price, override_reason, created_at, updated_at)
            VALUES (?, ?, 'Ligne', 1, 'SERVICE', 1000, 1000, ?, ?, ?, ?, ?, ?, now(), now())
            """;
        UUID item = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        // A line written without a source is LEGACY (the column default for rows before V303).
        UUID legacy = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO billing.invoice_items (id, billing_invoice_id, item_description, quantity, item_category,
                unit_price, total_price, assignment_id, created_at, updated_at)
            VALUES (?, ?, 'Ancienne', 1, 'SERVICE', 0, 0, ?, now(), now())
            """, legacy, invoice, UUID.randomUUID());
        assertThat(jdbc.queryForObject("SELECT price_source FROM billing.invoice_items WHERE id = ?", String.class,
            legacy)).isEqualTo("LEGACY");
        assertThatThrownBy(() -> jdbc.update(line, UUID.randomUUID(), invoice, UUID.randomUUID(), "BOGUS",
            null, null, null, null)).as("an unknown source").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(line, UUID.randomUUID(), invoice, UUID.randomUUID(), "TARIFF",
            null, null, null, null)).as("a TARIFF line without its version")
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(line, UUID.randomUUID(), invoice, UUID.randomUUID(), "TARIFF",
            item, null, null, null)).as("an item without its version")
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(line, UUID.randomUUID(), invoice, UUID.randomUUID(), "MANUAL",
            item, version, new BigDecimal("2000"), " ")).as("an override without a reason")
            .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(line, UUID.randomUUID(), invoice, UUID.randomUUID(), "MANUAL",
            item, version, new BigDecimal("2000.50"), "Remise")).as("a tariff in decimals")
            .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update(line, UUID.randomUUID(), invoice, UUID.randomUUID(), "MANUAL", item, version,
            new BigDecimal("2000"), "Remise accordée");
        // The version a line names belongs to the item it names (FK triggers are off for this seed, so the
        // catalogue is read rather than the insert attempted).
        assertThat(jdbc.queryForObject(
            "SELECT pg_get_constraintdef(c.oid) FROM pg_constraint c WHERE c.conname = 'fk_item_price_list_price'",
            String.class)).isEqualTo("FOREIGN KEY (price_list_price_id, price_list_item_id) "
            + "REFERENCES billing.price_list_prices(id, item_id)");
    }
}
