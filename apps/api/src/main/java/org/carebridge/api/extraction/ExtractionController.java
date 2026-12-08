package org.carebridge.api.extraction;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.carebridge.api.security.CareBridgeUser;
import org.carebridge.api.web.InvalidParameterException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Task extraction for a case: start a run over a note version, follow its status, and list the
 * proposals it left for review. Proposals never become plan tasks here.
 */
@RestController
@RequestMapping("/api/v1/cases/{caseId}")
@Tag(name = "Task extraction", description = "Model-proposed tasks from synthetic notes, pending human review")
public class ExtractionController {

    private final ExtractionService extraction;

    public ExtractionController(ExtractionService extraction) {
        this.extraction = extraction;
    }

    public record StartRequest(
            @Schema(description = "A source document of this case") UUID documentId,
            @Schema(description = "Document version to read; the current one when left out") Integer version) {
    }

    public record JobView(
            UUID id,
            UUID documentId,
            int sourceVersion,
            String sourceTextSha256,
            @Schema(example = ExtractionPrompt.VERSION) String promptVersion,
            String promptSha256,
            @Schema(example = MockExtractionProvider.NAME) String provider,
            String model,
            @Schema(allowableValues = {"queued", "running", "succeeded", "failed"}) String status,
            int proposalCount,
            int rejectedCount,
            @Schema(description = "<index>:<code> per refused model item, e.g. 2:quote_mismatch")
            List<String> rejectionCodes,
            @Schema(description = "Why a failed job failed, e.g. model_unavailable") String failureCode,
            String requestedBy,
            Instant createdAt,
            Instant startedAt,
            Instant finishedAt) {

        static JobView of(ExtractionJob j) {
            return new JobView(j.id(), j.documentId(), j.sourceVersion(), j.sourceTextSha256(), j.promptVersion(),
                    j.promptSha256(), j.provider(), j.model(), j.status().code(), j.proposalCount(),
                    j.rejectedCount(), j.rejectionCodes(), j.failureCode(), j.requestedByName(), j.createdAt(),
                    j.startedAt(), j.finishedAt());
        }
    }

    public record JobList(@Schema(description = "The caller could start a run on this case now") boolean canRequest,
            @Schema(description = "Newest first") List<JobView> items) {
    }

    public record SourceView(UUID documentId, int version, String textSha256,
            @Schema(description = "Code points, end exclusive") int start, int end) {
    }

    public record ProposalView(
            UUID id,
            UUID jobId,
            @Schema(allowableValues = {"pending", "accepted", "edited", "rejected", "superseded"}) String status,
            String kind,
            String title,
            String instructions,
            String audience,
            Integer dueInDays,
            @Schema(allowableValues = {"low", "medium", "high"},
                    description = "The model's own estimate; every proposal still needs review") String confidence,
            SourceView source,
            Instant createdAt,
            @Schema(description = "The reviewer's decision; null while pending") ReviewView review) {

        public static ProposalView of(TaskProposal p) {
            return new ProposalView(p.id(), p.jobId(), p.status(), p.kind().code(), p.title(), p.instructions(),
                    p.audience().code(), p.dueInDays(), p.confidence().code(),
                    new SourceView(p.documentId(), p.sourceVersion(), p.sourceTextSha256(), p.spanStart(),
                            p.spanEnd()),
                    p.createdAt(), ReviewView.of(p));
        }
    }

    public record ApprovedView(String kind, String title, String instructions, String audience, LocalDate dueDate) {
    }

    public record ChangeView(
            @Schema(allowableValues = {"kind", "title", "instructions", "audience", "dueDate"}) String field,
            @Schema(description = "The model's value; null when it gave none (a due date)") String proposed,
            String approved) {
    }

    public record ReviewView(
            String reviewer,
            Instant reviewedAt,
            @Schema(description = "Why the reviewer rejected it") String reason,
            @Schema(description = "Note version that made the proposal stale") Integer supersededByVersion,
            @Schema(description = "Plan task created from the proposal") UUID taskId,
            @Schema(description = "What was approved; accepted and edited proposals only") ApprovedView approved,
            @Schema(description = "Edit diff: one entry per field the reviewer changed") List<ChangeView> changes) {

        static ReviewView of(TaskProposal p) {
            ProposalReview r = p.review();
            if (r == null) {
                return null;
            }
            ProposalReview.ApprovedTask a = r.approved();
            return new ReviewView(r.reviewedByName(), r.reviewedAt(), r.reason(), r.supersededByVersion(), r.taskId(),
                    a == null ? null : new ApprovedView(a.kind().code(), a.title(), a.instructions(),
                            a.audience().code(), a.dueDate()),
                    ProposalReview.changes(p).stream()
                            .map(c -> new ChangeView(c.field(), c.proposed(), c.approved())).toList());
        }
    }

    public record ProposalList(List<ProposalView> items) {
    }

    @PostMapping("/extractions")
    @Operation(summary = "Start task extraction over a note version (proposal.request); 202 for a new run, "
            + "200 with the existing run when this version was already read with the same prompt and provider")
    public ResponseEntity<JobView> start(@PathVariable UUID caseId, @RequestBody StartRequest request,
            @AuthenticationPrincipal CareBridgeUser user) {
        ExtractionStore.Started started = extraction.start(user, caseId, request.documentId(), request.version());
        URI location = URI.create("/api/v1/cases/" + caseId + "/extractions/" + started.job().id());
        return ResponseEntity.status(started.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .location(location)
                .body(JobView.of(started.job()));
    }

    @GetMapping("/extractions")
    @Operation(summary = "Extraction runs of the case, newest first")
    public JobList jobs(@PathVariable UUID caseId, @AuthenticationPrincipal CareBridgeUser user) {
        List<JobView> items = extraction.jobs(user, caseId).stream().map(JobView::of).toList();
        return new JobList(extraction.canRequest(user, extraction.caseFor(user, caseId, ExtractionService.READ)),
                items);
    }

    @GetMapping("/extractions/{jobId}")
    @Operation(summary = "One extraction run and its status")
    public JobView job(@PathVariable UUID caseId, @PathVariable UUID jobId,
            @AuthenticationPrincipal CareBridgeUser user) {
        return JobView.of(extraction.job(user, caseId, jobId));
    }

    @GetMapping("/proposals")
    @Operation(summary = "Proposed tasks of the case in source order; filter by status and document")
    public ProposalList proposals(@PathVariable UUID caseId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID documentId,
            @AuthenticationPrincipal CareBridgeUser user) {
        if (status != null && !TaskProposal.STATUSES.contains(status)) {
            throw new InvalidParameterException(Map.of("status",
                    "Use pending, accepted, edited, rejected or superseded."));
        }
        return new ProposalList(extraction.proposals(user, caseId, status, documentId).stream()
                .map(ProposalView::of).toList());
    }

    @GetMapping("/proposals/{proposalId}")
    @Operation(summary = "One proposal with its review and edit diff")
    public ProposalView proposal(@PathVariable UUID caseId, @PathVariable UUID proposalId,
            @AuthenticationPrincipal CareBridgeUser user) {
        return ProposalView.of(extraction.proposal(user, caseId, proposalId));
    }
}
