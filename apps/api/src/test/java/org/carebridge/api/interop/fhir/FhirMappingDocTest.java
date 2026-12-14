package org.carebridge.api.interop.fhir;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** docs/interop/fhir-mapping.md must describe exactly the rules in {@link FhirMappingRules}. */
class FhirMappingDocTest {

    private static final Path DOC = Path.of("..", "..", "docs", "interop", "fhir-mapping.md");

    private static List<List<String>> table(String marker) throws IOException {
        String doc = Files.readString(DOC, StandardCharsets.UTF_8);
        int start = doc.indexOf("<!-- " + marker + ":start -->");
        int end = doc.indexOf("<!-- " + marker + ":end -->");
        assertThat(start).as("%s markers", marker).isNotNegative();
        assertThat(end).isGreaterThan(start);
        List<List<String>> rows = new ArrayList<>();
        String[] lines = doc.substring(start, end).split("\n");
        for (String line : lines) {
            String l = line.strip();
            if (!l.startsWith("|") || l.startsWith("|---")) {
                continue;
            }
            rows.add(Arrays.stream(l.substring(1, l.length() - 1).split("\\|")).map(String::strip).toList());
        }
        return rows.subList(1, rows.size()); // drop the header row
    }

    private static Map<String, String> twoColumns(String marker) throws IOException {
        Map<String, String> map = new TreeMap<>();
        for (List<String> row : table(marker)) {
            map.put(row.get(0), row.get(1));
        }
        return map;
    }

    @Test
    void versionsTableMatches() throws IOException {
        assertThat(twoColumns("fhir-versions")).isEqualTo(new TreeMap<>(FhirMappingRules.SUPPORTED_VERSIONS));
    }

    @Test
    void fieldTableMatches() throws IOException {
        List<List<String>> expected = FhirMappingRules.FIELD_MAPPINGS.stream()
                .map(f -> List.of(f.resourceType(), f.fhirPath(), f.target(), f.rule())).toList();
        assertThat(table("fhir-fields")).isEqualTo(expected);
    }

    @Test
    void checkedOnlyTableMatches() throws IOException {
        List<List<String>> expected = FhirMappingRules.CHECKED_ONLY.stream()
                .map(f -> List.of(f.resourceType(), f.fhirPath(), f.rule())).toList();
        assertThat(table("fhir-checked")).isEqualTo(expected);
    }

    @Test
    void taskStatusTableMatches() throws IOException {
        assertThat(twoColumns("fhir-task-status")).isEqualTo(new TreeMap<>(FhirMappingRules.TASK_STATUS));
    }

    @Test
    void unsupportedResourcesTableMatches() throws IOException {
        assertThat(twoColumns("fhir-unsupported")).isEqualTo(new TreeMap<>(FhirMappingRules.UNSUPPORTED_RESOURCES));
    }

    @Test
    void everyIssueCodeIsDocumented() throws IOException, IllegalAccessException {
        List<String> codes = new ArrayList<>();
        for (Field f : FhirIssue.class.getFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == String.class) {
                codes.add((String) f.get(null));
            }
        }
        assertThat(twoColumns("fhir-issues").keySet()).containsExactlyInAnyOrderElementsOf(codes);
    }
}
