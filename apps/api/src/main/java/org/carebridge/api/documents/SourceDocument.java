package org.carebridge.api.documents;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** A document attached to a case, with its current version. */
public record SourceDocument(
        UUID id,
        UUID caseId,
        UUID careUnitId,
        DocumentKind kind,
        String title,
        int currentVersion,
        UUID createdBy,
        Instant createdAt,
        Instant updatedAt,
        DocumentVersion current) {

    public SourceDocument {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(caseId, "caseId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(current, "current");
    }
}
