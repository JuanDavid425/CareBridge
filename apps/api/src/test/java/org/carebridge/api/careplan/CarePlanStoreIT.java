package org.carebridge.api.careplan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.json.JsonMapper;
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
import java.util.function.Function;
import java.util.function.Supplier;
import org.carebridge.api.cases.CaseConflictException;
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
        store = new JdbcCarePlanStore(jdbc, JsonMapper.builder().findAndAddModules().build());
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

    // ---- publication ---------------------------------------------------------------------------

    /** A fresh case of the same unit (its staff can be assignees), apart from the hand-made approval above. */
    private static UUID[] publishingCase() {
        return jdbc.sql("""
                SELECT id, care_unit_id FROM discharge_cases
                 WHERE id <> :a AND care_unit_id = :unit AND NOT EXISTS (SELECT 1 FROM care_plans p WHERE p.case_id = discharge_cases.id)
                 ORDER BY reference LIMIT 1
                """).param("a", caseId).param("unit", unitId)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)})
                .single();
    }

    /** The service's revision and already-published rules, without its case checks. */
    private static Function<CarePlan, List<PublishedTask>> atRevision(int expected) {
        return plan -> {
            if (plan.revision() != expected) {
                throw new StalePlanRevisionException(plan.revision());
            }
            if (plan.publishedIsCurrent()) {
                throw new CaseConflictException("already_published", "published");
            }
            return plan.tasks().stream().map(PublishedTask::of).toList();
        };
    }

    @Test
    void publicationStoresTheSnapshotAndMovesThePublishedVersion() {
        UUID[] target = publishingCase();
        TaskContent first = content("Book follow-up visit").withAssignee(reviewer);
        CarePlanTask task = tx(() -> store.createTask(target[0], target[1], first, coordinator));
        int revision = store.plan(target[0]).revision();

        PlanPublication published = tx(() -> store.publish(target[0], reviewer, atRevision(revision)));

        assertThat(published.version()).isEqualTo(1);
        assertThat(published.planRevision()).isEqualTo(revision);
        assertThat(published.reviewerName()).isNotBlank();
        assertThat(published.tasks()).containsExactly(PublishedTask.of(task));
        assertThat(published.snapshotSha256()).isEqualTo(PlanPublication.snapshotSha256(published.tasks()));
        assertThat(jdbc.sql("SELECT task_count FROM care_plan_approvals WHERE plan_id = :plan")
                .param("plan", task.planId()).query(Integer.class).single()).isEqualTo(1);

        CarePlan plan = store.plan(target[0]);
        assertThat(plan.publishedVersion()).isEqualTo(1);
        assertThat(plan.publishedRevision()).isEqualTo(revision);
        assertThat(plan.publishedIsCurrent()).isTrue();
        CarePlanEvent event = store.events(target[0]).getLast();
        assertThat(event.type()).isEqualTo(CarePlanEvent.PLAN_PUBLISHED);
        assertThat(event.taskId()).isNull();
        assertThat(event.actorId()).isEqualTo(reviewer);
        assertThat(event.planRevision()).isEqualTo(revision);
        assertThat(event.afterSha256()).isEqualTo(published.snapshotSha256());

        // Editing the live task leaves the published snapshot as approved.
        tx(() -> store.updateTask(target[0], task.id(), 1, new TaskChange(
                task.content().withFields(TaskKind.EDUCATION, "Changed after publication", "", TaskAudience.PATIENT,
                        task.content().dueDate()), CarePlanEvent.TASK_UPDATED, List.of("kind", "title")),
                coordinator));
        assertThat(store.plan(target[0]).publishedIsCurrent()).isFalse();
        assertThat(store.publication(target[0], 1).orElseThrow()).isEqualTo(published);

        PlanPublication second = tx(() -> store.publish(target[0], reviewer, atRevision(revision + 1)));
        assertThat(second.version()).isEqualTo(2);
        assertThat(second.tasks().getFirst().title()).isEqualTo("Changed after publication");
        assertThat(store.publications(target[0])).extracting(PlanPublication::version).containsExactly(2, 1);
    }

    @Test
    void racingPublishersAndEditorsLeaveOnePublicationOfOneRevision() throws Exception {
        UUID[] target = publishingCase();
        CarePlanTask task = tx(() -> store.createTask(target[0], target[1],
                content("Medicine review").withAssignee(reviewer), coordinator));
        int revision = store.plan(target[0]).revision();
        int workers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(workers + 1);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < workers; i++) {
            results.add(pool.submit(() -> {
                go.await();
                try {
                    tx(() -> store.publish(target[0], reviewer, atRevision(revision)));
                    return "published";
                } catch (StalePlanRevisionException e) {
                    return "stale";
                } catch (CaseConflictException e) {
                    return "already";
                }
            }));
        }
        Future<CarePlanTask> edit = pool.submit(() -> {
            go.await();
            return tx(() -> store.updateTask(target[0], task.id(), 1, new TaskChange(
                    task.content().withFields(TaskKind.MEDICATION_REVIEW, "Medicine review (edited)", "",
                            TaskAudience.PATIENT, task.content().dueDate()),
                    CarePlanEvent.TASK_UPDATED, List.of("kind", "title")), coordinator));
        });
        go.countDown();
        List<String> outcomes = new ArrayList<>();
        for (Future<String> result : results) {
            outcomes.add(result.get());
        }
        edit.get();
        pool.shutdown();

        // Either a publisher got the lock before the edit (one publication of the reviewed revision,
        // the others already published or stale) or the edit came first (everyone stale).
        assertThat(outcomes.stream().filter("published"::equals).count()).isLessThanOrEqualTo(1);
        List<PlanPublication> stored = store.publications(target[0]);
        assertThat(stored).hasSizeLessThanOrEqualTo(1);
        stored.forEach(p -> {
            assertThat(p.planRevision()).isEqualTo(revision);
            assertThat(p.tasks().getFirst().title()).isEqualTo("Medicine review");
        });
        assertThat(store.plan(target[0]).revision()).isEqualTo(revision + 1);
        assertThat(jdbc.sql("SELECT count(*) FROM care_plan_events e JOIN care_plans p ON p.id = e.plan_id "
                        + "WHERE p.case_id = :case AND e.type = 'plan_published'")
                .param("case", target[0]).query(Long.class).single()).isEqualTo(stored.size());
    }
}
