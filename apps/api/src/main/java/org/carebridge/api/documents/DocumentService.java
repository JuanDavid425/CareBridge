package org.carebridge.api.documents;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.carebridge.api.assignment.CaseAuthorizationService;
import org.carebridge.api.cases.CaseConflictException;
import org.carebridge.api.cases.CaseETags;
import org.carebridge.api.cases.CaseNotFoundException;
import org.carebridge.api.cases.CaseStore;
import org.carebridge.api.cases.CaseValidationException;
import org.carebridge.api.cases.DischargeCase;
import org.carebridge.api.security.CareBridgeUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Source documents of a case: upload, new versions, history and the text preview.
 *
 * <p>Access is checked against the case before anything about the document or the file is looked
 * at, so a caller outside the care team gets the shared 403 whatever they send. Logs carry ids,
 * sizes and hashes only, never file names or text.
 */
@Service
public class DocumentService {

    public static final String READ = "document.read";
    public static final String UPLOAD = "document.upload";
    static final int MAX_TITLE = 120;

    private static final Logger log = LoggerFactory.getLogger(DocumentService.class);

    private final CaseStore cases;
    private final DocumentStore documents;
    private final DocumentStorage storage;
    private final CaseAuthorizationService authorization;

    public DocumentService(CaseStore cases, DocumentStore documents, DocumentStorage storage,
            CaseAuthorizationService authorization) {
        this.cases = cases;
        this.documents = documents;
        this.storage = storage;
        this.authorization = authorization;
    }

    /** An uploaded file as received; {@code size} is checked before the bytes are read. */
    public interface IncomingFile {
        String originalName();

        String contentType();

        long size();

        byte[] bytes();
    }

    public record DocumentDetail(SourceDocument document, List<DocumentVersion> versions) {
    }

    public record Preview(SourceDocument document, DocumentVersion version, ExtractedNote note) {
    }

    public List<SourceDocument> list(CareBridgeUser user, UUID caseId) {
        DischargeCase found = caseFor(user, caseId, READ);
        return documents.listForCase(found.id());
    }

    public DocumentDetail get(CareBridgeUser user, UUID caseId, UUID documentId) {
        DischargeCase found = caseFor(user, caseId, READ);
        SourceDocument document = documents.find(found.id(), documentId).orElseThrow(DocumentNotFoundException::new);
        return new DocumentDetail(document, documents.versions(documentId));
    }

    public SourceDocument upload(CareBridgeUser user, UUID caseId, String kindCode, String rawTitle,
            IncomingFile file) {
        DischargeCase found = caseFor(user, caseId, UPLOAD);
        requireOpen(found);
        Map<String, String> problems = new TreeMap<>();
        DocumentKind kind = DocumentKind.parse(kindCode).orElse(null);
        if (kind == null) {
            problems.put("kind", "Choose a document kind.");
        }
        String title = rawTitle == null ? "" : rawTitle.strip().replaceAll("\\s+", " ");
        if (title.isEmpty()) {
            problems.put("title", "Enter a title.");
        } else if (title.length() > MAX_TITLE) {
            problems.put("title", "Use at most " + MAX_TITLE + " characters.");
        } else if (title.codePoints().anyMatch(Character::isISOControl)) {
            problems.put("title", "Remove control characters from the title.");
        }
        if (!problems.isEmpty()) {
            throw new CaseValidationException(problems);
        }
        NewVersion first = store(check(file));
        SourceDocument created = documents.create(found.id(), found.careUnitId(), kind, title, first, user.id());
        log.info("Document uploaded: case={} document={} version=1 bytes={} sha256={}", found.id(), created.id(),
                first.note().byteSize(), first.note().contentSha256());
        return created;
    }

    public SourceDocument addVersion(CareBridgeUser user, UUID caseId, UUID documentId, String ifMatch,
            IncomingFile file) {
        DischargeCase found = caseFor(user, caseId, UPLOAD);
        SourceDocument current = documents.find(found.id(), documentId).orElseThrow(DocumentNotFoundException::new);
        int expected = CaseETags.require(ifMatch);
        requireOpen(found);
        if (expected != current.currentVersion()) {
            throw new StaleDocumentVersionException(current.currentVersion());
        }
        Checked checked = check(file);
        if (checked.upload().note().textSha256().equals(current.current().textSha256())) {
            throw new DocumentRejectedException(DocumentRejectedException.UNCHANGED_CONTENT,
                    "This file has the same text as the current version.");
        }
        NewVersion next = store(checked);
        SourceDocument updated = documents.addVersion(documentId, expected, next, user.id());
        log.info("Document version added: case={} document={} version={} bytes={} sha256={}", found.id(),
                documentId, updated.currentVersion(), next.note().byteSize(), next.note().contentSha256());
        return updated;
    }

    /**
     * The text of one version with line offsets. The stored bytes are re-hashed and re-extracted on
     * every call, and must reproduce both hashes recorded at upload.
     */
    public Preview preview(CareBridgeUser user, UUID caseId, UUID documentId, int versionNumber) {
        DischargeCase found = caseFor(user, caseId, READ);
        SourceDocument document = documents.find(found.id(), documentId).orElseThrow(DocumentNotFoundException::new);
        DocumentVersion version = documents.version(documentId, versionNumber)
                .orElseThrow(DocumentNotFoundException::new);
        byte[] bytes = storage.get(version.storageKey())
                .orElseThrow(() -> integrityFailure(version, "stored object missing"));
        if (!ContentHashes.sha256(bytes).equals(version.contentSha256())) {
            throw integrityFailure(version, "content hash mismatch");
        }
        ExtractedNote note;
        try {
            note = NoteTextExtractor.read(version.mediaType(), bytes);
        } catch (DocumentRejectedException e) {
            throw integrityFailure(version, "stored content no longer extracts (" + e.code() + ")");
        }
        if (!note.textSha256().equals(version.textSha256())) {
            throw integrityFailure(version, "text hash mismatch");
        }
        return new Preview(document, version, note);
    }

    private record Checked(byte[] bytes, NoteTextExtractor.Upload upload) {
    }

    /** Validates and extracts the upload; nothing is stored yet. */
    private static Checked check(IncomingFile file) {
        if (file == null) {
            throw new CaseValidationException(Map.of("file", "Choose a file to upload."));
        }
        if (file.size() > NoteTextExtractor.MAX_BYTES) {
            // Refused before the bytes are read into memory.
            throw new DocumentRejectedException(DocumentRejectedException.FILE_TOO_LARGE,
                    "Notes can be at most 256 KiB.");
        }
        byte[] bytes = file.bytes();
        return new Checked(bytes, NoteTextExtractor.extract(file.originalName(), file.contentType(), bytes));
    }

    /** Writes accepted bytes to storage; the database row follows in the store call. */
    private NewVersion store(Checked checked) {
        String key = storage.put(checked.bytes());
        if (!key.equals(checked.upload().note().contentSha256())) {
            throw new IllegalStateException("Storage returned a key that is not the content hash");
        }
        return new NewVersion(checked.upload().fileName(), checked.upload().note());
    }

    private DischargeCase caseFor(CareBridgeUser user, UUID caseId, String permission) {
        DischargeCase found = cases.findById(caseId).orElseThrow(CaseNotFoundException::new);
        authorization.require(user, found.ref(), permission);
        return found;
    }

    private static void requireOpen(DischargeCase found) {
        if (found.status().isClosed()) {
            throw new CaseConflictException(CaseConflictException.CASE_CLOSED,
                    "Documents cannot be added to a closed case.");
        }
    }

    private static DocumentIntegrityException integrityFailure(DocumentVersion version, String reason) {
        log.error("Document integrity check failed: document={} version={} sha256={} reason={}",
                version.documentId(), version.version(), version.contentSha256(), reason);
        return new DocumentIntegrityException("Document " + version.documentId() + " v" + version.version()
                + ": " + reason);
    }
}
