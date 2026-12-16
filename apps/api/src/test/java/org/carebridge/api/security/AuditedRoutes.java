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

/**
 * The routes table of docs/security/authorization-audit.md. {@link AuthorizationAuditTest} keeps it
 * equal to the routes the API registers; the other security suites probe every route listed in it.
 */
public final class AuditedRoutes {

    static final Path DOC = Path.of("..", "..", "docs", "security", "authorization-audit.md");
    private static final Pattern ROW = Pattern.compile(
            "^\\|\\s*(GET|POST|PUT|PATCH|DELETE)\\s*\\|\\s*(/\\S+)\\s*\\|\\s*([a-z-]+)\\s*\\|.*\\|$");

    public record Route(String method, String path, String gate) {

        public String key() {
            return method + " " + path;
        }

        boolean isMultipartUpload() {
            return method.equals("POST") && path.matches(".*/documents(/\\{documentId}/versions)?");
        }
    }

    private AuditedRoutes() {
    }

    public static List<Route> documented() throws IOException {
        String doc = Files.readString(DOC, StandardCharsets.UTF_8);
        int start = doc.indexOf("<!-- routes:start -->");
        int end = doc.indexOf("<!-- routes:end -->");
        assertThat(start).as("routes markers in %s", DOC).isNotNegative();
        assertThat(end).isGreaterThan(start);
        List<Route> routes = new ArrayList<>();
        for (String line : doc.substring(start, end).split("\n")) {
            Matcher m = ROW.matcher(line.strip());
            if (m.matches()) {
                routes.add(new Route(m.group(1), m.group(2), m.group(3)));
            }
        }
        return routes;
    }
}
