package org.carebridge.api.careplan;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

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

    /** The plan's audit trail, oldest first; empty when the case has no plan. */
    List<CarePlanEvent> events(UUID caseId);
}
