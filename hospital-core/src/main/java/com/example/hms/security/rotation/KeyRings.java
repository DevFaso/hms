package com.example.hms.security.rotation;

import com.example.hms.security.BlindIndexKeyHolder;
import com.example.hms.security.EncryptedStringConverter;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.EncryptionKeyRingException;
import com.example.hms.security.crypto.KeyRingCipher;
import com.example.hms.security.crypto.TotpSecretEncryptor;
import org.springframework.stereotype.Component;

/**
 * The ring of each {@link EncryptedColumn.Family}, and the cipher of each family that encrypts, for the
 * rotation tooling.
 */
@Component
public class KeyRings {

    private final TotpSecretEncryptor totp;

    public KeyRings(TotpSecretEncryptor totp) {
        this.totp = totp;
    }

    public EncryptionKeyRing ring(EncryptedColumn.Family family) {
        return switch (family) {
            case TOTP -> totp.ring();
            case INDEX -> BlindIndexKeyHolder.getRing();
            case FIELD -> EncryptionKeyHolder.getRing();
        };
    }

    public KeyRingCipher cipher(EncryptedColumn.Family family) {
        return switch (family) {
            case TOTP -> TotpSecretEncryptor.CIPHER;
            case FIELD -> EncryptedStringConverter.CIPHER;
            case INDEX -> throw new EncryptionKeyRingException("The index key ring has no cipher: it makes keyed"
                + " hashes, not ciphertext");
        };
    }
}
