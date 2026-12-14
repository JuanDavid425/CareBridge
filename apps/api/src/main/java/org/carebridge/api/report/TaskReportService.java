package org.carebridge.api.report;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.carebridge.api.assignment.CaseAccessDenial;
import org.carebridge.api.assignment.CaseAccessDeniedException;
import org.carebridge.api.assignment.CaseAuthorizationService;
import org.carebridge.api.assignment.CaseScope;
import org.carebridge.api.security.CareBridgeUser;
import org.springframework.stereotype.Service;

/**
 * Open tasks that need follow-up (overdue or unassigned) across the cases a coordinator or
 * reviewer is on. Roles without {@code report.read} are refused outright instead of getting an
 * empty report, so "nothing to follow up" always means exactly that.
 */
@Service
public class TaskReportService {

    public static final String READ = "report.read";

    /** Rows per page at most. */
    public static final int MAX_PAGE = 100;

    /** Rows in one CSV export at most. */
    public static final int EXPORT_LIMIT = 5_000;

    private static final int EXPORT_CHUNK = 500;

    private final TaskReportStore store;
    private final CaseAuthorizationService authorization;
    private final Clock clock;

    public TaskReportService(TaskReportStore store, CaseAuthorizationService authorization, Clock clock) {
        this.store = store;
        this.authorization = authorization;
        this.clock = clock;
    }

    public record Page(LocalDate asOf, TaskReportStore.Counts counts, List<TaskReportRow> rows,
            TaskReportCursor next) {
    }

    public record Export(LocalDate asOf, List<TaskReportRow> rows, boolean truncated) {
    }

    public LocalDate today() {
        return LocalDate.now(clock);
    }

    public Page page(CareBridgeUser user, TaskReportKind kind, TaskReportCursor after, int limit) {
        CaseScope scope = scopeFor(user);
        LocalDate today = today();
        List<TaskReportRow> rows = store.page(scope, kind, today, after, limit + 1);
        TaskReportCursor next = null;
        if (rows.size() > limit) {
            rows = rows.subList(0, limit);
            next = TaskReportCursor.after(rows.get(limit - 1));
        }
        return new Page(today, store.counts(scope, today), List.copyOf(rows), next);
    }

    /** Every row of {@code kind} up to {@link #EXPORT_LIMIT}, read in keyset chunks. */
    public Export export(CareBridgeUser user, TaskReportKind kind) {
        CaseScope scope = scopeFor(user);
        LocalDate today = today();
        List<TaskReportRow> rows = new ArrayList<>();
        TaskReportCursor after = null;
        while (rows.size() <= EXPORT_LIMIT) {
            List<TaskReportRow> chunk = store.page(scope, kind, today, after, EXPORT_CHUNK);
            rows.addAll(chunk);
            if (chunk.size() < EXPORT_CHUNK) {
                break;
            }
            after = TaskReportCursor.after(chunk.get(chunk.size() - 1));
        }
        boolean truncated = rows.size() > EXPORT_LIMIT;
        return new Export(today, List.copyOf(truncated ? rows.subList(0, EXPORT_LIMIT) : rows), truncated);
    }

    private CaseScope scopeFor(CareBridgeUser user) {
        CaseScope scope = authorization.scopeFor(user.id(), READ);
        if (scope.kind() != CaseScope.Kind.CARE_TEAM) {
            throw new CaseAccessDeniedException(CaseAccessDenial.NO_PERMISSION, READ, user.id());
        }
        return scope;
    }
}
