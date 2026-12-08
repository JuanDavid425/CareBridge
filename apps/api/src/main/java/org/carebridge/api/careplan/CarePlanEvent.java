package org.carebridge.api.careplan;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One entry of a plan's append-only audit trail: field names and content hashes, never values.
 *
 * @param beforeSha256 {@link TaskContent#sha256()} before the change; null for a created task
 * @param afterSha256  {@link TaskContent#sha256()} after the change
 */
public record CarePlanEvent(
        long id,
        UUID planId,
        UUID taskId,
        UUID actorId,
        String actorName,
        String type,
        TaskStatus fromStatus,
        TaskStatus toStatus,
        List<String> changedFields,
        Integer taskVersion,
        int planRevision,
        String beforeSha256,
        String afterSha256,
        Instant occurredAt) {

    public static final String TASK_CREATED = "task_created";
    /** A reviewer accepted a proposal; {@code changedFields} lists what they edited, no before hash. */
    public static final String TASK_FROM_PROPOSAL = "task_from_proposal";
    public static final String TASK_UPDATED = "task_updated";
    public static final String TASK_ASSIGNED = "task_assigned";
    public static final String TASK_STATUS_CHANGED = "task_status_changed";
    /** No task; {@code afterSha256} holds the publication's snapshot digest. */
    public static final String PLAN_PUBLISHED = "plan_published";

    public CarePlanEvent {
        changedFields = List.copyOf(changedFields);
    }
}
