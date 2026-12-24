package com.example.hms.security;

import com.example.hms.repository.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * The login throttle: {@value #MAX_ATTEMPTS} failed logins within
 * {@value #WINDOW_MS} ms lock the account for {@value #LOCK_DURATION_MS} ms.
 *
 * <p><strong>Keyed on the account, not the name.</strong> The key for a
 * username that belongs to exactly one account is that account's id, so a
 * lock follows the account through a rename (it used to stay behind on the old
 * name, and the renamed account started with a clean slate), and an account
 * later created under the old name inherits nothing. Keying on the name could
 * not be fixed by moving state across the rename: {@code uq_user_username}
 * (V1_1) is case-sensitive, so {@code Victim} and {@code victim} can be two
 * accounts sharing one lower-cased name, and moving a lock between them would
 * let one account clear or inherit another's.
 *
 * <p><strong>Unknown names are throttled too.</strong> A name with no account
 * (or, from before #776, with two case-variant accounts, neither of which can
 * sign in) is keyed on a SHA-256 of the lower-cased name. It locks after the
 * same number of failures and answers the same 423, so the lockout cannot tell
 * a prober whether a name exists. Every call makes the same single id lookup
 * for a known and an unknown name, before any password check. Hashing keeps a
 * password typed into the username field out of the store.
 *
 * <p>E-mail and phone spellings also have an independent hashed identifier bucket. An account lock
 * follows all its aliases, while repeated attempts at one identifier remain capped even if its
 * account mapping changes. International and national Burkina spellings share that identifier key.
 *
 * <p>The state lives in a {@link LoginAttemptStore}: Redis when it is wired,
 * so a lock and its reset hold on every instance; per JVM otherwise.
 */
@Slf4j
@Service
@org.springframework.transaction.annotation.Transactional(readOnly = true)
public class LoginAttemptService {

    static final int MAX_ATTEMPTS = 5;
    static final long LOCK_DURATION_MS = 15 * 60 * 1000L; // 15 minutes
    static final long WINDOW_MS = LOCK_DURATION_MS;

    static final String USER_KEY_PREFIX = "user:";
    static final String NAME_KEY_PREFIX = "name:";

    private final LoginAttemptStore store;
    private final UserRepository userRepository;
    private final com.example.hms.repository.UserRoleHospitalAssignmentRepository assignments;

    public LoginAttemptService(LoginAttemptStore store, UserRepository userRepository,
            com.example.hms.repository.UserRoleHospitalAssignmentRepository assignments) {
        this.store = store;
        this.userRepository = userRepository;
        this.assignments = assignments;
    }

    /** Record a failed login for the name as typed. */
    public void recordFailure(String username) {
        String key = keyFor(username);
        if (key == null) {
            return;
        }
        String identifierKey = identifierKey(username);
        // One wrong password can lock the name and the account at once: that is one lock.
        boolean lockedNow = false;
        if (usesIdentifierBucket(username) || key.equals(identifierKey)) {
            lockedNow = logIfLocked(identifierKey, store.recordFailure(identifierKey, MAX_ATTEMPTS, WINDOW_MS, LOCK_DURATION_MS));
        }
        if (!key.equals(identifierKey)) {
            lockedNow |= logIfLocked(key, store.recordFailure(key, MAX_ATTEMPTS, WINDOW_MS, LOCK_DURATION_MS));
        }
        if (lockedNow) {
            tellLocked();
        }
    }

    /** Who is told of a lock; nobody when built outside Spring or where nobody listens. */
    private AccountLockListener lockListener;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLockListener(AccountLockListener lockListener) {
        this.lockListener = lockListener;
    }

    /** Telling never costs the sign-in its answer: a listener that throws is logged. */
    private void tellLocked() {
        if (lockListener == null) {
            return;
        }
        try {
            lockListener.accountLocked();
        } catch (RuntimeException ex) {
            log.warn("[LOGIN-THROTTLE] lock listener threw {}", ex.getClass().getSimpleName());
        }
    }

    /** Whether this failure is the one that locked: the later ones on a locked key lock nothing new. */
    private static boolean logIfLocked(String key, int failures) {
        if (failures >= MAX_ATTEMPTS) {
            // The account id when there is one; never the typed name.
            log.warn("[LOGIN-THROTTLE] {} locked after {} failed attempts",
                key.startsWith(USER_KEY_PREFIX) ? "Account " + key.substring(USER_KEY_PREFIX.length())
                    : "A sign-in identifier", failures);
        }
        return failures == MAX_ATTEMPTS;
    }

    /** The outcome of {@link #checkPassword}. */
    public enum PasswordCheck {
        /** The password is right; the account's failures and lock were cleared, as a sign-in does. */
        ACCEPTED,
        /** Wrong, and counted; the account is not locked yet. */
        REJECTED,
        /** Wrong, and this failure reached the limit: the account is locked from now. */
        REJECTED_NOW_LOCKED,
        /** Refused before the password was compared: the account is locked. */
        LOCKED
    }

    /**
     * D2001: every place that checks a signed-in user's own password (the lock
     * screen, the current password of a change, the forced setup, the
     * controlled-drug signature, the e-mail change) counts in the SAME bucket
     * as {@code POST /auth/login} for that account, so guesses made anywhere
     * add up, a lock made anywhere refuses everywhere, and a right password
     * clears it the way a sign-in does. The key is the account's id, which is
     * the key {@link #keyFor} gives the login for a name that names one account.
     *
     * <p>The attempt is counted BEFORE the password is compared (atomically in
     * the store), so concurrent guesses cannot run past the limit; a right
     * password clears the count. A {@code matcher} that throws (an inactive
     * account, say) leaves the attempt counted, as the login does.
     *
     * @param matcher compares the typed password; true when it is right
     */
    public PasswordCheck checkPassword(UUID userId, BooleanSupplier matcher) {
        java.util.Objects.requireNonNull(userId);
        return countedCheck(USER_KEY_PREFIX + userId, matcher);
    }

    static final String COLLEAGUE_KEY_PREFIX = "colleague:";

    /**
     * QA D4141 review: the password a colleague types on somebody else's screen to confirm a second check
     * (the bedside check of a transfusion). Guesses there are capped in a bucket of their own, so that
     * wrong passwords typed at a bedside can lock the confirmation for a while but never the colleague's
     * own sign-in. An account whose sign-in is locked confirms nothing either.
     */
    public PasswordCheck checkColleaguePassword(UUID userId, BooleanSupplier matcher) {
        java.util.Objects.requireNonNull(userId);
        if (store.remainingLockMs(USER_KEY_PREFIX + userId) > 0) {
            return PasswordCheck.LOCKED;
        }
        return countedCheck(COLLEAGUE_KEY_PREFIX + userId, matcher);
    }

    private PasswordCheck countedCheck(String key, BooleanSupplier matcher) {
        if (store.remainingLockMs(key) > 0) {
            return PasswordCheck.LOCKED;
        }
        int failures = store.recordFailure(key, MAX_ATTEMPTS, WINDOW_MS, LOCK_DURATION_MS);
        if (failures > MAX_ATTEMPTS) {
            // A concurrent guess reached the limit first.
            return PasswordCheck.LOCKED;
        }
        if (matcher.getAsBoolean()) {
            store.clear(key);
            return PasswordCheck.ACCEPTED;
        }
        // A colleague's confirmation that locks is no account lock: the colleague still signs in.
        if (logIfLocked(key, failures) && !key.startsWith(COLLEAGUE_KEY_PREFIX)) {
            tellLocked();
        }
        return failures >= MAX_ATTEMPTS ? PasswordCheck.REJECTED_NOW_LOCKED : PasswordCheck.REJECTED;
    }

    /** Milliseconds left on the account's lock, 0 when it is not locked. */
    public long remainingAccountLockMs(UUID userId) {
        return userId == null ? 0 : store.remainingLockMs(USER_KEY_PREFIX + userId);
    }

    /** Whole minutes left on the account's lock, at least 1: the figure the 423 message shows. */
    public static long lockMinutes(long remainingMs) {
        return Math.max(1, (remainingMs + 59_999) / 60_000);
    }

    /** Whether a login with this name is currently refused. */
    public boolean isLocked(String username) {
        return remainingLockMs(username) > 0;
    }

    /** Milliseconds left on the lock for this name, 0 when it is not locked. */
    public long remainingLockMs(String username) {
        String key = keyFor(username);
        return key == null ? 0 : Math.max(store.remainingLockMs(key), (usesIdentifierBucket(username) ? store.remainingLockMs(identifierKey(username)) : 0));
    }

    /**
     * Clear the account's failures and lock: after a successful login and on
     * every activation path. By id, so it clears the lock whatever name the
     * failures were typed under.
     */
    public void resetAttempts(UUID userId) {
        if (userId != null) {
            store.clear(USER_KEY_PREFIX + userId);
        }
    }

    /**
     * The throttle key for a typed name: {@code user:<id>} for the one account
     * the login lookup would find, otherwise {@code name:<sha-256>}.
     */
    String keyFor(String username) {
        if (username == null || username.isBlank()) return null;
        UUID accountId = accountIdFor(username);
        return accountId == null ? identifierKey(username) : USER_KEY_PREFIX + accountId;
    }

    /** The usable sign-in account for audit attribution; never exposes its role set. */
    public UUID accountIdFor(String username) {
        if (username == null || username.isBlank()) return null;
        List<UUID> ids = userRepository.findIdsByUsernameIgnoreCase(username);
        if (ids.size() == 1) return ids.getFirst();
        if (ids.isEmpty()) {
            var matches = LoginIdentifiers.candidates(userRepository, username);
            if (matches.size() == 1 && LoginIdentifiers.usableAlias(matches.getFirst(), username,
                    EffectiveRoles.codes(matches.getFirst(), assignments.findByUser(matches.getFirst())))) {
                return matches.getFirst().getId();
            }
        }
        return null;
    }

    /** Clears only the successful spelling as well as its account bucket. */
    public void resetIdentifier(String identifier) {
        if (identifier != null && !identifier.isBlank()) store.clear(identifierKey(identifier));
    }

    private static boolean usesIdentifierBucket(String typed) {
        return LoginIdentifiers.email(typed) != null || LoginIdentifiers.phone(typed) != null;
    }

    private static String identifierKey(String typed) {
        String normalized = typed.trim().toLowerCase(Locale.ROOT);
        String phone = LoginIdentifiers.phone(normalized);
        return NAME_KEY_PREFIX + sha256(phone == null ? normalized : phone);
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            // Every JVM ships SHA-256 (it is a required algorithm).
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
