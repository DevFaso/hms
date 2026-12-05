package com.example.hms.utility;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** QA D5020 (class of D4152): the console keeps the message's structure, never its observation values. */
class Hl7ObservationValueMaskTest {

    private static final String ORU =
        "MSH|^~\\&|LIS|LAB|HMS|H|20261204195600||ORU^R01|C-1|P|2.5.1\r"
            + "PID|1||TWP6517||R83-LAB^Moussa\r"
            + "OBR|1|o-1||L77^Kaliemie\r"
            + "OBX|1|NM|L77^Kaliemie||6.9|mmol/L|3.5-5.0|HH|||F\r"
            + "NTE|1||Hemolysed sample\r";

    @Test
    void masksValueUnitRangeFlagsAndComments() {
        String masked = Hl7ObservationValueMask.mask(ORU);

        assertThat(masked).doesNotContain("6.9").doesNotContain("mmol/L").doesNotContain("3.5-5.0")
            .doesNotContain("|HH|").doesNotContain("Hemolysed");
        assertThat(masked).contains("OBX|1|NM|L77^Kaliemie||***|***|***|***|||F\r");
        assertThat(masked).contains("NTE|1||***\r");
        // Everything an operator troubleshoots with stays as it crossed the wire.
        assertThat(masked).startsWith("MSH|^~\\&|LIS|LAB|HMS|H|20261204195600||ORU^R01|C-1|P|2.5.1\r")
            .contains("PID|1||TWP6517||R83-LAB^Moussa\r").contains("OBR|1|o-1||L77^Kaliemie\r");
    }

    @Test
    void keepsEverySegmentTerminatorAndEmptyFields() {
        String lf = "MSH|^~\\&|A|B\nOBX|1|ST|X||\n";
        assertThat(Hl7ObservationValueMask.mask(lf)).isEqualTo(lf);
        String crlf = "MSH|^~\\&|A|B\r\nOBX|1|ST|X||pos\r\n";
        assertThat(Hl7ObservationValueMask.mask(crlf)).isEqualTo("MSH|^~\\&|A|B\r\nOBX|1|ST|X||***\r\n");
    }

    @Test
    void readsTheMessagesOwnFieldSeparator() {
        String hash = "MSH#^~\\&#A\rOBX#1#NM#K##6.9#mmol/L\r";
        assertThat(Hl7ObservationValueMask.mask(hash)).isEqualTo("MSH#^~\\&#A\rOBX#1#NM#K##***#***\r");
    }

    @Test
    void anMllpFramedMessageIsStillRead() {
        assertThat(Hl7ObservationValueMask.mask("\u000bMSH|^~\\&|A\rOBX|1|NM|K||6.9\r"))
            .isEqualTo("\u000bMSH|^~\\&|A\rOBX|1|NM|K||***\r");
    }

    @Test
    void aTextThatIsNotAnHl7MessageIsWithheldWhole() {
        assertThat(Hl7ObservationValueMask.mask("garbage OBX|1|NM|K||6.9")).isEqualTo(Hl7ObservationValueMask.WITHHELD);
        assertThat(Hl7ObservationValueMask.mask("MSH")).isEqualTo(Hl7ObservationValueMask.WITHHELD);
        assertThat(Hl7ObservationValueMask.mask(null)).isNull();
        assertThat(Hl7ObservationValueMask.mask("")).isEmpty();
    }
}
