package org.carebridge.api.careplan;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;
import org.carebridge.api.assignment.CaseAuthorizationService;
import org.carebridge.api.cases.CaseConflictException;
import org.carebridge.api.cases.CaseETags;
import org.carebridge.api.cases.CaseMember;
import org.carebridge.api.cases.CaseNotFoundException;
import org.carebridge.api.cases.CaseService;
import org.carebridge.api.cases.CaseStatus;
import org.carebridge.api.cases.CaseStore;
import org.carebridge.api.cases.CaseValidationException;
import org.carebridge.api.cases.DischargeCase;
import org.carebridge.api.identity.Role;
import org.carebridge.api.security.CareBridgeUser;
import org.springframework.stereotype.Service;

/**
 * Manual care-plan tasks: create, edit, assign and move through {@link TaskStatus}.
 *
 * <p>Access is checked on the case first, so someone outside the care team gets the shared 403
 * whatever task id they send. Coordinators write plans ({@code task.edit}, {@code task.assign});
 * reviewers read them and approve publications. While a case is in review its plan is frozen, so
 * the reviewer decides on the plan they were sent; closed cases refuse every write.
 */
@Service
public class CarePlanService {

    public static final String READ = CaseService.READ;
    public static final String EDIT = "task.edit";
    public static final String ASSIGN = "task.assign";
    public static final String HISTORY = CaseService.HISTORY;

    public static final String TASK_CLOSED = "task_closed";
    public static final String PLAN_IN_REVIEW = "plan_in_review";

    static final int MAX_TITLE = 120;
    static final int MAX_INSTRUCTIONS = 1000;
    static final int MAX_REASON = 500;
    /** Tasks fall between discharge and this many days after it (mirrors the follow-up window). */
    static final int DUE_WINDOW_DAYS = 90;

    private final CaseStore cases;
    private final CarePlanStore plans;
    private final CaseAuthorizationService authorization;

    public CarePlanService(CaseStore cases, CarePlanStore plans, CaseAuthorizationService authorization) {
        this.cases = cases;
        this.plans = plans;
        this.authorization = authorization;
    }

    public record NewTaskCommand(String kind, String title, String instructions, String audience,
            LocalDate dueDate, UUID assigneeId) {
    }

    /** Null fields keep their current value. */
    public record EditTaskCommand(String kind, String title, String instructions, String audience,
            LocalDate dueDate) {
    }

    public CarePlan plan(CareBridgeUser user, UUID caseId) {
        DischargeCase found = caseFor(user, caseId, READ);
        return plans.plan(found.id());
    }

    public CarePlanTask task(CareBridgeUser user, UUID caseId, UUID taskId) {
        DischargeCase found = caseFor(user, caseId, READ);
        return plans.findTask(found.id(), taskId).orElseThrow(TaskNotFoundException::new);
    }

    public List<CarePlanEvent> history(CareBridgeUser user, UUID caseId) {
        DischargeCase found = caseFor(user, caseId, READ);
        authorization.require(user, found.ref(), HISTORY);
        return plans.events(found.id());
    }

    public CarePlanTask create(CareBridgeUser user, UUID caseId, NewTaskCommand command) {
        DischargeCase found = caseFor(user, caseId, EDIT);
        if (command.assigneeId() != null) {
            authorization.require(user, found.ref(), ASSIGN);
        }
        requireWritable(found);
        Map<String, String> problems = new TreeMap<>();
        TaskKind kind = TaskKind.parse(command.kind()).orElse(null);
        if (kind == null) {
            problems.put("kind", "Choose a task kind.");
        }
        TaskAudience audience = TaskAudience.parse(command.audience()).orElse(null);
        if (audience == null) {
            problems.put("audience", "Choose who carries out the task.");
        }
        String title = checkTitle(command.title(), problems);
        String instructions = checkInstructions(command.instructions(), problems);
        checkDueDate(found, command.dueDate(), problems);
        if (command.assigneeId() != null) {
            checkAssignee(found, command.assigneeId(), problems);
        }
        if (!problems.isEmpty()) {
            throw new CaseValidationException(problems);
        }
        TaskContent content = new TaskContent(kind, title, instructions, audience, command.dueDate(),
                command.assigneeId(), TaskStatus.TODO, null);
        return plans.createTask(found.id(), found.careUnitId(), content, user.id());
    }

    public CarePlanTask update(CareBridgeUser user, UUID caseId, UUID taskId, String ifMatch,
            EditTaskCommand command) {
        DischargeCase found = caseFor(user, caseId, EDIT);
        CarePlanTask current = plans.findTask(found.id(), taskId).orElseThrow(TaskNotFoundException::new);
        int expected = CaseETags.require(ifMatch);
        requireWritable(found);
        TaskContent before = current.content();
        Map<String, String> problems = new TreeMap<>();
        TaskKind kind = before.kind();
        if (command.kind() != null) {
            kind = TaskKind.parse(command.kind()).orElse(null);
            if (kind == null) {
                problems.put("kind", "Choose a task kind.");
            }
        }
        TaskAudience audience = before.audience();
        if (command.audience() != null) {
            audience = TaskAudience.parse(command.audience()).orElse(null);
            if (audience == null) {
                problems.put("audience", "Choose who carries out the task.");
            }
        }
        String title = command.title() != null ? checkTitle(command.title(), problems) : before.title();
        String instructions = command.instructions() != null
                ? checkInstructions(command.instructions(), problems)
                : before.instructions();
        LocalDate dueDate = command.dueDate() != null ? command.dueDate() : before.dueDate();
        if (command.dueDate() != null && !command.dueDate().equals(before.dueDate())) {
            checkDueDate(found, dueDate, problems);
        }
        if (!problems.isEmpty()) {
            throw new CaseValidationException(problems);
        }
        requireCurrent(current, expected);
        requireOpenTask(current);
        TaskContent next = before.withFields(kind, title, instructions, audience, dueDate);
        List<String> changed = next.changedFrom(before);
        if (changed.isEmpty()) {
            return current;
        }
        return plans.updateTask(found.id(), taskId, expected,
                new TaskChange(next, CarePlanEvent.TASK_UPDATED, changed), user.id());
    }

    /** Assigns the task to a staff member of the case's unit, or clears the assignee with null. */
    public CarePlanTask assign(CareBridgeUser user, UUID caseId, UUID taskId, String ifMatch, UUID assigneeId) {
        DischargeCase found = caseFor(user, caseId, ASSIGN);
        CarePlanTask current = plans.findTask(found.id(), taskId).orElseThrow(TaskNotFoundException::new);
        int expected = CaseETags.require(ifMatch);
        requireWritable(found);
        if (assigneeId != null) {
            Map<String, String> problems = new TreeMap<>();
            checkAssignee(found, assigneeId, problems);
            if (!problems.isEmpty()) {
                throw new CaseValidationException(problems);
            }
        }
        requireCurrent(current, expected);
        requireOpenTask(current);
        TaskContent next = current.content().withAssignee(assigneeId);
        List<String> changed = next.changedFrom(current.content());
        if (changed.isEmpty()) {
            return current;
        }
        return plans.updateTask(found.id(), taskId, expected,
                new TaskChange(next, CarePlanEvent.TASK_ASSIGNED, changed), user.id());
    }

    public CarePlanTask changeStatus(CareBridgeUser user, UUID caseId, UUID taskId, String ifMatch,
            String targetCode, String rawReason) {
        DischargeCase found = caseFor(user, caseId, EDIT);
        CarePlanTask current = plans.findTask(found.id(), taskId).orElseThrow(TaskNotFoundException::new);
        int expected = CaseETags.require(ifMatch);
        TaskStatus target = TaskStatus.parse(targetCode)
                .orElseThrow(() -> new CaseValidationException(Map.of("status", "Choose a task status.")));
        requireWritable(found);
        // A stale screen gets the reload prompt before being told the move is impossible.
        requireCurrent(current, expected);
        TaskStatus from = current.content().status();
        if (!from.canMoveTo(target)) {
            throw new CaseConflictException(CaseConflictException.INVALID_TRANSITION,
                    "A task in " + from.code() + " cannot move to " + target.code() + ".");
        }
        String reason = null;
        if (target == TaskStatus.CANCELLED) {
            reason = rawReason == null ? "" : rawReason.strip().replaceAll("\\s+", " ");
            if (reason.isEmpty()) {
                throw new CaseValidationException(Map.of("reason", "Say why the task is cancelled."));
            }
            if (reason.length() > MAX_REASON || reason.codePoints().anyMatch(Character::isISOControl)) {
                throw new CaseValidationException(Map.of("reason",
                        "Use at most " + MAX_REASON + " characters on one line."));
            }
        }
        TaskContent next = current.content().withStatus(target, reason);
        return plans.updateTask(found.id(), taskId, expected,
                new TaskChange(next, CarePlanEvent.TASK_STATUS_CHANGED, next.changedFrom(current.content())),
                user.id());
    }

    /** Staff who may be assigned tasks on the case: active coordinators and reviewers of its unit. */
    public List<CaseMember> assignableMembers(CareBridgeUser user, UUID caseId) {
        DischargeCase found = caseFor(user, caseId, ASSIGN);
        return assignable(found);
    }

    // ---- hints for the UI; the server checks again on submit ------------------------------------

    public boolean canEdit(CareBridgeUser user, DischargeCase found) {
        return isWritable(found) && authorization.check(user.id(), found.ref(), EDIT).isEmpty();
    }

    public boolean canAssign(CareBridgeUser user, DischargeCase found) {
        return isWritable(found) && authorization.check(user.id(), found.ref(), ASSIGN).isEmpty();
    }

    public DischargeCase caseFor(CareBridgeUser user, UUID caseId, String permission) {
        DischargeCase found = cases.findById(caseId).orElseThrow(CaseNotFoundException::new);
        authorization.require(user, found.ref(), permission);
        return found;
    }

    // ---- rules -----------------------------------------------------------------------------------

    private static boolean isWritable(DischargeCase found) {
        return found.status() != CaseStatus.CLOSED && found.status() != CaseStatus.REVIEW;
    }

    private static void requireWritable(DischargeCase found) {
        if (found.status() == CaseStatus.CLOSED) {
            throw new CaseConflictException(CaseConflictException.CASE_CLOSED,
                    "The care plan of a closed case cannot change.");
        }
        if (found.status() == CaseStatus.REVIEW) {
            throw new CaseConflictException(PLAN_IN_REVIEW,
                    "The care plan is with a reviewer. It can change again once they request changes.");
        }
    }

    private static void requireCurrent(CarePlanTask current, int expected) {
        if (expected != current.version()) {
            throw new StaleTaskVersionException(current.version());
        }
    }

    private static void requireOpenTask(CarePlanTask current) {
        if (current.content().status().isFinal()) {
            throw new CaseConflictException(TASK_CLOSED,
                    "A " + current.content().status().code() + " task cannot be changed.");
        }
    }

    private static String checkTitle(String raw, Map<String, String> problems) {
        String title = raw == null ? "" : raw.strip().replaceAll("\\s+", " ");
        if (title.isEmpty()) {
            problems.put("title", "Enter a short title.");
        } else if (title.length() > MAX_TITLE) {
            problems.put("title", "Use at most " + MAX_TITLE + " characters.");
        } else if (title.codePoints().anyMatch(Character::isISOControl)) {
            problems.put("title", "Remove control characters from the title.");
        }
        return title;
    }

    /** Line breaks are kept (normalized to \n); other control characters are refused. */
    private static String checkInstructions(String raw, Map<String, String> problems) {
        String text = raw == null ? "" : raw.replace("\r\n", "\n").replace('\r', '\n').strip();
        if (text.length() > MAX_INSTRUCTIONS) {
            problems.put("instructions", "Use at most " + MAX_INSTRUCTIONS + " characters.");
        } else if (text.codePoints().anyMatch(c -> c != '\n' && Character.isISOControl(c))) {
            problems.put("instructions", "Remove control characters from the instructions.");
        }
        return text;
    }

    private static void checkDueDate(DischargeCase found, LocalDate dueDate, Map<String, String> problems) {
        if (dueDate == null) {
            problems.put("dueDate", "Enter a due date.");
        } else if (dueDate.isBefore(found.dischargeDate())) {
            problems.put("dueDate", "A task cannot be due before discharge.");
        } else if (dueDate.isAfter(found.dischargeDate().plusDays(DUE_WINDOW_DAYS))) {
            problems.put("dueDate", "Use a date within " + DUE_WINDOW_DAYS + " days of discharge.");
        }
    }

    private void checkAssignee(DischargeCase found, UUID assigneeId, Map<String, String> problems) {
        if (assignable(found).stream().noneMatch(m -> m.userId().equals(assigneeId))) {
            problems.put("assigneeId", "Choose an active staff member of this care unit.");
        }
    }

    private List<CaseMember> assignable(DischargeCase found) {
        return Stream.concat(cases.activeMembers(found.careUnitId(), Role.COORDINATOR).stream(),
                        cases.activeMembers(found.careUnitId(), Role.REVIEWER).stream())
                .sorted(Comparator.comparing(CaseMember::displayName).thenComparing(CaseMember::userId))
                .toList();
    }
}
