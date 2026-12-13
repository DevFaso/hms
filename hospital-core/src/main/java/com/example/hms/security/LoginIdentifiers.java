package com.example.hms.security;

import com.example.hms.model.User;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.index.UserSearchIndex;
import com.example.hms.utility.PatientMatchKeys;
import com.example.hms.utility.PhoneNumbers;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.data.domain.Limit;

/** Sign-in-only interpretation of a national number; recovery and directory rules stay independent. */
public final class LoginIdentifiers {
    private LoginIdentifiers() { }

    public static String phone(String typed) {
        if (!PatientMatchKeys.looksLikePhone(typed)) return null;
        String compact = typed.trim().replaceAll("[\\s().-]", "");
        if (compact.matches("[0-9]{8}")) compact = "+226" + compact;
        if (compact.matches("226[0-9]{8}")) compact = "+" + compact;
        if (!compact.startsWith("+") && !compact.startsWith("00") && !compact.matches("[0-9]{8}")) return null;
        return PhoneNumbers.toE164(compact, PhoneNumbers.DEFAULT_CALLING_CODE);
    }

    public static String email(String typed) {
        return typed != null && typed.contains("@") ? typed.trim().toLowerCase(Locale.ROOT) : null;
    }

    public static List<User> candidates(UserRepository users, String typed) {
        String email = email(typed);
        String phone = email == null ? phone(typed) : null;
        if (email == null && phone == null) return List.of();
        Set<String> forms = new LinkedHashSet<>();
        if (phone != null) {
            forms.add(phone);
            forms.add(phone.substring(1));
            forms.add("00" + phone.substring(1));
            // An explicit foreign number must NEVER fall back to Burkina national digits.
            if (phone.startsWith("+226")) forms.add(phone.substring(4));
        }
        return users.findLoginCandidates(email == null ? "-" : email,
            email == null ? UserSearchIndex.NO_ENTRY : UserSearchIndex.emailEntries(email),
            phone == null ? UserSearchIndex.NO_ENTRY : UserSearchIndex.phoneEntries(phone),
            forms.isEmpty() ? Set.of("-") : forms, UserSearchIndex.indexed(), Limit.of(2));
    }

    /** The one alias policy for password authentication, throttling and audit attribution. */
    public static boolean usableAlias(User user, String typed, java.util.Collection<String> roles) {
        boolean staff = roles.stream().anyMatch(code -> code.startsWith("ROLE_")
            && !EffectiveRoles.ROLE_PATIENT.equalsIgnoreCase(code));
        if (staff) return true;
        return email(typed) != null ? user.isLoginByEmail() && emailVerified(user)
            : phone(typed) != null && user.isLoginByPhone() && phoneVerified(user);
    }

    public static boolean emailVerified(User user) {
        return email(user.getEmail()) != null && email(user.getEmail()).equals(email(user.getLoginVerifiedEmail()));
    }

    public static boolean phoneVerified(User user) {
        return phone(user.getPhoneNumber()) != null && phone(user.getPhoneNumber()).equals(phone(user.getLoginVerifiedPhone()));
    }
}
