package com.example.hms.architecture;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.mapper.BillingInvoiceMapper;
import com.example.hms.mapper.StaffMapper;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.PriceListItem;
import com.example.hms.payload.dto.BillingInvoiceResponseDTO;
import com.example.hms.payload.dto.BillingInvoiceSearchRequest;
import com.example.hms.payload.dto.StaffResponseDTO;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.InvoiceItemRepository;
import com.example.hms.repository.InvoiceRefundRepository;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PaymentTransactionRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.TreatmentRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.repository.PriceListItemRepository;
import com.example.hms.repository.PriceListPriceRepository;
import com.example.hms.repository.pharmacy.PharmacyPaymentRepository;
import com.example.hms.repository.pharmacy.PharmacySaleRepository;
import com.example.hms.security.audit.CrossTenantReadAudit;
import com.example.hms.security.auth.TenantRoleAssignmentAccessor;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.BillingInvoiceServiceImpl;
import com.example.hms.service.InvoiceNumberAllocator;
import com.example.hms.service.PdfInvoiceService;
import com.example.hms.service.StaffServiceImpl;
import com.example.hms.service.UserRoleHospitalAssignmentService;
import com.example.hms.service.billing.PriceListLinks;
import com.example.hms.service.billing.PriceListService;
import com.example.hms.service.payment.PaymentReferenceRegistry;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Lists follow the selected hospital. Two hospitals each hold an invoice, a price list item and a staff member;
 * the stores below answer as the database does (the rows of the hospital asked for, every row when none is
 * named). Whoever selected hospital A, with the {@code X-Hospital-Id} the portal sends, reads A's rows only on
 * the invoice list, the price list and the staff directory: a super-admin who picked A, and a caller holding
 * both hospitals who named A. The scope is resolved by the real {@link ActingScopeResolver} and
 * {@link RoleValidator}, so a list that stops asking them fails here.
 *
 * <p>The all-hospitals view stays the verified super-admin's who named no hospital.
 */
class SelectedHospitalListScopeGuardTest {

    private static final UUID HOSPITAL_A = UUID.randomUUID();
    private static final UUID HOSPITAL_B = UUID.randomUUID();
    private static final UUID CALLER = UUID.randomUUID();

    private final BillingInvoiceRepository invoices = mock(BillingInvoiceRepository.class);
    private final PriceListItemRepository priceItems = mock(PriceListItemRepository.class);
    private final PriceListPriceRepository prices = mock(PriceListPriceRepository.class);
    private final StaffRepository staff = mock(StaffRepository.class);
    private final StaffMapper staffMapper = mock(StaffMapper.class);
    private final UserRoleHospitalAssignmentRepository assignments = mock(UserRoleHospitalAssignmentRepository.class);

    private BillingInvoiceServiceImpl invoiceService;
    private PriceListService priceListService;
    private StaffServiceImpl staffService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ObjectProvider<CrossTenantReadAudit> audit = mock(ObjectProvider.class);
        ActingScopeResolver resolver =
            new ActingScopeResolver(mock(TenantRoleAssignmentAccessor.class), assignments, audit);
        RoleValidator roles = new RoleValidator(assignments, resolver);

        PaymentTransactionRepository payments = mock(PaymentTransactionRepository.class);
        InvoiceRefundRepository refunds = mock(InvoiceRefundRepository.class);
        invoiceService = new BillingInvoiceServiceImpl(invoices, mock(PatientRepository.class),
            mock(HospitalRepository.class), mock(EncounterRepository.class), mock(InvoiceItemRepository.class),
            mock(PdfInvoiceService.class), new BillingInvoiceMapper(), roles, payments, resolver,
            mock(PatientHospitalRegistrationRepository.class), mock(InvoiceNumberAllocator.class),
            mock(PlatformTransactionManager.class),
            new PaymentReferenceRegistry(payments, mock(PharmacyPaymentRepository.class),
                mock(PharmacySaleRepository.class), refunds));

        LabTestDefinitionRepository labTests = mock(LabTestDefinitionRepository.class);
        TreatmentRepository treatments = mock(TreatmentRepository.class);
        priceListService = new PriceListService(priceItems, prices, new PriceListLinks(labTests, treatments),
            mock(InvoiceItemRepository.class), labTests, treatments, mock(UserRepository.class),
            mock(HospitalRepository.class), roles, resolver, mock(AuditEventLogService.class),
            Clock.fixed(Instant.parse("2026-12-10T10:00:00Z"), ZoneOffset.UTC), "Africa/Ouagadougou");

        staffService = new StaffServiceImpl(staff, mock(DepartmentRepository.class), staffMapper,
            mock(MessageSource.class), mock(HospitalRepository.class), mock(UserRepository.class), assignments,
            mock(RoleRepository.class), resolver, mock(UserRoleHospitalAssignmentService.class),
            mock(com.example.hms.service.StaffDeactivationEffects.class));

        twoHospitalsOfRows();
    }

    @AfterEach
    void clear() {
        HospitalContextHolder.clear();
    }

    /** Each store answers with the rows of the hospital asked for, and with every row when none is named. */
    private void twoHospitalsOfRows() {
        BillingInvoice invoiceA = invoice(HOSPITAL_A, "CTA-2026-000001");
        BillingInvoice invoiceB = invoice(HOSPITAL_B, "CTB-2026-000002");
        when(invoices.findAllWithFilters(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .thenAnswer(call -> {
                UUID hospitalId = call.getArgument(1);
                List<BillingInvoice> rows = List.of(invoiceA, invoiceB).stream()
                    .filter(row -> hospitalId == null || hospitalId.equals(row.getHospital().getId()))
                    .toList();
                return new PageImpl<>(rows);
            });

        PriceListItem itemA = priceItem(HOSPITAL_A, "CONS-A");
        PriceListItem itemB = priceItem(HOSPITAL_B, "CONS-B");
        when(priceItems.findAllByOrderByCodeAsc()).thenReturn(List.of(itemA, itemB));
        when(priceItems.findByHospitalIdOrderByCodeAsc(any())).thenAnswer(call -> {
            UUID hospitalId = call.getArgument(0);
            return List.of(itemA, itemB).stream().filter(row -> hospitalId.equals(row.getHospitalId())).toList();
        });
        when(prices.findByItemIds(any())).thenReturn(List.of());

        Staff staffA = staffAt(HOSPITAL_A);
        Staff staffB = staffAt(HOSPITAL_B);
        when(staff.findAllExcludingDeletedUsers()).thenReturn(List.of(staffA, staffB));
        when(staff.findByHospitalIdInExcludingDeletedUsers(any())).thenAnswer(call -> {
            Collection<UUID> hospitalIds = call.getArgument(0);
            return List.of(staffA, staffB).stream()
                .filter(row -> hospitalIds.contains(row.getHospital().getId())).toList();
        });
        when(staffMapper.toStaffDTO(any())).thenAnswer(call -> {
            Staff row = call.getArgument(0);
            StaffResponseDTO dto = new StaffResponseDTO();
            dto.setHospitalId(row.getHospital().getId().toString());
            return dto;
        });
    }

    // ───────────────────────── a super-admin who selected hospital A ─────────────────────────

    @Test
    void theInvoiceListOfASuperAdminWhoSelectedAHospitalHoldsThatHospitalOnly() {
        selected(superAdmin());

        assertThat(invoiceNumbers()).containsExactly("CTA-2026-000001");
    }

    @Test
    void thePriceListOfASuperAdminWhoSelectedAHospitalHoldsThatHospitalOnly() {
        selected(superAdmin());

        assertThat(priceListService.list(null, true)).extracting(dto -> dto.getHospitalId())
            .containsExactly(HOSPITAL_A);
        verify(priceItems, never()).findAllByOrderByCodeAsc();
    }

    @Test
    void theStaffDirectoryOfASuperAdminWhoSelectedAHospitalHoldsThatHospitalOnly() {
        selected(superAdmin());

        assertThat(staffHospitals()).containsExactly(HOSPITAL_A.toString());
        verify(staff, never()).findAllExcludingDeletedUsers();
    }

    // ───────────────────────── a caller of both hospitals who named hospital A ─────────────────────────

    @Test
    void theInvoiceListOfACallerOfTwoHospitalsWhoNamedOneHoldsThatHospitalOnly() {
        selected(staffOfBothHospitals());

        assertThat(invoiceNumbers()).containsExactly("CTA-2026-000001");
    }

    @Test
    void theStaffDirectoryOfACallerOfTwoHospitalsWhoNamedOneHoldsThatHospitalOnly() {
        selected(staffOfBothHospitals());

        assertThat(staffHospitals()).containsExactly(HOSPITAL_A.toString());
    }

    @Test
    void anInvoiceSearchNamingAnotherHospitalThanTheSelectedOneIsRefused() {
        selected(superAdmin());
        BillingInvoiceSearchRequest other = BillingInvoiceSearchRequest.builder().hospitalId(HOSPITAL_B).build();

        assertThatThrownBy(() -> invoiceService.searchInvoices(other, PageRequest.of(0, 20), Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
    }

    // ───────────────────────── the limits that stay ─────────────────────────

    @Test
    void aCallerOfOneHospitalKeepsThatHospitalOnEveryList() {
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(CALLER)
            .activeHospitalId(HOSPITAL_A)
            .permittedHospitalIds(Set.of(HOSPITAL_A))
            .staffHospitalIds(Set.of(HOSPITAL_A))
            .build());

        assertThat(invoiceNumbers()).containsExactly("CTA-2026-000001");
        assertThat(staffHospitals()).containsExactly(HOSPITAL_A.toString());
    }

    @Test
    void aCallerOfTwoHospitalsWhoNamedNoneReadsTheStaffOfBoth() {
        // The caller selected nothing: the context the auth filters build for several workplaces and no header.
        HospitalContextHolder.setContext(staffOfBothHospitals().toBuilder()
            .scopeRefusal(com.example.hms.security.tenant.ActingScope.Reason.AMBIGUOUS).build());

        assertThat(staffHospitals()).containsExactlyInAnyOrder(HOSPITAL_A.toString(), HOSPITAL_B.toString());
    }

    @Test
    void theAllHospitalsViewStaysTheSuperAdminsWhoNamedNone() {
        HospitalContextHolder.setContext(superAdmin());

        assertThat(invoiceNumbers()).containsExactlyInAnyOrder("CTA-2026-000001", "CTB-2026-000002");
        assertThat(priceListService.list(null, true)).hasSize(2);
        assertThat(staffHospitals()).containsExactlyInAnyOrder(HOSPITAL_A.toString(), HOSPITAL_B.toString());
    }

    // ───────────────────────── fixtures ─────────────────────────

    /** The context of a request carrying {@code X-Hospital-Id: A}, as the request filters build it. */
    private static void selected(HospitalContext caller) {
        HospitalContextHolder.setContext(caller.actingAt(HOSPITAL_A));
    }

    private static HospitalContext superAdmin() {
        return HospitalContext.builder().principalUserId(CALLER).superAdmin(true).build();
    }

    private static HospitalContext staffOfBothHospitals() {
        return HospitalContext.builder()
            .principalUserId(CALLER)
            .permittedHospitalIds(Set.of(HOSPITAL_A, HOSPITAL_B))
            .staffHospitalIds(Set.of(HOSPITAL_A, HOSPITAL_B))
            .build();
    }

    private List<String> invoiceNumbers() {
        Page<BillingInvoiceResponseDTO> page = invoiceService.searchInvoices(null, PageRequest.of(0, 20), Locale.FRENCH);
        return page.getContent().stream().map(BillingInvoiceResponseDTO::getInvoiceNumber).toList();
    }

    private List<String> staffHospitals() {
        return staffService.getAllStaff(Locale.FRENCH).stream().map(StaffResponseDTO::getHospitalId).toList();
    }

    private static BillingInvoice invoice(UUID hospitalId, String number) {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        BillingInvoice invoice = new BillingInvoice();
        invoice.setId(UUID.randomUUID());
        invoice.setHospital(hospital);
        invoice.setInvoiceNumber(number);
        invoice.setStatus(InvoiceStatus.SENT);
        return invoice;
    }

    private static PriceListItem priceItem(UUID hospitalId, String code) {
        PriceListItem item = new PriceListItem();
        item.setId(UUID.randomUUID());
        item.setHospitalId(hospitalId);
        item.setCode(code);
        item.setLabel(code);
        item.setActive(true);
        return item;
    }

    private static Staff staffAt(UUID hospitalId) {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        Staff row = new Staff();
        row.setId(UUID.randomUUID());
        row.setHospital(hospital);
        return row;
    }
}
