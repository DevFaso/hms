package com.example.hms.security.index;

import java.util.List;

/**
 * What the directory search binds for a typed name and a typed e-mail filter once accounts are indexed:
 * the tokens of the name's words and the entries the text is looked up by as an e-mail address and as a
 * phone number. The query reads it through its getters.
 *
 * <p>With no index key configured {@link #isIndexed()} is {@code false} and every list is
 * {@link UserSearchIndex#NO_ENTRY}: the query then compares the columns, as it did before accounts were
 * indexed.
 *
 * <p>It holds entries and tokens, stable pseudonyms of what was typed: never printed.
 */
public final class UserDirectoryTerms {

    private final boolean indexed;
    private final List<List<String>> words;
    private final List<String> nameAsEmail;
    private final List<String> nameAsPhone;
    private final List<String> emailFilter;

    private UserDirectoryTerms(boolean indexed, List<List<String>> words, List<String> nameAsEmail,
                               List<String> nameAsPhone, List<String> emailFilter) {
        this.indexed = indexed;
        this.words = words;
        this.nameAsEmail = nameAsEmail;
        this.nameAsPhone = nameAsPhone;
        this.emailFilter = emailFilter;
    }

    /**
     * @param name  the free-text box: a name, or an e-mail address or a phone number written whole
     * @param email the e-mail filter
     */
    public static UserDirectoryTerms of(String name, String email) {
        return new UserDirectoryTerms(UserSearchIndex.indexed(), UserSearchIndex.nameWordTokens(name),
            UserSearchIndex.emailEntries(name), UserSearchIndex.phoneEntriesOfIdentifier(name),
            UserSearchIndex.emailEntries(email));
    }

    /** Whether an index key is configured: indexed rows are then matched through their index. */
    public boolean isIndexed() {
        return indexed;
    }

    /** How many words of the typed name are required (0 to {@value UserSearchIndex#MAX_WORDS}). */
    public int getWords() {
        return words.size();
    }

    public List<String> getWord1() {
        return word(0);
    }

    public List<String> getWord2() {
        return word(1);
    }

    public List<String> getWord3() {
        return word(2);
    }

    private List<String> word(int index) {
        return index < words.size() ? words.get(index) : UserSearchIndex.NO_ENTRY;
    }

    /** The typed name looked up as a whole e-mail address. */
    public List<String> getNameAsEmail() {
        return nameAsEmail;
    }

    /** The typed name looked up as a whole phone number, when it is written like one. */
    public List<String> getNameAsPhone() {
        return nameAsPhone;
    }

    /** The e-mail filter looked up as a whole e-mail address. */
    public List<String> getEmailFilter() {
        return emailFilter;
    }

    @Override
    public String toString() {
        return "UserDirectoryTerms[indexed=" + indexed + ", words=" + words.size() + "]";
    }
}
