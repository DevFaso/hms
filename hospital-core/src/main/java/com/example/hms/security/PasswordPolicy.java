package com.example.hms.security;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.User;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The rule every password a person types must meet, on every path that sets
 * one (registration, reset, change, first sign-in setup, a password an
 * administrator types for someone): at least {@link #MIN_LENGTH} characters,
 * not one of the most used passwords (the bundled list, also when a few
 * digits or signs are put around the word), not made of two or three repeated
 * characters, and not built on the account's own username, name, e-mail
 * address or phone number, or on the name or code of the establishments and
 * organisations the account works in (QA D4801). Names are compared without
 * their accents: « Réinit » also refuses "Reinit2026".
 *
 * <p>A refusal is a {@link FieldBusinessException} on the password field, so
 * a form marks the field and shows the reason. A password the server
 * generates is random and is not checked here.
 */
public final class PasswordPolicy {

    public static final int MIN_LENGTH = 8;

    public static final String TOO_SHORT_KEY = "auth.password.tooShort";
    public static final String TOO_COMMON_KEY = "auth.password.tooCommon";
    public static final String CONTAINS_IDENTITY_KEY = "auth.password.containsIdentity";

    private static final String LIST = "security/common-passwords.txt";
    /** How many characters around a listed word still leave it the listed word ("soleil2026!"). */
    private static final int MAX_AFFIX = 6;
    private static final int MIN_DISTINCT_CHARACTERS = 4;
    private static final int MIN_IDENTITY_PART = 4;
    private static final int MIN_PHONE_DIGITS = 8;

    private PasswordPolicy() {
    }

    /**
     * The names and codes of the establishments and organisations an account
     * belongs to (or, for an account not saved yet, the establishment it is
     * being created in). Set once by {@link PasswordPlaceNames}; none until then.
     */
    private static final java.util.concurrent.atomic.AtomicReference<java.util.function.Function<User, List<String>>>
        PLACES = new java.util.concurrent.atomic.AtomicReference<>(account -> List.of());

    /** Sets where {@link Identity#of(User)} finds the account's establishments. */
    public static void readPlacesWith(java.util.function.Function<User, List<String>> places) {
        PLACES.set(places == null ? account -> List.of() : places);
    }

    /**
     * What is known of the account the password is for. Any part may be
     * {@code null}; {@code places} are the names and codes of its
     * establishments and organisations.
     */
    public record Identity(String username, String firstName, String lastName, String email, String phoneNumber,
                           List<String> places) {

        public Identity {
            places = places == null ? List.of() : List.copyOf(places.stream().filter(java.util.Objects::nonNull).toList());
        }

        public Identity(String username, String firstName, String lastName, String email, String phoneNumber) {
            this(username, firstName, lastName, email, phoneNumber, List.of());
        }

        public static Identity of(User account) {
            return account == null
                ? new Identity(null, null, null, null, null)
                : new Identity(account.getUsername(), account.getFirstName(), account.getLastName(),
                    account.getEmail(), account.getPhoneNumber(), placesOf(account));
        }

        private static List<String> placesOf(User account) {
            try {
                List<String> places = PLACES.get().apply(account);
                return places == null ? List.of() : places;
            } catch (RuntimeException unavailable) {
                // The rest of the rule still applies; the place names are a refinement.
                return List.of();
            }
        }

        /** The same person under the username they are about to take. */
        public Identity withUsername(String newUsername) {
            return newUsername == null ? this
                : new Identity(newUsername, firstName, lastName, email, phoneNumber, places);
        }
    }

    /** Refuses {@code password} for {@code account} on the request property {@code field}. */
    public static void require(String field, String password, User account) {
        require(field, password, Identity.of(account));
    }

    /** Refuses {@code password} for {@code identity} on the request property {@code field}. */
    public static void require(String field, String password, Identity identity) {
        String problem = problemKey(password, identity);
        if (problem != null) {
            throw new FieldBusinessException(field, problem);
        }
    }

    /** The bundle key of what is wrong with {@code password}, or {@code null} when it is acceptable. */
    public static String problemKey(String password, Identity identity) {
        if (password == null || password.length() < MIN_LENGTH) {
            return TOO_SHORT_KEY;
        }
        String lower = password.toLowerCase(Locale.ROOT);
        if (lower.chars().distinct().count() < MIN_DISTINCT_CHARACTERS || isCommon(lower)) {
            return TOO_COMMON_KEY;
        }
        return identity != null && containsIdentity(lower, identity) ? CONTAINS_IDENTITY_KEY : null;
    }

    private static boolean isCommon(String lower) {
        Set<String> common = Holder.COMMON;
        if (common.contains(lower)) {
            return true;
        }
        int start = 0;
        int end = lower.length();
        while (start < end && !Character.isLetter(lower.charAt(start))) {
            start++;
        }
        while (end > start && !Character.isLetter(lower.charAt(end - 1))) {
            end--;
        }
        int removed = lower.length() - (end - start);
        return removed > 0 && removed <= MAX_AFFIX && common.contains(lower.substring(start, end));
    }

    private static boolean containsIdentity(String lower, Identity identity) {
        List<String> parts = new ArrayList<>();
        addParts(parts, identity.username());
        addParts(parts, identity.firstName());
        addParts(parts, identity.lastName());
        String email = identity.email();
        if (email != null) {
            int at = email.indexOf('@');
            addParts(parts, at > 0 ? email.substring(0, at) : email);
        }
        for (String place : identity.places()) {
            addPlaceParts(parts, place);
        }
        // QA D4801: "Reinit2026" is built on « Réinit » as much as "Réinit2026" is.
        String folded = withoutAccents(lower);
        for (String part : parts) {
            if (lower.contains(part) || folded.contains(withoutAccents(part))) {
                return true;
            }
        }
        String phone = digits(identity.phoneNumber());
        if (phone.length() >= MIN_PHONE_DIGITS) {
            String national = phone.substring(phone.length() - MIN_PHONE_DIGITS);
            return digits(lower).contains(national);
        }
        return false;
    }

    /** The whole value and each word of it, lower case, when long enough to mean something. */
    private static void addParts(List<String> parts, String value) {
        if (value == null) {
            return;
        }
        String lower = value.trim().toLowerCase(Locale.ROOT);
        if (lower.length() >= MIN_IDENTITY_PART) {
            parts.add(lower);
        }
        for (String word : lower.split("[\\s._\\-+']+")) {
            if (word.length() >= MIN_IDENTITY_PART) {
                parts.add(word);
            }
        }
    }

    /**
     * Words of an establishment's name that name no establishment in
     * particular ("Centre de santé", "Clinique", "Hôpital régional"): a
     * password is not refused for them alone.
     */
    private static final Set<String> GENERIC_PLACE_WORDS = Set.of(
        "centre", "center", "hopital", "hospital", "clinique", "clinic", "polyclinique", "medical", "medicale",
        "medico", "sante", "health", "cabinet", "maternite", "dispensaire", "district", "regional", "regionale",
        "national", "nationale", "universitaire", "university", "communautaire", "urbain", "rural", "groupe",
        "reseau", "network", "association", "fondation", "saint", "sainte", "notre", "dame");

    /** An establishment's or organisation's name or code: the whole of it, and each word naming it. */
    private static void addPlaceParts(List<String> parts, String place) {
        String lower = place.trim().toLowerCase(Locale.ROOT);
        if (lower.length() >= MIN_IDENTITY_PART && !GENERIC_PLACE_WORDS.contains(withoutAccents(lower))) {
            parts.add(lower);
        }
        for (String word : lower.split("[\\s._\\-+'’()/,]+")) {
            if (word.length() >= MIN_IDENTITY_PART && !GENERIC_PLACE_WORDS.contains(withoutAccents(word))) {
                parts.add(word);
            }
        }
    }

    /** The text with its accents and other combining marks removed ("réinit" → "reinit"). */
    static String withoutAccents(String value) {
        return java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
    }

    private static String digits(String value) {
        return value == null ? "" : value.replaceAll("\\D", "");
    }

    /** Loaded on first use: a broken resource fails the first password set, loudly, not the start-up of a test. */
    private static final class Holder {
        static final Set<String> COMMON = load();

        private static Set<String> load() {
            Set<String> words = HashSet.newHashSet(40_000);
            try (InputStream in = PasswordPolicy.class.getClassLoader().getResourceAsStream(LIST)) {
                BufferedReader reader = new BufferedReader(new InputStreamReader(
                    java.util.Objects.requireNonNull(in, LIST), StandardCharsets.UTF_8));
                for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                    String word = line.trim();
                    if (!word.isEmpty() && word.charAt(0) != '#') {
                        words.add(word.toLowerCase(Locale.ROOT));
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return Set.copyOf(words);
        }
    }
}
