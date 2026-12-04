package org.carebridge.api.careplan;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Persistence for care plans. Every write runs in one transaction that also advances the plan's
 * revision and appends a {@link CarePlanEvent} with before/after content hashes. Task writes are
 * conditional on the version the caller saw ({@link StaleTaskVersionException} otherwise).
 */
public interface CarePlanStore {

    /** The plan with its tasks (by due date, then creation), or {@link CarePlan#empty} when none exists. */
    CarePlan plan(UUID caseId);

    Optional<CarePlanTask> findTask(UUID caseId, UUID taskId);

    /** Creates the plan on first use, then the task; returns it with its plan's new revision. */
    CarePlanTask createTask(UUID caseId, UUID careUnitId, TaskContent content, UUID actorId);

    /** Applies {@code change} if the task is still at {@code expectedVersion}. */
    CarePlanTask updateTask(UUID caseId, UUID taskId, int expectedVersion, TaskChange change, UUID actorId);

    /**
     * Publishes the plan in one transaction: locks the plan row (task writes wait, so the plan
     * cannot change underneath), hands the locked plan to {@code prepare} (which applies the
     * publication rules and returns the snapshot or throws), stores the approval, advances
     * {@code published_version} and appends a {@code plan_published} event.
     */
    PlanPublication publish(UUID caseId, UUID reviewerId, Function<CarePlan, List<PublishedTask>> prepare);

    /** Publications of the case's plan, newest first. */
    List<PlanPublication> publications(UUID caseId);

    Optional<PlanPublication> publication(UUID caseId, int version);

    /** The plan's audit trail, oldest first; empty when the case has no plan. */
    List<CarePlanEvent> events(UUID caseId);
}
