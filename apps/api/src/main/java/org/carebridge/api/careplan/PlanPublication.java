package org.carebridge.api.careplan;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.carebridge.api.documents.ContentHashes;

/**
 * One publication of a care plan: which revision a reviewer approved, and the tasks as they were.
 *
 * @param version        1 for the first publication, then +1 each time
 * @param planRevision   the plan revision the reviewer looked at
 * @param snapshotSha256 {@link #snapshotSha256(List)} of {@code tasks}
 */
public record PlanPublication(
        UUID planId,
        int version,
        int planRevision,
        UUID reviewerId,
        String reviewerName,
        List<PublishedTask> tasks,
        String snapshotSha256,
        Instant approvedAt) {

    public PlanPublication {
        tasks = List.copyOf(tasks);
    }

    /**
     * SHA-256 over the snapshot in order: one {@code taskId:taskVersion:contentSha256} line per task.
     * The content hashes already cover every approved field, so the digest proves the whole snapshot.
     */
    public static String snapshotSha256(List<PublishedTask> tasks) {
        StringBuilder canonical = new StringBuilder("carebridge.plan.v1\n");
        for (PublishedTask task : tasks) {
            canonical.append(task.taskId()).append(':').append(task.taskVersion()).append(':')
                    .append(task.contentSha256()).append('\n');
        }
        return ContentHashes.sha256(canonical.toString().getBytes(StandardCharsets.UTF_8));
    }
}
