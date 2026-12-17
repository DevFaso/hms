package com.example.hms.specification;

import com.example.hms.config.jpa.NfcFunctionContributor;
import com.example.hms.utility.PatientMatchKeys;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The one way a Criteria search compares a person's name columns with what was typed, for a row that
 * is not read through the blind indexes: the typed text anywhere in a name, or in the full name in
 * either order, both sides folded as {@code PatientMatchKeys} folds a name (lower case, accents removed,
 * the stored text read in composed form). The Criteria twin of {@code PatientRepository.NAME_MATCH_ESCAPED}.
 *
 * <p>QA (2026-12-16 Lows): "Awa Traoré" found nobody in the appointment, user and staff-assignment
 * searches: each compared the first name alone and the last name alone with the whole typed text, so a
 * full name matched neither, and "traore" missed "Traoré". {@code PersonFullNameSearchGuardTest} fails the
 * build on a Criteria {@code like} on a name column anywhere else.
 */
public final class PersonNamePredicates {

    private static final char LIKE_ESCAPE = '\\';

    private PersonNamePredicates() {
    }

    /**
     * Whether the name, a part of it, or the full name in either order contains the typed text.
     *
     * @param middle the middle-name column, or {@code null} for a record that has none
     */
    public static Predicate nameMatches(CriteriaBuilder cb, Expression<String> first, Expression<String> middle,
                                        Expression<String> last, String typed) {
        String found = PatientMatchKeys.textContainsPattern(typed);
        String pattern = found == null ? "%" : found;
        Expression<String> f = cb.coalesce(first, "");
        Expression<String> l = cb.coalesce(last, "");
        List<Expression<String>> candidates = new ArrayList<>(Arrays.asList(
            first,
            last,
            spaced(cb, f, l),
            spaced(cb, l, f)));
        if (middle != null) {
            Expression<String> m = cb.coalesce(middle, "");
            candidates.add(middle);
            candidates.add(spaced(cb, spaced(cb, f, m), l));
            candidates.add(spaced(cb, spaced(cb, l, f), m));
            candidates.add(spaced(cb, f, m));
            candidates.add(spaced(cb, m, l));
        }
        return cb.or(candidates.stream()
            .map(candidate -> cb.like(folded(cb, candidate), pattern, LIKE_ESCAPE))
            .toArray(Predicate[]::new));
    }

    /** {@code a + ' ' + b}. */
    private static Expression<String> spaced(CriteriaBuilder cb, Expression<String> a, Expression<String> b) {
        return cb.concat(cb.concat(a, " "), b);
    }

    /** A stored name folded as {@code PatientRepository.NFC_FOLD_OPEN} folds it. */
    private static Expression<String> folded(CriteriaBuilder cb, Expression<String> text) {
        return cb.function("TRANSLATE", String.class,
            cb.lower(cb.function(NfcFunctionContributor.NFC, String.class, text)),
            cb.literal(PatientMatchKeys.NAME_FOLD_FROM),
            cb.literal(PatientMatchKeys.NAME_FOLD_TO));
    }
}
