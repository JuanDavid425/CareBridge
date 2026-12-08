package org.carebridge.api.testsupport;

import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.carebridge.api.careplan.CarePlanTask;
import org.carebridge.api.documents.SourceDocument;
import org.carebridge.api.extraction.ProposalNotFoundException;
import org.carebridge.api.extraction.ProposalReview;
import org.carebridge.api.extraction.TaskProposal;
import org.carebridge.api.identity.Account;
import org.carebridge.api.review.ProposalReviewStore;

/** {@link ProposalReviewStore} over the in-memory stores, with the same outcomes as {@code JdbcProposalReviewStore}. */
public class InMemoryProposalReviewStore implements ProposalReviewStore {

    private final InMemoryExtractionStore proposals;
    private final InMemoryCarePlanStore plans;
    private final InMemoryDocumentStore documents;
    private final InMemoryIdentityStore identities;
    private final Clock clock;

    public InMemoryProposalReviewStore(InMemoryExtractionStore proposals, InMemoryCarePlanStore plans,
            InMemoryDocumentStore documents, InMemoryIdentityStore identities, Clock clock) {
        this.proposals = proposals;
        this.plans = plans;
        this.documents = documents;
        this.identities = identities;
        this.clock = clock;
    }

    @Override
    public synchronized Result accept(UUID caseId, UUID careUnitId, UUID proposalId, Approval approval,
            UUID reviewerId) {
        TaskProposal current = load(caseId, proposalId);
        Result early = precheck(current, reviewerId);
        if (early != null) {
            return early;
        }
        CarePlanTask task = plans.createFromProposal(caseId, proposalId, approval.task(), approval.editedFields(),
                reviewerId);
        var t = approval.task();
        ProposalReview review = new ProposalReview(reviewerId, nameOf(reviewerId), clock.instant(), null,
                approval.editedFields(), null, new ProposalReview.ApprovedTask(t.kind(), t.title(), t.instructions(),
                        t.audience(), t.dueDate(), approval.proposedDueDate()), task.id());
        TaskProposal decided = with(current,
                approval.editedFields().isEmpty() ? TaskProposal.ACCEPTED : TaskProposal.EDITED, review);
        proposals.decide(decided);
        return new Result(Outcome.DECIDED, decided, task.id(), plans.revision(caseId));
    }

    @Override
    public synchronized Result reject(UUID caseId, UUID proposalId, String reason, UUID reviewerId) {
        TaskProposal current = load(caseId, proposalId);
        Result early = precheck(current, reviewerId);
        if (early != null) {
            return early;
        }
        TaskProposal decided = with(current, TaskProposal.REJECTED, new ProposalReview(reviewerId,
                nameOf(reviewerId), clock.instant(), reason, List.of(), null, null, null));
        proposals.decide(decided);
        return new Result(Outcome.DECIDED, decided, null, null);
    }

    @Override
    public synchronized int supersedeStale(UUID caseId, UUID reviewerId) {
        int count = 0;
        for (TaskProposal p : proposals.proposals(caseId, TaskProposal.PENDING, null)) {
            int current = currentVersion(p);
            if (current > p.sourceVersion()) {
                proposals.decide(superseded(p, current, reviewerId));
                count++;
            }
        }
        return count;
    }

    private Result precheck(TaskProposal current, UUID reviewerId) {
        if (!current.isPending()) {
            return new Result(Outcome.ALREADY_DECIDED, current, null, null);
        }
        int version = currentVersion(current);
        if (version == current.sourceVersion()) {
            return null;
        }
        TaskProposal stale = superseded(current, version, reviewerId);
        proposals.decide(stale);
        return new Result(Outcome.SOURCE_CHANGED, stale, null, null);
    }

    private TaskProposal superseded(TaskProposal p, int version, UUID reviewerId) {
        return with(p, TaskProposal.SUPERSEDED, new ProposalReview(reviewerId, nameOf(reviewerId), clock.instant(),
                null, List.of(), version, null, null));
    }

    private int currentVersion(TaskProposal p) {
        return documents.find(p.caseId(), p.documentId()).map(SourceDocument::currentVersion).orElseThrow();
    }

    private TaskProposal load(UUID caseId, UUID proposalId) {
        return proposals.proposal(caseId, proposalId).orElseThrow(ProposalNotFoundException::new);
    }

    private String nameOf(UUID id) {
        return identities.findById(id).map(Account::displayName).orElse(null);
    }

    private static TaskProposal with(TaskProposal p, String status, ProposalReview review) {
        return new TaskProposal(p.id(), p.caseId(), p.jobId(), status, p.kind(), p.title(), p.instructions(),
                p.audience(), p.dueInDays(), p.confidence(), p.documentId(), p.sourceVersion(), p.sourceTextSha256(),
                p.spanStart(), p.spanEnd(), p.createdAt(), review);
    }
}
