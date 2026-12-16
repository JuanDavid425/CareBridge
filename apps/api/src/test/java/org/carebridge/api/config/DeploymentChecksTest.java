package org.carebridge.api.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

class DeploymentChecksTest {

    private static final String DB = "jdbc:postgresql://dpg-demo-a:5432/carebridge?sslmode=require";
    private static final String PASSWORD = "generated-demo-password-0123456789";

    private static DeploymentChecks.Settings publicDemo() {
        return new DeploymentChecks.Settings("demo", "mock", true, "native", DB, true, PASSWORD);
    }

    @Test
    void aWellConfiguredPublicDemoPasses() {
        assertThat(DeploymentChecks.problems(publicDemo())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "ci", "test", "production", ""})
    void nonHostedRunsAreNotChecked(String environment) {
        var loose = new DeploymentChecks.Settings(environment, "hosted", false, "none",
                "jdbc:postgresql://db.example/carebridge", true, "short");

        assertThat(DeploymentChecks.problems(loose)).isEmpty();
    }

    @Test
    void everyProblemIsNamedInAFixedOrder() {
        var bad = new DeploymentChecks.Settings("demo", "hosted", false, "framework",
                "jdbc:postgresql://dpg-demo-a/carebridge", true, "only-twelve!");

        assertThat(DeploymentChecks.problems(bad)).containsExactly("insecure_cookies", "forwarded_headers_off",
                "database_not_encrypted", "model_not_mock", "weak_demo_password");
    }

    @Test
    void stagingMayNameAnotherModelButNotThePublicDemo() {
        var staging = new DeploymentChecks.Settings("staging", "hosted", true, "native", DB, true, PASSWORD);
        var demo = new DeploymentChecks.Settings(" DEMO ", "Hosted", true, "native", DB, true, PASSWORD);

        assertThat(DeploymentChecks.problems(staging)).isEmpty();
        assertThat(DeploymentChecks.problems(demo)).containsExactly("model_not_mock");
    }

    @Test
    void theDemoPasswordOnlyMattersWhenTheSeedRuns() {
        var noSeed = new DeploymentChecks.Settings("demo", "mock", true, "native", DB, false, "");
        var padded = new DeploymentChecks.Settings("demo", "mock", true, "native", DB, true, "  fifteen-chars  ");

        assertThat(DeploymentChecks.problems(noSeed)).isEmpty();
        assertThat(DeploymentChecks.problems(padded)).containsExactly("weak_demo_password");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "jdbc:postgresql://dpg-a:5432/carebridge?sslmode=require|true",
        "jdbc:postgresql://dpg-a/carebridge?ApplicationName=api&sslmode=verify-full|true",
        "jdbc:postgresql://dpg-a/carebridge?SSLMODE=VERIFY-CA|true",
        "jdbc:postgresql://localhost:5432/carebridge|true",
        "jdbc:postgresql://127.0.0.1:55450/carebridge|true",
        "jdbc:postgresql://[::1]:5432/carebridge|true",
        "jdbc:postgresql://dpg-a/carebridge|false",
        "jdbc:postgresql://dpg-a/carebridge?sslmode=prefer|false",
        "jdbc:postgresql://dpg-a/carebridge?sslmode=disable|false",
        "jdbc:postgresql://dpg-a/carebridge?xsslmode=require|false",
        "jdbc:postgresql://localhost.attacker.example/carebridge|false",
        "jdbc:mysql://localhost/carebridge|false",
        "jdbc:postgresql://dpg a/carebridge?sslmode=require|false",
        "''|false",
    })
    void databaseConnectionsMustAskForTls(String url, boolean ok) {
        assertThat(DeploymentChecks.encryptedOrLoopback(url)).isEqualTo(ok);
    }

    @Test
    void theGuardStopsStartupWithCodesButNoValues() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("carebridge.environment", "demo")
                .withProperty("carebridge.ai-provider", "mock")
                .withProperty("server.servlet.session.cookie.secure", "false")
                .withProperty("server.forward-headers-strategy", "native")
                .withProperty("spring.datasource.url", "jdbc:postgresql://dpg-secret-host/carebridge")
                .withProperty("carebridge.demo.enabled", "true")
                .withProperty("carebridge.demo.password", "leaky-pass");

        assertThatThrownBy(() -> new DeploymentGuard(env))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("insecure_cookies, database_not_encrypted, weak_demo_password")
                .hasMessageNotContaining("dpg-secret-host")
                .hasMessageNotContaining("leaky-pass");
    }

    @Test
    void theGuardLetsLocalRunsAndAGoodDemoStart() {
        assertThatCode(() -> new DeploymentGuard(new MockEnvironment())).doesNotThrowAnyException();

        MockEnvironment demo = new MockEnvironment()
                .withProperty("carebridge.environment", "demo")
                .withProperty("server.servlet.session.cookie.secure", "true")
                .withProperty("server.forward-headers-strategy", "NATIVE")
                .withProperty("spring.datasource.url", DB)
                .withProperty("carebridge.demo.enabled", "true")
                .withProperty("carebridge.demo.password", PASSWORD);
        assertThatCode(() -> new DeploymentGuard(demo)).doesNotThrowAnyException();
    }
}
