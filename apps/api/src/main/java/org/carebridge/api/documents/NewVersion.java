package org.carebridge.api.documents;

/** Metadata of a version about to be stored; the bytes are already in {@link DocumentStorage}. */
public record NewVersion(String fileName, ExtractedNote note) {
}
