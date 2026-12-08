package org.carebridge.api.extraction;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskKind;

/**
 * The reviewer's decision on a proposal.
 *
 * @param reason              why it was rejected; rejected proposals only
 * @param editedFields        fields the reviewer changed before accepting (API names, fixed order)
 * @param supersededByVersion the newer note version that made the proposal stale; superseded only
 * @param approved            what became the plan task; accepted and edited proposals only
 * @param taskId              the plan task created from the proposal; accepted and edited only
 */
public record ProposalReview(
        UUID reviewedBy,
        String reviewedByName,
        Instant reviewedAt,
        String reason,
        List<String> editedFields,
        Integer supersededByVersion,
        ApprovedTask approved,
        UUID taskId) {

    public ProposalReview {
        Objects.requireNonNull(reviewedBy, "reviewedBy");
        Objects.requireNonNull(reviewedAt, "reviewedAt");
        editedFields = List.copyOf(editedFields);
    }

    /**
     * The task as approved, next to the due date the proposal implied (discharge date plus its
     * {@code dueInDays}; null when the note gave no timing).
     */
    public record ApprovedTask(TaskKind kind, String title, String instructions, TaskAudience audience,
            LocalDate dueDate, LocalDate proposedDueDate) {

        public ApprovedTask {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(instructions, "instructions");
            Objects.requireNonNull(audience, "audience");
            Objects.requireNonNull(dueDate, "dueDate");
        }
    }

    /** One edited field: the model's value and the approved one, as wire strings (null for "none"). */
    public record FieldChange(String field, String proposed, String approved) {
    }

    /** Edit diff of {@code proposal}, one entry per edited field in {@link #editedFields} order. */
    public static List<FieldChange> changes(TaskProposal proposal) {
        ProposalReview review = proposal.review();
        if (review == null || review.approved() == null) {
            return List.of();
        }
        ApprovedTask a = review.approved();
        List<FieldChange> out = new ArrayList<>();
        for (String field : review.editedFields()) {
            out.add(switch (field) {
                case "kind" -> new FieldChange(field, proposal.kind().code(), a.kind().code());
                case "title" -> new FieldChange(field, proposal.title(), a.title());
                case "instructions" -> new FieldChange(field, proposal.instructions(), a.instructions());
                case "audience" -> new FieldChange(field, proposal.audience().code(), a.audience().code());
                case "dueDate" -> new FieldChange(field,
                        a.proposedDueDate() == null ? null : a.proposedDueDate().toString(), a.dueDate().toString());
                default -> throw new IllegalStateException("unknown edited field " + field);
            });
        }
        return out;
    }
}
