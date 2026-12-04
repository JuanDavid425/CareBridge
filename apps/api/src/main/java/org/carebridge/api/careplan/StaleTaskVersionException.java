package org.carebridge.api.careplan;

/** The task changed since the caller read it (If-Match mismatch). Mapped to 412 {@code stale_version}. */
public class StaleTaskVersionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int currentVersion;

    public StaleTaskVersionException(int currentVersion) {
        super("task version is stale");
        this.currentVersion = currentVersion;
    }

    public int currentVersion() {
        return currentVersion;
    }
}
