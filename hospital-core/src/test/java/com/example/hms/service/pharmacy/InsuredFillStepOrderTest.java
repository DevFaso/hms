package com.example.hms.service.pharmacy;

import com.example.hms.enums.PharmacyClaimStatus;
import com.example.hms.enums.PharmacyPaymentMethod;
import com.example.hms.mapper.pharmacy.PharmacyClaimMapper;
import com.example.hms.mapper.pharmacy.PharmacyPaymentMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.User;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.PharmacyClaim;
import com.example.hms.model.pharmacy.PharmacyPayment;
import com.example.hms.payload.dto.pharmacy.PharmacyClaimRequestDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyClaimResponseDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyPaymentRequestDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyPaymentResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.DispenseBillingDeferralRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyClaimRepository;
import com.example.hms.repository.pharmacy.PharmacyPaymentRepository;
import com.example.hms.service.billing.InvoiceCoverageService;
import com.example.hms.service.payment.PaymentReferenceRegistry;
import com.example.hms.service.pharmacy.payment.MobileMoneyGateway;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * QA D4753 (r82): an insured patient's fill is split by one rule, whichever step comes first. Before, the checkout
 * read the insurer share only from a claim or a third-party cover: paid before any claim, the patient was charged
 * the whole price, and the claim made afterwards was refused as « déjà payée ». The checkout, the payment and the
 * claim run here on one {@link FillCoverShare} (the invoice's coverage quote, a 75 % plan), so the two orders are
 * compared on the same figures.
 */
@ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
class InsuredFillStepOrderTest {

    private static final BigDecimal CHARGE = new BigDecimal("300");
    private static final BigDecimal INSURER = new BigDecimal("225");
    private static final BigDecimal PATIENT = new BigDecimal("75");

    private final PharmacyPaymentRepository payments = mock(PharmacyPaymentRepository.class);
    private final PharmacyClaimRepository claims = mock(PharmacyClaimRepository.class);
    private final DispenseRepository dispenses = mock(DispenseRepository.class);
    private final InventoryItemRepository inventory = mock(InventoryItemRepository.class);
    private final PatientRepository patients = mock(PatientRepository.class);
    private final HospitalRepository hospitals = mock(HospitalRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final RoleValidator roles = mock(RoleValidator.class);
    private final InvoiceCoverageService coverage = mock(InvoiceCoverageService.class);
    private final PharmacyPaymentMapper paymentMapper = mock(PharmacyPaymentMapper.class);
    private final PharmacyClaimMapper claimMapper = mock(PharmacyClaimMapper.class);

    private PharmacyPaymentServiceImpl checkout;
    private PharmacyClaimServiceImpl claimDesk;

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID patientId = UUID.randomUUID();
    private final UUID cashierId = UUID.randomUUID();
    private Hospital hospital;
    private Patient patient;
    private Dispense fill;

    /** What was posted and claimed so far on the fill. */
    private BigDecimal paid = BigDecimal.ZERO;
    private BigDecimal claimed = BigDecimal.ZERO;

    @BeforeEach
    void setUp() {
        hospital = new Hospital();
        hospital.setId(hospitalId);
        patient = new Patient();
        patient.setId(patientId);
        Pharmacy pharmacy = new Pharmacy();
        pharmacy.setId(UUID.randomUUID());
        pharmacy.setHospital(hospital);
        MedicationCatalogItem item = new MedicationCatalogItem();
        item.setId(UUID.randomUUID());
        Prescription prescription = new Prescription();
        prescription.setId(UUID.randomUUID());
        fill = new Dispense();
        fill.setId(UUID.randomUUID());
        fill.setPatient(patient);
        fill.setPharmacy(pharmacy);
        fill.setPrescription(prescription);
        fill.setMedicationCatalogItem(item);
        fill.setMedicationName("Métronidazole 500 mg");
        fill.setQuantityDispensed(BigDecimal.TEN);
        fill.setStatus(com.example.hms.enums.DispenseStatus.PENDING);
        InventoryItem stocked = new InventoryItem();
        stocked.setUnitPrice(new BigDecimal("30"));
        lenient().when(inventory.findByPharmacyIdAndMedicationCatalogItemId(pharmacy.getId(), item.getId()))
                .thenReturn(Optional.of(stocked));

        // The patient's plan pays 75 % of the fill, by the invoice's coverage quote.
        lenient().when(coverage.quoteForRecordedPrescription(eq(patientId), eq(hospitalId), any(), any(), any()))
            .thenAnswer(call -> coverage.quoteForPrescription(call.getArgument(0), call.getArgument(1),
                call.getArgument(2), call.getArgument(3), call.getArgument(4)));
        lenient().when(coverage.quoteForPrescription(eq(patientId), eq(hospitalId), any(), any(), any()))
                .thenAnswer(call -> {
                    BigDecimal charge = call.getArgument(3);
                    BigDecimal payer = charge.multiply(new BigDecimal("0.75"));
                    return Optional.of(new InvoiceCoverageService.CoverageQuote(UUID.randomUUID(), "MUT-TEST-A",
                            "Formule Test Essentielle", "MTA-1", null, null, 75, charge, payer,
                            charge.subtract(payer)));
                });

        lenient().when(roles.requireActiveHospitalId()).thenReturn(hospitalId);
        lenient().when(roles.getCurrentUserId()).thenReturn(cashierId);
        lenient().when(roles.canRecordPayerDecision(any(), eq(hospitalId))).thenReturn(true);
        lenient().when(dispenses.findLockedById(fill.getId())).thenReturn(Optional.of(fill));
        lenient().when(patients.findById(patientId)).thenReturn(Optional.of(patient));
        lenient().when(hospitals.findById(hospitalId)).thenReturn(Optional.of(hospital));
        User cashier = new User();
        cashier.setId(cashierId);
        lenient().when(users.findById(cashierId)).thenReturn(Optional.of(cashier));

        lenient().when(payments.sumPostedForDispense(fill.getId())).thenAnswer(call -> paid);
        lenient().when(claims.sumLiveForDispense(fill.getId())).thenAnswer(call -> claimed);
        lenient().when(claims.existsByDispenseIdAndClaimStatusNot(fill.getId(), PharmacyClaimStatus.REJECTED))
                .thenAnswer(call -> claimed.signum() > 0);
        lenient().when(paymentMapper.toEntity(any(), any(), any(), any(), any())).thenAnswer(call -> {
            PharmacyPaymentRequestDTO dto = call.getArgument(0);
            PharmacyPayment payment = new PharmacyPayment();
            payment.setAmount(dto.getAmount());
            payment.setPaymentMethod(dto.getPaymentMethod());
            payment.setDispense(fill);
            payment.setPatient(patient);
            payment.setHospital(hospital);
            return payment;
        });
        lenient().when(payments.save(any())).thenAnswer(call -> {
            PharmacyPayment payment = call.getArgument(0);
            payment.setId(UUID.randomUUID());
            paid = paid.add(payment.getAmount());
            return payment;
        });
        lenient().when(paymentMapper.toResponseDTO(any())).thenReturn(PharmacyPaymentResponseDTO.builder().build());
        lenient().when(claimMapper.toEntity(any(), any(), any(), any())).thenAnswer(call -> PharmacyClaim.builder()
                .amount(call.<PharmacyClaimRequestDTO>getArgument(0).getAmount()).currency("XOF")
                .claimStatus(PharmacyClaimStatus.DRAFT).hospital(hospital).build());
        lenient().when(claims.save(any())).thenAnswer(call -> {
            PharmacyClaim claim = call.getArgument(0);
            claim.setId(UUID.randomUUID());
            claimed = claimed.add(claim.getAmount());
            return claim;
        });
        lenient().when(claimMapper.toResponseDTO(any())).thenReturn(PharmacyClaimResponseDTO.builder().build());

        FillCoverShare share = new FillCoverShare(dispenses, mock(DispenseBillingDeferralRepository.class), inventory,
                payments, claims, coverage, Clock.fixed(Instant.parse("2026-11-28T10:00:00Z"), ZoneOffset.UTC));
        checkout = new PharmacyPaymentServiceImpl(payments, dispenses, patients, hospitals, users, paymentMapper,
                mock(MobileMoneyGateway.class), roles, mock(PharmacyServiceSupport.class), inventory,
                mock(PaymentReferenceRegistry.class), claims);
        checkout.setFillCoverShare(share);
        claimDesk = new PharmacyClaimServiceImpl(claims, dispenses, patients, hospitals, users, claimMapper,
                inventory, payments, roles, mock(PharmacyServiceSupport.class));
        claimDesk.setFillCoverShare(share);
        insurerShareBeforeAnyStep = share.insurerShare(fill, hospitalId);
    }

    private BigDecimal insurerShareBeforeAnyStep;

    private PharmacyPaymentRequestDTO payment(BigDecimal amount) {
        return PharmacyPaymentRequestDTO.builder().dispenseId(fill.getId()).patientId(patientId)
                .hospitalId(hospitalId).paymentMethod(PharmacyPaymentMethod.CASH).amount(amount).currency("XOF")
                .build();
    }

    private PharmacyClaimRequestDTO claim() {
        return PharmacyClaimRequestDTO.builder().dispenseId(fill.getId()).patientId(patientId)
                .hospitalId(hospitalId).currency("XOF").build();
    }

    @Test
    @DisplayName("before any claim, the insurer share is known: 225 of 300, so the checkout asks the patient for 75")
    void theShareIsKnownBeforeAnyClaim() {
        assertThat(insurerShareBeforeAnyStep).isEqualByComparingTo(INSURER);
    }

    @Test
    @DisplayName("the payment first: the whole price is refused, the patient pays 75, then the claim asks 225")
    void paymentFirst() {
        assertThatThrownBy(() -> checkout.createPayment(payment(CHARGE)))
                .extracting("messageKey").isEqualTo("pharmacy.payment.patientShareOnly");
        assertThat(paid).as("nothing was taken").isEqualByComparingTo("0");

        checkout.createPayment(payment(PATIENT));
        claimDesk.createClaim(claim());

        assertThat(paid).isEqualByComparingTo(PATIENT);
        assertThat(claimed).isEqualByComparingTo(INSURER);
    }

    @Test
    @DisplayName("the claim first: the claim asks 225, the whole price is refused, the patient pays 75")
    void claimFirst() {
        claimDesk.createClaim(claim());

        assertThatThrownBy(() -> checkout.createPayment(payment(CHARGE)))
                .extracting("messageKey").isEqualTo("pharmacy.payment.patientShareOnly");
        checkout.createPayment(payment(PATIENT));

        assertThat(paid).isEqualByComparingTo(PATIENT);
        assertThat(claimed).isEqualByComparingTo(INSURER);
    }

    @Test
    @DisplayName("a claim the insurer rejected (none replacing it) leaves the whole price to the patient")
    void aRejectedClaimLeavesTheWholePriceToThePatient() {
        lenient().when(claims.existsByDispenseIdAndClaimStatus(fill.getId(), PharmacyClaimStatus.REJECTED))
                .thenReturn(true);

        checkout.createPayment(payment(CHARGE));

        assertThat(paid).isEqualByComparingTo(CHARGE);
    }
}
