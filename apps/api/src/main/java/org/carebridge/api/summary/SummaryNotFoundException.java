package org.carebridge.api.summary;

/** No summary with that id on the case. Mapped to 404. */
public class SummaryNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public SummaryNotFoundException() {
        super("summary not found");
    }
}
