package com.example.hms.i18n;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A patient's booking of a published slot that is not free is refused with one sentence, whatever the cause: the
 * slot was taken, it was closed by hand, or its clinician is away ({@code AppointmentSlotPolicy.requirePublishedFreeSlot}).
 * The sentence used to say the slot « has just been taken », which is untrue for a closed slot or an absence.
 *
 * <p>It states only what is true in every case (the time is no longer available) and names no cause: neither a
 * booking by someone else, nor a leave.
 */
class PatientBookingRefusalWordingTest {

    private static final String KEY = "portal.booking.slotNotFree";

    @ParameterizedTest
    @CsvSource({
        "messages-admin.properties, no longer available",
        "messages-admin_en.properties, no longer available",
        "messages-admin_fr.properties, n’est plus disponible",
        "messages-admin_es.properties, ya no está disponible"
    })
    void theRefusalSaysTheTimeIsNoLongerAvailableAndNamesNoCause(String bundle, String truth) throws Exception {
        Properties p = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/i18n/" + bundle)) {
            assertThat(in).isNotNull();
            p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        assertThat(p.getProperty(KEY)).isNotBlank().containsIgnoringCase(truth)
            .doesNotContainIgnoringCase("taken").doesNotContainIgnoringCase("pris").doesNotContainIgnoringCase("reservad")
            .doesNotContainIgnoringCase("leave").doesNotContainIgnoringCase("congé").doesNotContainIgnoringCase("permiso")
            .doesNotContainIgnoringCase("absen");
    }
}
