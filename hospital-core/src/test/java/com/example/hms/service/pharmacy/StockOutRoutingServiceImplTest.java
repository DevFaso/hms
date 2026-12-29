package com.example.hms.service.pharmacy;

import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import com.example.hms.enums.PharmacyType;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.enums.RoutingDecisionStatus;
import com.example.hms.enums.RoutingType;
import com.example.hms.exception.BusinessException;
import com.example.hms.mapper.pharmacy.PrescriptionRoutingMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.User;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.PrescriptionRoutingDecision;
import com.example.hms.payload.dto.pharmacy.RoutingDecisionRequestDTO;
import com.example.hms.payload.dto.pharmacy.RoutingDecisionResponseDTO;
import com.example.hms.payload.dto.pharmacy.StockCheckResultDTO;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyRepository;
import com.example.hms.repository.pharmacy.PrescriptionRoutingDecisionRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@org.junit.jupiter.api.extension.ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
@ExtendWith(MockitoExtension.class)
class StockOutRoutingServiceImplTest {

    @Mock private PrescriptionRepository prescriptionRepository;
    @Mock private com.example.hms.service.pharmacy.partner.PartnerSmsPrivacyGate privacyGate;
    @Mock private PharmacyRepository pharmacyRepository;
    @Mock private InventoryItemRepository inventoryItemRepository;
    @Mock private MedicationCatalogItemRepository medicationCatalogItemRepository;
    @Mock private PrescriptionRoutingDecisionRepository routingDecisionRepository;
    @Mock private com.example.hms.repository.pharmacy.DispenseRepository dispenseRepository;
    @Mock private UserRepository userRepository;
    @Mock private PrescriptionRoutingMapper routingMapper;
    @Mock private RoleValidator roleValidator;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private PharmacyServiceSupport support;
    @Mock private com.example.hms.service.pharmacy.partner.PartnerNotificationChannel partnerChannel;
    @Mock private PrescriberPharmacyNotifier prescriberNotifier;
    @Mock private com.example.hms.service.pharmacy.partner.WithdrawnOrderPartnerHandler withdrawnOrders;

    /** G13: the work-queue claim; exit-path releases are verified where they matter. */
    @Mock private com.example.hms.service.pharmacy.PrescriptionQueueClaimService queueClaimService;

    /** QA D792: real, over an empty stay history, so the guards apply the rule itself. */
    @org.mockito.Spy
    private com.example.hms.service.EndedStayOrderGuard endedStayOrders =
        new com.example.hms.service.EndedStayOrderGuard(mock(com.example.hms.repository.AdmissionRepository.class));

    /** QA D792 (#953 review, round 2): ends an ended-stay order once its hold goes. */

    @Mock private com.example.hms.service.StayOrderDiscontinuation stayOrderDiscontinuation;



    /** QA D899: the real dispense DRUG rule, so the stock check is tested against the matcher the fill uses. */
    @org.mockito.Spy
    private DispenseVerificationService dispenseVerificationService =
        new DispenseVerificationService(java.time.Clock.systemUTC());

    @InjectMocks
    private StockOutRoutingServiceImpl service;

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID prescriptionId = UUID.randomUUID();
    private final UUID medicationId = UUID.randomUUID();
    private final UUID dispensaryId = UUID.randomUUID();
    private final UUID partnerId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    private Hospital hospital;
    private Prescription prescription;
    private Patient patient;
    private User currentUser;
    private MedicationCatalogItem catalogItem;
    private Pharmacy dispensary;
    private Pharmacy partnerPharmacy;

    @BeforeEach
    void setUp() {
        hospital = new Hospital();
        hospital.setId(hospitalId);

        patient = new Patient();
        patient.setId(UUID.randomUUID());

        currentUser = new User();
        currentUser.setId(userId);

        prescription = new Prescription();
        prescription.setId(prescriptionId);
        prescription.setMedicationCode("AMOX500");
        prescription.setMedicationName("Amoxicillin 500mg");
        prescription.setQuantity(BigDecimal.TEN);
        prescription.setPatient(patient);
        prescription.setStatus(PrescriptionStatus.SIGNED);
        prescription.setHospital(hospital);

        catalogItem = MedicationCatalogItem.builder()
                .hospital(hospital)
                .code("AMOX500")
                .nameFr("Amoxicilline 500 mg")
                .genericName("Amoxicillin")
                .build();
        catalogItem.setId(medicationId);

        dispensary = Pharmacy.builder()
                .hospital(hospital)
                .name("Main Dispensary")
                .pharmacyType(PharmacyType.HOSPITAL_DISPENSARY)
                .build();
        dispensary.setId(dispensaryId);

        partnerPharmacy = Pharmacy.builder()
                .hospital(hospital)
                .name("Partner Pharmacy")
                .city("Ouagadougou")
                .phoneNumber("+22670000000")
                .pharmacyType(PharmacyType.PARTNER_PHARMACY)
                .build();
        partnerPharmacy.setId(partnerId);
    }

    @Test
    @DisplayName("checkStock should include partner routing options when stock is insufficient")
    void checkStockShouldIncludePartnerOptionsWhenInsufficient() {
        InventoryItem dispensaryInventory = InventoryItem.builder()
                .pharmacy(dispensary)
                .medicationCatalogItem(catalogItem)
                .quantityOnHand(BigDecimal.ONE)
                .active(true)
                .build();
        InventoryItem partnerInventory = InventoryItem.builder()
                .pharmacy(partnerPharmacy)
                .medicationCatalogItem(catalogItem)
                .quantityOnHand(BigDecimal.valueOf(25))
                .active(true)
                .build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
        when(medicationCatalogItemRepository.findByHospitalIdAndCode(hospitalId, "AMOX500"))
                .thenReturn(Optional.of(catalogItem));
        when(inventoryItemRepository.findByPharmacyHospitalIdAndMedicationCatalogItemIdAndActiveTrue(
                hospitalId, medicationId)).thenReturn(List.of(dispensaryInventory, partnerInventory));
        when(pharmacyRepository.findByHospitalIdAndPharmacyTypeInAndActiveTrue(
                hospitalId, StockOutRoutingServiceImpl.EXTERNAL_PHARMACY_TYPES))
                .thenReturn(List.of(partnerPharmacy));
        when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(partnerId, medicationId))
                .thenReturn(Optional.of(partnerInventory));

        StockCheckResultDTO result = service.checkStock(prescriptionId);

        assertThat(result.getMedicationName()).isEqualTo("Amoxicillin 500mg");
        assertThat(result.getQuantityOnHand()).isEqualByComparingTo(BigDecimal.ONE);
        // QA D913: the page needs the order's quantity to say "1 / 10", not "out of stock".
        assertThat(result.getQuantityRequired()).isEqualByComparingTo(BigDecimal.TEN);
        assertThat(result.isSufficient()).isFalse();
        assertThat(result.getPartnerPharmacies()).hasSize(1);
        assertThat(result.getPartnerPharmacies().get(0).getPharmacyId()).isEqualTo(partnerId);
        assertThat(result.getPartnerPharmacies().get(0).isHasOnFormulary()).isTrue();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"partner", "print", "backOrder"})
    @DisplayName("G15 AC-10: while a fill is prepared, routing elsewhere is a 409 and changes nothing")
    void openPreparationBlocksRouting(String route) {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
        try {
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(dispenseRepository.existsByPrescription_IdAndStatus(prescriptionId,
                    com.example.hms.enums.DispenseStatus.PENDING)).thenReturn(true);
            com.example.hms.enums.PrescriptionStatus before = prescription.getStatus();

            org.assertj.core.api.ThrowableAssert.ThrowingCallable call = switch (route) {
                case "partner" -> () -> service.routeToPartner(prescriptionId, RoutingDecisionRequestDTO.builder()
                        .prescriptionId(prescriptionId).targetPharmacyId(partnerId).build());
                case "print" -> () -> service.printForPatient(prescriptionId);
                default -> () -> service.backOrder(prescriptionId, null);
            };
            assertThatThrownBy(call)
                    .isInstanceOf(com.example.hms.exception.ConflictException.class)
                    .hasMessage("A fill is prepared for this prescription. Hand it over or cancel the preparation first.");
            assertThat(prescription.getStatus()).isEqualTo(before);
            verify(prescriptionRepository, never()).save(any());
            verify(routingDecisionRepository, never()).save(any());
            verify(prescriptionRepository, never()).findById(any());
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    @DisplayName("QA D1282: routeToPartner with no target pharmacy names the field")
    void routeToPartnerWithoutATargetNamesTheField() {
        RoutingDecisionRequestDTO request = RoutingDecisionRequestDTO.builder()
                .prescriptionId(prescriptionId).reason("no stock").build();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.routeToPartner(prescriptionId, request))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .hasFieldOrPropertyWithValue("field", "targetPharmacyId");
    }

    @Test
    @DisplayName("routeToPartner should update prescription and persist a routing decision")
    void routeToPartnerShouldUpdatePrescriptionAndPersistDecision() {
        RoutingDecisionRequestDTO request = RoutingDecisionRequestDTO.builder()
                .prescriptionId(prescriptionId)
                .targetPharmacyId(partnerId)
                .reason("Nearest partner has stock")
                .build();
        PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                .prescription(prescription)
                .targetPharmacy(partnerPharmacy)
                .decidedByUser(currentUser)
                .decidedForPatient(patient)
                .routingType(RoutingType.PARTNER)
                .status(RoutingDecisionStatus.PENDING)
                .build();
        decision.setId(UUID.randomUUID());
        RoutingDecisionResponseDTO response = RoutingDecisionResponseDTO.builder()
                .id(decision.getId())
                .prescriptionId(prescriptionId)
                .routingType("PARTNER")
                .targetPharmacyId(partnerId)
                .status("PENDING")
                .build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(userRepository.findById(userId)).thenReturn(Optional.of(currentUser));
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
        when(pharmacyRepository.findById(partnerId)).thenReturn(Optional.of(partnerPharmacy));
        when(routingMapper.toEntity(eq(request), any())).thenReturn(decision);
        when(routingDecisionRepository.save(decision)).thenReturn(decision);
        when(routingMapper.toResponseDTO(decision)).thenReturn(response);

        RoutingDecisionResponseDTO result = service.routeToPartner(prescriptionId, request);

        assertThat(result.getRoutingType()).isEqualTo("PARTNER");
        assertThat(request.getRoutingType()).isEqualTo(RoutingType.PARTNER);
        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.SENT_TO_PARTNER);
        assertThat(prescription.getPharmacyId()).isEqualTo(partnerId);
        assertThat(prescription.getPharmacyName()).isEqualTo("Partner Pharmacy");
        verify(prescriptionRepository).save(prescription);
        verify(routingDecisionRepository).save(decision);
        // T-40 / G14: patient notified out-of-stock with the partner routing sentence
        verify(support).notifyOutOfStock(prescription, patient,
                PharmacyServiceSupport.OUT_OF_STOCK_PARTNER, "Partner Pharmacy");
        // G13 AC-8/AC-9: routing ends the work-queue claim, ROUTED, by the router as a queue role
        verify(queueClaimService).releaseOnExit(prescription,
                com.example.hms.enums.QueueClaimReleaseReason.ROUTED, userId,
                com.example.hms.enums.QueueClaimExitActor.QUEUE_ROLE);
    }

    @Test
    @DisplayName("confirmPartnerDispense should reject decisions that are not accepted")
    void confirmPartnerDispenseShouldRejectNonAcceptedDecision() {
        PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                .prescription(prescription)
                .targetPharmacy(partnerPharmacy)
                .decidedByUser(currentUser)
                .decidedForPatient(patient)
                .routingType(RoutingType.PARTNER)
                .status(RoutingDecisionStatus.PENDING)
                .build();
        UUID decisionId = UUID.randomUUID();
        decision.setId(decisionId);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(routingDecisionRepository.findById(decisionId)).thenReturn(Optional.of(decision));

        assertThatThrownBy(() -> service.confirmPartnerDispense(decisionId))
                .isInstanceOf(BusinessException.class)
                // QA D1090 class: worded for people, the raw status code is gone from the message.
                .extracting("messageKey").isEqualTo("stock.routing.dispenseNotAccepted");
    }

    @Nested
    @DisplayName("QA D899: the stock check resolves the order the way the dispense does")
    class FreeTextOrderResolution {

        private MedicationCatalogItem amoxicilline;
        private InventoryItem shelf;

        @BeforeEach
        void qaCase() {
            // Prescription de950861: "Amoxicilline", 500 mg, 21 units, no code,
            // no catalog pick, written through POST /prescriptions.
            prescription.setMedicationCode(null);
            prescription.setMedicationCatalogItemId(null);
            prescription.setMedicationName("Amoxicilline");
            prescription.setQuantity(BigDecimal.valueOf(21));
            // A catalog item created in the UI: no formulary code.
            amoxicilline = MedicationCatalogItem.builder()
                    .hospital(hospital)
                    .nameFr("Amoxicilline")
                    .genericName("Amoxicilline")
                    .build();
            amoxicilline.setId(medicationId);
            shelf = InventoryItem.builder()
                    .pharmacy(dispensary)
                    .medicationCatalogItem(amoxicilline)
                    .quantityOnHand(BigDecimal.valueOf(300))
                    .active(true)
                    .build();
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
        }

        @Test
        @DisplayName("a free-text order is in stock when the shelf the fill takes from holds it")
        void freeTextOrderSeesTheShelfTheFillUses() {
            MedicationCatalogItem paracetamol = MedicationCatalogItem.builder()
                    .hospital(hospital).nameFr("Paracetamol 500 mg").genericName("Paracetamol").build();
            paracetamol.setId(UUID.randomUUID());
            InventoryItem otherShelf = InventoryItem.builder()
                    .pharmacy(dispensary).medicationCatalogItem(paracetamol)
                    .quantityOnHand(BigDecimal.valueOf(900)).active(true).build();
            when(inventoryItemRepository.findActiveWithCatalogItemByHospitalId(hospitalId))
                    .thenReturn(List.of(otherShelf, shelf));
            when(inventoryItemRepository.findByPharmacyHospitalIdAndMedicationCatalogItemIdAndActiveTrue(
                    hospitalId, medicationId)).thenReturn(List.of(shelf));

            StockCheckResultDTO result = service.checkStock(prescriptionId);

            assertThat(result.getQuantityOnHand()).isEqualByComparingTo("300");
            assertThat(result.isSufficient()).isTrue();
            assertThat(result.getPartnerPharmacies()).isEmpty();
            // The paracetamol shelf is never counted for an amoxicillin order.
            verify(inventoryItemRepository, never()).findByPharmacyHospitalIdAndMedicationCatalogItemIdAndActiveTrue(
                    hospitalId, paracetamol.getId());
            // And it is the very rule the dispense lot picker filters lots by.
            assertThat(dispenseVerificationService.matchesPrescribedDrug(prescription, amoxicilline)).isTrue();
        }

        @Test
        @DisplayName("the name match folds accents and case, as the DRUG check does")
        void accentedAndCasedNameStillMatches() {
            prescription.setMedicationName("AMOXICILLINE 500 mg gélule");
            // Review of #1336: an order that states a strength matches a shelf item of that strength only.
            amoxicilline.setStrength("500");
            amoxicilline.setStrengthUnit("mg");
            when(inventoryItemRepository.findActiveWithCatalogItemByHospitalId(hospitalId))
                    .thenReturn(List.of(shelf));
            when(inventoryItemRepository.findByPharmacyHospitalIdAndMedicationCatalogItemIdAndActiveTrue(
                    hospitalId, medicationId)).thenReturn(List.of(shelf));

            assertThat(service.checkStock(prescriptionId).getQuantityOnHand()).isEqualByComparingTo("300");
        }

        @Test
        @DisplayName("the catalog item picked at order time wins, without scanning the shelf")
        void pickedCatalogItemComesFirst() {
            prescription.setMedicationName("Clamoxyl");
            prescription.setMedicationCatalogItemId(medicationId);
            when(medicationCatalogItemRepository.findByIdAndHospital_Id(medicationId, hospitalId))
                    .thenReturn(Optional.of(amoxicilline));
            when(inventoryItemRepository.findByPharmacyHospitalIdAndMedicationCatalogItemIdAndActiveTrue(
                    hospitalId, medicationId)).thenReturn(List.of(shelf));

            StockCheckResultDTO result = service.checkStock(prescriptionId);

            assertThat(result.getQuantityOnHand()).isEqualByComparingTo("300");
            verify(inventoryItemRepository, never()).findActiveWithCatalogItemByHospitalId(any());
        }

        @Test
        @DisplayName("a code outside the formulary still resolves by its ATC code, like the DRUG check")
        void codeMatchedByAtc() {
            prescription.setMedicationCode("J01CA04");
            amoxicilline.setAtcCode("J01CA04");
            when(medicationCatalogItemRepository.findByHospitalIdAndCode(hospitalId, "J01CA04"))
                    .thenReturn(Optional.empty());
            when(inventoryItemRepository.findActiveWithCatalogItemByHospitalId(hospitalId))
                    .thenReturn(List.of(shelf));
            when(inventoryItemRepository.findByPharmacyHospitalIdAndMedicationCatalogItemIdAndActiveTrue(
                    hospitalId, medicationId)).thenReturn(List.of(shelf));

            assertThat(service.checkStock(prescriptionId).isSufficient()).isTrue();
        }

        @Test
        @DisplayName("a different drug on the shelf is not stock for this order, and partners are offered")
        void otherDrugIsNotStock() {
            prescription.setMedicationName("Ceftriaxone 1 g");
            when(inventoryItemRepository.findActiveWithCatalogItemByHospitalId(hospitalId))
                    .thenReturn(List.of(shelf));
            when(pharmacyRepository.findByHospitalIdAndPharmacyTypeInAndActiveTrue(
                    hospitalId, StockOutRoutingServiceImpl.EXTERNAL_PHARMACY_TYPES))
                    .thenReturn(List.of(partnerPharmacy));

            StockCheckResultDTO result = service.checkStock(prescriptionId);

            assertThat(result.getQuantityOnHand()).isEqualByComparingTo(BigDecimal.ZERO);
            assertThat(result.isSufficient()).isFalse();
            assertThat(result.getPartnerPharmacies()).singleElement()
                    .satisfies(p -> assertThat(p.isHasOnFormulary()).isFalse());
        }

        @Test
        @DisplayName("an order with no code and no name is never matched to the whole shelf")
        void nothingToMatchOnIsNotInStock() {
            prescription.setMedicationName("  ");
            when(pharmacyRepository.findByHospitalIdAndPharmacyTypeInAndActiveTrue(
                    hospitalId, StockOutRoutingServiceImpl.EXTERNAL_PHARMACY_TYPES)).thenReturn(List.of());

            StockCheckResultDTO result = service.checkStock(prescriptionId);

            assertThat(result.getQuantityOnHand()).isEqualByComparingTo(BigDecimal.ZERO);
            verify(inventoryItemRepository, never()).findActiveWithCatalogItemByHospitalId(any());
        }

        @Test
        @DisplayName("a partner stocking the name-matched item is offered as having it on formulary")
        void partnerFormularyUsesTheResolvedItem() {
            shelf.setQuantityOnHand(BigDecimal.valueOf(5));
            InventoryItem partnerShelf = InventoryItem.builder()
                    .pharmacy(partnerPharmacy).medicationCatalogItem(amoxicilline)
                    .quantityOnHand(BigDecimal.valueOf(40)).active(true).build();
            when(inventoryItemRepository.findActiveWithCatalogItemByHospitalId(hospitalId))
                    .thenReturn(List.of(shelf, partnerShelf));
            when(inventoryItemRepository.findByPharmacyHospitalIdAndMedicationCatalogItemIdAndActiveTrue(
                    hospitalId, medicationId)).thenReturn(List.of(shelf, partnerShelf));
            when(pharmacyRepository.findByHospitalIdAndPharmacyTypeInAndActiveTrue(
                    hospitalId, StockOutRoutingServiceImpl.EXTERNAL_PHARMACY_TYPES))
                    .thenReturn(List.of(partnerPharmacy));
            when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(partnerId, medicationId))
                    .thenReturn(Optional.of(partnerShelf));

            StockCheckResultDTO result = service.checkStock(prescriptionId);

            // Only the hospital dispensary counts as on hand; the partner is an option.
            assertThat(result.getQuantityOnHand()).isEqualByComparingTo("5");
            assertThat(result.getPartnerPharmacies()).singleElement()
                    .satisfies(p -> assertThat(p.isHasOnFormulary()).isTrue());
        }
    }

    @Test
    @DisplayName("checkStock should report sufficient when dispensary stock meets need")
    void checkStockShouldReportSufficient() {
        InventoryItem dispensaryInventory = InventoryItem.builder()
                .pharmacy(dispensary)
                .medicationCatalogItem(catalogItem)
                .quantityOnHand(BigDecimal.valueOf(50))
                .active(true)
                .build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
        when(medicationCatalogItemRepository.findByHospitalIdAndCode(hospitalId, "AMOX500"))
                .thenReturn(Optional.of(catalogItem));
        when(inventoryItemRepository.findByPharmacyHospitalIdAndMedicationCatalogItemIdAndActiveTrue(
                hospitalId, medicationId)).thenReturn(List.of(dispensaryInventory));

        StockCheckResultDTO result = service.checkStock(prescriptionId);

        assertThat(result.isSufficient()).isTrue();
        assertThat(result.getPartnerPharmacies()).isEmpty();
    }

    @Test
    @DisplayName("R117-D-11: 18 bottles of 100 mL cover an order of 100 mL; the shelf is read in the order's unit")
    void bottlesAreComparedInTheOrdersMeasure() {
        stubDispensaryStock(BigDecimal.valueOf(18));
        prescription.setQuantity(BigDecimal.valueOf(100));
        prescription.setQuantityUnit("mL");
        InventoryItem bottles = inventoryItemRepository
                .findByPharmacyHospitalIdAndMedicationCatalogItemIdAndActiveTrue(hospitalId, medicationId).get(0);
        bottles.setUnit("flacon de 100 mL");

        StockCheckResultDTO result = service.checkStock(prescriptionId);

        assertThat(result.isSufficient()).isTrue();
        assertThat(result.getQuantityOnHand()).isEqualByComparingTo("1800");
        assertThat(result.getStores().get(0).quantityOnHand()).as("the store still says what it holds, in its unit")
                .isEqualByComparingTo("18");
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "order {0} mL, {1} bottle(s), controlled by {2}: sufficient {3}")
    @org.junit.jupiter.params.provider.CsvSource({
        "150, 2, nothing, true",
        "150, 2, item,    false",   // the fill refuses 200 mL of a controlled liquid for 150 prescribed
        "150, 2, order,   false",
        "200, 2, item,    true",
        "200, 2, order,   true",
        "200, 1, order,   false",
    })
    @DisplayName("review of #1798: bottles of a controlled liquid cover an order only when whole bottles make it exactly")
    void controlledBottlesCoverOnlyAnExactOrder(String order, String bottles, String controlledBy, boolean covered) {
        stubDispensaryStock(new BigDecimal(bottles));
        prescription.setQuantity(new BigDecimal(order));
        prescription.setQuantityUnit("mL");
        InventoryItem stock = inventoryItemRepository
                .findByPharmacyHospitalIdAndMedicationCatalogItemIdAndActiveTrue(hospitalId, medicationId).get(0);
        stock.setUnit("flacon de 100 mL");
        com.example.hms.service.pharmacy.PrescriptionControlledResolver resolver =
                mock(com.example.hms.service.pharmacy.PrescriptionControlledResolver.class);
        service.setControlledResolver(resolver);
        if ("order".equals(controlledBy)) {
            when(resolver.isControlled(prescription)).thenReturn(true);
        } else if ("item".equals(controlledBy)) {
            catalogItem.setControlled(true);
        }

        StockCheckResultDTO result = service.checkStock(prescriptionId);

        assertThat(result.isSufficient()).isEqualTo(covered);
        assertThat(result.getQuantityOnHand()).as("what is on the shelf is still said")
                .isEqualByComparingTo(new BigDecimal(bottles).multiply(BigDecimal.valueOf(100)));
    }

    @Test
    @DisplayName("R117-D-11 class: 20 tablets do not cover an order of 3 blisters of 10")
    void unitsAreComparedInTheOrdersPacks() {
        stubDispensaryStock(BigDecimal.valueOf(20));
        prescription.setQuantity(BigDecimal.valueOf(3));
        prescription.setQuantityUnit("plaquette");
        InventoryItem tablets = inventoryItemRepository
                .findByPharmacyHospitalIdAndMedicationCatalogItemIdAndActiveTrue(hospitalId, medicationId).get(0);
        tablets.setUnit("comprimé");
        tablets.setPackUnit("plaquette");
        tablets.setUnitsPerPack(10);

        StockCheckResultDTO result = service.checkStock(prescriptionId);

        assertThat(result.isSufficient()).isFalse();
        assertThat(result.getQuantityOnHand()).isEqualByComparingTo("2");
    }

    /** Stubs a dispensary holding {@code onHand} of the order's drug. */
    private void stubDispensaryStock(BigDecimal onHand) {
        InventoryItem dispensaryInventory = InventoryItem.builder()
                .pharmacy(dispensary)
                .medicationCatalogItem(catalogItem)
                .quantityOnHand(onHand)
                .active(true)
                .build();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
        when(medicationCatalogItemRepository.findByHospitalIdAndCode(hospitalId, "AMOX500"))
                .thenReturn(Optional.of(catalogItem));
        when(inventoryItemRepository.findByPharmacyHospitalIdAndMedicationCatalogItemIdAndActiveTrue(
                hospitalId, medicationId)).thenReturn(List.of(dispensaryInventory));
    }

    @Test
    @DisplayName("QA D913: a partially filled order needs only what is still owed")
    void checkStockComparesTheRemainder() {
        // 8 of the 10 prescribed are already handed over; 5 on the shelf cover the 2 owed.
        prescription.setStatus(PrescriptionStatus.PARTIALLY_FILLED);
        when(dispenseRepository.sumQuantityDispensedForPrescription(
                prescriptionId, com.example.hms.repository.pharmacy.DispenseRepository.NOT_A_FILL))
                .thenReturn(BigDecimal.valueOf(8));
        stubDispensaryStock(BigDecimal.valueOf(5));

        StockCheckResultDTO result = service.checkStock(prescriptionId);

        assertThat(result.getQuantityRequired()).isEqualByComparingTo("2");
        assertThat(result.isSufficient()).isTrue();
        assertThat(result.getPartnerPharmacies()).isEmpty();
    }

    @Test
    @DisplayName("QA D913: an order with no quantity and no readable regimen sends no required quantity")
    void checkStockDoesNotInventARequiredQuantity() {
        prescription.setQuantity(null);
        stubDispensaryStock(BigDecimal.ZERO);

        StockCheckResultDTO result = service.checkStock(prescriptionId);

        assertThat(result.getQuantityRequired()).isNull();
        assertThat(result.isSufficient()).isFalse();
    }

    @Test
    @DisplayName("checkStock should throw when prescription belongs to other hospital")
    void checkStockShouldRejectCrossHospital() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        prescription.setHospital(other);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));

        assertThatThrownBy(() -> service.checkStock(prescriptionId))
                .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("routeToPartner should reject non-routable prescription status")
    void routeToPartnerShouldRejectNonRoutableStatus() {
        prescription.setStatus(PrescriptionStatus.DISPENSED);
        RoutingDecisionRequestDTO request = RoutingDecisionRequestDTO.builder()
                .prescriptionId(prescriptionId)
                .targetPharmacyId(partnerId)
                .build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));

        assertThatThrownBy(() -> service.routeToPartner(prescriptionId, request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("not in a routable state");
    }

    @Test
    @DisplayName("QA D792: a SIGNED ward order of an ended stay is not routed, printed or back-ordered")
    void wardOrderOfAnEndedStayIsNotRoutable() {
        com.example.hms.model.Encounter stay = new com.example.hms.model.Encounter();
        stay.setAdmissionId(UUID.randomUUID());
        stay.setStatus(com.example.hms.enums.EncounterStatus.COMPLETED);
        prescription.setEncounter(stay);
        prescription.setStatus(PrescriptionStatus.SIGNED);
        RoutingDecisionRequestDTO request = RoutingDecisionRequestDTO.builder()
                .prescriptionId(prescriptionId)
                .targetPharmacyId(partnerId)
                .build();
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
        String stayEnded = com.example.hms.utility.MessageUtil.resolveOrRaw("pharmacy.prescription.stayEnded");

        assertThatThrownBy(() -> service.routeToPartner(prescriptionId, request))
                .isInstanceOf(BusinessException.class).hasMessage(stayEnded);
        assertThatThrownBy(() -> service.printForPatient(prescriptionId))
                .isInstanceOf(BusinessException.class).hasMessage(stayEnded);
        assertThatThrownBy(() -> service.backOrder(prescriptionId, null))
                .isInstanceOf(BusinessException.class).hasMessage(stayEnded);
        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
        verify(routingDecisionRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D792 (#953 review): any order the ended-stay guard refuses is not routed, printed or back-ordered")
    void anyShapeTheGuardRefusesIsNotRoutable() {
        prescription.setEncounter(null);
        prescription.setStatus(PrescriptionStatus.SIGNED);
        doReturn(true).when(endedStayOrders).endedWithAStay(prescription);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
        String stayEnded = com.example.hms.utility.MessageUtil.resolveOrRaw("pharmacy.prescription.stayEnded");

        assertThatThrownBy(() -> service.printForPatient(prescriptionId))
                .isInstanceOf(BusinessException.class).hasMessage(stayEnded);
        verify(routingDecisionRepository, never()).save(any());
    }

    @Test
    @DisplayName("an order whose SMS dispatch failed reached no pharmacy and can be printed for the patient")
    void transmissionFailedIsRoutable() {
        prescription.setStatus(PrescriptionStatus.TRANSMISSION_FAILED);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(userRepository.findById(userId)).thenReturn(Optional.of(currentUser));
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
        when(routingDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(routingMapper.toResponseDTO(any()))
                .thenReturn(RoutingDecisionResponseDTO.builder().routingType("PRINT").build());

        service.printForPatient(prescriptionId);

        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PRINTED_FOR_PATIENT);
    }

    @Test
    @DisplayName("round 3: a target with no phone number is refused — the offer is an SMS")
    void routeToPartnerShouldRejectTargetWithoutPhone() {
        Pharmacy noPhone = Pharmacy.builder()
                .hospital(hospital)
                .name("Pharmacie sans t\u00e9l\u00e9phone")
                .pharmacyType(PharmacyType.COMMUNITY_PHARMACY)
                .build();
        UUID noPhoneId = UUID.randomUUID();
        noPhone.setId(noPhoneId);
        RoutingDecisionRequestDTO request = RoutingDecisionRequestDTO.builder()
                .prescriptionId(prescriptionId)
                .targetPharmacyId(noPhoneId)
                .build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
        when(pharmacyRepository.findById(noPhoneId)).thenReturn(Optional.of(noPhone));

        assertThatThrownBy(() -> service.routeToPartner(prescriptionId, request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("no phone number");

        // Nothing moved: the prescription is still dispensable in-house.
        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
        verify(routingDecisionRepository, never()).save(any());
        verify(prescriptionRepository, never()).save(any());
        verifyNoInteractions(partnerChannel);
    }

    @Test
    @DisplayName("round 3: a blank phone number counts as none")
    void routeToPartnerShouldRejectTargetWithBlankPhone() {
        partnerPharmacy.setPhoneNumber("   ");
        RoutingDecisionRequestDTO request = RoutingDecisionRequestDTO.builder()
                .prescriptionId(prescriptionId)
                .targetPharmacyId(partnerId)
                .build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
        when(pharmacyRepository.findById(partnerId)).thenReturn(Optional.of(partnerPharmacy));

        assertThatThrownBy(() -> service.routeToPartner(prescriptionId, request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("no phone number");
    }

    @Test
    @DisplayName("G2: a COMMUNITY_PHARMACY is an accepted routing target")
    void routeToPartnerShouldAcceptCommunityPharmacy() {
        Pharmacy community = Pharmacy.builder()
                .hospital(hospital)
                .name("Pharmacie du Quartier")
                .phoneNumber("+22670000002")
                .pharmacyType(PharmacyType.COMMUNITY_PHARMACY)
                .build();
        UUID communityId = UUID.randomUUID();
        community.setId(communityId);
        RoutingDecisionRequestDTO request = RoutingDecisionRequestDTO.builder()
                .prescriptionId(prescriptionId)
                .targetPharmacyId(communityId)
                .build();
        PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                .prescription(prescription)
                .targetPharmacy(community)
                .decidedByUser(currentUser)
                .decidedForPatient(patient)
                .routingType(RoutingType.PARTNER)
                .status(RoutingDecisionStatus.PENDING)
                .build();
        decision.setId(UUID.randomUUID());

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(userRepository.findById(userId)).thenReturn(Optional.of(currentUser));
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
        when(pharmacyRepository.findById(communityId)).thenReturn(Optional.of(community));
        when(routingMapper.toEntity(eq(request), any())).thenReturn(decision);
        when(routingDecisionRepository.save(decision)).thenReturn(decision);
        when(routingMapper.toResponseDTO(decision)).thenReturn(
                RoutingDecisionResponseDTO.builder().id(decision.getId()).status("PENDING").build());

        RoutingDecisionResponseDTO result = service.routeToPartner(prescriptionId, request);

        assertThat(result.getStatus()).isEqualTo("PENDING");
        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.SENT_TO_PARTNER);
        assertThat(prescription.getPharmacyId()).isEqualTo(communityId);
        verify(partnerChannel).sendPrescriptionOffer(decision, prescription, community);
    }

    @Test
    @DisplayName("routeToPartner should reject null target pharmacy")
    void routeToPartnerShouldRejectNullTarget() {
        RoutingDecisionRequestDTO request = RoutingDecisionRequestDTO.builder()
                .prescriptionId(prescriptionId)
                .build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));

        assertThatThrownBy(() -> service.routeToPartner(prescriptionId, request))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Target pharmacy ID");
    }

    @Test
    @DisplayName("routeToPartner should reject non-partner pharmacy")
    void routeToPartnerShouldRejectNonPartnerType() {
        RoutingDecisionRequestDTO request = RoutingDecisionRequestDTO.builder()
                .prescriptionId(prescriptionId)
                .targetPharmacyId(dispensaryId)
                .build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
        when(pharmacyRepository.findById(dispensaryId)).thenReturn(Optional.of(dispensary));

        assertThatThrownBy(() -> service.routeToPartner(prescriptionId, request))
                .isInstanceOf(BusinessException.class)
                // QA D1371 class (changed assertion): the message names the choices, not raw codes.
                .hasMessageContaining("partner pharmacy");
    }

    @Test
    @DisplayName("routeToPartner should reject target pharmacy from other hospital")
    void routeToPartnerShouldRejectCrossHospitalTarget() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        Pharmacy crossHospitalPartner = Pharmacy.builder()
                .hospital(other)
                .pharmacyType(PharmacyType.PARTNER_PHARMACY)
                .build();
        crossHospitalPartner.setId(partnerId);
        RoutingDecisionRequestDTO request = RoutingDecisionRequestDTO.builder()
                .prescriptionId(prescriptionId)
                .targetPharmacyId(partnerId)
                .build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
        when(pharmacyRepository.findById(partnerId)).thenReturn(Optional.of(crossHospitalPartner));

        assertThatThrownBy(() -> service.routeToPartner(prescriptionId, request))
                .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("printForPatient should update status and persist decision")
    void printForPatientShouldSucceed() {
        RoutingDecisionResponseDTO response = RoutingDecisionResponseDTO.builder()
                .routingType("PRINT").build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(userRepository.findById(userId)).thenReturn(Optional.of(currentUser));
        when(routingDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(routingMapper.toResponseDTO(any())).thenReturn(response);

        RoutingDecisionResponseDTO result = service.printForPatient(prescriptionId);

        assertThat(result.getRoutingType()).isEqualTo("PRINT");
        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PRINTED_FOR_PATIENT);
        verify(prescriptionRepository).save(prescription);
        // T-40 / G14: patient notified out-of-stock with the print-for-patient sentence
        verify(support).notifyOutOfStock(prescription, patient,
                PharmacyServiceSupport.OUT_OF_STOCK_PRINT);
        // G13: printing for the patient ends the claim as ROUTED
        verify(queueClaimService).releaseOnExit(prescription,
                com.example.hms.enums.QueueClaimReleaseReason.ROUTED, userId,
                com.example.hms.enums.QueueClaimExitActor.QUEUE_ROLE);
    }

    @Test
    @DisplayName("backOrder should update status and persist decision")
    void backOrderShouldSucceed() {
        RoutingDecisionResponseDTO response = RoutingDecisionResponseDTO.builder()
                .routingType("BACKORDER").build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(userRepository.findById(userId)).thenReturn(Optional.of(currentUser));
        when(routingDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(routingMapper.toResponseDTO(any())).thenReturn(response);

        RoutingDecisionResponseDTO result = service.backOrder(prescriptionId, java.time.LocalDate.now().plusDays(7));

        assertThat(result.getRoutingType()).isEqualTo("BACKORDER");
        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PENDING_STOCK);
        verify(prescriptionRepository).save(prescription);
        // T-40 / G14: patient notified out-of-stock with the dated back-order sentence
        verify(support).notifyOutOfStock(eq(prescription), eq(patient),
                eq(PharmacyServiceSupport.OUT_OF_STOCK_BACKORDER_DATED), contains("-"));
        // G6: the prescriber hears about the back order
        verify(prescriberNotifier).notifyPrescriber(prescription, PrescriptionStatus.PENDING_STOCK);
        // G13 (decision D6): a back order ends the claim, BACK_ORDERED
        verify(queueClaimService).releaseOnExit(prescription,
                com.example.hms.enums.QueueClaimReleaseReason.BACK_ORDERED, userId,
                com.example.hms.enums.QueueClaimExitActor.QUEUE_ROLE);
    }

    @Nested
    @DisplayName("G3: dead-end statuses are routable again")
    class DeadEndStatuses {

        private PrescriptionRoutingDecision pendingBackOrder() {
            PrescriptionRoutingDecision backOrder = PrescriptionRoutingDecision.builder()
                    .prescription(prescription)
                    .routingType(RoutingType.BACKORDER)
                    .status(RoutingDecisionStatus.PENDING)
                    .build();
            backOrder.setId(UUID.randomUUID());
            return backOrder;
        }

        @Test
        @DisplayName("a back-ordered prescription can be re-routed to a partner, and the back order is superseded")
        void pendingStockIsRoutable() {
            prescription.setStatus(PrescriptionStatus.PENDING_STOCK);
            PrescriptionRoutingDecision backOrder = pendingBackOrder();
            RoutingDecisionRequestDTO request = RoutingDecisionRequestDTO.builder()
                    .prescriptionId(prescriptionId).targetPharmacyId(partnerId).build();
            PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                    .prescription(prescription).targetPharmacy(partnerPharmacy)
                    .routingType(RoutingType.PARTNER).status(RoutingDecisionStatus.PENDING).build();
            decision.setId(UUID.randomUUID());

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(currentUser));
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(pharmacyRepository.findById(partnerId)).thenReturn(Optional.of(partnerPharmacy));
            when(routingDecisionRepository.findByPrescriptionIdOrderByDecidedAtDesc(prescriptionId))
                    .thenReturn(List.of(backOrder));
            when(routingMapper.toEntity(eq(request), any())).thenReturn(decision);
            when(routingDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(routingMapper.toResponseDTO(decision))
                    .thenReturn(RoutingDecisionResponseDTO.builder().routingType("PARTNER").build());

            service.routeToPartner(prescriptionId, request);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.SENT_TO_PARTNER);
            assertThat(backOrder.getStatus()).isEqualTo(RoutingDecisionStatus.CANCELLED);
            verify(routingDecisionRepository).save(backOrder);
        }

        @Test
        @DisplayName("a partner-rejected prescription can be printed for the patient")
        void partnerRejectedIsRoutable() {
            prescription.setStatus(PrescriptionStatus.PARTNER_REJECTED);

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(currentUser));
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(routingDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(routingMapper.toResponseDTO(any()))
                    .thenReturn(RoutingDecisionResponseDTO.builder().routingType("PRINT").build());

            service.printForPatient(prescriptionId);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PRINTED_FOR_PATIENT);
        }

        @Test
        @DisplayName("re-routing a partially filled order supersedes the back order waiting for its remainder")
        void partiallyFilledRerouteSupersedesTheBackOrder() {
            prescription.setStatus(PrescriptionStatus.PARTIALLY_FILLED);
            PrescriptionRoutingDecision backOrder = pendingBackOrder();

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(currentUser));
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(routingDecisionRepository.findByPrescriptionIdOrderByDecidedAtDesc(prescriptionId))
                    .thenReturn(List.of(backOrder));
            when(routingDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(routingMapper.toResponseDTO(any()))
                    .thenReturn(RoutingDecisionResponseDTO.builder().routingType("PRINT").build());

            service.printForPatient(prescriptionId);

            assertThat(backOrder.getStatus()).isEqualTo(RoutingDecisionStatus.CANCELLED);
        }

        @Test
        @DisplayName("a partially filled prescription can be back-ordered for the remainder")
        void partiallyFilledIsRoutable() {
            prescription.setStatus(PrescriptionStatus.PARTIALLY_FILLED);

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(currentUser));
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(routingDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(routingMapper.toResponseDTO(any()))
                    .thenReturn(RoutingDecisionResponseDTO.builder().routingType("BACKORDER").build());

            service.backOrder(prescriptionId, null);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PENDING_STOCK);
            verify(prescriberNotifier).notifyPrescriber(prescription, PrescriptionStatus.PENDING_STOCK);
        }

        @Test
        @DisplayName("G3 round 3: an order a partner accepted and never delivered can be re-routed, and that acceptance is superseded")
        void partnerAcceptedIsRoutableAndSupersedesTheAcceptance() {
            prescription.setStatus(PrescriptionStatus.PARTNER_ACCEPTED);
            PrescriptionRoutingDecision accepted = PrescriptionRoutingDecision.builder()
                    .prescription(prescription)
                    .targetPharmacy(partnerPharmacy)
                    .routingType(RoutingType.PARTNER)
                    .status(RoutingDecisionStatus.ACCEPTED)
                    .build();
            accepted.setId(UUID.randomUUID());

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(currentUser));
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(routingDecisionRepository.findByPrescriptionIdOrderByDecidedAtDesc(prescriptionId))
                    .thenReturn(List.of(accepted));
            when(routingDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(routingMapper.toResponseDTO(any()))
                    .thenReturn(RoutingDecisionResponseDTO.builder().routingType("PRINT").build());

            service.printForPatient(prescriptionId);

            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PRINTED_FOR_PATIENT);
            // The original partner can no longer confirm a dispense of an
            // order somebody else is now filling.
            assertThat(accepted.getStatus()).isEqualTo(RoutingDecisionStatus.CANCELLED);
        }

        @Test
        @DisplayName("G3 round 3: a routed partially filled order carries the REMAINDER, not the full prescribed amount")
        void routingCarriesTheRemainingQuantity() {
            prescription.setStatus(PrescriptionStatus.PARTIALLY_FILLED);
            prescription.setQuantity(java.math.BigDecimal.TEN);

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(currentUser));
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
            when(dispenseRepository.sumQuantityDispensedForPrescription(
                    prescriptionId, com.example.hms.repository.pharmacy.DispenseRepository.NOT_A_FILL))
                    .thenReturn(java.math.BigDecimal.valueOf(4));
            when(routingDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(routingMapper.toResponseDTO(any()))
                    .thenReturn(RoutingDecisionResponseDTO.builder().routingType("BACKORDER").build());

            service.backOrder(prescriptionId, null);

            org.mockito.ArgumentCaptor<PrescriptionRoutingDecision> saved =
                    org.mockito.ArgumentCaptor.forClass(PrescriptionRoutingDecision.class);
            verify(routingDecisionRepository).save(saved.capture());
            assertThat(saved.getValue().getRemainingQuantity()).isEqualByComparingTo(java.math.BigDecimal.valueOf(6));
        }

        @Test
        @DisplayName("a prescription still with a partner is NOT re-routable — the partner's reply must land first")
        void sentToPartnerIsNotRoutable() {
            prescription.setStatus(PrescriptionStatus.SENT_TO_PARTNER);
            RoutingDecisionRequestDTO request = RoutingDecisionRequestDTO.builder()
                    .prescriptionId(prescriptionId).targetPharmacyId(partnerId).build();

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));

            assertThatThrownBy(() -> service.routeToPartner(prescriptionId, request))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("not in a routable state");
        }

        @Test
        @DisplayName("a prescription awaiting clarification is NOT routable")
        void pendingClarificationIsNotRoutable() {
            prescription.setStatus(PrescriptionStatus.PENDING_CLARIFICATION);

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));

            assertThatThrownBy(() -> service.backOrder(prescriptionId, null))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("not in a routable state");
        }
    }

    @Test
    @DisplayName("partnerRespond should accept and update statuses")
    void partnerRespondShouldAccept() {
        PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                .prescription(prescription)
                .targetPharmacy(partnerPharmacy)
                .decidedByUser(currentUser)
                .decidedForPatient(patient)
                .routingType(RoutingType.PARTNER)
                .status(RoutingDecisionStatus.PENDING)
                .build();
        UUID decisionId = UUID.randomUUID();
        decision.setId(decisionId);
        RoutingDecisionResponseDTO response = RoutingDecisionResponseDTO.builder()
                .status("ACCEPTED").build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(routingDecisionRepository.findById(decisionId)).thenReturn(Optional.of(decision));
        when(routingDecisionRepository.save(any())).thenReturn(decision);
        when(routingMapper.toResponseDTO(decision)).thenReturn(response);

        RoutingDecisionResponseDTO result = service.partnerRespond(decisionId, true);

        assertThat(result.getStatus()).isEqualTo("ACCEPTED");
        assertThat(decision.getStatus()).isEqualTo(RoutingDecisionStatus.ACCEPTED);
        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PARTNER_ACCEPTED);
        // G6: the prescriber hears about the partner's answer
        verify(prescriberNotifier).notifyPrescriber(prescription, PrescriptionStatus.PARTNER_ACCEPTED);
    }

    @Test
    @DisplayName("partnerRespond should reject and update statuses")
    void partnerRespondShouldReject() {
        PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                .prescription(prescription)
                .targetPharmacy(partnerPharmacy)
                .decidedByUser(currentUser)
                .decidedForPatient(patient)
                .routingType(RoutingType.PARTNER)
                .status(RoutingDecisionStatus.PENDING)
                .build();
        UUID decisionId = UUID.randomUUID();
        decision.setId(decisionId);
        RoutingDecisionResponseDTO response = RoutingDecisionResponseDTO.builder()
                .status("REJECTED").build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(routingDecisionRepository.findById(decisionId)).thenReturn(Optional.of(decision));
        when(routingDecisionRepository.save(any())).thenReturn(decision);
        when(routingMapper.toResponseDTO(decision)).thenReturn(response);
        prescription.setPharmacyId(partnerId);
        prescription.setPharmacyName("Partner Pharmacy");
        prescription.setPharmacyContact("+22670000000");
        prescription.setPharmacyAddress("Rue 12");

        service.partnerRespond(decisionId, false);

        assertThat(decision.getStatus()).isEqualTo(RoutingDecisionStatus.REJECTED);
        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PARTNER_REJECTED);
        verify(prescriberNotifier).notifyPrescriber(prescription, PrescriptionStatus.PARTNER_REJECTED);
        // The refusing partner is no longer the order's pharmacy: the queue groups it in-house.
        assertThat(prescription.getPharmacyId()).isNull();
        assertThat(prescription.getPharmacyName()).isNull();
        assertThat(prescription.getPharmacyContact()).isNull();
        assertThat(prescription.getPharmacyAddress()).isNull();
    }

    @Test
    @DisplayName("partnerRespond should reject non-PARTNER routing type")
    void partnerRespondShouldRejectNonPartnerRoutingType() {
        PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                .prescription(prescription)
                .routingType(RoutingType.PRINT)
                .status(RoutingDecisionStatus.PENDING)
                .build();
        UUID decisionId = UUID.randomUUID();
        decision.setId(decisionId);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(routingDecisionRepository.findById(decisionId)).thenReturn(Optional.of(decision));

        assertThatThrownBy(() -> service.partnerRespond(decisionId, true))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("PARTNER routing");
    }

    @Test
    @DisplayName("confirmPartnerDispense should update status when accepted")
    void confirmPartnerDispenseShouldSucceed() {
        PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                .prescription(prescription)
                .targetPharmacy(partnerPharmacy)
                .routingType(RoutingType.PARTNER)
                .status(RoutingDecisionStatus.ACCEPTED)
                .build();
        UUID decisionId = UUID.randomUUID();
        decision.setId(decisionId);
        RoutingDecisionResponseDTO response = RoutingDecisionResponseDTO.builder()
                .status("COMPLETED").build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(routingDecisionRepository.findById(decisionId)).thenReturn(Optional.of(decision));
        when(routingDecisionRepository.save(any())).thenReturn(decision);
        when(routingMapper.toResponseDTO(decision)).thenReturn(response);

        service.confirmPartnerDispense(decisionId);

        assertThat(decision.getStatus()).isEqualTo(RoutingDecisionStatus.COMPLETED);
        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PARTNER_DISPENSED);
        verify(prescriberNotifier).notifyPrescriber(prescription, PrescriptionStatus.PARTNER_DISPENSED);
        // G13 rule 4: the unlocked partner writers never touch the claim
        verifyNoInteractions(queueClaimService);
    }

    @Test
    @DisplayName("confirmPartnerDispense refuses to overwrite an open clarification")
    void confirmPartnerDispenseRefusesWhileAwaitingClarification() {
        PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                .prescription(prescription)
                .targetPharmacy(partnerPharmacy)
                .routingType(RoutingType.PARTNER)
                .status(RoutingDecisionStatus.ACCEPTED)
                .build();
        UUID decisionId = UUID.randomUUID();
        decision.setId(decisionId);
        prescription.setStatus(PrescriptionStatus.PENDING_CLARIFICATION);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(routingDecisionRepository.findById(decisionId)).thenReturn(Optional.of(decision));

        assertThatThrownBy(() -> service.confirmPartnerDispense(decisionId))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("awaiting the prescriber's clarification");
        assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.PENDING_CLARIFICATION);
    }

    @Nested
    @DisplayName("partnerNoShow (G3 round 4: the explicit in-house exit)")
    class PartnerNoShow {

        private PrescriptionRoutingDecision accepted() {
            PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                    .prescription(prescription)
                    .targetPharmacy(partnerPharmacy)
                    .routingType(RoutingType.PARTNER)
                    .status(RoutingDecisionStatus.ACCEPTED)
                    .reason("Nearest partner has stock")
                    .build();
            decision.setId(UUID.randomUUID());
            return decision;
        }

        @Test
        @DisplayName("cancels the acceptance with the reason and returns the order to SIGNED")
        void happyPath() {
            PrescriptionRoutingDecision decision = accepted();
            prescription.setStatus(PrescriptionStatus.PARTNER_ACCEPTED);
            prescription.setPharmacyId(partnerId);
            prescription.setPharmacyName("Partner Pharmacy");
            prescription.setPharmacyContact("+22670000000");

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(routingDecisionRepository.findById(decision.getId())).thenReturn(Optional.of(decision));
            when(routingDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(routingMapper.toResponseDTO(decision))
                    .thenReturn(RoutingDecisionResponseDTO.builder().status("CANCELLED").build());

            service.partnerNoShow(decision.getId(), "  Patient waited two days, nothing delivered ");

            assertThat(decision.getStatus()).isEqualTo(RoutingDecisionStatus.CANCELLED);
            // The fact is a column the client translates, never an English
            // sentence: a composed "Partner no-show: " reached French and
            // Spanish prescribers in English, and stored text cannot be
            // translated at render time. The routing reason stays as it was.
            assertThat(decision.isPartnerNoShow()).isTrue();
            assertThat(decision.getNoShowReason()).isEqualTo("Patient waited two days, nothing delivered");
            assertThat(decision.getReason()).isEqualTo("Nearest partner has stock");
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.SIGNED);
            assertThat(prescription.getPharmacyId()).isNull();
            assertThat(prescription.getPharmacyName()).isNull();
            verify(prescriptionRepository).save(prescription);
            // G13 rule 4 / decision D13: a no-show keeps the claim
            verifyNoInteractions(queueClaimService);
        }

        @Test
        @DisplayName("the pharmacist's own words are kept exactly as typed, whatever they contain")
        void keepsTheWordsAsTyped() {
            PrescriptionRoutingDecision decision = accepted();
            prescription.setStatus(PrescriptionStatus.PARTNER_ACCEPTED);

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(routingDecisionRepository.findById(decision.getId())).thenReturn(Optional.of(decision));
            when(routingDecisionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            when(routingMapper.toResponseDTO(decision))
                    .thenReturn(RoutingDecisionResponseDTO.builder().status("CANCELLED").build());

            service.partnerNoShow(decision.getId(), "[PARTNER_NO_SHOW] nobody there | Partner no-show: x");

            // Nothing in the words is an encoding any more, so nothing is quoted.
            assertThat(decision.getNoShowReason()).isEqualTo("[PARTNER_NO_SHOW] nobody there | Partner no-show: x");
            assertThat(decision.getReason()).isEqualTo("Nearest partner has stock");
        }

        @Test
        @DisplayName("refuses words longer than their column rather than cutting them")
        void refusesOverlongWords() {
            PrescriptionRoutingDecision decision = accepted();
            prescription.setStatus(PrescriptionStatus.PARTNER_ACCEPTED);

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(routingDecisionRepository.findById(decision.getId())).thenReturn(Optional.of(decision));

            String tooLong = "x".repeat(1025);
            UUID decisionId = decision.getId();
            assertThatThrownBy(() -> service.partnerNoShow(decisionId, tooLong))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("at least 1 characters");
            assertThat(decision.getStatus()).isEqualTo(RoutingDecisionStatus.ACCEPTED);
            assertThat(decision.isPartnerNoShow()).isFalse();
            verify(prescriptionRepository, never()).save(any());
        }

        @Test
        @DisplayName("refuses a decision that is not an acceptance")
        void refusesNonAccepted() {
            PrescriptionRoutingDecision decision = accepted();
            decision.setStatus(RoutingDecisionStatus.PENDING);

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(routingDecisionRepository.findById(decision.getId())).thenReturn(Optional.of(decision));

            assertThatThrownBy(() -> service.partnerNoShow(decision.getId(), "never came"))
                    .isInstanceOf(BusinessException.class)
                    // QA D1090 class: the status is passed as its label, never the raw code.
                    .satisfies(e -> {
                        assertThat(((BusinessException) e).getMessageKey()).isEqualTo("stock.routing.noShowNotAccepted");
                        assertThat(((BusinessException) e).getArgs()).doesNotContain("PENDING");
                    });
            verify(prescriptionRepository, never()).save(any());
        }

        @Test
        @DisplayName("refuses a blank reason — this cancels a partner's claim")
        void refusesBlankReason() {
            PrescriptionRoutingDecision decision = accepted();

            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(routingDecisionRepository.findById(decision.getId())).thenReturn(Optional.of(decision));

            assertThatThrownBy(() -> service.partnerNoShow(decision.getId(), "   "))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("reason");
        }

        @Test
        @DisplayName("a decision at another hospital is 404, not 403")
        void crossTenantIs404() {
            PrescriptionRoutingDecision decision = accepted();

            when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
            when(routingDecisionRepository.findById(decision.getId())).thenReturn(Optional.of(decision));

            assertThatThrownBy(() -> service.partnerNoShow(decision.getId(), "never came"))
                    .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        }

        @Test
        @DisplayName("a global-view super-admin is refused: cancelling a partner's claim is a write")
        void globalViewSuperAdminIsRefused() {
            PrescriptionRoutingDecision decision = accepted();
            prescription.setStatus(PrescriptionStatus.PARTNER_ACCEPTED);

            // Reading across tenants is what global view is for; acting on one
            // hospital's order is not. The refusal is what happened before too
            // — as a 500 from the unguarded dereference. Only its shape changes.
            when(roleValidator.requireActiveHospitalId()).thenReturn(null);
            when(routingDecisionRepository.findById(decision.getId())).thenReturn(Optional.of(decision));

            assertThatThrownBy(() -> service.partnerNoShow(decision.getId(), "never came"))
                    .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
            assertThat(decision.getStatus()).isEqualTo(RoutingDecisionStatus.ACCEPTED);
            verify(prescriptionRepository, never()).save(any());
        }
    }

    @Nested
    @DisplayName("a super-admin in GLOBAL view has no hospital — the read is unscoped, not a 500")
    class GlobalViewReads {

        @Test
        @DisplayName("listByPrescription answers instead of dereferencing a null hospital")
        void listByPrescriptionUnscoped() {
            org.springframework.data.domain.Pageable pageable =
                    org.springframework.data.domain.PageRequest.of(0, 10);
            PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                    .prescription(prescription)
                    .build();
            RoutingDecisionResponseDTO dto = RoutingDecisionResponseDTO.builder().build();

            when(roleValidator.requireActiveHospitalId()).thenReturn(null);
            when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
            when(routingDecisionRepository.findByPrescriptionId(prescriptionId, pageable))
                    .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of(decision)));
            when(routingMapper.toResponseDTO(decision)).thenReturn(dto);

            assertThat(service.listByPrescription(prescriptionId, pageable).getContent())
                    .containsExactly(dto);
        }

        @Test
        @DisplayName("checkStock asks the ORDER's hospital, not the caller's empty scope")
        void checkStockUsesTheOrdersHospital() {
            // Passing a null scope down would have answered "0 on hand, no
            // partner pharmacies" with confidence — a wrong clinical answer
            // the page then offers a back order on.
            when(roleValidator.requireActiveHospitalId()).thenReturn(null);
            when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
            when(medicationCatalogItemRepository.findByHospitalIdAndCode(hospitalId, "AMOX500"))
                    .thenReturn(Optional.of(catalogItem));
            when(inventoryItemRepository
                    .findByPharmacyHospitalIdAndMedicationCatalogItemIdAndActiveTrue(
                            hospitalId, catalogItem.getId()))
                    .thenReturn(java.util.List.of());
            when(pharmacyRepository.findByHospitalIdAndPharmacyTypeInAndActiveTrue(
                    eq(hospitalId), any())).thenReturn(java.util.List.of(partnerPharmacy));

            StockCheckResultDTO result = service.checkStock(prescriptionId);

            assertThat(result.getPartnerPharmacies()).hasSize(1);
            verify(medicationCatalogItemRepository).findByHospitalIdAndCode(hospitalId, "AMOX500");
        }

        @Test
        @DisplayName("checkStock refuses a hospital-less order rather than reporting zeros")
        void checkStockRefusesAHospitalLessOrder() {
            prescription.setHospital(null);

            when(roleValidator.requireActiveHospitalId()).thenReturn(null);
            when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));

            assertThatThrownBy(() -> service.checkStock(prescriptionId))
                    .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        }

        @Test
        @DisplayName("a write is still refused without a hospital, as a 404 rather than a 500")
        void writesStillNeedAHospital() {
            // No claim stub: the write helper refuses on the missing hospital
            // before anything asks whether this is a real super-admin.
            when(roleValidator.requireActiveHospitalId()).thenReturn(null);

            assertThatThrownBy(() -> service.printForPatient(prescriptionId))
                    .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
            assertThatThrownBy(() -> service.backOrder(prescriptionId, null))
                    .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
            verify(prescriptionRepository, never()).save(any());
        }

        @Test
        @DisplayName("listByPatient answers instead of dereferencing a null hospital")
        void listByPatientUnscoped() {
            org.springframework.data.domain.Pageable pageable =
                    org.springframework.data.domain.PageRequest.of(0, 10);
            PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                    .prescription(prescription)
                    .build();
            RoutingDecisionResponseDTO dto = RoutingDecisionResponseDTO.builder().build();

            when(roleValidator.requireActiveHospitalId()).thenReturn(null);
            when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
            when(routingDecisionRepository.findByDecidedForPatientId(patient.getId(), pageable))
                    .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of(decision)));
            when(routingMapper.toResponseDTO(decision)).thenReturn(dto);

            assertThat(service.listByPatient(patient.getId(), pageable).getContent()).containsExactly(dto);
        }

        @Test
        @DisplayName("a null hospital WITHOUT the JWT claim is refused, not served cross-tenant")
        void inflatedAuthoritiesDoNotEarnAnUnscopedRead() {
            // requireActiveHospitalId also returns null from its step-4
            // fallback on the AUTHORITIES, and RoleValidator's own Javadoc
            // warns those can be inflated by an impersonation context. Before
            // this PR that principal hit the dereference and got a 500, which
            // blocked the read by accident; serving them another tenant's
            // routing history instead would be an escalation.
            org.springframework.data.domain.Pageable pageable =
                    org.springframework.data.domain.PageRequest.of(0, 10);

            when(roleValidator.requireActiveHospitalId()).thenReturn(null);
            when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(false);
            when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));

            assertThatThrownBy(() -> service.listByPrescription(prescriptionId, pageable))
                    .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        }
    }

    @Test
    @DisplayName("listByPrescription should enforce scope and map")
    void listByPrescriptionShouldMap() {
        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(0, 10);
        PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                .prescription(prescription)
                .build();
        RoutingDecisionResponseDTO dto = RoutingDecisionResponseDTO.builder().build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findById(prescriptionId)).thenReturn(Optional.of(prescription));
        when(routingDecisionRepository.findByPrescriptionId(prescriptionId, pageable))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(decision)));
        when(routingMapper.toResponseDTO(decision)).thenReturn(dto);

        org.springframework.data.domain.Page<RoutingDecisionResponseDTO> page =
                service.listByPrescription(prescriptionId, pageable);
        assertThat(page.getContent()).hasSize(1);
    }

    @Test
    @DisplayName("listByPatient should enforce scope and map")
    void listByPatientShouldMap() {
        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(0, 10);
        UUID patientQueryId = UUID.randomUUID();
        PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                .prescription(prescription)
                .build();
        RoutingDecisionResponseDTO dto = RoutingDecisionResponseDTO.builder().build();

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(routingDecisionRepository.findByDecidedForPatientIdAndPrescription_Hospital_Id(patientQueryId, hospitalId, pageable))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(decision)));
        when(routingMapper.toResponseDTO(decision)).thenReturn(dto);

        org.springframework.data.domain.Page<RoutingDecisionResponseDTO> page =
                service.listByPatient(patientQueryId, pageable);
        assertThat(page.getContent()).hasSize(1);
    }

    @Nested
    @DisplayName("a withdrawn order stays withdrawn on the pharmacist's partner endpoints")
    class WithdrawnOrder {

        private PrescriptionRoutingDecision partnerDecision(RoutingDecisionStatus status) {
            PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                    .prescription(prescription)
                    .targetPharmacy(partnerPharmacy)
                    .decidedForPatient(patient)
                    .routingType(RoutingType.PARTNER)
                    .status(status)
                    .build();
            decision.setId(UUID.randomUUID());
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(routingDecisionRepository.findById(decision.getId())).thenReturn(Optional.of(decision));
            return decision;
        }

        private void withdraw(PrescriptionStatus status) {
            prescription.setStatus(status);
            prescription.setPharmacyId(partnerId);
            prescription.setPharmacyName("Partner Pharmacy");
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(value = PrescriptionStatus.class, names = {"CANCELLED", "DISCONTINUED"})
        @DisplayName("confirmPartnerDispense records and raises it, keeps the status, texts no patient")
        void confirmDispense(PrescriptionStatus withdrawn) {
            withdraw(withdrawn);
            PrescriptionRoutingDecision decision = partnerDecision(RoutingDecisionStatus.ACCEPTED);

            service.confirmPartnerDispense(decision.getId());

            verify(withdrawnOrders).recordDispenseOfWithdrawn(eq(decision), eq(prescription), anyString());
            assertThat(prescription.getStatus()).isEqualTo(withdrawn);
            verify(prescriptionRepository, never()).save(any());
            verify(partnerChannel, never()).notifyPatientDispensed(any(), any(), any());
            verifyNoInteractions(prescriberNotifier);
        }

        /** The order is a ward order of a stay that has ended: the discontinuation ends it. */
        private void endsWithItsStay() {
            when(stayOrderDiscontinuation.discontinueIfStayEnded(eq(prescription), any(), anyString()))
                    .thenAnswer(inv -> {
                        prescription.setStatus(PrescriptionStatus.DISCONTINUED);
                        return true;
                    });
        }

        @Test
        @DisplayName("QA D792 (#953 review, round 2): a no-show on a ward order of an ended stay ends it, "
                + "never back to SIGNED in the queue")
        void noShowOnAnEndedStayOrderEndsIt() {
            prescription.setStatus(PrescriptionStatus.PARTNER_ACCEPTED);
            PrescriptionRoutingDecision decision = partnerDecision(RoutingDecisionStatus.ACCEPTED);
            endsWithItsStay();

            service.partnerNoShow(decision.getId(), "never came");

            verify(stayOrderDiscontinuation).discontinueIfStayEnded(eq(prescription), any(), eq("Partner no-show"));
            verify(withdrawnOrders).closeOffer(eq(decision), eq(prescription), anyString());
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISCONTINUED);
            assertThat(decision.isPartnerNoShow()).isTrue();
        }

        @Test
        @DisplayName("QA D792 (#953 review, round 2): a partner refusal of a ward order of an ended stay ends it, "
                + "never PARTNER_REJECTED in the queue")
        void refusalOfAnEndedStayOrderEndsIt() {
            prescription.setStatus(PrescriptionStatus.SENT_TO_PARTNER);
            PrescriptionRoutingDecision decision = partnerDecision(RoutingDecisionStatus.PENDING);
            endsWithItsStay();

            service.partnerRespond(decision.getId(), false);

            verify(withdrawnOrders).closeOffer(eq(decision), eq(prescription), anyString());
            assertThat(prescription.getStatus()).isEqualTo(PrescriptionStatus.DISCONTINUED);
            verifyNoInteractions(prescriberNotifier);
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(value = PrescriptionStatus.class, names = {"CANCELLED", "DISCONTINUED"})
        @DisplayName("partnerNoShow closes the offer and never requeues the order")
        void noShow(PrescriptionStatus withdrawn) {
            withdraw(withdrawn);
            PrescriptionRoutingDecision decision = partnerDecision(RoutingDecisionStatus.ACCEPTED);

            service.partnerNoShow(decision.getId(), "never came");

            verify(withdrawnOrders).closeOffer(eq(decision), eq(prescription), anyString());
            assertThat(decision.isPartnerNoShow()).isTrue();
            assertThat(decision.getNoShowReason()).isEqualTo("never came");
            assertThat(prescription.getStatus()).isEqualTo(withdrawn);
            assertThat(prescription.getPharmacyId()).isEqualTo(partnerId);
            verify(prescriptionRepository, never()).save(any());
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(value = PrescriptionStatus.class, names = {"CANCELLED", "DISCONTINUED"})
        @DisplayName("partnerRespond closes a still-open offer and moves nothing")
        void respond(PrescriptionStatus withdrawn) {
            withdraw(withdrawn);
            PrescriptionRoutingDecision decision = partnerDecision(RoutingDecisionStatus.PENDING);

            service.partnerRespond(decision.getId(), true);

            verify(withdrawnOrders).closeOffer(eq(decision), eq(prescription), anyString());
            assertThat(prescription.getStatus()).isEqualTo(withdrawn);
            assertThat(prescription.getPharmacyId()).isEqualTo(partnerId);
            verify(prescriptionRepository, never()).save(any());
            verify(partnerChannel, never()).notifyPatientAccepted(any(), any(), any());
            verifyNoInteractions(prescriberNotifier);
        }
    }

    @Test
    @DisplayName("a pharmacist cannot record a partner's acceptance of a held order; a refusal stays open")
    void partnerRespondRefusesAcceptingAHeldOrder() {
        PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                .prescription(prescription)
                .targetPharmacy(partnerPharmacy)
                .decidedByUser(currentUser)
                .decidedForPatient(patient)
                .routingType(RoutingType.PARTNER)
                .status(RoutingDecisionStatus.PENDING)
                .build();
        UUID decisionId = UUID.randomUUID();
        decision.setId(decisionId);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(routingDecisionRepository.findById(decisionId)).thenReturn(Optional.of(decision));
        com.example.hms.service.support.OrderReviewHoldGuard.useHolds((type, id) -> true);
        try {
            assertThatThrownBy(() -> service.partnerRespond(decisionId, true))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
            assertThat(decision.getStatus()).isEqualTo(RoutingDecisionStatus.PENDING);
        } finally {
            com.example.hms.service.support.OrderReviewHoldGuard.useHolds(null);
        }
    }

    /** Review: the offer to a partner names the item's strength; an order whose name states another is not sent. */
    @Test
    void routeToPartnerRefusesAnOrderWhoseNameStatesAnotherStrengthThanItsItem() {
        com.example.hms.model.medication.MedicationCatalogItem tablet =
            new com.example.hms.model.medication.MedicationCatalogItem();
        tablet.setId(UUID.randomUUID());
        tablet.setNameFr("Paracétamol");
        tablet.setGenericName("Paracétamol");
        tablet.setStrength("500");
        tablet.setStrengthUnit("mg");
        prescription.setMedicationName("Paracétamol 1 g");
        prescription.setMedicationCatalogItemId(tablet.getId());
        org.mockito.Mockito.doReturn(tablet).when(dispenseVerificationService).prescribedItemOf(any());
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(prescriptionRepository.findByIdAndHospitalIdForUpdate(eq(prescriptionId), any())).thenReturn(Optional.of(prescription));
        RoutingDecisionRequestDTO request = RoutingDecisionRequestDTO.builder()
                .prescriptionId(prescriptionId).targetPharmacyId(partnerId).reason("Nearest partner has stock").build();

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.routeToPartner(prescriptionId, request))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .extracting("messageKey").isEqualTo("pharmacy.r7.nameStrengthConflict");
        org.mockito.Mockito.verify(routingDecisionRepository, org.mockito.Mockito.never()).save(any());
    }
}
