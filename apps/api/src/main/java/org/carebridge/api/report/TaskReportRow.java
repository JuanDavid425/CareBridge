package org.carebridge.api.report;

import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskKind;
import org.carebridge.api.careplan.TaskStatus;
import org.carebridge.api.cases.CaseStatus;

/**
 * One open task in the report. No instructions, patient names or note text: the report says what
 * needs follow-up and where, the task page says the rest.
 *
 * @param assigneeName display name of the assignee, null when unassigned
 */
public record TaskReportRow(
        UUID taskId,
        UUID caseId,
        String caseReference,
        String careUnitCode,
        CaseStatus caseStatus,
        TaskKind kind,
        String title,
        TaskAudience audience,
        TaskStatus status,
        LocalDate dueDate,
        String assigneeName) {

    public TaskReportRow {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(caseId, "caseId");
        Objects.requireNonNull(dueDate, "dueDate");
    }

    public boolean overdue(LocalDate today) {
        return dueDate.isBefore(today);
    }

    public boolean unassigned() {
        return assigneeName == null;
    }
}
