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
 * The image that compiles the backend uses the JDK the build targets (the Gradle toolchain's
 * languageVersion). A newer build JDK broke compileJava on the deploy builder (Lombok annotation
 * processing, then « OutOfMemoryError: Java heap space »), and every dev deploy failed until the
 * build stage went back. The runtime stage may run a newer JRE; only the build stage is pinned here.
 */
@DisplayName("The Docker build stage compiles with the toolchain's JDK")
class DockerBuildToolchainGuardTest {

    private static final Path DOCKERFILE = Path.of("../Dockerfile");
    private static final Path BUILD_GRADLE = Path.of("../build.gradle");

    private static int firstInt(String text, String regex, String what) {
        Matcher matcher = Pattern.compile(regex).matcher(text);
        assertThat(matcher.find()).as(what).isTrue();
        return Integer.parseInt(matcher.group(1));
    }

    @Test
    void buildStageJdkMatchesTheToolchain() throws IOException {
        String dockerfile = Files.readString(DOCKERFILE, StandardCharsets.UTF_8);
        String gradle = Files.readString(BUILD_GRADLE, StandardCharsets.UTF_8);
        int toolchain = firstInt(gradle, "languageVersion\\s*=\\s*JavaLanguageVersion\\.of\\((\\d++)\\)",
            "build.gradle declares the toolchain's languageVersion");
        int buildJdk = firstInt(dockerfile, "(?m)^FROM\\s+eclipse-temurin:(\\d++)-jdk\\S*\\s+AS\\s+build\\b",
            "the Dockerfile has an eclipse-temurin JDK build stage");
        assertThat(buildJdk)
            .as("the Docker build stage JDK must equal the Gradle toolchain (%d)", toolchain)
            .isEqualTo(toolchain);
    }
}
