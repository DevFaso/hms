package com.example.hms.service.pharmacy;

import com.example.hms.mapper.pharmacy.DispenseMapper;
import com.example.hms.model.Patient;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.PharmacyPayment;
import com.example.hms.payload.dto.pharmacy.PharmacyReceiptDetailsDTO;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.UUID;

/**
 * QA D2310: the lines of a pharmacy receipt, read from the payment (see {@link PharmacyReceiptDetailsDTO}).
 * Called inside the payment service's transaction: the dispense, pharmacy, patient and cashier are LAZY.
 */
public final class PharmacyReceiptDetails {

    private PharmacyReceiptDetails() {
    }

    /**
     * @param withPrices the payment is being recorded now, so the list price read is the price charged;
     *                   {@code false} on a later read, which prints no price line rather than today's price
     */
    public static PharmacyReceiptDetailsDTO of(PharmacyPayment payment, InventoryItemRepository inventoryItemRepository,
                                               boolean withPrices) {
        return of(payment, inventoryItemRepository, withPrices, false);
    }

    /**
     * QA D4186 (r81): the same receipt, marked as a duplicate when it is read again later. The price lines are the
     * ones kept on the payment ({@code chargedUnitPrice}); only a payment being recorded now, with none kept yet,
     * reads the list price.
     */
    public static PharmacyReceiptDetailsDTO of(PharmacyPayment payment, InventoryItemRepository inventoryItemRepository,
                                               boolean withPrices, boolean duplicate) {
        return of(payment, inventoryItemRepository, withPrices, duplicate, BigDecimal.ZERO);
    }

    /**
     * QA D5040 (r83): the same receipt, with what the patient had already paid on the fill before this payment
     * ({@code previouslyPaid}, « Déjà payé »). Each amount is printed under its real payer: the insurer's share is
     * the one recorded when the payment was taken; for a payment taken before V491 kept it, what the line total
     * leaves once the patient's earlier payments and this one are counted. A top-up after a rejected claim printed
     * the patient's earlier 65 F as « Part de l'assureur ».
     */
    public static PharmacyReceiptDetailsDTO of(PharmacyPayment payment, InventoryItemRepository inventoryItemRepository,
                                               boolean withPrices, boolean duplicate, BigDecimal previouslyPaid) {
        if (payment == null) {
            return null;
        }
        Patient patient = payment.getPatient();
        PharmacyReceiptDetailsDTO.PharmacyReceiptDetailsDTOBuilder receipt = PharmacyReceiptDetailsDTO.builder()
                .patientMrn(mrnOf(payment))
                .patientName(patient != null ? patient.getFullName() : null)
                .patientDateOfBirth(patient != null ? patient.getDateOfBirth() : null)
                .duplicate(duplicate)
                .cashierName(DispenseMapper.displayNameOf(payment.getReceivedByUser()));
        Dispense dispense = payment.getDispense();
        if (dispense != null) {
            receipt.medicationName(dispense.getMedicationName())
                    .quantity(dispense.getQuantityDispensed())
                    .unit(dispense.getUnit())
                    .substitutedFor(substitutedFor(dispense));
            pharmacyLines(receipt, dispense.getPharmacy());
        }
        BigDecimal before = previouslyPaid != null && previouslyPaid.signum() > 0 ? previouslyPaid : null;
        receipt.previouslyPaid(before);
        Charged charged = chargedOf(payment, inventoryItemRepository, withPrices);
        if (charged != null) {
            receipt.unitPrice(priceOfOnePrinted(charged, dispense, inventoryItemRepository))
                    .lineTotal(charged.lineTotal());
        }
        BigDecimal insurerShare = insurerShareOf(payment, charged, before);
        if (insurerShare != null && insurerShare.signum() > 0) {
            receipt.insurerShare(insurerShare);
        }
        return receipt.build();
    }

    private static void pharmacyLines(PharmacyReceiptDetailsDTO.PharmacyReceiptDetailsDTOBuilder receipt,
                                      Pharmacy pharmacy) {
        if (pharmacy == null) {
            return;
        }
        receipt.pharmacyName(pharmacy.getName())
                .pharmacyAddress(addressOf(pharmacy))
                .pharmacyPhone(StringUtils.hasText(pharmacy.getPhoneNumber()) ? pharmacy.getPhoneNumber().trim() : null);
    }

    /**
     * QA D5040: the insurer's share recorded on the payment; for a payment taken before V491 kept it, what the line
     * total leaves once this payment and the patient's earlier ones ({@code before}) are counted.
     */
    private static BigDecimal insurerShareOf(PharmacyPayment payment, Charged charged, BigDecimal before) {
        if (payment.getInsurerShare() != null) {
            return payment.getInsurerShare();
        }
        if (charged == null || payment.getAmount() == null) {
            return null;
        }
        return charged.lineTotal().subtract(payment.getAmount()).subtract(before != null ? before : BigDecimal.ZERO);
    }

    /**
     * R117-D-12: the prescribed product a substituted fill was given in place of, so the receipt names both; null
     * for any other fill, and when the fill is recorded under the order's own name.
     */
    private static String substitutedFor(Dispense dispense) {
        if (!dispense.isSubstitution() || dispense.getPrescription() == null) {
            return null;
        }
        String prescribed = dispense.getPrescription().getMedicationName();
        return StringUtils.hasText(prescribed) && !prescribed.trim().equalsIgnoreCase(
                dispense.getMedicationName() == null ? "" : dispense.getMedicationName().trim())
                ? prescribed.trim() : null;
    }

    /**
     * RT-B-02 (r117): the price of one of what the receipt prints. A fill handed over in packs before its stock was
     * converted to units prints its packs (« 1 boîte de 12 »), and the price charged is per unit since: the receipt
     * printed « 1 boîte de 12 » beside the price of one capsule. Its unit price is the line shared over the packs
     * printed, so quantity × unit price is the line total. Any other fill prints the price charged.
     */
    private static BigDecimal priceOfOnePrinted(Charged charged, Dispense dispense,
                                                InventoryItemRepository inventoryItemRepository) {
        BigDecimal quantity = dispense != null ? dispense.getQuantityDispensed() : null;
        if (quantity == null || quantity.signum() <= 0
                || !PackCountedQuantity.countsPacks(itemOf(dispense, inventoryItemRepository), dispense.getCreatedAt())) {
            return charged.unitPrice();
        }
        return charged.lineTotal().divide(quantity, 2, RoundingMode.HALF_UP);
    }

    /** The pharmacy's stock item of the fill's product, or null. */
    private static InventoryItem itemOf(Dispense dispense, InventoryItemRepository inventoryItemRepository) {
        if (dispense == null || dispense.getPharmacy() == null || dispense.getPharmacy().getId() == null
                || dispense.getMedicationCatalogItem() == null || dispense.getMedicationCatalogItem().getId() == null) {
            return null;
        }
        return inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(dispense.getPharmacy().getId(),
                dispense.getMedicationCatalogItem().getId()).orElse(null);
    }

    /** The unit price (of one unit as the item is priced when the payment is taken) and line total of a fill. */
    public record Charged(BigDecimal unitPrice, BigDecimal lineTotal) {
    }

    /**
     * QA D4186: what the payment charged: the figures kept on it; else, only while it is being recorded
     * ({@code readListPrice}), the pharmacy's list price read now. Null when neither is known.
     *
     * <p>RT-B-02 (r117): the line is the price of one unit times the fill counted in the unit that price is for
     * ({@link DispenseCharge#inUnitsOfToday}): a fill recorded in packs before the item's conversion is 12 capsules,
     * not 1. A payment taken after the conversion kept 1 × the capsule's price as its total while the 12 were
     * charged; that line is read again as 12 × the price, so a receipt reprinted and the gross of a return agree
     * with what was paid ({@link #chargedThePack}).
     */
    public static Charged chargedOf(PharmacyPayment payment, InventoryItemRepository inventoryItemRepository,
                                    boolean readListPrice) {
        Dispense dispense = payment.getDispense();
        if (payment.getChargedUnitPrice() != null && payment.getChargedLineTotal() != null) {
            InventoryItem item = dispense == null || dispense.getQuantityDispensed() == null ? null
                    : itemOf(dispense, inventoryItemRepository);
            // Kept after the conversion on a fill that counts packs: the kept price is one unit's.
            boolean perUnitOfPacks = item != null && PackCountedQuantity.countsPacks(item, dispense.getCreatedAt())
                    && payment.getCreatedAt() != null && !PackCountedQuantity.countsPacks(item, payment.getCreatedAt())
                    && chargedThePack(payment);
            return new Charged(payment.getChargedUnitPrice(), perUnitOfPacks
                    ? PharmacyListPrice.amount(payment.getChargedUnitPrice(), DispenseCharge.inUnitsOfToday(dispense, item))
                    : payment.getChargedLineTotal());
        }
        Pharmacy pharmacy = dispense != null ? dispense.getPharmacy() : null;
        if (!readListPrice || pharmacy == null || dispense.getMedicationCatalogItem() == null
                || dispense.getQuantityDispensed() == null) {
            return null;
        }
        InventoryItem item = itemOf(dispense, inventoryItemRepository);
        Optional<BigDecimal> unitPrice = PharmacyListPrice.of(item);
        return unitPrice.map(price -> new Charged(price,
                PharmacyListPrice.amount(price, DispenseCharge.inUnitsOfToday(dispense, item)))).orElse(null);
    }

    /**
     * Review of #1798: whether the money shows that the pack was charged, not one of its units: what was taken for
     * the fill up to this payment (its amount, the insurer's share and what was paid before) is above the line
     * kept. A fill paid on code that charged one unit for the pack kept that line AND took only it: nothing above
     * the line was taken, the kept figures are what was charged, and its returns and its reprint are read on them.
     * A payment of more than the kept line (whole or in part) can only be of the pack's price.
     */
    private static boolean chargedThePack(PharmacyPayment payment) {
        BigDecimal taken = Objects.requireNonNullElse(payment.getAmount(), BigDecimal.ZERO)
                .add(Objects.requireNonNullElse(payment.getInsurerShare(), BigDecimal.ZERO).max(BigDecimal.ZERO))
                .add(Objects.requireNonNullElse(payment.getPreviouslyPaid(), BigDecimal.ZERO).max(BigDecimal.ZERO));
        return taken.compareTo(payment.getChargedLineTotal()) > 0;
    }

    /** The record number at the paying hospital; never another hospital's. */
    private static String mrnOf(PharmacyPayment payment) {
        Patient patient = payment.getPatient();
        UUID hospitalId = payment.getHospital() != null ? payment.getHospital().getId() : null;
        if (patient == null || hospitalId == null) {
            return null;
        }
        String mrn = patient.getMrnForHospital(hospitalId);
        return StringUtils.hasText(mrn) ? mrn : null;
    }

    /**
     * QA D6204 (r94), scorecard M6: the tax office of the hospital a pharmacy receipt is printed for, so the receipt
     * carries {@link com.example.hms.service.FiscalNotice}'s notice like every other money document. UNKNOWN (the
     * « Document de gestion » notice) when the policy cannot be read: a receipt is never printed with no notice by
     * omission.
     */
    public static com.example.hms.enums.TaxAttachment taxAttachmentOf(
            com.example.hms.service.billing.HospitalBillingPolicyService billingPolicy, UUID hospitalId) {
        return billingPolicy != null ? billingPolicy.taxAttachment(hospitalId)
                : com.example.hms.enums.TaxAttachment.UNKNOWN;
    }

    private static String addressOf(Pharmacy pharmacy) {
        StringJoiner address = new StringJoiner(", ");
        for (String part : new String[] {pharmacy.getAddressLine1(), pharmacy.getAddressLine2(), pharmacy.getCity()}) {
            if (StringUtils.hasText(part)) {
                address.add(part.trim());
            }
        }
        return address.length() == 0 ? null : address.toString();
    }
}
