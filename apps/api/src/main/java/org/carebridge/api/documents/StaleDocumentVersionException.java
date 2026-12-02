package org.carebridge.api.documents;

/** If-Match named an older document version than the current one. Mapped to 412. */
public class StaleDocumentVersionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int currentVersion;

    public StaleDocumentVersionException(int currentVersion) {
        super("stale document version");
        this.currentVersion = currentVersion;
    }

    public int currentVersion() {
        return currentVersion;
    }
}
