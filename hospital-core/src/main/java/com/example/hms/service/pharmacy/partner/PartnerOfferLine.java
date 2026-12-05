package com.example.hms.service.pharmacy.partner;

import com.example.hms.model.Prescription;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.service.i18n.NotificationLocales;
import com.example.hms.service.pharmacy.FillAccounting;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/**
 * K4-M3 rule (c): the only text a partner pharmacy's offer SMS carries about the prescription — the medicine,
 * its strength, its form and the quantity. Nothing else.
 *
 * <p>This is the one class that reads a prescription to write a third-party SMS, and it reads only those
 * four facts. Never the patient (no name, no initials), never an allergy or the prescriber's override
 * reason, never a diagnosis, never the instructions or a note (free text, where any of those can be
 * written). Allergies and the override note travel on the printed ordonnance the patient hands over.
 * {@code ThirdPartySmsMinimisationGuardTest} holds this class to that by reading its source.
 */
@Component
@RequiredArgsConstructor
public class PartnerOfferLine {

    /** A free-text dose sent on the SMS: a number and a unit of strength, nothing else. */
    static final Pattern NUMERIC_STRENGTH = Pattern.compile(
        "^\\d+(?:[.,]\\d+)?\\s*(?:mg|g|mcg|µg|ug|ml|ui|iu|%)$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** The quantity units an offer SMS may name. */
    static final Set<String> SAFE_QUANTITY_UNITS = Set.of(
        "comprimé", "comprimés", "comprime", "comprimes", "gélule", "gélules", "gelule", "gelules",
        "capsule", "capsules", "sachet", "sachets", "ampoule", "ampoules", "flacon", "flacons", "boîte", "boîtes",
        "boite", "boites", "plaquette", "plaquettes", "tube", "tubes", "suppositoire", "suppositoires",
        "ovule", "ovules", "seringue", "seringues", "stylo", "stylos", "poche", "poches", "patch", "patchs",
        "unité", "unités", "unite", "unites", "ml", "mg", "g", "tablet", "tablets", "vial", "vials", "box",
        "boxes", "unit", "units", "tableta", "tabletas", "cápsula", "cápsulas", "frasco", "frascos");

    private final MedicationCatalogItemRepository catalog;
    private final PartnerSmsTemplates templates;

    /** « Amoxicilline 500 mg gélule, qté 20 comprimés »; without the quantity when the offer names a remainder. */
    public String of(Prescription rx, boolean withQuantity) {
        return compose(rx, catalogItem(rx).orElse(null), withQuantity);
    }

    /**
     * What the patient consented to send, as a SHA-256 of the same four facts: a consent stays valid only
     * while the line the SMS would carry is the line it was given for.
     */
    public String fingerprint(Prescription rx) {
        MedicationCatalogItem item = catalogItem(rx).orElse(null);
        StringJoiner facts = new StringJoiner("|");
        facts.add(text(rx.getMedicationName()));
        facts.add(rx.getMedicationCatalogItemId() != null ? rx.getMedicationCatalogItemId().toString() : "");
        facts.add(strength(rx, item));
        facts.add(item != null ? text(item.getForm()) : "");
        facts.add(rx.getQuantity() != null ? hashForm(rx.getQuantity()) : "");
        facts.add(text(rx.getQuantityUnit()));
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(facts.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is part of every JRE.
            throw new IllegalStateException(e);
        }
    }

    /** A quantity as a hash input only, never shown: 20, 20.0 and 20.00 give the same value. */
    private static String hashForm(BigDecimal quantity) {
        BigDecimal normal = quantity.stripTrailingZeros();
        return normal.unscaledValue() + "e" + normal.scale();
    }

    /** The catalogue entry the line was prescribed from, when it was (its strength, form and ATC code). */
    public Optional<MedicationCatalogItem> catalogItem(Prescription rx) {
        if (rx == null || rx.getMedicationCatalogItemId() == null || catalog == null) {
            return Optional.empty();
        }
        return catalog.findById(rx.getMedicationCatalogItemId());
    }

    private String compose(Prescription rx, MedicationCatalogItem item, boolean withQuantity) {
        if (rx == null) {
            return templates.medicationFallback();
        }
        StringBuilder line = new StringBuilder(
            text(rx.getMedicationName()).isEmpty() ? templates.medicationFallback() : rx.getMedicationName().trim());
        String strength = strength(rx, item);
        if (!strength.isEmpty()) {
            line.append(' ').append(strength);
        }
        if (item != null && !text(item.getForm()).isEmpty()) {
            line.append(' ').append(item.getForm().trim());
        }
        if (withQuantity && rx.getQuantity() != null) {
            String quantity = FillAccounting.remainingLabel(rx.getQuantity(), safeQuantityUnit(rx.getQuantityUnit()),
                NotificationLocales.PARTNER_PHARMACY);
            if (quantity != null) {
                line.append(", ").append(templates.quantity(quantity));
            }
        }
        return line.toString();
    }

    /** The catalogue strength (« 500 mg ») when there is one, else the prescribed dose and its unit. */
    private static String strength(Prescription rx, MedicationCatalogItem item) {
        if (item != null && !text(item.getStrength()).isEmpty()) {
            String unit = text(item.getStrengthUnit());
            return unit.isEmpty() ? item.getStrength().trim() : item.getStrength().trim() + " " + unit;
        }
        // Free text: sent only when it reads as a strength (« 500 mg »), so nothing else typed there travels.
        String dose = text(rx.getDosage());
        String unit = text(rx.getDoseUnit());
        String candidate = unit.isEmpty() ? dose : dose + " " + unit;
        if (NUMERIC_STRENGTH.matcher(candidate).matches()) {
            return candidate;
        }
        return NUMERIC_STRENGTH.matcher(dose).matches() ? dose : "";
    }

    /**
     * A prescription's quantity unit when it is one of {@link #SAFE_QUANTITY_UNITS}, else null (the quantity is
     * then sent as a bare number): the unit is free text, so anything else typed there stays off the SMS.
     */
    public static String safeQuantityUnit(String unit) {
        if (unit == null || unit.isBlank()) {
            return null;
        }
        String trimmed = unit.trim();
        return SAFE_QUANTITY_UNITS.contains(trimmed.toLowerCase(Locale.ROOT)) ? trimmed : null;
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }
}
