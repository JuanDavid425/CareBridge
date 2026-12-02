package org.carebridge.api.testsupport;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.carebridge.api.documents.DocumentKind;
import org.carebridge.api.documents.DocumentNotFoundException;
import org.carebridge.api.documents.DocumentStore;
import org.carebridge.api.documents.DocumentVersion;
import org.carebridge.api.documents.ExtractedNote;
import org.carebridge.api.documents.NewVersion;
import org.carebridge.api.documents.SourceDocument;
import org.carebridge.api.documents.StaleDocumentVersionException;
import org.carebridge.api.identity.Account;

/** {@link DocumentStore} for web-layer tests with the same version rules as {@code JdbcDocumentStore}. */
public class InMemoryDocumentStore implements DocumentStore {

    private final InMemoryIdentityStore identities;
    private final Clock clock;
    private final Map<UUID, SourceDocument> documents = new LinkedHashMap<>();
    private final Map<UUID, List<DocumentVersion>> versions = new LinkedHashMap<>();

    public InMemoryDocumentStore(InMemoryIdentityStore identities, Clock clock) {
        this.identities = identities;
        this.clock = clock;
    }

    public synchronized void reset() {
        documents.clear();
        versions.clear();
    }

    @Override
    public synchronized List<SourceDocument> listForCase(UUID caseId) {
        return documents.values().stream().filter(d -> d.caseId().equals(caseId)).toList();
    }

    @Override
    public synchronized Optional<SourceDocument> find(UUID caseId, UUID documentId) {
        return Optional.ofNullable(documents.get(documentId)).filter(d -> d.caseId().equals(caseId));
    }

    @Override
    public synchronized List<DocumentVersion> versions(UUID documentId) {
        return versions.getOrDefault(documentId, List.of()).stream()
                .sorted(Comparator.comparingInt(DocumentVersion::version).reversed())
                .toList();
    }

    @Override
    public synchronized Optional<DocumentVersion> version(UUID documentId, int version) {
        return versions.getOrDefault(documentId, List.of()).stream().filter(v -> v.version() == version).findFirst();
    }

    @Override
    public synchronized SourceDocument create(UUID caseId, UUID careUnitId, DocumentKind kind, String title,
            NewVersion first, UUID actorId) {
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();
        DocumentVersion v1 = version(id, 1, first, actorId, now);
        versions.put(id, new ArrayList<>(List.of(v1)));
        SourceDocument document = new SourceDocument(id, caseId, careUnitId, kind, title, 1, actorId, now, now, v1);
        documents.put(id, document);
        return document;
    }

    @Override
    public synchronized SourceDocument addVersion(UUID documentId, int expectedVersion, NewVersion next,
            UUID actorId) {
        SourceDocument current = Optional.ofNullable(documents.get(documentId))
                .orElseThrow(DocumentNotFoundException::new);
        if (current.currentVersion() != expectedVersion) {
            throw new StaleDocumentVersionException(current.currentVersion());
        }
        Instant now = clock.instant();
        DocumentVersion added = version(documentId, expectedVersion + 1, next, actorId, now);
        versions.get(documentId).add(added);
        SourceDocument updated = new SourceDocument(documentId, current.caseId(), current.careUnitId(),
                current.kind(), current.title(), added.version(), current.createdBy(), current.createdAt(), now,
                added);
        documents.put(documentId, updated);
        return updated;
    }

    private DocumentVersion version(UUID documentId, int number, NewVersion next, UUID actorId, Instant now) {
        ExtractedNote note = next.note();
        String name = identities.findById(actorId).map(Account::displayName).orElse(null);
        return new DocumentVersion(documentId, number, next.fileName(), note.mediaType(), note.byteSize(),
                note.contentSha256(), note.textSha256(), note.charCount(), note.lines().size(), actorId, name, now);
    }
}
