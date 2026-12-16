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
 * Static check of how the API builds SQL: every statement text is made of string literals and
 * constants only, and every value travels as a named parameter. A request value can therefore never
 * become SQL, whatever it contains. {@code SqlInjectionIT} sends the same attack strings through
 * the stores on PostgreSQL. See docs/security/penetration-tests.md.
 */
class SqlConstructionTest {

    private static final Path MAIN = Path.of("src", "main", "java");

    /**
     * What may stand between the literals of a {@code jdbc.sql(...)} argument: constants, the local
     * WHERE builders checked below, and a flag choosing between two literals.
     */
    private static final Pattern SQL_PART = Pattern.compile(
            "[A-Z][A-Z0-9_]*|where|from|filter\\.where\\(\\)|\\(\\w+ \\? \"\" : \"\"\\)");

    /** Builders of WHERE clauses may only append literals and these literal-only helpers. */
    private static final Pattern APPEND_PART = Pattern.compile("kindClause\\(kind\\)");

    private static List<Path> sqlSources() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            return files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> read(p).contains("JdbcClient"))
                    .sorted()
                    .toList();
        }
    }

    private static String read(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The source with every text block and string literal replaced by {@code ""}. */
    static String withoutLiterals(String source) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < source.length()) {
            if (source.startsWith("\"\"\"", i)) {
                int end = source.indexOf("\"\"\"", i + 3);
                while (end > 0 && source.charAt(end - 1) == '\\') {
                    end = source.indexOf("\"\"\"", end + 1);
                }
                out.append("\"\"");
                i = end + 3;
            } else if (source.charAt(i) == '"') {
                int j = i + 1;
                while (source.charAt(j) != '"') {
                    j += source.charAt(j) == '\\' ? 2 : 1;
                }
                out.append("\"\"");
                i = j + 1;
            } else if (source.charAt(i) == '\'' && i + 2 < source.length()) {
                int j = source.indexOf('\'', i + (source.charAt(i + 1) == '\\' ? 3 : 2));
                out.append("' '");
                i = j + 1;
            } else if (source.startsWith("//", i)) {
                i = source.indexOf('\n', i);
            } else if (source.startsWith("/*", i)) {
                i = source.indexOf("*/", i) + 2;
            } else {
                out.append(source.charAt(i++));
            }
        }
        return out.toString();
    }

    /** Arguments of every call to {@code name(}, with literals already removed. */
    static List<String> arguments(String code, String name) {
        List<String> found = new ArrayList<>();
        int at = 0;
        while ((at = code.indexOf(name + "(", at)) >= 0) {
            int depth = 0;
            int start = at + name.length() + 1;
            int i = start - 1;
            do {
                char c = code.charAt(i++);
                depth += c == '(' ? 1 : c == ')' ? -1 : 0;
            } while (depth > 0);
            found.add(code.substring(start, i - 1));
            at = i;
        }
        return found;
    }

    private static List<String> nonLiteralParts(String argument) {
        List<String> parts = new ArrayList<>();
        for (String part : argument.replace("\n", " ").split("\\+")) {
            String trimmed = part.strip();
            if (!trimmed.equals("\"\"") && !trimmed.isEmpty()) {
                parts.add(trimmed);
            }
        }
        return parts;
    }

    @Test
    void theStoresAreFound() throws IOException {
        assertThat(sqlSources()).extracting(p -> p.getFileName().toString())
                .contains("JdbcCaseStore.java", "JdbcIdentityStore.java", "JdbcTaskReportStore.java",
                        "JdbcProposalReviewStore.java");
    }

    @Test
    void statementTextIsBuiltFromLiteralsAndConstantsOnly() throws IOException {
        List<String> problems = new ArrayList<>();
        for (Path file : sqlSources()) {
            String code = withoutLiterals(read(file));
            for (String argument : arguments(code, ".sql")) {
                for (String part : nonLiteralParts(argument)) {
                    if (!SQL_PART.matcher(part).matches()) {
                        problems.add(file.getFileName() + ": sql(... + " + part + ")");
                    }
                }
            }
            for (String argument : arguments(code, ".append")) {
                for (String part : nonLiteralParts(argument)) {
                    if (!APPEND_PART.matcher(part).matches()) {
                        problems.add(file.getFileName() + ": append(" + part + ")");
                    }
                }
            }
            Matcher from = Pattern.compile("String from = ([^;]*);").matcher(code);
            while (from.find()) {
                nonLiteralParts(from.group(1)).stream().filter(p -> !p.equals("where"))
                        .forEach(p -> problems.add(file.getFileName() + ": from = ... + " + p));
            }
        }
        assertThat(problems).isEmpty();
    }

    @Test
    void constantsUsedAsSqlAreLiteralOnly() throws IOException {
        List<String> problems = new ArrayList<>();
        Pattern constant = Pattern.compile("static final String ([A-Z][A-Z0-9_]*)\\s*=\\s*([^;]*);");
        for (Path file : sqlSources()) {
            Matcher m = constant.matcher(withoutLiterals(read(file)));
            while (m.find()) {
                for (String part : nonLiteralParts(m.group(2))) {
                    if (!part.matches("[A-Z][A-Z0-9_]*")) {
                        problems.add(file.getFileName() + ": " + m.group(1) + " = ... + " + part);
                    }
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @Test
    void nothingFormatsOrExecutesRawSql() throws IOException {
        List<String> problems = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String code = withoutLiterals(read(file));
                for (String forbidden : List.of("createStatement(", "java.sql.Statement", "addBatch(",
                        "nativeQuery", "createNativeQuery(", "JdbcTemplate", "execute(\"\"")) {
                    if (code.contains(forbidden)) {
                        problems.add(file.getFileName() + ": " + forbidden);
                    }
                }
                if (code.contains("JdbcClient")) {
                    for (String forbidden : List.of("String.format(", ".formatted(", "MessageFormat")) {
                        if (code.contains(forbidden)) {
                            problems.add(file.getFileName() + ": " + forbidden);
                        }
                    }
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @Test
    void theCheckerCatchesAValueSplicedIntoSql() {
        String code = withoutLiterals("""
                class X {
                    void f(String search) {
                        jdbc.sql("SELECT * FROM cases WHERE reference = '" + search + "'").query();
                        where.append(" AND name = " + search);
                    }
                }
                """);
        assertThat(arguments(code, ".sql")).singleElement()
                .satisfies(arg -> assertThat(nonLiteralParts(arg)).containsExactly("search"));
        assertThat(arguments(code, ".append")).singleElement()
                .satisfies(arg -> assertThat(nonLiteralParts(arg)).containsExactly("search"));
    }
}
