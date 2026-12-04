package org.carebridge.api.careplan;

import java.sql.Array;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * PostgreSQL-backed {@link CarePlanStore}. Each write first advances {@code care_plans.revision}
 * (which locks the plan row, so writes to one plan are serialized and revisions are gap-free),
 * then writes the task conditional on its version, then appends the audit event. The V6 triggers
 * refuse edits to finished tasks and version jumps whatever the caller does.
 */
@Repository
@ConditionalOnProperty(name = "carebridge.careplans.store", havingValue = "jdbc", matchIfMissing = true)
public class JdbcCarePlanStore implements CarePlanStore {

    private static final String TASK_SELECT = """
            SELECT t.id, t.plan_id, t.case_id, t.origin, t.kind, t.title, t.instructions, t.audience,
                   t.due_date, t.status, t.status_reason, t.assignee_id, au.display_name AS assignee_name,
                   t.version, t.created_by, t.created_at, t.updated_at, t.completed_at
              FROM care_plan_tasks t
              LEFT JOIN users au ON au.id = t.assignee_id
            """;

    private final JdbcClient jdbc;

    public JdbcCarePlanStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private record PlanRow(UUID id, int revision, Integer publishedVersion) {
    }

    @Override
    @Transactional(readOnly = true)
    public CarePlan plan(UUID caseId) {
        Optional<PlanRow> row = jdbc.sql("SELECT id, revision, published_version FROM care_plans WHERE case_id = :case")
                .param("case", caseId)
                .query((rs, n) -> new PlanRow(rs.getObject("id", UUID.class), rs.getInt("revision"),
                        rs.getObject("published_version", Integer.class)))
                .optional();
        if (row.isEmpty()) {
            return CarePlan.empty(caseId);
        }
        List<CarePlanTask> tasks = jdbc.sql(TASK_SELECT + " WHERE t.plan_id = :plan ORDER BY t.due_date, t.created_at, t.id")
                .param("plan", row.get().id())
                .query(JdbcCarePlanStore::task)
                .list();
        return new CarePlan(row.get().id(), caseId, row.get().revision(), row.get().publishedVersion(), tasks);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<CarePlanTask> findTask(UUID caseId, UUID taskId) {
        return jdbc.sql(TASK_SELECT + " WHERE t.id = :id AND t.case_id = :case")
                .param("id", taskId)
                .param("case", caseId)
                .query(JdbcCarePlanStore::task)
                .optional();
    }

    @Override
    @Transactional
    public CarePlanTask createTask(UUID caseId, UUID careUnitId, TaskContent content, UUID actorId) {
        jdbc.sql("""
                INSERT INTO care_plans (case_id, care_unit_id) VALUES (:case, :unit)
                ON CONFLICT (case_id) DO NOTHING
                """)
                .param("case", caseId)
                .param("unit", careUnitId)
                .update();
        PlanRow plan = advance(caseId);
        UUID id = jdbc.sql("""
                INSERT INTO care_plan_tasks
                    (plan_id, case_id, care_unit_id, kind, title, instructions, audience, due_date,
                     assignee_id, assigned_by, assigned_at, created_by)
                VALUES (:plan, :case, :unit, :kind, :title, :instructions, :audience, :due,
                        :assignee, :assignedBy, CASE WHEN :assigned THEN now() END, :actor)
                RETURNING id
                """)
                .param("plan", plan.id())
                .param("case", caseId)
                .param("unit", careUnitId)
                .param("kind", content.kind().code())
                .param("title", content.title())
                .param("instructions", content.instructions())
                .param("audience", content.audience().code())
                .param("due", Date.valueOf(content.dueDate()))
                .param("assignee", content.assigneeId())
                .param("assignedBy", content.assigneeId() == null ? null : actorId)
                .param("assigned", content.assigneeId() != null)
                .param("actor", actorId)
                .query(UUID.class)
                .single();
        appendEvent(plan, id, actorId, CarePlanEvent.TASK_CREATED, null, null, List.of(), 1, null, content.sha256());
        return findTask(caseId, id).orElseThrow();
    }

    @Override
    @Transactional
    public CarePlanTask updateTask(UUID caseId, UUID taskId, int expectedVersion, TaskChange change, UUID actorId) {
        PlanRow plan = advance(caseId);
        // Read under the plan lock, so the "before" hash is the state this write replaces.
        CarePlanTask current = findTask(caseId, taskId).orElseThrow(TaskNotFoundException::new);
        TaskContent next = change.next();
        int updated = jdbc.sql("""
                UPDATE care_plan_tasks
                   SET kind = :kind, title = :title, instructions = :instructions, audience = :audience,
                       due_date = :due, status = :status, status_reason = :reason,
                       completed_at = CASE WHEN :status = 'done' THEN now() END,
                       assignee_id = :assignee,
                       assigned_by = CASE WHEN :assignee::uuid IS NULL THEN NULL
                                          WHEN assignee_id IS NOT DISTINCT FROM :assignee::uuid THEN assigned_by
                                          ELSE :actor END,
                       assigned_at = CASE WHEN :assignee::uuid IS NULL THEN NULL
                                          WHEN assignee_id IS NOT DISTINCT FROM :assignee::uuid THEN assigned_at
                                          ELSE now() END,
                       version = version + 1, updated_at = now()
                 WHERE id = :id AND case_id = :case AND version = :expected
                """)
                .param("kind", next.kind().code())
                .param("title", next.title())
                .param("instructions", next.instructions())
                .param("audience", next.audience().code())
                .param("due", Date.valueOf(next.dueDate()))
                .param("status", next.status().code())
                .param("reason", next.statusReason())
                .param("assignee", next.assigneeId())
                .param("actor", actorId)
                .param("id", taskId)
                .param("case", caseId)
                .param("expected", expectedVersion)
                .update();
        if (updated == 0) {
            int version = jdbc.sql("SELECT version FROM care_plan_tasks WHERE id = :id")
                    .param("id", taskId)
                    .query(Integer.class)
                    .optional()
                    .orElseThrow(TaskNotFoundException::new);
            // Rolls back the revision bump with the rest of the transaction.
            throw new StaleTaskVersionException(version);
        }
        TaskStatus from = current.content().status();
        boolean statusChanged = from != next.status();
        appendEvent(plan, taskId, actorId, change.eventType(), statusChanged ? from : null,
                statusChanged ? next.status() : null, change.changedFields(), expectedVersion + 1,
                current.content().sha256(), next.sha256());
        return findTask(caseId, taskId).orElseThrow();
    }

    @Override
    @Transactional(readOnly = true)
    public List<CarePlanEvent> events(UUID caseId) {
        return jdbc.sql("""
                SELECT e.id, e.plan_id, e.task_id, e.actor_id, u.display_name AS actor_name, e.type,
                       e.from_status, e.to_status, e.changed_fields, e.task_version, e.plan_revision,
                       e.before_sha256, e.after_sha256, e.occurred_at
                  FROM care_plan_events e
                  JOIN care_plans p ON p.id = e.plan_id
                  LEFT JOIN users u ON u.id = e.actor_id
                 WHERE p.case_id = :case
                 ORDER BY e.id
                """)
                .param("case", caseId)
                .query((rs, n) -> new CarePlanEvent(
                        rs.getLong("id"),
                        rs.getObject("plan_id", UUID.class),
                        rs.getObject("task_id", UUID.class),
                        rs.getObject("actor_id", UUID.class),
                        rs.getString("actor_name"),
                        rs.getString("type"),
                        status(rs.getString("from_status")),
                        status(rs.getString("to_status")),
                        textArray(rs.getArray("changed_fields")),
                        rs.getObject("task_version", Integer.class),
                        rs.getInt("plan_revision"),
                        rs.getString("before_sha256"),
                        rs.getString("after_sha256"),
                        instant(rs.getTimestamp("occurred_at"))))
                .list();
    }

    /** Moves the plan to its next revision; the row stays locked until the transaction ends. */
    private PlanRow advance(UUID caseId) {
        return jdbc.sql("""
                UPDATE care_plans SET revision = revision + 1, updated_at = now()
                 WHERE case_id = :case
                RETURNING id, revision, published_version
                """)
                .param("case", caseId)
                .query((rs, n) -> new PlanRow(rs.getObject("id", UUID.class), rs.getInt("revision"),
                        rs.getObject("published_version", Integer.class)))
                .optional()
                .orElseThrow(TaskNotFoundException::new);
    }

    private void appendEvent(PlanRow plan, UUID taskId, UUID actorId, String type, TaskStatus from, TaskStatus to,
            List<String> changedFields, int taskVersion, String before, String after) {
        jdbc.sql("""
                INSERT INTO care_plan_events
                    (plan_id, task_id, actor_id, type, from_status, to_status, changed_fields, task_version,
                     plan_revision, before_sha256, after_sha256)
                VALUES (:plan, :task, :actor, :type, :from, :to,
                        COALESCE(string_to_array(NULLIF(:fields, ''), ','), '{}'), :taskVersion,
                        :revision, :before, :after)
                """)
                .param("plan", plan.id())
                .param("task", taskId)
                .param("actor", actorId)
                .param("type", type)
                .param("from", from == null ? null : from.code())
                .param("to", to == null ? null : to.code())
                .param("fields", String.join(",", changedFields))
                .param("taskVersion", taskVersion)
                .param("revision", plan.revision())
                .param("before", before)
                .param("after", after)
                .update();
    }

    private static CarePlanTask task(ResultSet rs, int rowNum) throws SQLException {
        TaskContent content = new TaskContent(
                TaskKind.parse(rs.getString("kind")).orElseThrow(),
                rs.getString("title"),
                rs.getString("instructions"),
                TaskAudience.parse(rs.getString("audience")).orElseThrow(),
                rs.getDate("due_date").toLocalDate(),
                rs.getObject("assignee_id", UUID.class),
                TaskStatus.parse(rs.getString("status")).orElseThrow(),
                rs.getString("status_reason"));
        return new CarePlanTask(
                rs.getObject("id", UUID.class),
                rs.getObject("plan_id", UUID.class),
                rs.getObject("case_id", UUID.class),
                rs.getString("origin"),
                content,
                rs.getString("assignee_name"),
                rs.getInt("version"),
                rs.getObject("created_by", UUID.class),
                instant(rs.getTimestamp("created_at")),
                instant(rs.getTimestamp("updated_at")),
                instant(rs.getTimestamp("completed_at")));
    }

    private static TaskStatus status(String code) {
        return code == null ? null : TaskStatus.parse(code).orElseThrow();
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    private static List<String> textArray(Array array) throws SQLException {
        return array == null ? List.of() : List.of((String[]) array.getArray());
    }
}
