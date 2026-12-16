package org.carebridge.api.testsupport;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.carebridge.api.careplan.CarePlan;
import org.carebridge.api.careplan.CarePlanEvent;
import org.carebridge.api.careplan.CarePlanStore;
import org.carebridge.api.careplan.CarePlanTask;
import org.carebridge.api.careplan.PlanPublication;
import org.carebridge.api.careplan.PublishedTask;
import org.carebridge.api.careplan.StaleTaskVersionException;
import org.carebridge.api.careplan.TaskChange;
import org.carebridge.api.careplan.TaskContent;
import org.carebridge.api.careplan.TaskNotFoundException;
import org.carebridge.api.careplan.TaskStatus;
import org.carebridge.api.identity.Account;

/** {@link CarePlanStore} for web-layer tests with the same revision and version rules as {@code JdbcCarePlanStore}. */
public class InMemoryCarePlanStore implements CarePlanStore {

    private final InMemoryIdentityStore identities;
    private final Clock clock;
    private final Map<UUID, CarePlan> plans = new LinkedHashMap<>();
    private final Map<UUID, CarePlanTask> tasks = new LinkedHashMap<>();
    private final List<CarePlanEvent> events = new ArrayList<>();
    private final List<PlanPublication> publications = new ArrayList<>();
    private final java.util.Set<UUID> proposalIds = new java.util.HashSet<>();

    public InMemoryCarePlanStore(InMemoryIdentityStore identities, Clock clock) {
        this.identities = identities;
        this.clock = clock;
    }

    public synchronized void reset() {
        plans.clear();
        tasks.clear();
        events.clear();
        publications.clear();
        proposalIds.clear();
    }

    /**
     * Records an empty publication for the case, for tests that only need a case to be activatable
     * (activation needs a published plan).
     */
    public synchronized PlanPublication publishEmpty(UUID caseId, UUID reviewerId) {
        plans.computeIfAbsent(caseId, id -> new CarePlan(UUID.randomUUID(), id, 0, null, null, List.of()));
        return publish(caseId, reviewerId, plan -> List.of());
    }

    /** Every task of every plan, for the in-memory task report. */
    public synchronized List<CarePlanTask> allTasks() {
        return List.copyOf(tasks.values());
    }

    @Override
    public synchronized CarePlan plan(UUID caseId) {
        CarePlan plan = plans.get(caseId);
        if (plan == null) {
            return CarePlan.empty(caseId);
        }
        List<CarePlanTask> ofPlan = tasks.values().stream()
                .filter(t -> t.caseId().equals(caseId))
                .sorted(Comparator.comparing((CarePlanTask t) -> t.content().dueDate())
                        .thenComparing(CarePlanTask::createdAt))
                .toList();
        return new CarePlan(plan.id(), caseId, plan.revision(), plan.publishedVersion(), plan.publishedRevision(),
                ofPlan);
    }

    @Override
    public synchronized Optional<CarePlanTask> findTask(UUID caseId, UUID taskId) {
        return Optional.ofNullable(tasks.get(taskId)).filter(t -> t.caseId().equals(caseId));
    }

    @Override
    public synchronized CarePlanTask createTask(UUID caseId, UUID careUnitId, TaskContent content, UUID actorId) {
        plans.computeIfAbsent(caseId, id -> new CarePlan(UUID.randomUUID(), id, 0, null, null, List.of()));
        CarePlan plan = advance(caseId);
        Instant now = clock.instant();
        CarePlanTask task = new CarePlanTask(UUID.randomUUID(), plan.id(), caseId, CarePlanTask.MANUAL, content,
                nameOf(content.assigneeId()), 1, actorId, now, now, null);
        tasks.put(task.id(), task);
        event(plan, task.id(), actorId, CarePlanEvent.TASK_CREATED, null, null, List.of(), 1, null, content.sha256());
        return task;
    }

    /** What {@code JdbcProposalReviewStore.accept} writes to the plan: the task and a task_from_proposal event. */
    public synchronized CarePlanTask createFromProposal(UUID caseId, UUID proposalId, TaskContent content,
            List<String> editedFields, UUID actorId) {
        plans.computeIfAbsent(caseId, id -> new CarePlan(UUID.randomUUID(), id, 0, null, null, List.of()));
        if (proposalIds.contains(proposalId)) {
            throw new IllegalStateException("care_plan_tasks_proposal_key");
        }
        proposalIds.add(proposalId);
        CarePlan plan = advance(caseId);
        Instant now = clock.instant();
        CarePlanTask task = new CarePlanTask(UUID.randomUUID(), plan.id(), caseId, CarePlanTask.PROPOSAL, content,
                nameOf(content.assigneeId()), 1, actorId, now, now, null);
        tasks.put(task.id(), task);
        event(plan, task.id(), actorId, CarePlanEvent.TASK_FROM_PROPOSAL, null, null, editedFields, 1, null,
                content.sha256());
        return task;
    }

    public synchronized int revision(UUID caseId) {
        return plans.get(caseId).revision();
    }

    @Override
    public synchronized CarePlanTask updateTask(UUID caseId, UUID taskId, int expectedVersion, TaskChange change,
            UUID actorId) {
        CarePlanTask current = findTask(caseId, taskId).orElseThrow(TaskNotFoundException::new);
        if (current.version() != expectedVersion) {
            throw new StaleTaskVersionException(current.version());
        }
        if (current.content().status().isFinal()) {
            throw new IllegalStateException("a finished task cannot change (V6 trigger)");
        }
        CarePlan plan = advance(caseId);
        Instant now = clock.instant();
        TaskContent next = change.next();
        CarePlanTask updated = new CarePlanTask(taskId, current.planId(), caseId, current.origin(), next,
                nameOf(next.assigneeId()), expectedVersion + 1, current.createdBy(), current.createdAt(), now,
                next.status() == TaskStatus.DONE ? now : null);
        tasks.put(taskId, updated);
        TaskStatus from = current.content().status();
        boolean moved = from != next.status();
        event(plan, taskId, actorId, change.eventType(), moved ? from : null, moved ? next.status() : null,
                change.changedFields(), expectedVersion + 1, current.content().sha256(), next.sha256());
        return updated;
    }

    @Override
    public synchronized PlanPublication publish(UUID caseId, UUID reviewerId,
            Function<CarePlan, List<PublishedTask>> prepare) {
        CarePlan current = plan(caseId);
        List<PublishedTask> snapshot = prepare.apply(current);
        int version = current.publishedVersion() == null ? 1 : current.publishedVersion() + 1;
        PlanPublication publication = new PlanPublication(current.id(), version, current.revision(), reviewerId,
                nameOf(reviewerId), snapshot, PlanPublication.snapshotSha256(snapshot), clock.instant());
        publications.add(publication);
        CarePlan stored = plans.get(caseId);
        plans.put(caseId, new CarePlan(stored.id(), caseId, stored.revision(), version, stored.revision(), List.of()));
        event(plans.get(caseId), null, reviewerId, CarePlanEvent.PLAN_PUBLISHED, null, null, List.of(), null, null,
                publication.snapshotSha256());
        return publication;
    }

    @Override
    public synchronized List<PlanPublication> publications(UUID caseId) {
        CarePlan plan = plans.get(caseId);
        return plan == null ? List.of() : publications.stream()
                .filter(p -> p.planId().equals(plan.id()))
                .sorted(Comparator.comparingInt(PlanPublication::version).reversed())
                .toList();
    }

    @Override
    public synchronized Optional<PlanPublication> publication(UUID caseId, int version) {
        return publications(caseId).stream().filter(p -> p.version() == version).findFirst();
    }

    @Override
    public synchronized List<CarePlanEvent> events(UUID caseId) {
        CarePlan plan = plans.get(caseId);
        return plan == null ? List.of() : events.stream().filter(e -> e.planId().equals(plan.id())).toList();
    }

    private CarePlan advance(UUID caseId) {
        CarePlan plan = plans.get(caseId);
        CarePlan next = new CarePlan(plan.id(), caseId, plan.revision() + 1, plan.publishedVersion(),
                plan.publishedRevision(), List.of());
        plans.put(caseId, next);
        return next;
    }

    private String nameOf(UUID accountId) {
        return accountId == null ? null : identities.findById(accountId).map(Account::displayName).orElse(null);
    }

    private void event(CarePlan plan, UUID taskId, UUID actorId, String type, TaskStatus from, TaskStatus to,
            List<String> fields, Integer taskVersion, String before, String after) {
        events.add(new CarePlanEvent(events.size() + 1L, plan.id(), taskId, actorId, nameOf(actorId), type, from, to,
                fields, taskVersion, plan.revision(), before, after, clock.instant()));
    }
}
