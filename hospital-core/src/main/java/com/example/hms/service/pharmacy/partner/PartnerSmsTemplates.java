package com.example.hms.service.pharmacy.partner;

import com.example.hms.service.i18n.NotificationLocales;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * T-60 — SMS templates for partner pharmacy exchange, read from the message
 * bundle (gap G14) instead of French literals.
 * <p>
 * All messages are intentionally short to fit a single SMS (160 GSM-7 chars)
 * whenever possible. Reply codes keep parsing simple on partners' basic phones:
 * <ul>
 *   <li>{@code 1} = accept</li>
 *   <li>{@code 2} = reject</li>
 *   <li>{@code 3} = confirm dispensed</li>
 *   <li>{@code 0} = cancel / unsubscribe (not auto-handled)</li>
 * </ul>
 * Every outbound message carries the Rx reference token AND shows it inside
 * the reply it asks for ({@code « 1 ABC12 »}, in the bundle text): the
 * inbound parser requires a token, so an offer that only said
 * "Répondez 1 pour accepter" produced bare replies that were parsed and then
 * discarded — the decision stayed PENDING and auto-rejected four hours later.
 * <p>
 * Partner-facing bodies render in {@link NotificationLocales#PARTNER_PHARMACY};
 * patient-facing bodies take the patient's resolved locale from the caller.
 */
@Component
@RequiredArgsConstructor
public class PartnerSmsTemplates {

    /**
     * K4-M3 rule (c): the version of the offer wording a consent is given for. Bump it whenever the offer
     * templates change what they carry.
     */
    public static final String OFFER_TEMPLATE_VERSION = "k4m3-1";

    private final MessageSource messageSource;

    /**
     * Outbound: new prescription offered to a partner pharmacy, in full. K4-M3 rule (c): the reference and
     * the line ({@link PartnerOfferLine}: medicine, strength, form, quantity), nothing about the patient.
     */
    public String prescriptionOffer(String refToken, String offerLine) {
        return partner("sms.partner.offer", refToken, offerLine);
    }

    /**
     * Outbound: the REMAINDER of a partially filled prescription offered to a
     * partner. A separate template rather than an optional clause, because an
     * empty clause leaves a partner reading a stray bracket — and this is the
     * number that stops a second full course being handed over.
     */
    public String prescriptionOfferPartial(String refToken, String offerLine, String remainingLabel) {
        return partner("sms.partner.offer.partial", refToken, offerLine, remainingLabel);
    }

    /** « qté 20 comprimés »: the quantity clause of an offer line. */
    public String quantity(String quantityLabel) {
        return partner("sms.partner.quantity", quantityLabel);
    }

    /** Outbound: reminder if no reply received in 2 hours. */
    public String reminder(String refToken) {
        return partner("sms.partner.reminder", refToken);
    }

    /** Outbound: auto-rejection notice after timeout expiry. */
    public String autoRejected(String refToken) {
        return partner("sms.partner.autoRejected", refToken);
    }

    /**
     * Outbound: the offer has been handed to another pharmacy. Deliberately not
     * {@link #autoRejected}: nothing timed out, and telling a pharmacy its
     * deadline passed when the prescriber simply chose elsewhere is a lie the
     * pharmacy would act on.
     */
    public String superseded(String refToken) {
        return partner("sms.partner.superseded", refToken);
    }

    /**
     * Outbound: the prescriber withdrew the order — do not dispense. Reference
     * token only, like the other notices about an existing offer.
     */
    public String withdrawn(String refToken) {
        return partner("sms.partner.withdrawn", refToken);
    }

    /** The order is held for a prescriber's review: do not dispense it. */
    public String heldForReview(String refToken) {
        return partner("sms.partner.heldForReview", refToken);
    }

    /** Outbound to patient: partner accepted the prescription. */
    public String patientAccepted(String pharmacyName, Locale patientLocale) {
        return messageSource.getMessage("sms.partner.patientAccepted",
                new Object[]{pharmacyName}, patientLocale);
    }

    /** Outbound to patient: partner dispensed the medication. */
    public String patientDispensed(String pharmacyName, Locale patientLocale) {
        return messageSource.getMessage("sms.partner.patientDispensed",
                new Object[]{pharmacyName}, patientLocale);
    }

    /** Placeholder for a prescription with no medication name, in the partner's language. */
    public String medicationFallback() {
        return partner("sms.partner.medicationFallback");
    }

    /** Placeholder for a partner pharmacy with no name, in the patient's language. */
    public String pharmacyFallback(Locale patientLocale) {
        return messageSource.getMessage("sms.partner.pharmacyFallback", null, patientLocale);
    }

    private String partner(String key, Object... args) {
        return messageSource.getMessage(key, args, NotificationLocales.PARTNER_PHARMACY);
    }
}
