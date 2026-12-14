package org.carebridge.api.report;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Keyset position in the report: the last row's due date and task id. Sent to clients as an opaque
 * base64url token; anything that does not decode to exactly that pair is refused.
 */
public record TaskReportCursor(LocalDate dueDate, UUID taskId) {

    private static final String PREFIX = "t1~";

    public TaskReportCursor {
        Objects.requireNonNull(dueDate, "dueDate");
        Objects.requireNonNull(taskId, "taskId");
    }

    public static TaskReportCursor after(TaskReportRow row) {
        return new TaskReportCursor(row.dueDate(), row.taskId());
    }

    public String encode() {
        String raw = PREFIX + dueDate + "~" + taskId;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.US_ASCII));
    }

    /** Empty when the token is not a cursor this API wrote. */
    public static Optional<TaskReportCursor> decode(String token) {
        if (token == null || token.isEmpty() || token.length() > 100) {
            return Optional.empty();
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.US_ASCII);
            if (!raw.startsWith(PREFIX)) {
                return Optional.empty();
            }
            String[] parts = raw.substring(PREFIX.length()).split("~", -1);
            if (parts.length != 2) {
                return Optional.empty();
            }
            TaskReportCursor cursor = new TaskReportCursor(LocalDate.parse(parts[0]), UUID.fromString(parts[1]));
            return cursor.encode().equals(token) ? Optional.of(cursor) : Optional.empty();
        } catch (IllegalArgumentException | DateTimeParseException e) {
            return Optional.empty();
        }
    }

    /** True when {@code row} comes after this position in report order (due date, then task id as text, which is PostgreSQL's uuid order). */
    public boolean isBefore(TaskReportRow row) {
        int byDate = row.dueDate().compareTo(dueDate);
        return byDate > 0 || (byDate == 0 && row.taskId().toString().compareTo(taskId.toString()) > 0);
    }
}
