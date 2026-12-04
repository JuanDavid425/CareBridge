package org.carebridge.api.careplan;

import java.util.List;
import java.util.UUID;

/**
 * The care plan of one case. A case without tasks has no stored plan yet; it is shown as an empty
 * plan at revision 0.
 *
 * @param revision         moves forward on every task change; a publication names the revision it approves
 * @param publishedVersion  the latest publication, null while the plan has never been published
 * @param publishedRevision the plan revision that publication approved, null while never published
 */
public record CarePlan(UUID id, UUID caseId, int revision, Integer publishedVersion, Integer publishedRevision,
        List<CarePlanTask> tasks) {

    public CarePlan {
        tasks = List.copyOf(tasks);
    }

    /** Whether the latest publication approved exactly the current revision. */
    public boolean publishedIsCurrent() {
        return publishedRevision != null && publishedRevision == revision;
    }

    public static CarePlan empty(UUID caseId) {
        return new CarePlan(null, caseId, 0, null, null, List.of());
    }
}
