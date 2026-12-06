package com.example.hms.architecture;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * No encryption call site goes around the key ring.
 *
 * <p>Field values and TOTP secrets are encrypted and decrypted in one place
 * ({@code KeyRingCipher}), with the key the ring chooses. Code that built its own cipher from a
 * configured key, read a key straight from the holder, or recognised ciphertext by its prefix on its
 * own, would keep working today and silently stop following a key rotation. Each rule below names the
 * only files allowed to do one of those things; a new one fails here until it goes through the ring.
 */
@DisplayName("Encryption call sites all go through the key ring")
class EncryptionCallSiteGuardTest {

    private static final Path MAIN_JAVA = Paths.get("src/main/java");
    private static final String BASE = "com/example/hms/";

    private static final String CIPHER = BASE + "security/crypto/KeyRingCipher.java";
    private static final String FIELD_CONVERTER = BASE + "security/EncryptedStringConverter.java";
    private static final String KEY_HOLDER = BASE + "security/EncryptionKeyHolder.java";
    private static final String TOTP = BASE + "security/crypto/TotpSecretEncryptor.java";
    private static final String KEY_RINGS = BASE + "security/rotation/KeyRings.java";
    private static final String NATIONAL_ID = BASE + "security/PatientNationalUniqueId.java";
    private static final String BLIND_INDEX = BASE + "security/BlindIndex.java";
    private static final String INDEX_KEY_HOLDER = BASE + "security/BlindIndexKeyHolder.java";
    /** Signs outgoing webhook bodies with the subscriber's own secret: no key ring involved. */
    private static final String WEBHOOK_SIGNER = BASE + "service/webhook/WebhookSigner.java";
    /** The tenant archive export: its own envelope and its own key, not a stored column. */
    private static final String TENANT_ARCHIVE = BASE + "service/tenant/TenantArchiveEncryptionServiceImpl.java";

    private static final Map<String, String> SOURCES = new TreeMap<>();

    @BeforeAll
    static void readSources() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN_JAVA)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                SOURCES.put(MAIN_JAVA.relativize(file).toString().replace('\\', '/'),
                    Files.readString(file, StandardCharsets.UTF_8));
            }
        }
        assertThat(SOURCES).as("run from hospital-core").containsKeys(CIPHER, FIELD_CONVERTER, TOTP);
    }

    private static Set<String> filesMatching(String regex) {
        Pattern pattern = Pattern.compile(regex);
        Set<String> found = new TreeSet<>();
        SOURCES.forEach((file, source) -> {
            if (pattern.matcher(source).find()) {
                found.add(file);
            }
        });
        return found;
    }

    @Test
    @DisplayName("only the key ring cipher builds a cipher")
    void onlyTheRingCipherBuildsACipher() {
        assertThat(filesMatching("Cipher\\s*\\.\\s*getInstance\\s*\\("))
            .as("Encrypt through EncryptedStringConverter (or KeyRingCipher), never with a cipher of your own")
            .containsExactlyInAnyOrder(CIPHER, TENANT_ARCHIVE);
    }

    @Test
    @DisplayName("only the two converters own a key ring cipher")
    void onlyTheTwoFamiliesExist() {
        assertThat(filesMatching("new\\s+KeyRingCipher\\s*\\("))
            .as("A third family of stored ciphertext needs its ring, its columns in the registry and its runbook")
            .containsExactlyInAnyOrder(FIELD_CONVERTER, TOTP);
    }

    @Test
    @DisplayName("the field key ring is read only by the converter and the rotation tooling")
    void theRingIsNotReadDirectly() {
        assertThat(filesMatching("EncryptionKeyHolder\\s*\\.\\s*getRing\\s*\\("))
            .containsExactlyInAnyOrder(FIELD_CONVERTER, KEY_RINGS);
    }

    @Test
    @DisplayName("the bare legacy key is read only for the national-ID lookup index, never to encrypt")
    void theBareKeyIsNotUsedToEncrypt() {
        assertThat(filesMatching("EncryptionKeyHolder\\s*\\.\\s*getKey\\s*\\("))
            .as("EncryptionKeyHolder.getKey() is not an encryption key accessor; use EncryptedStringConverter")
            .containsExactly(NATIONAL_ID);
        assertThat(SOURCES.get(NATIONAL_ID)).as("a keyed hash, not a cipher").contains("Mac.getInstance")
            .doesNotContain("Cipher");
    }

    @Test
    @DisplayName("the index key ring is read only by the blind index and the rotation tooling")
    void theIndexRingIsNotReadDirectly() {
        assertThat(filesMatching("BlindIndexKeyHolder\\s*\\.\\s*getRing\\s*\\("))
            .as("A keyed hash of an identifier is made by BlindIndex, with the label and the normalised form"
                + " it defines; a second call site would index the same value differently")
            .containsExactlyInAnyOrder(BLIND_INDEX, KEY_RINGS);
        assertThat(SOURCES.get(BLIND_INDEX)).as("a keyed hash, not a cipher, and never the encryption key")
            .contains("Mac.getInstance").doesNotContain("Cipher").doesNotContain("EncryptionKeyHolder");
    }

    @Test
    @DisplayName("nobody else computes a keyed hash")
    void onlyKnownFilesComputeAnHmac() {
        assertThat(filesMatching("Mac\\s*\\.\\s*getInstance\\s*\\("))
            .as("An index of an identifier goes through BlindIndex and the index key ring")
            .containsExactlyInAnyOrder(BLIND_INDEX, NATIONAL_ID, WEBHOOK_SIGNER);
    }

    @Test
    @DisplayName("the index key properties are injected only into their holder")
    void theIndexKeyPropertiesAreReadInOnePlace() {
        assertThat(filesMatching("\\$\\{app\\.encryption\\.index\\.")).containsExactly(INDEX_KEY_HOLDER);
        assertThat(filesMatching("getenv\\s*\\(\\s*\"APP_INDEX_"))
            .as("no index key read straight from the environment").isEmpty();
        assertThat(filesMatching("getProperty\\s*\\(\\s*\"app\\.encryption\\.index\\."))
            .as("no index key read straight from the Environment").isEmpty();
    }

    @Test
    @DisplayName("the key properties are injected only into the holder and the TOTP encryptor")
    void theKeyPropertiesAreReadInOnePlaceEach() {
        assertThat(filesMatching("\\$\\{app\\.encryption\\.(key|keys|active-key-id)\\b"))
            .containsExactly(KEY_HOLDER);
        assertThat(filesMatching("\\$\\{app\\.security\\.totp-encryption-")).containsExactly(TOTP);
        assertThat(filesMatching("getenv\\s*\\(\\s*\"(APP_ENCRYPTION_|TOTP_ENCRYPTION_)"))
            .as("no key read straight from the environment").isEmpty();
        assertThat(filesMatching("getProperty\\s*\\(\\s*\"app\\.(encryption\\.|security\\.totp-encryption-)"))
            .as("no key read straight from the Environment").isEmpty();
    }

    @Test
    @DisplayName("nobody recognises ciphertext by a prefix literal of their own")
    void noPrefixSniffing() {
        assertThat(filesMatching("\"(gcm1:|gcm2:|ENC:|ENC2:)\""))
            .as("Ask the cipher (isCiphertext / keyIdOf); a private prefix check misses the keyed format")
            .containsExactlyInAnyOrder(FIELD_CONVERTER, TOTP);
    }

    @Test
    @DisplayName("every class that encrypts by hand, outside an entity mapping, is known to the rotation registry")
    void handWrittenCallSitesAreRegistered() {
        // Each of these writes or reads ciphertext with SQL instead of an entity field. The comment says
        // which registry entry covers its column. A new file here must use EncryptedStringConverter AND
        // have its column in the registry: an entity field covers itself, a table with no entity goes in
        // EncryptedColumnRegistry.SQL_ONLY.
        assertThat(filesMatching("new\\s+EncryptedStringConverter\\s*\\(")).containsExactlyInAnyOrder(
            // {"sealed": ciphertext} in Notification.messageArgs: discovered as a SEALED_JSON column.
            BASE + "model/converter/SealedJsonListConverter.java",
            // Backfills of entity columns: discovered through the entities.
            BASE + "security/PhiTextEncryptionBackfill.java",
            BASE + "service/platform/CredentialReferenceEncryptionBackfill.java",
            // security.mobile_push_devices.token_ciphertext: EncryptedColumnRegistry.SQL_ONLY.
            BASE + "service/MobilePushDeviceService.java",
            BASE + "service/push/PatientChatPushDelivery.java");
        assertThat(SOURCES.get(BASE + "security/rotation/EncryptedColumnRegistry.java"))
            .contains("\"security.mobile_push_devices\"").contains("\"token_ciphertext\"");
    }

    @Test
    @DisplayName("the backfills that select plaintext by prefix know both ciphertext prefixes")
    void backfillsKnowBothPrefixes() {
        Pattern legacyOnly = Pattern.compile("\\b(\\w+) NOT LIKE 'gcm1:%'(?! AND \\1 NOT LIKE 'gcm2:%')");
        Set<String> stale = new TreeSet<>();
        SOURCES.forEach((file, source) -> {
            if (legacyOnly.matcher(source).find()) {
                stale.add(file);
            }
        });
        assertThat(stale)
            .as("A plaintext test that only excludes gcm1: would encrypt a gcm2: value a second time")
            .isEmpty();
    }
}
