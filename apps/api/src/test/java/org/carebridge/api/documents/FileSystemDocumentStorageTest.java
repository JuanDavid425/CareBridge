package org.carebridge.api.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileSystemDocumentStorageTest {

    @TempDir
    Path root;

    @Test
    void storesContentUnderItsHashAndReadsItBack() throws Exception {
        FileSystemDocumentStorage storage = new FileSystemDocumentStorage(root);
        byte[] bytes = "SYNTHETIC note".getBytes(StandardCharsets.UTF_8);

        String key = storage.put(bytes);

        assertThat(key).isEqualTo(ContentHashes.sha256(bytes));
        assertThat(storage.get(key)).hasValue(bytes);
        Path file = root.resolve(key.substring(0, 2)).resolve(key + ".bin");
        assertThat(file).exists();
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file))).isEqualTo("rw-------");
    }

    @Test
    void storingTheSameContentTwiceKeepsOneObjectAndNoTemporaryFiles() throws Exception {
        FileSystemDocumentStorage storage = new FileSystemDocumentStorage(root);
        byte[] bytes = "SYNTHETIC note".getBytes(StandardCharsets.UTF_8);

        assertThat(storage.put(bytes)).isEqualTo(storage.put(bytes.clone()));

        try (Stream<Path> files = Files.walk(root)) {
            List<Path> regular = files.filter(Files::isRegularFile).toList();
            assertThat(regular).hasSize(1);
        }
    }

    @Test
    void unknownKeysAreEmptyAndAnythingElseIsRefused() {
        FileSystemDocumentStorage storage = new FileSystemDocumentStorage(root);

        assertThat(storage.get("0".repeat(64))).isEmpty();
        assertThatThrownBy(() -> storage.get("../../etc/passwd")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.get("A".repeat(64))).isInstanceOf(IllegalArgumentException.class);
    }
}
