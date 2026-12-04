package org.carebridge.api.careplan;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Lifecycle of a plan task (docs/product/workflows.md):
 *
 * <pre>
 * todo → in_progress → done
 *   ↘          ↘
 *    cancelled  cancelled
 * </pre>
 *
 * Done and cancelled are final; a cancellation needs a reason. Every move needs {@code task.edit}.
 */
public enum TaskStatus {
    TODO,
    IN_PROGRESS,
    DONE,
    CANCELLED;

    private static final Map<TaskStatus, List<TaskStatus>> TRANSITIONS = Map.of(
            TODO, List.of(IN_PROGRESS, CANCELLED),
            IN_PROGRESS, List.of(DONE, CANCELLED),
            DONE, List.of(),
            CANCELLED, List.of());

    public static Optional<TaskStatus> parse(String code) {
        if (code == null) {
            return Optional.empty();
        }
        return Arrays.stream(values()).filter(s -> s.code().equals(code.strip())).findFirst();
    }

    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }

    public boolean canMoveTo(TaskStatus target) {
        return TRANSITIONS.get(this).contains(target);
    }

    public List<TaskStatus> next() {
        return TRANSITIONS.get(this);
    }

    public boolean isFinal() {
        return this == DONE || this == CANCELLED;
    }
}
