package com.example.hms.security.index;

import com.example.hms.enums.RecoveryContactType;
import com.example.hms.model.PhoneOtpChallenge;
import com.example.hms.model.UserRecoveryContact;
import com.example.hms.security.BlindIndex;
import com.example.hms.utility.PatientMatchKeys;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Contact lookups never infer a country from a national number. */
public final class ContactIdentifierIndexes {
    private ContactIdentifierIndexes() { }

    public static String recoveryEntry(RecoveryContactType type, String value) {
        var label = recoveryLabel(type);
        return label == null || !BlindIndex.isConfigured()
            || (type == RecoveryContactType.PHONE && !PatientMatchKeys.namesItsCountry(value))
            ? null : BlindIndex.of(label, value);
    }
    public static String otpEntry(String value) {
        var label = otpLabel(value);
        return BlindIndex.isConfigured() && label != null ? BlindIndex.of(label, value) : null;
    }
    public static List<String> otpCandidates(String value) {
        var label = otpLabel(value);
        return BlindIndex.isConfigured() && label != null ? BlindIndex.candidates(label, value) : List.of();
    }
    private static BlindIndex.Label otpLabel(String value) {
        if (!PatientMatchKeys.looksLikePhone(value)) return null;
        return PatientMatchKeys.namesItsCountry(value) ? BlindIndex.Label.OTP_PHONE : BlindIndex.Label.OTP_PHONE_NATIONAL;
    }
    public static java.util.Set<String> otpPlaintextForms(String value) {
        if (value == null) return java.util.Set.of();
        if (!PatientMatchKeys.namesItsCountry(value)) return java.util.Set.of(value.strip());
        String digits = BlindIndex.normalise(BlindIndex.Label.OTP_PHONE, value);
        return digits == null ? java.util.Set.of(value.strip()) : java.util.Set.of("+" + digits, "00" + digits, digits);
    }
    private static BlindIndex.Label recoveryLabel(RecoveryContactType type) {
        if (type == RecoveryContactType.EMAIL) return BlindIndex.Label.RECOVERY_CONTACT_EMAIL;
        return type == RecoveryContactType.PHONE ? BlindIndex.Label.RECOVERY_CONTACT_PHONE : null;
    }
    public static boolean sameRecovery(RecoveryContactType type, String stored, String typed) {
        if (type == RecoveryContactType.PHONE) return samePhone(stored, typed);
        return stored != null && typed != null
            && Objects.equals(stored.strip().toLowerCase(Locale.ROOT), typed.strip().toLowerCase(Locale.ROOT));
    }
    public static boolean samePhone(String stored, String typed) {
        if (stored == null || typed == null) return false;
        boolean firstCountry = PatientMatchKeys.namesItsCountry(stored);
        boolean secondCountry = PatientMatchKeys.namesItsCountry(typed);
        if (firstCountry || secondCountry) {
            if (!firstCountry || !secondCountry) return false;
            String first = BlindIndex.normalise(BlindIndex.Label.OTP_PHONE, stored);
            return first != null && first.equals(BlindIndex.normalise(BlindIndex.Label.OTP_PHONE, typed));
        }
        return stored.strip().equals(typed.strip());
    }
    public static void stamp(Object entity) {
        if (entity instanceof UserRecoveryContact contact) {
            contact.setContactValueBidx(recoveryEntry(contact.getContactType(), contact.getContactValue()));
        } else if (entity instanceof PhoneOtpChallenge challenge) {
            challenge.setPhoneNumberBidx(otpEntry(challenge.getPhoneNumber()));
        }
    }
}
