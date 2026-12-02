package org.carebridge.api.documents;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** {@link DocumentStorage} in memory, for tests. {@link #corrupt} simulates a damaged backend. */
public class InMemoryDocumentStorage implements DocumentStorage {

    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();

    @Override
    public String put(byte[] bytes) {
        String key = ContentHashes.sha256(bytes);
        objects.putIfAbsent(key, bytes.clone());
        return key;
    }

    @Override
    public Optional<byte[]> get(String key) {
        return Optional.ofNullable(objects.get(key)).map(byte[]::clone);
    }

    public int size() {
        return objects.size();
    }

    public void clear() {
        objects.clear();
    }

    /** Replaces the bytes under {@code key} without changing the key. */
    public void corrupt(String key, byte[] bytes) {
        objects.put(key, bytes.clone());
    }

    public void remove(String key) {
        objects.remove(key);
    }
}
