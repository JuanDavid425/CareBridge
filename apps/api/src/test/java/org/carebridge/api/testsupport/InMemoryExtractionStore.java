package org.carebridge.api.testsupport;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.carebridge.api.extraction.ExtractionJob;
import org.carebridge.api.extraction.ExtractionStatus;
import org.carebridge.api.extraction.ExtractionStore;
import org.carebridge.api.extraction.SourceSpanValidator;
import org.carebridge.api.extraction.TaskProposal;
import org.carebridge.api.identity.Account;

/** {@link ExtractionStore} for web-layer tests with the same live-job and status rules as {@code JdbcExtractionStore}. */
public class InMemoryExtractionStore implements ExtractionStore {

    private final InMemoryIdentityStore identities;
    private final Clock clock;
    private final Map<UUID, ExtractionJob> jobs = new LinkedHashMap<>();
    private final List<TaskProposal> proposals = new ArrayList<>();
    private long sequence;

    public InMemoryExtractionStore(InMemoryIdentityStore identities, Clock clock) {
        this.identities = identities;
        this.clock = clock;
    }

    public synchronized void reset() {
        jobs.clear();
        proposals.clear();
    }

    /** Distinct, increasing timestamps so "newest first" is stable under the fixed test clock. */
    private Instant now() {
        return clock.instant().plusMillis(sequence++);
    }

    @Override
    public synchronized Started createJob(NewJob job) {
        Optional<ExtractionJob> live = jobs.values().stream()
                .filter(j -> j.documentId().equals(job.documentId()) && j.sourceVersion() == job.sourceVersion()
                        && j.promptVersion().equals(job.promptVersion()) && j.provider().equals(job.provider())
                        && j.status() != ExtractionStatus.FAILED)
                .findFirst();
        if (live.isPresent()) {
            if (!live.get().caseId().equals(job.caseId())) {
                throw new IllegalStateException("Live extraction job belongs to another case");
            }
            return new Started(live.get(), false);
        }
        String name = identities.findById(job.requestedBy()).map(Account::displayName).orElse(null);
        ExtractionJob created = new ExtractionJob(UUID.randomUUID(), job.caseId(), job.documentId(),
                job.sourceVersion(), job.sourceTextSha256(), job.promptVersion(), job.promptSha256(), job.provider(),
                job.model(), ExtractionStatus.QUEUED, 0, 0, List.of(), null, job.requestedBy(), name, now(), null,
                null);
        jobs.put(created.id(), created);
        return new Started(created, true);
    }

    @Override
    public synchronized boolean markRunning(UUID jobId) {
        ExtractionJob j = jobs.get(jobId);
        if (j == null || j.status() != ExtractionStatus.QUEUED) {
            return false;
        }
        jobs.put(jobId, with(j, ExtractionStatus.RUNNING, 0, List.of(), null, now(), null));
        return true;
    }

    @Override
    public synchronized ExtractionJob complete(UUID jobId, List<SourceSpanValidator.ValidProposal> accepted,
            List<SourceSpanValidator.Rejection> rejected) {
        ExtractionJob j = jobs.get(jobId);
        if (j == null || j.status() != ExtractionStatus.RUNNING) {
            throw new IllegalStateException("Extraction job " + jobId + " is not running");
        }
        Instant at = now();
        for (SourceSpanValidator.ValidProposal p : accepted) {
            proposals.add(new TaskProposal(UUID.randomUUID(), j.caseId(), jobId, TaskProposal.PENDING, p.kind(),
                    p.title(), p.instructions(), p.audience(), p.dueInDays(), p.confidence(), j.documentId(),
                    j.sourceVersion(), j.sourceTextSha256(), p.spanStart(), p.spanEnd(), at, null));
        }
        ExtractionJob done = with(j, ExtractionStatus.SUCCEEDED, accepted.size(),
                rejected.stream().map(SourceSpanValidator.Rejection::encoded).toList(), null, j.startedAt(), at);
        jobs.put(jobId, done);
        return done;
    }

    @Override
    public synchronized ExtractionJob fail(UUID jobId, String failureCode) {
        ExtractionJob j = jobs.get(jobId);
        if (j == null || j.status().isFinished()) {
            throw new IllegalStateException("Extraction job " + jobId + " is already finished");
        }
        Instant at = now();
        ExtractionJob failed = with(j, ExtractionStatus.FAILED, 0, List.of(), failureCode,
                j.startedAt() == null ? at : j.startedAt(), at);
        jobs.put(jobId, failed);
        return failed;
    }

    @Override
    public synchronized Optional<ExtractionJob> job(UUID caseId, UUID jobId) {
        return Optional.ofNullable(jobs.get(jobId)).filter(j -> j.caseId().equals(caseId));
    }

    @Override
    public synchronized List<ExtractionJob> jobs(UUID caseId) {
        return jobs.values().stream()
                .filter(j -> j.caseId().equals(caseId))
                .sorted(Comparator.comparing(ExtractionJob::createdAt).reversed())
                .toList();
    }

    @Override
    public synchronized List<TaskProposal> proposals(UUID caseId, String status, UUID documentId) {
        return proposals.stream()
                .filter(p -> p.caseId().equals(caseId))
                .filter(p -> status == null || p.status().equals(status))
                .filter(p -> documentId == null || p.documentId().equals(documentId))
                .sorted(Comparator.comparing((TaskProposal p) -> p.documentId().toString())
                        .thenComparingInt(TaskProposal::sourceVersion)
                        .thenComparingInt(TaskProposal::spanStart)
                        .thenComparingInt(TaskProposal::spanEnd))
                .toList();
    }

    @Override
    public synchronized Optional<TaskProposal> proposal(UUID caseId, UUID proposalId) {
        return proposals.stream().filter(p -> p.id().equals(proposalId) && p.caseId().equals(caseId)).findFirst();
    }

    /** Every pending proposal of every case, for the review queue. */
    public synchronized List<TaskProposal> allPending() {
        return proposals.stream().filter(TaskProposal::isPending).toList();
    }

    /** Stores a decision; like the V8 trigger, only a pending proposal can be decided. */
    public synchronized void decide(TaskProposal decided) {
        for (int i = 0; i < proposals.size(); i++) {
            TaskProposal current = proposals.get(i);
            if (current.id().equals(decided.id())) {
                if (!current.isPending() || decided.isPending()) {
                    throw new IllegalStateException("a proposal is decided once (V8 trigger)");
                }
                proposals.set(i, decided);
                return;
            }
        }
        throw new IllegalStateException("unknown proposal");
    }

    private static ExtractionJob with(ExtractionJob j, ExtractionStatus status, int proposalCount,
            List<String> codes, String failure, Instant started, Instant finished) {
        return new ExtractionJob(j.id(), j.caseId(), j.documentId(), j.sourceVersion(), j.sourceTextSha256(),
                j.promptVersion(), j.promptSha256(), j.provider(), j.model(), status, proposalCount, codes.size(), codes,
                failure, j.requestedBy(), j.requestedByName(), j.createdAt(), started, finished);
    }
}
