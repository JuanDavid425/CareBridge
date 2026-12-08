package org.carebridge.api.careplan;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A task of a case's care plan as stored. {@code version} is the task's own optimistic lock (sent
 * as the ETag {@code "v3"}).
 *
 * @param origin       {@code manual}, or {@code proposal} for tasks created from a reviewed proposal
 * @param assigneeName display name of the assignee, null when unassigned
 */
public record CarePlanTask(
        UUID id,
        UUID planId,
        UUID caseId,
        String origin,
        TaskContent content,
        String assigneeName,
        int version,
        UUID createdBy,
        Instant createdAt,
        Instant updatedAt,
        Instant completedAt) {

    public static final String MANUAL = "manual";
    public static final String PROPOSAL = "proposal";

    public CarePlanTask {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(planId, "planId");
        Objects.requireNonNull(caseId, "caseId");
        Objects.requireNonNull(content, "content");
    }
}
