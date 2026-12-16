package org.carebridge.api.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.carebridge.api.assignment.CaseScope;
import org.carebridge.api.cases.CaseQuery;
import org.carebridge.api.cases.JdbcCaseStore;
import org.carebridge.api.identity.DemoSeedImporter;
import org.carebridge.api.identity.JdbcIdentityStore;
import org.carebridge.api.testsupport.PostgresForTests;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The attack strings of {@link PenetrationStyleTest} sent through the JDBC stores that read
 * request values (sign-in handle lookup, case search) on PostgreSQL: each is matched literally,
 * finds nothing, and leaves every table as it was.
 */
class SqlInjectionIT {

    private static final Path SEED = Path.of("../../packages/synthetic-data/seed/demo-seed.json");
    private static final LocalDate TODAY = LocalDate.of(2026, 3, 2);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-02T09:00:00Z"), ZoneOffset.UTC);

    private static PostgresForTests postgres;
    private static JdbcClient jdbc;

    @BeforeAll
    static void start() throws Exception {
        postgres = PostgresForTests.startMigrated();
        jdbc = JdbcClient.create(postgres.dataSource());
        new DemoSeedImporter(jdbc, PasswordEncoderFactories.createDelegatingPasswordEncoder(),
                new TransactionTemplate(new DataSourceTransactionManager(postgres.dataSource())), CLOCK)
                .importFile(SEED, "local-demo-password");
    }

    @AfterAll
    static void stop() {
        if (postgres != null) {
            postgres.close();
        }
    }

    /** Row count of every table in the public schema. */
    private static Map<String, Long> tableSizes() {
        List<String> tables = jdbc.sql("SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1")
                .query(String.class).list();
        return tables.stream().collect(Collectors.toMap(t -> t,
                t -> jdbc.sql("SELECT count(*) FROM \"" + t.replace("\"", "\"\"") + "\"").query(Long.class).single()));
    }

    private static CaseScope mayaScope() {
        return CaseScope.careTeam(
                jdbc.sql("SELECT id FROM users WHERE handle = 'maya.coordinator'").query(java.util.UUID.class).single(),
                Set.copyOf(jdbc.sql("SELECT id FROM care_units").query(java.util.UUID.class).list()));
    }

    private static List<String> attacks() {
        return PenetrationStyleTest.HOSTILE.stream()
                .filter(s -> s.indexOf('\u0000') < 0) // PostgreSQL text cannot hold NUL; the API refuses it earlier
                .toList();
    }

    @Test
    void signInLookupsMatchHandlesLiterally() {
        Map<String, Long> before = tableSizes();
        JdbcIdentityStore identities = new JdbcIdentityStore(jdbc);
        for (String attack : attacks()) {
            assertThat(identities.findByHandle(attack)).as(attack).isEmpty();
            assertThat(identities.findByHandle("maya.coordinator' --")).as(attack).isEmpty();
        }
        assertThat(identities.findByHandle("maya.coordinator")).isPresent();
        assertThat(tableSizes()).isEqualTo(before);
    }

    @Test
    void caseSearchTreatsInjectionAndWildcardsAsText() {
        Map<String, Long> before = tableSizes();
        JdbcCaseStore cases = new JdbcCaseStore(jdbc);
        CaseScope maya = mayaScope();
        long all = cases.search(maya, new CaseQuery(null, Set.of(), null, 0, 100), TODAY).totalItems();
        assertThat(all).isPositive();
        for (String attack : attacks()) {
            String search = attack.length() > CaseQuery.MAX_SEARCH ? attack.substring(0, CaseQuery.MAX_SEARCH) : attack;
            assertThat(cases.search(maya, new CaseQuery(search, Set.of(), null, 0, 100), TODAY).totalItems())
                    .as(attack).isZero();
        }
        for (String wildcard : List.of("%", "_", "\\", "%%", "_%_", "%' OR '1'='1")) {
            assertThat(cases.search(maya, new CaseQuery(wildcard, Set.of(), null, 0, 100), TODAY).totalItems())
                    .as(wildcard).isZero();
        }
        assertThat(cases.search(maya, new CaseQuery("DEMO-CASE-008", Set.of(), null, 0, 100), TODAY).totalItems())
                .isEqualTo(1);
        assertThat(tableSizes()).isEqualTo(before);
    }
}
