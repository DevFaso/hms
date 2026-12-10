package com.example.hms.model.converter;

import com.example.hms.security.EncryptedIdentifierConverter;
import jakarta.persistence.Converter;

/** Localized in-basket arguments may contain the same identifiers as their text. Legacy arrays remain readable. */
@Converter(autoApply = false)
public class SealedIdentifierJsonListConverter extends SealedJsonListConverter {
    public SealedIdentifierJsonListConverter() { super(new EncryptedIdentifierConverter()); }
}
