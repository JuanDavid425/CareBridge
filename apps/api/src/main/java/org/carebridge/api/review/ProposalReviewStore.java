package org.carebridge.api.review;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.carebridge.api.assignment.CaseScope;
import org.carebridge.api.careplan.TaskContent;
import org.carebridge.api.cases.CaseStatus;
import org.carebridge.api.extraction.TaskProposal;

/**
 * Persistence of reviewer decisions. Each call runs in one transaction that locks the proposal row
 * first, so two reviewers deciding at once agree on one outcome, and then checks under a share lock
 * that the note still has the version the proposal's span points into.
 */
public interface ProposalReviewStore {

    enum Outcome {
        /** The decision was stored. */
        DECIDED,
        /** Somebody decided first; nothing was written. */
        ALREADY_DECIDED,
        /** The note has a newer version; the proposal was marked superseded instead. */
        SOURCE_CHANGED
    }

    /**
     * @param proposal      the proposal after the call
     * @param taskId        the plan task created by an accept; null otherwise
     * @param planRevision  the plan's revision after an accept; null otherwise
     */
    record Result(Outcome outcome, TaskProposal proposal, UUID taskId, Integer planRevision) {

        public Result {
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(proposal, "proposal");
        }
    }

    /**
     * What an accepted proposal becomes.
     *
     * @param task            the new task's content (status todo, no assignee)
     * @param proposedDueDate the due date the proposal implied, null when it gave none
     * @param editedFields    fields the reviewer changed; empty for a plain accept
     */
    record Approval(TaskContent task, LocalDate proposedDueDate, List<String> editedFields) {

        public Approval {
            Objects.requireNonNull(task, "task");
            editedFields = List.copyOf(editedFields);
        }
    }

    /**
     * pending → accepted/edited: creates the plan task ({@code origin = proposal}), advances the
     * plan revision and appends a {@code task_from_proposal} event, all with the decision.
     */
    Result accept(UUID caseId, UUID careUnitId, UUID proposalId, Approval approval, UUID reviewerId);

    /** pending → rejected with the reviewer's reason. */
    Result reject(UUID caseId, UUID proposalId, String reason, UUID reviewerId);

    /**
     * Marks every pending proposal of the case whose note has a newer version superseded; returns
     * how many changed.
     */
    int supersedeStale(UUID caseId, UUID reviewerId);

    /**
     * One line of the review queue: the pending proposals read from one version of one note.
     *
     * @param currentVersion   the note's current version; above {@code sourceVersion} the proposals are stale
     * @param oldestProposedAt when the oldest of them was proposed (the queue is ordered by it)
     */
    record QueueEntry(UUID caseId, String caseReference, String patientName, CaseStatus caseStatus,
            LocalDate dischargeDate, UUID documentId, String documentTitle, int sourceVersion, int currentVersion,
            int pending, Instant oldestProposedAt) {
    }

    /**
     * Pending proposals of open cases in {@code scope}, grouped per note version, oldest first, at
     * most {@code limit} groups. The scope is applied in the query, like the case list.
     */
    List<QueueEntry> queue(CaseScope scope, int limit);
}
