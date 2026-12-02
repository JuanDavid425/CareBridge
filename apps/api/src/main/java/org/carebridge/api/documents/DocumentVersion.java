package org.carebridge.api.documents;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One immutable version of a source document: metadata only, never the text.
 *
 * @param contentSha256 hash of the uploaded bytes; also the storage key
 * @param textSha256    hash of the normalized text that preview offsets refer to
 * @param charCount     Unicode code points in the normalized text
 */
public record DocumentVersion(
        UUID documentId,
        int version,
        String fileName,
        String mediaType,
        int byteSize,
        String contentSha256,
        String textSha256,
        int charCount,
        int lineCount,
        UUID uploadedBy,
        String uploadedByName,
        Instant uploadedAt) {

    public DocumentVersion {
        Objects.requireNonNull(documentId, "documentId");
        Objects.requireNonNull(contentSha256, "contentSha256");
        Objects.requireNonNull(textSha256, "textSha256");
    }

    public String storageKey() {
        return contentSha256;
    }
}
