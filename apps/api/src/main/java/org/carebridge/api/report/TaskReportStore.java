package org.carebridge.api.report;

import java.time.LocalDate;
import java.util.List;
import org.carebridge.api.assignment.CaseScope;

/**
 * Reads the task report. Both methods apply the scope in the query, exactly like the case list, so
 * a row never belongs to a case the single-case check would refuse.
 */
public interface TaskReportStore {

    /** Counts over every open task the scope can see. */
    record Counts(int overdue, int unassigned, int attention) {
    }

    /**
     * Open tasks of {@code kind}, ordered by due date then task id, after {@code after} (null for
     * the first page), at most {@code limit} rows.
     */
    List<TaskReportRow> page(CaseScope scope, TaskReportKind kind, LocalDate today, TaskReportCursor after,
            int limit);

    Counts counts(CaseScope scope, LocalDate today);
}
