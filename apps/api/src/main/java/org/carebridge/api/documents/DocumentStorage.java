package org.carebridge.api.documents;

import java.util.Optional;

/**
 * Port for document bytes. Objects are content-addressed: the key is the lower-case hex SHA-256 of
 * the bytes, so storing the same note twice keeps one object and a key can never point at
 * different content. Implementations only ever see keys that {@link ContentHashes#isSha256} accepts.
 *
 * <p>The database row is written after the object; an upload that fails in between leaves an
 * unreferenced object behind, which is harmless and found through
 * {@code source_document_versions_storage_key_idx}. Callers verify the hash of what {@link #get}
 * returns ({@link DocumentService}), so a backend that corrupts data is detected on read.
 */
public interface DocumentStorage {

    /** Stores {@code bytes} and returns their key. Idempotent. */
    String put(byte[] bytes);

    /** The bytes stored under {@code key}, if any. */
    Optional<byte[]> get(String key);
}
