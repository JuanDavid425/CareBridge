package org.carebridge.api.careplan;

/** No publication with that version on the case's plan. Mapped to 404 {@code not_found}. */
public class PublicationNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public PublicationNotFoundException() {
        super("publication not found");
    }
}
