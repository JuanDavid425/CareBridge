package org.carebridge.api.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import javax.sql.DataSource;
import org.carebridge.api.testsupport.PostgresForTests;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Identity schema constraints, the role matrix, JdbcIdentityStore and the demo seed import.
 * Needs Docker or CAREBRIDGE_IT_DB_URL (see {@link PostgresForTests}).
 */
class IdentityStoreIT {

    private static final Path SEED = Path.of("../../packages/synthetic-data/seed/demo-seed.json");
    private static final String DEMO_PASSWORD = "local-demo-password";

    private static PostgresForTests postgres;
    private static DataSource dataSource;
    private static JdbcClient jdbc;
    private static final PasswordEncoder ENCODER = PasswordEncoderFactories.createDelegatingPasswordEncoder();

    private JdbcIdentityStore store;
    private DemoSeedImporter importer;

    @BeforeAll
    static void migrate() {
        postgres = PostgresForTests.startMigrated();
        dataSource = postgres.dataSource();
        jdbc = JdbcClient.create(dataSource);
    }

    @AfterAll
    static void stop() {
        if (postgres != null) {
            postgres.close();
        }
    }

    @BeforeEach
    void setUp() {
        store = new JdbcIdentityStore(jdbc);
        importer = new DemoSeedImporter(jdbc, ENCODER,
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
    }

    private UUID insertUser(String handle, String role) {
        return jdbc.sql("""
                        INSERT INTO users (handle, email, display_name, role)
                        VALUES (:handle, :email, 'Test (DEMO)', :role)
                        RETURNING id
                        """)
                .param("handle", handle)
                .param("email", handle + "@demo.carebridge.invalid")
                .param("role", role)
                .query(UUID.class)
                .single();
    }

    private UUID insertUnit(String code) {
        return jdbc.sql("INSERT INTO care_units (code, name) VALUES (:code, 'Test unit (DEMO)') RETURNING id")
                .param("code", code)
                .query(UUID.class)
                .single();
    }

    private int addMembership(UUID userId, UUID unitId, String role) {
        return jdbc.sql("INSERT INTO team_memberships (user_id, care_unit_id, role) VALUES (:u, :c, :r)")
                .param("u", userId)
                .param("c", unitId)
                .param("r", role)
                .update();
    }

    @Test
    void roleMatrixIsSeededByTheMigration() {
        // Rows from V3 to V11; RoleMatrixDocTest keeps docs/security/role-matrix.md equal to them.
        assertThat(store.roleMatrix()).hasSize(23)
                .contains(new RolePermission(Role.COORDINATOR, "case.update", RolePermission.Scope.UNIT))
                .contains(new RolePermission(Role.REVIEWER, "proposal.review", RolePermission.Scope.UNIT))
                .contains(new RolePermission(Role.PATIENT, "plan.read_published", RolePermission.Scope.OWN_CASE))
                .contains(new RolePermission(Role.REVIEWER, "report.read", RolePermission.Scope.UNIT))
                .noneMatch(row -> row.role() == Role.ADMIN && row.permission().startsWith("case."))
                .noneMatch(row -> row.role() == Role.COORDINATOR && row.permission().equals("proposal.review"));
    }

    @Test
    void membershipRoleMustMatchTheUsersRole() {
        UUID unit = insertUnit("TEST-UNIT-ROLE");
        UUID coordinator = insertUser("role.mismatch", "coordinator");

        assertThatThrownBy(() -> addMembership(coordinator, unit, "reviewer"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("team_memberships_user_role_fkey");
    }

    @Test
    void portalAndAdminAccountsCannotJoinUnits() {
        UUID unit = insertUnit("TEST-UNIT-PORTAL");
        UUID patient = insertUser("portal.member", "patient");

        assertThatThrownBy(() -> addMembership(patient, unit, "patient"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("team_memberships_role_check");
    }

    @Test
    void aMembersRoleCannotChangeWhileTheMembershipExists() {
        UUID unit = insertUnit("TEST-UNIT-SWITCH");
        UUID user = insertUser("role.switch", "coordinator");
        addMembership(user, unit, "coordinator");

        assertThatThrownBy(() -> jdbc.sql("UPDATE users SET role = 'admin' WHERE id = :id").param("id", user).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void handlesAreUniqueIgnoringCase() {
        insertUser("same.handle", "reviewer");

        assertThatThrownBy(() -> jdbc.sql("""
                        INSERT INTO users (handle, email, display_name, role)
                        VALUES ('same.handle', 'other@demo.carebridge.invalid', 'Other (DEMO)', 'reviewer')
                        """).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("users_handle_lower_key");
        assertThatThrownBy(() -> jdbc.sql("""
                        INSERT INTO users (handle, email, display_name, role)
                        VALUES ('x.user', 'SAME.HANDLE@demo.carebridge.invalid', 'Other (DEMO)', 'reviewer')
                        """).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("users_email_lower_key");
    }

    @Test
    void storeReturnsActiveMembershipsOnly() {
        UUID active = insertUnit("TEST-UNIT-ACTIVE");
        UUID inactive = insertUnit("TEST-UNIT-INACTIVE");
        UUID user = insertUser("two.units", "reviewer");
        addMembership(user, active, "reviewer");
        addMembership(user, inactive, "reviewer");
        jdbc.sql("UPDATE team_memberships SET active = false WHERE care_unit_id = :c").param("c", inactive).update();

        Account account = store.findByHandle("TWO.UNITS").orElseThrow();

        assertThat(account.memberships()).extracting(UnitMembership::unitCode).containsExactly("TEST-UNIT-ACTIVE");
        assertThat(account.permissions()).contains("case.read", "proposal.review").doesNotContain("case.create");
        assertThat(account.canSignIn()).isFalse(); // no password hash
        assertThat(store.findById(account.id())).contains(account);
    }

    @Test
    void demoSeedLoadsEveryAccountAndIsIdempotent() throws Exception {
        DemoSeedImporter.Result first = importer.importFile(SEED, DEMO_PASSWORD);
        DemoSeedImporter.Result second = importer.importFile(SEED, DEMO_PASSWORD);

        assertThat(first).isEqualTo(new DemoSeedImporter.Result(3, 8, 6, 12, 12));
        assertThat(second).isEqualTo(first);
        assertThat(jdbc.sql("SELECT count(*) FROM users WHERE external_ref LIKE 'DEMO-USR-%'")
                .query(Integer.class).single()).isEqualTo(8);

        Account omar = store.findByHandle("omar.coordinator").orElseThrow();
        assertThat(omar.memberships()).extracting(UnitMembership::unitCode)
                .containsExactly("DEMO-UNIT-02", "DEMO-UNIT-03");
        assertThat(ENCODER.matches(DEMO_PASSWORD, omar.passwordHash())).isTrue();
        assertThat(omar.passwordHash()).startsWith("{bcrypt}");

        assertThat(store.findByHandle("lee.admin").orElseThrow().memberships()).isEmpty();
        assertThat(store.findByHandle("alvarez.patient").orElseThrow().role()).isEqualTo(Role.PATIENT);
    }

    @Test
    void patientAccountsMapToTheirOwnPatientAndOnlyItsCases() throws Exception {
        importer.importFile(SEED, DEMO_PASSWORD);
        importer.importFile(SEED, DEMO_PASSWORD);
        String patientOf = "SELECT p.reference FROM users u JOIN patients p ON p.id = u.patient_id WHERE u.handle = :h";
        assertThat(jdbc.sql(patientOf).param("h", "alvarez.patient").query(String.class).single())
                .isEqualTo("DEMO-PT-008");
        assertThat(jdbc.sql(patientOf).param("h", "case003.patient").query(String.class).single())
                .isEqualTo("DEMO-PT-003");
        assertThat(jdbc.sql(patientOf).param("h", "alvarez.caregiver").query(String.class).optional()).isEmpty();
        assertThat(jdbc.sql("""
                        SELECT c.reference FROM case_portal_links l
                          JOIN users u ON u.id = l.user_id JOIN discharge_cases c ON c.id = l.case_id
                         WHERE u.handle = 'alvarez.caregiver'
                        """).query(String.class).list()).containsExactly("DEMO-CASE-008");

        // A patient account cannot be linked to another patient's case …
        assertThatThrownBy(() -> jdbc.sql("""
                        INSERT INTO case_portal_links (case_id, user_id, role)
                        SELECT c.id, u.id, 'patient' FROM discharge_cases c, users u
                         WHERE c.reference = 'DEMO-CASE-003' AND u.handle = 'alvarez.patient'
                        """).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("own patient");
        // … nor remapped, nor can its case move to another patient, while it is linked.
        assertThatThrownBy(() -> jdbc.sql("""
                        UPDATE users SET patient_id = (SELECT id FROM patients WHERE reference = 'DEMO-PT-003')
                         WHERE handle = 'alvarez.patient'
                        """).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("unlink");
        assertThatThrownBy(() -> jdbc.sql("""
                        UPDATE discharge_cases SET patient_id = (SELECT id FROM patients WHERE reference = 'DEMO-PT-001')
                         WHERE reference = 'DEMO-CASE-008'
                        """).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("unlink");
        // Only patient accounts stand for a patient, and each patient has one account.
        assertThatThrownBy(() -> jdbc.sql("""
                        UPDATE users SET patient_id = (SELECT id FROM patients WHERE reference = 'DEMO-PT-008')
                         WHERE handle = 'alvarez.caregiver'
                        """).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("users_patient_id_only_for_patients");
        UUID second = insertUser("second.patient", "patient");
        assertThatThrownBy(() -> jdbc.sql("""
                        UPDATE users SET patient_id = (SELECT id FROM patients WHERE reference = 'DEMO-PT-008')
                         WHERE id = :id
                        """).param("id", second).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("users_patient_id_key");
    }

    @Test
    void demoSeedRequiresAPasswordFromTheEnvironment() {
        assertThatThrownBy(() -> importer.importFile(SEED, ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("CAREBRIDGE_DEMO_PASSWORD");
    }

    @Test
    void nonSyntheticSeedFilesAreRefused(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("seed.json");
        Files.writeString(file, "{\"dataMode\": \"REAL\", \"careUnits\": [], \"users\": []}");

        assertThatThrownBy(() -> importer.importFile(file, DEMO_PASSWORD))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SYNTHETIC_ONLY");
    }
}
