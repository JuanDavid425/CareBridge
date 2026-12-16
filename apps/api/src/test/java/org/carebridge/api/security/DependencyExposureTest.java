package org.carebridge.api.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Keeps the reasons in apps/api/.trivyignore true: each accepted advisory names a feature this
 * API does not use, and this test fails as soon as the code starts using it. Every entry must also
 * expire, so an accepted advisory is looked at again.
 */
class DependencyExposureTest {

    private static final Path MAIN = Path.of("src", "main");
    private static final Path IGNORE_FILE = Path.of(".trivyignore");
    private static final Pattern ENTRY = Pattern.compile("^(CVE-\\d{4}-\\d+)(?:\\s+exp:(\\d{4}-\\d{2}-\\d{2}))?\\s*$");

    /** Advisory → code that would make it reachable. */
    private static final java.util.Map<String, List<String>> UNUSED_FEATURES = java.util.Map.of(
            "CVE-2026-47884", List.of("XsltView", "XsltViewResolver", "ViewResolver", "ModelAndView"),
            "CVE-2026-47890", List.of("SseEmitter", "ServerSentEvent", "FragmentsRendering", "TEXT_EVENT_STREAM"));

    @Test
    void everyAcceptedAdvisoryHasAReasonAndAnExpiry() throws IOException {
        List<String> entries = new ArrayList<>();
        for (String line : Files.readAllLines(IGNORE_FILE, StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            Matcher m = ENTRY.matcher(line);
            assertThat(m.matches()).as("entry format: %s", line).isTrue();
            assertThat(m.group(2)).as("expiry for %s", m.group(1)).isNotNull();
            entries.add(m.group(1));
        }
        assertThat(entries).containsExactlyInAnyOrderElementsOf(UNUSED_FEATURES.keySet());
    }

    @Test
    void theFeaturesBehindAcceptedAdvisoriesAreNotUsed() throws IOException {
        List<String> uses = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                UNUSED_FEATURES.forEach((advisory, names) -> names.stream().filter(text::contains)
                        .forEach(name -> uses.add(advisory + ": " + name + " in " + file)));
            }
        }
        assertThat(uses).isEmpty();
    }
}
