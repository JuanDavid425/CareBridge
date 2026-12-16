package org.carebridge.api.release;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.carebridge.api.security.AuditedRoutes;
import org.junit.jupiter.api.Test;

/**
 * Keeps docs/release/v1-scope.md equal to the release: version in every manifest, the frozen route
 * list (the authorization audit keeps its own table equal to the registered routes), the latest
 * migration, the evidence files and the changelog section.
 */
class ReleaseScopeTest {

    private static final Path ROOT = Path.of("..", "..");
    private static final Path DOC = ROOT.resolve("docs/release/v1-scope.md");
    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");
    private static final Pattern MIGRATION = Pattern.compile("^V(\\d+)__\\w+\\.sql$");
    private static final Pattern ROUTE = Pattern.compile(
            "^\\|\\s*(GET|POST|PUT|PATCH|DELETE)\\s*\\|\\s*`(/\\S+)`\\s*\\|$");
    private static final Pattern EVIDENCE = Pattern.compile("`([^`]+\\.(?:java|ts|md|py))`");

    private static String read(Path path) throws IOException {
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    private static String section(String doc, String name) {
        int start = doc.indexOf("<!-- " + name + ":start -->");
        int end = doc.indexOf("<!-- " + name + ":end -->");
        assertThat(start).as("%s markers", name).isNotNegative();
        assertThat(end).isGreaterThan(start);
        return doc.substring(start, end);
    }

    private static String version() throws IOException {
        return read(ROOT.resolve("VERSION")).strip();
    }

    private static String jsonVersion(Path packageJson) throws IOException {
        Matcher m = Pattern.compile("\"version\"\\s*:\\s*\"([^\"]+)\"").matcher(read(packageJson));
        assertThat(m.find()).as("version in %s", packageJson).isTrue();
        return m.group(1);
    }

    @Test
    void everyManifestCarriesTheReleaseVersion() throws IOException {
        String version = version();
        assertThat(version).matches("\\d+\\.\\d+\\.\\d+(-rc\\.\\d+)?");
        assertThat(read(DOC)).contains("Version: `" + version + "`");
        assertThat(jsonVersion(ROOT.resolve("package.json"))).isEqualTo(version);
        assertThat(jsonVersion(ROOT.resolve("apps/web/package.json"))).isEqualTo(version);
        String pom = read(Path.of("pom.xml"));
        String project = pom.substring(pom.indexOf("<artifactId>carebridge-api</artifactId>"));
        assertThat(project).contains("<version>" + version + "</version>");
    }

    @Test
    void theFrozenRoutesAreTheAuditedRoutes() throws IOException {
        List<String> frozen = new ArrayList<>();
        for (String line : section(read(DOC), "api").split("\n")) {
            Matcher m = ROUTE.matcher(line.strip());
            if (m.matches()) {
                frozen.add(m.group(1) + " " + m.group(2));
            }
        }
        List<String> audited = AuditedRoutes.documented().stream().map(AuditedRoutes.Route::key).toList();
        assertThat(frozen).isNotEmpty().doesNotHaveDuplicates();
        assertThat(frozen).containsExactlyInAnyOrderElementsOf(audited);
    }

    @Test
    void theLatestMigrationIsTheNewestFile() throws IOException {
        String newest;
        try (Stream<Path> files = Files.list(MIGRATIONS)) {
            newest = files.map(p -> p.getFileName().toString())
                    .filter(name -> MIGRATION.matcher(name).matches())
                    .max(Comparator.comparingInt(name -> {
                        Matcher m = MIGRATION.matcher(name);
                        m.matches();
                        return Integer.parseInt(m.group(1));
                    }))
                    .orElseThrow();
        }
        assertThat(read(DOC)).contains("Latest migration: `" + newest + "`");
    }

    @Test
    void everyAcceptanceRowHasAStatusAndExistingEvidence() throws IOException {
        int rows = 0;
        for (String line : section(read(DOC), "acceptance").split("\n")) {
            if (!line.matches("^\\| A\\d+ \\|.*")) {
                continue;
            }
            rows++;
            String[] cells = line.split("\\|");
            assertThat(cells[3].strip()).as(line).matches("met|partial — .+|v1\\.1");
            Matcher evidence = EVIDENCE.matcher(cells[4]);
            assertThat(evidence.find()).as("evidence in %s", cells[1]).isTrue();
            do {
                assertThat(ROOT.resolve(evidence.group(1))).as("evidence of %s", cells[1].strip()).exists();
            } while (evidence.find());
        }
        assertThat(rows).isGreaterThanOrEqualTo(10);
    }

    @Test
    void theChangelogHasASectionForThisVersion() throws IOException {
        assertThat(read(ROOT.resolve("CHANGELOG.md"))).startsWith("# Changelog").contains("\n## " + version() + "\n");
    }
}
