package org.carebridge.api.summary;

import java.util.List;

/** The model's summary failed validation; nothing was stored. Mapped to 502 with the refusal codes. */
public class SummaryOutputInvalidException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final List<String> refusals;

    public SummaryOutputInvalidException(List<String> refusals) {
        super("summary output refused");
        this.refusals = List.copyOf(refusals);
    }

    public List<String> refusals() {
        return refusals;
    }
}
