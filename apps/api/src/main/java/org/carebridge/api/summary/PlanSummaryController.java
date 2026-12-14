package org.carebridge.api.summary;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.carebridge.api.cases.DischargeCase;
import org.carebridge.api.security.CareBridgeUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Plain-language summaries of a case's published care plan, each accepted by a reviewer before use. */
@RestController
@RequestMapping("/api/v1/cases/{caseId}/plan/summaries")
@Tag(name = "Plan summaries", description = "Grounded plain-language summaries of the published plan, reviewer-accepted")
public class PlanSummaryController {

    private final PlanSummaryService summaries;

    public PlanSummaryController(PlanSummaryService summaries) {
        this.summaries = summaries;
    }

    public record StatementView(String text,
            @Schema(description = "Published task ids the statement is based on") List<UUID> taskIds,
            @Schema(description = "Reviewed snippets used, as EDU-…@version") List<String> resourceIds) {
    }

    public record ResourceView(int position, String id, int version, String ref, String bodySha256) {
    }

    public record ReviewView(String reviewer, Instant decidedAt, String reason) {
    }

    public record SummaryView(
            UUID id,
            int version,
            @Schema(allowableValues = {"draft", "accepted", "rejected", "superseded"}) String status,
            @Schema(description = "The plan was published again after this summary was written") boolean stale,
            int publicationVersion,
            String publicationSha256,
            List<StatementView> statements,
            String contentSha256,
            List<ResourceView> resources,
            String promptVersion,
            String promptSha256,
            String libraryVersion,
            String provider,
            String model,
            String requestedBy,
            Instant createdAt,
            @Schema(description = "Null while a draft") ReviewView review,
            @Schema(description = "The summary accepted after this one") UUID supersededBy) {

        static SummaryView of(PlanSummaryService.Current current) {
            PlanSummary s = current.summary();
            return new SummaryView(s.id(), s.version(), s.status(), current.stale(), s.publicationVersion(),
                    s.publicationSha256(),
                    s.statements().stream().map(st -> new StatementView(st.text(), st.taskIds(), st.resourceIds()))
                            .toList(),
                    s.contentSha256(),
                    s.resources().stream().map(r -> new ResourceView(r.position(), r.resourceId(), r.resourceVersion(),
                            r.ref(), r.bodySha256())).toList(),
                    s.promptVersion(), s.promptSha256(), s.libraryVersion(), s.provider(), s.model(),
                    s.requestedByName(), s.createdAt(),
                    s.reviewerId() == null ? null : new ReviewView(s.reviewerName(), s.decidedAt(), s.rejectReason()),
                    s.supersededBy());
        }
    }

    public record SummaryList(
            @Schema(description = "The caller could ask for a summary now") boolean canRequest,
            @Schema(description = "The caller could accept or reject drafts") boolean canReview,
            @Schema(description = "Newest first") List<SummaryView> items) {
    }

    public record GenerateResponse(@Schema(description = "False when an equal summary was returned") boolean created,
            SummaryView summary) {
    }

    public record DecisionRequest(
            @Schema(allowableValues = {"accept", "reject"}) String decision,
            @Schema(description = "contentSha256 of the summary the reviewer read") String contentSha256,
            @Schema(description = "Required to reject; one line, at most 500 characters") String reason) {
    }

    @GetMapping
    @Operation(summary = "Summaries of the case's plan, newest first (case.read)")
    public SummaryList list(@PathVariable UUID caseId, @AuthenticationPrincipal CareBridgeUser user) {
        List<SummaryView> items = summaries.list(user, caseId).stream().map(SummaryView::of).toList();
        DischargeCase found = summaries.caseForRead(user, caseId);
        return new SummaryList(summaries.canRequest(user, found), summaries.canReview(user, found), items);
    }

    @PostMapping
    @Operation(summary = "Write a summary of the latest publication (summary.request). 201 created, 200 when an "
            + "equal draft or accepted summary exists. 409 plan_not_published, plan_too_large, summary_stale, "
            + "case_closed; 502 summary_output_invalid (nothing stored); 503 model_unavailable")
    public ResponseEntity<GenerateResponse> generate(@PathVariable UUID caseId,
            @AuthenticationPrincipal CareBridgeUser user) {
        PlanSummaryService.Generated generated = summaries.generate(user, caseId);
        GenerateResponse body = new GenerateResponse(generated.created(), SummaryView.of(generated.summary()));
        if (!generated.created()) {
            return ResponseEntity.ok(body);
        }
        return ResponseEntity.status(HttpStatus.CREATED)
                .location(URI.create("/api/v1/cases/" + caseId + "/plan/summaries/" + body.summary().id()))
                .body(body);
    }

    @GetMapping("/{summaryId}")
    @Operation(summary = "One summary with its citations and the snippets it was given (case.read)")
    public SummaryView get(@PathVariable UUID caseId, @PathVariable UUID summaryId,
            @AuthenticationPrincipal CareBridgeUser user) {
        return SummaryView.of(summaries.get(user, caseId, summaryId));
    }

    @PostMapping("/{summaryId}/decision")
    @Operation(summary = "Accept or reject a draft (summary.review, reviewers only). 409 summary_decided, "
            + "summary_stale, summary_mismatch, case_closed")
    public SummaryView decide(@PathVariable UUID caseId, @PathVariable UUID summaryId,
            @RequestBody DecisionRequest request, @AuthenticationPrincipal CareBridgeUser user) {
        return SummaryView.of(summaries.decide(user, caseId, summaryId,
                new PlanSummaryService.DecisionCommand(request.decision(), request.contentSha256(), request.reason())));
    }
}
