package com.example.hms.security.rotation;

import com.example.hms.security.EncryptedStringConverter;
import com.example.hms.security.EncryptionKeyHolder;
import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.KeyRingCipher;
import com.example.hms.security.crypto.TotpSecretEncryptor;
import org.springframework.stereotype.Component;

/** The ring and the cipher of each {@link EncryptedColumn.Family}, for the rotation tooling. */
@Component
public class KeyRings {

    private final TotpSecretEncryptor totp;

    public KeyRings(TotpSecretEncryptor totp) {
        this.totp = totp;
    }

    public EncryptionKeyRing ring(EncryptedColumn.Family family) {
        return family == EncryptedColumn.Family.TOTP ? totp.ring() : EncryptionKeyHolder.getRing();
    }

    public KeyRingCipher cipher(EncryptedColumn.Family family) {
        return family == EncryptedColumn.Family.TOTP ? TotpSecretEncryptor.CIPHER : EncryptedStringConverter.CIPHER;
    }
}
