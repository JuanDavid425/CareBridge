package org.carebridge.api.extraction;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Persistence for extraction jobs and the proposals they produce. */
public interface ExtractionStore {

    /** What a new job runs on; everything but the outcome. */
    record NewJob(UUID caseId, UUID careUnitId, UUID documentId, int sourceVersion, String sourceTextSha256,
            String promptVersion, String promptSha256, String provider, String model, UUID requestedBy) {
    }

    /** A queued job, or the live (not failed) job that already covers the same version, prompt and provider. */
    record Started(ExtractionJob job, boolean created) {
    }

    Started createJob(NewJob job);

    /** queued → running; false when the job was no longer queued. */
    boolean markRunning(UUID jobId);

    /**
     * running → succeeded in one transaction with the proposals (all {@code pending}); the case's
     * care plan row is created if needed, but the plan's revision and tasks are not touched.
     */
    ExtractionJob complete(UUID jobId, List<SourceSpanValidator.ValidProposal> proposals,
            List<SourceSpanValidator.Rejection> rejected);

    /** queued or running → failed with a reason code. */
    ExtractionJob fail(UUID jobId, String failureCode);

    Optional<ExtractionJob> job(UUID caseId, UUID jobId);

    /** The case's jobs, newest first. */
    List<ExtractionJob> jobs(UUID caseId);

    /**
     * The case's proposals in source order (document, version, span), optionally only one status
     * and one document.
     */
    List<TaskProposal> proposals(UUID caseId, String status, UUID documentId);

    /** One proposal of the case, decided or not. */
    Optional<TaskProposal> proposal(UUID caseId, UUID proposalId);
}
