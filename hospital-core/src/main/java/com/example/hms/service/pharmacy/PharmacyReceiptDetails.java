package com.example.hms.service.pharmacy;

import com.example.hms.mapper.pharmacy.DispenseMapper;
import com.example.hms.model.Patient;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.PharmacyPayment;
import com.example.hms.payload.dto.pharmacy.PharmacyReceiptDetailsDTO;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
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
                    .unit(dispense.getUnit());
            pharmacyLines(receipt, dispense.getPharmacy());
        }
        BigDecimal before = previouslyPaid != null && previouslyPaid.signum() > 0 ? previouslyPaid : null;
        receipt.previouslyPaid(before);
        Charged charged = chargedOf(payment, inventoryItemRepository, withPrices);
        if (charged != null) {
            receipt.unitPrice(charged.unitPrice()).lineTotal(charged.lineTotal());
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

    /** The unit price and line total of a payment's fill. */
    public record Charged(BigDecimal unitPrice, BigDecimal lineTotal) {
    }

    /**
     * QA D4186: what the payment charged: the figures kept on it; else, only while it is being recorded
     * ({@code readListPrice}), the pharmacy's list price read now. Null when neither is known.
     */
    public static Charged chargedOf(PharmacyPayment payment, InventoryItemRepository inventoryItemRepository,
                                    boolean readListPrice) {
        if (payment.getChargedUnitPrice() != null && payment.getChargedLineTotal() != null) {
            return new Charged(payment.getChargedUnitPrice(), payment.getChargedLineTotal());
        }
        Dispense dispense = payment.getDispense();
        Pharmacy pharmacy = dispense != null ? dispense.getPharmacy() : null;
        if (!readListPrice || pharmacy == null || dispense.getMedicationCatalogItem() == null
                || dispense.getQuantityDispensed() == null) {
            return null;
        }
        Optional<BigDecimal> unitPrice = PharmacyListPrice.of(pharmacy.getId(),
                dispense.getMedicationCatalogItem().getId(), inventoryItemRepository);
        return unitPrice.map(price -> new Charged(price,
                PharmacyListPrice.amount(price, dispense.getQuantityDispensed()))).orElse(null);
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
