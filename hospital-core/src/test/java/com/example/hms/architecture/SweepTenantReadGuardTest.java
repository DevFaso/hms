package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * R117-D-09 class: a scheduled job has no hospital context, and the tenant filter then denies every row of a
 * {@code TenantScoped} entity to the finders it covers. The job sees nothing, says nothing and does nothing. A class
 * that runs a sweep reads such an entity through a query of its own ({@code findByIdUnscoped}).
 */
@DisplayName("A class that runs a scheduled sweep never reads a tenant-scoped entity through the scoped finders")
class SweepTenantReadGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Pattern SWEEP = Pattern.compile("@(?:Scheduled|SchedulerLock)\\(");
    private static final Pattern REPOSITORY_ENTITY = Pattern.compile("interface (\\w+) extends [^{]*Repository<\\s*(\\w+)\\s*,");
    private static final Pattern FIELD = Pattern.compile("(\\w+Repository)\\s+(\\w+)\\s*;");

    private static List<Path> sources() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            return files.filter(path -> path.toString().endsWith(".java")).toList();
        }
    }

    private static Set<String> tenantScopedRepositories(List<Path> sources) throws IOException {
        Set<String> entities = new HashSet<>();
        for (Path file : sources) {
            String name = file.getFileName().toString().replace(".java", "");
            if (Files.readString(file, StandardCharsets.UTF_8).matches("(?s).*class " + name + "[^{]*TenantScoped\\b.*")) {
                entities.add(name);
            }
        }
        Set<String> repositories = new HashSet<>();
        for (Path file : sources) {
            Matcher declared = REPOSITORY_ENTITY.matcher(Files.readString(file, StandardCharsets.UTF_8));
            while (declared.find()) {
                if (entities.contains(declared.group(2))) {
                    repositories.add(declared.group(1));
                }
            }
        }
        return repositories;
    }

    static List<String> scopedReads(String source, Set<String> tenantScoped) {
        List<String> found = new ArrayList<>();
        Matcher field = FIELD.matcher(source);
        while (field.find()) {
            if (tenantScoped.contains(field.group(1))) {
                Matcher read = Pattern.compile("\\b" + field.group(2)
                    + "\\.(?:findById|existsById|getReferenceById|findAll|findAllById|count)\\(").matcher(source);
                while (read.find()) {
                    found.add(read.group());
                }
            }
        }
        return found;
    }

    @Test
    void noSweepReadsThroughTheScopedFinders() throws IOException {
        List<Path> sources = sources();
        Set<String> tenantScoped = tenantScopedRepositories(sources);
        assertThat(tenantScoped).contains("PatientRepository", "ImagingReportRepository", "ImagingOrderRepository");

        int sweeps = 0;
        List<String> blind = new ArrayList<>();
        for (Path file : sources) {
            String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
            if (SWEEP.matcher(source).find()) {
                sweeps++;
                scopedReads(source, tenantScoped).forEach(read -> blind.add(file.getFileName() + ": " + read));
            }
        }
        assertThat(sweeps).as("the scan still finds the sweeps").isGreaterThan(20);
        assertThat(blind).as("a sweep has no hospital context: these finders answer nothing there"
            + SourceScan.MANDATE).isEmpty();
    }

    @Test
    void aPlantedScopedReadIsFound() {
        assertThat(scopedReads("private final ImagingReportRepository r; void x() { r.findById(id); r.findByIdUnscoped(id); }",
            Set.of("ImagingReportRepository"))).containsExactly("r.findById(");
    }
}
