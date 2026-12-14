package com.example.hms.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Licence guard: e-Keneya is a hosted service, so a network-copyleft (AGPL) library would oblige
 * us to publish the service's source. iText 8 (AGPL-3.0) was replaced by Apache PDFBox
 * (Apache-2.0). This keeps it, and its like, from coming back.
 *
 * <p>The deny-list is a plain list of Maven group ids known to ship under AGPL/GPL terms without a
 * linking exception. To add one: append its group id to {@link #DENIED_GROUPS} with the licence.
 * It is deliberately not a resolved-POM licence scan (too heavy for a unit test); a dependency
 * pulled in transitively under a denied group would still be caught only if it is declared, so
 * review {@code ./gradlew :hospital-core:dependencies --configuration runtimeClasspath} when
 * adding large libraries.
 */
class NoCopyleftLibrariesGuardTest {

    private static final Path BUILD_FILE = Path.of("build.gradle");
    private static final Path MAIN_SOURCES = Path.of("src/main/java");

    /** Group ids that must never be declared or imported (licence in the comment). */
    private static final List<String> DENIED_GROUPS = List.of(
        "com.itextpdf",        // iText 7/8: AGPL-3.0
        "com.itextpdf.tool",   // iText XML Worker: AGPL-3.0
        "com.lowagie",         // iText 2.x-4.x: AGPL / MPL (old forks)
        "org.ghost4j"          // GPL-2.0
    );

    @Test
    void buildFileDeclaresNoDeniedLibrary() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (String line : Files.readAllLines(BUILD_FILE, StandardCharsets.UTF_8)) {
            String code = line.strip();
            if (code.startsWith("//")) {
                continue;
            }
            for (String group : DENIED_GROUPS) {
                if (code.contains("'" + group + ":") || code.contains("\"" + group + ":")) {
                    offenders.add(code);
                }
            }
        }
        assertThat(offenders).as("copyleft dependencies declared in build.gradle").isEmpty();
    }

    @Test
    void mainCodeImportsNoDeniedLibrary() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN_SOURCES)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    if (!line.startsWith("import ")) {
                        continue;
                    }
                    for (String group : DENIED_GROUPS) {
                        if (line.startsWith("import " + group + ".") || line.startsWith("import static " + group + ".")) {
                            offenders.add(file + ": " + line);
                        }
                    }
                }
            }
        }
        assertThat(offenders).as("copyleft imports in main code").isEmpty();
    }
}
