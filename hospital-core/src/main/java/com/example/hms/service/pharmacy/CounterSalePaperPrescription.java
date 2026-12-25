package com.example.hms.service.pharmacy;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.RequiredFields;
import com.example.hms.payload.dto.pharmacy.PharmacySaleRequestDTO;
import com.example.hms.model.pharmacy.PharmacySale;
import com.example.hms.service.clinicalrules.ClinicalOverrideReason;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;

import java.time.LocalDate;
import java.util.Objects;

/**
 * QA r117 (V779, provisional rule): the paper prescription a counter sale is sold against, as the seller reads it.
 *
 * <p>Patients very often come with a prescription written elsewhere, which the system never held. A medicine
 * classified prescription-only is sold at the counter only when the sale carries one of these: who prescribed,
 * and when. One per sale: medicines from two prescriptions are two sales. No age limit is applied to the
 * prescription's date (the code holds no rule on how long a prescription stays valid); it is only never in the
 * future.
 *
 * @param prescriberName      who signed the prescription, as written on it
 * @param prescriptionDate    the date written on it
 * @param prescriberReference the prescriber's facility or licence number, when written; null otherwise
 */
@ProvisionalRule(ClinicalRuleSetKey.COUNTER_SALE_PAPER_PRESCRIPTION)
record CounterSalePaperPrescription(String prescriberName, LocalDate prescriptionDate, String prescriberReference) {

    static final String FIELD_NAME = "paperPrescriberName";
    static final String FIELD_DATE = "paperPrescriptionDate";
    static final String FIELD_REFERENCE = "paperPrescriberReference";
    /** The columns' lengths (V779). */
    static final int NAME_MAX = 200;
    static final int REFERENCE_MAX = 120;

    /**
     * The paper prescription the request states, or null when it states none. A prescription half stated (a date
     * with no prescriber, a prescriber with no date) or dated after {@code today} is refused on its field.
     */
    static CounterSalePaperPrescription of(PharmacySaleRequestDTO dto, LocalDate today) {
        String name = text(dto.getPaperPrescriberName());
        String reference = text(dto.getPaperPrescriberReference());
        LocalDate date = dto.getPaperPrescriptionDate();
        if (name == null && date == null && reference == null) {
            return null;
        }
        // Both missing fields are named in one refusal, so the form marks them together.
        RequiredFields.check()
            .require(name != null, FIELD_NAME, "pharmacy.sale.paperPrescription.prescriberRequired")
            .require(date != null, FIELD_DATE, "pharmacy.sale.paperPrescription.dateRequired")
            .orThrow();
        if (date.isAfter(today)) {
            throw new FieldBusinessException(FIELD_DATE, "pharmacy.sale.paperPrescription.dateInFuture");
        }
        if (name.length() > NAME_MAX) {
            throw new FieldBusinessException(FIELD_NAME, "pharmacy.sale.paperPrescription.tooLong",
                String.valueOf(NAME_MAX));
        }
        if (reference != null && reference.length() > REFERENCE_MAX) {
            throw new FieldBusinessException(FIELD_REFERENCE, "pharmacy.sale.paperPrescription.tooLong",
                String.valueOf(REFERENCE_MAX));
        }
        return new CounterSalePaperPrescription(name, date, reference);
    }

    /**
     * Whether the request states the paper prescription {@code prior} recorded: the same prescriber, date and
     * reference, each read as {@link #of} reads it. A retried sale that states another prescription is not the
     * same sale, so its key must not be answered with the first receipt.
     */
    static boolean sameAsRecorded(PharmacySale prior, PharmacySaleRequestDTO dto) {
        return Objects.equals(text(prior.getPaperPrescriberName()), text(dto.getPaperPrescriberName()))
            && Objects.equals(prior.getPaperPrescriptionDate(), dto.getPaperPrescriptionDate())
            && Objects.equals(text(prior.getPaperPrescriberReference()), text(dto.getPaperPrescriberReference()));
    }

    /**
     * The text as written, without the spaces around it; null when it holds no letter and no digit. Every Unicode
     * space counts (a non-breaking or narrow space pasted from a document is still no prescriber), and so does a
     * text made only of characters nobody sees (zero-width spaces and joiners, other format or control
     * characters) or only of punctuation: a prescriber, or a facility or licence number, has something to read.
     */
    private static String text(String value) {
        String trimmed = ClinicalOverrideReason.trim(value);
        if (trimmed == null || trimmed.codePoints().noneMatch(CounterSalePaperPrescription::readable)) {
            return null;
        }
        return trimmed;
    }

    /**
     * A letter or a digit somebody can read. Unicode classes a few blank characters as letters (the Hangul
     * fillers) and keeps others that draw nothing (the Khmer inherent vowels, the blank Braille pattern): a name
     * made of them alone is still no name.
     */
    private static boolean readable(int codePoint) {
        return Character.isLetterOrDigit(codePoint) && !drawsNothing(codePoint);
    }

    private static boolean drawsNothing(int codePoint) {
        return switch (codePoint) {
            case 0x115F, 0x1160, 0x3164, 0xFFA0, 0x17B4, 0x17B5, 0x2800 -> true;
            default -> false;
        };
    }
}
