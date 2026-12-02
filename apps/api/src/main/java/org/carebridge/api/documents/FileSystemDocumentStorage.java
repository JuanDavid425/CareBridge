package org.carebridge.api.documents;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;

/**
 * {@link DocumentStorage} on a local directory, for development and the single-node demo:
 * {@code <root>/ab/abcdef….bin}. Files are written to a temporary file and moved into place
 * atomically, readable by the owner only where the file system supports POSIX permissions.
 */
public class FileSystemDocumentStorage implements DocumentStorage {

    private final Path root;

    public FileSystemDocumentStorage(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    public Path root() {
        return root;
    }

    @Override
    public String put(byte[] bytes) {
        String key = ContentHashes.sha256(bytes);
        Path target = pathFor(key);
        if (Files.exists(target)) {
            return key;
        }
        try {
            Files.createDirectories(target.getParent());
            Path temp = Files.createTempFile(target.getParent(), ".upload-", ".tmp");
            try {
                restrict(temp);
                Files.write(temp, bytes);
                try {
                    Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temp, target);
                }
            } catch (FileAlreadyExistsException e) {
                // A concurrent upload of the same content won; the object is identical.
            } finally {
                Files.deleteIfExists(temp);
            }
            return key;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not store document object " + key, e);
        }
    }

    @Override
    public Optional<byte[]> get(String key) {
        Path path = pathFor(key);
        try {
            return Files.exists(path) ? Optional.of(Files.readAllBytes(path)) : Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read document object " + key, e);
        }
    }

    private Path pathFor(String key) {
        if (!ContentHashes.isSha256(key)) {
            throw new IllegalArgumentException("Not a content key");
        }
        return root.resolve(key.substring(0, 2)).resolve(key + ".bin");
    }

    private static void restrict(Path file) throws IOException {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException e) {
            // Not a POSIX file system; rely on the directory's permissions.
        }
    }
}
