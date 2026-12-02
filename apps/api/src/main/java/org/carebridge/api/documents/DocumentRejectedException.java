package org.carebridge.api.documents;

/**
 * An upload that cannot be accepted. The code is stable for clients; the message is for people and
 * never repeats file content.
 */
public class DocumentRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public static final String EMPTY_FILE = "empty_file";
    public static final String FILE_TOO_LARGE = "file_too_large";
    public static final String UNSUPPORTED_TYPE = "unsupported_type";
    public static final String INVALID_FILE_NAME = "invalid_file_name";
    public static final String NOT_UTF8 = "not_utf8";
    public static final String BINARY_CONTENT = "binary_content";
    public static final String TOO_MANY_LINES = "too_many_lines";
    public static final String LINE_TOO_LONG = "line_too_long";
    public static final String MISSING_SYNTHETIC_MARKER = "missing_synthetic_marker";
    public static final String UNCHANGED_CONTENT = "unchanged_content";

    private final String code;

    public DocumentRejectedException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
