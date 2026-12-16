package org.carebridge.api.config;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Stops startup of a hosted environment (staging, public demo) whose settings would expose it:
 * see {@link DeploymentChecks} and {@code docs/operations/public-demo.md}.
 */
@Component
public class DeploymentGuard {

    private static final Logger log = LoggerFactory.getLogger(DeploymentGuard.class);

    public DeploymentGuard(Environment env) {
        DeploymentChecks.Settings settings = new DeploymentChecks.Settings(
                env.getProperty("carebridge.environment", "local"),
                env.getProperty("carebridge.ai-provider", "mock"),
                env.getProperty("server.servlet.session.cookie.secure", Boolean.class, false),
                env.getProperty("server.forward-headers-strategy", "none"),
                env.getProperty("spring.datasource.url", ""),
                env.getProperty("carebridge.demo.enabled", Boolean.class, false),
                env.getProperty("carebridge.demo.password", ""));
        List<String> problems = DeploymentChecks.problems(settings);
        if (!problems.isEmpty()) {
            throw new IllegalStateException("refusing to start CAREBRIDGE_ENV=" + settings.environment()
                    + ": " + String.join(", ", problems) + " (see docs/operations/public-demo.md)");
        }
        if (DeploymentChecks.hosted(settings.environment())) {
            log.info("Deployment checks passed for CAREBRIDGE_ENV={} (model provider {})",
                    settings.environment(), settings.aiProvider());
        }
    }
}
