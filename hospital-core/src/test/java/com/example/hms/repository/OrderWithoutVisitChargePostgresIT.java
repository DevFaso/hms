package com.example.hms.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.example.hms.enums.OrderChargeSetAsideReason;
import com.example.hms.enums.ProcedureOrderStatus;
import com.example.hms.event.BillableOrderServedEvent;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.payload.dto.UnbilledOrderDTO;
import com.example.hms.payload.dto.procedure.ProcedureOrderUpdateDTO;
import com.example.hms.service.InvoiceNumberAllocator;
import com.example.hms.service.PatientSubjectReadGuard;
import com.example.hms.service.ProcedureOrderService;
import com.example.hms.service.billing.BillableOrderType;
import com.example.hms.service.billing.EpisodeInvoice;
import com.example.hms.service.billing.ImagingOrderChargeSource;
import com.example.hms.service.billing.LabOrderChargeSource;
import com.example.hms.service.billing.OrderChargeService;
import com.example.hms.service.billing.OrderServedChargeListener;
import com.example.hms.service.billing.ProcedureOrderChargeSource;
import com.example.hms.service.billing.TariffResolver;
import com.example.hms.service.billing.TransfusionChargeSource;
import com.example.hms.service.impl.ProcedureOrderServiceImpl;
import com.example.hms.service.recordaccess.CrossHospitalReachRecorder;
import com.example.hms.service.recordaccess.RecordAccessPolicy;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * QA r115 on PostgreSQL built by Liquibase (V740, V741): an act or a transfusion carried out without a visit reaches a
 * draft invoice, once, at its own hospital; what cannot is on the cashier's list until billed or set aside.
 */
@Testcontainers
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({com.example.hms.security.EncryptionKeyHolder.class, OrderChargeService.class, OrderServedChargeListener.class,
    ProcedureOrderChargeSource.class, TransfusionChargeSource.class, LabOrderChargeSource.class,
    ImagingOrderChargeSource.class, EpisodeInvoice.class, InvoiceNumberAllocator.class, TariffResolver.class,
    ProcedureOrderServiceImpl.class, OrderWithoutVisitChargePostgresIT.Config.class})
@org.junit.jupiter.api.Timeout(180)
class OrderWithoutVisitChargePostgresIT {

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("hms_order_charge")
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

    @TestConfiguration
    static class Config {
        @Bean
        Clock clock() {
            return Clock.systemDefaultZone();
        }
    }

    @Autowired private OrderChargeService charges;
    @Autowired private ProcedureOrderService procedures;
    @Autowired private ApplicationEventPublisher events;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EncounterRepository encounters;
    @Autowired private BillingInvoiceRepository invoices;
    @Autowired private TreatmentRepository treatments;
    @Autowired private UserRoleHospitalAssignmentRepository assignments;
    @Autowired private InvoiceNumberAllocator numbers;
    @Autowired private TariffResolver tariffs;
    @Autowired private LabOrderChargeSource labSource;
    @Autowired private ImagingOrderChargeSource imagingSource;
    @Autowired private ProcedureOrderChargeSource actSource;
    @Autowired private PlatformTransactionManager transactions;

    @MockitoBean private RoleValidator roleValidator;
    @MockitoBean private com.example.hms.service.notification.UrgentOrderNotices urgentOrderNotices;
    @MockitoBean private RecordAccessPolicy recordAccessPolicy;
    @MockitoBean private CrossHospitalReachRecorder reachRecorder;
    @MockitoBean private PatientSubjectReadGuard subjectReadGuard;

    private UUID hospital;
    private UUID patient;
    private UUID doctorUser;
    private UUID doctorStaff;
    private UUID doctorAssignment;

    @BeforeEach
    void seed() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.FRENCH);
        hospital = hospital();
        patient = UUID.randomUUID();
        doctorUser = UUID.randomUUID();
        doctorStaff = UUID.randomUUID();
        doctorAssignment = UUID.randomUUID();
        seeded(() -> {
            jdbc.update("""
                INSERT INTO clinical.patients (id, user_id, first_name, last_name, date_of_birth, phone_number_primary,
                    is_active, created_at, updated_at)
                VALUES (?, ?, 'Awa', 'Fixture', DATE '1990-06-15', ?, true, now(), now())
                """, patient, UUID.randomUUID(), "+226 70 " + tag(patient));
            jdbc.update("""
                INSERT INTO security.users (id, username, password_hash, email, phone_number, is_active, is_deleted,
                    force_password_change, created_at, updated_at)
                VALUES (?, ?, 'x', ?, ?, true, false, false, now(), now())
                """, doctorUser, "acts-" + tag(doctorUser), tag(doctorUser) + "@example.test", "+226" + tag(doctorUser));
            jdbc.update("""
                INSERT INTO security.user_role_hospital_assignment (id, user_id, role_id, hospital_id, is_active,
                    assigned_at, created_at, updated_at)
                SELECT ?, ?, r.id, ?, true, now(), now(), now() FROM security.roles r WHERE r.code = 'ROLE_DOCTOR'
                """, doctorAssignment, doctorUser, hospital);
            jdbc.update("""
                INSERT INTO hospital.staff (id, user_id, hospital_id, assignment_id, active, employment_type, job_title,
                    created_at, updated_at)
                VALUES (?, ?, ?, ?, true, 'FULL_TIME', 'PHYSICIAN', now(), now())
                """, doctorStaff, doctorUser, hospital, doctorAssignment);
        });
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospital);
        when(roleValidator.getCurrentUserId()).thenReturn(doctorUser);
    }

    private static String tag(UUID id) {
        return id.toString().substring(0, 8);
    }

    /** Rows whose foreign keys say nothing here are written with the constraint triggers off. */
    private void seeded(Runnable inserts) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            inserts.run();
        });
    }

    private UUID hospital() {
        UUID id = UUID.randomUUID();
        seeded(() -> jdbc.update("""
            INSERT INTO hospital.hospitals (id, code, name, active, created_at, updated_at)
            VALUES (?, ?, ?, true, now(), now())
            """, id, "ACT-" + tag(id), "Hopital " + tag(id)));
        return id;
    }

    private UUID act(String name, ProcedureOrderStatus status, UUID visit, LocalDateTime orderedAt) {
        UUID id = UUID.randomUUID();
        seeded(() -> jdbc.update("""
            INSERT INTO clinical.procedure_orders (id, patient_id, hospital_id, ordering_provider_id, encounter_id,
                procedure_name, indication, urgency, status, ordered_at, completed_at, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, 'Test', 'ROUTINE', ?, ?, ?, now(), now())
            """, id, patient, hospital, doctorStaff, visit, name, status.name(), orderedAt,
            status == ProcedureOrderStatus.COMPLETED ? orderedAt : null));
        return id;
    }

    private UUID visit(String status, LocalDateTime checkedOutAt) {
        UUID id = UUID.randomUUID();
        seeded(() -> jdbc.update("""
            INSERT INTO clinical.encounters (id, patient_id, staff_id, hospital_id, assignment_id, encounter_type,
                encounter_date, status, checkout_timestamp, code, version, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, 'OUTPATIENT', now(), ?, ?, ?, 0, now(), now())
            """, id, patient, doctorStaff, hospital, doctorAssignment, status, checkedOutAt, "ENC-" + tag(id)));
        return id;
    }

    private void complete(UUID act) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> procedures.updateProcedureOrder(act,
            ProcedureOrderUpdateDTO.builder().status(ProcedureOrderStatus.COMPLETED).procedureConfirmed(true)
                .operativeNote("Done").build()));
    }

    /** The live lines of an order: invoice, status, quantity. */
    private List<Map<String, Object>> linesOf(UUID order) {
        return jdbc.queryForList("""
            SELECT b.id AS invoice, b.status, b.encounter_id, b.patient_id, b.hospital_id, i.quantity, i.item_description
              FROM billing.invoice_items i JOIN billing.billing_invoices b ON b.id = i.billing_invoice_id
             WHERE i.source_order_id = ? ORDER BY i.created_at
            """, order);
    }

    private List<UUID> listed(UUID atHospital) {
        return charges.unbilledCounts(atHospital).keySet().stream().flatMap(type -> rows(type, atHospital).stream())
            .map(UnbilledOrderDTO::orderId).toList();
    }

    private List<UnbilledOrderDTO> rows(BillableOrderType type, UUID atHospital) {
        return charges.unbilled(type, atHospital, org.springframework.data.domain.PageRequest.of(0, 50)).getContent();
    }

    @Test
    @DisplayName("an act carried out without a visit is billed on a draft; the next one the same day joins it")
    void anActWithoutAVisitIsBilled() {
        UUID first = act("Suture", ProcedureOrderStatus.IN_PROGRESS, null, LocalDateTime.now());
        UUID second = act("Pansement", ProcedureOrderStatus.IN_PROGRESS, null, LocalDateTime.now());

        complete(first);
        complete(second);

        assertThat(linesOf(first)).singleElement().satisfies(line -> {
            assertThat(line.get("status")).isEqualTo("DRAFT");
            assertThat(line.get("patient_id")).isEqualTo(patient);
            assertThat(line.get("hospital_id")).isEqualTo(hospital);
            assertThat(line.get("item_description")).isEqualTo("Suture");
        });
        assertThat(linesOf(second)).singleElement()
            .satisfies(line -> assertThat(line.get("invoice")).isEqualTo(linesOf(first).get(0).get("invoice")));
        assertThat(listed(hospital)).isEmpty();

        // Said again: still one line.
        new TransactionTemplate(transactions).executeWithoutResult(status -> events.publishEvent(
            new BillableOrderServedEvent(BillableOrderType.PROCEDURE_ORDER, first, hospital)));
        assertThat(linesOf(first)).hasSize(1);
        assertThatThrownBy(() -> charges.billFromTheList(BillableOrderType.PROCEDURE_ORDER, first, hospital))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("an act of an open visit is left to its checkout, and one planned before joins the visit open that day")
    void anActOfAnOpenVisitWaitsForTheCheckout() {
        UUID open = visit("IN_PROGRESS", null);
        UUID planned = act("Biopsie", ProcedureOrderStatus.IN_PROGRESS, null, LocalDateTime.now().minusDays(2));

        complete(planned);

        assertThat(jdbc.queryForObject("SELECT encounter_id FROM clinical.procedure_orders WHERE id = ?", UUID.class,
            planned)).isEqualTo(open);
        assertThat(linesOf(planned)).isEmpty();
        assertThat(listed(hospital)).isEmpty();
    }

    @Test
    @DisplayName("an act ordered after its visit was closed is billed; one the checkout covered is not billed again")
    void anActAfterTheCheckoutIsBilled() {
        LocalDateTime checkout = LocalDateTime.now().minusHours(2);
        UUID closed = visit("COMPLETED", checkout);
        UUID before = act("Suture", ProcedureOrderStatus.IN_PROGRESS, closed, checkout.minusHours(1));
        UUID after = act("Pansement", ProcedureOrderStatus.IN_PROGRESS, closed, checkout.plusHours(1));

        complete(before);
        complete(after);

        assertThat(linesOf(before)).isEmpty();
        assertThat(linesOf(after)).hasSize(1);
        assertThat(listed(hospital)).isEmpty();
    }

    /** A checkout that bills the orders of the visit (its other lines are not this test's). */
    private void checkOut(UUID visit, LocalDateTime at) {
        jdbc.update("UPDATE clinical.encounters SET status = 'COMPLETED', checkout_timestamp = ? WHERE id = ?", at, visit);
        var checkout = new com.example.hms.service.billing.EncounterCheckoutChargeListener(encounters, invoices,
            treatments, assignments, numbers, tariffs, List.of(labSource, actSource, imagingSource));
        new TransactionTemplate(transactions).executeWithoutResult(status -> checkout.chargeVisit(
            new com.example.hms.event.EncounterCheckedOutEvent(visit, "ENC-" + tag(visit), patient, hospital, null, null,
                "OUTPATIENT", at)));
    }

    @Test
    @DisplayName("review of #1767: a lab order dated after its visit's checkout is billed once, and never listed")
    void aLabOrderDatedAfterTheCheckoutIsBilledOnce() {
        UUID visit = visit("IN_PROGRESS", null);
        UUID test = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        LocalDateTime checkout = LocalDateTime.now().minusHours(1);
        seeded(() -> {
            jdbc.update("""
                INSERT INTO lab.lab_test_definitions (id, test_code, name, hospital_id, is_active, created_at, updated_at)
                VALUES (?, ?, 'Glycemie', ?, true, now(), now())
                """, test, "GLY-" + tag(test), hospital);
            jdbc.update("""
                INSERT INTO lab.lab_orders (id, hospital_id, patient_id, encounter_id, lab_test_definition_id,
                    ordering_staff_id, assignment_id, status, order_datetime, priority, clinical_indication,
                    medical_necessity_note, primary_diagnosis_code, order_channel, documentation_shared_with_lab,
                    standing_order, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'RESULTED', ?, 'ROUTINE', 'Test', 'Test', 'R73', 'PORTAL', false, false,
                    now(), now())
                """, order, hospital, patient, visit, test, doctorStaff, doctorAssignment, checkout.plusDays(1));
        });

        checkOut(visit, checkout);

        assertThat(linesOf(order)).hasSize(1);
        assertThat(listed(hospital)).isEmpty();
        assertThat(charges.charge(BillableOrderType.LAB_ORDER, order, hospital)).isEmpty();
        assertThat(linesOf(order)).hasSize(1);
    }

    @Test
    @DisplayName("review of #1767: an act planned for a later day is billed when carried out, not at today's checkout")
    void anActPlannedForLaterIsBilledWhenCarriedOut() {
        LocalDateTime checkout = LocalDateTime.now().minusMinutes(1);
        UUID visit = visit("IN_PROGRESS", null);
        UUID later = act("Biopsie", ProcedureOrderStatus.SCHEDULED, visit, checkout.minusHours(2));
        UUID today = act("Suture", ProcedureOrderStatus.ORDERED, visit, checkout.minusHours(2));
        jdbc.update("UPDATE clinical.procedure_orders SET scheduled_datetime = ? WHERE id = ?", checkout.plusDays(7), later);

        checkOut(visit, checkout);

        assertThat(linesOf(today)).hasSize(1);
        assertThat(linesOf(later)).isEmpty();
        assertThat(listed(hospital)).isEmpty();

        jdbc.update("UPDATE clinical.procedure_orders SET status = 'IN_PROGRESS' WHERE id = ?", later);
        complete(later);
        assertThat(linesOf(later)).hasSize(1);
        assertThat(listed(hospital)).isEmpty();

        // Carried out with nobody billing it: the cashier sees it.
        UUID missed = act("Ponction", ProcedureOrderStatus.COMPLETED, visit, checkout.minusHours(2));
        jdbc.update("UPDATE clinical.procedure_orders SET scheduled_datetime = ? WHERE id = ?", checkout.plusDays(7), missed);
        assertThat(listed(hospital)).containsExactly(missed);
    }

    @Test
    @DisplayName("an act nobody could bill is on the cashier's list of its own hospital, until billed or set aside")
    void whatIsNotBilledIsListed() {
        UUID earlier = act("Suture", ProcedureOrderStatus.COMPLETED, null, LocalDateTime.now().minusDays(1));
        UUID unseen = act("Pansement", ProcedureOrderStatus.COMPLETED, visit("LEFT_WITHOUT_BEING_SEEN", null),
            LocalDateTime.now());
        act("Biopsie", ProcedureOrderStatus.ORDERED, null, LocalDateTime.now());
        act("Biopsie", ProcedureOrderStatus.CANCELLED, null, LocalDateTime.now());
        UUID elsewhere = hospital();

        assertThat(listed(hospital)).containsExactly(unseen, earlier);
        assertThat(charges.unbilledCounts(hospital)).isEqualTo(Map.of(BillableOrderType.PROCEDURE_ORDER, 2L));
        var secondPage = charges.unbilled(BillableOrderType.PROCEDURE_ORDER, hospital,
            org.springframework.data.domain.PageRequest.of(1, 1));
        assertThat(secondPage.getTotalElements()).isEqualTo(2);
        assertThat(secondPage.getContent()).extracting(UnbilledOrderDTO::orderId).containsExactly(earlier);
        assertThat(rows(BillableOrderType.PROCEDURE_ORDER, hospital)).extracting(UnbilledOrderDTO::label).containsExactly("Pansement", "Suture");
        assertThat(charges.unbilledCounts(elsewhere)).isEmpty();
        assertThat(rows(BillableOrderType.PROCEDURE_ORDER, elsewhere)).isEmpty();
        assertThatThrownBy(() -> charges.billFromTheList(BillableOrderType.PROCEDURE_ORDER, earlier, elsewhere))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> charges.setAside(BillableOrderType.PROCEDURE_ORDER, earlier, elsewhere,
            OrderChargeSetAsideReason.NOT_CHARGED, doctorUser)).isInstanceOf(ResourceNotFoundException.class);

        charges.billFromTheList(BillableOrderType.PROCEDURE_ORDER, earlier, hospital);
        charges.setAside(BillableOrderType.PROCEDURE_ORDER, unseen, hospital, OrderChargeSetAsideReason.BILLED_BY_HAND,
            doctorUser);

        assertThat(linesOf(earlier)).hasSize(1);
        assertThat(listed(hospital)).isEmpty();
        // Set aside, it is not billed behind the cashier's back.
        assertThat(charges.charge(BillableOrderType.PROCEDURE_ORDER, unseen, hospital)).isEmpty();
    }

    @Test
    @DisplayName("with nobody to own the line the act is refused with the reason, and stays on the list")
    void anActNobodyCanOwnStaysListed() {
        jdbc.update("UPDATE security.user_role_hospital_assignment SET is_active = false WHERE id = ?", doctorAssignment);
        UUID act = act("Suture", ProcedureOrderStatus.IN_PROGRESS, null, LocalDateTime.now());

        complete(act);

        assertThat(linesOf(act)).isEmpty();
        assertThat(listed(hospital)).containsExactly(act);
        assertThatThrownBy(() -> charges.billFromTheList(BillableOrderType.PROCEDURE_ORDER, act, hospital))
            .isInstanceOfSatisfying(BusinessException.class,
                refused -> assertThat(refused.getMessageKey()).isEqualTo("billing.orderCharge.noOwner"));
    }

    @Test
    @DisplayName("a transfusion without a visit is billed for the units given, and later units only for what is left")
    void aTransfusionWithoutAVisitIsBilledByItsUnits() {
        UUID request = UUID.randomUUID();
        seeded(() -> jdbc.update("""
            INSERT INTO clinical.transfusion_requests (id, version, patient_id, hospital_id, product_type,
                units_requested, indication, urgency, status, requested_by_staff_id, requested_at, created_at, updated_at)
            VALUES (?, 0, ?, ?, 'PACKED_RED_CELLS', 3, 'Test', 'ROUTINE', 'ISSUED', ?, now(), now(), now())
            """, request, patient, hospital, doctorStaff));
        bag(request);
        bag(request);
        assertThat(rows(BillableOrderType.TRANSFUSION, hospital)).singleElement()
            .satisfies(row -> assertThat(row.label()).isNotBlank().doesNotContain("productType")
                .matches(label -> Character.isUpperCase(label.charAt(0)), "starts with a capital (R116-P1-03)"));

        charges.billFromTheList(BillableOrderType.TRANSFUSION, request, hospital);
        bag(request);
        jdbc.update("UPDATE clinical.transfusion_requests SET status = 'COMPLETED' WHERE id = ?", request);
        new TransactionTemplate(transactions).executeWithoutResult(status -> events.publishEvent(
            new BillableOrderServedEvent(BillableOrderType.TRANSFUSION, request, hospital)));

        assertThat(linesOf(request)).extracting(line -> line.get("quantity")).containsExactly(2, 1);
        assertThat(listed(hospital)).isEmpty();
    }

    private void bag(UUID request) {
        seeded(() -> jdbc.update("""
            INSERT INTO clinical.blood_units (id, hospital_id, request_id, unit_number, product_type, abo_group,
                rh_factor, expires_on, status, created_at, updated_at)
            VALUES (?, ?, ?, ?, 'PACKED_RED_CELLS', 'O', 'NEGATIVE', current_date + 20, 'TRANSFUSED', now(), now())
            """, UUID.randomUUID(), hospital, request, "ACT-" + tag(UUID.randomUUID())));
    }

    /** An imaging order names no clinician to own its line: the billing desk does. */
    private void aBillingDesk() {
        jdbc.update("""
            UPDATE security.user_role_hospital_assignment SET role_id =
                (SELECT id FROM security.roles WHERE code = 'ROLE_BILLING_SPECIALIST') WHERE id = ?
            """, doctorAssignment);
    }

    private UUID scan(UUID visit, String study, String status, java.time.LocalDate planned) {
        UUID scan = UUID.randomUUID();
        seeded(() -> jdbc.update("""
            INSERT INTO clinical.imaging_orders (id, patient_id, hospital_id, encounter_id, modality, study_type,
                priority, status, scheduled_date, ordered_at, created_at, updated_at)
            VALUES (?, ?, ?, ?, 'XRAY', ?, 'ROUTINE', ?, ?, ?, now(), now())
            """, scan, patient, hospital, visit, study, status, planned, LocalDateTime.now().minusHours(3)));
        return scan;
    }

    @Test
    @DisplayName("S1767-1: an examination planned for a later day is not on today's invoice; carried out, it is listed")
    void anExaminationPlannedForLaterIsListedWhenCarriedOut() {
        aBillingDesk();
        LocalDateTime checkout = LocalDateTime.now().minusMinutes(1);
        UUID visit = visit("IN_PROGRESS", null);
        UUID later = scan(visit, "Radio thorax", "SCHEDULED", checkout.toLocalDate().plusDays(7));
        UUID arrived = scan(visit, "Radio bassin", "SCHEDULED", checkout.toLocalDate().plusDays(7));
        jdbc.update("UPDATE clinical.imaging_orders SET checked_in_at = now() WHERE id = ?", arrived);
        UUID today = scan(visit, "Radio main", "SCHEDULED", checkout.toLocalDate());
        UUID unplanned = scan(visit, "Radio genou", "ORDERED", null);

        checkOut(visit, checkout);

        assertThat(linesOf(later)).isEmpty();
        assertThat(linesOf(arrived)).hasSize(1);
        assertThat(linesOf(today)).hasSize(1);
        assertThat(linesOf(unplanned)).hasSize(1);
        assertThat(listed(hospital)).as("not carried out yet").isEmpty();

        jdbc.update("UPDATE clinical.imaging_orders SET status = 'COMPLETED', completed_at = now() WHERE hospital_id = ?",
            hospital);
        assertThat(listed(hospital)).as("those the checkout billed are not listed").containsExactly(later);
        charges.billFromTheList(BillableOrderType.IMAGING_ORDER, later, hospital);
        assertThat(linesOf(later)).hasSize(1);
        assertThat(listed(hospital)).isEmpty();
    }

    @Test
    @DisplayName("S1767-1: an examination brought forward to the day of the checkout after it is still listed")
    void anExaminationBroughtForwardIsListed() {
        aBillingDesk();
        LocalDateTime checkout = LocalDateTime.now().minusMinutes(1);
        UUID visit = visit("IN_PROGRESS", null);
        UUID scan = scan(visit, "Radio thorax", "SCHEDULED", checkout.toLocalDate().plusDays(7));
        checkOut(visit, checkout);

        jdbc.update("UPDATE clinical.imaging_orders SET scheduled_date = ?, status = 'COMPLETED' WHERE id = ?",
            checkout.toLocalDate(), scan);

        assertThat(listed(hospital)).containsExactly(scan);
        charges.billFromTheList(BillableOrderType.IMAGING_ORDER, scan, hospital);
        assertThat(linesOf(scan)).hasSize(1);
    }

    @Test
    @DisplayName("an examination done without a visit is listed and billed like an act")
    void anImagingOrderWithoutAVisitIsListed() {
        UUID scan = UUID.randomUUID();
        seeded(() -> jdbc.update("""
            INSERT INTO clinical.imaging_orders (id, patient_id, hospital_id, modality, study_type, priority, status,
                ordered_at, created_at, updated_at)
            VALUES (?, ?, ?, 'XRAY', 'Radio thorax', 'ROUTINE', 'COMPLETED', now(), now(), now())
            """, scan, patient, hospital));
        assertThatThrownBy(() -> charges.billFromTheList(BillableOrderType.IMAGING_ORDER, scan, hospital))
            .as("no clinician recorded and no billing desk").isInstanceOf(BusinessException.class);
        aBillingDesk();

        assertThat(listed(hospital)).containsExactly(scan);
        charges.billFromTheList(BillableOrderType.IMAGING_ORDER, scan, hospital);
        assertThat(linesOf(scan)).hasSize(1);
        assertThat(listed(hospital)).isEmpty();
    }

    /** {@code first} holds the draft's lock; {@code order} is billed meanwhile, waits, and goes on once it is committed. */
    private void billWhileHeld(UUID draft, String change, Object[] values, UUID order) throws Exception {
        var held = new java.util.concurrent.CountDownLatch(1);
        var mayCommit = new java.util.concurrent.CountDownLatch(1);
        var cashier = java.util.concurrent.CompletableFuture.runAsync(() ->
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                jdbc.update("UPDATE billing.billing_invoices SET " + change + " WHERE id = ?",
                    java.util.stream.Stream.concat(java.util.Arrays.stream(values), java.util.stream.Stream.of(draft))
                        .toArray());
                held.countDown();
                try {
                    if (!mayCommit.await(60, java.util.concurrent.TimeUnit.SECONDS)) {
                        throw new IllegalStateException("not released");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }));
        java.util.concurrent.CompletableFuture<?> billing;
        try {
            assertThat(held.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            billing = java.util.concurrent.CompletableFuture.runAsync(() ->
                charges.billFromTheList(BillableOrderType.PROCEDURE_ORDER, order, hospital));
            java.util.concurrent.CompletableFuture<?> waiting = billing;
            assertThatThrownBy(() -> waiting.get(2, java.util.concurrent.TimeUnit.SECONDS)).as("it waits")
                .isInstanceOf(java.util.concurrent.TimeoutException.class);
        } finally {
            mayCommit.countDown();
        }
        cashier.get(30, java.util.concurrent.TimeUnit.SECONDS);
        billing.get(30, java.util.concurrent.TimeUnit.SECONDS);
    }

    @Test
    @DisplayName("review of #1801: a draft given another patient, a visit, another day or other notes while an order waits "
        + "for it does not take the order")
    void aDraftChangedMeanwhileTakesNoOrder() throws Exception {
        UUID otherPatient = UUID.randomUUID();
        seeded(() -> jdbc.update("""
            INSERT INTO clinical.patients (id, user_id, first_name, last_name, date_of_birth, phone_number_primary,
                is_active, created_at, updated_at)
            VALUES (?, ?, 'Binta', 'Fixture', DATE '1985-02-01', ?, true, now(), now())
            """, otherPatient, UUID.randomUUID(), "+226 71 " + tag(otherPatient)));
        Map<String, Object[]> changes = new java.util.LinkedHashMap<>();
        changes.put("patient_id = ?", new Object[] {otherPatient});
        changes.put("encounter_id = ?", new Object[] {visit("COMPLETED", LocalDateTime.now().minusHours(3))});
        changes.put("invoice_date = current_date - 1", new Object[0]);
        changes.put("notes_code = NULL, notes = 'Note du caissier'", new Object[0]);
        for (Map.Entry<String, Object[]> change : changes.entrySet()) {
            UUID first = act("Suture", ProcedureOrderStatus.COMPLETED, null, LocalDateTime.now());
            UUID draft = charges.billFromTheList(BillableOrderType.PROCEDURE_ORDER, first, hospital).getId();
            UUID next = act("Pansement", ProcedureOrderStatus.COMPLETED, null, LocalDateTime.now());

            billWhileHeld(draft, change.getKey(), change.getValue(), next);

            assertThat(linesOf(next)).as(change.getKey()).singleElement().satisfies(line -> {
                assertThat(line.get("invoice")).isNotEqualTo(draft);
                assertThat(line.get("patient_id")).isEqualTo(patient);
            });
            // The new draft is not the next round's.
            jdbc.update("UPDATE billing.billing_invoices SET status = 'SENT' WHERE hospital_id = ?", hospital);
        }
    }
}
