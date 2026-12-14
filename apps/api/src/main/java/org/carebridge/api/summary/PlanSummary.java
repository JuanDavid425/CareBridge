package org.carebridge.api.summary;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A stored plan summary. Everything up to {@code createdAt} is fixed when it is generated; the
 * decision fields are written once.
 *
 * @param publicationVersion the publication it explains; it is stale once the plan is published again
 * @param status             draft, accepted, rejected or superseded
 */
public record PlanSummary(
        UUID id,
        UUID caseId,
        UUID planId,
        int publicationVersion,
        String publicationSha256,
        int version,
        String promptVersion,
        String promptSha256,
        String libraryVersion,
        String provider,
        String model,
        List<SummaryStatement> statements,
        String contentSha256,
        List<ResourceRef> resources,
        String status,
        UUID requestedBy,
        String requestedByName,
        Instant createdAt,
        UUID reviewerId,
        String reviewerName,
        Instant decidedAt,
        String rejectReason,
        UUID supersededBy,
        Instant supersededAt) {

    public static final String DRAFT = "draft";
    public static final String ACCEPTED = "accepted";
    public static final String REJECTED = "rejected";
    public static final String SUPERSEDED = "superseded";

    public PlanSummary {
        statements = List.copyOf(statements);
        resources = List.copyOf(resources);
    }

    public boolean isDraft() {
        return DRAFT.equals(status);
    }
}
