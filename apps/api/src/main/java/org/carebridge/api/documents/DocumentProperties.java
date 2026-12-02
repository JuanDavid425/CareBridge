package org.carebridge.api.documents;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings under {@code carebridge.documents}.
 *
 * @param store      {@code jdbc} (default) or {@code memory} for the metadata store
 * @param storage    {@code filesystem} (default) or {@code memory} for the bytes
 * @param storageDir root directory of the file-system adapter; defaults to {@code var/documents}
 */
@ConfigurationProperties(prefix = "carebridge.documents")
public record DocumentProperties(String store, String storage, String storageDir) {
}
