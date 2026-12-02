package org.carebridge.api.documents;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Metadata of source documents and their versions. Versions are append-only; adding one is
 * conditional on the version the caller saw, so two concurrent uploads cannot both become "v2".
 */
public interface DocumentStore {

    /** Documents of a case, oldest first, each with its current version. */
    List<SourceDocument> listForCase(UUID caseId);

    /** The document if it belongs to {@code caseId}. */
    Optional<SourceDocument> find(UUID caseId, UUID documentId);

    /** All versions of a document, newest first. */
    List<DocumentVersion> versions(UUID documentId);

    Optional<DocumentVersion> version(UUID documentId, int version);

    /** Creates the document with {@code first} as version 1. */
    SourceDocument create(UUID caseId, UUID careUnitId, DocumentKind kind, String title, NewVersion first,
            UUID actorId);

    /**
     * Appends version {@code expectedVersion + 1}; throws {@link StaleDocumentVersionException}
     * when the document has moved on.
     */
    SourceDocument addVersion(UUID documentId, int expectedVersion, NewVersion next, UUID actorId);
}
