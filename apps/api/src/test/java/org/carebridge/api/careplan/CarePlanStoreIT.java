package org.carebridge.api.careplan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import org.carebridge.api.identity.DemoSeedImporter;
import org.carebridge.api.testsupport.PostgresForTests;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.transaction.support.TransactionTemplate;

/** V6 schema rules and {@link JdbcCarePlanStore} on PostgreSQL, on top of the demo seed. */
class CarePlanStoreIT {

    private static final Path SEED = Path.of("../../packages/synthetic-data/seed/demo-seed.json");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-03-02T09:00:00Z"), ZoneOffset.UTC);

    private static PostgresForTests postgres;
    private static JdbcClient jdbc;
    private static JdbcCarePlanStore store;
    private static TransactionTemplate transactions;

    private static UUID caseId;
    private static UUID unitId;
    private static UUID coordinator;
    private static UUID reviewer;
    private static UUID otherCaseId;
    private static UUID otherUnitId;
    private static LocalDate discharge;

    @BeforeAll
    static void start() throws Exception {
        postgres = PostgresForTests.startMigrated();
        jdbc = JdbcClient.create(postgres.dataSource());
        transactions = new TransactionTemplate(new DataSourceTransactionManager(postgres.dataSource()));
        new DemoSeedImporter(jdbc, PasswordEncoderFactories.createDelegatingPasswordEncoder(), transactions, CLOCK)
                .importFile(SEED, "local-demo-password");
        store = new JdbcCarePlanStore(jdbc);
        caseId = jdbc.sql("SELECT id FROM discharge_cases WHERE reference = 'DEMO-CASE-008'").query(UUID.class).single();
        unitId = jdbc.sql("SELECT care_unit_id FROM discharge_cases WHERE id = :id").param("id", caseId)
                .query(UUID.class).single();
        discharge = jdbc.sql("SELECT discharge_date FROM discharge_cases WHERE id = :id").param("id", caseId)
                .query(java.sql.Date.class).single().toLocalDate();
        coordinator = member("coordinator");
        reviewer = member("reviewer");
        otherCaseId = jdbc.sql("SELECT id FROM discharge_cases WHERE care_unit_id <> :unit ORDER BY reference LIMIT 1")
                .param("unit", unitId).query(UUID.class).single();
        otherUnitId = jdbc.sql("SELECT care_unit_id FROM discharge_cases WHERE id = :id").param("id", otherCaseId)
                .query(UUID.class).single();
    }

    private static UUID member(String role) {
        return jdbc.sql("SELECT user_id FROM case_assignments WHERE case_id = :id AND role = :role")
                .param("id", caseId).param("role", role).query(UUID.class).list().get(0);
    }

    @AfterAll
    static void stop() {
        if (postgres != null) {
            postgres.close();
        }
    }

    private static <T> T tx(Supplier<T> call) {
        return transactions.execute(status -> call.get());
    }

    private static TaskContent content(String title) {
        return new TaskContent(TaskKind.FOLLOW_UP_APPOINTMENT, title, "Book the clinic visit.", TaskAudience.PATIENT,
                discharge.plusDays(7), null, TaskStatus.TODO, null);
    }

    private static CarePlanTask newTask(String title) {
        return tx(() -> store.createTask(caseId, unitId, content(title), coordinator));
    }

    @Test
    void createsPlanOnFirstTaskAndAdvancesRevision() {
        int before = store.plan(caseId).revision();
        CarePlanTask first = newTask("Book follow-up visit");
        CarePlanTask second = newTask("Review medicines");
        CarePlan plan = store.plan(caseId);

        assertThat(plan.id()).isEqualTo(first.planId()).isEqualTo(second.planId());
        assertThat(plan.revision()).isEqualTo(before + 2);
        assertThat(plan.publishedVersion()).isNull();
        assertThat(plan.tasks()).extracting(CarePlanTask::id).contains(first.id(), second.id());
        assertThat(first.version()).isEqualTo(1);
        assertThat(first.origin()).isEqualTo("manual");
        assertThat(first.content()).isEqualTo(content("Book follow-up visit"));

        List<CarePlanEvent> events = store.events(caseId);
        CarePlanEvent created = events.stream().filter(e -> first.id().equals(e.taskId())).findFirst().orElseThrow();
        assertThat(created.type()).isEqualTo(CarePlanEvent.TASK_CREATED);
        assertThat(created.beforeSha256()).isNull();
        assertThat(created.afterSha256()).isEqualTo(first.content().sha256());
        assertThat(created.planRevision()).isEqualTo(before + 1);
    }

    @Test
    void updatesAreConditionalAndAuditedWithHashes() {
        CarePlanTask task = newTask("Inhaler technique");
        TaskContent assigned = task.content().withAssignee(reviewer);
        CarePlanTask v2 = tx(() -> store.updateTask(caseId, task.id(), 1,
                new TaskChange(assigned, CarePlanEvent.TASK_ASSIGNED, List.of("assigneeId")), coordinator));
        assertThat(v2.version()).isEqualTo(2);
        assertThat(v2.content().assigneeId()).isEqualTo(reviewer);
        assertThat(v2.assigneeName()).isNotBlank();
        assertThat(jdbc.sql("SELECT assigned_by FROM care_plan_tasks WHERE id = :id").param("id", task.id())
                .query(UUID.class).single()).isEqualTo(coordinator);

        assertThatThrownBy(() -> tx(() -> store.updateTask(caseId, task.id(), 1,
                new TaskChange(assigned.withStatus(TaskStatus.IN_PROGRESS, null), CarePlanEvent.TASK_STATUS_CHANGED,
                        List.of("status")), coordinator)))
                .isInstanceOf(StaleTaskVersionException.class)
                .extracting(e -> ((StaleTaskVersionException) e).currentVersion()).isEqualTo(2);

        CarePlanTask v3 = tx(() -> store.updateTask(caseId, task.id(), 2,
                new TaskChange(assigned.withStatus(TaskStatus.IN_PROGRESS, null), CarePlanEvent.TASK_STATUS_CHANGED,
                        List.of("status")), coordinator));
        CarePlanTask v4 = tx(() -> store.updateTask(caseId, task.id(), 3,
                new TaskChange(v3.content().withStatus(TaskStatus.DONE, null), CarePlanEvent.TASK_STATUS_CHANGED,
                        List.of("status")), coordinator));
        assertThat(v4.completedAt()).isNotNull();

        List<CarePlanEvent> ofTask = store.events(caseId).stream().filter(e -> task.id().equals(e.taskId())).toList();
        assertThat(ofTask).extracting(CarePlanEvent::type).containsExactly(CarePlanEvent.TASK_CREATED,
                CarePlanEvent.TASK_ASSIGNED, CarePlanEvent.TASK_STATUS_CHANGED, CarePlanEvent.TASK_STATUS_CHANGED);
        for (int i = 1; i < ofTask.size(); i++) {
            assertThat(ofTask.get(i).beforeSha256()).isEqualTo(ofTask.get(i - 1).afterSha256());
            assertThat(ofTask.get(i).taskVersion()).isEqualTo(i + 1);
            assertThat(ofTask.get(i).planRevision()).isGreaterThan(ofTask.get(i - 1).planRevision());
        }
        assertThat(ofTask.get(3).fromStatus()).isEqualTo(TaskStatus.IN_PROGRESS);
        assertThat(ofTask.get(3).toStatus()).isEqualTo(TaskStatus.DONE);
        assertThat(ofTask.get(1).changedFields()).containsExactly("assigneeId");
    }

    @Test
    void concurrentEditsOfOneTaskHaveOneWinnerAndGapFreeRevisions() throws Exception {
        CarePlanTask task = newTask("Equipment delivery");
        int revisionBefore = store.plan(caseId).revision();
        int writers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(writers);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < writers; i++) {
            String title = "Equipment delivery " + i;
            Callable<Boolean> write = () -> {
                go.await();
                try {
                    TaskContent next = task.content().withFields(TaskKind.EQUIPMENT, title, "", TaskAudience.CARE_TEAM,
                            task.content().dueDate());
                    tx(() -> store.updateTask(caseId, task.id(), 1,
                            new TaskChange(next, CarePlanEvent.TASK_UPDATED, next.changedFrom(task.content())),
                            coordinator));
                    return true;
                } catch (StaleTaskVersionException e) {
                    return false;
                }
            };
            results.add(pool.submit(write));
        }
        go.countDown();
        int winners = 0;
        for (Future<Boolean> result : results) {
            winners += result.get() ? 1 : 0;
        }
        pool.shutdown();
        assertThat(winners).isEqualTo(1);
        assertThat(store.findTask(caseId, task.id()).orElseThrow().version()).isEqualTo(2);
        // Losers rolled back their revision bump: exactly one new revision, one new event.
        assertThat(store.plan(caseId).revision()).isEqualTo(revisionBefore + 1);
        assertThat(store.events(caseId).stream().filter(e -> task.id().equals(e.taskId())).count()).isEqualTo(2);
    }

    @Test
    void triggersProtectFinishedTasksAndTheAuditTrail() {
        CarePlanTask task = newTask("Cancelled task");
        tx(() -> store.updateTask(caseId, task.id(), 1, new TaskChange(
                task.content().withStatus(TaskStatus.CANCELLED, "Duplicate"), CarePlanEvent.TASK_STATUS_CHANGED,
                List.of("status", "statusReason")), coordinator));

        assertThatThrownBy(() -> jdbc.sql("UPDATE care_plan_tasks SET title = 'x', version = version + 1 WHERE id = :id")
                .param("id", task.id()).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM care_plan_tasks WHERE id = :id")
                .param("id", task.id()).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("UPDATE care_plan_events SET type = 'task_updated' WHERE task_id = :id")
                .param("id", task.id()).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM care_plan_events WHERE task_id = :id")
                .param("id", task.id()).update()).isInstanceOf(DataAccessException.class);

        CarePlanTask open = newTask("Open task");
        // Version must move by exactly one, and identity columns never change.
        assertThatThrownBy(() -> jdbc.sql("UPDATE care_plan_tasks SET version = version + 2 WHERE id = :id")
                .param("id", open.id()).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql(
                        "UPDATE care_plan_tasks SET origin = 'proposal', version = version + 1 WHERE id = :id")
                .param("id", open.id()).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("UPDATE care_plans SET revision = revision - 1 WHERE case_id = :case")
                .param("case", caseId).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("UPDATE care_plans SET published_version = 2 WHERE case_id = :case")
                .param("case", caseId).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM care_plans WHERE case_id = :case")
                .param("case", caseId).update()).isInstanceOf(DataAccessException.class);
    }

    @Test
    void constraintsRejectInconsistentTasks() {
        // A unit that does not own the case.
        assertThatThrownBy(() -> tx(() -> store.createTask(caseId, otherUnitId, content("Wrong unit"), coordinator)))
                .isInstanceOf(DataAccessException.class);
        // An assignee from another care unit.
        UUID outsider = jdbc.sql("SELECT user_id FROM team_memberships WHERE care_unit_id = :unit LIMIT 1")
                .param("unit", otherUnitId).query(UUID.class).single();
        assertThat(jdbc.sql("SELECT count(*) FROM team_memberships WHERE user_id = :u AND care_unit_id = :unit")
                .param("u", outsider).param("unit", unitId).query(Integer.class).single()).isZero();
        assertThatThrownBy(() -> tx(() -> store.createTask(caseId, unitId,
                content("Outsider").withAssignee(outsider), coordinator))).isInstanceOf(DataAccessException.class);
        // Cancelled without a reason; padded title.
        CarePlanTask task = newTask("Needs a reason");
        assertThatThrownBy(() -> jdbc.sql("""
                UPDATE care_plan_tasks SET status = 'cancelled', version = version + 1 WHERE id = :id
                """).param("id", task.id()).update()).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> tx(() -> store.createTask(caseId, unitId, content(" padded"), coordinator)))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void approvalsNeedAReviewerAndProposalsTheirOwnCasesDocuments() {
        UUID planId = newTask("Before approval").planId();
        String insertApproval = """
                INSERT INTO care_plan_approvals (plan_id, version, plan_revision, reviewer_id, snapshot,
                                                 snapshot_sha256, task_count)
                VALUES (:plan, 1, 1, :reviewer, '[]'::jsonb, repeat('a', 64), 0)
                """;
        assertThatThrownBy(() -> jdbc.sql(insertApproval).param("plan", planId).param("reviewer", coordinator).update())
                .isInstanceOf(DataAccessException.class);
        assertThat(jdbc.sql(insertApproval).param("plan", planId).param("reviewer", reviewer).update()).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.sql("UPDATE care_plan_approvals SET task_count = 0 WHERE plan_id = :plan")
                .param("plan", planId).update()).isInstanceOf(DataAccessException.class);

        // A source document of another case cannot back a proposal on this plan.
        UUID foreignDoc = jdbc.sql("""
                INSERT INTO source_documents (case_id, care_unit_id, kind, title)
                VALUES (:case, :unit, 'other', 'Other note') RETURNING id
                """).param("case", otherCaseId).param("unit", otherUnitId).query(UUID.class).single();
        jdbc.sql("""
                INSERT INTO source_document_versions (document_id, version, file_name, media_type, byte_size,
                    content_sha256, text_sha256, char_count, line_count, storage_key)
                VALUES (:id, 1, 'n.txt', 'text/plain', 10, repeat('b', 64), repeat('c', 64), 10, 1, repeat('b', 64))
                """).param("id", foreignDoc).update();
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO task_proposals (plan_id, case_id, kind, title, audience, source_document_id,
                    source_version, source_text_sha256, span_start, span_end)
                VALUES (:plan, :case, 'education', 'Proposal', 'patient', :doc, 1, repeat('c', 64), 0, 5)
                """).param("plan", planId).param("case", caseId).param("doc", foreignDoc).update())
                .isInstanceOf(DataAccessException.class);
    }
}
