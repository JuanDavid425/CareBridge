package org.carebridge.api.report;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.json.JsonMapper;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.carebridge.api.assignment.CaseScope;
import org.carebridge.api.careplan.JdbcCarePlanStore;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskContent;
import org.carebridge.api.careplan.TaskKind;
import org.carebridge.api.careplan.TaskStatus;
import org.carebridge.api.identity.DemoSeedImporter;
import org.carebridge.api.testsupport.PostgresForTests;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link JdbcTaskReportStore} on PostgreSQL with the demo seed: the scope is applied in the query,
 * finished tasks and closed cases stay out, keyset pages are gap-free, and the partial index from
 * V11 exists.
 */
class TaskReportStoreIT {

    private static final Path SEED = Path.of("../../packages/synthetic-data/seed/demo-seed.json");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-02T09:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.now(CLOCK);

    private static PostgresForTests postgres;
    private static JdbcClient jdbc;
    private static JdbcTaskReportStore reports;
    private static JdbcCarePlanStore plans;
    private static TransactionTemplate transactions;

    private static UUID coordinator;
    private static UUID unitId;
    private static UUID teamCase;
    private static UUID closedCase;
    private static UUID foreignCase;
    private static UUID foreignUnit;
    private static final List<UUID> expectedAttention = new ArrayList<>();

    @BeforeAll
    static void start() throws Exception {
        postgres = PostgresForTests.startMigrated();
        jdbc = JdbcClient.create(postgres.dataSource());
        transactions = new TransactionTemplate(new DataSourceTransactionManager(postgres.dataSource()));
        new DemoSeedImporter(jdbc, PasswordEncoderFactories.createDelegatingPasswordEncoder(), transactions, CLOCK)
                .importFile(SEED, "local-demo-password");
        plans = new JdbcCarePlanStore(jdbc, JsonMapper.builder().findAndAddModules().build());
        reports = new JdbcTaskReportStore(jdbc);

        teamCase = jdbc.sql("SELECT id FROM discharge_cases WHERE reference = 'DEMO-CASE-008'").query(UUID.class)
                .single();
        unitId = jdbc.sql("SELECT care_unit_id FROM discharge_cases WHERE id = :id").param("id", teamCase)
                .query(UUID.class).single();
        coordinator = jdbc.sql("SELECT user_id FROM case_assignments WHERE case_id = :id AND role = 'coordinator'")
                .param("id", teamCase).query(UUID.class).list().get(0);
        closedCase = jdbc.sql("""
                SELECT c.id FROM discharge_cases c JOIN case_assignments a ON a.case_id = c.id
                 WHERE a.user_id = :u AND c.id <> :c AND c.status <> 'closed' AND c.care_unit_id = :unit
                 ORDER BY c.reference LIMIT 1
                """).param("u", coordinator).param("c", teamCase).param("unit", unitId).query(UUID.class).single();
        foreignCase = jdbc.sql("""
                SELECT c.id FROM discharge_cases c
                 WHERE c.status <> 'closed'
                   AND NOT EXISTS (SELECT 1 FROM case_assignments a WHERE a.case_id = c.id AND a.user_id = :u)
                 ORDER BY c.reference LIMIT 1
                """).param("u", coordinator).query(UUID.class).single();
        foreignUnit = jdbc.sql("SELECT care_unit_id FROM discharge_cases WHERE id = :id").param("id", foreignCase)
                .query(UUID.class).single();

        for (int i = 0; i < 7; i++) {
            expectedAttention.add(task(teamCase, unitId, "Overdue " + i, -1 - (i % 3), null));
        }
        expectedAttention.add(task(teamCase, unitId, "Assigned and late", -2, coordinator));
        expectedAttention.add(task(teamCase, unitId, "Later, nobody yet", 4, null));
        task(teamCase, unitId, "Later, assigned", 4, coordinator);
        UUID done = task(teamCase, unitId, "Done already", -5, null);
        jdbc.sql("UPDATE care_plan_tasks SET status = 'done', completed_at = now(), version = version + 1"
                + " WHERE id = :id").param("id", done).update();
        task(closedCase, unitId, "On a case that closes", -5, null);
        jdbc.sql("UPDATE discharge_cases SET status = 'closed', closed_at = now(), version = version + 1"
                + " WHERE id = :id").param("id", closedCase).update();
        task(foreignCase, foreignUnit, "Someone else's case", -5, null);
    }

    @AfterAll
    static void stop() {
        if (postgres != null) {
            postgres.close();
        }
    }

    private static UUID task(UUID caseId, UUID unit, String title, int dueInDays, UUID assignee) {
        TaskContent content = new TaskContent(TaskKind.HOME_CARE, title, "", TaskAudience.CARE_TEAM,
                TODAY.plusDays(dueInDays), assignee, TaskStatus.TODO, null);
        return transactions.execute(status -> plans.createTask(caseId, unit, content, coordinator)).id();
    }

    private static CaseScope scope() {
        return CaseScope.careTeam(coordinator, Set.of(unitId));
    }

    @Test
    void listsOnlyOpenTasksOfOpenCasesOnTheCareTeam() {
        List<TaskReportRow> rows = reports.page(scope(), TaskReportKind.ATTENTION, TODAY, null, 100);
        assertThat(rows).extracting(TaskReportRow::taskId).containsExactlyInAnyOrderElementsOf(expectedAttention);
        assertThat(rows).allSatisfy(r -> assertThat(r.caseReference()).isEqualTo("DEMO-CASE-008"));
        assertThat(rows).filteredOn(r -> r.title().equals("Assigned and late"))
                .singleElement().satisfies(r -> assertThat(r.assigneeName()).isNotBlank());
        assertThat(rows).extracting(TaskReportRow::dueDate).isSorted();

        assertThat(reports.counts(scope(), TODAY)).isEqualTo(new TaskReportStore.Counts(8, 8, 9));
        assertThat(reports.page(scope(), TaskReportKind.OVERDUE, TODAY, null, 100)).hasSize(8)
                .allSatisfy(r -> assertThat(r.dueDate()).isBefore(TODAY));
        assertThat(reports.page(scope(), TaskReportKind.UNASSIGNED, TODAY, null, 100)).hasSize(8)
                .allSatisfy(r -> assertThat(r.assigneeName()).isNull());
    }

    @Test
    void keysetPagesCoverTheListOnceInOrder() {
        List<TaskReportRow> all = reports.page(scope(), TaskReportKind.ATTENTION, TODAY, null, 100);
        List<TaskReportRow> paged = new ArrayList<>();
        TaskReportCursor after = null;
        while (true) {
            List<TaskReportRow> page = reports.page(scope(), TaskReportKind.ATTENTION, TODAY, after, 2);
            paged.addAll(page);
            if (page.size() < 2) {
                break;
            }
            after = TaskReportCursor.after(page.get(page.size() - 1));
        }
        assertThat(paged).containsExactlyElementsOf(all);
        for (int i = 1; i < paged.size(); i++) {
            assertThat(TaskReportCursor.after(paged.get(i - 1)).isBefore(paged.get(i))).isTrue();
        }
    }

    @Test
    void scopesOutsideTheUnitOrWithoutCasesSeeNothing() {
        assertThat(reports.page(CaseScope.careTeam(coordinator, Set.of(foreignUnit)), TaskReportKind.ATTENTION,
                TODAY, null, 100)).extracting(TaskReportRow::title).doesNotContain("Someone else's case");
        assertThat(reports.page(CaseScope.careTeam(UUID.randomUUID(), Set.of(unitId)), TaskReportKind.ATTENTION,
                TODAY, null, 100)).isEmpty();
        assertThat(reports.counts(CaseScope.none(coordinator), TODAY))
                .isEqualTo(new TaskReportStore.Counts(0, 0, 0));
    }

    @Test
    void openTasksHaveTheirPartialIndex() {
        String definition = jdbc.sql("SELECT indexdef FROM pg_indexes WHERE indexname = 'care_plan_tasks_open_due_idx'")
                .query(String.class).single();
        assertThat(definition).contains("(care_unit_id, due_date, id)").contains("todo").contains("in_progress");
    }
}
