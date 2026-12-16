package org.carebridge.api.config;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Settings a hosted CareBridge (staging or the public demo) must have before it serves anyone.
 *
 * <p>Local, CI and test runs are not checked. Each problem is a stable code, so the startup error and
 * the runbook name the same thing; values (URLs, passwords) never appear in the message.
 */
public final class DeploymentChecks {

    /** Environments reached over the internet through a TLS-terminating proxy. */
    public static final Set<String> HOSTED = Set.of("staging", "demo");

    /** The public demo: anyone may sign in with the published demo password. */
    public static final String PUBLIC_DEMO = "demo";

    /** Demo passwords on a hosted environment are generated; this only stops hand-typed ones. */
    public static final int MIN_HOSTED_DEMO_PASSWORD = 16;

    private static final Set<String> TLS_SSLMODES = Set.of("require", "verify-ca", "verify-full");
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]", "::1");

    /**
     * @param environment            {@code carebridge.environment}
     * @param aiProvider             {@code carebridge.ai-provider}
     * @param secureCookies          {@code server.servlet.session.cookie.secure}
     * @param forwardHeadersStrategy {@code server.forward-headers-strategy}
     * @param datasourceUrl          {@code spring.datasource.url}
     * @param demoSeed               {@code carebridge.demo.enabled}
     * @param demoPassword           {@code carebridge.demo.password}
     */
    public record Settings(String environment, String aiProvider, boolean secureCookies,
            String forwardHeadersStrategy, String datasourceUrl, boolean demoSeed, String demoPassword) {
    }

    private DeploymentChecks() {
    }

    public static boolean hosted(String environment) {
        return environment != null && HOSTED.contains(environment.strip().toLowerCase(Locale.ROOT));
    }

    /** Problem codes in a fixed order; empty when the settings are fine (or the run is not hosted). */
    public static List<String> problems(Settings s) {
        List<String> problems = new ArrayList<>();
        if (!hosted(s.environment())) {
            return problems;
        }
        boolean publicDemo = PUBLIC_DEMO.equalsIgnoreCase(s.environment().strip());
        if (!s.secureCookies()) {
            // The session cookie would also travel over plain http.
            problems.add("insecure_cookies");
        }
        if (!"native".equalsIgnoreCase(nullToEmpty(s.forwardHeadersStrategy()).strip())) {
            // Behind the proxy the request looks like http: the CSRF cookie would lose Secure.
            problems.add("forwarded_headers_off");
        }
        if (!encryptedOrLoopback(s.datasourceUrl())) {
            problems.add("database_not_encrypted");
        }
        if (publicDemo && !"mock".equalsIgnoreCase(nullToEmpty(s.aiProvider()).strip())) {
            problems.add("model_not_mock");
        }
        if (s.demoSeed() && nullToEmpty(s.demoPassword()).strip().length() < MIN_HOSTED_DEMO_PASSWORD) {
            problems.add("weak_demo_password");
        }
        return problems;
    }

    /** A loopback database needs no TLS; anything else must ask the driver for it. */
    static boolean encryptedOrLoopback(String jdbcUrl) {
        String url = nullToEmpty(jdbcUrl).strip();
        String prefix = "jdbc:postgresql://";
        if (!url.regionMatches(true, 0, prefix, 0, prefix.length())) {
            return false;
        }
        URI uri;
        try {
            uri = URI.create("postgresql://" + url.substring(prefix.length()));
        } catch (IllegalArgumentException e) {
            return false;
        }
        String host = uri.getHost();
        if (host != null && LOOPBACK.contains(host.toLowerCase(Locale.ROOT))) {
            return true;
        }
        String query = uri.getRawQuery();
        if (query == null) {
            return false;
        }
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equalsIgnoreCase("sslmode")
                    && TLS_SSLMODES.contains(pair.substring(eq + 1).toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
