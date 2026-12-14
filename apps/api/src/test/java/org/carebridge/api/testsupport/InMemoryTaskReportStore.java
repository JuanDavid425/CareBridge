package org.carebridge.api.testsupport;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.carebridge.api.assignment.CaseScope;
import org.carebridge.api.careplan.CarePlanTask;
import org.carebridge.api.careplan.TaskStatus;
import org.carebridge.api.cases.DischargeCase;
import org.carebridge.api.report.TaskReportCursor;
import org.carebridge.api.report.TaskReportKind;
import org.carebridge.api.report.TaskReportRow;
import org.carebridge.api.report.TaskReportStore;

/** {@link TaskReportStore} over the in-memory case and plan stores, same filter and order as the JDBC one. */
public class InMemoryTaskReportStore implements TaskReportStore {

    private final InMemoryCaseStore cases;
    private final InMemoryCarePlanStore plans;

    public InMemoryTaskReportStore(InMemoryCaseStore cases, InMemoryCarePlanStore plans) {
        this.cases = cases;
        this.plans = plans;
    }

    private Stream<TaskReportRow> open(CaseScope scope) {
        if (scope.isEmpty()) {
            return Stream.empty();
        }
        Map<java.util.UUID, DischargeCase> visible = cases.all().stream()
                .filter(c -> !c.status().isClosed() && scope.denialFor(c.ref()).isEmpty())
                .collect(Collectors.toMap(DischargeCase::id, Function.identity()));
        return plans.allTasks().stream()
                .filter(t -> visible.containsKey(t.caseId()))
                .filter(t -> t.content().status() == TaskStatus.TODO || t.content().status() == TaskStatus.IN_PROGRESS)
                .map(t -> row(t, visible.get(t.caseId())));
    }

    private static TaskReportRow row(CarePlanTask t, DischargeCase c) {
        return new TaskReportRow(t.id(), c.id(), c.reference(), c.careUnitCode(), c.status(), t.content().kind(),
                t.content().title(), t.content().audience(), t.content().status(), t.content().dueDate(),
                t.content().assigneeId() == null ? null : t.assigneeName());
    }

    private static boolean matches(TaskReportRow row, TaskReportKind kind, LocalDate today) {
        return switch (kind) {
            case OVERDUE -> row.overdue(today);
            case UNASSIGNED -> row.unassigned();
            case ATTENTION -> row.overdue(today) || row.unassigned();
        };
    }

    @Override
    public List<TaskReportRow> page(CaseScope scope, TaskReportKind kind, LocalDate today, TaskReportCursor after,
            int limit) {
        return open(scope)
                .filter(r -> matches(r, kind, today))
                .filter(r -> after == null || after.isBefore(r))
                .sorted(Comparator.comparing(TaskReportRow::dueDate).thenComparing(r -> r.taskId().toString()))
                .limit(limit)
                .toList();
    }

    @Override
    public Counts counts(CaseScope scope, LocalDate today) {
        List<TaskReportRow> rows = open(scope).toList();
        return new Counts((int) rows.stream().filter(r -> r.overdue(today)).count(),
                (int) rows.stream().filter(TaskReportRow::unassigned).count(),
                (int) rows.stream().filter(r -> r.overdue(today) || r.unassigned()).count());
    }
}
