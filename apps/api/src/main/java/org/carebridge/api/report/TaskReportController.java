package org.carebridge.api.report;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.carebridge.api.security.CareBridgeUser;
import org.carebridge.api.web.InvalidParameterException;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Coordinator report of open tasks that are overdue or unassigned, as pages or as a CSV file. */
@RestController
@RequestMapping("/api/v1/reports/tasks")
@Tag(name = "Reports", description = "Follow-up reports over the cases the user is on")
public class TaskReportController {

    static final int DEFAULT_LIMIT = 25;
    static final String TRUNCATED_HEADER = "CareBridge-Export-Truncated";
    static final String ROWS_HEADER = "CareBridge-Export-Rows";
    static final List<String> CSV_COLUMNS = List.of("case_reference", "care_unit", "case_status", "task_title",
            "task_kind", "audience", "task_status", "due_date", "days_overdue", "assignee", "needs");

    private final TaskReportService reports;

    public TaskReportController(TaskReportService reports) {
        this.reports = reports;
    }

    public record ReportCase(UUID id, String reference, String careUnitCode,
            @Schema(allowableValues = {"open", "planning", "review", "active"}) String status) {
    }

    public record ReportItem(UUID taskId, @JsonProperty("case") ReportCase caseInfo,
            String kind, String title, String audience,
            @Schema(allowableValues = {"todo", "in_progress"}) String status,
            LocalDate dueDate,
            @Schema(description = "Whole days past the due date; 0 when not overdue") long daysOverdue,
            boolean overdue, boolean unassigned,
            @Schema(description = "Null when nobody is assigned") String assigneeName) {
    }

    public record Counts(int overdue, int unassigned,
            @Schema(description = "Open tasks that are overdue, unassigned, or both") int attention) {
    }

    public record ReportView(
            @Schema(description = "The day the report was computed for (UTC); tasks due before it are overdue")
            LocalDate asOf,
            @Schema(allowableValues = {"overdue", "unassigned", "attention"}) String kind,
            @Schema(description = "Over every open task the user can see, not just this page") Counts counts,
            @Schema(description = "Due date first, then task id") List<ReportItem> items,
            @Schema(description = "Pass as cursor for the next page; null on the last page") String nextCursor) {
    }

    @GetMapping
    @Operation(summary = "Open tasks that are overdue or unassigned, in the cases the user is on "
            + "(report.read, coordinators and reviewers)")
    public ReportView tasks(@AuthenticationPrincipal CareBridgeUser user,
            @RequestParam(required = false) String kind,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String limit) {
        Map<String, String> problems = new LinkedHashMap<>();
        TaskReportKind parsedKind = parseKind(kind, problems);
        TaskReportCursor after = null;
        if (cursor != null) {
            after = TaskReportCursor.decode(cursor).orElse(null);
            if (after == null) {
                problems.put("cursor", "Not a cursor from this report; start again from the first page.");
            }
        }
        int size = DEFAULT_LIMIT;
        if (limit != null) {
            try {
                size = Integer.parseInt(limit.strip());
            } catch (NumberFormatException e) {
                size = -1;
            }
            if (size < 1 || size > TaskReportService.MAX_PAGE) {
                problems.put("limit", "Use a whole number from 1 to " + TaskReportService.MAX_PAGE + ".");
            }
        }
        if (!problems.isEmpty()) {
            throw new InvalidParameterException(problems);
        }
        TaskReportService.Page page = reports.page(user, parsedKind, after, size);
        LocalDate today = page.asOf();
        TaskReportStore.Counts counts = page.counts();
        return new ReportView(today, parsedKind.code(),
                new Counts(counts.overdue(), counts.unassigned(), counts.attention()),
                page.rows().stream().map(row -> item(row, today)).toList(),
                page.next() == null ? null : page.next().encode());
    }

    @GetMapping("/export")
    @Operation(summary = "The same report as a spreadsheet-safe CSV file, at most 5,000 rows "
            + "(report.read, coordinators and reviewers)")
    public ResponseEntity<byte[]> export(@AuthenticationPrincipal CareBridgeUser user,
            @RequestParam(required = false) String kind) {
        Map<String, String> problems = new LinkedHashMap<>();
        TaskReportKind parsedKind = parseKind(kind, problems);
        if (!problems.isEmpty()) {
            throw new InvalidParameterException(problems);
        }
        TaskReportService.Export export = reports.export(user, parsedKind);
        StringBuilder csv = new StringBuilder(CsvCells.line(CSV_COLUMNS));
        for (TaskReportRow row : export.rows()) {
            csv.append(CsvCells.line(csvCells(row, export.asOf())));
        }
        String filename = "carebridge-tasks-" + parsedKind.code() + "-" + export.asOf() + ".csv";
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(filename).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .header(TRUNCATED_HEADER, Boolean.toString(export.truncated()))
                .header(ROWS_HEADER, Integer.toString(export.rows().size()))
                .cacheControl(CacheControl.noStore())
                .body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static TaskReportKind parseKind(String kind, Map<String, String> problems) {
        if (kind == null) {
            return TaskReportKind.ATTENTION;
        }
        return TaskReportKind.parse(kind).orElseGet(() -> {
            problems.put("kind", "Use overdue, unassigned or attention.");
            return TaskReportKind.ATTENTION;
        });
    }

    private static long daysOverdue(TaskReportRow row, LocalDate today) {
        return row.overdue(today) ? ChronoUnit.DAYS.between(row.dueDate(), today) : 0;
    }

    private static ReportItem item(TaskReportRow row, LocalDate today) {
        return new ReportItem(row.taskId(),
                new ReportCase(row.caseId(), row.caseReference(), row.careUnitCode(), row.caseStatus().code()),
                row.kind().code(), row.title(), row.audience().code(), row.status().code(), row.dueDate(),
                daysOverdue(row, today), row.overdue(today), row.unassigned(), row.assigneeName());
    }

    static List<String> csvCells(TaskReportRow row, LocalDate today) {
        List<String> needs = new ArrayList<>();
        if (row.overdue(today)) {
            needs.add("overdue");
        }
        if (row.unassigned()) {
            needs.add("unassigned");
        }
        return List.of(row.caseReference(), row.careUnitCode(), row.caseStatus().code(), row.title(),
                row.kind().code(), row.audience().code(), row.status().code(), row.dueDate().toString(),
                Long.toString(daysOverdue(row, today)), row.assigneeName() == null ? "" : row.assigneeName(),
                String.join(" ", needs));
    }
}
