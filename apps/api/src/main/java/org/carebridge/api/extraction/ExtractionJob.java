package org.carebridge.api.extraction;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One extraction run: which document version, prompt version and model, and how it went. Holds
 * ids, hashes, counts and reason codes only.
 *
 * @param rejectionCodes {@code <index>:<code>} for each item the validator refused
 * @param failureCode    set only on failed jobs, e.g. {@code model_unavailable}
 */
public record ExtractionJob(
        UUID id,
        UUID caseId,
        UUID documentId,
        int sourceVersion,
        String sourceTextSha256,
        String promptVersion,
        String promptSha256,
        String provider,
        String model,
        ExtractionStatus status,
        int proposalCount,
        int rejectedCount,
        List<String> rejectionCodes,
        String failureCode,
        UUID requestedBy,
        String requestedByName,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt) {

    public ExtractionJob {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(status, "status");
        rejectionCodes = List.copyOf(rejectionCodes);
    }
}
