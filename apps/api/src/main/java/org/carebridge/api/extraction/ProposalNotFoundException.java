package org.carebridge.api.extraction;

/** No such proposal on this case. Mapped to 404 {@code not_found}. */
public class ProposalNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ProposalNotFoundException() {
        super("proposal not found");
    }
}
