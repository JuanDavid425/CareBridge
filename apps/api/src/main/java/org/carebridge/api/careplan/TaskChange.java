package org.carebridge.api.careplan;

import java.util.List;
import java.util.Objects;

/**
 * A write to an existing task: its content afterwards, and how the audit trail should describe it.
 *
 * @param eventType     one of the {@code CarePlanEvent.TASK_*} types
 * @param changedFields API field names, from {@link TaskContent#changedFrom(TaskContent)}
 */
public record TaskChange(TaskContent next, String eventType, List<String> changedFields) {

    public TaskChange {
        Objects.requireNonNull(next, "next");
        Objects.requireNonNull(eventType, "eventType");
        changedFields = List.copyOf(changedFields);
    }
}
