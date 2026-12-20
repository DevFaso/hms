package com.example.hms.payload.dto.staff;

import java.util.UUID;

/**
 * QA r111 P3-05 (privacy): one account the staff form may link a staff record to. A name and a username, never an
 * e-mail address or a phone number: the picker only has to tell people apart. {@code StaffPickerPrivacyGuardTest}
 * fails if a contact field is added here.
 */
public record StaffEligibleUserDTO(UUID id, String name, String username) {
}
