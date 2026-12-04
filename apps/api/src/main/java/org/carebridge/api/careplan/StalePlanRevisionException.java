package org.carebridge.api.careplan;

/**
 * The plan changed after the reviewer loaded it, so the revision they approved is not the one that
 * would be published. Mapped to 409 {@code stale_plan_revision}.
 */
public class StalePlanRevisionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int currentRevision;

    public StalePlanRevisionException(int currentRevision) {
        super("plan revision is stale");
        this.currentRevision = currentRevision;
    }

    public int currentRevision() {
        return currentRevision;
    }
}
