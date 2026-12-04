package org.carebridge.api.careplan;

import java.time.LocalDate;
import java.util.UUID;

/**
 * A task exactly as a reviewer approved it, stored inside a publication's snapshot. Later edits to
 * the live task never change it.
 *
 * @param taskVersion   the task's version when it was approved
 * @param contentSha256 {@link TaskContent#sha256()} of the approved content
 */
public record PublishedTask(
        UUID taskId,
        int taskVersion,
        String kind,
        String title,
        String instructions,
        String audience,
        LocalDate dueDate,
        String status,
        UUID assigneeId,
        String assigneeName,
        String contentSha256) {

    static PublishedTask of(CarePlanTask task) {
        TaskContent c = task.content();
        return new PublishedTask(task.id(), task.version(), c.kind().code(), c.title(), c.instructions(),
                c.audience().code(), c.dueDate(), c.status().code(), c.assigneeId(), task.assigneeName(),
                c.sha256());
    }
}
