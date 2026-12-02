package org.carebridge.api.documents;

/** No such document on this case (or no such version of it). Mapped to 404. */
public class DocumentNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public DocumentNotFoundException() {
        super("document not found");
    }
}
