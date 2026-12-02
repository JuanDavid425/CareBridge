package org.carebridge.api.documents;

/**
 * Stored content no longer matches the hashes recorded at upload, or is missing. Mapped to 500
 * with a stable code; the message names ids and hashes only, never content.
 */
public class DocumentIntegrityException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public DocumentIntegrityException(String message) {
        super(message);
    }
}
