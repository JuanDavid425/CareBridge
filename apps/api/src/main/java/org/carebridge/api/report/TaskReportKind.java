package org.carebridge.api.report;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * Which open tasks the report lists. Only {@code todo} and {@code in_progress} tasks of cases that
 * are not closed are ever listed; done and cancelled tasks need no follow-up.
 */
public enum TaskReportKind {
    /** Due date before today. */
    OVERDUE,
    /** Nobody assigned. */
    UNASSIGNED,
    /** Overdue, unassigned, or both. */
    ATTENTION;

    public static Optional<TaskReportKind> parse(String code) {
        if (code == null) {
            return Optional.empty();
        }
        return Arrays.stream(values()).filter(k -> k.code().equals(code.strip())).findFirst();
    }

    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }
}
