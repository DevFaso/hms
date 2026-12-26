package com.example.hms.payload.dto;

import java.util.List;
import java.util.UUID;

/**
 * QA r65 D2731 (and the E3 enhancement of the platform report): what a new
 * hospital still needs before it can work, and above all before a patient
 * can book online.
 *
 * @param hospitalId     the hospital the answer is about
 * @param patientBookable true when at least one department has both a
 *                       bookable clinician attached and a published slot
 *                       still to come: exactly what the patient booking
 *                       lookups need to offer something
 * @param items          the checklist, in the order a hospital is set up
 */
public record HospitalOnboardingReadinessDTO(UUID hospitalId, boolean patientBookable, List<Item> items) {

    /** The steps of the checklist. The portal owns their wording and where each one is done. */
    public enum Step {
        /**
         * The hospital has an administrator of its own (registered, activated or not). A department is
         * filed under that person: nobody, a super-admin included, is given the role on their own account.
         */
        HOSPITAL_ADMIN,
        /** At least one department. */
        DEPARTMENTS,
        /** At least one activated staff account besides the hospital's administrators (QA r70 D3203). */
        STAFF,
        /** At least one department with a doctor, nurse or midwife attached to it. */
        PROVIDERS_IN_DEPARTMENT,
        /** At least one active session template (a clinician's weekly rota). */
        SESSION_TEMPLATES,
        /** At least one published slot still to come, in a department a patient can book. */
        OPEN_SLOTS,
        /** At least one active bed (inpatient care). */
        BEDS,
        /**
         * QA r70 D3213: at least one lab test a doctor can order here (ACTIVE, the hospital's own or the platform
         * catalogue's). Before the price list: a lab price line links to a test by its code.
         */
        LAB_TESTS,
        /** At least one active price-list item (billing). */
        PRICE_LIST,
        /** At least one active payer (insured patients). */
        PAYERS,
        /**
         * V356: every provisional rule set signed off by the hospital's approver at its current version
         * ({@code count} signed of {@code total}). Never needed for booking: a pending rule still enforces.
         */
        CLINICAL_RULES,
        /**
         * QA r117 (V779): every active medicine the hospital sells from (its own entries and the national list)
         * classified over the counter or prescription only ({@code count} classified of {@code total}). Never
         * needed for booking: an unclassified medicine is still sold, the counter only says so.
         */
        MEDICINE_CLASSES
    }

    /**
     * @param step               which step
     * @param done               whether the hospital has it
     * @param count              how many it has (departments, staff, slots…)
     * @param requiredForBooking true for the steps online booking cannot work without
     * @param total              the count the step is done at ({@code count} of {@code total}), or null for the
     *                           steps that are done at one
     */
    public record Item(Step step, boolean done, long count, boolean requiredForBooking, Long total) {

        public Item(Step step, boolean done, long count, boolean requiredForBooking) {
            this(step, done, count, requiredForBooking, null);
        }
    }
}
