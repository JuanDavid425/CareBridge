package org.carebridge.api.review;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.UUID;
import org.carebridge.api.extraction.ExtractionController.ProposalView;
import org.carebridge.api.security.CareBridgeUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Reviewer decisions on model-proposed tasks. Accepting is the only way a proposal reaches the plan. */
@RestController
@RequestMapping("/api/v1/cases/{caseId}/proposals")
@Tag(name = "Proposal review", description = "Accept, edit or reject model-proposed tasks")
public class ProposalReviewController {

    private final ProposalReviewService review;

    public ProposalReviewController(ProposalReviewService review) {
        this.review = review;
    }

    public record EditsRequest(
            @Schema(allowableValues = {"follow_up_appointment", "medication_review", "education", "home_care",
                    "equipment", "other"}) String kind,
            String title,
            String instructions,
            @Schema(allowableValues = {"patient", "caregiver", "care_team"}) String audience,
            @Schema(description = "Required when the proposal has no dueInDays") LocalDate dueDate) {
    }

    public record DecisionRequest(
            @Schema(allowableValues = {"accept", "reject"}) String decision,
            @Schema(description = "textSha256 of the note version the reviewer read; must be the proposal's")
            String sourceTextSha256,
            @Schema(description = "Required to reject; one line, at most 500 characters") String reason,
            @Schema(description = "Accept only: fields to change before the task is created") EditsRequest edits) {
    }

    public record DecisionResponse(
            ProposalView proposal,
            @Schema(description = "Plan task created by an accept; null for a reject") UUID taskId,
            @Schema(description = "Plan revision after an accept; null for a reject") Integer planRevision) {
    }

    public record SupersedeResponse(@Schema(description = "Pending proposals marked superseded") int superseded) {
    }

    @PostMapping("/{proposalId}/decision")
    @Operation(summary = "Accept (optionally with edits) or reject a pending proposal (proposal.review). "
            + "409 proposal_decided, proposal_stale (note re-uploaded; the proposal is now superseded), "
            + "source_mismatch, plan_in_review, case_closed")
    public DecisionResponse decide(@PathVariable UUID caseId, @PathVariable UUID proposalId,
            @RequestBody DecisionRequest request, @AuthenticationPrincipal CareBridgeUser user) {
        EditsRequest e = request.edits();
        ProposalReviewService.Edits edits = e == null ? null
                : new ProposalReviewService.Edits(e.kind(), e.title(), e.instructions(), e.audience(), e.dueDate());
        ProposalReviewService.Decision decision = review.decide(user, caseId, proposalId,
                new ProposalReviewService.DecisionCommand(request.decision(), request.sourceTextSha256(),
                        request.reason(), edits));
        return new DecisionResponse(ProposalView.of(decision.proposal()), decision.taskId(), decision.planRevision());
    }

    @PostMapping("/supersede-stale")
    @Operation(summary = "Mark pending proposals read from an older note version as superseded (proposal.review)")
    public SupersedeResponse supersedeStale(@PathVariable UUID caseId, @AuthenticationPrincipal CareBridgeUser user) {
        return new SupersedeResponse(review.supersedeStale(user, caseId));
    }
}
