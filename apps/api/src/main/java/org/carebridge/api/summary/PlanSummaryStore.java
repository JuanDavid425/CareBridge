package org.carebridge.api.summary;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence for plan summaries. Generation and decisions both lock the case's plan row first,
 * the same lock a publication takes, so a summary is never stored or accepted against a
 * publication that was replaced in the meantime.
 */
public interface PlanSummaryStore {

    /** What a new summary is made of; the store assigns id, version and timestamps. */
    record NewSummary(UUID caseId, UUID careUnitId, UUID planId, int publicationVersion, String publicationSha256,
            String promptVersion, String promptSha256, String libraryVersion, String provider, String model,
            List<SummaryStatement> statements, String contentSha256, List<ResourceRef> resources, UUID requestedBy) {

        public NewSummary {
            statements = List.copyOf(statements);
            resources = List.copyOf(resources);
        }
    }

    enum Outcome {
        CREATED,
        /** An open draft or the accepted summary for the same publication, prompt, library and provider. */
        REUSED,
        DECIDED,
        ALREADY_DECIDED,
        /** The plan was published again; nothing was written. */
        STALE
    }

    record Result(Outcome outcome, PlanSummary summary) {
    }

    /**
     * The draft or accepted summary of this publication made with the same prompt, library and
     * provider, if there is one.
     */
    Optional<PlanSummary> reusable(UUID caseId, int publicationVersion, String promptVersion, String libraryVersion,
            String provider);

    /** Stores the summary unless the plan moved on ({@code STALE}) or an equal one appeared ({@code REUSED}). */
    Result create(NewSummary summary);

    /** Newest first. */
    List<PlanSummary> list(UUID caseId);

    Optional<PlanSummary> find(UUID caseId, UUID summaryId);

    /**
     * Accepts the draft (superseding the case's previously accepted summary in the same transaction)
     * if its publication is still the plan's latest; {@code STALE} otherwise.
     */
    Result accept(UUID caseId, UUID summaryId, UUID reviewerId);

    Result reject(UUID caseId, UUID summaryId, String reason, UUID reviewerId);
}
