package com.example.hms.payload.dto.identifiersearch;

import com.example.hms.validation.RejectsUnknownFields;
import java.time.LocalDate;

/**
 * What the registration form has typed, for {@code POST /patients/registration-match}: a contact
 * and/or the identity (QA D1061 / D1064). Every field is optional; the birth date is ISO
 * (yyyy-mm-dd), as the query parameter was. A record whose home is another organisation is proposed only on a
 * matching identity (names, date of birth, and a phone or national ID that match it).
 */
@RejectsUnknownFields(RejectsUnknownFields.Kind.SEARCH)
public record RegistrationMatchRequestDTO(String email, String phone, String firstName, String lastName,
                                          LocalDate dateOfBirth, String nationalUniqueId) {

    /** Never prints a value: a search's terms identify people. */
    @Override
    public String toString() {
        return "RegistrationMatchRequestDTO[email=" + Redacted.presence(email)
            + ", phone=" + Redacted.presence(phone)
            + ", firstName=" + Redacted.presence(firstName)
            + ", lastName=" + Redacted.presence(lastName)
            + ", dateOfBirth=" + Redacted.presence(dateOfBirth)
            + ", nationalUniqueId=" + Redacted.presence(nationalUniqueId) + "]";
    }
}
