package com.example.hms.security;

import com.example.hms.security.crypto.EncryptionKeyRingException;
import jakarta.persistence.Converter;

/**
 * The converter of identifier columns (names, phone numbers, e-mail addresses, record and policy
 * numbers): {@link EncryptedStringConverter} behind {@link IdentifierEncryptionSwitch}.
 *
 * <ul>
 *   <li>Switch off (the default): a value is written as it is. Nothing changes in the table.</li>
 *   <li>Switch on: a value is written encrypted, with the same cipher, key ring and stored format as
 *       every other encrypted column.</li>
 *   <li>Reading is the same in both positions: ciphertext is decrypted, anything else is returned as
 *       stored. So the switch can go on, and off again, while rows of both kinds exist.</li>
 * </ul>
 *
 * <p>A column under this converter cannot be compared, sorted or made unique in SQL once the switch is
 * on: every such use goes through {@link BlindIndex}. It is a subclass so that the key-rotation registry
 * ({@code EncryptedColumnRegistry}) covers its columns with no list to maintain.
 *
 * <p>Apply per field with {@code @Convert(converter = EncryptedIdentifierConverter.class)}; never
 * {@code autoApply}.
 */
@Converter(autoApply = false)
public class EncryptedIdentifierConverter extends EncryptedStringConverter {

    /**
     * Reads a candidate from a legacy index scan. The maintenance pass reports unreadable rows.
     * Direct reads still fail if their ciphertext cannot be opened.
     */
    public String readSearchCandidate(String stored) {
        try {
            return convertToEntityAttribute(stored);
        } catch (EncryptionKeyRingException unreadable) {
            return null;
        }
    }

    @Override
    public String convertToDatabaseColumn(String attribute) {
        if (!IdentifierEncryptionSwitch.isOn()) {
            return attribute;
        }
        return super.convertToDatabaseColumn(attribute);
    }
}
