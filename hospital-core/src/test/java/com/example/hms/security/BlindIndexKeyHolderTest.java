package com.example.hms.security;

import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.EncryptionKeyRingException;
import com.example.hms.security.crypto.TotpSecretEncryptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The index key ring at startup: what it accepts, what stops the application, and that a refusal names
 * the variable and never the key. Every key here is generated for the test.
 */
@DisplayName("Blind-index key ring: configuration and startup refusals")
class BlindIndexKeyHolderTest {

    private static final SecureRandom RANDOM = new SecureRandom();

    private EncryptionKeyRing fieldRingBefore;
    private EncryptionKeyRing indexRingBefore;
    private boolean switchBefore;

    @BeforeEach
    void remember() {
        fieldRingBefore = EncryptionKeyHolder.getRing();
        indexRingBefore = BlindIndexKeyHolder.getRing();
        switchBefore = IdentifierEncryptionSwitch.isOn();
        EncryptionKeyHolder.setRingForTesting(null);
        BlindIndexKeyHolder.setRingForTesting(null);
    }

    @AfterEach
    void restore() {
        EncryptionKeyHolder.setRingForTesting(fieldRingBefore);
        BlindIndexKeyHolder.setRingForTesting(indexRingBefore);
        IdentifierEncryptionSwitch.setForTesting(switchBefore);
    }

    private static byte[] newKey() {
        byte[] key = new byte[32];
        RANDOM.nextBytes(key);
        return key;
    }

    private static String b64(byte[] raw) {
        return Base64.getEncoder().encodeToString(raw);
    }

    private static BlindIndexKeyHolder holder(String key, String keys, String active, boolean switchOn) {
        return new BlindIndexKeyHolder(key, keys, active, switchOn, EncryptionKeyRing.empty());
    }

    @Test
    @DisplayName("nothing configured: the ring is empty and the application starts as before")
    void nothingConfigured() {
        assertThatCode(() -> holder("", "", "", false).init()).doesNotThrowAnyException();
        assertThat(BlindIndexKeyHolder.getRing().isEmpty()).isTrue();
    }

    @Test
    @DisplayName("one key: it is the active key, under the id 'legacy'")
    void oneKey() {
        holder(b64(newKey()), "", "", false).init();
        assertThat(BlindIndexKeyHolder.getRing().activeKeyId()).isEqualTo(EncryptionKeyRing.LEGACY_KEY_ID);
        assertThat(BlindIndexKeyHolder.getRing().keyIds()).containsExactly(EncryptionKeyRing.LEGACY_KEY_ID);
    }

    @Test
    @DisplayName("a listed key can be the active one, the first key kept for lookups")
    void listedActiveKey() {
        holder(b64(newKey()), "i2:" + b64(newKey()), "i2", false).init();
        assertThat(BlindIndexKeyHolder.getRing().activeKeyId()).isEqualTo("i2");
        assertThat(BlindIndexKeyHolder.getRing().keyIds()).containsExactlyInAnyOrder("legacy", "i2");
    }

    @Test
    @DisplayName("a key that is not Base64 stops the start, naming APP_INDEX_KEY and not the value")
    void malformedKeyNamesTheVariableOnly() {
        String malformed = "not*base64*" + HexFormat.of().formatHex(newKey());
        BlindIndexKeyHolder holder = holder(malformed, "", "", false);
        assertThatThrownBy(holder::init)
            .isInstanceOf(EncryptionKeyRingException.class)
            .hasMessageContaining("APP_INDEX_KEY")
            .hasNoCause()
            .satisfies(ex -> assertThat(trace(ex)).doesNotContain(malformed).doesNotContain("not*base64"));
        assertThat(BlindIndexKeyHolder.getRing().isEmpty()).as("a refused ring is not installed").isTrue();
    }

    @Test
    @DisplayName("a key of the wrong length stops the start, naming the variable and the length only")
    void wrongLengthKeyNamesTheVariableOnly() {
        byte[] sixteen = new byte[16];
        RANDOM.nextBytes(sixteen);
        String shortKey = b64(sixteen);
        BlindIndexKeyHolder holder = holder(shortKey, "", "", false);
        assertThatThrownBy(holder::init)
            .isInstanceOf(EncryptionKeyRingException.class)
            .hasMessageContaining("APP_INDEX_KEY")
            .hasMessageContaining("32 bytes")
            .satisfies(ex -> assertThat(trace(ex)).doesNotContain(shortKey));
    }

    @Test
    @DisplayName("a malformed listed key stops the start, naming APP_INDEX_KEYS and the key id, not the value")
    void malformedListedKeyNamesTheVariableAndTheId() {
        String malformed = "zz" + HexFormat.of().formatHex(newKey());
        BlindIndexKeyHolder holder = holder(b64(newKey()), "i2:" + malformed, "i2", false);
        assertThatThrownBy(holder::init)
            .isInstanceOf(EncryptionKeyRingException.class)
            .hasMessageContaining("APP_INDEX_KEYS")
            .hasMessageContaining("'i2'")
            .satisfies(ex -> assertThat(trace(ex)).doesNotContain(malformed));
    }

    @Test
    @DisplayName("an active id that names no key stops the start")
    void unknownActiveKeyId() {
        BlindIndexKeyHolder holder = holder(b64(newKey()), "", "i9", false);
        assertThatThrownBy(holder::init)
            .isInstanceOf(EncryptionKeyRingException.class)
            .hasMessageContaining("APP_INDEX_ACTIVE_KEY_ID");
    }

    @Test
    @DisplayName("an index key that is also a field-encryption key stops the start")
    void theIndexKeyIsNeverTheFieldKey() {
        byte[] shared = newKey();
        EncryptionKeyHolder.setRingForTesting(EncryptionKeyRing.parse("field", b64(newKey()), "list",
            "k2:" + b64(shared), "active", "", EncryptionKeyRing.Encoding.BASE64));
        BlindIndexKeyHolder holder = holder(b64(shared), "", "", false);
        assertThatThrownBy(holder::init)
            .isInstanceOf(EncryptionKeyRingException.class)
            .hasMessageContaining("APP_INDEX_KEY")
            .hasMessageContaining("key of its own")
            .satisfies(ex -> assertThat(trace(ex)).doesNotContain(b64(shared)));
        assertThat(BlindIndexKeyHolder.getRing().isEmpty()).isTrue();
    }

    @Test
    @DisplayName("an index key that is also a TOTP key stops the start")
    void theIndexKeyIsNeverTheTotpKey() {
        byte[] shared = newKey();
        EncryptionKeyRing totp = new TotpSecretEncryptor(HexFormat.of().formatHex(shared)).ring();
        BlindIndexKeyHolder holder = new BlindIndexKeyHolder("", "i2:" + b64(shared), "i2", false, totp);
        assertThatThrownBy(holder::init)
            .isInstanceOf(EncryptionKeyRingException.class)
            .hasMessageContaining("'i2'")
            .hasMessageContaining("key of its own");
    }

    @Test
    @DisplayName("a separate index key next to the field key is accepted")
    void aSeparateKeyIsAccepted() {
        EncryptionKeyHolder.setRingForTesting(EncryptionKeyRing.parse("field", b64(newKey()), "list", "",
            "active", "", EncryptionKeyRing.Encoding.BASE64));
        assertThatCode(() -> holder(b64(newKey()), "", "", true).init()).doesNotThrowAnyException();
        assertThat(EncryptionKeyHolder.holdsKey(newKey())).isFalse();
    }

    @Test
    @DisplayName("identifier encryption switched on with no index key stops the start")
    void theSwitchNeedsAnIndexKey() {
        BlindIndexKeyHolder holder = holder("", "", "", true);
        assertThatThrownBy(holder::init)
            .isInstanceOf(EncryptionKeyRingException.class)
            .hasMessageContaining(IdentifierEncryptionSwitch.PROPERTY)
            .hasMessageContaining("APP_INDEX_KEY");
    }

    @Test
    @DisplayName("identifier encryption switched on with no field-encryption key stops the start")
    void theSwitchNeedsAFieldKey() {
        BlindIndexKeyHolder holder = holder(b64(newKey()), "", "", true);
        assertThatThrownBy(holder::init)
            .isInstanceOf(EncryptionKeyRingException.class)
            .hasMessageContaining(IdentifierEncryptionSwitch.PROPERTY)
            .hasMessageContaining("APP_ENCRYPTION_KEY");
        assertThat(BlindIndexKeyHolder.getRing().isEmpty()).as("a refused ring is not installed").isTrue();
    }

    @Test
    @DisplayName("the application does not start with the switch on and no field-encryption key")
    void theApplicationRefusesTheSwitchWithoutAFieldKey() {
        application()
            .withPropertyValues("app.encryption.index.key=" + b64(newKey()), "app.encryption.identifiers.enabled=true")
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("APP_ENCRYPTION_KEY");
            });
    }

    // ---- through Spring: what an operator sees when the application starts -------------------------

    private static ApplicationContextRunner application() {
        return new ApplicationContextRunner()
            .withBean(IdentifierEncryptionSwitch.class)
            .withBean(EncryptionKeyHolder.class)
            .withBean(BlindIndexKeyHolder.class);
    }

    @Test
    @DisplayName("the application does not start on a malformed index key, and its failure never shows the value")
    void theApplicationRefusesAMalformedIndexKey() {
        String malformed = "not*base64*" + HexFormat.of().formatHex(newKey());
        application()
            .withPropertyValues("app.encryption.key=" + b64(newKey()), "app.encryption.index.key=" + malformed)
            .run(context -> {
                assertThat(context).hasFailed();
                Throwable failure = context.getStartupFailure();
                assertThat(failure).rootCause().isInstanceOf(EncryptionKeyRingException.class)
                    .hasMessageContaining("APP_INDEX_KEY");
                assertThat(trace(failure)).doesNotContain(malformed).doesNotContain("not*base64");
            });
    }

    @Test
    @DisplayName("the application does not start when the index key is the field key")
    void theApplicationRefusesASharedKey() {
        String shared = b64(newKey());
        application()
            .withPropertyValues("app.encryption.key=" + shared, "app.encryption.index.key=" + shared)
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("key of its own");
                assertThat(trace(context.getStartupFailure())).doesNotContain(shared);
            });
    }

    @Test
    @DisplayName("the application does not start with the switch on and no index key")
    void theApplicationRefusesTheSwitchWithoutAKey() {
        application()
            .withPropertyValues("app.encryption.key=" + b64(newKey()), "app.encryption.identifiers.enabled=true")
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining(IdentifierEncryptionSwitch.PROPERTY);
            });
    }

    @Test
    @DisplayName("the application starts with nothing new configured: no index key, switch off")
    void theApplicationStartsUnchanged() {
        application()
            .withPropertyValues("app.encryption.key=" + b64(newKey()))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(BlindIndexKeyHolder.getRing().isEmpty()).isTrue();
                assertThat(IdentifierEncryptionSwitch.isOn()).isFalse();
            });
    }

    @Test
    @DisplayName("the application starts with a separate index key and the switch on")
    void theApplicationStartsWithAnIndexKey() {
        application()
            .withPropertyValues("app.encryption.key=" + b64(newKey()), "app.encryption.index.key=" + b64(newKey()),
                "app.encryption.identifiers.enabled=true")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(BlindIndexKeyHolder.getRing().activeKeyId()).isEqualTo("legacy");
                assertThat(IdentifierEncryptionSwitch.isOn()).isTrue();
            });
    }

    /** The whole failure as it would be printed: every message and every cause. */
    private static String trace(Throwable failure) {
        StringWriter out = new StringWriter();
        failure.printStackTrace(new PrintWriter(out));
        return out.toString();
    }
}
