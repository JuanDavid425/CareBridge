package org.carebridge.api.extraction;

/** The model could not be used; {@link #code()} is stored on the failed job. Never carries note text. */
public class ExtractionProviderException extends RuntimeException {

    public static final String MODEL_UNAVAILABLE = "model_unavailable";
    public static final String INVALID_OUTPUT = "invalid_output";

    private static final long serialVersionUID = 1L;

    private final String code;

    public ExtractionProviderException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
