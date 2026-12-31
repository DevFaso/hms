package com.example.hms.service;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.PaymentMethod;
import com.example.hms.enums.PaymentStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.model.PaymentTransaction;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.BillingInvoiceMapper;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.BillingInvoiceRequestDTO;
import com.example.hms.payload.dto.BillingInvoiceResponseDTO;
import com.example.hms.payload.dto.BillingInvoiceSearchRequest;
import com.example.hms.payload.dto.InvoicePdfResponseDTO;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.InvoiceItemRepository;
import com.example.hms.repository.PatientRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BillingInvoiceServiceImplTest {

    @Mock
    private BillingInvoiceRepository invoiceRepository;
    @Mock
    private PatientRepository patientRepository;
    @Mock
    private HospitalRepository hospitalRepository;
    @Mock
    private EncounterRepository encounterRepository;
    @Mock
    private InvoiceItemRepository invoiceItemRepository;
    @Mock
    private PdfInvoiceService pdfInvoiceService;
    @Mock
    private com.example.hms.utility.RoleValidator roleValidator;

    @Mock
    private com.example.hms.repository.PaymentTransactionRepository paymentTransactionRepository;
    @Mock
    private com.example.hms.security.tenant.ActingScopeResolver actingScopeResolver;
    @Mock
    private com.example.hms.repository.PatientHospitalRegistrationRepository registrationRepository;
    @Mock
    private InvoiceNumberAllocator invoiceNumberAllocator;
    @Mock
    private org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Mock
    private com.example.hms.repository.pharmacy.PharmacyPaymentRepository pharmacyPaymentRepository;
    @Mock
    private com.example.hms.repository.pharmacy.PharmacySaleRepository pharmacySaleRepository;

    @Mock
    private com.example.hms.repository.InvoiceRefundRepository invoiceRefundRepository;

    private static final UUID HOSPITAL_ID = UUID.randomUUID();

    private BillingInvoiceServiceImpl billingInvoiceService;
    private BillingInvoiceMapper invoiceMapper;
    private AutoCloseable mocks;

    @BeforeEach
    void setUp() {
        mocks = MockitoAnnotations.openMocks(this);
        // The locked read returns whatever a test stubbed for the plain read,
        // and a transition wins unless a test says it lost the race.
        when(invoiceRepository.findLockedById(any()))
            .thenAnswer(inv -> invoiceRepository.findById(inv.getArgument(0)));
        when(invoiceRepository.findLockedForStaff(any(), any()))
            .thenAnswer(inv -> invoiceRepository.findLockedById(inv.getArgument(0)));
        when(invoiceRepository.findLockedOfPatient(any(), any()))
            .thenAnswer(inv -> invoiceRepository.findLockedById(inv.getArgument(0)));
        when(paymentTransactionRepository.transitionStatus(any(), any(), any(), any())).thenReturn(1);
        invoiceMapper = new BillingInvoiceMapper();
        billingInvoiceService = new BillingInvoiceServiceImpl(
            invoiceRepository,
            patientRepository,
            hospitalRepository,
            encounterRepository,
            invoiceItemRepository,
            pdfInvoiceService,
            invoiceMapper,
            roleValidator,
            paymentTransactionRepository,
            actingScopeResolver,
            registrationRepository,
            invoiceNumberAllocator,
            transactionManager,
            // QA D1129: the real registry over the mocked ledgers.
            new com.example.hms.service.payment.PaymentReferenceRegistry(paymentTransactionRepository,
                pharmacyPaymentRepository, pharmacySaleRepository, invoiceRefundRepository)
        );
        billingInvoiceService.setRefundRepository(invoiceRefundRepository);
    }

    @AfterEach
    void tearDown() throws Exception {
        LocaleContextHolder.resetLocaleContext();
        mocks.close();
    }

    private Hospital pinnedHospital() {
        Hospital hospital = new Hospital();
        hospital.setId(HOSPITAL_ID);
        hospital.setName("General Hospital");
        hospital.setCode("GH");
        when(actingScopeResolver.requirePinned()).thenReturn(HOSPITAL_ID);
        when(hospitalRepository.findClinicalById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));
        when(invoiceNumberAllocator.next(any(Hospital.class), any(LocalDate.class))).thenReturn("GH-2026-000001");
        when(invoiceRepository.saveAndFlush(any(BillingInvoice.class))).thenAnswer(invocation -> {
            BillingInvoice invoice = invocation.getArgument(0);
            invoice.setId(UUID.randomUUID());
            return invoice;
        });
        return hospital;
    }

    private Patient registeredPatient() {
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        patient.setPhoneNumberPrimary("+22670000000");
        when(patientRepository.findById(patient.getId())).thenReturn(Optional.of(patient));
        when(registrationRepository.existsByPatientIdAndHospitalId(patient.getId(), HOSPITAL_ID)).thenReturn(true);
        return patient;
    }

    private BillingInvoiceRequestDTO.BillingInvoiceRequestDTOBuilder requestFor(Patient patient) {
        return BillingInvoiceRequestDTO.builder()
            .patientId(patient.getId())
            .invoiceDate(LocalDate.of(2026, 10, 1))
            .dueDate(LocalDate.of(2026, 10, 31));
    }

    @Test
    void createInvoice_assignsDefaultsWhenMissingValues() {
        pinnedHospital();
        Patient patient = registeredPatient();

        billingInvoiceService.createInvoice(requestFor(patient).build(), Locale.ENGLISH);

        ArgumentCaptor<BillingInvoice> invoiceCaptor = ArgumentCaptor.forClass(BillingInvoice.class);
        verify(invoiceRepository).saveAndFlush(invoiceCaptor.capture());
        BillingInvoice persisted = invoiceCaptor.getValue();
        assertEquals(BigDecimal.ZERO, persisted.getTotalAmount());
        assertEquals(BigDecimal.ZERO, persisted.getAmountPaid());
        assertEquals(InvoiceStatus.DRAFT, persisted.getStatus());
    }

    /** QA D537: the create response names who created the invoice. */
    @Test
    void createInvoice_responseNamesTheCreator_D537() {
        pinnedHospital();
        Patient patient = registeredPatient();
        UUID creatorId = UUID.randomUUID();
        com.example.hms.model.User creator = new com.example.hms.model.User();
        org.springframework.test.util.ReflectionTestUtils.setField(creator, "id", creatorId);
        creator.setFirstName("Awa");
        creator.setLastName("Biller");
        com.example.hms.repository.UserRepository users = mock(com.example.hms.repository.UserRepository.class);
        when(users.findById(creatorId)).thenReturn(Optional.of(creator));
        billingInvoiceService.setUserRepository(users);
        when(roleValidator.getCurrentUserId()).thenReturn(creatorId);

        BillingInvoiceResponseDTO response = billingInvoiceService.createInvoice(
            requestFor(patient).totalAmount(new BigDecimal("5000")).build(), Locale.ENGLISH);

        assertEquals("Awa Biller", response.getCreatedByName());
    }

    @Test
    void createInvoice_phoneOnlyPatientByIdKeepsTheTypedTotal_D72_D92() {
        pinnedHospital();
        Patient patient = registeredPatient();

        BillingInvoiceResponseDTO response = billingInvoiceService.createInvoice(
            requestFor(patient).totalAmount(new BigDecimal("15000")).build(), Locale.ENGLISH);

        assertEquals(new BigDecimal("15000"), response.getTotalAmount());
        assertEquals(patient.getId().toString(), response.getPatientId());
        verify(patientRepository, never()).findByUsernameOrEmail(any());
    }

    @Test
    void createInvoice_ignoresTypedAmountPaid_D91() {
        pinnedHospital();
        Patient patient = registeredPatient();

        BillingInvoiceResponseDTO response = billingInvoiceService.createInvoice(
            requestFor(patient).totalAmount(new BigDecimal("100")).amountPaid(new BigDecimal("100"))
                .build(), Locale.ENGLISH);

        assertEquals(BigDecimal.ZERO, response.getAmountPaid());
        assertEquals("GH-2026-000001", response.getInvoiceNumber());
    }

    @Test
    void createInvoice_withoutAPatientNamesTheField_D1282() {
        pinnedHospital();
        BillingInvoiceRequestDTO request = BillingInvoiceRequestDTO.builder()
            .invoiceDate(LocalDate.of(2026, 10, 1)).dueDate(LocalDate.of(2026, 10, 31)).build();

        com.example.hms.exception.FieldBusinessException refused = assertThrows(
            com.example.hms.exception.FieldBusinessException.class,
            () -> billingInvoiceService.createInvoice(request, Locale.ENGLISH));

        assertEquals("patientId", refused.getField());
        assertEquals("billing.invoice.patientRequired", refused.getMessageKey());
        verify(invoiceRepository, never()).saveAndFlush(any());
    }

    @Test
    void createInvoice_typedNumberIsRefusedNotRewritten_D183() {
        pinnedHospital();
        Patient patient = registeredPatient();
        BillingInvoiceRequestDTO request = requestFor(patient).invoiceNumber("TYPED-1").build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.createInvoice(request, Locale.ENGLISH));

        assertEquals("billing.invoice.numberAssignedByServer", refused.getMessageKey());
        verify(invoiceRepository, never()).saveAndFlush(any());
    }

    @Test
    void createInvoice_refusesAPaidStatus_D91() {
        pinnedHospital();
        Patient patient = registeredPatient();

        assertThrows(com.example.hms.exception.BusinessException.class, () -> billingInvoiceService.createInvoice(
            requestFor(patient).status(InvoiceStatus.PAID).build(), Locale.ENGLISH));
        verify(invoiceRepository, never()).saveAndFlush(any());
    }

    @Test
    void createInvoice_sameClientRequestIdReturnsTheFirstInvoice_D94() {
        pinnedHospital();
        Patient patient = registeredPatient();
        UUID key = UUID.randomUUID();
        BillingInvoice first = payableInvoice(patient.getId());
        first.setInvoiceNumber("GH-2026-000007");
        when(invoiceRepository.findByHospital_IdAndClientRequestId(HOSPITAL_ID, key)).thenReturn(Optional.of(first));

        BillingInvoiceResponseDTO response = billingInvoiceService.createInvoice(
            requestFor(patient).clientRequestId(key).build(), Locale.ENGLISH);

        assertEquals("GH-2026-000007", response.getInvoiceNumber());
        verify(invoiceRepository, never()).saveAndFlush(any());
        verify(invoiceNumberAllocator, never()).next(any(), any());
    }

    @Test
    void createInvoice_lostRaceOnClientRequestIdReturnsTheWinner_D94() {
        pinnedHospital();
        Patient patient = registeredPatient();
        UUID key = UUID.randomUUID();
        BillingInvoice winner = payableInvoice(patient.getId());
        winner.setInvoiceNumber("GH-2026-000008");
        // Both submits miss the pre-check; the loser's insert hits the unique index.
        when(invoiceRepository.findByHospital_IdAndClientRequestId(HOSPITAL_ID, key))
            .thenReturn(Optional.empty(), Optional.of(winner));
        when(invoiceRepository.saveAndFlush(any(BillingInvoice.class)))
            .thenThrow(new org.springframework.dao.DataIntegrityViolationException("uk_bi_hospital_client_request"));

        BillingInvoiceResponseDTO response = billingInvoiceService.createInvoice(
            requestFor(patient).clientRequestId(key).build(), Locale.ENGLISH);

        assertEquals("GH-2026-000008", response.getInvoiceNumber());
        verify(transactionManager).rollback(any());
    }

    @Test
    void createInvoice_integrityViolationWithoutKeyStillFails() {
        pinnedHospital();
        Patient patient = registeredPatient();
        when(invoiceRepository.saveAndFlush(any(BillingInvoice.class)))
            .thenThrow(new org.springframework.dao.DataIntegrityViolationException("other"));

        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
            () -> billingInvoiceService.createInvoice(requestFor(patient).build(), Locale.ENGLISH));
    }

    @Test
    void createInvoice_patientOfAnotherHospitalIsNotFound() {
        pinnedHospital();
        Patient patient = registeredPatient();
        when(registrationRepository.existsByPatientIdAndHospitalId(patient.getId(), HOSPITAL_ID)).thenReturn(false);

        BillingInvoiceRequestDTO request = requestFor(patient).build();
        assertThrows(ResourceNotFoundException.class,
            () -> billingInvoiceService.createInvoice(request, Locale.ENGLISH));
    }

    private BillingInvoice existingInvoice(InvoiceStatus status, String paid) {
        Hospital hospital = new Hospital();
        hospital.setId(HOSPITAL_ID);
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        BillingInvoice invoice = BillingInvoice.builder()
            .patient(patient).hospital(hospital).invoiceNumber("GH-2026-000001")
            .invoiceDate(LocalDate.of(2026, 10, 1)).dueDate(LocalDate.of(2026, 10, 31))
            .totalAmount(new BigDecimal("500")).amountPaid(new BigDecimal(paid)).status(status).build();
        invoice.setId(UUID.randomUUID());
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
        when(roleValidator.requireActiveHospitalId()).thenReturn(HOSPITAL_ID);
        return invoice;
    }

    private BillingInvoiceRequestDTO.BillingInvoiceRequestDTOBuilder editOf() {
        return BillingInvoiceRequestDTO.builder()
            .invoiceDate(LocalDate.of(2026, 10, 1)).dueDate(LocalDate.of(2026, 10, 31));
    }

    @Test
    void updateInvoice_savesTheTypedTotalOfAnInvoiceWithoutLines_D72() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");

        BillingInvoiceResponseDTO response = billingInvoiceService.updateInvoice(invoice.getId(),
            editOf().totalAmount(new BigDecimal("15000")).build(), Locale.ENGLISH);

        assertEquals(new BigDecimal("15000"), response.getTotalAmount());
    }

    @Test
    void updateInvoice_withLinesKeepsTheComputedTotal_D72() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        when(invoiceRepository.hasItems(invoice.getId())).thenReturn(true);

        billingInvoiceService.updateInvoice(invoice.getId(),
            editOf().totalAmount(new BigDecimal("1")).build(), Locale.ENGLISH);

        assertEquals(new BigDecimal("500"), invoice.getTotalAmount());
    }

    @Test
    void updateInvoice_cannotTypeAmountPaidOrSetPaid_D91() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.SENT, "0");

        assertThrows(com.example.hms.exception.BusinessException.class, () -> billingInvoiceService.updateInvoice(
            invoice.getId(), editOf().status(InvoiceStatus.PAID).build(), Locale.ENGLISH));

        billingInvoiceService.updateInvoice(invoice.getId(),
            editOf().amountPaid(new BigDecimal("500")).status(InvoiceStatus.SENT).build(), Locale.ENGLISH);
        assertEquals(new BigDecimal("0"), invoice.getAmountPaid());
        assertEquals(InvoiceStatus.SENT, invoice.getStatus());
    }

    @Test
    void updateInvoice_partlyPaidCannotBeCancelledOrLowered_D91() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.PARTIALLY_PAID, "200");

        assertThrows(com.example.hms.exception.BusinessException.class, () -> billingInvoiceService.updateInvoice(
            invoice.getId(), editOf().status(InvoiceStatus.CANCELLED).build(), Locale.ENGLISH));
        assertThrows(com.example.hms.exception.BusinessException.class, () -> billingInvoiceService.updateInvoice(
            invoice.getId(), editOf().totalAmount(new BigDecimal("100")).build(), Locale.ENGLISH));
    }

    @Test
    void recordStaffPayment_onAnotherHospitalsInvoiceIsNotFound() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.SENT, "0");
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        UUID invoiceId = invoice.getId();
        com.example.hms.payload.dto.StaffPaymentRequestDTO payment =
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("10.00"), null, null, null);
        assertThrows(ResourceNotFoundException.class,
            () -> billingInvoiceService.recordStaffPayment(invoiceId, payment, null, Locale.ENGLISH));
        verify(paymentTransactionRepository, never()).save(any());
    }

    @Test
    void recomputeAndPersistTotals_lineAfterAPaymentReopensTheBalance() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.PAID, "500");
        when(invoiceRepository.sumItemsByInvoiceId(invoice.getId())).thenReturn(new BigDecimal("800"));

        billingInvoiceService.recomputeAndPersistTotals(invoice.getId());

        assertEquals(new BigDecimal("800"), invoice.getTotalAmount());
        assertEquals(InvoiceStatus.PARTIALLY_PAID, invoice.getStatus());
    }

    @Test
    void getInvoicePdf_defaultsLocaleWhenNull() {
        UUID invoiceId = UUID.randomUUID();
        BillingInvoice invoice = new BillingInvoice();
        invoice.setId(invoiceId);
        invoice.setInvoiceNumber("INV-2024-01");

        when(invoiceRepository.findByIdWithRefs(invoiceId)).thenReturn(Optional.of(invoice));
        when(invoiceItemRepository.findByBillingInvoiceId(invoiceId)).thenReturn(Collections.emptyList());
        when(pdfInvoiceService.generateInvoicePdf(any(), any(), any(), any(), any(), any())).thenReturn(new byte[]{1, 2, 3});

        LocaleContextHolder.setLocale(Locale.CANADA_FRENCH);

        InvoicePdfResponseDTO result = billingInvoiceService.getInvoicePdf(invoiceId, null);

        assertNotNull(result);
        assertEquals("INV-2024-01", result.invoiceNumber());

        ArgumentCaptor<Locale> localeCaptor = ArgumentCaptor.forClass(Locale.class);
        verify(pdfInvoiceService).generateInvoicePdf(eq(invoice), eq(Collections.emptyList()), any(), any(), any(), localeCaptor.capture());
        assertEquals(Locale.CANADA_FRENCH, localeCaptor.getValue());
    }

    @Test
    void recomputeAndPersistTotals_usesZeroWhenSumNull() {
        UUID invoiceId = UUID.randomUUID();
        BillingInvoice invoice = new BillingInvoice();
        invoice.setId(invoiceId);

        when(invoiceRepository.findById(invoiceId)).thenReturn(Optional.of(invoice));
        when(invoiceRepository.sumItemsByInvoiceId(invoiceId)).thenReturn(null);
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(invocation -> invocation.getArgument(0));

        billingInvoiceService.recomputeAndPersistTotals(invoiceId);

        assertEquals(BigDecimal.ZERO, invoice.getTotalAmount());
        verify(invoiceRepository).save(invoice);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r117 M-04: the invoice list carries the insurer's estimate of a draft")
    void searchInvoices_carriesTheEstimateOfADraft() {
        BillingInvoice draft = new BillingInvoice();
        draft.setId(UUID.randomUUID());
        draft.setStatus(InvoiceStatus.DRAFT);
        when(invoiceRepository.findAllWithFilters(any(), any(), any(), any(), any(), any(), any(), any(), any(),
            any(Pageable.class))).thenReturn(new PageImpl<>(List.of(draft)));
        var estimates = org.mockito.Mockito.mock(com.example.hms.service.billing.DraftInsurerEstimates.class);
        when(estimates.of(List.of(draft))).thenReturn(java.util.Map.of(draft.getId(), new BigDecimal("8000")));
        billingInvoiceService.setDraftEstimates(estimates);

        assertEquals(new BigDecimal("8000"), billingInvoiceService.searchInvoices(null, PageRequest.of(0, 10),
            Locale.FRENCH).getContent().get(0).getEstimatedInsuranceCoverageAmount());
    }

    @Test
    void searchInvoices_translatesStatusesToEnum() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        LocalDate fromDate = LocalDate.of(2024, 1, 1);
        LocalDate toDate = LocalDate.of(2024, 12, 31);

        BillingInvoiceSearchRequest searchRequest = BillingInvoiceSearchRequest.builder()
            .patientId(patientId)
            .hospitalId(hospitalId)
            .statuses(List.of("SENT", "PAID"))
            .fromDate(fromDate)
            .toDate(toDate)
            .build();

        BillingInvoice invoice = new BillingInvoice();
        invoice.setId(UUID.randomUUID());
        invoice.setInvoiceNumber("INV-77");
        invoice.setStatus(InvoiceStatus.SENT);

        Page<BillingInvoice> page = new PageImpl<>(List.of(invoice));
        PageRequest pageable = PageRequest.of(0, 10);

        when(invoiceRepository.findAllWithFilters(
            eq(patientId),
            eq(hospitalId),
            anyList(),
            eq(fromDate),
            eq(toDate),
            any(),
            any(),
            any(),
            any(),
            any(Pageable.class)
        )).thenReturn(page);

        Page<BillingInvoiceResponseDTO> result = billingInvoiceService.searchInvoices(searchRequest, pageable, Locale.ENGLISH);

        assertEquals(1, result.getTotalElements());
        assertEquals("INV-77", result.getContent().get(0).getInvoiceNumber());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<InvoiceStatus>> statusesCaptor = ArgumentCaptor.forClass(List.class);
        verify(invoiceRepository).findAllWithFilters(
            eq(patientId),
            eq(hospitalId),
            statusesCaptor.capture(),
            eq(fromDate),
            eq(toDate),
            any(),
            any(),
            any(),
            any(),
            any(Pageable.class)
        );

        List<InvoiceStatus> statuses = statusesCaptor.getValue();
        assertEquals(List.of(InvoiceStatus.SENT, InvoiceStatus.PAID), statuses);
    }

    @Test
    void deleteInvoice_throwsWhenRecordMissing() {
        UUID invoiceId = UUID.randomUUID();
        when(invoiceRepository.existsById(invoiceId)).thenReturn(false);

        assertThrows(ResourceNotFoundException.class, () -> billingInvoiceService.deleteInvoice(invoiceId, null, Locale.ENGLISH));
    }

    @Test
    void updateInvoice_throwsWhenNotFound() {
        UUID invoiceId = UUID.randomUUID();
        BillingInvoiceRequestDTO request = BillingInvoiceRequestDTO.builder()
            .patientEmail("patient@example.com")
            .hospitalName("General Hospital")
            .invoiceNumber("INV-1001")
            .invoiceDate(LocalDate.of(2024, 1, 10))
            .dueDate(LocalDate.of(2024, 2, 10))
            .totalAmount(BigDecimal.TEN)
            .amountPaid(BigDecimal.ONE)
            .status(InvoiceStatus.SENT)
            .notes("Updated")
            .build();

        when(invoiceRepository.findById(invoiceId)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> billingInvoiceService.updateInvoice(invoiceId, request, Locale.ENGLISH));
    }

    // ---- QA D101: a draft invoice is never listed to the patient ----

    @org.junit.jupiter.api.Test
    void portalInvoicesLeaveOutDrafts() {
        UUID patientId = UUID.randomUUID();
        when(invoiceRepository.findByPatient_IdAndStatusNot(eq(patientId), eq(InvoiceStatus.DRAFT), any(Pageable.class)))
            .thenReturn(new PageImpl<>(Collections.emptyList()));

        billingInvoiceService.getInvoicesForPortalPatient(patientId, PageRequest.of(0, 20), Locale.ENGLISH);

        verify(invoiceRepository).findByPatient_IdAndStatusNot(eq(patientId), eq(InvoiceStatus.DRAFT), any(Pageable.class));
        verify(invoiceRepository, never()).findByPatient_Id(any(), any());
    }

    // ---- QA D70: a typed hospital name is a claim, not a scope ----

    @Test
    void createInvoice_anotherHospitalNameIsRefusedNotRewritten_D70_D183() {
        pinnedHospital();
        Patient patient = registeredPatient();
        BillingInvoiceRequestDTO request = requestFor(patient).hospitalName("Other Hospital").build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.createInvoice(request, Locale.ENGLISH));

        assertEquals("billing.invoice.hospitalMismatch", refused.getMessageKey());
        verify(invoiceRepository, never()).saveAndFlush(any());
        verify(hospitalRepository, never()).findClinicalByNameIgnoreCase(any());
    }

    @Test
    void createInvoice_theActingHospitalsOwnNameIsAccepted_D183() {
        Hospital acting = pinnedHospital();
        Patient patient = registeredPatient();

        billingInvoiceService.createInvoice(
            requestFor(patient).hospitalName(" " + acting.getName().toUpperCase() + " ").build(), Locale.ENGLISH);

        ArgumentCaptor<BillingInvoice> captor = ArgumentCaptor.forClass(BillingInvoice.class);
        verify(invoiceRepository).saveAndFlush(captor.capture());
        assertEquals(acting.getId(), captor.getValue().getHospital().getId());
    }

    @Test
    void createInvoice_refusesAnEncounterOfAnotherHospital_D70() {
        pinnedHospital();
        Patient patient = registeredPatient();
        Hospital foreign = new Hospital();
        foreign.setId(UUID.randomUUID());
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setHospital(foreign);
        when(encounterRepository.findByCode("ENC-X")).thenReturn(Optional.of(encounter));
        BillingInvoiceRequestDTO request = requestFor(patient).encounterReference("ENC-X").build();

        assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.createInvoice(request, Locale.ENGLISH));
        verify(invoiceRepository, never()).saveAndFlush(any(BillingInvoice.class));
    }

    // ---- Tenant isolation: GET /billing-invoices/hospital/{hospitalId} ----

    @org.junit.jupiter.api.Test
    void getInvoicesByHospitalId_scopedCallerIsPinnedToOwnHospital() {
        UUID ownHospital = UUID.randomUUID();
        UUID foreignHospital = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(ownHospital);
        when(invoiceRepository.findByHospital_Id(eq(ownHospital), any(Pageable.class)))
            .thenReturn(new PageImpl<>(Collections.emptyList()));

        billingInvoiceService.getInvoicesByHospitalId(foreignHospital, PageRequest.of(0, 20), Locale.ENGLISH);

        // The requested (foreign) hospital id is overridden by the caller's scope.
        verify(invoiceRepository).findByHospital_Id(eq(ownHospital), any(Pageable.class));
    }

    @org.junit.jupiter.api.Test
    void getInvoicesByHospitalId_superAdminReadsTheRequestedHospital() {
        UUID requestedHospital = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(null); // super-admin
        when(invoiceRepository.findByHospital_Id(eq(requestedHospital), any(Pageable.class)))
            .thenReturn(new PageImpl<>(Collections.emptyList()));

        billingInvoiceService.getInvoicesByHospitalId(requestedHospital, PageRequest.of(0, 20), Locale.ENGLISH);

        verify(invoiceRepository).findByHospital_Id(eq(requestedHospital), any(Pageable.class));
    }
    // ---- A patient's payment keeps what they told us about it ----

    private BillingInvoice payableInvoice(UUID patientId) {
        Patient patient = new Patient();
        patient.setId(patientId);
        BillingInvoice invoice = BillingInvoice.builder()
            .patient(patient)
            .totalAmount(new BigDecimal("100.00"))
            .amountPaid(BigDecimal.ZERO)
            .status(InvoiceStatus.SENT)
            .build();
        invoice.setId(UUID.randomUUID());
        return invoice;
    }

    private static com.example.hms.payload.dto.portal.PatientPaymentRequestDTO payment(String method) {
        return com.example.hms.payload.dto.portal.PatientPaymentRequestDTO.builder()
            .amount(new BigDecimal("40.00"))
            .paymentMethod(method)
            .transactionReference(" OM-20260926-7781 ")
            .notes("Paid from my Orange Money wallet")
            .build();
    }

    @Test
    void recordPatientPayment_storesMethodReferenceAndNotesOnAPendingRow_D140() {
        UUID patientId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));

        billingInvoiceService.recordPatientPayment(invoice.getId(), patientId, userId,
            payment("mobile_money"), Locale.ENGLISH);

        ArgumentCaptor<com.example.hms.model.PaymentTransaction> row =
            ArgumentCaptor.forClass(com.example.hms.model.PaymentTransaction.class);
        verify(paymentTransactionRepository).save(row.capture());
        assertEquals(com.example.hms.enums.PaymentMethod.MOBILE_MONEY, row.getValue().getPaymentMethod());
        assertEquals("OM-20260926-7781", row.getValue().getReferenceNumber());
        assertEquals("Paid from my Orange Money wallet", row.getValue().getNotes());
        assertEquals(new BigDecimal("40.00"), row.getValue().getAmount());
        assertEquals(userId, row.getValue().getRecordedBy());
        assertEquals(invoice, row.getValue().getInvoice());
        assertNotNull(row.getValue().getPaymentDate());
        // QA D140: a patient's declaration settles nothing until a cashier confirms it.
        assertEquals(com.example.hms.enums.PaymentStatus.PENDING, row.getValue().getStatus());
        assertEquals(BigDecimal.ZERO, invoice.getAmountPaid());
        assertEquals(InvoiceStatus.SENT, invoice.getStatus());
        verify(invoiceRepository, never()).save(any());
    }

    @Test
    void recordPatientPayment_acceptsEveryMethodThePatientFormsOffer() {
        for (String method : List.of("CARD", "BANK_TRANSFER", "MOBILE_MONEY", "CASH")) {
            UUID patientId = UUID.randomUUID();
            BillingInvoice invoice = payableInvoice(patientId);
            when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
            when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));

            billingInvoiceService.recordPatientPayment(invoice.getId(), patientId, UUID.randomUUID(),
                payment(method), Locale.ENGLISH);
        }
        verify(paymentTransactionRepository, times(4)).save(any());
    }

    /**
     * Billing plan PR 9: a patient's Mobile Money declaration keeps the operator it names; the
     * mobile apps send none yet, so a missing one is stored as "not stated", never refused.
     */
    @Test
    void recordPatientPayment_keepsTheOperator_andAcceptsNone() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        var withOperator = payment("MOBILE_MONEY");
        withOperator.setMobileMoneyOperator(com.example.hms.enums.MobileMoneyOperator.MOOV_MONEY);
        billingInvoiceService.recordPatientPayment(invoice.getId(), patientId, UUID.randomUUID(), withOperator,
            Locale.FRENCH);
        var card = payment("CARD");
        card.setMobileMoneyOperator(com.example.hms.enums.MobileMoneyOperator.ORANGE_MONEY);
        billingInvoiceService.recordPatientPayment(invoice.getId(), patientId, UUID.randomUUID(), card, Locale.FRENCH);
        billingInvoiceService.recordPatientPayment(invoice.getId(), patientId, UUID.randomUUID(),
            payment("MOBILE_MONEY"), Locale.FRENCH);

        ArgumentCaptor<com.example.hms.model.PaymentTransaction> rows =
            ArgumentCaptor.forClass(com.example.hms.model.PaymentTransaction.class);
        verify(paymentTransactionRepository, times(3)).save(rows.capture());
        assertEquals(com.example.hms.enums.MobileMoneyOperator.MOOV_MONEY, rows.getAllValues().get(0).getMobileMoneyOperator());
        assertNull(rows.getAllValues().get(1).getMobileMoneyOperator(), "a card payment has no operator");
        assertNull(rows.getAllValues().get(2).getMobileMoneyOperator(), "not stated by the app");
    }

    /** QA D1611 (round 44): an insurer's share is claimed, never declared as paid. */
    @Test
    void recordPatientPayment_insuranceIsRefusedOnTheMethod_D1611() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId);
        UUID invoiceId = invoice.getId();
        var declaration = payment("insurance");

        com.example.hms.exception.FieldBusinessException refused = assertThrows(
            com.example.hms.exception.FieldBusinessException.class,
            () -> billingInvoiceService.recordPatientPayment(invoiceId, patientId, UUID.randomUUID(),
                declaration, Locale.ENGLISH));

        assertEquals("paymentMethod", refused.getField());
        assertEquals("billing.payment.insuranceNotAPayment", refused.getMessageKey());
        verify(paymentTransactionRepository, never()).save(any());
    }

    /** QA D1611 (round 44): the cashier's INSURANCE counted the insurer's share as collected. */
    @Test
    void recordStaffPayment_mobileMoneyWithoutOperatorIsRefusedOnItsField() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        UUID invoiceId = invoice.getId();
        com.example.hms.payload.dto.StaffPaymentRequestDTO noOperator =
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("10"), "MOBILE_MONEY", "OM-1", null);

        com.example.hms.exception.FieldBusinessException refused = assertThrows(
            com.example.hms.exception.FieldBusinessException.class,
            () -> billingInvoiceService.recordStaffPayment(invoiceId, noOperator, null, Locale.FRENCH));

        assertEquals("mobileMoneyOperator", refused.getField());
        assertEquals("billing.payment.operatorRequired", refused.getMessageKey());
        verify(paymentTransactionRepository, never()).save(any());
        assertEquals(BigDecimal.ZERO, invoice.getAmountPaid());
    }

    @Test
    void recordStaffPayment_storesTheOperatorOfMobileMoneyOnly() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentTransactionRepository.save(any(PaymentTransaction.class))).thenAnswer(inv -> inv.getArgument(0));

        billingInvoiceService.recordStaffPayment(invoice.getId(), new com.example.hms.payload.dto.StaffPaymentRequestDTO(
            new BigDecimal("10"), "MOBILE_MONEY", "OM-1", null, com.example.hms.enums.MobileMoneyOperator.ORANGE_MONEY), null, Locale.FRENCH);
        billingInvoiceService.recordStaffPayment(invoice.getId(), new com.example.hms.payload.dto.StaffPaymentRequestDTO(
            new BigDecimal("10"), "CASH", null, null, com.example.hms.enums.MobileMoneyOperator.MOOV_MONEY), null, Locale.FRENCH);

        ArgumentCaptor<PaymentTransaction> rows = ArgumentCaptor.forClass(PaymentTransaction.class);
        verify(paymentTransactionRepository, times(2)).save(rows.capture());
        assertEquals(com.example.hms.enums.MobileMoneyOperator.ORANGE_MONEY, rows.getAllValues().get(0).getMobileMoneyOperator());
        assertNull(rows.getAllValues().get(1).getMobileMoneyOperator(), "cash has no operator");
    }

    /** QA D2704 (r65): two tabs on one invoice pressed the same handover; the second is asked about. */
    @Test
    void recordStaffPayment_theSamePaymentJustRecordedIsAskedAboutNotRecordedTwice_D2704() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentTransactionRepository.saveAndFlush(any(PaymentTransaction.class)))
            .thenAnswer(inv -> inv.getArgument(0));
        PaymentTransaction first = PaymentTransaction.builder().invoice(invoice).amount(new BigDecimal("10"))
            .paymentMethod(com.example.hms.enums.PaymentMethod.CASH)
            .status(com.example.hms.enums.PaymentStatus.CONFIRMED).build();
        when(paymentTransactionRepository.findRecentSamePayments(eq(invoice.getId()), any(), any(), any()))
            .thenReturn(List.of(first));
        UUID invoiceId = invoice.getId();
        com.example.hms.payload.dto.StaffPaymentRequestDTO again =
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("10"), "CASH", null, null, null,
                UUID.randomUUID());

        com.example.hms.exception.FieldBusinessException asked = assertThrows(
            com.example.hms.exception.FieldBusinessException.class,
            () -> billingInvoiceService.recordStaffPayment(invoiceId, again, null, Locale.FRENCH));
        assertEquals("confirmDuplicate", asked.getField());
        assertEquals("billing.payment.possibleDuplicate", asked.getMessageKey());
        verify(paymentTransactionRepository, never()).saveAndFlush(any());

        // Another reference is another payment: recorded without asking.
        PaymentTransaction carded = PaymentTransaction.builder().invoice(invoice).amount(new BigDecimal("10"))
            .paymentMethod(com.example.hms.enums.PaymentMethod.CASH).referenceNumber("TPE 0001")
            .status(com.example.hms.enums.PaymentStatus.CONFIRMED).build();
        when(paymentTransactionRepository.findRecentSamePayments(eq(invoice.getId()), any(), any(), any()))
            .thenReturn(List.of(carded));
        billingInvoiceService.recordStaffPayment(invoiceId, new com.example.hms.payload.dto.StaffPaymentRequestDTO(
            new BigDecimal("10"), "CASH", "TPE-0002", null, null, UUID.randomUUID()), null, Locale.FRENCH);
        verify(paymentTransactionRepository, times(1)).saveAndFlush(any(PaymentTransaction.class));
        when(paymentTransactionRepository.findRecentSamePayments(eq(invoice.getId()), any(), any(), any()))
            .thenReturn(List.of(first));
        // A payment the cashier confirms as new is recorded.
        billingInvoiceService.recordStaffPayment(invoiceId, new com.example.hms.payload.dto.StaffPaymentRequestDTO(
            new BigDecimal("10"), "CASH", null, null, null, UUID.randomUUID(), Boolean.TRUE), null, Locale.FRENCH);
        verify(paymentTransactionRepository, times(2)).saveAndFlush(any(PaymentTransaction.class));
    }

    @Test
    void recordStaffPayment_insuranceIsRefusedOnTheMethod_D1611() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        UUID invoiceId = invoice.getId();
        com.example.hms.payload.dto.StaffPaymentRequestDTO insurance =
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("10"), "INSURANCE", "MUT-1", null);

        com.example.hms.exception.FieldBusinessException refused = assertThrows(
            com.example.hms.exception.FieldBusinessException.class,
            () -> billingInvoiceService.recordStaffPayment(invoiceId, insurance, null, Locale.ENGLISH));

        assertEquals("method", refused.getField());
        assertEquals("billing.payment.insuranceNotAPayment", refused.getMessageKey());
        verify(paymentTransactionRepository, never()).save(any());
        assertEquals(BigDecimal.ZERO, invoice.getAmountPaid());
    }

    @Test
    void recordPatientPayment_unknownMethodRefusesBeforeTheInvoiceMoves() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId);

        assertThrows(com.example.hms.exception.BusinessException.class, () ->
            billingInvoiceService.recordPatientPayment(invoice.getId(), patientId, UUID.randomUUID(),
                payment("BITCOIN"), Locale.ENGLISH));

        verify(invoiceRepository, never()).save(any());
        verify(paymentTransactionRepository, never()).save(any());
        assertEquals(BigDecimal.ZERO, invoice.getAmountPaid());
    }

    @Test
    void recordPatientPayment_onSomeoneElsesInvoiceWritesNoPaymentRow() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        UUID invoiceId = invoice.getId();
        UUID wrongPatientId = UUID.randomUUID();
        UUID transactionId = UUID.randomUUID();
        var cashPayment = payment("CASH");

        assertThrows(ResourceNotFoundException.class, () ->
            billingInvoiceService.recordPatientPayment(invoiceId, wrongPatientId, transactionId,
                cashPayment, Locale.ENGLISH));

        verify(paymentTransactionRepository, never()).save(any());
    }
    @Test
    void deleteInvoice_withAPaymentRowIsRefusedNotAForeignKeyFailure() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(paymentTransactionRepository.existsByInvoice_Id(invoice.getId())).thenReturn(true);

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.deleteInvoice(invoice.getId(), null, Locale.ENGLISH));

        assertEquals("billing.invoice.hasPayments", refused.getMessageKey());
        verify(invoiceRepository, never()).deleteById(any());
    }

    @Test
    void deleteInvoice_withoutPaymentsStillDeletes() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        invoice.setStatus(InvoiceStatus.DRAFT);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(paymentTransactionRepository.existsByInvoice_Id(invoice.getId())).thenReturn(false);

        billingInvoiceService.deleteInvoice(invoice.getId(), null, Locale.ENGLISH);

        verify(invoiceRepository).deleteById(invoice.getId());
    }
    /** Review of #1775: an invoice whose consultation another visit relied on is not cancelled, moved or deleted. */
    @Test
    void theInvoiceAnEpisodeReliesOnIsNotCancelledMovedOrDeleted() {
        com.example.hms.service.billing.EpisodeFeeGuard episodeFee =
            mock(com.example.hms.service.billing.EpisodeFeeGuard.class);
        billingInvoiceService.setEpisodeFee(episodeFee);
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        com.example.hms.model.Encounter visit = new com.example.hms.model.Encounter();
        visit.setId(UUID.randomUUID());
        visit.setPatient(invoice.getPatient());
        invoice.setEncounter(visit);
        org.mockito.Mockito.doThrow(new com.example.hms.exception.BusinessException(
            "billing.invoice.episodeFeeReliedOn", "ENC-1")).when(episodeFee).requireInvoiceNotReliedOn(invoice);
        UUID id = invoice.getId();
        BillingInvoiceRequestDTO cancel = editOf().status(InvoiceStatus.CANCELLED).cancelReason("Erreur").build();
        BillingInvoiceRequestDTO unlink = editOf().status(InvoiceStatus.DRAFT).encounterReference(" ").build();

        for (org.junit.jupiter.api.function.Executable act : List.<org.junit.jupiter.api.function.Executable>of(
                () -> billingInvoiceService.updateInvoice(id, cancel, Locale.FRENCH),
                () -> billingInvoiceService.updateInvoice(id, unlink, Locale.FRENCH),
                () -> billingInvoiceService.deleteInvoice(id, null, Locale.FRENCH))) {
            assertEquals("billing.invoice.episodeFeeReliedOn",
                assertThrows(com.example.hms.exception.BusinessException.class, act).getMessageKey());
        }

        assertEquals(InvoiceStatus.DRAFT, invoice.getStatus());
        verify(invoiceRepository, never()).deleteById(any());
        // The visit before the invoice, the order a checkout locks them in.
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(episodeFee, invoiceRepository);
        order.verify(episodeFee).lockVisitOf(id, HOSPITAL_ID, null);
        order.verify(invoiceRepository).findLockedForStaff(id, HOSPITAL_ID);
    }

    /** Review of #1775: an invoice nobody relies on is moved, cancelled and deleted as before, each after asking. */
    @Test
    void anInvoiceNobodyReliesOnIsMovedCancelledAndDeleted() {
        com.example.hms.service.billing.EpisodeFeeGuard episodeFee =
            mock(com.example.hms.service.billing.EpisodeFeeGuard.class);
        billingInvoiceService.setEpisodeFee(episodeFee);
        BillingInvoice moved = existingInvoice(InvoiceStatus.DRAFT, "0");
        com.example.hms.model.Encounter visit = new com.example.hms.model.Encounter();
        visit.setId(UUID.randomUUID());
        visit.setPatient(moved.getPatient());
        moved.setEncounter(visit);
        billingInvoiceService.updateInvoice(moved.getId(),
            editOf().status(InvoiceStatus.DRAFT).encounterReference(" ").build(), Locale.FRENCH);
        assertNull(moved.getEncounter());
        verify(episodeFee).requireInvoiceNotReliedOn(moved);

        BillingInvoice cancelled = existingInvoice(InvoiceStatus.SENT, "0");
        billingInvoiceService.updateInvoice(cancelled.getId(),
            editOf().status(InvoiceStatus.CANCELLED).cancelReason("Erreur").build(), Locale.FRENCH);
        assertEquals(InvoiceStatus.CANCELLED, cancelled.getStatus());
        verify(episodeFee).requireInvoiceNotReliedOn(cancelled);

        BillingInvoice deleted = existingInvoice(InvoiceStatus.DRAFT, "0");
        billingInvoiceService.deleteInvoice(deleted.getId(), null, Locale.FRENCH);
        verify(episodeFee).requireInvoiceNotReliedOn(deleted);
        verify(invoiceRepository).deleteById(deleted.getId());

        // An edit that neither cancels nor moves it asks nothing and locks no visit.
        BillingInvoice edited = existingInvoice(InvoiceStatus.DRAFT, "0");
        billingInvoiceService.updateInvoice(edited.getId(), editOf().status(InvoiceStatus.DRAFT).build(), Locale.FRENCH);
        verify(episodeFee, never()).lockVisitOf(org.mockito.ArgumentMatchers.eq(edited.getId()), any(), any());
        verify(episodeFee, never()).requireInvoiceNotReliedOn(edited);
    }

    /** QA D613: HOSPITAL_ADMIN_A sent DELETE on SENT invoice RHA23EEA-2026-000016 and got 200. */
    @Test
    void deleteInvoice_anIssuedInvoiceIsRefusedSoItsNumberStays_D613() {
        for (InvoiceStatus issued : List.of(InvoiceStatus.SENT, InvoiceStatus.CANCELLED,
                InvoiceStatus.PARTIALLY_PAID, InvoiceStatus.PAID)) {
            BillingInvoice invoice = payableInvoice(UUID.randomUUID());
            invoice.setStatus(issued);
            when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
            UUID id = invoice.getId();

            com.example.hms.exception.BusinessException refused = assertThrows(
                com.example.hms.exception.BusinessException.class,
                () -> billingInvoiceService.deleteInvoice(id, null, Locale.ENGLISH));

            assertEquals("billing.invoice.deleteOnlyDraft", refused.getMessageKey(), issued.name());
        }
        verify(invoiceRepository, never()).deleteById(any());
    }

    /** #926 review: PUT {status:DRAFT} then DELETE hard-deleted an issued invoice. */
    @Test
    void sentInvoiceCannotGoBackToDraftThenBeDeleted() {
        for (InvoiceStatus issued : List.of(InvoiceStatus.SENT)) {
            BillingInvoice invoice = existingInvoice(issued, "0");
            UUID invoiceId = invoice.getId();
            BillingInvoiceRequestDTO toDraft = editOf().status(InvoiceStatus.DRAFT).build();

            com.example.hms.exception.BusinessException refused = assertThrows(
                com.example.hms.exception.BusinessException.class,
                () -> billingInvoiceService.updateInvoice(invoiceId, toDraft, Locale.ENGLISH));
            assertEquals("billing.invoice.noReturnToDraft", refused.getMessageKey(), issued.name());
            assertEquals(issued, invoice.getStatus());

            assertThrows(com.example.hms.exception.BusinessException.class,
                () -> billingInvoiceService.deleteInvoice(invoiceId, null, Locale.ENGLISH));
        }
        verify(invoiceRepository, never()).deleteById(any());
        verify(invoiceRepository, never()).save(any());
    }

    /** #926 review: PUT {status:DRAFT} then PUT {patientId:other} swapped an issued invoice's patient. */
    @Test
    void sentInvoiceCannotGoBackToDraftThenChangePatient() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.SENT, "0");
        UUID invoiceId = invoice.getId();
        UUID original = invoice.getPatient().getId();
        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        org.mockito.Mockito.lenient().when(patientRepository.findById(other.getId())).thenReturn(Optional.of(other));
        org.mockito.Mockito.lenient().when(registrationRepository.existsByPatientIdAndHospitalId(other.getId(), HOSPITAL_ID))
            .thenReturn(true);
        BillingInvoiceRequestDTO toDraft = editOf().status(InvoiceStatus.DRAFT).build();
        BillingInvoiceRequestDTO swap = editOf().patientId(other.getId()).build();

        assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, toDraft, Locale.ENGLISH));
        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, swap, Locale.ENGLISH));

        assertEquals("billing.invoice.patientLockedIssued", refused.getMessageKey());
        assertEquals(InvoiceStatus.SENT, invoice.getStatus());
        assertEquals(original, invoice.getPatient().getId());
        verify(invoiceRepository, never()).save(any());
    }

    /** QA D614: PUT on SENT invoice 22ae400f with patientId changed from A4 to A2 returned 200. */
    @Test
    void updateInvoice_anIssuedInvoiceKeepsItsPatient_D614() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.SENT, "0");
        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        when(patientRepository.findById(other.getId())).thenReturn(Optional.of(other));
        when(registrationRepository.existsByPatientIdAndHospitalId(other.getId(), HOSPITAL_ID)).thenReturn(true);
        UUID original = invoice.getPatient().getId();
        UUID invoiceId = invoice.getId();
        BillingInvoiceRequestDTO request = editOf().patientId(other.getId()).build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, request, Locale.ENGLISH));

        assertEquals("billing.invoice.patientLockedIssued", refused.getMessageKey());
        assertEquals(original, invoice.getPatient().getId());
        verify(invoiceRepository, never()).save(any());
    }

    @Test
    void updateInvoice_aDraftStillMovesToAnotherPatient_D614() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        when(patientRepository.findById(other.getId())).thenReturn(Optional.of(other));
        when(registrationRepository.existsByPatientIdAndHospitalId(other.getId(), HOSPITAL_ID)).thenReturn(true);

        billingInvoiceService.updateInvoice(invoice.getId(), editOf().patientId(other.getId()).build(),
            Locale.ENGLISH);

        assertEquals(other.getId(), invoice.getPatient().getId());
    }

    @Test
    void updateInvoice_theSamePatientOnAnIssuedInvoiceIsAccepted_D614() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.SENT, "0");
        Patient same = invoice.getPatient();
        when(patientRepository.findById(same.getId())).thenReturn(Optional.of(same));
        when(registrationRepository.existsByPatientIdAndHospitalId(same.getId(), HOSPITAL_ID)).thenReturn(true);

        billingInvoiceService.updateInvoice(invoice.getId(), editOf().patientId(same.getId()).build(),
            Locale.ENGLISH);

        assertEquals(same.getId(), invoice.getPatient().getId());
        verify(invoiceRepository).save(invoice);
    }

    /** QA D656 re-test (bill3.js): PUT notes 'changed' on a SENT invoice returned 200. */
    @Test
    void updateInvoice_anIssuedInvoiceKeepsItsNotes_D656() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.SENT, "0");
        invoice.setNotes("QA-R9RT2");
        UUID invoiceId = invoice.getId();
        BillingInvoiceRequestDTO request = editOf().notes("changed").status(InvoiceStatus.SENT).build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, request, Locale.FRENCH));

        assertEquals("billing.invoice.issuedLocked", refused.getMessageKey());
        assertEquals("QA-R9RT2", invoice.getNotes());
        verify(invoiceRepository, never()).save(any());
    }

    /** D656: the edit form echoes the stored notes; that is not an edit. */
    @Test
    void updateInvoice_anIssuedInvoiceAcceptsItsEchoedNotes_D656() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.SENT, "0");
        invoice.setNotes("QA-R9RT2");
        billingInvoiceService.updateInvoice(invoice.getId(),
            editOf().notes("QA-R9RT2").status(InvoiceStatus.SENT).build(), Locale.ENGLISH);
        assertEquals("QA-R9RT2", invoice.getNotes());
    }

    /** QA D1901: a checkout draft's note, stored as its code, as an English edit form echoes it. */
    private BillingInvoice codedDraftNote(InvoiceStatus status) {
        BillingInvoice invoice = existingInvoice(status, "0");
        invoice.setNotes("Visite ENC-42 clôturée : brouillon à vérifier, tarifer et émettre par la caisse.");
        invoice.setNotesCode("billing.checkout.draftNote");
        invoice.setNotesArgs("[{\"value\":\"ENC-42\"}]");
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        return invoice;
    }

    private static final String ENGLISH_DRAFT_NOTE =
        "Visit ENC-42 checked out: draft for the cashier to check, price and issue.";

    @Test
    void updateInvoice_aDraftsEchoedServerNoteKeepsItsCode_D1901() {
        BillingInvoice invoice = codedDraftNote(InvoiceStatus.DRAFT);
        try {
            billingInvoiceService.updateInvoice(invoice.getId(),
                editOf().notes(ENGLISH_DRAFT_NOTE).status(InvoiceStatus.DRAFT).build(), Locale.ENGLISH);
        } finally {
            com.example.hms.utility.MessageUtil.setMessageSource(null);
        }
        assertEquals("billing.checkout.draftNote", invoice.getNotesCode());
        assertEquals("Visite ENC-42 clôturée : brouillon à vérifier, tarifer et émettre par la caisse.",
            invoice.getNotes());
    }

    @Test
    void updateInvoice_notesTypedOnADraftReplaceTheServerNoteAndItsCode_D1901() {
        BillingInvoice invoice = codedDraftNote(InvoiceStatus.DRAFT);
        try {
            billingInvoiceService.updateInvoice(invoice.getId(),
                editOf().notes("Patient rappellera").status(InvoiceStatus.DRAFT).build(), Locale.ENGLISH);
        } finally {
            com.example.hms.utility.MessageUtil.setMessageSource(null);
        }
        assertEquals("Patient rappellera", invoice.getNotes());
        assertNull(invoice.getNotesCode());
        assertNull(invoice.getNotesArgs());
    }

    @Test
    void updateInvoice_anIssuedInvoiceAcceptsItsServerNoteEchoedInEnglish_D1901() {
        BillingInvoice invoice = codedDraftNote(InvoiceStatus.SENT);
        try {
            billingInvoiceService.updateInvoice(invoice.getId(),
                editOf().notes(ENGLISH_DRAFT_NOTE).status(InvoiceStatus.SENT).build(), Locale.ENGLISH);
        } finally {
            com.example.hms.utility.MessageUtil.setMessageSource(null);
        }
        assertEquals("billing.checkout.draftNote", invoice.getNotesCode());
    }

    @Test
    void updateInvoice_aTypedCancelReasonHasNoCode_D1901() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.SENT, "0");
        invoice.setCancelReasonCode("billing.invoice.copayCreditedReason");
        invoice.setCancelReasonArgs("[{\"value\":\"X\"}]");
        billingInvoiceService.updateInvoice(invoice.getId(),
            editOf().status(InvoiceStatus.CANCELLED).cancelReason("Erreur de saisie").build(), Locale.ENGLISH);
        assertEquals("Erreur de saisie", invoice.getCancelReason());
        assertNull(invoice.getCancelReasonCode());
        assertNull(invoice.getCancelReasonArgs());
    }

    /** QA D656: PUT invoiceDate on SENT invoice ae8e18f2 returned 200 and moved the date. */
    @Test
    void updateInvoice_anIssuedInvoiceKeepsItsDate_D656() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.SENT, "0");
        UUID invoiceId = invoice.getId();
        BillingInvoiceRequestDTO request = editOf().invoiceDate(LocalDate.of(2026, 9, 30))
            .status(InvoiceStatus.SENT).build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, request, Locale.FRENCH));

        assertEquals("billing.invoice.issuedLocked", refused.getMessageKey());
        assertEquals(LocalDate.of(2026, 10, 1), invoice.getInvoiceDate());
        verify(invoiceRepository, never()).save(any());
    }

    @Test
    void updateInvoice_anIssuedInvoiceKeepsItsDueDateAndTotal_D656() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.SENT, "0");
        UUID invoiceId = invoice.getId();
        BillingInvoiceRequestDTO later = editOf().dueDate(LocalDate.of(2026, 12, 31)).build();
        BillingInvoiceRequestDTO retyped = editOf().totalAmount(new BigDecimal("2000")).build();

        assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, later, Locale.FRENCH));
        assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, retyped, Locale.FRENCH));
        assertEquals(new BigDecimal("500"), invoice.getTotalAmount());
    }

    @Test
    void updateInvoice_anIssuedInvoiceIsStillCancelledWithItsEchoedValues_D656() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.SENT, "0");

        // QA D1069: an issued invoice is cancelled with its reason (declared change: it used to need none).
        billingInvoiceService.updateInvoice(invoice.getId(),
            editOf().totalAmount(new BigDecimal("500.00")).status(InvoiceStatus.CANCELLED)
                .cancelReason("Facturé au mauvais patient").build(), Locale.FRENCH);

        assertEquals(InvoiceStatus.CANCELLED, invoice.getStatus());
    }

    @Test
    void updateInvoice_anIssuedInvoiceIsNotCancelledWithoutAReason_D1069() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.SENT, "0");
        UUID invoiceId = invoice.getId();
        BillingInvoiceRequestDTO noReason = editOf().status(InvoiceStatus.CANCELLED).cancelReason("   ").build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, noReason, Locale.FRENCH));

        assertEquals("billing.invoice.cancelReasonRequired", refused.getMessageKey());
        assertEquals(InvoiceStatus.SENT, invoice.getStatus());
        verify(invoiceRepository, never()).save(any());
    }

    @Test
    void updateInvoice_aCancellationKeepsItsReasonWhenAndWho_D1069() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.SENT, "0");
        UUID clerk = UUID.randomUUID();
        when(roleValidator.getCurrentUserId()).thenReturn(clerk);

        billingInvoiceService.updateInvoice(invoice.getId(),
            editOf().status(InvoiceStatus.CANCELLED).cancelReason("  Doublon de CHW-2026-000025  ").build(),
            Locale.FRENCH);

        assertEquals("Doublon de CHW-2026-000025", invoice.getCancelReason());
        assertNotNull(invoice.getCancelledAt());
        assertEquals(clerk, invoice.getCancelledBy());
    }

    @Test
    void updateInvoice_aWaiverSettledInvoiceNeedsAReasonToo_D1069() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.PAID, "0");
        UUID invoiceId = invoice.getId();
        BillingInvoiceRequestDTO noReason = editOf().status(InvoiceStatus.CANCELLED).build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, noReason, Locale.FRENCH));
        assertEquals("billing.invoice.cancelReasonRequired", refused.getMessageKey());
    }

    /**
     * QA D1217 (round 23, decision): a DRAFT is no longer cancelled without a
     * reason - real hospitals audit every void. This replaces the D1069 test
     * {@code updateInvoice_aDraftIsCancelledWithoutAReason_D1069}, whose
     * exemption the decision withdrew.
     */
    @Test
    void updateInvoice_aDraftIsNotCancelledWithoutAReason_D1217() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        UUID invoiceId = invoice.getId();
        BillingInvoiceRequestDTO noReason = editOf().status(InvoiceStatus.CANCELLED).cancelReason("   ").build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, noReason, Locale.FRENCH));

        assertEquals("billing.invoice.cancelReasonRequiredAll", refused.getMessageKey());
        assertEquals(InvoiceStatus.DRAFT, invoice.getStatus());
        assertNull(invoice.getCancelReason());
        verify(invoiceRepository, never()).save(any());
    }

    @Test
    void updateInvoice_aDraftCancellationKeepsItsReasonWhenAndWho_D1217() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        UUID clerk = UUID.randomUUID();
        when(roleValidator.getCurrentUserId()).thenReturn(clerk);

        billingInvoiceService.updateInvoice(invoice.getId(),
            editOf().status(InvoiceStatus.CANCELLED).cancelReason("Visite annulée, brouillon inutile").build(),
            Locale.FRENCH);

        assertEquals(InvoiceStatus.CANCELLED, invoice.getStatus());
        assertEquals("Visite annulée, brouillon inutile", invoice.getCancelReason());
        assertNotNull(invoice.getCancelledAt());
        assertEquals(clerk, invoice.getCancelledBy());
    }

    /** QA D612: invoiceDate 2026-10-23, dueDate 2026-10-01 gave a 500. */
    @Test
    void createInvoice_dueBeforeTheInvoiceDateIsRefused_D612() {
        pinnedHospital();
        Patient patient = registeredPatient();
        BillingInvoiceRequestDTO request = requestFor(patient)
            .invoiceDate(LocalDate.now()).dueDate(LocalDate.now().minusDays(22)).build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.createInvoice(request, Locale.FRENCH));

        assertEquals("billing.invoice.dueBeforeInvoiceDate", refused.getMessageKey());
        verify(invoiceRepository, never()).saveAndFlush(any());
    }

    @Test
    void updateInvoice_dueBeforeTheInvoiceDateIsRefused_D612() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        UUID id = invoice.getId();
        BillingInvoiceRequestDTO request = editOf()
            .invoiceDate(LocalDate.of(2026, 10, 1)).dueDate(LocalDate.of(2026, 9, 1)).build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(id, request, Locale.ENGLISH));

        assertEquals("billing.invoice.dueBeforeInvoiceDate", refused.getMessageKey());
    }

    /** QA D632: an invoice dated 2027-05-01 returned 201. */
    @Test
    void createInvoice_aFutureInvoiceDateIsRefused_D632() {
        pinnedHospital();
        Patient patient = registeredPatient();
        BillingInvoiceRequestDTO request = requestFor(patient)
            .invoiceDate(LocalDate.now().plusMonths(6)).dueDate(LocalDate.now().plusMonths(7)).build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.createInvoice(request, Locale.ENGLISH));

        assertEquals("billing.invoice.dateInFuture", refused.getMessageKey());
    }

    @Test
    void createInvoice_todayAndADueDateTheSameDayAreAccepted_D612_D632() {
        pinnedHospital();
        Patient patient = registeredPatient();

        billingInvoiceService.createInvoice(requestFor(patient)
            .invoiceDate(LocalDate.now()).dueDate(LocalDate.now()).build(), Locale.ENGLISH);

        verify(invoiceRepository).saveAndFlush(any());
    }

    /**
     * QA D842: BILLING_A posted invoiceDate = tomorrow (2026-10-27 on 2026-10-26)
     * and got 201: the D632 check allowed a day of grace past the server's date.
     */
    @Test
    void createInvoice_tomorrowIsRefused_D842() {
        pinnedHospital();
        Patient patient = registeredPatient();
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        BillingInvoiceRequestDTO request = requestFor(patient)
            .invoiceDate(tomorrow).dueDate(tomorrow.plusDays(30)).build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.createInvoice(request, Locale.FRENCH));

        assertEquals("billing.invoice.dateInFuture", refused.getMessageKey());
        verify(invoiceRepository, never()).saveAndFlush(any());
    }

    /** QA D842, the PUT half: moving a draft's date to tomorrow is refused too. */
    @Test
    void updateInvoice_movingTheDateToTomorrowIsRefused_D842() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        UUID id = invoice.getId();
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        BillingInvoiceRequestDTO request = editOf().invoiceDate(tomorrow).dueDate(tomorrow.plusDays(30)).build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(id, request, Locale.FRENCH));

        assertEquals("billing.invoice.dateInFuture", refused.getMessageKey());
        assertEquals(LocalDate.of(2026, 10, 1), invoice.getInvoiceDate());
    }

    /** QA D842: a hospital whose organisation runs on another zone is judged on ITS day. */
    @Test
    void createInvoice_todayIsTheHospitalsOwnDay_D842() {
        Hospital hospital = pinnedHospital();
        com.example.hms.model.Organization org = new com.example.hms.model.Organization();
        org.setDefaultTimezone("Pacific/Kiritimati"); // UTC+14: always the latest calendar day on earth
        hospital.setOrganization(org);
        Patient patient = registeredPatient();
        LocalDate hospitalToday = LocalDate.now(java.time.ZoneId.of("Pacific/Kiritimati"));

        billingInvoiceService.createInvoice(requestFor(patient)
            .invoiceDate(hospitalToday).dueDate(hospitalToday).build(), Locale.ENGLISH);

        verify(invoiceRepository).saveAndFlush(any());
    }

    @Test
    void updateInvoice_aStoredDateIsNotReJudged_D632() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        LocalDate stored = LocalDate.now().plusDays(10);
        invoice.setInvoiceDate(stored);

        billingInvoiceService.updateInvoice(invoice.getId(),
            editOf().invoiceDate(stored).dueDate(stored.plusDays(30)).notes("kept").build(), Locale.ENGLISH);

        assertEquals("kept", invoice.getNotes());
    }

    @Test
    void recordStaffPayment_writesThePaymentRowWithTheStatedMethod() {
        UUID patientId = UUID.randomUUID();
        UUID cashier = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));

        billingInvoiceService.recordStaffPayment(invoice.getId(),
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("25.00"), "cash", "R-9", "front desk"),
            cashier, Locale.ENGLISH);

        ArgumentCaptor<com.example.hms.model.PaymentTransaction> row =
            ArgumentCaptor.forClass(com.example.hms.model.PaymentTransaction.class);
        verify(paymentTransactionRepository).save(row.capture());
        assertEquals(com.example.hms.enums.PaymentMethod.CASH, row.getValue().getPaymentMethod());
        assertEquals("R-9", row.getValue().getReferenceNumber());
        assertEquals("front desk", row.getValue().getNotes());
        assertEquals(cashier, row.getValue().getRecordedBy());
        assertEquals(new BigDecimal("25.00"), invoice.getAmountPaid());
    }

    @Test
    void qaD724_staffPaymentCannotSettleInFullWhileADeclarationIsPending() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        BigDecimal total = invoice.getTotalAmount();
        when(paymentTransactionRepository.sumAmountByInvoiceAndStatus(invoice.getId(),
            com.example.hms.enums.PaymentStatus.PENDING)).thenReturn(new BigDecimal("10.00"));

        UUID invoiceId = invoice.getId();
        com.example.hms.payload.dto.StaffPaymentRequestDTO full =
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(total, "cash", null, null);
        assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.recordStaffPayment(invoiceId, full, null, Locale.ENGLISH));
        verify(paymentTransactionRepository, never()).save(any());
    }

    @Test
    void qaD724_staffPaymentBesideAPendingDeclarationIsTaken() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
        BigDecimal rest = invoice.getTotalAmount().subtract(new BigDecimal("10.00"));
        when(paymentTransactionRepository.sumAmountByInvoiceAndStatus(invoice.getId(),
            com.example.hms.enums.PaymentStatus.PENDING)).thenReturn(new BigDecimal("10.00"));

        billingInvoiceService.recordStaffPayment(invoice.getId(),
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(rest, "cash", null, null), null, Locale.ENGLISH);

        verify(paymentTransactionRepository).save(any());
    }

    /**
     * QA D1293 (round 27, user decision): a payment needs a method. A staff
     * payment with none (absent, empty or blank) used to be recorded as
     * OTHER and counted in the till; it is refused with fieldErrors.method,
     * and an unknown method names the field too. (This test replaced
     * recordStaffPayment_withNoMethodRecordsOther, whose OTHER fallback the
     * decision removed.)
     */
    @Test
    void recordStaffPayment_withNoMethodIsRefusedWithTheFieldNamed_D1293() {
        java.util.Map<String, String> cases = new java.util.LinkedHashMap<>();
        cases.put("", "billing.payment.methodRequired");
        cases.put("   ", "billing.payment.methodRequired");
        cases.put("BOGUS", "billing.payment.methodUnsupported");
        java.util.List<String> methods = new java.util.ArrayList<>(cases.keySet());
        methods.add(null);
        for (String method : methods) {
            BillingInvoice invoice = payableInvoice(UUID.randomUUID());
            when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
            UUID invoiceId = invoice.getId();
            com.example.hms.payload.dto.StaffPaymentRequestDTO noMethod =
                new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("50"), method, null, null);

            com.example.hms.exception.FieldBusinessException refused = assertThrows(
                com.example.hms.exception.FieldBusinessException.class,
                () -> billingInvoiceService.recordStaffPayment(invoiceId, noMethod, null, Locale.FRENCH));

            assertEquals("method", refused.getField(), String.valueOf(method));
            assertEquals(cases.getOrDefault(method, "billing.payment.methodRequired"), refused.getMessageKey());
            assertEquals(BigDecimal.ZERO, invoice.getAmountPaid());
        }
        verify(paymentTransactionRepository, never()).save(any());
    }

    @Test
    void recordPatientPayment_withABlankMethodNamesTheField_D1293() {
        UUID patientId = UUID.randomUUID();
        UUID invoiceId = UUID.randomUUID();
        com.example.hms.exception.FieldBusinessException refused = assertThrows(
            com.example.hms.exception.FieldBusinessException.class,
            () -> billingInvoiceService.recordPatientPayment(invoiceId, patientId, null, payment("   "), Locale.FRENCH));
        assertEquals("paymentMethod", refused.getField());
        assertEquals("billing.payment.methodRequired", refused.getMessageKey());
    }

    /** QA D767: an invoice created as SENT at 0 F CFA was outstanding forever. */
    @Test
    void qaD767_createdSentAtZeroIsRefused() {
        pinnedHospital();
        Patient patient = registeredPatient();
        BillingInvoiceRequestDTO request = requestFor(patient).status(InvoiceStatus.SENT).build();
        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.createInvoice(request, Locale.ENGLISH));
        assertEquals("billing.invoice.zeroTotal", refused.getMessageKey());
        verify(invoiceRepository, never()).saveAndFlush(any());
    }

    /** QA D767: a 0 F CFA draft may still be created while its lines are added. */
    @Test
    void qaD767_zeroDraftIsStillCreated() {
        pinnedHospital();
        Patient patient = registeredPatient();
        billingInvoiceService.createInvoice(requestFor(patient).build(), Locale.ENGLISH);
        verify(invoiceRepository).saveAndFlush(any());
    }

    /** QA D767: issuing a 0 F CFA draft by PUT {status:SENT} is refused and it stays DRAFT. */
    @Test
    void qaD767_issuingAZeroDraftIsRefused() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        invoice.setTotalAmount(BigDecimal.ZERO);
        UUID invoiceId = invoice.getId();
        BillingInvoiceRequestDTO issue = editOf().status(InvoiceStatus.SENT).build();
        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, issue, Locale.ENGLISH));
        assertEquals("billing.invoice.zeroTotal", refused.getMessageKey());
        assertEquals(InvoiceStatus.DRAFT, invoice.getStatus());
    }

    /** QA D768: a MOBILE_MONEY or INSURANCE payment with no reference was accepted. */
    @Test
    void qaD768_tracedMethodsNeedAReference() {
        for (String method : List.of("MOBILE_MONEY", "BANK_TRANSFER")) {
            BillingInvoice invoice = payableInvoice(UUID.randomUUID());
            when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
            UUID invoiceId = invoice.getId();
            com.example.hms.payload.dto.StaffPaymentRequestDTO noRef =
                new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("10"), method, "  ", null);
            com.example.hms.exception.BusinessException refused = assertThrows(
                com.example.hms.exception.BusinessException.class,
                () -> billingInvoiceService.recordStaffPayment(invoiceId, noRef, null, Locale.ENGLISH));
            assertEquals("billing.payment.referenceRequired", refused.getMessageKey(), method);
        }
        verify(paymentTransactionRepository, never()).save(any());
    }

    /** QA D768: the QA's body named the field "referenceNumber"; it was dropped, so the reuse check never ran. */
    @Test
    void qaD768_referenceNumberInTheBodyIsTheReference_andAReuseIsRefused() throws Exception {
        com.example.hms.payload.dto.StaffPaymentRequestDTO dto = tools.jackson.databind.json.JsonMapper.builder().build()
            .readValue("{\"amount\":100,\"method\":\"MOBILE_MONEY\",\"referenceNumber\":\"CNAMU-R11-1\"}",
                com.example.hms.payload.dto.StaffPaymentRequestDTO.class);
        assertEquals("CNAMU-R11-1", dto.getReference());

        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        Hospital hospital = new Hospital();
        hospital.setId(HOSPITAL_ID);
        invoice.setHospital(hospital);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(paymentTransactionRepository.existsLiveReference(any(), eq("cnamu-r11-1"), any())).thenReturn(true);
        UUID invoiceId = invoice.getId();
        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.recordStaffPayment(invoiceId, dto, null, Locale.ENGLISH));
        assertEquals("billing.payment.duplicateReference", refused.getMessageKey());
    }

    // ---- QA D140 / D142 / D184: pending, confirmation, reversal, whole francs ----

    private com.example.hms.model.PaymentTransaction ledgerRow(BillingInvoice invoice, String amount,
            com.example.hms.enums.PaymentStatus status) {
        com.example.hms.model.PaymentTransaction row = com.example.hms.model.PaymentTransaction.builder()
            .invoice(invoice).amount(new BigDecimal(amount)).paymentDate(java.time.LocalDate.now())
            .paymentMethod(com.example.hms.enums.PaymentMethod.CARD).status(status).build();
        row.setId(UUID.randomUUID());
        when(paymentTransactionRepository.findByIdAndInvoice_Id(row.getId(), invoice.getId()))
            .thenReturn(Optional.of(row));
        return row;
    }

    @Test
    void confirmPayment_countsAPendingDeclarationOnlyNow_D140() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
        var row = ledgerRow(invoice, "40.00", com.example.hms.enums.PaymentStatus.PENDING);
        UUID cashier = UUID.randomUUID();

        billingInvoiceService.confirmPayment(invoice.getId(), row.getId(), cashier, Locale.ENGLISH);

        assertEquals(com.example.hms.enums.PaymentStatus.CONFIRMED, row.getStatus());
        assertEquals(cashier, row.getConfirmedBy());
        assertEquals(new BigDecimal("40.00"), invoice.getAmountPaid());
        assertEquals(InvoiceStatus.PARTIALLY_PAID, invoice.getStatus());
    }

    @Test
    void confirmPayment_refusesARowThatIsNotPending_D140() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        var row = ledgerRow(invoice, "40.00", com.example.hms.enums.PaymentStatus.CONFIRMED);
        UUID invoiceId = invoice.getId();
        UUID rowId = row.getId();
        UUID staff = UUID.randomUUID();

        assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.confirmPayment(invoiceId, rowId, staff, Locale.ENGLISH));
        assertEquals(BigDecimal.ZERO, invoice.getAmountPaid());
    }

    @Test
    void confirmPayment_thatLosesTheRaceToAConcurrentConfirmIsRefusedAndCountsNothing() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        var row = ledgerRow(invoice, "40.00", com.example.hms.enums.PaymentStatus.PENDING);
        // The other request already moved the row out of PENDING.
        when(paymentTransactionRepository.transitionStatus(row.getId(), invoice.getId(),
            com.example.hms.enums.PaymentStatus.PENDING, com.example.hms.enums.PaymentStatus.CONFIRMED))
            .thenReturn(0);
        UUID invoiceId = invoice.getId();
        UUID rowId = row.getId();
        UUID staff = UUID.randomUUID();

        assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.confirmPayment(invoiceId, rowId, staff, Locale.ENGLISH));
        assertEquals(BigDecimal.ZERO, invoice.getAmountPaid());
        verify(invoiceRepository, never()).save(any(BillingInvoice.class));
        verify(invoiceRepository).findLockedForStaff(eq(invoiceId), any());
    }

    @Test
    void confirmPayment_onAnotherHospitalsInvoiceIsNotFound() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        invoice.setHospital(other);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(roleValidator.requireActiveHospitalId()).thenReturn(HOSPITAL_ID);
        UUID invoiceId = invoice.getId();
        UUID rowId = UUID.randomUUID();
        UUID staff = UUID.randomUUID();

        assertThrows(ResourceNotFoundException.class,
            () -> billingInvoiceService.confirmPayment(invoiceId, rowId, staff, Locale.ENGLISH));
    }

    @Test
    void rejectPayment_keepsTheRowWithItsReasonAndMovesNothing_D140() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        var row = ledgerRow(invoice, "40.00", com.example.hms.enums.PaymentStatus.PENDING);

        billingInvoiceService.rejectPayment(invoice.getId(), row.getId(), " No such transfer ", UUID.randomUUID(),
            Locale.ENGLISH);

        assertEquals(com.example.hms.enums.PaymentStatus.REJECTED, row.getStatus());
        assertEquals("No such transfer", row.getReversalReason());
        assertEquals(BigDecimal.ZERO, invoice.getAmountPaid());
    }

    @Test
    void rejectPayment_isAuditedAsRejectedNotPosted() {
        com.example.hms.service.AuditEventLogService audit =
            mock(com.example.hms.service.AuditEventLogService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(billingInvoiceService, "auditEventLogService", audit);
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        var row = ledgerRow(invoice, "40.00", com.example.hms.enums.PaymentStatus.PENDING);

        billingInvoiceService.rejectPayment(invoice.getId(), row.getId(), "No such transfer", UUID.randomUUID(),
            Locale.ENGLISH);

        var captor = org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(audit).logEvent(captor.capture());
        assertEquals(com.example.hms.enums.AuditEventType.PAYMENT_REJECTED, captor.getValue().getEventType());
    }

    @Test
    void updateInvoice_aPendingDeclarationLocksThePatient() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.SENT, "0");
        when(paymentTransactionRepository.existsByInvoice_IdAndStatusIn(any(), any())).thenReturn(true);
        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        when(patientRepository.findById(other.getId())).thenReturn(Optional.of(other));
        when(registrationRepository.existsByPatientIdAndHospitalId(other.getId(), HOSPITAL_ID)).thenReturn(true);
        UUID originalPatient = invoice.getPatient().getId();
        UUID invoiceId = invoice.getId();
        BillingInvoiceRequestDTO request = editOf().patientId(other.getId()).build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, request, Locale.ENGLISH));
        assertEquals("billing.invoice.patientLockedByPayments", refused.getMessageKey());
        assertEquals(originalPatient, invoice.getPatient().getId());
    }

    /**
     * QA D2702: the reverse endpoint only asks for the reversal (the refund approval, InvoiceRefundService); no money
     * moves here, the payment stays CONFIRMED and the invoice keeps its amount paid. The reversal itself is tested in
     * PaymentReversalApprovalTest.
     */
    @Test
    void reversePayment_onlyAsksForTheReversal_D2702() {
        com.example.hms.service.billing.InvoiceRefundService refunds =
            mock(com.example.hms.service.billing.InvoiceRefundService.class);
        billingInvoiceService.setInvoiceRefundService(refunds);
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        invoice.setAmountPaid(new BigDecimal("100.00"));
        invoice.setStatus(InvoiceStatus.PAID);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        var row = ledgerRow(invoice, "60.00", com.example.hms.enums.PaymentStatus.CONFIRMED);

        billingInvoiceService.reversePayment(invoice.getId(), row.getId(), "Saisie en double", UUID.randomUUID(),
            Locale.FRENCH);

        verify(refunds).requestReversal(invoice.getId(), row.getId(), "Saisie en double");
        assertEquals(com.example.hms.enums.PaymentStatus.CONFIRMED, row.getStatus());
        assertEquals(new BigDecimal("100.00"), invoice.getAmountPaid());
        assertEquals(InvoiceStatus.PAID, invoice.getStatus());
        verify(paymentTransactionRepository, never()).transitionStatus(any(), any(), any(), any());
    }

    @Test
    void cancellingAPartlyPaidInvoiceSaysToReverseThePaymentsFirst_D142() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        Hospital hospital = new Hospital();
        hospital.setId(HOSPITAL_ID);
        invoice.setHospital(hospital);
        invoice.setInvoiceNumber("GH-2026-000001");
        invoice.setAmountPaid(new BigDecimal("40.00"));
        invoice.setStatus(InvoiceStatus.PARTIALLY_PAID);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        BillingInvoiceRequestDTO request = BillingInvoiceRequestDTO.builder()
            .invoiceDate(java.time.LocalDate.now()).dueDate(java.time.LocalDate.now().plusDays(1))
            .status(InvoiceStatus.CANCELLED).build();
        UUID invoiceId = invoice.getId();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, request, Locale.ENGLISH));
        assertEquals("billing.invoice.statusLockedByPayments", refused.getMessageKey());
    }

    @Test
    void updateInvoice_aDifferentNumberIsRefused_D183() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        Hospital hospital = new Hospital();
        hospital.setId(HOSPITAL_ID);
        hospital.setName("General Hospital");
        invoice.setHospital(hospital);
        invoice.setInvoiceNumber("GH-2026-000001");
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        BillingInvoiceRequestDTO request = BillingInvoiceRequestDTO.builder()
            .invoiceDate(java.time.LocalDate.now()).dueDate(java.time.LocalDate.now().plusDays(1))
            .invoiceNumber("GH-2026-999999").build();
        UUID invoiceId = invoice.getId();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, request, Locale.ENGLISH));
        assertEquals("billing.invoice.numberAssignedByServer", refused.getMessageKey());
        verify(invoiceRepository, never()).save(any());
    }

    @Test
    void fractionalFrancPaymentsAreRefused_D184() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        UUID invoiceId = invoice.getId();
        var staffPayment = new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("0.50"), "CASH", null, null);
        var patientPayment = com.example.hms.payload.dto.portal.PatientPaymentRequestDTO.builder()
            .amount(new BigDecimal("10.50")).paymentMethod("CARD").build();
        UUID staff = UUID.randomUUID();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.recordStaffPayment(invoiceId, staffPayment, staff, Locale.ENGLISH));
        assertEquals("billing.payment.wholeAmountOnly", refused.getMessageKey());
        assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.recordPatientPayment(invoiceId, patientId, staff, patientPayment, Locale.ENGLISH));
        verify(paymentTransactionRepository, never()).save(any());
        assertEquals(BigDecimal.ZERO, invoice.getAmountPaid());
    }

    @Test
    void wholeFrancsWrittenWithTrailingZerosAreAccepted_D184() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));

        billingInvoiceService.recordStaffPayment(invoice.getId(),
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("25.00"), "CASH", null, null),
            UUID.randomUUID(), Locale.ENGLISH);

        assertEquals(new BigDecimal("25.00"), invoice.getAmountPaid());
    }

    @Test
    void aSecondCheckInOfTheSameVisitIsNotBilledAgain_D936() {
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setId(UUID.randomUUID());
        BillingInvoice first = BillingInvoice.builder().encounter(encounter).checkInCopay(true)
            .status(InvoiceStatus.PAID).build();
        when(invoiceRepository.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.DRAFT))
            .thenReturn(List.of(first));

        billingInvoiceService.recordCheckInCopay(encounter, new BigDecimal("1000"), UUID.randomUUID());

        verify(invoiceRepository, never()).saveAndFlush(any());
        verify(paymentTransactionRepository, never()).save(any());
    }

    @Test
    void checkInCopayBecomesAPaidInvoiceOnTheEncounter_D149() {
        Hospital hospital = new Hospital();
        hospital.setId(HOSPITAL_ID);
        hospital.setName("General Hospital");
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setId(UUID.randomUUID());
        encounter.setHospital(hospital);
        encounter.setPatient(patient);
        when(invoiceNumberAllocator.next(any(), any())).thenReturn("GH-2026-000042");
        when(invoiceRepository.saveAndFlush(any(BillingInvoice.class))).thenAnswer(inv -> {
            BillingInvoice b = inv.getArgument(0);
            b.setId(UUID.randomUUID());
            return b;
        });
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
        UUID receptionist = UUID.randomUUID();

        billingInvoiceService.recordCheckInCopay(encounter, new BigDecimal("2000"), receptionist);

        ArgumentCaptor<BillingInvoice> invoice = ArgumentCaptor.forClass(BillingInvoice.class);
        verify(invoiceRepository).saveAndFlush(invoice.capture());
        assertEquals(encounter, invoice.getValue().getEncounter());
        assertEquals(new BigDecimal("2000"), invoice.getValue().getTotalAmount());
        assertEquals(new BigDecimal("2000"), invoice.getValue().getAmountPaid());
        assertEquals(InvoiceStatus.PAID, invoice.getValue().getStatus());
        ArgumentCaptor<com.example.hms.model.PaymentTransaction> row =
            ArgumentCaptor.forClass(com.example.hms.model.PaymentTransaction.class);
        verify(paymentTransactionRepository).save(row.capture());
        assertEquals(com.example.hms.enums.PaymentMethod.CASH, row.getValue().getPaymentMethod());
        assertEquals(com.example.hms.enums.PaymentStatus.CONFIRMED, row.getValue().getStatus());
        assertEquals(receptionist, row.getValue().getRecordedBy());
        // QA D2523 (r65): the copay invoice says what it pays for; it had no line.
        assertEquals(1, invoice.getValue().getInvoiceItems().size());
        com.example.hms.model.InvoiceItem line = invoice.getValue().getInvoiceItems().iterator().next();
        assertEquals("billing.copay.line", line.getTextCode());
        assertEquals(new BigDecimal("2000"), line.getTotalPrice());
        assertEquals(1, line.getQuantity());
    }

    @Test
    void theCopayLineNamesTheClinicianSeen_D2523() {
        com.example.hms.model.Staff doctor = mock(com.example.hms.model.Staff.class);
        when(doctor.getFullName()).thenReturn("Test Médecin 1");
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setStaff(doctor);

        com.example.hms.model.InvoiceItem line = BillingInvoiceServiceImpl.copayLine(encounter, new BigDecimal("1500"));

        assertEquals("billing.copay.lineWithClinician", line.getTextCode());
        assertTrue(line.getTextArgs().contains("Test Médecin 1"));
        assertFalse(line.getItemDescription().isBlank());
        assertEquals(com.example.hms.enums.ItemCategory.SERVICE, line.getItemCategory());
    }

    /** QA D1293: a copay with no method is refused with the field named, never guessed as cash. */
    @Test
    void recordCheckInCopay_withNoMethodIsRefused_D1293() {
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setId(UUID.randomUUID());
        UUID receptionist = UUID.randomUUID();
        BigDecimal copay = new BigDecimal("1500");

        com.example.hms.exception.FieldBusinessException refused = assertThrows(
            com.example.hms.exception.FieldBusinessException.class,
            () -> billingInvoiceService.recordCheckInCopay(encounter, copay, null, null, null, receptionist, null));

        assertEquals("copayMethod", refused.getField());
        assertEquals("billing.payment.methodRequired", refused.getMessageKey());
        verify(invoiceRepository, never()).saveAndFlush(any(BillingInvoice.class));
    }

    /** QA D1611 (round 44): a copay is money taken at the desk, never an insurer's share. */
    @Test
    void recordCheckInCopay_insuranceIsRefusedOnTheMethod_D1611() {
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setId(UUID.randomUUID());
        UUID receptionist = UUID.randomUUID();
        BigDecimal copay = new BigDecimal("1500");

        com.example.hms.exception.FieldBusinessException refused = assertThrows(
            com.example.hms.exception.FieldBusinessException.class,
            () -> billingInvoiceService.recordCheckInCopay(encounter, copay,
                com.example.hms.enums.PaymentMethod.INSURANCE, "MUT-1", null, receptionist, null));

        assertEquals("copayMethod", refused.getField());
        assertEquals("billing.payment.insuranceNotAPayment", refused.getMessageKey());
        verify(invoiceRepository, never()).saveAndFlush(any(BillingInvoice.class));
    }

    @Test
    void recordCheckInCopay_keepsTheMethodAndReference_andRefusesMobileMoneyWithoutOne_D975() {
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setId(UUID.randomUUID());
        encounter.setHospital(hospital);
        encounter.setPatient(patient);

        assertThrows(com.example.hms.exception.BusinessException.class, () -> billingInvoiceService.recordCheckInCopay(
            encounter, new BigDecimal("1500"), com.example.hms.enums.PaymentMethod.MOBILE_MONEY, " ", com.example.hms.enums.MobileMoneyOperator.ORANGE_MONEY,
            UUID.randomUUID(), null));
        // Billing plan PR 9: a Mobile Money copay with no operator is refused on copayMobileMoneyOperator.
        com.example.hms.exception.FieldBusinessException noOperator = assertThrows(
            com.example.hms.exception.FieldBusinessException.class, () -> billingInvoiceService.recordCheckInCopay(
                encounter, new BigDecimal("1500"), com.example.hms.enums.PaymentMethod.MOBILE_MONEY, "OM-778812", null,
                UUID.randomUUID(), null));
        assertEquals("copayMobileMoneyOperator", noOperator.getField());
        assertEquals("billing.payment.operatorRequired", noOperator.getMessageKey());
        verify(invoiceRepository, never()).saveAndFlush(any(BillingInvoice.class));

        when(invoiceNumberAllocator.next(any(), any())).thenReturn("GH-2026-000043");
        when(invoiceRepository.saveAndFlush(any(BillingInvoice.class))).thenAnswer(inv -> {
            BillingInvoice b = inv.getArgument(0);
            b.setId(UUID.randomUUID());
            return b;
        });
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentTransactionRepository.save(any(com.example.hms.model.PaymentTransaction.class)))
            .thenAnswer(inv -> inv.getArgument(0));

        billingInvoiceService.recordCheckInCopay(encounter, new BigDecimal("1500"),
            com.example.hms.enums.PaymentMethod.MOBILE_MONEY, "OM-778812", com.example.hms.enums.MobileMoneyOperator.ORANGE_MONEY, UUID.randomUUID(), null);

        ArgumentCaptor<com.example.hms.model.PaymentTransaction> row =
            ArgumentCaptor.forClass(com.example.hms.model.PaymentTransaction.class);
        verify(paymentTransactionRepository).save(row.capture());
        assertEquals(com.example.hms.enums.PaymentMethod.MOBILE_MONEY, row.getValue().getPaymentMethod());
        assertEquals("OM-778812", row.getValue().getReferenceNumber());
        assertEquals(com.example.hms.enums.MobileMoneyOperator.ORANGE_MONEY, row.getValue().getMobileMoneyOperator());
    }

    // ---- QA round 4 (billing) ----

    /** QA D1310 (round 28): a birth date and a phone number typed into the list's search are routed. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', nullValues = "null", value = {
        "15/06/1990|1990-06-15|null", "1990-06-15|1990-06-15|null", "15-06-1990|1990-06-15|null",
        "70284317|null|%70284317%", "Sawadogo|null|null", "inoussa.sawadogo.r28@example.com|null|null"})
    void searchInvoices_routesABirthDateAndAPhone_D1310(String typed, String dob, String phonePresent) {
        when(invoiceRepository.findAllWithFilters(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of()));

        billingInvoiceService.searchInvoices(
            BillingInvoiceSearchRequest.builder().query(typed).build(), PageRequest.of(0, 20), Locale.ENGLISH);

        ArgumentCaptor<String> query = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> birth = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> phone = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> asTyped = ArgumentCaptor.forClass(String.class);
        verify(invoiceRepository).findAllWithFilters(any(), any(), any(), any(), any(), query.capture(), asTyped.capture(),
            birth.capture(), phone.capture(), any(Pageable.class));
        // Review of #1675: the name is matched with the term as typed.
        assertEquals(typed, asTyped.getValue());
        assertEquals(dob, birth.getValue());
        assertEquals(phonePresent == null, phone.getValue() == null, typed);
        assertEquals("%" + typed.toLowerCase(Locale.ROOT).replace("_", "") + "%", query.getValue());
    }

    @Test
    void searchInvoices_sendsTheTermToTheServerQueryAndAStableOrder_D203() {
        when(invoiceRepository.findAllWithFilters(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of()));

        billingInvoiceService.searchInvoices(
            BillingInvoiceSearchRequest.builder().query("  GH-2026_%0024 ").build(), PageRequest.of(1, 20), Locale.ENGLISH);

        ArgumentCaptor<String> query = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Pageable> paging = ArgumentCaptor.forClass(Pageable.class);
        verify(invoiceRepository).findAllWithFilters(any(), any(), any(), any(), any(), query.capture(), any(), any(),
            any(), paging.capture());
        assertEquals("%gh-20260024%", query.getValue());
        assertEquals(1, paging.getValue().getPageNumber());
        // A unique last key: equal dates can no longer swap rows between pages.
        List<org.springframework.data.domain.Sort.Order> orders = paging.getValue().getSort().toList();
        assertEquals("createdAt", orders.get(0).getProperty()); // QA D326
        assertEquals("id", orders.get(orders.size() - 1).getProperty());
    }

    @Test
    void searchInvoices_anotherHospitalInTheBodyIsRefused_D230() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(HOSPITAL_ID);
        BillingInvoiceSearchRequest request = BillingInvoiceSearchRequest.builder().hospitalId(UUID.randomUUID()).build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.searchInvoices(request, PageRequest.of(0, 20), Locale.ENGLISH));
        // QA D1011: a search names the search, not an invoice's hospital.
        assertEquals("billing.search.otherHospital", refused.getMessageKey());
        assertTrue(rendered(refused, Locale.FRENCH).contains("rechercher"));
    }

    @Test
    void createInvoice_anotherHospitalIdIsRefusedNotRewritten_D230() {
        pinnedHospital();
        Patient patient = registeredPatient();
        BillingInvoiceRequestDTO request = requestFor(patient).hospitalId(UUID.randomUUID()).build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.createInvoice(request, Locale.ENGLISH));
        assertEquals("billing.invoice.hospitalMismatch", refused.getMessageKey());
        verify(invoiceRepository, never()).saveAndFlush(any());
    }

    @Test
    void createInvoice_theActingHospitalIdIsAccepted_D230() {
        pinnedHospital();
        Patient patient = registeredPatient();

        billingInvoiceService.createInvoice(requestFor(patient).hospitalId(HOSPITAL_ID).build(), Locale.ENGLISH);

        verify(invoiceRepository).saveAndFlush(any(BillingInvoice.class));
    }

    // ---- QA D403: an invoice may only carry a visit of the patient it bills ----

    private com.example.hms.model.Encounter visitOf(Patient owner, String code) {
        Hospital acting = new Hospital();
        acting.setId(HOSPITAL_ID);
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setId(UUID.randomUUID());
        encounter.setCode(code);
        encounter.setHospital(acting);
        encounter.setPatient(owner);
        when(encounterRepository.findByCode(code)).thenReturn(Optional.of(encounter));
        return encounter;
    }

    @Test
    void createInvoice_anotherPatientsEncounterIsRefused_D403() {
        pinnedHospital();
        Patient a1 = registeredPatient();
        Patient a2 = new Patient();
        a2.setId(UUID.randomUUID());
        visitOf(a2, "ENC-20261020-214014");
        BillingInvoiceRequestDTO request = requestFor(a1).encounterReference("ENC-20261020-214014").build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.createInvoice(request, Locale.ENGLISH));
        assertEquals("billing.encounter.otherPatient", refused.getMessageKey());
        verify(invoiceRepository, never()).saveAndFlush(any());
    }

    @Test
    void createInvoice_thePatientsOwnEncounterIsLinked_D403() {
        pinnedHospital();
        Patient a1 = registeredPatient();
        com.example.hms.model.Encounter own = visitOf(a1, "ENC-OWN");

        billingInvoiceService.createInvoice(requestFor(a1).encounterReference("ENC-OWN").build(), Locale.ENGLISH);

        ArgumentCaptor<BillingInvoice> saved = ArgumentCaptor.forClass(BillingInvoice.class);
        verify(invoiceRepository).saveAndFlush(saved.capture());
        assertEquals(own, saved.getValue().getEncounter());
    }

    @Test
    void updateInvoice_anotherPatientsEncounterIsRefused_D403() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        Patient a2 = new Patient();
        a2.setId(UUID.randomUUID());
        visitOf(a2, "ENC-A2");
        UUID invoiceId = invoice.getId();
        BillingInvoiceRequestDTO request = editOf().encounterReference("ENC-A2").build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, request, Locale.ENGLISH));
        assertEquals("billing.encounter.otherPatient", refused.getMessageKey());
        verify(invoiceRepository, never()).save(any());
    }

    @Test
    void updateInvoice_movingToAnotherPatientWhileKeepingTheVisitIsRefused_D403() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        com.example.hms.model.Encounter visit = visitOf(invoice.getPatient(), "ENC-A1");
        invoice.setEncounter(visit);
        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        when(patientRepository.findById(other.getId())).thenReturn(Optional.of(other));
        when(registrationRepository.existsByPatientIdAndHospitalId(other.getId(), HOSPITAL_ID)).thenReturn(true);
        UUID invoiceId = invoice.getId();
        BillingInvoiceRequestDTO request = editOf().patientId(other.getId()).build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, request, Locale.ENGLISH));
        assertEquals("billing.encounter.otherPatient", refused.getMessageKey());
        verify(invoiceRepository, never()).save(any());
    }

    @Test
    void updateInvoice_thePatientsOwnEncounterIsLinked_D403() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        com.example.hms.model.Encounter own = visitOf(invoice.getPatient(), "ENC-A1B");

        billingInvoiceService.updateInvoice(invoice.getId(), editOf().encounterReference("ENC-A1B").build(),
            Locale.ENGLISH);

        assertEquals(own, invoice.getEncounter());
    }

    @Test
    void createInvoice_unknownEncounterCodeIsRefusedNotDropped_D219() {
        pinnedHospital();
        Patient patient = registeredPatient();
        when(encounterRepository.findByCode("ENC-TYPO")).thenReturn(Optional.empty());
        BillingInvoiceRequestDTO request = requestFor(patient).encounterReference("ENC-TYPO").build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.createInvoice(request, Locale.ENGLISH));
        assertEquals("billing.invoice.encounterNotFound", refused.getMessageKey());
        verify(invoiceRepository, never()).saveAndFlush(any());
    }

    @Test
    void recordPatientPayment_theRefusalNamesWhatThePatientTypedAndWhatIsPending_D421() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId); // owes 100
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(paymentTransactionRepository.sumAmountByInvoiceAndStatus(
            invoice.getId(), com.example.hms.enums.PaymentStatus.PENDING)).thenReturn(new BigDecimal("80"));
        UUID invoiceId = invoice.getId();
        UUID userId = UUID.randomUUID();
        var forty = payment("CARD"); // 40 typed, 80 pending, 20 left to declare

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.recordPatientPayment(invoiceId, patientId, userId, forty, Locale.ENGLISH));

        assertEquals("billing.payment.exceedsWithPending", refused.getMessageKey());
        verify(paymentTransactionRepository, never()).save(any());
    }

    @Test
    void portalInvoicesCarryWhatIsAlreadyDeclared_D421() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId);
        when(invoiceRepository.findByPatient_IdAndStatusNot(eq(patientId), eq(InvoiceStatus.DRAFT), any()))
            .thenReturn(new PageImpl<>(List.of(invoice)));
        when(paymentTransactionRepository.sumAmountByInvoiceAndStatus(
            invoice.getId(), com.example.hms.enums.PaymentStatus.PENDING)).thenReturn(new BigDecimal("150"));

        BillingInvoiceResponseDTO dto = billingInvoiceService
            .getInvoicesForPortalPatient(patientId, PageRequest.of(0, 10), Locale.ENGLISH).getContent().get(0);

        assertEquals(0, new BigDecimal("150").compareTo(dto.getPendingDeclaredAmount()));
    }

    @Test
    void recordPatientPayment_openDeclarationsCountAgainstTheBalance_D231() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId); // owes 100
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(paymentTransactionRepository.sumAmountByInvoiceAndStatus(
            invoice.getId(), com.example.hms.enums.PaymentStatus.PENDING)).thenReturn(new BigDecimal("80"));

        com.example.hms.payload.dto.portal.PatientPaymentRequestDTO forty = payment("CARD"); // 40 + 80 > 100
        assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.recordPatientPayment(invoice.getId(), patientId, UUID.randomUUID(),
                forty, Locale.ENGLISH));
        verify(paymentTransactionRepository, never()).save(any());
        verify(invoiceRepository).findLockedOfPatient(invoice.getId(), patientId);
    }

    @Test
    void createInvoice_issuedVisitInvoiceTakesOverTheCheckInCopay_D210() {
        pinnedHospital();
        Patient patient = registeredPatient();
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setId(UUID.randomUUID());
        Hospital acting = new Hospital();
        acting.setId(HOSPITAL_ID);
        encounter.setHospital(acting);
        when(encounterRepository.findByCode("ENC-1")).thenReturn(Optional.of(encounter));
        BillingInvoice copay = BillingInvoice.builder().patient(patient).encounter(encounter)
            .totalAmount(new BigDecimal("2500")).amountPaid(new BigDecimal("2500"))
            .status(InvoiceStatus.PAID).checkInCopay(true).build();
        copay.setId(UUID.randomUUID());
        when(invoiceRepository.findByEncounter_IdAndCheckInCopayTrueAndStatus(encounter.getId(), InvoiceStatus.PAID))
            .thenReturn(List.of(copay));
        when(invoiceRepository.findById(copay.getId())).thenReturn(Optional.of(copay));
        com.example.hms.model.PaymentTransaction row = com.example.hms.model.PaymentTransaction.builder()
            .invoice(copay).amount(new BigDecimal("2500"))
            .status(com.example.hms.enums.PaymentStatus.CONFIRMED).build();
        when(paymentTransactionRepository.findByInvoice_IdOrderByCreatedAtAsc(copay.getId())).thenReturn(List.of(row));
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));

        BillingInvoiceResponseDTO visit = billingInvoiceService.createInvoice(
            requestFor(patient).encounterReference("ENC-1").totalAmount(new BigDecimal("7450"))
                .status(InvoiceStatus.SENT).build(), Locale.ENGLISH);

        assertEquals(0, new BigDecimal("2500").compareTo(visit.getAmountPaid()));
        assertEquals(0, new BigDecimal("4950").compareTo(visit.getBalanceDue()));
        assertEquals(InvoiceStatus.CANCELLED, copay.getStatus());
        assertEquals(0, BigDecimal.ZERO.compareTo(copay.getAmountPaid()));
        assertEquals(visit.getId(), String.valueOf(row.getInvoice().getId()));
        // QA D428: the copay says where it went instead of only "cancelled".
        assertEquals(visit.getId(), String.valueOf(copay.getCreditedToInvoice().getId()));
    }

    /**
     * QA D1901: the copay's reason was written in the issuing clerk's language;
     * it is stored as its code and the invoice number, with the French copy.
     */
    @Test
    void createInvoice_theCarriedCopaysReasonIsStoredAsACode_D1901() {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        try {
            pinnedHospital();
            Patient patient = registeredPatient();
            com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
            encounter.setId(UUID.randomUUID());
            Hospital acting = new Hospital();
            acting.setId(HOSPITAL_ID);
            encounter.setHospital(acting);
            when(encounterRepository.findByCode("ENC-1")).thenReturn(Optional.of(encounter));
            BillingInvoice copay = BillingInvoice.builder().patient(patient).encounter(encounter)
                .totalAmount(new BigDecimal("2500")).amountPaid(new BigDecimal("2500"))
                .status(InvoiceStatus.PAID).checkInCopay(true).build();
            copay.setId(UUID.randomUUID());
            when(invoiceRepository.findByEncounter_IdAndCheckInCopayTrueAndStatus(encounter.getId(),
                InvoiceStatus.PAID)).thenReturn(List.of(copay));
            when(invoiceRepository.findById(copay.getId())).thenReturn(Optional.of(copay));
            when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));

            BillingInvoiceResponseDTO visit = billingInvoiceService.createInvoice(
                requestFor(patient).encounterReference("ENC-1").totalAmount(new BigDecimal("7450"))
                    .status(InvoiceStatus.SENT).build(), Locale.ENGLISH);

            assertEquals("billing.invoice.copayCreditedReason", copay.getCancelReasonCode());
            assertEquals("[{\"value\":\"" + visit.getInvoiceNumber() + "\"}]", copay.getCancelReasonArgs());
            assertEquals("Ticket modérateur reporté sur la facture " + visit.getInvoiceNumber() + ".",
                copay.getCancelReason());
        } finally {
            com.example.hms.utility.MessageUtil.setMessageSource(null);
        }
    }

    @Test
    void updateInvoice_withoutEncounterReferenceKeepsTheVisitAndCreditsTheCopay_D303() {
        // The QA's PUT: status SENT, no encounterReference in the body.
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        invoice.setTotalAmount(new BigDecimal("7450"));
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setId(UUID.randomUUID());
        encounter.setHospital(invoice.getHospital());
        invoice.setEncounter(encounter);
        when(invoiceRepository.hasItems(invoice.getId())).thenReturn(true);
        BillingInvoice copay = BillingInvoice.builder().patient(invoice.getPatient()).encounter(encounter)
            .totalAmount(new BigDecimal("1000")).amountPaid(new BigDecimal("1000"))
            .status(InvoiceStatus.PAID).checkInCopay(true).build();
        copay.setId(UUID.randomUUID());
        when(invoiceRepository.findByEncounter_IdAndCheckInCopayTrueAndStatus(encounter.getId(), InvoiceStatus.PAID))
            .thenReturn(List.of(copay));
        when(invoiceRepository.findById(copay.getId())).thenReturn(Optional.of(copay));

        BillingInvoiceResponseDTO sent = billingInvoiceService.updateInvoice(invoice.getId(),
            editOf().status(InvoiceStatus.SENT).build(), Locale.ENGLISH);

        assertEquals(encounter, invoice.getEncounter());
        assertEquals(0, new BigDecimal("6450").compareTo(sent.getBalanceDue()));
        assertEquals(InvoiceStatus.CANCELLED, copay.getStatus());
        verify(encounterRepository, never()).findByCode(any());
    }

    @Test
    void updateInvoice_blankEncounterReferenceUnlinks_D303() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setId(UUID.randomUUID());
        invoice.setEncounter(encounter);

        billingInvoiceService.updateInvoice(invoice.getId(), editOf().encounterReference("").build(), Locale.ENGLISH);

        assertNull(invoice.getEncounter());
    }

    @Test
    void updateInvoice_validEncounterCodeIsLinked_D308() {
        // The QA's PUT: an unlinked invoice, a same-hospital visit code in the body.
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setId(UUID.randomUUID());
        encounter.setCode("ENC-QA-308");
        encounter.setHospital(invoice.getHospital());
        when(encounterRepository.findByCode("ENC-QA-308")).thenReturn(Optional.of(encounter));

        BillingInvoiceResponseDTO linked = billingInvoiceService.updateInvoice(invoice.getId(),
            editOf().encounterReference(" ENC-QA-308 ").build(), Locale.ENGLISH);

        assertEquals(encounter, invoice.getEncounter());
        assertEquals("ENC-QA-308", linked.getEncounterCode());
    }

    @Test
    void recordPatientPayment_aCardReferenceAlreadyRecordedIsRefused_D345() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId);
        Hospital hospital = new Hospital();
        hospital.setId(HOSPITAL_ID);
        invoice.setHospital(hospital);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(paymentTransactionRepository.existsLiveReference(eq(HOSPITAL_ID), eq("om-20260926-7781"), any()))
            .thenReturn(true);
        UUID invoiceId = invoice.getId();
        UUID userId = UUID.randomUUID();
        var card = payment("CARD");

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.recordPatientPayment(invoiceId, patientId, userId, card, Locale.ENGLISH));
        assertEquals("billing.payment.duplicateReference", refused.getMessageKey());
        verify(paymentTransactionRepository, never()).save(any());
    }

    /** QA D1129: a reference already taken at the pharmacy checkout is refused on an invoice too. */
    @Test
    void recordPatientPayment_aReferenceTakenAtThePharmacyIsRefused_D1129() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId);
        Hospital hospital = new Hospital();
        hospital.setId(HOSPITAL_ID);
        invoice.setHospital(hospital);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(pharmacyPaymentRepository.existsLiveReference(HOSPITAL_ID, "om-20260926-7781")).thenReturn(true);
        UUID invoiceId = invoice.getId();
        UUID userId = UUID.randomUUID();
        var card = payment("CARD");

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.recordPatientPayment(invoiceId, patientId, userId, card, Locale.ENGLISH));
        assertEquals("billing.payment.duplicateReference", refused.getMessageKey());
        verify(paymentTransactionRepository, never()).save(any());
    }

    @Test
    void updateInvoice_aDecimalXofTotalIsRefused_D307() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        UUID id = invoice.getId();
        BillingInvoiceRequestDTO edit = editOf().totalAmount(new BigDecimal("7450.25")).build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.updateInvoice(id, edit, Locale.ENGLISH));
        assertEquals("billing.payment.wholeAmountOnly", refused.getMessageKey());
    }

    @Test
    void searchOrder_isNewestCreatedFirstWhateverTheInvoiceDate_D326() {
        org.springframework.data.domain.Sort sort = BillingInvoiceServiceImpl
            .stableOrder(org.springframework.data.domain.PageRequest.of(0, 20)).getSort();

        java.util.List<org.springframework.data.domain.Sort.Order> orders = sort.toList();
        assertEquals("createdAt", orders.get(0).getProperty());
        assertTrue(orders.get(0).isDescending());
        assertEquals("id", orders.get(orders.size() - 1).getProperty());
        assertNull(sort.getOrderFor("invoiceDate"));
    }

    @Test
    void receipt_isNumberedByRankAndShowsWhatWasPaidThen_D228() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId);
        invoice.setInvoiceNumber("GH-2026-000019");
        invoice.setAmountPaid(new BigDecimal("100"));
        com.example.hms.model.PaymentTransaction first = com.example.hms.model.PaymentTransaction.builder()
            .invoice(invoice).amount(new BigDecimal("30")).status(com.example.hms.enums.PaymentStatus.CONFIRMED)
            .confirmedAt(java.time.LocalDateTime.of(2026, 10, 1, 9, 0)).build();
        first.setId(UUID.randomUUID());
        com.example.hms.model.PaymentTransaction second = com.example.hms.model.PaymentTransaction.builder()
            .invoice(invoice).amount(new BigDecimal("70")).status(com.example.hms.enums.PaymentStatus.CONFIRMED)
            .confirmedAt(java.time.LocalDateTime.of(2026, 10, 2, 9, 0)).build();
        second.setId(UUID.randomUUID());
        when(invoiceRepository.findByIdWithRefs(invoice.getId())).thenReturn(Optional.of(invoice));
        when(paymentTransactionRepository.findByIdAndInvoice_Id(first.getId(), invoice.getId())).thenReturn(Optional.of(first));
        when(paymentTransactionRepository.findByInvoice_IdOrderByCreatedAtAsc(invoice.getId()))
            .thenReturn(List.of(second, first));
        when(pdfInvoiceService.generateReceiptPdf(any(), any(), any(String.class), any(BigDecimal.class), any(), any(),
            org.mockito.ArgumentMatchers.anyBoolean(), any(), any(PdfInvoiceService.ReceiptLines.class), any(), any()))
            .thenReturn(new byte[] {1});

        InvoicePdfResponseDTO pdf = billingInvoiceService.getPaymentReceiptPdf(invoice.getId(), first.getId(), Locale.FRENCH);

        assertEquals("GH-2026-000019-R1", pdf.suggestedFilename());
        verify(pdfInvoiceService).generateReceiptPdf(eq(invoice), eq(first), eq("GH-2026-000019-R1"),
            eq(new BigDecimal("30")), any(), any(), eq(false), any(), any(PdfInvoiceService.ReceiptLines.class), any(), any());
    }

    @Test
    void receipt_ignoresAPaymentReversedBeforeThisOne_D228() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId);
        invoice.setInvoiceNumber("GH-2026-000020");
        invoice.setAmountPaid(new BigDecimal("70"));
        com.example.hms.model.PaymentTransaction reversed = com.example.hms.model.PaymentTransaction.builder()
            .invoice(invoice).amount(new BigDecimal("30")).status(com.example.hms.enums.PaymentStatus.REVERSED)
            .confirmedAt(java.time.LocalDateTime.of(2026, 10, 1, 9, 0))
            .reversedAt(java.time.LocalDateTime.of(2026, 10, 1, 12, 0)).build();
        reversed.setId(UUID.randomUUID());
        com.example.hms.model.PaymentTransaction later = com.example.hms.model.PaymentTransaction.builder()
            .invoice(invoice).amount(new BigDecimal("70")).status(com.example.hms.enums.PaymentStatus.CONFIRMED)
            .confirmedAt(java.time.LocalDateTime.of(2026, 10, 2, 9, 0)).build();
        later.setId(UUID.randomUUID());
        when(invoiceRepository.findByIdWithRefs(invoice.getId())).thenReturn(Optional.of(invoice));
        when(paymentTransactionRepository.findByIdAndInvoice_Id(later.getId(), invoice.getId())).thenReturn(Optional.of(later));
        when(paymentTransactionRepository.findByInvoice_IdOrderByCreatedAtAsc(invoice.getId()))
            .thenReturn(List.of(reversed, later));
        when(pdfInvoiceService.generateReceiptPdf(any(), any(), any(String.class), any(BigDecimal.class), any(), any(),
            org.mockito.ArgumentMatchers.anyBoolean(), any(), any(PdfInvoiceService.ReceiptLines.class), any(), any()))
            .thenReturn(new byte[] {1});

        billingInvoiceService.getPaymentReceiptPdf(invoice.getId(), later.getId(), Locale.FRENCH);

        verify(pdfInvoiceService).generateReceiptPdf(eq(invoice), eq(later), eq("GH-2026-000020-R2"),
            eq(new BigDecimal("70")), any(), any(), eq(false), any(), any(PdfInvoiceService.ReceiptLines.class), any(), any());
    }

    @Test
    void receipt_stillCountsAPaymentReversedAfterThisOne_D228() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = payableInvoice(patientId);
        invoice.setInvoiceNumber("GH-2026-000021");
        invoice.setAmountPaid(new BigDecimal("70"));
        com.example.hms.model.PaymentTransaction reversed = com.example.hms.model.PaymentTransaction.builder()
            .invoice(invoice).amount(new BigDecimal("30")).status(com.example.hms.enums.PaymentStatus.REVERSED)
            .confirmedAt(java.time.LocalDateTime.of(2026, 10, 1, 9, 0))
            .reversedAt(java.time.LocalDateTime.of(2026, 10, 3, 12, 0)).build();
        reversed.setId(UUID.randomUUID());
        com.example.hms.model.PaymentTransaction later = com.example.hms.model.PaymentTransaction.builder()
            .invoice(invoice).amount(new BigDecimal("70")).status(com.example.hms.enums.PaymentStatus.CONFIRMED)
            .confirmedAt(java.time.LocalDateTime.of(2026, 10, 2, 9, 0)).build();
        later.setId(UUID.randomUUID());
        when(invoiceRepository.findByIdWithRefs(invoice.getId())).thenReturn(Optional.of(invoice));
        when(paymentTransactionRepository.findByIdAndInvoice_Id(later.getId(), invoice.getId())).thenReturn(Optional.of(later));
        when(paymentTransactionRepository.findByInvoice_IdOrderByCreatedAtAsc(invoice.getId()))
            .thenReturn(List.of(reversed, later));
        when(pdfInvoiceService.generateReceiptPdf(any(), any(), any(String.class), any(BigDecimal.class), any(), any(),
            org.mockito.ArgumentMatchers.anyBoolean(), any(), any(PdfInvoiceService.ReceiptLines.class), any(), any()))
            .thenReturn(new byte[] {1});

        billingInvoiceService.getPaymentReceiptPdf(invoice.getId(), later.getId(), Locale.FRENCH);

        verify(pdfInvoiceService).generateReceiptPdf(eq(invoice), eq(later), eq("GH-2026-000021-R2"),
            eq(new BigDecimal("100")), any(), any(), eq(false), any(), any(PdfInvoiceService.ReceiptLines.class), any(), any());
    }

    @Test
    void aPaymentReceivedBeforeTheInvoiceExistedIsAFoldedCopay_D1056() {
        BillingInvoice visit = new BillingInvoice();
        visit.setCreatedAt(java.time.LocalDateTime.of(2026, 10, 29, 10, 0));
        PaymentTransaction copay = PaymentTransaction.builder().build();
        copay.setCreatedAt(java.time.LocalDateTime.of(2026, 10, 29, 8, 30));
        PaymentTransaction desk = PaymentTransaction.builder().build();
        desk.setCreatedAt(java.time.LocalDateTime.of(2026, 10, 29, 11, 0));
        assertTrue(BillingInvoiceServiceImpl.isFoldedPayment(visit, copay));
        assertFalse(BillingInvoiceServiceImpl.isFoldedPayment(visit, desk));
    }

    @Test
    void summarize_overADateRangeReadsOnlyTheInvoicesDatedInIt_D1059() {
        List<Object[]> rows = new java.util.ArrayList<>();
        rows.add(new Object[] {3L, 1L, 2L, 0L, new BigDecimal("1500"), new BigDecimal("6000")});
        LocalDate day = LocalDate.of(2026, 10, 29);
        when(invoiceRepository.summarizeBetween(any(), any(), eq(day), eq(day))).thenReturn(rows);

        com.example.hms.payload.dto.BillingSummaryDTO sum = billingInvoiceService.summarize(day, day, Locale.ENGLISH);

        assertEquals(3L, sum.getTotal());
        assertEquals(0, new BigDecimal("1500").compareTo(sum.getTotalRevenue()));
        verify(invoiceRepository, never()).summarize(any(), any());
    }

    @Test
    void summarize_anOpenBoundReadsTheWidestRangeAndAnInvertedOneIsRefused_D1059() {
        when(invoiceRepository.summarizeBetween(any(), any(), any(), any())).thenReturn(List.of());
        billingInvoiceService.summarize(LocalDate.of(2026, 10, 1), null, Locale.ENGLISH);
        verify(invoiceRepository).summarizeBetween(any(), any(), eq(LocalDate.of(2026, 10, 1)), eq(LocalDate.of(9999, 12, 31)));
        LocalDate later = LocalDate.of(2026, 10, 30);
        LocalDate earlier = LocalDate.of(2026, 10, 1);
        assertThrows(BusinessException.class, () -> billingInvoiceService.summarize(later, earlier, Locale.ENGLISH));
    }

    @Test
    void cashClosing_totalsTheCashiersDayPerMethodAndKeepsAReversalOutOfTheTill_D1059() {
        UUID cashier = UUID.randomUUID();
        when(roleValidator.getCurrentUserId()).thenReturn(cashier);
        when(roleValidator.requireActiveHospitalId()).thenReturn(HOSPITAL_ID);
        LocalDate day = LocalDate.of(2026, 10, 29);
        PaymentTransaction cash = PaymentTransaction.builder().amount(new BigDecimal("1500"))
            .paymentMethod(PaymentMethod.CASH).status(PaymentStatus.CONFIRMED).build();
        cash.setCreatedAt(day.atTime(9, 0));
        PaymentTransaction momo = PaymentTransaction.builder().amount(new BigDecimal("3000"))
            .paymentMethod(PaymentMethod.MOBILE_MONEY).referenceNumber("OM-1").status(PaymentStatus.CONFIRMED).build();
        momo.setCreatedAt(day.atTime(10, 0));
        PaymentTransaction reversed = PaymentTransaction.builder().amount(new BigDecimal("500"))
            .paymentMethod(PaymentMethod.CASH).status(PaymentStatus.REVERSED).build();
        reversed.setCreatedAt(day.atTime(11, 0));
        when(paymentTransactionRepository.findReceivedByCashier(cashier, HOSPITAL_ID, day.atStartOfDay(),
            day.plusDays(1).atStartOfDay())).thenReturn(List.of(cash, momo, reversed));

        com.example.hms.payload.dto.CashClosingDTO closing = billingInvoiceService.cashClosing(day, Locale.FRENCH);

        assertEquals(day, closing.getDate());
        assertEquals(2L, closing.getReceivedCount());
        assertEquals(0, new BigDecimal("4500").compareTo(closing.getReceivedAmount()));
        assertEquals(1L, closing.getReversedCount());
        assertEquals(0, new BigDecimal("500").compareTo(closing.getReversedAmount()));
        assertEquals(2, closing.getByMethod().size());
        assertEquals(3, closing.getEntries().size());
    }

    /** Billing plan PR 9: Orange Money and Moov Money are totalled apart; an older row is "not stated". */
    @Test
    void cashClosing_totalsOrangeMoneyAndMoovMoneyApart() {
        UUID cashier = UUID.randomUUID();
        when(roleValidator.getCurrentUserId()).thenReturn(cashier);
        when(roleValidator.requireActiveHospitalId()).thenReturn(HOSPITAL_ID);
        LocalDate day = LocalDate.of(2026, 11, 17);
        List<PaymentTransaction> rows = new java.util.ArrayList<>();
        Object[][] taken = {
            {com.example.hms.enums.MobileMoneyOperator.ORANGE_MONEY, "1000"}, {com.example.hms.enums.MobileMoneyOperator.ORANGE_MONEY, "2000"},
            {com.example.hms.enums.MobileMoneyOperator.MOOV_MONEY, "500"}, {null, "700"}};
        int hour = 8;
        for (Object[] t : taken) {
            PaymentTransaction p = PaymentTransaction.builder().amount(new BigDecimal((String) t[1]))
                .paymentMethod(PaymentMethod.MOBILE_MONEY).mobileMoneyOperator((com.example.hms.enums.MobileMoneyOperator) t[0])
                .referenceNumber("MM-" + hour).status(PaymentStatus.CONFIRMED).build();
            p.setCreatedAt(day.atTime(hour++, 0));
            rows.add(p);
        }
        when(paymentTransactionRepository.findReceivedByCashier(cashier, HOSPITAL_ID, day.atStartOfDay(),
            day.plusDays(1).atStartOfDay())).thenReturn(rows);

        com.example.hms.payload.dto.CashClosingDTO closing = billingInvoiceService.cashClosing(day, Locale.FRENCH);

        java.util.Map<String, BigDecimal> byOperator = new java.util.HashMap<>();
        java.util.Map<String, Long> countByOperator = new java.util.HashMap<>();
        for (var t : closing.getByMethod()) {
            assertEquals("MOBILE_MONEY", t.getMethod());
            byOperator.put(String.valueOf(t.getOperator()), t.getAmount());
            countByOperator.put(String.valueOf(t.getOperator()), t.getCount());
        }
        assertEquals(3, closing.getByMethod().size());
        assertEquals(0, new BigDecimal("3000").compareTo(byOperator.get("ORANGE_MONEY")));
        assertEquals(2L, countByOperator.get("ORANGE_MONEY"));
        assertEquals(0, new BigDecimal("500").compareTo(byOperator.get("MOOV_MONEY")));
        assertEquals(0, new BigDecimal("700").compareTo(byOperator.get("null")));
        assertEquals("ORANGE_MONEY", closing.getEntries().get(0).getOperator());
        assertNull(closing.getEntries().get(3).getOperator());
    }

    /** Billing-money plan PR 8 (QA D1900): a refund handed back is money OUT of the till of the day it was paid. */
    @Test
    void cashClosing_countsARefundPaidOutThatDayAsMoneyOut_D1900() {
        UUID cashier = UUID.randomUUID();
        when(roleValidator.getCurrentUserId()).thenReturn(cashier);
        when(roleValidator.requireActiveHospitalId()).thenReturn(HOSPITAL_ID);
        LocalDate day = LocalDate.of(2026, 11, 17);
        PaymentTransaction cash = PaymentTransaction.builder().amount(new BigDecimal("2000"))
            .paymentMethod(PaymentMethod.CASH).status(PaymentStatus.CONFIRMED).build();
        cash.setCreatedAt(day.atTime(9, 0));
        when(paymentTransactionRepository.findReceivedByCashier(cashier, HOSPITAL_ID, day.atStartOfDay(),
            day.plusDays(1).atStartOfDay())).thenReturn(List.of(cash));
        com.example.hms.model.InvoiceRefund refund = com.example.hms.model.InvoiceRefund.builder()
            .amount(new BigDecimal("500")).method(PaymentMethod.CASH)
            .status(com.example.hms.enums.InvoiceRefundStatus.PAID).paidBy(cashier).paidAt(day.atTime(15, 0)).build();
        refund.setId(UUID.randomUUID());
        when(invoiceRefundRepository.findPaidByCashier(cashier, HOSPITAL_ID, day.atStartOfDay(),
            day.plusDays(1).atStartOfDay())).thenReturn(List.of(refund));

        com.example.hms.payload.dto.CashClosingDTO closing = billingInvoiceService.cashClosing(day, Locale.FRENCH);

        assertEquals(0, new BigDecimal("2000").compareTo(closing.getReceivedAmount()));
        assertEquals(1L, closing.getRefundedCount());
        assertEquals(0, new BigDecimal("500").compareTo(closing.getRefundedAmount()));
        assertEquals(0, new BigDecimal("1500").compareTo(closing.getNetAmount()));
        assertEquals(List.of("IN", "OUT"), closing.getEntries().stream()
            .map(com.example.hms.payload.dto.CashClosingDTO.Entry::getDirection).toList());
        assertEquals(List.of("IN", "OUT"), closing.getByMethod().stream()
            .map(com.example.hms.payload.dto.CashClosingDTO.MethodTotal::getDirection).toList());
    }

    /** QA D1902: the refusal to cancel a paid invoice no longer sends the clerk back to a draft. */
    @Test
    void cancellingAPaidInvoiceGivesTheStepsThatWork_D1902() {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        for (Locale locale : List.of(Locale.FRENCH, Locale.ENGLISH, Locale.forLanguageTag("es"))) {
            LocaleContextHolder.setLocale(locale);
            BillingInvoice invoice = existingInvoice(InvoiceStatus.PAID, "500");
            BillingInvoiceRequestDTO request = BillingInvoiceRequestDTO.builder()
                .invoiceDate(invoice.getInvoiceDate()).dueDate(invoice.getDueDate())
                .status(InvoiceStatus.CANCELLED).cancelReason("Erreur").build();
            UUID invoiceId = invoice.getId();

            BusinessException refused = assertThrows(BusinessException.class,
                () -> billingInvoiceService.updateInvoice(invoiceId, request, locale));

            assertEquals("billing.invoice.statusLockedByPayments", refused.getMessageKey());
            String text = refused.getMessage().toLowerCase(Locale.ROOT);
            org.assertj.core.api.Assertions.assertThat(text)
                .as(locale + ": " + text)
                .doesNotContain("brouillon").doesNotContain("draft").doesNotContain("borrador");
        }
    }

    @Test
    void summarize_withNoRow_isAllZeros_D209() {
        when(invoiceRepository.summarize(any(), any())).thenReturn(List.of());

        com.example.hms.payload.dto.BillingSummaryDTO sum = billingInvoiceService.summarize(Locale.ENGLISH);

        assertEquals(0L, sum.getTotal());
        assertEquals(0L, sum.getOverdue());
        assertEquals(0, BigDecimal.ZERO.compareTo(sum.getBalance()));
    }

    @Test
    void summarize_withNullAggregates_isAllZeros_D209() {
        List<Object[]> rows = new java.util.ArrayList<>();
        rows.add(new Object[6]);
        when(invoiceRepository.summarize(any(), any())).thenReturn(rows);

        com.example.hms.payload.dto.BillingSummaryDTO sum = billingInvoiceService.summarize(Locale.ENGLISH);

        assertEquals(0L, sum.getPaid());
        assertEquals(0, BigDecimal.ZERO.compareTo(sum.getTotalRevenue()));
    }

    @Test
    void recompute_aVisitInvoiceIssuedAtZeroAndPricedLater_takesOverTheCopay_D210() {
        BillingInvoice visit = existingInvoice(InvoiceStatus.SENT, "0");
        visit.setTotalAmount(BigDecimal.ZERO);
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setId(UUID.randomUUID());
        visit.setEncounter(encounter);
        BillingInvoice copay = BillingInvoice.builder().patient(visit.getPatient()).encounter(encounter)
            .totalAmount(new BigDecimal("2500")).amountPaid(new BigDecimal("2500"))
            .status(InvoiceStatus.PAID).checkInCopay(true).build();
        copay.setId(UUID.randomUUID());
        when(invoiceRepository.sumItemsByInvoiceId(visit.getId())).thenReturn(new BigDecimal("7450"));
        when(invoiceRepository.findByEncounter_IdAndCheckInCopayTrueAndStatus(encounter.getId(), InvoiceStatus.PAID))
            .thenReturn(List.of(copay));
        when(invoiceRepository.findLockedById(copay.getId())).thenReturn(Optional.of(copay));
        when(paymentTransactionRepository.findByInvoice_IdOrderByCreatedAtAsc(copay.getId())).thenReturn(List.of());

        billingInvoiceService.recomputeAndPersistTotals(visit.getId());

        assertEquals(0, new BigDecimal("2500").compareTo(visit.getAmountPaid()));
        assertEquals(InvoiceStatus.PARTIALLY_PAID, visit.getStatus());
        assertEquals(InvoiceStatus.CANCELLED, copay.getStatus());
    }

    /** A visit invoice of 7 450 and its paid 2 500 check-in copay on one encounter (QA D272). */
    private BillingInvoice[] visitAndCopay(InvoiceStatus visitStatus, BigDecimal visitPaid) {
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setId(UUID.randomUUID());
        BillingInvoice visit = BillingInvoice.builder().patient(patient).encounter(encounter)
            .totalAmount(new BigDecimal("7450")).amountPaid(visitPaid).status(visitStatus).build();
        visit.setId(UUID.randomUUID());
        BillingInvoice copay = BillingInvoice.builder().patient(patient).encounter(encounter)
            .totalAmount(new BigDecimal("2500")).amountPaid(new BigDecimal("2500"))
            .status(InvoiceStatus.PAID).checkInCopay(true).build();
        copay.setId(UUID.randomUUID());
        when(invoiceRepository.findById(visit.getId())).thenReturn(Optional.of(visit));
        when(invoiceRepository.findById(copay.getId())).thenReturn(Optional.of(copay));
        when(invoiceRepository.findByEncounter_IdAndCheckInCopayTrueAndStatus(encounter.getId(), InvoiceStatus.PAID))
            .thenReturn(List.of(copay));
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
        return new BillingInvoice[] {visit, copay};
    }

    @Test
    void recordStaffPayment_theCopayPaidAfterTheInvoiceWasIssuedIsNotChargedAgain_D272() {
        BillingInvoice[] pair = visitAndCopay(InvoiceStatus.SENT, BigDecimal.ZERO);
        BillingInvoice visit = pair[0];
        com.example.hms.payload.dto.StaffPaymentRequestDTO full =
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("7450"), "cash", null, null);

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.recordStaffPayment(visit.getId(), full, UUID.randomUUID(), Locale.ENGLISH));

        assertEquals("billing.payment.exceedsBalance", refused.getMessageKey());
    }

    @Test
    void recordStaffPayment_takesTheCopayThenTheBalanceSettlesTheVisit_D272() {
        BillingInvoice[] pair = visitAndCopay(InvoiceStatus.SENT, BigDecimal.ZERO);
        BillingInvoice visit = pair[0];
        BillingInvoice copay = pair[1];

        billingInvoiceService.recordStaffPayment(visit.getId(),
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("4950"), "cash", null, null),
            UUID.randomUUID(), Locale.ENGLISH);

        assertEquals(InvoiceStatus.PAID, visit.getStatus());
        assertEquals(0, new BigDecimal("7450").compareTo(visit.getAmountPaid()));
        assertEquals(InvoiceStatus.CANCELLED, copay.getStatus());
    }

    @Test
    void creditCheckInCopays_aPartPaidVisitInvoiceStillTakesTheCopay_D272() {
        BillingInvoice[] pair = visitAndCopay(InvoiceStatus.PARTIALLY_PAID, new BigDecimal("1000"));

        billingInvoiceService.creditCheckInCopays(pair[0].getId());

        assertEquals(0, new BigDecimal("3500").compareTo(pair[0].getAmountPaid()));
        assertEquals(InvoiceStatus.CANCELLED, pair[1].getStatus());
    }

    @Test
    void createInvoice_legacyKeyTakesThePatientId_D269() {
        pinnedHospital();
        Patient patient = registeredPatient();

        BillingInvoiceResponseDTO response = billingInvoiceService.createInvoice(BillingInvoiceRequestDTO.builder()
            .patientEmail(patient.getId().toString()).build(), Locale.ENGLISH);

        assertEquals(patient.getId().toString(), response.getPatientId());
        verify(patientRepository, never()).findByUsernameOrEmail(any());
    }

    @Test
    void createInvoice_legacyKeyTakesTheMrnAtThisHospital_D269() {
        pinnedHospital();
        Patient patient = registeredPatient();
        com.example.hms.model.PatientHospitalRegistration registration =
            new com.example.hms.model.PatientHospitalRegistration();
        registration.setPatient(patient);
        registration.setMrn("MRN-A5");
        when(registrationRepository.findActiveByHospitalIdAndIdentifier(HOSPITAL_ID, "mrn-a5"))
            .thenReturn(List.of(registration));

        BillingInvoiceResponseDTO response = billingInvoiceService.createInvoice(BillingInvoiceRequestDTO.builder()
            .patientEmail(" mrn-a5 ").build(), Locale.ENGLISH);

        assertEquals(patient.getId().toString(), response.getPatientId());
    }

    // ---- QA D529: a second invoice for a stay already invoiced ----

    @Test
    void createInvoice_aSecondInvoiceForAPaidStayIsRefusedWithTheExistingNumber_D529() {
        // QA D529: BILLING_A POSTed /billing-invoices for the stay's encounter
        // code when the stay's invoice was already PAID; a second invoice was
        // created with no warning.
        pinnedHospital();
        Patient a2 = registeredPatient();
        com.example.hms.model.Encounter stay = visitOf(a2, "ENC-STAY-1");
        BillingInvoice paid = new BillingInvoice();
        paid.setId(UUID.randomUUID());
        paid.setInvoiceNumber("RHA-2026-000012");
        paid.setStatus(com.example.hms.enums.InvoiceStatus.PAID);
        when(invoiceRepository.findByEncounter_IdAndStatusNot(stay.getId(), com.example.hms.enums.InvoiceStatus.CANCELLED))
            .thenReturn(List.of(paid));
        BillingInvoiceRequestDTO request = requestFor(a2).encounterReference("ENC-STAY-1")
            .clientRequestId(UUID.randomUUID()).build();

        // QA D1090: resolved with the real bundles, so the status argument is visible in the sentence.
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(Locale.ENGLISH);
        try {
            com.example.hms.exception.ConflictException refused = assertThrows(
                com.example.hms.exception.ConflictException.class,
                () -> billingInvoiceService.createInvoice(request, Locale.ENGLISH));
            assertTrue(refused.getMessage().contains("RHA-2026-000012"), refused.getMessage());
            // The existing invoice's status is named as people read it ("Paid"), never the code "PAID".
            assertFalse(refused.getMessage().contains("PAID"), refused.getMessage());
            assertTrue(refused.getMessage().contains("(status Paid)"), refused.getMessage());
        } finally {
            com.example.hms.utility.MessageUtil.setMessageSource(null);
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
        verify(invoiceRepository, never()).saveAndFlush(any());
    }

    @Test
    void createInvoice_aConfirmedSupplementaryInvoiceIsCreated_D529() {
        pinnedHospital();
        Patient a2 = registeredPatient();
        com.example.hms.model.Encounter stay = visitOf(a2, "ENC-STAY-2");
        BillingInvoice paid = new BillingInvoice();
        paid.setInvoiceNumber("RHA-2026-000013");
        paid.setStatus(com.example.hms.enums.InvoiceStatus.PAID);
        org.mockito.Mockito.lenient().when(invoiceRepository.findByEncounter_IdAndStatusNot(
                stay.getId(), com.example.hms.enums.InvoiceStatus.CANCELLED))
            .thenReturn(List.of(paid));

        billingInvoiceService.createInvoice(requestFor(a2).encounterReference("ENC-STAY-2")
            .supplementary(true).build(), Locale.ENGLISH);

        verify(invoiceRepository).saveAndFlush(any(BillingInvoice.class));
    }

    // =========================================================================
    // QA D974: discount, waiver and credit note, each with a reason
    // =========================================================================

    private com.example.hms.repository.InvoiceAdjustmentRepository adjustments() {
        com.example.hms.repository.InvoiceAdjustmentRepository repo =
            mock(com.example.hms.repository.InvoiceAdjustmentRepository.class);
        when(repo.sumByInvoiceItemId(any())).thenReturn(BigDecimal.ZERO);
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        billingInvoiceService.setAdjustmentRepository(repo);
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
        return repo;
    }

    private BillingInvoice issued(String total, String paid) {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        invoice.setTotalAmount(new BigDecimal(total));
        invoice.setAmountPaid(new BigDecimal(paid));
        invoice.setStatus(new BigDecimal(paid).signum() > 0 ? InvoiceStatus.PARTIALLY_PAID : InvoiceStatus.SENT);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        return invoice;
    }

    private static com.example.hms.payload.dto.InvoiceAdjustmentRequestDTO adjustment(
            com.example.hms.enums.InvoiceAdjustmentType type, String amount, String reason, UUID line) {
        return com.example.hms.payload.dto.InvoiceAdjustmentRequestDTO.builder()
            .type(type).amount(amount != null ? new BigDecimal(amount) : null).reason(reason).invoiceItemId(line)
            .build();
    }

    @Test
    void createInvoice_withoutVisitCode_neverGuessesTheVisit_D936() {
        pinnedHospital();
        Patient patient = registeredPatient();

        BillingInvoiceResponseDTO invoice = billingInvoiceService.createInvoice(
            requestFor(patient).totalAmount(new BigDecimal("3000")).status(InvoiceStatus.SENT).build(), Locale.FRENCH);

        // The form proposes the visit of an open copay; the server links only the visit the clerk sends.
        assertNull(invoice.getEncounterCode());
    }

    @Test
    void addAdjustment_aCreditNoteCannotExceedWhatTheInvoiceStillOwes_D974() {
        adjustments();
        BillingInvoice invoice = issued("2000", "0");
        com.example.hms.model.InvoiceItem line = new com.example.hms.model.InvoiceItem();
        line.setId(UUID.randomUUID());
        line.setBillingInvoice(invoice);
        line.setTotalPrice(new BigDecimal("10000"));
        when(invoiceItemRepository.findById(line.getId())).thenReturn(Optional.of(line));

        com.example.hms.exception.BusinessException refused = assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.addAdjustment(invoice.getId(),
                adjustment(com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE, "5000", "Erreur", line.getId()),
                UUID.randomUUID(), Locale.FRENCH));
        assertEquals("billing.adjustment.moreThanTotal", refused.getMessageKey());

        // Left empty, a credit note never silently credits less than the line: it says how much it can.
        com.example.hms.exception.BusinessException capped = assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.addAdjustment(invoice.getId(),
                adjustment(com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE, null, "Erreur", line.getId()),
                UUID.randomUUID(), Locale.FRENCH));
        // QA D1417: no payment on this invoice, so the refusal names the discount, not a payment to reverse.
        assertEquals("billing.adjustment.creditBeyondDiscount", capped.getMessageKey());
    }

    @Test
    void addAdjustment_anEmptyCreditNoteAfterADiscountNamesTheDiscountNotAPayment_D1417() {
        adjustments();
        BillingInvoice invoice = issued("2500", "0");
        com.example.hms.model.InvoiceItem line = new com.example.hms.model.InvoiceItem();
        line.setId(UUID.randomUUID());
        line.setBillingInvoice(invoice);
        line.setTotalPrice(new BigDecimal("3000"));
        when(invoiceItemRepository.findById(line.getId())).thenReturn(Optional.of(line));

        com.example.hms.exception.BusinessException refused = assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.addAdjustment(invoice.getId(),
                adjustment(com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE, null, "Erreur", line.getId()),
                UUID.randomUUID(), Locale.FRENCH));
        assertEquals("billing.adjustment.creditBeyondDiscount", refused.getMessageKey());
        assertEquals(0, new BigDecimal("2500").compareTo(invoice.getTotalAmount()));
    }

    @Test
    void anInvoiceAWaiverSettledCanStillBeCancelled_D974() {
        // Settled by a waiver: PAID, no money received. A mistyped waiver is undone by cancelling.
        InvoiceStatus next = org.springframework.test.util.ReflectionTestUtils.invokeMethod(BillingInvoiceServiceImpl.class,
            "requestedStatusOnUpdate", InvoiceStatus.PAID, InvoiceStatus.CANCELLED, false);
        assertEquals(InvoiceStatus.CANCELLED, next);
        // Only cancelled: a waived invoice never goes back to "sent" at 0.
        assertThrows(com.example.hms.exception.BusinessException.class,
            () -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(BillingInvoiceServiceImpl.class,
                "requestedStatusOnUpdate", InvoiceStatus.PAID, InvoiceStatus.SENT, false));
        assertThrows(com.example.hms.exception.BusinessException.class,
            () -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(BillingInvoiceServiceImpl.class,
                "requestedStatusOnUpdate", InvoiceStatus.PAID, InvoiceStatus.CANCELLED, true));
    }

    @Test
    void addAdjustment_aFullyCreditedLineSaysSo_D974() {
        com.example.hms.repository.InvoiceAdjustmentRepository repo = adjustments();
        BillingInvoice invoice = issued("6000", "0");
        com.example.hms.model.InvoiceItem line = new com.example.hms.model.InvoiceItem();
        line.setId(UUID.randomUUID());
        line.setBillingInvoice(invoice);
        line.setTotalPrice(new BigDecimal("3000"));
        when(invoiceItemRepository.findById(line.getId())).thenReturn(Optional.of(line));
        when(repo.sumByInvoiceItemId(line.getId())).thenReturn(new BigDecimal("3000"));

        com.example.hms.exception.BusinessException refused = assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.addAdjustment(invoice.getId(),
                adjustment(com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE, null, "Erreur", line.getId()),
                UUID.randomUUID(), Locale.FRENCH));
        assertEquals("billing.adjustment.lineFullyCredited", refused.getMessageKey());
    }

    @Test
    void addAdjustment_anEmptyCreditNoteStaysWithinWhatIsStillOwed_D974() {
        adjustments();
        BillingInvoice invoice = issued("10000", "6000");
        com.example.hms.model.InvoiceItem line = new com.example.hms.model.InvoiceItem();
        line.setId(UUID.randomUUID());
        line.setBillingInvoice(invoice);
        line.setTotalPrice(new BigDecimal("8000"));
        when(invoiceItemRepository.findById(line.getId())).thenReturn(Optional.of(line));

        // The whole line cannot be credited without reversing a payment: the refusal says how much can.
        com.example.hms.exception.BusinessException refused = assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.addAdjustment(invoice.getId(),
                adjustment(com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE, null, "NFS non faite", line.getId()),
                UUID.randomUUID(), Locale.FRENCH));
        assertEquals("billing.adjustment.creditBeyondUnpaid", refused.getMessageKey());
        assertEquals(0, new BigDecimal("10000").compareTo(invoice.getTotalAmount()));
    }

    @Test
    void addAdjustment_aCreditNoteCarriesTheNextNumberOfItsSeries_aDiscountCarriesNone() {
        com.example.hms.repository.InvoiceAdjustmentRepository repo = adjustments();
        CreditNoteNumberAllocator allocator = org.mockito.Mockito.mock(CreditNoteNumberAllocator.class);
        billingInvoiceService.setCreditNoteNumberAllocator(allocator);
        BillingInvoice invoice = issued("10000", "0");
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        invoice.setHospital(hospital);
        when(allocator.next(org.mockito.ArgumentMatchers.eq(invoice.getHospital()), any()))
            .thenReturn("HOP-AV-2026-000007");
        com.example.hms.model.InvoiceItem line = new com.example.hms.model.InvoiceItem();
        line.setId(UUID.randomUUID());
        line.setBillingInvoice(invoice);
        line.setTotalPrice(new BigDecimal("3000"));
        when(invoiceItemRepository.findById(line.getId())).thenReturn(Optional.of(line));

        billingInvoiceService.addAdjustment(invoice.getId(),
            adjustment(com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE, null, "Acte non réalisé", line.getId()),
            UUID.randomUUID(), Locale.FRENCH);
        billingInvoiceService.addAdjustment(invoice.getId(),
            adjustment(com.example.hms.enums.InvoiceAdjustmentType.DISCOUNT, "1000", "Remise", null),
            UUID.randomUUID(), Locale.FRENCH);

        org.mockito.ArgumentCaptor<com.example.hms.model.InvoiceAdjustment> saved =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.model.InvoiceAdjustment.class);
        org.mockito.Mockito.verify(repo, org.mockito.Mockito.times(2)).save(saved.capture());
        assertEquals("HOP-AV-2026-000007", saved.getAllValues().get(0).getCreditNoteNumber());
        assertEquals(null, saved.getAllValues().get(1).getCreditNoteNumber());
        // One number for one credit note: the discount took none from the series.
        org.mockito.Mockito.verify(allocator, org.mockito.Mockito.times(1)).next(any(), any());
    }

    @Test
    void addAdjustment_aLowerTotalTakesTheVisitsCopay_D936() {
        adjustments();
        BillingInvoice invoice = issued("10000", "0");
        com.example.hms.model.Encounter visit = new com.example.hms.model.Encounter();
        visit.setId(UUID.randomUUID());
        invoice.setEncounter(visit);

        billingInvoiceService.addAdjustment(invoice.getId(),
            adjustment(com.example.hms.enums.InvoiceAdjustmentType.DISCOUNT, "4000", "Remise", null),
            UUID.randomUUID(), Locale.FRENCH);

        verify(invoiceRepository).findByEncounter_IdAndCheckInCopayTrueAndStatus(visit.getId(), InvoiceStatus.PAID);
    }

    /** A SENT 20 000 visit invoice, nothing paid, its 5 000 check-in copay still standing (PAID). */
    private BillingInvoice[] adjustableVisitWithCopay() {
        adjustments();
        BillingInvoice invoice = issued("20000", "0");
        com.example.hms.model.Encounter visit = new com.example.hms.model.Encounter();
        visit.setId(UUID.randomUUID());
        invoice.setEncounter(visit);
        BillingInvoice copay = BillingInvoice.builder().patient(invoice.getPatient()).encounter(visit)
            .totalAmount(new BigDecimal("5000")).amountPaid(new BigDecimal("5000"))
            .status(InvoiceStatus.PAID).checkInCopay(true).build();
        copay.setId(UUID.randomUUID());
        when(invoiceRepository.findByEncounter_IdAndCheckInCopayTrueAndStatus(visit.getId(), InvoiceStatus.PAID))
            .thenReturn(List.of(copay));
        when(invoiceRepository.findLockedById(copay.getId())).thenReturn(Optional.of(copay));
        when(paymentTransactionRepository.findByInvoice_IdOrderByCreatedAtAsc(copay.getId())).thenReturn(List.of());
        return new BillingInvoice[] {invoice, copay};
    }

    @Test
    void addAdjustment_creditsTheVisitsCopayWhenItFits_D936() {
        BillingInvoice[] pair = adjustableVisitWithCopay();

        billingInvoiceService.addAdjustment(pair[0].getId(),
            adjustment(com.example.hms.enums.InvoiceAdjustmentType.DISCOUNT, "2000", "Remise", null),
            UUID.randomUUID(), Locale.FRENCH);

        assertEquals(0, new BigDecimal("5000").compareTo(pair[0].getAmountPaid()));
        assertEquals(InvoiceStatus.CANCELLED, pair[1].getStatus());
    }

    @Test
    void addAdjustment_neverCreditsTheCopayOverADeclaredPayment_D724() {
        // 18 000 left after the discount; 15 000 declared by mobile money and not yet confirmed:
        // moving the 5 000 copay would leave 13 000, and the declaration could never be confirmed.
        BillingInvoice[] pair = adjustableVisitWithCopay();
        when(paymentTransactionRepository.sumAmountByInvoiceAndStatus(pair[0].getId(), com.example.hms.enums.PaymentStatus.PENDING))
            .thenReturn(new BigDecimal("15000"));

        billingInvoiceService.addAdjustment(pair[0].getId(),
            adjustment(com.example.hms.enums.InvoiceAdjustmentType.DISCOUNT, "2000", "Remise", null),
            UUID.randomUUID(), Locale.FRENCH);

        assertEquals(0, BigDecimal.ZERO.compareTo(pair[0].getAmountPaid()));
        assertEquals(InvoiceStatus.PAID, pair[1].getStatus());
        assertEquals(0, new BigDecimal("18000").compareTo(pair[0].getTotalAmount()));
    }

    @Test
    void theCopayIsReReadUnderItsLock_aCopayAnotherInvoiceTookMeanwhileIsNotCreditedTwice_D936() {
        BillingInvoice[] pair = adjustableVisitWithCopay();
        jakarta.persistence.EntityManager em = mock(jakarta.persistence.EntityManager.class);
        // While this request waited for the lock, another invoice took the copay and committed.
        org.mockito.Mockito.doAnswer(inv -> {
            BillingInvoice c = inv.getArgument(0);
            c.setStatus(InvoiceStatus.CANCELLED);
            c.setAmountPaid(BigDecimal.ZERO);
            return null;
        }).when(em).refresh(pair[1]);
        billingInvoiceService.setEntityManager(em);

        billingInvoiceService.addAdjustment(pair[0].getId(),
            adjustment(com.example.hms.enums.InvoiceAdjustmentType.DISCOUNT, "2000", "Remise", null),
            UUID.randomUUID(), Locale.FRENCH);

        verify(em).refresh(pair[1]);
        assertEquals(0, BigDecimal.ZERO.compareTo(pair[0].getAmountPaid()));
    }

    @Test
    void addAdjustment_aLineDiscountWithoutAnAmountIsRefusedNot500_D974() {
        adjustments();
        BillingInvoice invoice = issued("6000", "0");
        com.example.hms.model.InvoiceItem line = new com.example.hms.model.InvoiceItem();
        line.setId(UUID.randomUUID());
        line.setBillingInvoice(invoice);
        line.setTotalPrice(new BigDecimal("3000"));
        when(invoiceItemRepository.findById(line.getId())).thenReturn(Optional.of(line));

        com.example.hms.exception.BusinessException refused = assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.addAdjustment(invoice.getId(),
                adjustment(com.example.hms.enums.InvoiceAdjustmentType.DISCOUNT, null, "Remise", line.getId()),
                UUID.randomUUID(), Locale.FRENCH));
        assertEquals("billing.adjustment.amountPositive", refused.getMessageKey());
    }

    @Test
    void addAdjustment_aDiscountOnALineIsHeldAgainstThatLine_D974() {
        com.example.hms.repository.InvoiceAdjustmentRepository repo = adjustments();
        BillingInvoice invoice = issued("6000", "0");
        com.example.hms.model.InvoiceItem line = new com.example.hms.model.InvoiceItem();
        line.setId(UUID.randomUUID());
        line.setBillingInvoice(invoice);
        line.setTotalPrice(new BigDecimal("3000"));
        when(invoiceItemRepository.findById(line.getId())).thenReturn(Optional.of(line));

        billingInvoiceService.addAdjustment(invoice.getId(),
            adjustment(com.example.hms.enums.InvoiceAdjustmentType.DISCOUNT, "1000", "Remise", line.getId()),
            UUID.randomUUID(), Locale.FRENCH);

        ArgumentCaptor<com.example.hms.model.InvoiceAdjustment> row =
            ArgumentCaptor.forClass(com.example.hms.model.InvoiceAdjustment.class);
        verify(repo).save(row.capture());
        assertEquals(line, row.getValue().getInvoiceItem());
    }

    @Test
    void addAdjustment_aWaiverLowersWhatIsOwedAndKeepsItsReason_D974() {
        com.example.hms.repository.InvoiceAdjustmentRepository repo = adjustments();
        BillingInvoice invoice = issued("4725", "0");

        BillingInvoiceResponseDTO after = billingInvoiceService.addAdjustment(invoice.getId(),
            adjustment(com.example.hms.enums.InvoiceAdjustmentType.WAIVER, "4725", "Gratuité : patient indigent", null),
            UUID.randomUUID(), Locale.FRENCH);

        assertEquals(0, BigDecimal.ZERO.compareTo(after.getTotalAmount()));
        assertEquals(InvoiceStatus.PAID, invoice.getStatus());
        ArgumentCaptor<com.example.hms.model.InvoiceAdjustment> row =
            ArgumentCaptor.forClass(com.example.hms.model.InvoiceAdjustment.class);
        verify(repo).save(row.capture());
        assertEquals("Gratuité : patient indigent", row.getValue().getReason());
        assertEquals(com.example.hms.enums.InvoiceAdjustmentType.WAIVER, row.getValue().getType());
    }

    @Test
    void addAdjustment_aCreditNoteReversesTheLineNotDone_D974() {
        adjustments();
        BillingInvoice invoice = issued("8225", "3500");
        com.example.hms.model.InvoiceItem nfs = new com.example.hms.model.InvoiceItem();
        nfs.setId(UUID.randomUUID());
        nfs.setBillingInvoice(invoice);
        nfs.setTotalPrice(new BigDecimal("4725"));
        when(invoiceItemRepository.findById(nfs.getId())).thenReturn(Optional.of(nfs));

        billingInvoiceService.addAdjustment(invoice.getId(),
            adjustment(com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE, null, "NFS non réalisée", nfs.getId()),
            UUID.randomUUID(), Locale.FRENCH);

        assertEquals(0, new BigDecimal("3500").compareTo(invoice.getTotalAmount()));
        assertEquals(InvoiceStatus.PAID, invoice.getStatus());
    }

    @Test
    void addAdjustment_refusesWithoutAReasonOrBelowWhatWasPaid_D974() {
        com.example.hms.repository.InvoiceAdjustmentRepository repo = adjustments();
        BillingInvoice invoice = issued("4000", "3000");

        com.example.hms.exception.BusinessException noReason = assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.addAdjustment(invoice.getId(),
                adjustment(com.example.hms.enums.InvoiceAdjustmentType.DISCOUNT, "500", "  ", null),
                UUID.randomUUID(), Locale.FRENCH));
        assertEquals("billing.adjustment.reasonRequired", noReason.getMessageKey());

        com.example.hms.exception.BusinessException belowPaid = assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.addAdjustment(invoice.getId(),
                adjustment(com.example.hms.enums.InvoiceAdjustmentType.DISCOUNT, "1500", "Remise", null),
                UUID.randomUUID(), Locale.FRENCH));
        assertEquals("billing.adjustment.belowPaid", belowPaid.getMessageKey());
        verify(repo, never()).save(any());
    }

    @Test
    void addAdjustment_aCreditNoteNeedsALineOfThisInvoiceAndNoMoreThanIsLeft_D974() {
        com.example.hms.repository.InvoiceAdjustmentRepository repo = adjustments();
        BillingInvoice invoice = issued("6000", "0");
        com.example.hms.model.InvoiceItem line = new com.example.hms.model.InvoiceItem();
        line.setId(UUID.randomUUID());
        line.setBillingInvoice(invoice);
        line.setTotalPrice(new BigDecimal("3000"));
        when(invoiceItemRepository.findById(line.getId())).thenReturn(Optional.of(line));
        when(repo.sumByInvoiceItemId(line.getId())).thenReturn(new BigDecimal("2000"));

        com.example.hms.exception.BusinessException tooMuch = assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.addAdjustment(invoice.getId(),
                adjustment(com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE, "1500", "Erreur", line.getId()),
                UUID.randomUUID(), Locale.FRENCH));
        assertEquals("billing.adjustment.moreThanLine", tooMuch.getMessageKey());

        BillingInvoice other = issued("1000", "0");
        when(invoiceItemRepository.findById(line.getId())).thenReturn(Optional.of(line));
        com.example.hms.exception.BusinessException foreign = assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.addAdjustment(other.getId(),
                adjustment(com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE, null, "Erreur", line.getId()),
                UUID.randomUUID(), Locale.FRENCH));
        assertEquals("billing.adjustment.lineNotOnInvoice", foreign.getMessageKey());
    }

    private com.example.hms.model.InvoiceAdjustment liveWaiver(com.example.hms.repository.InvoiceAdjustmentRepository repo,
                                                           BillingInvoice invoice, String amount) {
        com.example.hms.model.InvoiceAdjustment waiver = com.example.hms.model.InvoiceAdjustment.builder()
            .invoice(invoice).type(com.example.hms.enums.InvoiceAdjustmentType.WAIVER)
            .amount(new BigDecimal(amount)).reason("Gratuité").build();
        waiver.setId(UUID.randomUUID());
        when(repo.findById(waiver.getId())).thenReturn(Optional.of(waiver));
        return waiver;
    }

    @Test
    void reverseAdjustment_undoesAMistakenWaiverAndKeepsTheFoldedCopay_D1105() {
        // QA D1105: visit invoice 4 000, the 1 500 check-in copay folded in, a
        // waiver of the 2 500 left settled it. Undoing the waiver must not
        // reverse the copay the patient really paid.
        com.example.hms.repository.InvoiceAdjustmentRepository repo = adjustments();
        BillingInvoice invoice = issued("1500", "1500");
        invoice.setStatus(InvoiceStatus.PAID);
        com.example.hms.model.InvoiceAdjustment waiver = liveWaiver(repo, invoice, "2500");
        UUID staff = UUID.randomUUID();

        BillingInvoiceResponseDTO after = billingInvoiceService.reverseAdjustment(invoice.getId(), waiver.getId(),
            "Exonération appliquée par erreur", staff, Locale.FRENCH);

        assertEquals(0, new BigDecimal("4000").compareTo(after.getTotalAmount()));
        assertEquals(InvoiceStatus.PARTIALLY_PAID, invoice.getStatus());
        assertEquals(0, new BigDecimal("1500").compareTo(invoice.getAmountPaid()));
        assertNotNull(waiver.getReversedAt());
        assertEquals(staff, waiver.getReversedBy());
        assertEquals("Exonération appliquée par erreur", waiver.getReversalReason());
        verify(paymentTransactionRepository, never()).transitionStatus(any(), any(), any(), any());
        verify(paymentTransactionRepository, never()).save(any());
    }

    @Test
    void reverseAdjustment_ofAWaiverOnAnUnpaidInvoiceReopensIt_D1105() {
        com.example.hms.repository.InvoiceAdjustmentRepository repo = adjustments();
        BillingInvoice invoice = issued("0", "0");
        invoice.setStatus(InvoiceStatus.PAID);
        com.example.hms.model.InvoiceAdjustment waiver = liveWaiver(repo, invoice, "4725");

        billingInvoiceService.reverseAdjustment(invoice.getId(), waiver.getId(), "Erreur", UUID.randomUUID(),
            Locale.FRENCH);

        assertEquals(InvoiceStatus.SENT, invoice.getStatus());
        assertEquals(0, new BigDecimal("4725").compareTo(invoice.getTotalAmount()));
    }

    @Test
    void reverseAdjustment_needsAReasonALiveRowAndAStandingInvoice_D1105() {
        com.example.hms.repository.InvoiceAdjustmentRepository repo = adjustments();
        BillingInvoice invoice = issued("1500", "1500");
        invoice.setStatus(InvoiceStatus.PAID);
        com.example.hms.model.InvoiceAdjustment waiver = liveWaiver(repo, invoice, "2500");
        UUID invoiceId = invoice.getId();
        UUID waiverId = waiver.getId();
        UUID staff = UUID.randomUUID();

        for (String blank : new String[] {null, "", "   "}) {
            com.example.hms.exception.BusinessException noReason = assertThrows(
                com.example.hms.exception.BusinessException.class,
                () -> billingInvoiceService.reverseAdjustment(invoiceId, waiverId, blank, staff, Locale.FRENCH));
            assertEquals("billing.adjustment.reversalReasonRequired", noReason.getMessageKey());
        }
        com.example.hms.exception.BusinessException tooLong = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.reverseAdjustment(invoiceId, waiverId, "x".repeat(501), staff, Locale.FRENCH));
        assertEquals("billing.adjustment.reversalReasonTooLong", tooLong.getMessageKey());

        waiver.setReversedAt(java.time.LocalDateTime.now());
        com.example.hms.exception.BusinessException twice = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.reverseAdjustment(invoiceId, waiverId, "Erreur", staff, Locale.FRENCH));
        assertEquals("billing.adjustment.alreadyReversed", twice.getMessageKey());

        waiver.setReversedAt(null);
        invoice.setStatus(InvoiceStatus.CANCELLED);
        com.example.hms.exception.BusinessException cancelled = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.reverseAdjustment(invoiceId, waiverId, "Erreur", staff, Locale.FRENCH));
        assertEquals("billing.adjustment.notReversible", cancelled.getMessageKey());

        BillingInvoice other = issued("1000", "0");
        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> billingInvoiceService.reverseAdjustment(other.getId(), waiverId, "Erreur", staff, Locale.FRENCH));
        assertEquals(0, new BigDecimal("1500").compareTo(invoice.getTotalAmount()));
        verify(repo, never()).save(any());
    }

    @Test
    void rejectPayment_needsAReason_D1069() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        var pending = ledgerRow(invoice, "10.00", com.example.hms.enums.PaymentStatus.PENDING);
        UUID invoiceId = invoice.getId();
        UUID pendingId = pending.getId();
        for (String blank : new String[] {null, "", "  "}) {
            com.example.hms.exception.BusinessException refused = assertThrows(
                com.example.hms.exception.BusinessException.class,
                () -> billingInvoiceService.rejectPayment(invoiceId, pendingId, blank, UUID.randomUUID(), Locale.ENGLISH));
            assertEquals("billing.payment.reasonRequired", refused.getMessageKey());
        }
        assertEquals(com.example.hms.enums.PaymentStatus.PENDING, pending.getStatus());
    }

    @Test
    void addAdjustment_aDraftIsEditedNotAdjusted_D974() {
        adjustments();
        BillingInvoice draft = issued("1000", "0");
        draft.setStatus(InvoiceStatus.DRAFT);

        com.example.hms.exception.BusinessException refused = assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.addAdjustment(draft.getId(),
                adjustment(com.example.hms.enums.InvoiceAdjustmentType.DISCOUNT, "100", "Remise", null),
                UUID.randomUUID(), Locale.FRENCH));
        assertEquals("billing.adjustment.notIssued", refused.getMessageKey());
    }

    @Test
    void portalDetail_showsWhatWasWaivedButNotTheClerksReason_D974() {
        com.example.hms.repository.InvoiceAdjustmentRepository repo = adjustments();
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = portalInvoice(patientId, InvoiceStatus.PAID);
        when(repo.findByInvoice_IdAndReversedAtIsNullOrderByCreatedAtAsc(invoice.getId())).thenReturn(List.of(
            com.example.hms.model.InvoiceAdjustment.builder().invoice(invoice)
                .type(com.example.hms.enums.InvoiceAdjustmentType.WAIVER)
                .amount(new BigDecimal("500")).reason("indigent, vu avec l'assistante sociale").build()));
        billingInvoiceService.setInvoiceItemMapper(new com.example.hms.mapper.InvoiceItemMapper());

        com.example.hms.payload.dto.portal.PortalInvoiceDetailDTO detail =
            billingInvoiceService.getPortalInvoiceDetail(invoice.getId(), patientId);

        assertEquals(1, detail.adjustments().size());
        assertEquals("WAIVER", detail.adjustments().get(0).type());
        assertNull(detail.adjustments().get(0).reason());
    }

    @Test
    void addAdjustment_neverUnderAPaymentThePatientDeclared_D974() {
        com.example.hms.repository.InvoiceAdjustmentRepository repo = adjustments();
        BillingInvoice invoice = issued("10000", "0");
        when(paymentTransactionRepository.sumAmountByInvoiceAndStatus(invoice.getId(),
            com.example.hms.enums.PaymentStatus.PENDING)).thenReturn(new BigDecimal("10000"));

        com.example.hms.exception.BusinessException refused = assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.addAdjustment(invoice.getId(),
                adjustment(com.example.hms.enums.InvoiceAdjustmentType.DISCOUNT, "4000", "Remise", null),
                UUID.randomUUID(), Locale.FRENCH));
        assertEquals("billing.adjustment.belowPending", refused.getMessageKey());
        verify(repo, never()).save(any());
    }

    @Test
    void addAdjustment_aPaidInvoiceIsNotAdjusted_D974() {
        adjustments();
        BillingInvoice paid = issued("1000", "1000");
        paid.setStatus(InvoiceStatus.PAID);

        com.example.hms.exception.BusinessException refused = assertThrows(com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.addAdjustment(paid.getId(),
                adjustment(com.example.hms.enums.InvoiceAdjustmentType.DISCOUNT, "100", "Remise", null),
                UUID.randomUUID(), Locale.FRENCH));
        assertEquals("billing.adjustment.paid", refused.getMessageKey());
    }

    @Test
    void portalPdf_carriesTheAdjustmentButNotTheClerksReason_D974() {
        com.example.hms.repository.InvoiceAdjustmentRepository repo = adjustments();
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = portalInvoice(patientId, InvoiceStatus.PAID);
        when(repo.findByInvoice_IdAndReversedAtIsNullOrderByCreatedAtAsc(invoice.getId())).thenReturn(List.of(
            com.example.hms.model.InvoiceAdjustment.builder().invoice(invoice)
                .type(com.example.hms.enums.InvoiceAdjustmentType.WAIVER)
                .amount(new BigDecimal("500")).reason("famille en conflit").build()));
        when(pdfInvoiceService.generateInvoicePdf(any(), any(), any(), any(), any(), any())).thenReturn(new byte[] {1});

        billingInvoiceService.getPortalInvoicePdf(invoice.getId(), patientId, Locale.FRENCH);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<com.example.hms.model.InvoiceAdjustment>> printed = ArgumentCaptor.forClass(List.class);
        verify(pdfInvoiceService).generateInvoicePdf(any(), any(), any(), printed.capture(), any(), any());
        assertEquals(1, printed.getValue().size());
        assertNull(printed.getValue().get(0).getReason());
    }

    @Test
    void portalPdf_keepsTheCreditNoteNumberWhileStrippingTheReason() {
        com.example.hms.repository.InvoiceAdjustmentRepository repo = adjustments();
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = portalInvoice(patientId, InvoiceStatus.PAID);
        when(repo.findByInvoice_IdAndReversedAtIsNullOrderByCreatedAtAsc(invoice.getId())).thenReturn(List.of(
            com.example.hms.model.InvoiceAdjustment.builder().invoice(invoice)
                .type(com.example.hms.enums.InvoiceAdjustmentType.WAIVER)
                .amount(new BigDecimal("500")).reason("motif interne").creditNoteNumber("AV-2026-0007").build()));
        when(pdfInvoiceService.generateInvoicePdf(any(), any(), any(), any(), any(), any())).thenReturn(new byte[] {1});

        billingInvoiceService.getPortalInvoicePdf(invoice.getId(), patientId, Locale.FRENCH);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<com.example.hms.model.InvoiceAdjustment>> printed = ArgumentCaptor.forClass(List.class);
        verify(pdfInvoiceService).generateInvoicePdf(any(), any(), any(), printed.capture(), any(), any());
        assertEquals(1, printed.getValue().size());
        assertEquals("AV-2026-0007", printed.getValue().get(0).getCreditNoteNumber());
        assertNull(printed.getValue().get(0).getReason());
    }

    @Test
    void aCopayAlreadyFoldedIntoTheVisitInvoiceStillCountsAsTheVisitsCopay_D936() {
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setId(UUID.randomUUID());
        BillingInvoice visitInvoice = BillingInvoice.builder().status(InvoiceStatus.SENT).build();
        BillingInvoice folded = BillingInvoice.builder().encounter(encounter).checkInCopay(true)
            .status(InvoiceStatus.CANCELLED).creditedToInvoice(visitInvoice).build();
        when(invoiceRepository.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.DRAFT))
            .thenReturn(List.of(folded));

        billingInvoiceService.recordCheckInCopay(encounter, new BigDecimal("1000"), UUID.randomUUID());

        verify(invoiceRepository, never()).saveAndFlush(any());
    }

    // =========================================================================
    // QA D982: the patient sees the lines, the payments and the documents
    // =========================================================================

    private BillingInvoice portalInvoice(UUID patientId, InvoiceStatus status) {
        BillingInvoice invoice = payableInvoice(patientId);
        invoice.setStatus(status);
        invoice.setInvoiceNumber("GH-2026-000012");
        when(invoiceRepository.findByIdWithRefs(invoice.getId())).thenReturn(Optional.of(invoice));
        return invoice;
    }

    /** QA R117-R-02: the patient's own view of an invoice carries only what the patient screens show. */
    @Test
    void portalInvoices_carryNoDeskNotesContactDetailsOrWhoRaisedThem_R117() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = portalInvoice(patientId, InvoiceStatus.SENT);
        invoice.setNotes("Note interne de la caisse");
        invoice.setCancelReason("Motif interne");
        invoice.getPatient().setEmail("patient@example.org");
        invoice.getPatient().setPhoneNumberPrimary("+10000000000");
        when(invoiceRepository.findByPatient_IdAndStatusNot(eq(patientId), eq(InvoiceStatus.DRAFT), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of(invoice)));
        when(invoiceRepository.findLockedById(invoice.getId())).thenReturn(Optional.of(invoice));
        com.example.hms.service.recordaccess.ProxyRecordFilter proxyFilter =
            mock(com.example.hms.service.recordaccess.ProxyRecordFilter.class);
        when(proxyFilter.admits(invoice)).thenReturn(true);
        billingInvoiceService.setProxyRecordFilter(proxyFilter);
        // What the staff read of the same invoice sends: the fields under test are really there to withhold.
        BillingInvoiceResponseDTO staff = invoiceMapper.toBillingInvoiceResponseDTO(invoice);
        assertEquals("Note interne de la caisse", staff.getNotes());
        assertEquals("Motif interne", staff.getCancelReason());

        BillingInvoiceResponseDTO listed = billingInvoiceService
            .getInvoicesForPortalPatient(patientId, PageRequest.of(0, 20), Locale.FRENCH).getContent().get(0);
        BillingInvoiceResponseDTO proxied = billingInvoiceService
            .getInvoicesForProxy(patientId, PageRequest.of(0, 20), Locale.FRENCH).getContent().get(0);
        BillingInvoiceResponseDTO header = billingInvoiceService.getPortalInvoiceDetail(invoice.getId(), patientId).invoice();
        BillingInvoiceResponseDTO paid = billingInvoiceService.recordPatientPayment(invoice.getId(), patientId,
            UUID.randomUUID(), payment("mobile_money"), Locale.FRENCH);

        for (BillingInvoiceResponseDTO shown : List.of(listed, proxied, header, paid)) {
            assertNull(shown.getNotes());
            assertNull(shown.getCancelReason());
            assertNull(shown.getCreatedByName());
            assertNull(shown.getPatientEmail());
            assertNull(shown.getPatientPhone());
            assertNull(shown.getEncounterCode());
            assertNull(shown.getEncounterStatus());
            // What the patient screens read stays.
            assertEquals("GH-2026-000012", shown.getInvoiceNumber());
            assertEquals(0, new BigDecimal("100.00").compareTo(shown.getTotalAmount()));
            assertEquals("SENT", shown.getStatus());
            assertNotNull(shown.getPendingDeclaredAmount());
        }
    }

    /** Review #1197 M1: the patient sees the price charged, never the cashier's override reason or the grid price. */
    @Test
    void portalDetail_neverShowsTheCashiersTariffOverride_1197() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = portalInvoice(patientId, InvoiceStatus.SENT);
        com.example.hms.model.InvoiceItem line = new com.example.hms.model.InvoiceItem();
        line.setId(UUID.randomUUID());
        line.setBillingInvoice(invoice);
        line.setItemDescription("Consultation générale");
        line.setQuantity(1);
        line.setUnitPrice(new BigDecimal("1500"));
        line.setPriceSource(com.example.hms.enums.InvoiceLinePriceSource.MANUAL);
        line.setTariffUnitPrice(new BigDecimal("2000"));
        line.setOverrideReason("Patient indigent, accord du major");
        when(invoiceItemRepository.findByBillingInvoiceId(invoice.getId())).thenReturn(List.of(line));
        billingInvoiceService.setInvoiceItemMapper(new com.example.hms.mapper.InvoiceItemMapper());

        com.example.hms.payload.dto.portal.PortalInvoiceDetailDTO detail =
            billingInvoiceService.getPortalInvoiceDetail(invoice.getId(), patientId);

        com.example.hms.payload.dto.InvoiceItemResponseDTO shown = detail.items().get(0);
        assertEquals(0, new BigDecimal("1500").compareTo(shown.getUnitPrice()));
        assertNull(shown.getOverrideReason());
        assertNull(shown.getTariffUnitPrice());
        assertNull(shown.getPriceSource());
    }

    @Test
    void portalDetail_listsTheLinesAndThePaymentsWithoutTheCashiersNotes_D982() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = portalInvoice(patientId, InvoiceStatus.PARTIALLY_PAID);
        com.example.hms.model.InvoiceItem line = new com.example.hms.model.InvoiceItem();
        line.setId(UUID.randomUUID());
        line.setBillingInvoice(invoice);
        line.setItemDescription("Consultation");
        line.setQuantity(1);
        line.setUnitPrice(new BigDecimal("3000"));
        when(invoiceItemRepository.findByBillingInvoiceId(invoice.getId())).thenReturn(List.of(line));
        com.example.hms.model.PaymentTransaction declared = com.example.hms.model.PaymentTransaction.builder()
            .invoice(invoice).amount(new BigDecimal("500")).notes("vu au guichet, client pressé")
            .reversalReason("référence douteuse")
            .status(com.example.hms.enums.PaymentStatus.PENDING).build();
        when(paymentTransactionRepository.findByInvoice_IdOrderByCreatedAtAsc(invoice.getId()))
            .thenReturn(List.of(declared));
        billingInvoiceService.setInvoiceItemMapper(new com.example.hms.mapper.InvoiceItemMapper());

        com.example.hms.payload.dto.portal.PortalInvoiceDetailDTO detail =
            billingInvoiceService.getPortalInvoiceDetail(invoice.getId(), patientId);

        assertEquals(1, detail.items().size());
        assertEquals("Consultation", detail.items().get(0).getItemDescription());
        assertEquals(1, detail.payments().size());
        assertEquals("PENDING", detail.payments().get(0).status());
        assertNull(detail.payments().get(0).notes());
        assertNull(detail.payments().get(0).reversalReason());
        assertEquals("GH-2026-000012", detail.invoice().getInvoiceNumber());
    }

    @Test
    void portalDetail_anotherPatientsInvoiceAnswersAsAMissingOne_D982() {
        BillingInvoice invoice = portalInvoice(UUID.randomUUID(), InvoiceStatus.SENT);
        UUID stranger = UUID.randomUUID();

        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> billingInvoiceService.getPortalInvoiceDetail(invoice.getId(), stranger));
        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> billingInvoiceService.getPortalInvoicePdf(invoice.getId(), stranger, Locale.FRENCH));
        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> billingInvoiceService.getPortalReceiptPdf(invoice.getId(), UUID.randomUUID(), stranger, Locale.FRENCH));
        verify(pdfInvoiceService, never()).generateInvoicePdf(any(), any(), any(), any(), any(), any());
    }

    @Test
    void portalDetail_aDraftIsNotIssuedToThePatientYet_D982() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice draft = portalInvoice(patientId, InvoiceStatus.DRAFT);

        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> billingInvoiceService.getPortalInvoiceDetail(draft.getId(), patientId));
    }

    @Test
    void portalPdf_thePatientDownloadsTheirOwnInvoice_D982() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = portalInvoice(patientId, InvoiceStatus.PAID);
        when(pdfInvoiceService.generateInvoicePdf(any(), any(), any(), any(), any(), any())).thenReturn(new byte[] {1, 2});

        com.example.hms.payload.dto.InvoicePdfResponseDTO pdf =
            billingInvoiceService.getPortalInvoicePdf(invoice.getId(), patientId, Locale.FRENCH);

        assertEquals("GH-2026-000012", pdf.suggestedFilename());
        verify(roleValidator, never()).requireActiveHospitalId();
    }

    // =========================================================================
    // QA D936: the visit code left empty still takes the check-in copay
    // =========================================================================

    @Test
    void createInvoice_aFoldedCheckInCopayDoesNotBlockTheVisitInvoice_D529() {
        pinnedHospital();
        Patient a2 = registeredPatient();
        com.example.hms.model.Encounter visit = visitOf(a2, "ENC-VISIT-3");
        BillingInvoice copay = new BillingInvoice();
        copay.setStatus(com.example.hms.enums.InvoiceStatus.PAID);
        copay.setCheckInCopay(true);
        when(invoiceRepository.findByEncounter_IdAndStatusNot(visit.getId(), com.example.hms.enums.InvoiceStatus.CANCELLED))
            .thenReturn(List.of(copay));

        billingInvoiceService.createInvoice(requestFor(a2).encounterReference("ENC-VISIT-3").build(), Locale.ENGLISH);

        verify(invoiceRepository).saveAndFlush(any(BillingInvoice.class));
    }

    // =========================================================================
    // QA D828: the refusal names every amount in F CFA, in each language
    // =========================================================================

    /** The refusal as the API answers it: the real bundles, in that language, spaces made plain. */
    private static String rendered(com.example.hms.exception.BusinessException refused, Locale locale) {
        return com.example.hms.i18n.TestMessageSources.bundles()
            .getMessage(refused.getMessageKey(), refused.getArgs(), locale)
            .replace(' ', ' ').replace(' ', ' ');
    }

    private BillingInvoice owing450(UUID patientId) {
        BillingInvoice invoice = payableInvoice(patientId);
        invoice.setTotalAmount(new BigDecimal("450.00"));
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        return invoice;
    }

    /** Re-test call: PATIENT_A3 POSTs 999 999 by mobile money on an invoice whose balance is 450. */
    @Test
    void qaD828_patientOverpaymentRefusalWritesFCfa() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = owing450(patientId);
        UUID invoiceId = invoice.getId();
        var tooMuch = com.example.hms.payload.dto.portal.PatientPaymentRequestDTO.builder()
            .amount(new BigDecimal("999999")).paymentMethod("MOBILE_MONEY")
            .transactionReference("OM-QA-828").build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.recordPatientPayment(invoiceId, patientId, UUID.randomUUID(), tooMuch,
                Locale.FRENCH));

        assertEquals("billing.payment.exceedsBalance", refused.getMessageKey());
        assertEquals("Le montant du paiement (999 999 F CFA) dépasse le solde dû (450 F CFA).",
            rendered(refused, Locale.FRENCH));
        assertEquals("El importe del pago (999.999 F CFA) supera el saldo pendiente (450 F CFA).",
            rendered(refused, Locale.forLanguageTag("es")));
        assertEquals("Payment amount (999,999 F CFA) exceeds balance due (450 F CFA).",
            rendered(refused, Locale.ENGLISH));
        verify(paymentTransactionRepository, never()).save(any());
    }

    /** Re-test call: 100 more on an invoice whose whole 450 balance is already declared. */
    @Test
    void qaD828_fullyDeclaredRefusalWritesFCfa() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = owing450(patientId);
        UUID invoiceId = invoice.getId();
        when(paymentTransactionRepository.sumAmountByInvoiceAndStatus(invoiceId,
            com.example.hms.enums.PaymentStatus.PENDING)).thenReturn(new BigDecimal("450.00"));
        var hundred = com.example.hms.payload.dto.portal.PatientPaymentRequestDTO.builder()
            .amount(new BigDecimal("100")).paymentMethod("MOBILE_MONEY")
            .transactionReference("OM-QA-828-B").build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.recordPatientPayment(invoiceId, patientId, UUID.randomUUID(), hundred,
                Locale.FRENCH));

        assertEquals("billing.payment.exceedsWithPending", refused.getMessageKey());
        assertEquals("Vous avez saisi 100 F CFA, mais 450 F CFA déjà déclarés sont en attente de confirmation : "
            + "vous pouvez déclarer au plus 0 F CFA de plus.", rendered(refused, Locale.FRENCH));
        assertEquals("Ha introducido 100 F CFA, pero 450 F CFA ya declarados están pendientes de confirmación: "
            + "puede declarar como máximo 0 F CFA más.", rendered(refused, Locale.forLanguageTag("es")));
        assertEquals("You entered 100 F CFA, but 450 F CFA you already declared is awaiting confirmation: "
            + "you can declare at most 0 F CFA more.", rendered(refused, Locale.ENGLISH));
    }

    /** Sibling: the cashier taking the whole balance beside the patient's pending declaration. */
    @Test
    void qaD828_staffRefusalBesideAPendingDeclarationWritesFCfa() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = owing450(patientId);
        UUID invoiceId = invoice.getId();
        when(paymentTransactionRepository.sumAmountByInvoiceAndStatus(invoiceId,
            com.example.hms.enums.PaymentStatus.PENDING)).thenReturn(new BigDecimal("150.00"));
        var whole = new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("450"), "cash", null, null);

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.recordStaffPayment(invoiceId, whole, null, Locale.FRENCH));

        assertEquals("billing.payment.staffExceedsWithPending", refused.getMessageKey());
        // QA D1321 (round 29): marked on the amount field the desk typed.
        assertEquals("amount", ((com.example.hms.exception.FieldBusinessException) refused).getField());
        assertEquals("Vous avez saisi 450 F CFA, mais le patient a déclaré 150 F CFA en attente de confirmation : "
            + "confirmez ou rejetez d’abord cette déclaration, ou encaissez au plus 300 F CFA.",
            rendered(refused, Locale.FRENCH));
    }

    /** Sibling: the cashier's plain overpayment (no declaration pending) on a 7 450 balance. */
    @Test
    void qaD828_staffOverpaymentRefusalWritesFCfa() {
        UUID patientId = UUID.randomUUID();
        BillingInvoice invoice = owing450(patientId);
        invoice.setTotalAmount(new BigDecimal("7450.00"));
        UUID invoiceId = invoice.getId();
        var tooMuch = new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("12000"), "cash", null, null);

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.recordStaffPayment(invoiceId, tooMuch, null, Locale.FRENCH));

        assertEquals("Le montant du paiement (12 000 F CFA) dépasse le solde dû (7 450 F CFA).",
            rendered(refused, Locale.FRENCH));
    }

    /**
     * QA D1244 replay (pdf.js): a 2 000 check-in copay folded into a 6 500
     * invoice, then a 500 discount and a 500 credit note, then the rest paid.
     * R1 printed "Total 5 500, paid 2 000, due 3 500" - today's total beside
     * the copay alone. It now prints the state when the copay was taken
     * (6 500 / 2 000 / 4 500), as R2 prints its own time's.
     */
    @Test
    void aFoldedCopayReceiptPrintsTheStateWhenItWasTaken_D1244() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        invoice.setInvoiceNumber("CHWF6646-2026-000066");
        invoice.setCreatedAt(java.time.LocalDateTime.of(2026, 11, 2, 9, 0));
        invoice.setTotalAmount(new BigDecimal("5500"));
        invoice.setAmountPaid(new BigDecimal("5500"));
        PaymentTransaction copay = PaymentTransaction.builder().invoice(invoice).amount(new BigDecimal("2000"))
            .status(com.example.hms.enums.PaymentStatus.CONFIRMED).invoiceTotalAtReceipt(new BigDecimal("2000"))
            .confirmedAt(java.time.LocalDateTime.of(2026, 11, 2, 8, 30)).build();
        copay.setId(UUID.randomUUID());
        PaymentTransaction rest = PaymentTransaction.builder().invoice(invoice).amount(new BigDecimal("3500"))
            .status(com.example.hms.enums.PaymentStatus.CONFIRMED).invoiceTotalAtReceipt(new BigDecimal("5500"))
            .confirmedAt(java.time.LocalDateTime.of(2026, 11, 2, 10, 30)).build();
        rest.setId(UUID.randomUUID());
        com.example.hms.repository.InvoiceAdjustmentRepository repo =
            mock(com.example.hms.repository.InvoiceAdjustmentRepository.class);
        when(repo.findByInvoice_IdOrderByCreatedAtAsc(invoice.getId())).thenReturn(List.of(
            adjustment("500", java.time.LocalDateTime.of(2026, 11, 2, 10, 0), null),
            // Made and reversed after the copay: it never changed the total then.
            adjustment("300", java.time.LocalDateTime.of(2026, 11, 2, 10, 5), java.time.LocalDateTime.of(2026, 11, 2, 10, 6)),
            adjustment("500", java.time.LocalDateTime.of(2026, 11, 2, 10, 10), null)));
        billingInvoiceService.setAdjustmentRepository(repo);
        when(invoiceRepository.findByIdWithRefs(invoice.getId())).thenReturn(Optional.of(invoice));
        when(paymentTransactionRepository.findByIdAndInvoice_Id(copay.getId(), invoice.getId())).thenReturn(Optional.of(copay));
        when(paymentTransactionRepository.findByIdAndInvoice_Id(rest.getId(), invoice.getId())).thenReturn(Optional.of(rest));
        when(paymentTransactionRepository.findByInvoice_IdOrderByCreatedAtAsc(invoice.getId())).thenReturn(List.of(copay, rest));
        when(pdfInvoiceService.generateReceiptPdf(any(), any(), any(String.class), any(BigDecimal.class), any(), any(),
            org.mockito.ArgumentMatchers.anyBoolean(), any(), any(PdfInvoiceService.ReceiptLines.class), any(), any())).thenReturn(new byte[] {1});

        billingInvoiceService.getPaymentReceiptPdf(invoice.getId(), copay.getId(), Locale.FRENCH);
        billingInvoiceService.getPaymentReceiptPdf(invoice.getId(), rest.getId(), Locale.FRENCH);

        verify(pdfInvoiceService).generateReceiptPdf(eq(invoice), eq(copay), eq("CHWF6646-2026-000066-R1"),
            eq(new BigDecimal("2000")), eq(new BigDecimal("6500")), any(), eq(true), any(), any(PdfInvoiceService.ReceiptLines.class), any(), any());
        verify(pdfInvoiceService).generateReceiptPdf(eq(invoice), eq(rest), eq("CHWF6646-2026-000066-R2"),
            eq(new BigDecimal("5500")), eq(new BigDecimal("5500")), any(), eq(false), any(), any(PdfInvoiceService.ReceiptLines.class), any(), any());
    }

    private static com.example.hms.model.InvoiceItem lineWrittenAt(String description, java.time.LocalDateTime at) {
        com.example.hms.model.InvoiceItem line = com.example.hms.model.InvoiceItem.builder().itemDescription(description)
            .quantity(1).unitPrice(new BigDecimal("1000")).totalPrice(new BigDecimal("1000")).build();
        line.setId(UUID.randomUUID());
        line.setCreatedAt(at);
        return line;
    }

    /**
     * Review of #1276 (QA D2523): a receipt names the lines that stood when its money was received, never one
     * added since; a check-in copay folded onto the visit invoice names the copay's own line, not the visit's.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aReceiptNamesTheLinesOfItsOwnMoment_D2523() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        invoice.setInvoiceNumber("CHWF6646-2026-000070");
        invoice.setCreatedAt(java.time.LocalDateTime.of(2026, 11, 2, 9, 0));
        com.example.hms.model.InvoiceItem consult = lineWrittenAt("Consultation", java.time.LocalDateTime.of(2026, 11, 2, 9, 0));
        com.example.hms.model.InvoiceItem labLater = lineWrittenAt("NFS", java.time.LocalDateTime.of(2026, 11, 2, 11, 0));
        invoice.getInvoiceItems().add(consult);
        invoice.getInvoiceItems().add(labLater);
        BillingInvoice copayInvoice = payableInvoice(UUID.randomUUID());
        copayInvoice.setCheckInCopay(true);
        copayInvoice.setCreatedAt(java.time.LocalDateTime.of(2026, 11, 2, 8, 25));
        com.example.hms.model.InvoiceItem copayLine = lineWrittenAt("Participation du patient : consultation",
            java.time.LocalDateTime.of(2026, 11, 2, 8, 25));
        copayInvoice.getInvoiceItems().add(copayLine);
        PaymentTransaction copay = PaymentTransaction.builder().invoice(invoice).amount(new BigDecimal("1000"))
            .status(com.example.hms.enums.PaymentStatus.CONFIRMED)
            .confirmedAt(java.time.LocalDateTime.of(2026, 11, 2, 8, 30)).build();
        copay.setId(UUID.randomUUID());
        PaymentTransaction desk = PaymentTransaction.builder().invoice(invoice).amount(new BigDecimal("1000"))
            .status(com.example.hms.enums.PaymentStatus.CONFIRMED)
            .confirmedAt(java.time.LocalDateTime.of(2026, 11, 2, 10, 0)).build();
        desk.setId(UUID.randomUUID());
        when(invoiceRepository.findByIdWithRefs(invoice.getId())).thenReturn(Optional.of(invoice));
        when(invoiceRepository.findByCreditedToInvoice_IdAndCheckInCopayTrue(invoice.getId()))
            .thenReturn(List.of(copayInvoice));
        when(paymentTransactionRepository.findByIdAndInvoice_Id(copay.getId(), invoice.getId())).thenReturn(Optional.of(copay));
        when(paymentTransactionRepository.findByIdAndInvoice_Id(desk.getId(), invoice.getId())).thenReturn(Optional.of(desk));
        when(paymentTransactionRepository.findByInvoice_IdOrderByCreatedAtAsc(invoice.getId())).thenReturn(List.of(copay, desk));
        when(pdfInvoiceService.generateReceiptPdf(any(), any(), any(String.class), any(BigDecimal.class), any(), any(),
            org.mockito.ArgumentMatchers.anyBoolean(), any(), any(PdfInvoiceService.ReceiptLines.class), any(), any())).thenReturn(new byte[] {1});

        billingInvoiceService.getPaymentReceiptPdf(invoice.getId(), copay.getId(), Locale.FRENCH);
        billingInvoiceService.getPaymentReceiptPdf(invoice.getId(), desk.getId(), Locale.FRENCH);

        org.mockito.ArgumentCaptor<PdfInvoiceService.ReceiptLines> lines =
            org.mockito.ArgumentCaptor.forClass(PdfInvoiceService.ReceiptLines.class);
        verify(pdfInvoiceService).generateReceiptPdf(eq(invoice), eq(copay), any(String.class), any(BigDecimal.class),
            any(), any(), eq(true), any(), lines.capture(), any(), any());
        assertEquals(List.of(copayLine), lines.getValue().paidFor());
        verify(pdfInvoiceService).generateReceiptPdf(eq(invoice), eq(desk), any(String.class), any(BigDecimal.class),
            any(), any(), eq(false), any(), lines.capture(), any(), any());
        assertEquals(List.of(consult), lines.getValue().paidFor());
    }

    /** QA D1244: an adjustment in force then and reversed since is taken back off the total then. */
    @Test
    void theTotalThenTakesOffAnAdjustmentReversedSince_D1244() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        invoice.setTotalAmount(new BigDecimal("1000"));
        PaymentTransaction row = PaymentTransaction.builder()
            .confirmedAt(java.time.LocalDateTime.of(2026, 11, 2, 12, 0)).build();
        com.example.hms.repository.InvoiceAdjustmentRepository repo =
            mock(com.example.hms.repository.InvoiceAdjustmentRepository.class);
        when(repo.findByInvoice_IdOrderByCreatedAtAsc(invoice.getId())).thenReturn(List.of(
            adjustment("200", java.time.LocalDateTime.of(2026, 11, 2, 11, 0), java.time.LocalDateTime.of(2026, 11, 2, 13, 0))));
        billingInvoiceService.setAdjustmentRepository(repo);
        assertEquals(0, new BigDecimal("800").compareTo(billingInvoiceService.totalWhenReceived(invoice, row)));
    }

    private static com.example.hms.model.InvoiceAdjustment adjustment(String amount, java.time.LocalDateTime made,
                                                                      java.time.LocalDateTime reversed) {
        com.example.hms.model.InvoiceAdjustment a = com.example.hms.model.InvoiceAdjustment.builder()
            .type(com.example.hms.enums.InvoiceAdjustmentType.DISCOUNT).amount(new BigDecimal(amount))
            .reversedAt(reversed).build();
        a.setCreatedAt(made);
        return a;
    }

    /**
     * QA r127 (B-01): the receipt names the adjustments in force when its money was received: one made by then
     * (reversed since or not), never one made later or already reversed by then. The same rule as the total then.
     */
    @Test
    void theAdjustmentsOfAReceiptAreThoseInForceAtItsMoment_r127() {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        java.time.LocalDateTime paidAt = java.time.LocalDateTime.of(2026, 11, 2, 12, 0);
        com.example.hms.model.InvoiceAdjustment inForce = adjustment("100", paidAt.minusHours(1), null);
        com.example.hms.model.InvoiceAdjustment reversedSince = adjustment("200", paidAt.minusHours(1), paidAt.plusHours(1));
        com.example.hms.model.InvoiceAdjustment reversedBefore = adjustment("300", paidAt.minusHours(2), paidAt.minusHours(1));
        com.example.hms.model.InvoiceAdjustment madeLater = adjustment("400", paidAt.plusHours(1), null);
        com.example.hms.repository.InvoiceAdjustmentRepository repo =
            mock(com.example.hms.repository.InvoiceAdjustmentRepository.class);
        when(repo.findByInvoice_IdOrderByCreatedAtAsc(invoice.getId()))
            .thenReturn(List.of(reversedBefore, inForce, reversedSince, madeLater));
        billingInvoiceService.setAdjustmentRepository(repo);

        assertEquals(List.of(inForce, reversedSince), billingInvoiceService.adjustmentsInForceAt(invoice, paidAt));
        // With no moment known: those in force today.
        assertEquals(List.of(inForce, madeLater), billingInvoiceService.adjustmentsInForceAt(invoice, null));
    }

    // ── QA D1466: a copay above the visit total ─────────────────────────

    private BillingInvoice[] issuedVisitOf(String visitTotal) {
        BillingInvoice[] pair = visitAndCopay(InvoiceStatus.SENT, BigDecimal.ZERO);
        pair[0].setTotalAmount(new BigDecimal(visitTotal));
        when(invoiceRepository.findLockedById(pair[1].getId())).thenReturn(Optional.of(pair[1]));
        return pair;
    }

    @Test
    void creditCopay_aboveTheVisit_foldsWhole_nothingIsOwed_theExcessIsTheRefundDue_D1466() {
        BillingInvoice[] pair = issuedVisitOf("2000");
        PaymentTransaction row = PaymentTransaction.builder().invoice(pair[1]).amount(new BigDecimal("2500"))
            .status(PaymentStatus.CONFIRMED).build();
        when(paymentTransactionRepository.findByInvoice_IdOrderByCreatedAtAsc(pair[1].getId())).thenReturn(List.of(row));

        billingInvoiceService.creditCheckInCopays(pair[0].getId());

        assertEquals(InvoiceStatus.PAID, pair[0].getStatus());
        assertEquals(0, new BigDecimal("2500").compareTo(pair[0].getAmountPaid()));
        assertEquals(0, BigDecimal.ZERO.compareTo(com.example.hms.utility.InvoiceBalance.dueOf(pair[0])));
        assertEquals(0, new BigDecimal("500").compareTo(com.example.hms.utility.InvoiceBalance.refundDueOf(pair[0])));
        // The money moved once: the copay holds nothing and owes nothing, the row sits on the visit.
        assertEquals(InvoiceStatus.CANCELLED, pair[1].getStatus());
        assertEquals(0, BigDecimal.ZERO.compareTo(pair[1].getAmountPaid()));
        assertEquals(pair[0], pair[1].getCreditedToInvoice());
        assertEquals(pair[0], row.getInvoice());
        assertEquals(0, BigDecimal.ZERO.compareTo(com.example.hms.utility.InvoiceBalance.refundDueOf(pair[1])));
    }

    /** Review of #1826: a visit closed unseen locks its copays in id order; so does the fold, whatever was read first. */
    @Test
    void creditCopay_locksTheVisitsCopaysInIdOrder() {
        BillingInvoice[] pair = issuedVisitOf("9000");
        BillingInvoice second = BillingInvoice.builder().patient(pair[1].getPatient()).encounter(pair[1].getEncounter())
            .totalAmount(new BigDecimal("1000")).amountPaid(new BigDecimal("1000"))
            .status(InvoiceStatus.PAID).checkInCopay(true).build();
        pair[1].setId(UUID.fromString("90000000-0000-0000-0000-000000000000"));
        second.setId(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        List<UUID> locked = new java.util.ArrayList<>();
        for (BillingInvoice copay : List.of(pair[1], second)) {
            when(invoiceRepository.findById(copay.getId())).thenReturn(Optional.of(copay));
            when(invoiceRepository.findLockedById(copay.getId())).thenAnswer(call -> {
                locked.add(copay.getId());
                return Optional.of(copay);
            });
        }
        when(invoiceRepository.findByEncounter_IdAndCheckInCopayTrueAndStatus(pair[0].getEncounter().getId(),
            InvoiceStatus.PAID)).thenReturn(List.of(pair[1], second));

        billingInvoiceService.creditCheckInCopays(pair[0].getId());

        assertEquals(List.of(second.getId(), pair[1].getId()), locked);
        assertEquals(0, new BigDecimal("3500").compareTo(pair[0].getAmountPaid()));
    }

    @Test
    void creditCopay_equalToTheVisit_foldsAsBefore_noRefund_D1466() {
        BillingInvoice[] pair = issuedVisitOf("2500");

        billingInvoiceService.creditCheckInCopays(pair[0].getId());

        assertEquals(InvoiceStatus.PAID, pair[0].getStatus());
        assertEquals(0, new BigDecimal("2500").compareTo(pair[0].getAmountPaid()));
        assertEquals(0, BigDecimal.ZERO.compareTo(com.example.hms.utility.InvoiceBalance.refundDueOf(pair[0])));
        assertEquals(InvoiceStatus.CANCELLED, pair[1].getStatus());
    }

    @Test
    void creditCopay_belowTheVisit_foldsAsBefore_theBalanceRemains_noRefund_D1466() {
        BillingInvoice[] pair = issuedVisitOf("7450");

        billingInvoiceService.creditCheckInCopays(pair[0].getId());

        assertEquals(InvoiceStatus.PARTIALLY_PAID, pair[0].getStatus());
        assertEquals(0, new BigDecimal("4950").compareTo(com.example.hms.utility.InvoiceBalance.dueOf(pair[0])));
        assertEquals(0, BigDecimal.ZERO.compareTo(com.example.hms.utility.InvoiceBalance.refundDueOf(pair[0])));
    }

    @Test
    void creditCopay_isNeverCountedTwice_D1466() {
        BillingInvoice[] pair = issuedVisitOf("2000");

        billingInvoiceService.creditCheckInCopays(pair[0].getId());
        billingInvoiceService.creditCheckInCopays(pair[0].getId());

        assertEquals(0, new BigDecimal("2500").compareTo(pair[0].getAmountPaid()));
        assertEquals(0, new BigDecimal("500").compareTo(com.example.hms.utility.InvoiceBalance.refundDueOf(pair[0])));
    }

    @Test
    void creditCopay_aboveTheVisit_waitsForADeclarationStillPending_D1466() {
        BillingInvoice[] pair = issuedVisitOf("2000");
        when(paymentTransactionRepository.sumAmountByInvoiceAndStatus(pair[0].getId(), PaymentStatus.PENDING))
            .thenReturn(new BigDecimal("500"));

        billingInvoiceService.creditCheckInCopays(pair[0].getId());

        assertEquals(InvoiceStatus.SENT, pair[0].getStatus());
        assertEquals(InvoiceStatus.PAID, pair[1].getStatus());
    }

    @Test
    void anInvoiceHoldingARefund_echoesItsTotal_andReversingTheCopayBillsTheVisitAgain_D1466() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.PAID, "2500");
        invoice.setTotalAmount(new BigDecimal("2000"));

        BillingInvoiceResponseDTO echoed = billingInvoiceService.updateInvoice(invoice.getId(),
            editOf().totalAmount(new BigDecimal("2000")).build(), Locale.ENGLISH);

        assertEquals(0, new BigDecimal("500").compareTo(echoed.getRefundDue()));
        assertEquals(0, BigDecimal.ZERO.compareTo(echoed.getBalanceDue()));
    }

    // ── QA D1467: lines at 0 F CFA ──────────────────────────────────────

    private BillingInvoice draftWithLines(String... pricedDescriptions) {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        invoice.setTotalAmount(new BigDecimal("5000"));
        when(invoiceRepository.hasItems(invoice.getId())).thenReturn(true);
        List<com.example.hms.model.InvoiceItem> lines = new java.util.ArrayList<>();
        for (String entry : pricedDescriptions) {
            String[] parts = entry.split("=");
            com.example.hms.model.InvoiceItem line = new com.example.hms.model.InvoiceItem();
            line.setItemDescription(parts[0]);
            line.setTotalPrice(new BigDecimal(parts[1]));
            lines.add(line);
        }
        when(invoiceItemRepository.findByBillingInvoiceId(invoice.getId())).thenReturn(lines);
        return invoice;
    }

    @Test
    void issuing_withALineAtZero_isRefusedOnItsField_namingTheLines_D1467() {
        BillingInvoice invoice = draftWithLines("Consultation=5000", "TDR=0", "Radio=0.00");
        BillingInvoiceRequestDTO issue = editOf().status(InvoiceStatus.SENT).build();

        com.example.hms.exception.FieldBusinessException refused = assertThrows(
            com.example.hms.exception.FieldBusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoice.getId(), issue, Locale.ENGLISH));

        assertEquals("confirmUnpricedLines", refused.getField());
        assertEquals("billing.invoice.unpricedLines", refused.getMessageKey());
        assertEquals("TDR, Radio", refused.getArgs()[0]);
        assertEquals(InvoiceStatus.DRAFT, invoice.getStatus());
    }

    /** QA R116-P2-01: a draft still billing an order cancelled meanwhile is never issued; the line is named. */
    @Test
    void issuing_aDraftBillingACancelledOrder_isRefused_namingTheLine_R116() {
        BillingInvoice invoice = draftWithLines("Consultation=5000");
        UUID labOrderId = UUID.randomUUID();
        com.example.hms.model.InvoiceItem lab = new com.example.hms.model.InvoiceItem();
        lab.setItemDescription("Glycémie à jeun");
        lab.setTotalPrice(new BigDecimal("3850"));
        lab.setSourceOrderType("LAB_ORDER");
        lab.setSourceOrderId(labOrderId);
        List<com.example.hms.model.InvoiceItem> lines = new java.util.ArrayList<>(
            invoiceItemRepository.findByBillingInvoiceId(invoice.getId()));
        lines.add(lab);
        when(invoiceItemRepository.findByBillingInvoiceId(invoice.getId())).thenReturn(lines);
        com.example.hms.repository.LabOrderRepository labOrders = mock(com.example.hms.repository.LabOrderRepository.class);
        when(labOrders.findStatusById(labOrderId)).thenReturn(com.example.hms.enums.LabOrderStatus.CANCELLED);
        billingInvoiceService.setCancelledOrderBilling(new com.example.hms.service.billing.CancelledOrderBilling(
            invoiceItemRepository, invoiceRepository, mock(com.example.hms.repository.InvoiceLineRemovalRepository.class),
            mock(com.example.hms.service.AuditEventLogService.class), new com.example.hms.mapper.InvoiceItemMapper(), roleValidator,
            java.time.Clock.systemDefaultZone(), labOrders, mock(com.example.hms.repository.ImagingOrderRepository.class),
            mock(com.example.hms.repository.ProcedureOrderRepository.class),
            mock(com.example.hms.repository.TransfusionRequestRepository.class)));
        BillingInvoiceRequestDTO issue = editOf().status(InvoiceStatus.SENT).build();

        com.example.hms.exception.FieldBusinessException refused = assertThrows(
            com.example.hms.exception.FieldBusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoice.getId(), issue, Locale.ENGLISH));

        assertEquals("billing.invoice.cancelledOrderLines", refused.getMessageKey());
        assertEquals("Glycémie à jeun", refused.getArgs()[0]);
        assertEquals(InvoiceStatus.DRAFT, invoice.getStatus());
    }

    @Test
    void issuing_withALineAtZero_onTheClerksWord_goesThrough_aFreeLineStaysPossible_D1467() {
        BillingInvoice invoice = draftWithLines("Consultation=5000", "Certificat offert=0");

        billingInvoiceService.updateInvoice(invoice.getId(),
            editOf().status(InvoiceStatus.SENT).confirmUnpricedLines(true)
                .unpricedLinesReason("Certificat offert par la direction").build(), Locale.ENGLISH);

        assertEquals(InvoiceStatus.SENT, invoice.getStatus());
    }

    @Test
    void issuing_withALineAtZero_needsAReason_keptOnTheLineAndAudited_D2703() {
        BillingInvoice invoice = draftWithLines("Consultation=5000", "TDR=0");
        com.example.hms.model.InvoiceItem free = invoiceItemRepository.findByBillingInvoiceId(invoice.getId()).get(1);
        free.setId(UUID.randomUUID());
        UUID invoiceId = invoice.getId();

        // Confirmed, but with no reason: refused on the reason's own field, naming the lines.
        BillingInvoiceRequestDTO noReason = editOf().status(InvoiceStatus.SENT).confirmUnpricedLines(true)
            .unpricedLinesReason("  ").build();
        com.example.hms.exception.FieldBusinessException refused = assertThrows(
            com.example.hms.exception.FieldBusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, noReason, Locale.ENGLISH));
        assertEquals("unpricedLinesReason", refused.getField());
        assertEquals("billing.invoice.unpricedLinesReasonRequired", refused.getMessageKey());
        assertEquals("TDR", refused.getArgs()[0]);
        assertEquals(InvoiceStatus.DRAFT, invoice.getStatus());
        assertNull(free.getOverrideReason());

        // A card number is never a reason.
        BillingInvoiceRequestDTO card = editOf().status(InvoiceStatus.SENT).confirmUnpricedLines(true)
            .unpricedLinesReason("4111 1111 1111 1111").build();
        assertThrows(com.example.hms.exception.FieldBusinessException.class,
            () -> billingInvoiceService.updateInvoice(invoiceId, card, Locale.ENGLISH));

        billingInvoiceService.updateInvoice(invoiceId, editOf().status(InvoiceStatus.SENT)
            .confirmUnpricedLines(true).unpricedLinesReason(" Test offert, campagne paludisme ").build(),
            Locale.ENGLISH);

        assertEquals(InvoiceStatus.SENT, invoice.getStatus());
        assertEquals("Test offert, campagne paludisme", free.getOverrideReason());
        verify(invoiceItemRepository).save(free);
    }

    @Test
    void issuing_withEveryLinePriced_asksNothing_andAnEditOfADraftIsNotAnIssue_D1467() {
        BillingInvoice priced = draftWithLines("Consultation=5000");
        billingInvoiceService.updateInvoice(priced.getId(), editOf().status(InvoiceStatus.SENT).build(), Locale.ENGLISH);
        assertEquals(InvoiceStatus.SENT, priced.getStatus());

        BillingInvoice stillDraft = draftWithLines("Consultation=5000", "TDR=0");
        billingInvoiceService.updateInvoice(stillDraft.getId(), editOf().notes("n").build(), Locale.ENGLISH);
        assertEquals(InvoiceStatus.DRAFT, stillDraft.getStatus());
    }

    // ── QA D1466 review: the moments a copay above what is owed is credited ──

    @Test
    void recordStaffPayment_onAVisitTheCopayCovers_isRefusedAndTheCreditStands_D1466() throws Exception {
        BillingInvoice[] pair = issuedVisitOf("2000");
        when(invoiceRepository.findLockedById(pair[0].getId())).thenReturn(Optional.of(pair[0]));
        com.example.hms.payload.dto.StaffPaymentRequestDTO payment =
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("500"), "cash", null, null);
        UUID invoiceId = pair[0].getId();
        UUID clerk = UUID.randomUUID();

        com.example.hms.exception.FieldBusinessException refused = assertThrows(
            com.example.hms.exception.FieldBusinessException.class,
            () -> billingInvoiceService.recordStaffPayment(invoiceId, payment, clerk, Locale.ENGLISH));

        assertEquals("billing.payment.copayCoversVisit", refused.getMessageKey());
        assertEquals(0, new BigDecimal("500").compareTo(com.example.hms.utility.InvoiceBalance.refundDueOf(pair[0])));
        assertEquals(InvoiceStatus.CANCELLED, pair[1].getStatus());
        // The refusal keeps the credit: no rollback, or every retry would fold and refuse again.
        org.springframework.transaction.annotation.Transactional tx = BillingInvoiceServiceImpl.class.getMethod(
                "recordStaffPayment", UUID.class, com.example.hms.payload.dto.StaffPaymentRequestDTO.class, UUID.class,
                Locale.class)
            .getAnnotation(org.springframework.transaction.annotation.Transactional.class);
        assertEquals(List.of(refused.getClass()), List.of(tx.noRollbackFor()));
    }

    private PaymentTransaction pendingOn(BillingInvoice visit, String amount) {
        PaymentTransaction row = PaymentTransaction.builder().invoice(visit).amount(new BigDecimal(amount))
            .status(PaymentStatus.PENDING).build();
        row.setId(UUID.randomUUID());
        when(invoiceRepository.findLockedById(visit.getId())).thenReturn(Optional.of(visit));
        when(paymentTransactionRepository.findByIdAndInvoice_Id(row.getId(), visit.getId())).thenReturn(Optional.of(row));
        return row;
    }

    @Test
    void rejectingTheDeclaration_lets_theCopayWaitingForItFold_D1466() {
        BillingInvoice[] pair = issuedVisitOf("2000");
        PaymentTransaction row = pendingOn(pair[0], "500");
        when(paymentTransactionRepository.transitionStatus(any(), any(), any(), any())).thenReturn(1);

        billingInvoiceService.rejectPayment(pair[0].getId(), row.getId(), "Non reçu", UUID.randomUUID(), Locale.ENGLISH);

        assertEquals(InvoiceStatus.PAID, pair[0].getStatus());
        assertEquals(0, new BigDecimal("500").compareTo(com.example.hms.utility.InvoiceBalance.refundDueOf(pair[0])));
    }

    @Test
    void confirmingADeclarationThatClearsTheVisit_stillCreditsTheCopay_allOfItToRefund_D1466() {
        BillingInvoice[] pair = issuedVisitOf("2000");
        PaymentTransaction row = pendingOn(pair[0], "2000");
        when(paymentTransactionRepository.transitionStatus(any(), any(), any(), any())).thenReturn(1);

        billingInvoiceService.confirmPayment(pair[0].getId(), row.getId(), UUID.randomUUID(), Locale.ENGLISH);

        assertEquals(InvoiceStatus.CANCELLED, pair[1].getStatus());
        assertEquals(0, new BigDecimal("2500").compareTo(com.example.hms.utility.InvoiceBalance.refundDueOf(pair[0])));
    }

    // ── Billing-money plan PR 7: the payer's share applied to the invoice ──────────

    /** BC2 issued: total 8 500, RAMU's share 5 600 applied at issue, so the patient's share is 2 900. */
    private BillingInvoice insuredBc2(String paid) {
        BillingInvoice invoice = issued("8500", paid);
        invoice.setPayerShareTotal(new BigDecimal("5600"));
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
        return invoice;
    }

    @Test
    void pr7_aPaymentIsCappedAtThePatientsShare() {
        BillingInvoice invoice = insuredBc2("0");
        UUID invoiceId = invoice.getId();
        com.example.hms.payload.dto.StaffPaymentRequestDTO tooMuch =
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("2901"), "cash", null, null);

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.recordStaffPayment(invoiceId, tooMuch, UUID.randomUUID(), Locale.FRENCH));
        assertEquals("billing.payment.exceedsBalance", refused.getMessageKey());

        billingInvoiceService.recordStaffPayment(invoiceId,
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("2900"), "cash", null, null),
            UUID.randomUUID(), Locale.FRENCH);
        assertEquals(InvoiceStatus.PAID, invoice.getStatus());
        assertEquals(0, BigDecimal.ZERO.compareTo(com.example.hms.utility.InvoiceBalance.dueOf(invoice)));
    }

    @Test
    void pr7_aPatientDeclarationIsCappedAtThePatientsShareToo() {
        BillingInvoice invoice = insuredBc2("0");
        UUID invoiceId = invoice.getId();
        UUID patientId = invoice.getPatient().getId();
        com.example.hms.payload.dto.portal.PatientPaymentRequestDTO declared =
            com.example.hms.payload.dto.portal.PatientPaymentRequestDTO.builder()
                .amount(new BigDecimal("3000")).paymentMethod("CASH").build();

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.recordPatientPayment(invoiceId, patientId, patientId, declared, Locale.FRENCH));
        assertEquals("billing.payment.exceedsBalance", refused.getMessageKey());
    }

    @Test
    void pr7_aDiscountLowersThePatientsShare_andOneAboveItIsRefusedNamingIt() {
        adjustments();
        BillingInvoice invoice = insuredBc2("0");
        UUID invoiceId = invoice.getId();
        com.example.hms.payload.dto.InvoiceAdjustmentRequestDTO tooBig =
            adjustment(com.example.hms.enums.InvoiceAdjustmentType.DISCOUNT, "3000", "Remise", null);

        com.example.hms.exception.BusinessException refused = assertThrows(
            com.example.hms.exception.BusinessException.class,
            () -> billingInvoiceService.addAdjustment(invoiceId, tooBig, UUID.randomUUID(), Locale.FRENCH));
        assertEquals("billing.adjustment.moreThanPatientShare", refused.getMessageKey());
        assertEquals("2900", refused.getArgs()[0].toString().replaceAll("\\D", ""));

        billingInvoiceService.addAdjustment(invoiceId,
            adjustment(com.example.hms.enums.InvoiceAdjustmentType.DISCOUNT, "500", "Remise", null),
            UUID.randomUUID(), Locale.FRENCH);
        assertEquals(0, new BigDecimal("2400").compareTo(com.example.hms.utility.InvoiceBalance.patientShareOf(invoice)));
        assertEquals(0, new BigDecimal("5600").compareTo(invoice.getPayerShareTotal()));
    }

    @Test
    void pr7_issuingAppliesTheCoverageBeforeTheCopayFolds_againstThePatientsShare_once() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        invoice.setTotalAmount(new BigDecimal("8500"));
        com.example.hms.model.Encounter visit = new com.example.hms.model.Encounter();
        visit.setId(UUID.randomUUID());
        visit.setPatient(invoice.getPatient());
        invoice.setEncounter(visit);
        BillingInvoice copay = BillingInvoice.builder().patient(invoice.getPatient()).encounter(visit)
            .totalAmount(new BigDecimal("2000")).amountPaid(new BigDecimal("2000"))
            .status(InvoiceStatus.PAID).checkInCopay(true).build();
        copay.setId(UUID.randomUUID());
        when(invoiceRepository.findByEncounter_IdAndCheckInCopayTrueAndStatus(visit.getId(), InvoiceStatus.PAID))
            .thenReturn(List.of(copay));
        when(invoiceRepository.findById(copay.getId())).thenReturn(Optional.of(copay));
        when(paymentTransactionRepository.findByInvoice_IdOrderByCreatedAtAsc(copay.getId())).thenReturn(List.of());
        com.example.hms.service.billing.InvoiceCoverageService coverage =
            mock(com.example.hms.service.billing.InvoiceCoverageService.class);
        when(coverage.applyAtIssue(eq(invoice), any())).thenAnswer(call -> {
            // The copay is still standing when the share is applied: the share comes first.
            assertEquals(InvoiceStatus.PAID, copay.getStatus());
            invoice.setPayerShareTotal(new BigDecimal("5600"));
            return new BigDecimal("5600");
        });
        billingInvoiceService.setCoverageService(coverage);

        billingInvoiceService.updateInvoice(invoice.getId(),
            editOf().status(InvoiceStatus.SENT).confirmUnpricedLines(true).unpricedLinesReason("Ligne offerte")
                .build(), Locale.FRENCH);

        verify(coverage).applyAtIssue(eq(invoice), any());
        assertEquals(InvoiceStatus.CANCELLED, copay.getStatus());
        assertEquals(0, new BigDecimal("2000").compareTo(invoice.getAmountPaid()));
        assertEquals(InvoiceStatus.PARTIALLY_PAID, invoice.getStatus());
        assertEquals(0, new BigDecimal("900").compareTo(com.example.hms.utility.InvoiceBalance.dueOf(invoice)));

        // D936: folded once. A later pass finds nothing standing.
        billingInvoiceService.creditCheckInCopays(invoice.getId());
        assertEquals(0, new BigDecimal("2000").compareTo(invoice.getAmountPaid()));
    }

    /** A draft whose insurer part was {@code shown} on the screen and is {@code atIssue} under the coverage's lock. */
    private BillingInvoice draftSplit(String shown, String atIssue) {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.DRAFT, "0");
        invoice.setTotalAmount(new BigDecimal("8000"));
        com.example.hms.service.billing.InvoiceCoverageService coverage =
            mock(com.example.hms.service.billing.InvoiceCoverageService.class);
        when(coverage.previewForDraft(any())).thenReturn(Optional.of(
            new com.example.hms.service.billing.CoverageCalculator.Result(List.of(), new BigDecimal(shown))));
        when(coverage.applyAtIssue(eq(invoice), any())).thenAnswer(call -> {
            invoice.setPayerShareTotal(new BigDecimal(atIssue));
            return invoice.getPayerShareTotal();
        });
        billingInvoiceService.setCoverageService(coverage);
        return invoice;
    }

    private BillingInvoiceRequestDTO.BillingInvoiceRequestDTOBuilder issueAsShown(BillingInvoice invoice, String shown) {
        return editOf().status(InvoiceStatus.SENT).confirmUnpricedLines(true).unpricedLinesReason("Ligne offerte")
            .seenState(com.example.hms.service.billing.InvoiceState.of(invoice, new BigDecimal(shown), List.of()));
    }

    @Test
    void anInvoiceIsNotIssuedWithAnotherSplitThanTheOneShown() {
        BillingInvoice invoice = draftSplit("5600", "1000");
        BillingInvoiceRequestDTO issue = issueAsShown(invoice, "5600").build();
        UUID id = invoice.getId();

        assertThrows(com.example.hms.exception.ConflictException.class,
            () -> billingInvoiceService.updateInvoice(id, issue, Locale.FRENCH));
    }

    /** Another invoice uses up the ceiling after the screen's split was checked: a second preview would pass for it. */
    @Test
    void aShareLeftOnADraftIsTakenOffThenAppliedThenFollowedByItsBordereau() {
        BillingInvoice invoice = draftSplit("5600", "5600");
        com.example.hms.service.billing.InvoiceCoverageService coverage =
            mock(com.example.hms.service.billing.InvoiceCoverageService.class);
        List<com.example.hms.model.InvoicePayerShare> left = List.of(new com.example.hms.model.InvoicePayerShare());
        when(coverage.takeOffDraft(eq(invoice), any())).thenReturn(left);
        billingInvoiceService.setCoverageService(coverage);

        billingInvoiceService.updateInvoice(invoice.getId(), editOf().status(InvoiceStatus.SENT)
            .confirmUnpricedLines(true).unpricedLinesReason("Ligne offerte").build(), Locale.FRENCH);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(coverage);
        order.verify(coverage).takeOffDraft(eq(invoice), any());
        order.verify(coverage).applyAtIssue(eq(invoice), any());
        order.verify(coverage).followReplacement(left, invoice);
    }

    @Test
    void theSplitShownIsComputedOnce() {
        BillingInvoice invoice = draftSplit("5600", "1000");
        com.example.hms.service.billing.InvoiceCoverageService coverage =
            mock(com.example.hms.service.billing.InvoiceCoverageService.class);
        when(coverage.previewForDraft(any())).thenReturn(
            Optional.of(new com.example.hms.service.billing.CoverageCalculator.Result(List.of(), new BigDecimal("5600"))),
            Optional.of(new com.example.hms.service.billing.CoverageCalculator.Result(List.of(), new BigDecimal("1000"))));
        when(coverage.applyAtIssue(eq(invoice), any())).thenAnswer(call -> {
            invoice.setPayerShareTotal(new BigDecimal("1000"));
            return invoice.getPayerShareTotal();
        });
        billingInvoiceService.setCoverageService(coverage);
        BillingInvoiceRequestDTO issue = issueAsShown(invoice, "5600").build();
        UUID id = invoice.getId();

        assertThrows(com.example.hms.exception.ConflictException.class,
            () -> billingInvoiceService.updateInvoice(id, issue, Locale.FRENCH));
    }

    @Test
    void anInvoiceIsIssuedWithTheSplitShown_andWithTheOneItsOwnNewDateGives() {
        BillingInvoice same = draftSplit("5600", "5600.00");
        billingInvoiceService.updateInvoice(same.getId(), issueAsShown(same, "5600").build(), Locale.FRENCH);
        assertEquals(InvoiceStatus.SENT, same.getStatus());

        BillingInvoice redated = draftSplit("5600", "1000");
        billingInvoiceService.updateInvoice(redated.getId(), issueAsShown(redated, "5600")
            .invoiceDate(LocalDate.of(2026, 10, 2)).build(), Locale.FRENCH);
        assertEquals(InvoiceStatus.SENT, redated.getStatus());
    }

    @Test
    void pr7_aCopayAboveThePatientsShareFoldsWhole_theExcessIsTheRefundDue() {
        BillingInvoice[] pair = issuedVisitOf("8500");
        pair[0].setPayerShareTotal(new BigDecimal("5600"));
        pair[1].setTotalAmount(new BigDecimal("3500"));
        pair[1].setAmountPaid(new BigDecimal("3500"));

        billingInvoiceService.creditCheckInCopays(pair[0].getId());

        assertEquals(InvoiceStatus.CANCELLED, pair[1].getStatus());
        assertEquals(InvoiceStatus.PAID, pair[0].getStatus());
        assertEquals(0, new BigDecimal("600").compareTo(com.example.hms.utility.InvoiceBalance.refundDueOf(pair[0])));
    }

    @Test
    void pr7_cancellingAnInvoiceCancelsItsPayerShare() {
        BillingInvoice invoice = existingInvoice(InvoiceStatus.SENT, "0");
        com.example.hms.service.billing.InvoiceCoverageService coverage =
            mock(com.example.hms.service.billing.InvoiceCoverageService.class);
        billingInvoiceService.setCoverageService(coverage);

        billingInvoiceService.updateInvoice(invoice.getId(),
            editOf().status(InvoiceStatus.CANCELLED).cancelReason("Erreur de patient").build(), Locale.FRENCH);

        verify(coverage).cancelWithInvoice(eq(invoice), any());
        verify(coverage, never()).applyAtIssue(any(), any());
    }

    @Test
    void pr7_theMapperSendsTheRealSplit_noHardCodedZeros() {
        BillingInvoice invoice = insuredBc2("1000");
        BillingInvoiceResponseDTO dto = invoiceMapper.toBillingInvoiceResponseDTO(invoice);
        assertEquals(0, new BigDecimal("5600").compareTo(dto.getInsuranceCoverageAmount()));
        assertEquals(0, new BigDecimal("2900").compareTo(dto.getPatientResponsibilityAmount()));
        assertEquals(0, new BigDecimal("1900").compareTo(dto.getBalanceDue()));
    }

    /* PR11-idempotency */
    private BillingInvoice payableInvoiceAt(Hospital hospital) {
        BillingInvoice invoice = payableInvoice(UUID.randomUUID());
        invoice.setHospital(hospital);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentTransactionRepository.saveAndFlush(any(PaymentTransaction.class))).thenAnswer(inv -> inv.getArgument(0));
        return invoice;
    }

    private static Hospital hospitalWithId() {
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        return hospital;
    }

    /** Billing plan PR 11 (QA D2430): a keyed payment stores its key and its hospital on the row. */
    @Test
    void recordStaffPayment_withAKeyStoresTheKeyAndTheHospital_D2430() {
        Hospital hospital = hospitalWithId();
        BillingInvoice invoice = payableInvoiceAt(hospital);
        UUID key = UUID.randomUUID();

        billingInvoiceService.recordStaffPayment(invoice.getId(), new com.example.hms.payload.dto.StaffPaymentRequestDTO(
            new BigDecimal("10"), "CASH", null, null, null, key), UUID.randomUUID(), Locale.FRENCH);

        ArgumentCaptor<PaymentTransaction> row = ArgumentCaptor.forClass(PaymentTransaction.class);
        verify(paymentTransactionRepository).saveAndFlush(row.capture());
        assertEquals(key, row.getValue().getClientRequestId());
        assertEquals(hospital.getId(), row.getValue().getHospitalId());
        verify(paymentTransactionRepository, never()).save(any(PaymentTransaction.class));
    }

    /**
     * Billing plan PR 11 (QA D2430): the answer was lost and the cashier pressed again. The key is already
     * recorded on this invoice for the same amount and method: the invoice is answered, nothing is written, and
     * the invoice's amount paid does not move (even a full-balance payment, which the first press settled).
     */
    @Test
    void recordStaffPayment_replayWithTheSameKeyRecordsNothing_D2430() {
        Hospital hospital = hospitalWithId();
        BillingInvoice invoice = payableInvoiceAt(hospital);
        invoice.setAmountPaid(new BigDecimal("100.00"));
        invoice.setStatus(InvoiceStatus.PAID);
        UUID key = UUID.randomUUID();
        PaymentTransaction first = PaymentTransaction.builder().invoice(invoice).amount(new BigDecimal("100.00"))
            .paymentMethod(com.example.hms.enums.PaymentMethod.CASH).clientRequestId(key).hospitalId(hospital.getId())
            .build();
        when(paymentTransactionRepository.findByHospitalIdAndClientRequestId(hospital.getId(), key))
            .thenReturn(Optional.of(first));

        var answer = billingInvoiceService.recordStaffPayment(invoice.getId(),
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("100"), "cash", null, null, null, key),
            UUID.randomUUID(), Locale.FRENCH);

        assertEquals(invoice.getId().toString(), String.valueOf(answer.getId()));
        assertEquals(0, new BigDecimal("100.00").compareTo(invoice.getAmountPaid()));
        verify(paymentTransactionRepository, never()).save(any(PaymentTransaction.class));
        verify(paymentTransactionRepository, never()).saveAndFlush(any(PaymentTransaction.class));
        verify(invoiceRepository, never()).save(any(BillingInvoice.class));
    }

    /** Billing plan PR 11: the same key for another amount, method or invoice is refused, not answered. */
    @Test
    void recordStaffPayment_theKeyOfAnotherPaymentIsRefused_D2430() {
        Hospital hospital = hospitalWithId();
        BillingInvoice invoice = payableInvoiceAt(hospital);
        BillingInvoice other = payableInvoice(UUID.randomUUID());
        UUID key = UUID.randomUUID();
        PaymentTransaction first = PaymentTransaction.builder().invoice(invoice).amount(new BigDecimal("10.00"))
            .paymentMethod(com.example.hms.enums.PaymentMethod.CASH).clientRequestId(key).build();
        when(paymentTransactionRepository.findByHospitalIdAndClientRequestId(hospital.getId(), key))
            .thenReturn(Optional.of(first));
        UUID invoiceId = invoice.getId();

        for (var changed : List.of(
                new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("20"), "CASH", null, null, null, key),
                new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("10"), "CARD", "TPE-1", null, null, key))) {
            assertThrows(com.example.hms.exception.ConflictException.class,
                () -> billingInvoiceService.recordStaffPayment(invoiceId, changed, null, Locale.FRENCH));
        }
        first.setInvoice(other);
        var same = new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("10"), "CASH", null, null, null, key);
        assertThrows(com.example.hms.exception.ConflictException.class,
            () -> billingInvoiceService.recordStaffPayment(invoiceId, same, null, Locale.FRENCH));
        verify(paymentTransactionRepository, never()).saveAndFlush(any(PaymentTransaction.class));
    }

    /** Billing plan PR 11: without a key nothing changes, and no key lookup is made. */
    @Test
    void recordStaffPayment_withoutAKeyIsUnchanged_D2430() {
        BillingInvoice invoice = payableInvoiceAt(hospitalWithId());
        when(paymentTransactionRepository.save(any(PaymentTransaction.class))).thenAnswer(inv -> inv.getArgument(0));

        billingInvoiceService.recordStaffPayment(invoice.getId(),
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("10"), "CASH", null, null),
            null, Locale.FRENCH);
        billingInvoiceService.recordStaffPayment(invoice.getId(),
            new com.example.hms.payload.dto.StaffPaymentRequestDTO(new BigDecimal("10"), "CASH", null, null),
            null, Locale.FRENCH);

        verify(paymentTransactionRepository, times(2)).save(any(PaymentTransaction.class));
        verify(paymentTransactionRepository, never()).findByHospitalIdAndClientRequestId(any(), any());
        assertEquals(0, new BigDecimal("20").compareTo(invoice.getAmountPaid()));
    }

    /** Billing plan PR 11: the check-in copay row carries the desk's key. */
    @Test
    void recordCheckInCopay_storesTheKey_D2430() {
        Hospital hospital = hospitalWithId();
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        com.example.hms.model.Encounter encounter = new com.example.hms.model.Encounter();
        encounter.setId(UUID.randomUUID());
        encounter.setHospital(hospital);
        encounter.setPatient(patient);
        when(invoiceRepository.saveAndFlush(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentTransactionRepository.saveAndFlush(any(PaymentTransaction.class))).thenAnswer(inv -> inv.getArgument(0));
        UUID key = UUID.randomUUID();

        billingInvoiceService.recordCheckInCopay(encounter, new BigDecimal("1500"),
            com.example.hms.enums.PaymentMethod.CASH, null, null, UUID.randomUUID(), key);

        ArgumentCaptor<PaymentTransaction> row = ArgumentCaptor.forClass(PaymentTransaction.class);
        verify(paymentTransactionRepository).saveAndFlush(row.capture());
        assertEquals(key, row.getValue().getClientRequestId());
        assertEquals(hospital.getId(), row.getValue().getHospitalId());
    }
}
