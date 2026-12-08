package org.carebridge.api.extraction;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskKind;

/**
 * A task a model proposed, waiting for a reviewer. The span is in code points of the document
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
        Instant createdAt) {

    public static final String PENDING = "pending";

    public TaskProposal {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(confidence, "confidence");
    }
}
