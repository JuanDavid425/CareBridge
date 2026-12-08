package org.carebridge.api.extraction;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskKind;

/**
 * A task a model proposed, and the reviewer's decision once there is one ({@code review} is null
 * while pending). The span is in code points of the document
 * version whose text hash is {@code sourceTextSha256}; it is only meaningful against that text.
 */
public record TaskProposal(
        UUID id,
        UUID caseId,
        UUID jobId,
        String status,
        TaskKind kind,
        String title,
        String instructions,
        TaskAudience audience,
        Integer dueInDays,
        Confidence confidence,
        UUID documentId,
        int sourceVersion,
        String sourceTextSha256,
        int spanStart,
        int spanEnd,
        Instant createdAt,
        ProposalReview review) {

    public static final String PENDING = "pending";
    public static final String ACCEPTED = "accepted";
    public static final String EDITED = "edited";
    public static final String REJECTED = "rejected";
    public static final String SUPERSEDED = "superseded";

    public static final List<String> STATUSES = List.of(PENDING, ACCEPTED, EDITED, REJECTED, SUPERSEDED);

    public TaskProposal {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(confidence, "confidence");
        if (PENDING.equals(status) != (review == null)) {
            throw new IllegalArgumentException("a proposal has a review exactly when it is decided");
        }
    }

    public boolean isPending() {
        return PENDING.equals(status);
    }
}
