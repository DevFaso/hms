package com.example.hms.specification;

import com.example.hms.model.User;
import com.example.hms.model.UserSearchToken;
import com.example.hms.security.index.UserSearchIndex;
import jakarta.persistence.criteria.AbstractQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * How a Criteria search matches an account's name and e-mail address (V532), for every search that
 * reaches an account through a join (a staff member's, an assignment holder's, a head of department's).
 *
 * <p>A row that is not indexed (every row while no index key is configured) is matched as it always
 * was: the typed text anywhere in the value, case aside. An indexed row is matched through its index,
 * because its columns may be encrypted: a name when every typed word is a word of the account's name or
 * the start of one (name search tokens), an e-mail address when it is typed whole (its blind-index
 * entry). The same rule as the directory search ({@code UserRepository.DIRECTORY_SEARCH_FILTERS}).
 */
public final class UserIdentifierPredicates {

    private static final String KEY_ID = "searchIndexKeyId";

    private UserIdentifierPredicates() {
    }

    /**
     * The account's name matches the typed text: a part of it, or the full name in either order.
     *
     * @param query the query the predicate is part of; {@code null} leaves indexed rows unmatched
     */
    public static Predicate nameMatches(CriteriaBuilder cb, AbstractQuery<?> query, From<?, User> user, String typed) {
        // The full name in either order as well as each part, folded (PersonNamePredicates): "Awa Traoré"
        // and "traore awa" find Awa Traoré.
        Predicate plain = notIndexed(cb, user, PersonNamePredicates.nameMatches(cb, user.get("firstName"), null,
            user.get("lastName"), typed));
        List<List<String>> words = UserSearchIndex.nameWordTokens(typed);
        if (query == null || words.isEmpty()) {
            return plain;
        }
        List<Predicate> everyWord = new ArrayList<>();
        everyWord.add(cb.isNotNull(user.get(KEY_ID)));
        for (List<String> tokens : words) {
            Subquery<UUID> held = query.subquery(UUID.class);
            Root<UserSearchToken> token = held.from(UserSearchToken.class);
            held.select(token.get("userId"))
                .where(cb.equal(token.get("userId"), user.get("id")), token.get("token").in(tokens));
            everyWord.add(cb.exists(held));
        }
        return cb.or(new Predicate[] {plain, cb.and(everyWord.toArray(new Predicate[0]))});
    }

    /** The account's e-mail address matches the typed text. */
    public static Predicate emailMatches(CriteriaBuilder cb, From<?, User> user, String typed) {
        Predicate plain = notIndexed(cb, user, cb.like(cb.lower(user.get("email")), pattern(typed)));
        if (!UserSearchIndex.indexed()) {
            return plain;
        }
        return cb.or(new Predicate[] {plain, user.get("emailBidx").in(UserSearchIndex.emailEntries(typed))});
    }

    /**
     * {@code comparison} as it is while no index key is configured, the predicate it always was; then
     * only for the rows the index has not reached yet.
     */
    private static Predicate notIndexed(CriteriaBuilder cb, From<?, User> user, Predicate comparison) {
        return UserSearchIndex.indexed()
            ? cb.and(new Predicate[] {cb.isNull(user.get(KEY_ID)), comparison}) : comparison;
    }

    private static String pattern(String typed) {
        return "%" + typed.trim().toLowerCase(Locale.ROOT) + "%";
    }
}
