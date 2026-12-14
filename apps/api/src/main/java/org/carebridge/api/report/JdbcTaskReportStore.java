package org.carebridge.api.report;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.carebridge.api.assignment.CaseScope;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskKind;
import org.carebridge.api.careplan.TaskStatus;
import org.carebridge.api.cases.CaseStatus;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Task report on PostgreSQL. Open tasks are read through the partial index
 * {@code care_plan_tasks_open_due_idx} (unit, due date, id); the scope becomes the same WHERE
 * clause as the case list.
 */
@Repository
@ConditionalOnProperty(name = "carebridge.reports.store", havingValue = "jdbc", matchIfMissing = true)
public class JdbcTaskReportStore implements TaskReportStore {

    private final JdbcClient jdbc;

    public JdbcTaskReportStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private record Filter(String where, Map<String, Object> params) {
    }

    private static Filter scoped(CaseScope scope, LocalDate today) {
        StringBuilder where = new StringBuilder(
                " WHERE t.status IN ('todo', 'in_progress') AND c.status <> 'closed'");
        Map<String, Object> params = new HashMap<>();
        params.put("account", scope.accountId());
        params.put("today", today);
        switch (scope.kind()) {
            case CARE_TEAM -> {
                where.append(" AND t.care_unit_id IN (:units)")
                        .append(" AND EXISTS (SELECT 1 FROM case_assignments a")
                        .append(" WHERE a.case_id = c.id AND a.user_id = :account)");
                params.put("units", List.copyOf(scope.careUnitIds()));
            }
            case OWN_CASE -> where.append(" AND EXISTS (SELECT 1 FROM case_portal_links l")
                    .append(" WHERE l.case_id = c.id AND l.user_id = :account)");
            case NONE -> throw new IllegalStateException("empty scope");
        }
        return new Filter(where.toString(), params);
    }

    private static String kindClause(TaskReportKind kind) {
        return switch (kind) {
            case OVERDUE -> " AND t.due_date < :today";
            case UNASSIGNED -> " AND t.assignee_id IS NULL";
            case ATTENTION -> " AND (t.due_date < :today OR t.assignee_id IS NULL)";
        };
    }

    @Override
    @Transactional(readOnly = true)
    public List<TaskReportRow> page(CaseScope scope, TaskReportKind kind, LocalDate today, TaskReportCursor after,
            int limit) {
        if (scope.isEmpty()) {
            return List.of();
        }
        Filter filter = scoped(scope, today);
        StringBuilder where = new StringBuilder(filter.where()).append(kindClause(kind));
        Map<String, Object> params = new HashMap<>(filter.params());
        params.put("limit", limit);
        if (after != null) {
            where.append(" AND (t.due_date, t.id) > (:afterDue, :afterId)");
            params.put("afterDue", after.dueDate());
            params.put("afterId", after.taskId());
        }
        return jdbc.sql("""
                SELECT t.id, t.case_id, c.reference, u.code AS unit_code, c.status AS case_status,
                       t.kind, t.title, t.audience, t.status, t.due_date, au.display_name AS assignee_name
                  FROM care_plan_tasks t
                  JOIN discharge_cases c ON c.id = t.case_id
                  JOIN care_units u ON u.id = c.care_unit_id
                  LEFT JOIN users au ON au.id = t.assignee_id
                """ + where + """
                 ORDER BY t.due_date, t.id
                 LIMIT :limit
                """)
                .params(params)
                .query(JdbcTaskReportStore::row)
                .list();
    }

    @Override
    @Transactional(readOnly = true)
    public Counts counts(CaseScope scope, LocalDate today) {
        if (scope.isEmpty()) {
            return new Counts(0, 0, 0);
        }
        Filter filter = scoped(scope, today);
        return jdbc.sql("""
                SELECT count(*) FILTER (WHERE t.due_date < :today) AS overdue,
                       count(*) FILTER (WHERE t.assignee_id IS NULL) AS unassigned,
                       count(*) FILTER (WHERE t.due_date < :today OR t.assignee_id IS NULL) AS attention
                  FROM care_plan_tasks t
                  JOIN discharge_cases c ON c.id = t.case_id
                """ + filter.where())
                .params(filter.params())
                .query((rs, n) -> new Counts(rs.getInt("overdue"), rs.getInt("unassigned"), rs.getInt("attention")))
                .single();
    }

    private static TaskReportRow row(ResultSet rs, int n) throws SQLException {
        return new TaskReportRow(rs.getObject("id", UUID.class), rs.getObject("case_id", UUID.class),
                rs.getString("reference"), rs.getString("unit_code"),
                CaseStatus.fromCode(rs.getString("case_status")),
                TaskKind.parse(rs.getString("kind")).orElseThrow(),
                rs.getString("title"),
                TaskAudience.parse(rs.getString("audience")).orElseThrow(),
                TaskStatus.parse(rs.getString("status")).orElseThrow(),
                rs.getObject("due_date", LocalDate.class),
                rs.getString("assignee_name"));
    }
}
