package com.example.hms.architecture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1802: a zone-less time on the wire and in the database is UTC, and the server reads "now" in its
 * default zone. The two agree only when that zone is UTC, so the application sets it itself, as the first
 * thing it does: before the context starts, since beans read the clock (and build clocks) while it does.
 */
class ServerZonePinGuardTest {

    private static final Path APPLICATION = Path.of("src/main/java/com/example/hms/HmsApplication.java");
    private static final Pattern MAIN_BODY = Pattern.compile(
        "public static void main\\(String\\[] args\\) \\{(.*?)\\n    }", Pattern.DOTALL);
    private static final String PIN = "TimeZone.setDefault(TimeZone.getTimeZone(\"UTC\"));";

    /** The statements of {@code main}, comments removed, in order. */
    static String[] statementsOfMain(String source) {
        Matcher main = MAIN_BODY.matcher(source);
        assertThat(main.find()).as("HmsApplication has a main method").isTrue();
        return main.group(1).replaceAll("(?m)^\\s*//.*$", "").strip().split("\\s*\\n\\s*");
    }

    @Test
    @DisplayName("main sets the server's zone to UTC as its first statement, before the context starts")
    void mainPinsUtcFirst() throws IOException {
        String[] statements = statementsOfMain(Files.readString(APPLICATION, StandardCharsets.UTF_8));
        assertThat(statements[0]).isEqualTo(PIN);
        assertThat(statements).anyMatch(statement -> statement.startsWith("SpringApplication.run("));
    }

    @Test
    @DisplayName("The scan refuses a main that starts the context first, or pins another zone")
    void theScanSeesAMainThatDoesNotPinFirst() {
        String late = "public static void main(String[] args) {\n        SpringApplication.run(A.class, args);\n"
            + "        " + PIN + "\n    }";
        assertThat(statementsOfMain(late)[0]).isNotEqualTo(PIN);
        String other = "public static void main(String[] args) {\n        // UTC\n"
            + "        TimeZone.setDefault(TimeZone.getTimeZone(\"Africa/Ouagadougou\"));\n    }";
        assertThat(statementsOfMain(other)[0]).isNotEqualTo(PIN);
    }
}
