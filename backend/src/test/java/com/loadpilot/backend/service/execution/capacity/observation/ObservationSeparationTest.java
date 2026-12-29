package com.loadpilot.backend.service.execution.capacity.observation;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Separation V1 / observation V2 (POINT_DE_RUPTURE_V2.md, P3.1), lue dans le code source : aucune classe hors du paquet
 * d'observation ne l'utilise, sauf le controleur qui l'expose ; l'observation ne lit jamais les verdicts de la V1.
 */
class ObservationSeparationTest {

    private static final Path MAIN = Path.of("src", "main", "java");
    private static final Path PACKAGE = MAIN.resolve(Path.of("com", "loadpilot", "backend", "service", "execution", "capacity", "observation"));
    private static final Path CONTROLLER = MAIN.resolve(Path.of("com", "loadpilot", "backend", "controller", "ExecutionController.java"));

    private static List<Path> sources() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            return files.filter(p -> p.toString().endsWith(".java")).toList();
        }
    }

    @Test
    void nothingOutsideTheObservationPackage_usesIt_exceptTheController() throws IOException {
        List<Path> users = sources().stream()
                .filter(p -> !p.startsWith(PACKAGE))
                .filter(p -> read(p).contains("capacity.observation"))
                .toList();
        assertThat(users).containsExactly(CONTROLLER);
    }

    @Test
    void theObservationNeverReadsV1Verdicts() throws IOException {
        List<Path> own = sources().stream().filter(p -> p.startsWith(PACKAGE)).toList();
        assertThat(own).isNotEmpty();
        for (Path p : own) {
            String code = read(p);
            assertThat(code).as(p.toString())
                    .doesNotContain("V1Snapshot").doesNotContain(".v1()").doesNotContain("v1Counters")
                    .doesNotContain("BreakpointDetector").doesNotContain("BreakpointWatcher").doesNotContain("StressSynthesis")
                    .doesNotContain("ExecutionVerdict");
        }
    }

    private static String read(Path p) {
        try {
            return Files.readString(p, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
