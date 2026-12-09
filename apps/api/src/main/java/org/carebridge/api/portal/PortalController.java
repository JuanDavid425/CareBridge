package org.carebridge.api.portal;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.carebridge.api.careplan.PlanPublication;
import org.carebridge.api.careplan.PublishedTask;
import org.carebridge.api.cases.CaseMember;
import org.carebridge.api.cases.DischargeCase;
import org.carebridge.api.identity.Role;
import org.carebridge.api.security.CareBridgeUser;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Patient demo portal: approved tasks for the signed-in patient or caregiver account. Responses
 * carry no staff-only fields (case summary, source documents, proposals, account ids) and are not
 * cached.
 */
@RestController
@RequestMapping("/api/v1/patient-portal/me")
@Tag(name = "Patient portal", description = "Published care-plan tasks for linked demo portal accounts")
public class PortalController {

    static final String NOTICE = "Demo only: synthetic data, not medical advice. "
            + "These steps were approved by a reviewer for a fictional patient.";

    private final PortalService portal;

    public PortalController(PortalService portal) {
        this.portal = portal;
    }

    public record PersonView(String displayName) {
    }

    public record PortalTaskView(
            UUID id,
            String kind,
            String title,
            String instructions,
            @Schema(allowableValues = {"patient", "caregiver", "care_team"}) String audience,
            LocalDate dueDate,
            @Schema(description = "Status when the plan was approved",
                    allowableValues = {"todo", "in_progress", "done"}) String status,
            @Schema(description = "Care-team member responsible; null when none") PersonView assignee) {

        static PortalTaskView of(PublishedTask task) {
            return new PortalTaskView(task.taskId(), task.kind(), task.title(), task.instructions(),
                    task.audience(), task.dueDate(), task.status(),
                    task.assigneeName() == null ? null : new PersonView(task.assigneeName()));
        }
    }

    public record PublishedPlanView(
            @Schema(description = "Publication number; the portal always shows the latest") int version,
            Instant approvedAt,
            String snapshotSha256,
            int taskCount) {

        static PublishedPlanView of(PlanPublication publication) {
            return new PublishedPlanView(publication.version(), publication.approvedAt(),
                    publication.snapshotSha256(), publication.tasks().size());
        }
    }

    public record PortalCaseView(
            UUID caseId,
            String reference,
            @Schema(allowableValues = {"open", "planning", "review", "active", "closed"}) String status,
            LocalDate dischargeDate,
            LocalDate followUpDue,
            @Schema(description = "Care unit to contact") String careUnitName,
            @Schema(description = "Assigned coordinator; null when none") PersonView coordinator,
            @Schema(description = "Null until a reviewer publishes the plan") PublishedPlanView plan,
            @Schema(description = "Tasks of the latest publication, by due date; empty while unpublished")
            List<PortalTaskView> tasks) {

        static PortalCaseView of(PortalService.PortalCase linked) {
            DischargeCase c = linked.dischargeCase();
            PersonView coordinator = c.careTeam().stream()
                    .filter(member -> member.role() == Role.COORDINATOR)
                    .map(CaseMember::displayName)
                    .sorted(Comparator.naturalOrder())
                    .findFirst()
                    .map(PersonView::new)
                    .orElse(null);
            return new PortalCaseView(c.id(), c.reference(), c.status().code(), c.dischargeDate(),
                    c.followUpDue(), c.careUnitName(), coordinator,
                    linked.publication().map(PublishedPlanView::of).orElse(null),
                    linked.tasks().stream().map(PortalTaskView::of).toList());
        }
    }

    public record PortalTasksView(
            @Schema(allowableValues = {"patient", "caregiver"}) String role,
            @Schema(description = "Show this beside the tasks") String notice,
            List<PortalCaseView> cases) {
    }

    @GetMapping("/tasks")
    @Operation(summary = "Approved tasks of the cases linked to the signed-in portal account",
            description = "Only the latest published plan of each linked case; staff accounts get 403.")
    public ResponseEntity<PortalTasksView> tasks(@AuthenticationPrincipal CareBridgeUser user) {
        List<PortalCaseView> cases = portal.myCases(user).stream().map(PortalCaseView::of).toList();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new PortalTasksView(user.role().code(), NOTICE, cases));
    }
}
