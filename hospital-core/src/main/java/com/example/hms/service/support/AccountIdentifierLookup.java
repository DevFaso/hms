package com.example.hms.service.support;

import com.example.hms.model.User;
import com.example.hms.repository.UserRepository;
import com.example.hms.utility.PhoneNumbers;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * QA D4803 / D4806 (r82): the account a person names at the desk, by its username, its e-mail or its phone number.
 * Exact matches only (case aside for the username and the e-mail); a phone number is also tried in the stored
 * shapes registration has used (E.164, international digits, national digits).
 *
 * <p>The caller decides what an unknown or unusable account answers: this only finds.
 */
@Component
@RequiredArgsConstructor
public class AccountIdentifierLookup {

    private final UserRepository userRepository;

    /**
     * The account named by {@code identifier}, read with {@code callingCode} (digits, no plus) for a phone number
     * typed in its national form.
     */
    public Optional<User> find(String identifier, String callingCode) {
        String value = identifier == null ? "" : identifier.trim();
        if (value.isEmpty()) {
            return Optional.empty();
        }
        if (value.contains("@")) {
            return userRepository.findByEmail(value);
        }
        Optional<User> byUsername = userRepository.findByUsernameIgnoreCase(value);
        if (byUsername.isPresent()) {
            return byUsername;
        }
        for (String form : phoneForms(value, callingCode)) {
            Optional<User> hit = userRepository.findByPhoneNumber(form);
            if (hit.isPresent()) {
                return hit;
            }
        }
        return Optional.empty();
    }

    private static Set<String> phoneForms(String raw, String callingCode) {
        Set<String> forms = new LinkedHashSet<>();
        String code = callingCode == null || callingCode.isBlank() ? PhoneNumbers.DEFAULT_CALLING_CODE : callingCode;
        String e164 = PhoneNumbers.toE164(raw, code);
        if (e164 == null) {
            return forms;
        }
        forms.add(e164);
        String digits = e164.substring(1);
        forms.add(digits);
        if (digits.startsWith(code) && digits.length() > code.length()) {
            forms.add(digits.substring(code.length()));
        }
        return forms;
    }
}
