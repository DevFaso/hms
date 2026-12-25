package com.example.hms.i18n;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * R118 M-2: a labour transfer refused because the receiving hospital does not
 * know her (or her records are not shared with it) left the midwife with no
 * way forward. Every refusal of that class says who acts next: the receiving
 * hospital's reception adds her to its patients, then the transfer is retried.
 *
 * <p>The sharing rule itself is unchanged, and the cross-organisation refusal
 * still reads the same whether she is registered there or not
 * (LaborServiceImplTest): its sentence is conditional, never a statement of
 * where she is a patient.
 */
class LabourTransferRefusalWayForwardTest {

    @ParameterizedTest
    @CsvSource({
        "messages-maternity.properties, maternity.labor.transfer.notShared, reception, again",
        "messages-maternity_en.properties, maternity.labor.transfer.notShared, reception, again",
        "messages-maternity_fr.properties, maternity.labor.transfer.notShared, accueil, recommencez",
        "messages-maternity_es.properties, maternity.labor.transfer.notShared, recepción, repita",
        "messages-maternity.properties, maternity.labor.transfer.notRegisteredAtDestination, reception, again",
        "messages-maternity_en.properties, maternity.labor.transfer.notRegisteredAtDestination, reception, again",
        "messages-maternity_fr.properties, maternity.labor.transfer.notRegisteredAtDestination, accueil, recommencez",
        "messages-maternity_es.properties, maternity.labor.transfer.notRegisteredAtDestination, recepción, repita"
    })
    void refusalSaysTheReceivingReceptionActsFirstThenRetry(String bundle, String key, String who, String retry)
        throws Exception {
        Properties p = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/i18n/" + bundle)) {
            assertThat(in).isNotNull();
            p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        assertThat(p.getProperty(key)).isNotBlank().containsIgnoringCase(who).containsIgnoringCase(retry);
    }

    /**
     * The cross-organisation refusal must not state that she is, or is not,
     * registered at the receiving hospital: it is given in both cases.
     */
    @ParameterizedTest
    @CsvSource({
        "messages-maternity.properties, is not registered",
        "messages-maternity_en.properties, is not registered",
        "messages-maternity_fr.properties, n’est pas inscrite",
        "messages-maternity_es.properties, no está registrada"
    })
    void sharingRefusalDoesNotStateHerRegistration(String bundle, String statement) throws Exception {
        Properties p = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/i18n/" + bundle)) {
            assertThat(in).isNotNull();
            p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        assertThat(p.getProperty("maternity.labor.transfer.notShared")).doesNotContainIgnoringCase(statement);
    }
}
