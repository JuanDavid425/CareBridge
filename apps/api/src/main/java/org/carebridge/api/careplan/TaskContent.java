package org.carebridge.api.careplan;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.carebridge.api.documents.ContentHashes;

/**
 * Everything about a task that a change can touch. Its {@link #sha256()} goes into the audit trail
 * as the before/after hash, so the trail can prove what changed without holding any task text.
 */
public record TaskContent(
        TaskKind kind,
        String title,
        String instructions,
        TaskAudience audience,
        LocalDate dueDate,
        UUID assigneeId,
        TaskStatus status,
        String statusReason) {

    public TaskContent {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(instructions, "instructions");
        Objects.requireNonNull(audience, "audience");
        Objects.requireNonNull(dueDate, "dueDate");
        Objects.requireNonNull(status, "status");
    }

    /**
     * SHA-256 over a canonical form: one {@code name=value} line per field in a fixed order, text
     * fields length-prefixed so no value can imitate a field boundary.
     */
    public String sha256() {
        StringBuilder canonical = new StringBuilder("carebridge.task.v1\n");
        field(canonical, "kind", kind.code());
        field(canonical, "title", title);
        field(canonical, "instructions", instructions);
        field(canonical, "audience", audience.code());
        field(canonical, "dueDate", dueDate.toString());
        field(canonical, "assigneeId", assigneeId == null ? "" : assigneeId.toString());
        field(canonical, "status", status.code());
        field(canonical, "statusReason", statusReason == null ? "" : statusReason);
        return ContentHashes.sha256(canonical.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void field(StringBuilder out, String name, String value) {
        out.append(name).append('=').append(value.codePointCount(0, value.length())).append(':').append(value)
                .append('\n');
    }

    /** API field names whose values differ from {@code before}, in a fixed order. */
    public List<String> changedFrom(TaskContent before) {
        List<String> changed = new ArrayList<>();
        if (kind != before.kind) {
            changed.add("kind");
        }
        if (!title.equals(before.title)) {
            changed.add("title");
        }
        if (!instructions.equals(before.instructions)) {
            changed.add("instructions");
        }
        if (audience != before.audience) {
            changed.add("audience");
        }
        if (!dueDate.equals(before.dueDate)) {
            changed.add("dueDate");
        }
        if (!Objects.equals(assigneeId, before.assigneeId)) {
            changed.add("assigneeId");
        }
        if (status != before.status) {
            changed.add("status");
        }
        if (!Objects.equals(statusReason, before.statusReason)) {
            changed.add("statusReason");
        }
        return changed;
    }

    public TaskContent withFields(TaskKind newKind, String newTitle, String newInstructions,
            TaskAudience newAudience, LocalDate newDueDate) {
        return new TaskContent(newKind, newTitle, newInstructions, newAudience, newDueDate, assigneeId, status,
                statusReason);
    }

    public TaskContent withAssignee(UUID newAssignee) {
        return new TaskContent(kind, title, instructions, audience, dueDate, newAssignee, status, statusReason);
    }

    public TaskContent withStatus(TaskStatus newStatus, String reason) {
        return new TaskContent(kind, title, instructions, audience, dueDate, assigneeId, newStatus, reason);
    }
}
