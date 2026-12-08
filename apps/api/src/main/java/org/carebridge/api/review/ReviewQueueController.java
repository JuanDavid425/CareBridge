package org.carebridge.api.review;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.carebridge.api.security.CareBridgeUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The clinical reviewer's queue across the cases they review. Counts and labels only, no proposal text. */
@RestController
@RequestMapping("/api/v1/review-queue")
@Tag(name = "Proposal review", description = "Accept, edit or reject model-proposed tasks")
public class ReviewQueueController {

    private final ProposalReviewService review;

    public ReviewQueueController(ProposalReviewService review) {
        this.review = review;
    }

    public record QueueCase(UUID id, String reference, String patientName,
            @Schema(allowableValues = {"open", "planning", "review", "active"}) String status, LocalDate dischargeDate) {
    }

    public record QueueDocument(UUID id, String title,
            @Schema(description = "Note version the proposals were read from") int version,
            int currentVersion) {
    }

    public record QueueItem(@JsonProperty("case") QueueCase caseInfo, QueueDocument document,
            @Schema(description = "Pending proposals read from this note version") int pending,
            @Schema(description = "True when the note has a newer version; these proposals can only be superseded")
            boolean stale,
            Instant oldestProposedAt) {
    }

    public record QueueView(
            @Schema(description = "Oldest first") List<QueueItem> items,
            @Schema(description = "Pending proposals over all items") int pendingTotal,
            @Schema(description = "True when more note versions wait than the queue shows") boolean truncated) {
    }

    @GetMapping
    @Operation(summary = "Pending proposals of the open cases the reviewer is on, per note version, oldest first "
            + "(proposal.review, reviewers only)")
    public QueueView queue(@AuthenticationPrincipal CareBridgeUser user) {
        List<ProposalReviewStore.QueueEntry> entries = review.queue(user);
        List<QueueItem> items = entries.stream()
                .map(e -> new QueueItem(
                        new QueueCase(e.caseId(), e.caseReference(), e.patientName(), e.caseStatus().code(),
                                e.dischargeDate()),
                        new QueueDocument(e.documentId(), e.documentTitle(), e.sourceVersion(), e.currentVersion()),
                        e.pending(), e.currentVersion() > e.sourceVersion(), e.oldestProposedAt()))
                .toList();
        int total = items.stream().mapToInt(QueueItem::pending).sum();
        return new QueueView(items, total, items.size() >= ProposalReviewService.QUEUE_LIMIT);
    }
}
