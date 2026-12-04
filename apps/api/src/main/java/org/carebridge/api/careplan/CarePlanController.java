package org.carebridge.api.careplan;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.carebridge.api.cases.CaseETags;
import org.carebridge.api.cases.CaseMember;
import org.carebridge.api.cases.DischargeCase;
import org.carebridge.api.security.CareBridgeUser;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The care plan of a case and its manual tasks. Task responses carry the task version as an ETag
 * ({@code "v2"}); edits, assignments and status moves need it back in If-Match. Every write moves
 * the plan to its next {@code revision}.
 */
@RestController
@RequestMapping("/api/v1/cases/{caseId}/plan")
@Tag(name = "Care plans", description = "Manual care-plan tasks, assignment and task status")
public class CarePlanController {

    private final CarePlanService plans;

    public CarePlanController(CarePlanService plans) {
        this.plans = plans;
    }

    // ---- views -------------------------------------------------------------------------------

    public record AssigneeView(UUID id, String displayName) {
    }

    public record TaskView(
            UUID id,
            @Schema(allowableValues = {"manual", "proposal"}) String origin,
            @Schema(allowableValues = {"follow_up_appointment", "medication_review", "education", "home_care",
                    "equipment", "other"}) String kind,
            String title,
            String instructions,
            @Schema(allowableValues = {"patient", "caregiver", "care_team"}) String audience,
            LocalDate dueDate,
            @Schema(allowableValues = {"todo", "in_progress", "done", "cancelled"}) String status,
            String statusReason,
            AssigneeView assignee,
            @Schema(description = "Also sent as the ETag header, e.g. \"v2\"") int version,
            @Schema(description = "Statuses this caller may move the task to now") List<String> allowedStatuses,
            boolean canEdit,
            boolean canAssign,
            Instant createdAt,
            Instant updatedAt,
            Instant completedAt) {
    }

    public record PlanView(
            UUID caseId,
            @Schema(description = "Moves forward on every task change; 0 before the first task") int revision,
            @Schema(description = "Latest publication; null while never published") Integer publishedVersion,
            @Schema(description = "Plan revision the latest publication approved") Integer publishedRevision,
            @Schema(allowableValues = {"never_published", "published", "changed_since_publication"},
                    description = "Whether patients see this revision") String publishStatus,
            boolean canEdit,
            boolean canAssign,
            @Schema(description = "The caller is a reviewer who could publish this revision now") boolean canPublish,
            List<TaskView> tasks) {
    }

    public record PublishRequest(
            @Schema(description = "The plan revision the reviewer looked at", example = "4") Integer planRevision) {
    }

    public record PublishedTaskView(UUID id, int version, String kind, String title, String instructions,
            String audience, LocalDate dueDate, String status, AssigneeView assignee, String contentSha256) {

        static PublishedTaskView of(PublishedTask t) {
            return new PublishedTaskView(t.taskId(), t.taskVersion(), t.kind(), t.title(), t.instructions(),
                    t.audience(), t.dueDate(), t.status(),
                    t.assigneeId() == null ? null : new AssigneeView(t.assigneeId(), t.assigneeName()),
                    t.contentSha256());
        }
    }

    public record PublicationView(int version, int planRevision, AssigneeView reviewer, int taskCount,
            String snapshotSha256, Instant approvedAt,
            @Schema(description = "Left out of the list; present on a single publication") List<PublishedTaskView> tasks) {

        static PublicationView of(PlanPublication p, boolean withTasks) {
            return new PublicationView(p.version(), p.planRevision(),
                    new AssigneeView(p.reviewerId(), p.reviewerName()), p.tasks().size(), p.snapshotSha256(),
                    p.approvedAt(), withTasks ? p.tasks().stream().map(PublishedTaskView::of).toList() : null);
        }
    }

    public record PlanEventView(long id, String type, UUID taskId, String actor, String fromStatus, String toStatus,
            List<String> changedFields, Integer taskVersion, int planRevision, String beforeSha256,
            String afterSha256, Instant occurredAt) {

        static PlanEventView of(CarePlanEvent e) {
            return new PlanEventView(e.id(), e.type(), e.taskId(), e.actorName(),
                    e.fromStatus() == null ? null : e.fromStatus().code(),
                    e.toStatus() == null ? null : e.toStatus().code(),
                    e.changedFields(), e.taskVersion(), e.planRevision(), e.beforeSha256(), e.afterSha256(),
                    e.occurredAt());
        }
    }

    public record CreateTaskRequest(
            @NotBlank String kind,
            @NotBlank @Size(max = 200) String title,
            @Size(max = 2000) String instructions,
            @NotBlank String audience,
            LocalDate dueDate,
            @Schema(description = "Needs task.assign; an active staff member of the case's unit") UUID assigneeId) {
    }

    @Schema(description = "Fields left out keep their value")
    public record UpdateTaskRequest(String kind, @Size(max = 200) String title, @Size(max = 2000) String instructions,
            String audience, LocalDate dueDate) {
    }

    public record AssignRequest(@Schema(description = "Null clears the assignee") UUID assigneeId) {
    }

    public record TaskStatusRequest(
            @NotBlank @Schema(allowableValues = {"in_progress", "done", "cancelled"}) String status,
            @Size(max = 1000) @Schema(description = "Required when cancelling") String reason) {
    }

    // ---- endpoints ---------------------------------------------------------------------------

    @GetMapping
    @Operation(summary = "The case's care plan with its tasks, by due date")
    public PlanView plan(@PathVariable UUID caseId, @AuthenticationPrincipal CareBridgeUser user) {
        CarePlan plan = plans.plan(user, caseId);
        DischargeCase found = plans.caseFor(user, caseId, CarePlanService.READ);
        boolean canEdit = plans.canEdit(user, found);
        boolean canAssign = plans.canAssign(user, found);
        String publishStatus = plan.publishedVersion() == null ? "never_published"
                : plan.publishedIsCurrent() ? "published" : "changed_since_publication";
        return new PlanView(caseId, plan.revision(), plan.publishedVersion(), plan.publishedRevision(),
                publishStatus, canEdit, canAssign, plans.canPublish(user, found, plan),
                plan.tasks().stream().map(t -> view(t, canEdit, canAssign)).toList());
    }

    @PostMapping("/publish")
    @Operation(summary = "Publish the plan revision the reviewer looked at (plan.publish, reviewers only)")
    public ResponseEntity<PublicationView> publish(@PathVariable UUID caseId, @RequestBody PublishRequest request,
            @AuthenticationPrincipal CareBridgeUser user) {
        PlanPublication published = plans.publish(user, caseId, request.planRevision());
        return ResponseEntity.created(URI.create("/api/v1/cases/" + caseId + "/plan/publications/"
                        + published.version()))
                .body(PublicationView.of(published, true));
    }

    @GetMapping("/publications")
    @Operation(summary = "Publications of the plan, newest first (without their tasks)")
    public List<PublicationView> publications(@PathVariable UUID caseId,
            @AuthenticationPrincipal CareBridgeUser user) {
        return plans.publications(user, caseId).stream().map(p -> PublicationView.of(p, false)).toList();
    }

    @GetMapping("/publications/{version}")
    @Operation(summary = "One publication with the tasks exactly as approved")
    public PublicationView publication(@PathVariable UUID caseId, @PathVariable int version,
            @AuthenticationPrincipal CareBridgeUser user) {
        return PublicationView.of(plans.publication(user, caseId, version), true);
    }

    @PostMapping("/tasks")
    @Operation(summary = "Add a manual task (task.edit; task.assign as well when an assignee is given)")
    public ResponseEntity<TaskView> create(@PathVariable UUID caseId, @Valid @RequestBody CreateTaskRequest request,
            @AuthenticationPrincipal CareBridgeUser user) {
        CarePlanTask created = plans.create(user, caseId, new CarePlanService.NewTaskCommand(request.kind(),
                request.title(), request.instructions(), request.audience(), request.dueDate(), request.assigneeId()));
        return ResponseEntity.created(URI.create("/api/v1/cases/" + caseId + "/plan/tasks/" + created.id()))
                .eTag(CaseETags.of(created.version()))
                .body(view(user, created));
    }

    @GetMapping("/tasks/{taskId}")
    @Operation(summary = "One task")
    public ResponseEntity<TaskView> task(@PathVariable UUID caseId, @PathVariable UUID taskId,
            @AuthenticationPrincipal CareBridgeUser user) {
        CarePlanTask task = plans.task(user, caseId, taskId);
        return ResponseEntity.ok().eTag(CaseETags.of(task.version())).body(view(user, task));
    }

    @PatchMapping("/tasks/{taskId}")
    @Operation(summary = "Edit a task's content; requires If-Match")
    public ResponseEntity<TaskView> update(@PathVariable UUID caseId, @PathVariable UUID taskId,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody UpdateTaskRequest request, @AuthenticationPrincipal CareBridgeUser user) {
        CarePlanTask updated = plans.update(user, caseId, taskId, ifMatch, new CarePlanService.EditTaskCommand(
                request.kind(), request.title(), request.instructions(), request.audience(), request.dueDate()));
        return ResponseEntity.ok().eTag(CaseETags.of(updated.version())).body(view(user, updated));
    }

    @PutMapping("/tasks/{taskId}/assignee")
    @Operation(summary = "Assign or unassign a task (task.assign); requires If-Match")
    public ResponseEntity<TaskView> assign(@PathVariable UUID caseId, @PathVariable UUID taskId,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody AssignRequest request, @AuthenticationPrincipal CareBridgeUser user) {
        CarePlanTask updated = plans.assign(user, caseId, taskId, ifMatch, request.assigneeId());
        return ResponseEntity.ok().eTag(CaseETags.of(updated.version())).body(view(user, updated));
    }

    @PostMapping("/tasks/{taskId}/status")
    @Operation(summary = "Move a task: todo → in_progress → done, or cancel with a reason; requires If-Match")
    public ResponseEntity<TaskView> changeStatus(@PathVariable UUID caseId, @PathVariable UUID taskId,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @Valid @RequestBody TaskStatusRequest request, @AuthenticationPrincipal CareBridgeUser user) {
        CarePlanTask updated = plans.changeStatus(user, caseId, taskId, ifMatch, request.status(), request.reason());
        return ResponseEntity.ok().eTag(CaseETags.of(updated.version())).body(view(user, updated));
    }

    @GetMapping("/events")
    @Operation(summary = "Append-only audit trail of the plan (field names and content hashes, no values)")
    public List<PlanEventView> events(@PathVariable UUID caseId, @AuthenticationPrincipal CareBridgeUser user) {
        return plans.history(user, caseId).stream().map(PlanEventView::of).toList();
    }

    @GetMapping("/assignees")
    @Operation(summary = "Staff who can be assigned tasks on this case (callers with task.assign)")
    public List<AssigneeView> assignees(@PathVariable UUID caseId, @AuthenticationPrincipal CareBridgeUser user) {
        return plans.assignableMembers(user, caseId).stream()
                .map((CaseMember m) -> new AssigneeView(m.userId(), m.displayName()))
                .toList();
    }

    // ---- mapping -----------------------------------------------------------------------------

    private TaskView view(CareBridgeUser user, CarePlanTask task) {
        DischargeCase found = plans.caseFor(user, task.caseId(), CarePlanService.READ);
        return view(task, plans.canEdit(user, found), plans.canAssign(user, found));
    }

    private static TaskView view(CarePlanTask t, boolean canEditPlan, boolean canAssignPlan) {
        TaskContent c = t.content();
        boolean open = !c.status().isFinal();
        return new TaskView(t.id(), t.origin(), c.kind().code(), c.title(), c.instructions(), c.audience().code(),
                c.dueDate(), c.status().code(), c.statusReason(),
                c.assigneeId() == null ? null : new AssigneeView(c.assigneeId(), t.assigneeName()),
                t.version(),
                canEditPlan ? c.status().next().stream().map(TaskStatus::code).toList() : List.of(),
                canEditPlan && open, canAssignPlan && open,
                t.createdAt(), t.updatedAt(), t.completedAt());
    }
}
