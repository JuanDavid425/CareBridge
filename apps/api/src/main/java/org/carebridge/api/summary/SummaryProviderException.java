package org.carebridge.api.summary;

/** The summary model could not be used. Never carries plan or snippet text. */
public class SummaryProviderException extends RuntimeException {

    public static final String MODEL_UNAVAILABLE = "model_unavailable";

    private static final long serialVersionUID = 1L;

    private final String code;

    public SummaryProviderException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
