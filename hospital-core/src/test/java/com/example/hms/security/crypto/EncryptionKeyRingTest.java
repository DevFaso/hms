package com.example.hms.security.crypto;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;
import java.util.Base64;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Key ring: one active key, older keys for decryption only")
class EncryptionKeyRingTest {

    private static final String LEGACY = "app.encryption.key";
    private static final String LIST = "app.encryption.keys";
    private static final String ACTIVE = "app.encryption.active-key-id";

    static byte[] raw(int seed) {
        byte[] raw = new byte[32];
        for (int i = 0; i < raw.length; i++) {
            raw[i] = (byte) (seed + i);
        }
        return raw;
    }

    static String b64(int seed) {
        return Base64.getEncoder().encodeToString(raw(seed));
    }

    static String hex(int seed) {
        return HexFormat.of().formatHex(raw(seed));
    }

    private static EncryptionKeyRing ring(String legacy, String list, String active) {
        return EncryptionKeyRing.parse(LEGACY, legacy, LIST, list, ACTIVE, active, EncryptionKeyRing.Encoding.BASE64);
    }

    @Test
    @DisplayName("nothing configured: the empty ring")
    void empty() {
        EncryptionKeyRing ring = ring("", " ", null);
        assertThat(ring.isEmpty()).isTrue();
        assertThat(ring.activeKeyId()).isNull();
        assertThat(ring.activeKey()).isNull();
        assertThat(ring.legacyKey()).isNull();
    }

    @Test
    @DisplayName("only the key that always existed: it is the legacy key and it is active")
    void legacyAlone() {
        EncryptionKeyRing ring = ring(b64(1), "", "");
        assertThat(ring.activeKeyId()).isEqualTo(EncryptionKeyRing.LEGACY_KEY_ID);
        assertThat(ring.activeKey().getEncoded()).isEqualTo(raw(1));
        assertThat(ring.keyIds()).containsExactly("legacy");
    }

    @Test
    @DisplayName("a list and an active id: that key encrypts, the others stay for decryption")
    void listed() {
        EncryptionKeyRing ring = ring(b64(1), " k2:" + b64(2) + " , 2027-01:" + b64(3) + ",", "2027-01");
        assertThat(ring.activeKeyId()).isEqualTo("2027-01");
        assertThat(ring.activeKey().getEncoded()).isEqualTo(raw(3));
        assertThat(ring.key("k2")).get().extracting(SecretKey::getEncoded).isEqualTo(raw(2));
        assertThat(ring.legacyKey().getEncoded()).isEqualTo(raw(1));
        assertThat(ring.keyIds()).containsExactly("legacy", "k2", "2027-01");
        assertThat(ring.key("nope")).isEmpty();
    }

    @Test
    @DisplayName("a list with no active id: the legacy key stays active (keys can be staged first)")
    void listedButLegacyStillActive() {
        EncryptionKeyRing ring = ring(b64(1), "k2:" + b64(2), "");
        assertThat(ring.activeKeyId()).isEqualTo("legacy");
    }

    @Test
    @DisplayName("no legacy key: the list works alone once an active id is named")
    void withoutLegacy() {
        EncryptionKeyRing ring = ring("", "k2:" + b64(2), "k2");
        assertThat(ring.activeKeyId()).isEqualTo("k2");
        assertThat(ring.legacyKey()).isNull();
        String listedOnly = "k2:" + b64(2);
        assertThatThrownBy(() -> ring("", listedOnly, ""))
            .isInstanceOf(EncryptionKeyRingException.class).hasMessageContaining(ACTIVE);
    }

    @Test
    @DisplayName("hex keys for the TOTP ring")
    void hexKeys() {
        EncryptionKeyRing ring = EncryptionKeyRing.parse("a", hex(4), "b", "t2:" + hex(5), "c", "t2",
            EncryptionKeyRing.Encoding.HEX);
        assertThat(ring.activeKey().getEncoded()).isEqualTo(raw(5));
        assertThat(ring.legacyKey().getEncoded()).isEqualTo(raw(4));
    }

    @Test
    @DisplayName("a configuration that cannot work stops at startup")
    void refusals() {
        assertThatThrownBy(() -> ring(b64(1), "", "k9")).hasMessageContaining("'k9'").hasMessageContaining(ACTIVE);
        assertThatThrownBy(() -> ring("", "", "k9")).hasMessageContaining(ACTIVE);
        assertThatThrownBy(() -> ring(b64(1), "k2:" + b64(2) + ",k2:" + b64(3), "")).hasMessageContaining("twice");
        assertThatThrownBy(() -> ring(b64(1), "legacy:" + b64(2), "")).hasMessageContaining("reserved");
        assertThatThrownBy(() -> ring(b64(1), "bad_id:" + b64(2), "")).hasMessageContaining("key id");
        assertThatThrownBy(() -> ring(b64(1), "has space:" + b64(2), "")).hasMessageContaining("key id");
        assertThatThrownBy(() -> ring(b64(1), b64(2), "")).hasMessageContaining("id:key");
        assertThatThrownBy(() -> ring(b64(1), "k2:AAAA", "")).hasMessageContaining("32 bytes");
        assertThatThrownBy(() -> ring("!!! not base64 !!!", "", "")).hasMessageContaining("Base64");
        assertThatThrownBy(() -> ring("AAAA", "", "")).hasMessageContaining("32 bytes");
    }

    @Test
    @DisplayName("no error message and no toString carries key material")
    void nothingLeaksKeyMaterial() {
        String secret = b64(7);
        String broken = secret.substring(0, 20) + "*" + secret.substring(21);
        assertThatThrownBy(() -> ring(b64(1), "k2:" + broken, ""))
            .satisfies(ex -> {
                assertThat(ex.getMessage()).doesNotContain(broken).doesNotContain(secret.substring(0, 12));
                assertThat(ex.getCause()).isNull();
            });
        assertThatThrownBy(() -> ring(b64(1), "k2:" + secret + ",k2:" + secret, ""))
            .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(secret));
        assertThatThrownBy(() -> ring(b64(1), secret, ""))
            .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(secret.substring(0, 12)));
        assertThat(ring(b64(1), "k2:" + secret, "k2").toString())
            .doesNotContain(secret).doesNotContain(b64(1)).contains("k2");
    }

    @Test
    @DisplayName("an id that is not well formed is never echoed")
    void safeId() {
        assertThat(EncryptionKeyRing.safeId("k2")).isEqualTo("k2");
        assertThat(EncryptionKeyRing.safeId("a b\n")).isEqualTo("(malformed)");
        assertThat(EncryptionKeyRing.safeId(null)).isEqualTo("(malformed)");
    }
}
