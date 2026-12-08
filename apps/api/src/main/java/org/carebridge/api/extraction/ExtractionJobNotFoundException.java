package org.carebridge.api.extraction;

/** No such extraction job on this case. Mapped to 404 {@code not_found}. */
public class ExtractionJobNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ExtractionJobNotFoundException() {
        super("extraction job not found");
    }
}
