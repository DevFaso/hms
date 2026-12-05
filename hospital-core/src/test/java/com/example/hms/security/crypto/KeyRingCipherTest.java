package com.example.hms.security.crypto;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.example.hms.security.crypto.EncryptionKeyRingTest.b64;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Key ring cipher: writes with the active key, reads with the key the value names")
class KeyRingCipherTest {

    private static final KeyRingCipher CIPHER = new KeyRingCipher("gcm1:", "gcm2:", "test value");
    private static final String PLAIN = "Allergie : pénicilline (œdème de Quincke)";

    private static EncryptionKeyRing ring(String legacy, String list, String active) {
        return EncryptionKeyRing.parse("legacy", legacy, "list", list, "active", active,
            EncryptionKeyRing.Encoding.BASE64);
    }

    private static final EncryptionKeyRing OLD = ring(b64(1), "", "");
    private static final EncryptionKeyRing ROTATED = ring(b64(1), "k2:" + b64(2), "k2");
    private static final EncryptionKeyRing ROTATED_AGAIN = ring(b64(1), "k2:" + b64(2) + ",k3:" + b64(3), "k3");

    @Test
    @DisplayName("the legacy key active: the format is the one from before key ids")
    void legacyActiveKeepsTheOldFormat() {
        String stored = CIPHER.encrypt(OLD, PLAIN);
        assertThat(stored).startsWith("gcm1:").doesNotContain("gcm2:");
        assertThat(CIPHER.keyIdOf(stored)).isEqualTo("legacy");
        assertThat(CIPHER.decrypt(OLD, stored)).isEqualTo(PLAIN);
    }

    @Test
    @DisplayName("another key active: the stored value carries its id")
    void activeKeyIdIsStored() {
        String stored = CIPHER.encrypt(ROTATED, PLAIN);
        assertThat(stored).startsWith("gcm2:k2:").doesNotContain("pénicilline");
        assertThat(CIPHER.keyIdOf(stored)).isEqualTo("k2");
        assertThat(CIPHER.isOnActiveKey(ROTATED, stored)).isTrue();
        assertThat(CIPHER.isOnActiveKey(ROTATED_AGAIN, stored)).isFalse();
        assertThat(CIPHER.decrypt(ROTATED, stored)).isEqualTo(PLAIN);
    }

    @Test
    @DisplayName("after a rotation, values from every earlier key still read")
    void oldAndNewBothDecrypt() {
        String v1 = CIPHER.encrypt(OLD, PLAIN);
        String v2 = CIPHER.encrypt(ROTATED, PLAIN);
        String v3 = CIPHER.encrypt(ROTATED_AGAIN, PLAIN);
        assertThat(v3).startsWith("gcm2:k3:");
        for (String stored : new String[] {v1, v2, v3}) {
            assertThat(CIPHER.decrypt(ROTATED_AGAIN, stored)).isEqualTo(PLAIN);
        }
    }

    @Test
    @DisplayName("two encryptions of one value differ (random IV)")
    void randomIv() {
        assertThat(CIPHER.encrypt(ROTATED, PLAIN)).isNotEqualTo(CIPHER.encrypt(ROTATED, PLAIN));
    }

    @Test
    @DisplayName("a key id the ring does not hold: refused, and said to be a missing key")
    void missingKey() {
        String stored = CIPHER.encrypt(ROTATED_AGAIN, PLAIN);
        assertThatThrownBy(() -> CIPHER.decrypt(ROTATED, stored))
            .isInstanceOfSatisfying(EncryptionKeyRingException.class, ex -> {
                assertThat(ex.isKeyMissing()).isTrue();
                assertThat(ex.getMessage()).contains("'k3'").doesNotContain(stored);
            });
        // A value from before key ids, read by a ring that no longer has the legacy key.
        String legacy = CIPHER.encrypt(OLD, PLAIN);
        assertThatThrownBy(() -> CIPHER.decrypt(ring("", "k2:" + b64(2), "k2"), legacy))
            .isInstanceOfSatisfying(EncryptionKeyRingException.class, ex -> {
                assertThat(ex.isKeyMissing()).isTrue();
                assertThat(ex.getMessage()).contains("'legacy'");
            });
        assertThatThrownBy(() -> CIPHER.decrypt(EncryptionKeyRing.empty(), legacy))
            .isInstanceOfSatisfying(EncryptionKeyRingException.class, ex -> assertThat(ex.isKeyMissing()).isTrue());
    }

    @Test
    @DisplayName("the wrong key under the right id: refused, never garbage")
    void wrongKey() {
        String stored = CIPHER.encrypt(ROTATED, PLAIN);
        EncryptionKeyRing impostor = ring(b64(1), "k2:" + b64(9), "k2");
        assertThatThrownBy(() -> CIPHER.decrypt(impostor, stored))
            .isInstanceOfSatisfying(EncryptionKeyRingException.class, ex -> {
                assertThat(ex.isKeyMissing()).isFalse();
                assertThat(ex.getMessage()).contains("Failed to decrypt").doesNotContain(stored);
            });
        String legacy = CIPHER.encrypt(OLD, PLAIN);
        EncryptionKeyRing otherLegacy = ring(b64(9), "", "");
        assertThatThrownBy(() -> CIPHER.decrypt(otherLegacy, legacy))
            .isInstanceOf(EncryptionKeyRingException.class).hasMessageContaining("Failed to decrypt");
    }

    @Test
    @DisplayName("a value relabelled with another key id does not decrypt, even when both hold the same key")
    void keyIdIsAuthenticated() {
        EncryptionKeyRing twins = ring(b64(1), "k2:" + b64(2) + ",k3:" + b64(2), "k2");
        String stored = CIPHER.encrypt(twins, PLAIN);
        String relabelled = "gcm2:k3:" + stored.substring("gcm2:k2:".length());
        assertThatThrownBy(() -> CIPHER.decrypt(twins, relabelled)).isInstanceOf(EncryptionKeyRingException.class);
    }

    @Test
    @DisplayName("a damaged value is refused without quoting it")
    void damaged() {
        for (String stored : new String[] {"gcm2:k2:###not-base64###", "gcm2:k2:AAAA", "gcm1:AAAA", "gcm2:k2",
            "gcm2::AAAA", "gcm2:bad id:AAAA", "gcm2:legacy:AAAA"}) {
            assertThatThrownBy(() -> CIPHER.decrypt(ROTATED, stored))
                .isInstanceOfSatisfying(EncryptionKeyRingException.class,
                    ex -> assertThat(ex.getMessage()).doesNotContain("###").doesNotContain("bad id"));
        }
    }

    @Test
    @DisplayName("what is not ciphertext of this family is recognised as such")
    void notCiphertext() {
        assertThat(CIPHER.isCiphertext("plain text")).isFalse();
        assertThat(CIPHER.isCiphertext(null)).isFalse();
        assertThat(CIPHER.isCiphertext("ENC:abc")).isFalse();
        assertThat(CIPHER.keyIdOf("plain text")).isNull();
        assertThat(CIPHER.isCiphertext("gcm1:x")).isTrue();
        assertThat(CIPHER.isCiphertext("gcm2:k2:x")).isTrue();
    }

    @Test
    @DisplayName("no active key: encryption is refused")
    void noActiveKey() {
        EncryptionKeyRing none = EncryptionKeyRing.empty();
        assertThatThrownBy(() -> CIPHER.encrypt(none, PLAIN))
            .isInstanceOf(EncryptionKeyRingException.class);
    }
}
