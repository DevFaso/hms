package com.example.hms.specification;

import com.example.hms.model.Patient;
import com.example.hms.repository.PatientContactMatch;
import com.example.hms.model.PatientSearchToken;
import com.example.hms.security.index.PatientIndexReads;
import com.example.hms.security.index.PatientSearchTerms;
import com.example.hms.utility.PatientMatchKeys;
import jakarta.persistence.criteria.AbstractQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * How a Criteria search matches a patient's name, e-mail address and phone numbers, for a search that
 * reaches the patient through a join (an appointment's).
 *
 * <p>Each answers in one of two ways ({@link PatientIndexReads#on()}), like the lookups of
 * {@code PatientRepository}:
 * <ul>
 *   <li><b>through the blind indexes</b> and the name search tokens, when patients are read through
 *       them: every typed word must be a word of the patient's name or the start of one, an e-mail
 *       address is typed whole, and a phone number is found by its national digits. No identifier
 *       column is compared;</li>
 *   <li><b>by comparing the columns</b>, as before, otherwise: the typed text anywhere in the value.</li>
 * </ul>
 * The predicate is part of the statement that reads the other record, so that record's own hospital
 * condition applies to it and nothing is capped. This is the one class where a Criteria path names
 * one of those columns ({@code BlindIndexQueryGuardTest}).
 */
public final class PatientIdentifierPredicates {

    /** The characters a stored phone may carry that {@code PatientMatchKeys.DIGITS_SQL_OPEN} strips. */
    private static final List<String> PHONE_SEPARATORS = List.of(" ", "+", "-", ".", "(", ")", "/");

    private PatientIdentifierPredicates() {
    }

    /**
     * The patient's name matches the typed text: a part of it, or the full name in either order.
     *
     * @param query the query the predicate is part of; without one, nobody is matched through the tokens
     */
    public static Predicate nameMatches(CriteriaBuilder cb, AbstractQuery<?> query, From<?, Patient> patient,
                                        String typed) {
        if (PatientIndexReads.on()) {
            List<List<String>> words = PatientSearchTerms.nameWordTokens(typed);
            if (query == null || words.isEmpty()) {
                return cb.disjunction();
            }
            List<Predicate> everyWord = new ArrayList<>();
            for (List<String> tokens : words) {
                Subquery<UUID> held = query.subquery(UUID.class);
                Root<PatientSearchToken> token = held.from(PatientSearchToken.class);
                held.select(token.get("patientId"))
                    .where(cb.equal(token.get("patientId"), patient.get("id")), token.get("token").in(tokens));
                everyWord.add(cb.exists(held));
            }
            return cb.and(everyWord.toArray(new Predicate[0]));
        }
        // The full name in either order, middle name included, folded as the patient search folds it
        // (PatientRepository.NAME_MATCH_ESCAPED): "Awa Kaboré" and "kabore awa" find Awa Kaboré.
        return PersonNamePredicates.nameMatches(cb, patient.get("firstName"), patient.get("middleName"),
            patient.get("lastName"), typed);
    }

    /**
     * The patient's own e-mail address matches the typed text, for a patient of the caller's own organisation
     * ({@link PatientContactMatch}): another organisation's record is not found by its address.
     *
     * @param query the query the predicate is part of; without one, nobody is matched
     */
    public static Predicate emailMatches(CriteriaBuilder cb, AbstractQuery<?> query, From<?, Patient> patient,
                                         String typed) {
        if (query == null) {
            return cb.disjunction();
        }
        Predicate ownOrganisation = PatientContactMatch.ofOwnOrganisation(cb, query, patient);
        if (PatientIndexReads.on()) {
            return cb.and(ownOrganisation, patient.get("emailBidx").in(PatientSearchTerms.emailEntries(typed)));
        }
        return cb.and(ownOrganisation, cb.like(cb.lower(patient.get("email")), pattern(typed)));
    }

    /**
     * Either phone number of the patient matches the typed number, for a patient of the caller's own
     * organisation ({@link PatientContactMatch}). The caller has already found the text to be written like a
     * phone number.
     *
     * @param query the query the predicate is part of; without one, nobody is matched
     */
    public static Predicate phoneMatches(CriteriaBuilder cb, AbstractQuery<?> query, From<?, Patient> patient,
                                         String typed) {
        if (query == null) {
            return cb.disjunction();
        }
        Predicate ownOrganisation = PatientContactMatch.ofOwnOrganisation(cb, query, patient);
        if (PatientIndexReads.on()) {
            List<String> entries = PatientSearchTerms.phoneEntries(typed);
            return cb.and(ownOrganisation, cb.or(new Predicate[] {
                patient.get("phonePrimarySub8Bidx").in(entries),
                patient.get("phoneSecondarySub8Bidx").in(entries)}));
        }
        String digits = PatientMatchKeys.phoneContainsPattern(typed);
        return cb.and(ownOrganisation, cb.or(new Predicate[] {
            cb.like(digitsOf(cb, patient.get("phoneNumberPrimary")), digits),
            cb.like(digitsOf(cb, patient.get("phoneNumberSecondary")), digits)}));
    }

    /**
     * The e-mail address of the patient's sign-in account matches the typed text, for a patient of the caller's
     * own organisation: the account's address is the patient's contact as much as the record's own.
     *
     * @param query the query the predicate is part of; without one, nobody is matched
     */
    public static Predicate accountEmailMatches(CriteriaBuilder cb, AbstractQuery<?> query,
                                                From<?, Patient> patient,
                                                From<?, com.example.hms.model.User> account, String typed) {
        if (query == null) {
            return cb.disjunction();
        }
        return cb.and(PatientContactMatch.ofOwnOrganisation(cb, query, patient),
            UserIdentifierPredicates.emailMatches(cb, account, typed));
    }

    /** A stored phone reduced to its digits, the same separators as the shared SQL. */
    private static Expression<String> digitsOf(CriteriaBuilder cb, Expression<String> phone) {
        Expression<String> digits = phone;
        for (String separator : PHONE_SEPARATORS) {
            digits = cb.function("REPLACE", String.class, digits, cb.literal(separator), cb.literal(""));
        }
        return digits;
    }

    private static String pattern(String typed) {
        return "%" + typed.trim().toLowerCase(Locale.ROOT) + "%";
    }
}
