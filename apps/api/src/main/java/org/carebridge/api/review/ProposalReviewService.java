package org.carebridge.api.review;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.carebridge.api.assignment.CaseAccessDenial;
import org.carebridge.api.assignment.CaseAccessDeniedException;
import org.carebridge.api.assignment.CaseAuthorizationService;
import org.carebridge.api.careplan.CarePlanService;
import org.carebridge.api.careplan.TaskAudience;
import org.carebridge.api.careplan.TaskContent;
import org.carebridge.api.careplan.TaskKind;
import org.carebridge.api.careplan.TaskStatus;
import org.carebridge.api.cases.CaseConflictException;
import org.carebridge.api.cases.CaseNotFoundException;
import org.carebridge.api.cases.CaseStatus;
import org.carebridge.api.cases.CaseStore;
import org.carebridge.api.cases.CaseValidationException;
import org.carebridge.api.cases.DischargeCase;
import org.carebridge.api.documents.DocumentService;
import org.carebridge.api.extraction.ExtractionStore;
import org.carebridge.api.extraction.ProposalNotFoundException;
import org.carebridge.api.extraction.TaskProposal;
import org.carebridge.api.identity.Role;
import org.carebridge.api.security.CareBridgeUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * A reviewer's decision on a model-proposed task:
 *
 * <pre>
 * pending ─ accept ──────────▶ accepted   (plan task created as proposed)
 *         ─ accept + edits ──▶ edited     (plan task created with the reviewer's values)
 *         ─ reject + reason ─▶ rejected
 *         ─ note re-uploaded ▶ superseded (span no longer points at the current text)
 * </pre>
 *
 * <p>Only reviewers on the case's care team decide ({@code proposal.review}). The reviewer sends
 * the text hash of the note they looked at; it must be the proposal's, the stored note version is
 * re-hashed through {@link DocumentService#preview}, and the note must still be at that version
 * (checked again under lock in the store). A decided proposal never changes. Logs carry ids and
 * codes only, never proposal or note text.
 */
@Service
public class ProposalReviewService {

    public static final String REVIEW = "proposal.review";

    public static final String ACCEPT = "accept";
    public static final String REJECT = "reject";

    public static final String PROPOSAL_DECIDED = "proposal_decided";
    public static final String SOURCE_MISMATCH = "source_mismatch";
    public static final String PROPOSAL_STALE = "proposal_stale";

    static final int MAX_REASON = 500;

    /** Note versions shown in the review queue at most. */
    public static final int QUEUE_LIMIT = 200;

    private static final Logger log = LoggerFactory.getLogger(ProposalReviewService.class);

    private final CaseStore cases;
    private final DocumentService documents;
    private final ExtractionStore proposals;
    private final ProposalReviewStore store;
    private final CaseAuthorizationService authorization;

    public ProposalReviewService(CaseStore cases, DocumentService documents, ExtractionStore proposals,
            ProposalReviewStore store, CaseAuthorizationService authorization) {
        this.cases = cases;
        this.documents = documents;
        this.proposals = proposals;
        this.store = store;
        this.authorization = authorization;
    }

    /** Field overrides for an accept; null keeps the proposed value. */
    public record Edits(String kind, String title, String instructions, String audience, LocalDate dueDate) {

        static final Edits NONE = new Edits(null, null, null, null, null);
    }

    public record DecisionCommand(String decision, String sourceTextSha256, String reason, Edits edits) {
    }

    /** The decided proposal; {@code taskId}/{@code planRevision} are set for accepts. */
    public record Decision(TaskProposal proposal, UUID taskId, Integer planRevision) {
    }

    public Decision decide(CareBridgeUser user, UUID caseId, UUID proposalId, DecisionCommand command) {
        DischargeCase found = caseFor(user, caseId);
        TaskProposal proposal = proposals.proposal(found.id(), proposalId)
                .orElseThrow(ProposalNotFoundException::new);
        String decision = command.decision() == null ? "" : command.decision().strip().toLowerCase(Locale.ROOT);
        if (!decision.equals(ACCEPT) && !decision.equals(REJECT)) {
            throw new CaseValidationException(Map.of("decision", "Choose accept or reject."));
        }
        String sha = command.sourceTextSha256();
        if (sha == null || !sha.matches("[0-9a-f]{64}")) {
            throw new CaseValidationException(Map.of("sourceTextSha256",
                    "Send the text hash of the note version you reviewed."));
        }
        // Prepare the decision before any state check, so a malformed request is always a 422.
        String reason = null;
        ProposalReviewStore.Approval approval = null;
        if (decision.equals(REJECT)) {
            reason = checkReason(command.reason());
        } else {
            approval = approval(found, proposal, command.edits() == null ? Edits.NONE : command.edits());
        }
        if (!proposal.isPending()) {
            throw decided(proposal);
        }
        if (!sha.equals(proposal.sourceTextSha256())) {
            throw new CaseConflictException(SOURCE_MISMATCH,
                    "You reviewed a different text than the one this proposal was read from. Reload the note.");
        }
        if (found.status().isClosed()) {
            throw new CaseConflictException(CaseConflictException.CASE_CLOSED,
                    "Proposals of a closed case cannot be decided.");
        }
        if (approval != null && found.status() == CaseStatus.REVIEW) {
            throw new CaseConflictException(CarePlanService.PLAN_IN_REVIEW,
                    "The plan is waiting for publication. Request changes before adding tasks to it.");
        }
        // Re-hashes the stored note version; throws (500 integrity_check_failed) when it no longer matches.
        DocumentService.Preview preview = documents.preview(user, found.id(), proposal.documentId(),
                proposal.sourceVersion());
        if (!preview.note().textSha256().equals(proposal.sourceTextSha256())
                || proposal.spanEnd() > preview.version().charCount()) {
            log.error("Proposal source does not match its note version: proposal={} document={} version={}",
                    proposal.id(), proposal.documentId(), proposal.sourceVersion());
            throw new IllegalStateException("proposal source does not match its note version");
        }
        ProposalReviewStore.Result result = approval != null
                ? store.accept(found.id(), found.careUnitId(), proposal.id(), approval, user.id())
                : store.reject(found.id(), proposal.id(), reason, user.id());
        switch (result.outcome()) {
            case ALREADY_DECIDED -> throw decided(result.proposal());
            case SOURCE_CHANGED -> {
                log.info("Proposal superseded: proposal={} document={} version={} current={}", proposal.id(),
                        proposal.documentId(), proposal.sourceVersion(),
                        result.proposal().review().supersededByVersion());
                throw stale(result.proposal());
            }
            case DECIDED -> {
                log.info("Proposal decided: proposal={} status={} task={} editedFields={}", proposal.id(),
                        result.proposal().status(), result.taskId(),
                        result.proposal().review().editedFields());
                return new Decision(result.proposal(), result.taskId(), result.planRevision());
            }
            default -> throw new IllegalStateException("unknown outcome");
        }
    }

    /** Marks the case's pending proposals whose note has a newer version as superseded. */
    public int supersedeStale(CareBridgeUser user, UUID caseId) {
        DischargeCase found = caseFor(user, caseId);
        if (found.status().isClosed()) {
            throw new CaseConflictException(CaseConflictException.CASE_CLOSED,
                    "Proposals of a closed case cannot be decided.");
        }
        int count = store.supersedeStale(found.id(), user.id());
        log.info("Stale proposals superseded: case={} count={}", found.id(), count);
        return count;
    }

    /**
     * The reviewer's queue: pending proposals of open cases they review, per note version, oldest
     * first. Cases outside their units or care teams never appear (same scope as the case list).
     */
    public List<ProposalReviewStore.QueueEntry> queue(CareBridgeUser user) {
        if (user.role() != Role.REVIEWER) {
            throw new CaseAccessDeniedException(CaseAccessDenial.NO_PERMISSION, REVIEW, user.id());
        }
        return store.queue(authorization.scopeFor(user.id(), REVIEW), QUEUE_LIMIT);
    }

    private DischargeCase caseFor(CareBridgeUser user, UUID caseId) {
        DischargeCase found = cases.findById(caseId).orElseThrow(CaseNotFoundException::new);
        authorization.require(user, found.ref(), REVIEW);
        if (user.role() != Role.REVIEWER) {
            throw new CaseAccessDeniedException(CaseAccessDenial.NO_PERMISSION, REVIEW, found.id());
        }
        return found;
    }

    /** The task an accept creates, with the fields that differ from the proposal. */
    static ProposalReviewStore.Approval approval(DischargeCase found, TaskProposal proposal, Edits edits) {
        Map<String, String> problems = new TreeMap<>();
        TaskKind kind = proposal.kind();
        if (edits.kind() != null) {
            kind = TaskKind.parse(edits.kind()).orElse(null);
            if (kind == null) {
                problems.put("kind", "Choose a task kind.");
            }
        }
        TaskAudience audience = proposal.audience();
        if (edits.audience() != null) {
            audience = TaskAudience.parse(edits.audience()).orElse(null);
            if (audience == null) {
                problems.put("audience", "Choose who carries out the task.");
            }
        }
        String title = edits.title() != null ? CarePlanService.checkTitle(edits.title(), problems) : proposal.title();
        String instructions = edits.instructions() != null
                ? CarePlanService.checkInstructions(edits.instructions(), problems)
                : proposal.instructions();
        LocalDate proposedDue = proposal.dueInDays() == null ? null
                : found.dischargeDate().plusDays(proposal.dueInDays());
        LocalDate dueDate = edits.dueDate() != null ? edits.dueDate() : proposedDue;
        if (dueDate == null) {
            problems.put("dueDate", "The note gave no timing for this task. Choose a due date.");
        } else {
            CarePlanService.checkDueDate(found, dueDate, problems);
        }
        if (!problems.isEmpty()) {
            throw new CaseValidationException(problems);
        }
        List<String> edited = new ArrayList<>();
        if (kind != proposal.kind()) {
            edited.add("kind");
        }
        if (!title.equals(proposal.title())) {
            edited.add("title");
        }
        if (!instructions.equals(proposal.instructions())) {
            edited.add("instructions");
        }
        if (audience != proposal.audience()) {
            edited.add("audience");
        }
        if (!dueDate.equals(proposedDue)) {
            edited.add("dueDate");
        }
        TaskContent task = new TaskContent(kind, title, instructions, audience, dueDate, null, TaskStatus.TODO, null);
        return new ProposalReviewStore.Approval(task, proposedDue, edited);
    }

    private static String checkReason(String raw) {
        String reason = raw == null ? "" : raw.strip().replaceAll("\\s+", " ");
        if (reason.isEmpty()) {
            throw new CaseValidationException(Map.of("reason", "Say why the proposal is rejected."));
        }
        if (reason.length() > MAX_REASON || reason.codePoints().anyMatch(Character::isISOControl)) {
            throw new CaseValidationException(Map.of("reason",
                    "Use at most " + MAX_REASON + " characters on one line."));
        }
        return reason;
    }

    private static CaseConflictException decided(TaskProposal proposal) {
        if (TaskProposal.SUPERSEDED.equals(proposal.status())) {
            return stale(proposal);
        }
        return new CaseConflictException(PROPOSAL_DECIDED,
                "This proposal was already " + proposal.status() + ". Reload the proposals.");
    }

    private static CaseConflictException stale(TaskProposal proposal) {
        return new CaseConflictException(PROPOSAL_STALE, "The note has version "
                + proposal.review().supersededByVersion() + " now, so this proposal from version "
                + proposal.sourceVersion() + " can no longer be decided. Run extraction on the new version.");
    }
}
