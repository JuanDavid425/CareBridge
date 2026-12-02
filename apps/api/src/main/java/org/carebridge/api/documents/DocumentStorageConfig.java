package org.carebridge.api.documents;

import java.nio.file.Path;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Chooses the {@link DocumentStorage} adapter from {@code carebridge.documents.storage}. */
@Configuration(proxyBeanMethods = false)
public class DocumentStorageConfig {

    @Bean
    @ConditionalOnProperty(name = "carebridge.documents.storage", havingValue = "filesystem", matchIfMissing = true)
    DocumentStorage fileSystemDocumentStorage(DocumentProperties properties) {
        String dir = properties.storageDir() == null || properties.storageDir().isBlank()
                ? "var/documents" : properties.storageDir();
        return new FileSystemDocumentStorage(Path.of(dir));
    }

    @Bean
    @ConditionalOnProperty(name = "carebridge.documents.storage", havingValue = "memory")
    DocumentStorage inMemoryDocumentStorage() {
        return new InMemoryDocumentStorage();
    }
}
