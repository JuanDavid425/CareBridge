package org.carebridge.api.documents;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.carebridge.api.cases.CaseETags;
import org.carebridge.api.security.CareBridgeUser;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Source documents of a case. Uploads are multipart ({@code file}, plus {@code kind} and
 * {@code title} for a new document). Document responses carry the current version as an ETag
 * ({@code "v2"}); adding a version needs it back in If-Match. Previews return the note text with
 * line offsets in Unicode code points and are never cached.
 */
@RestController
@RequestMapping("/api/v1/cases/{caseId}/documents")
@Tag(name = "Documents", description = "Synthetic source documents and their versions")
public class DocumentController {

    private final DocumentService documents;

    public DocumentController(DocumentService documents) {
        this.documents = documents;
    }

    // ---- views -------------------------------------------------------------------------------

    @Schema(description = "One immutable version; metadata only")
    public record VersionView(
            int version,
            @Schema(example = "discharge-summary.md") String fileName,
            @Schema(allowableValues = {"text/plain", "text/markdown"}) String mediaType,
            int byteSize,
            @Schema(description = "SHA-256 of the uploaded bytes") String contentSha256,
            @Schema(description = "SHA-256 of the normalized text that offsets refer to") String textSha256,
            @Schema(description = "Unicode code points") int charCount,
            int lineCount,
            String uploadedBy,
            Instant uploadedAt) {

        static VersionView of(DocumentVersion v) {
            return new VersionView(v.version(), v.fileName(), v.mediaType(), v.byteSize(), v.contentSha256(),
                    v.textSha256(), v.charCount(), v.lineCount(), v.uploadedByName(), v.uploadedAt());
        }
    }

    public record DocumentView(
            UUID id,
            UUID caseId,
            @Schema(allowableValues = {"discharge_summary", "nursing_note", "medication_list", "therapy_note",
                    "other"}) String kind,
            String title,
            @Schema(description = "Also sent as the ETag header, e.g. \"v2\"") int currentVersion,
            VersionView current,
            Instant createdAt,
            Instant updatedAt) {

        static DocumentView of(SourceDocument d) {
            return new DocumentView(d.id(), d.caseId(), d.kind().code(), d.title(), d.currentVersion(),
                    VersionView.of(d.current()), d.createdAt(), d.updatedAt());
        }
    }

    public record DocumentList(List<DocumentView> items) {
    }

    public record DocumentDetailView(DocumentView document, List<VersionView> versions) {
    }

    public record LineView(int number, int start, int end) {
    }

    @Schema(description = "Text of one version with line offsets")
    public record PreviewView(
            UUID documentId,
            int version,
            String mediaType,
            String contentSha256,
            String textSha256,
            @Schema(example = "code_point") String offsetUnit,
            int charCount,
            String text,
            List<LineView> lines) {
    }

    // ---- endpoints ---------------------------------------------------------------------------

    @GetMapping
    @Operation(summary = "Documents of the case, oldest first, with their current version")
    public DocumentList list(@PathVariable UUID caseId, @AuthenticationPrincipal CareBridgeUser user) {
        return new DocumentList(documents.list(user, caseId).stream().map(DocumentView::of).toList());
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload a synthetic note (.txt or .md, UTF-8, at most 256 KiB) as a new document")
    public ResponseEntity<DocumentView> upload(@PathVariable UUID caseId,
            @RequestPart(name = "file", required = false) MultipartFile file,
            @RequestParam(required = false) String kind,
            @RequestParam(required = false) String title,
            @AuthenticationPrincipal CareBridgeUser user) {
        SourceDocument created = documents.upload(user, caseId, kind, title, incoming(file));
        return ResponseEntity.created(URI.create("/api/v1/cases/" + caseId + "/documents/" + created.id()))
                .eTag(CaseETags.of(created.currentVersion()))
                .body(DocumentView.of(created));
    }

    @GetMapping("/{documentId}")
    @Operation(summary = "One document with all its versions, newest first")
    public ResponseEntity<DocumentDetailView> get(@PathVariable UUID caseId, @PathVariable UUID documentId,
            @AuthenticationPrincipal CareBridgeUser user) {
        DocumentService.DocumentDetail detail = documents.get(user, caseId, documentId);
        return ResponseEntity.ok()
                .eTag(CaseETags.of(detail.document().currentVersion()))
                .body(new DocumentDetailView(DocumentView.of(detail.document()),
                        detail.versions().stream().map(VersionView::of).toList()));
    }

    @PostMapping(path = "/{documentId}/versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload a new version; requires If-Match with the current version")
    public ResponseEntity<DocumentView> addVersion(@PathVariable UUID caseId, @PathVariable UUID documentId,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestPart(name = "file", required = false) MultipartFile file,
            @AuthenticationPrincipal CareBridgeUser user) {
        SourceDocument updated = documents.addVersion(user, caseId, documentId, ifMatch, incoming(file));
        return ResponseEntity.created(URI.create("/api/v1/cases/" + caseId + "/documents/" + documentId
                        + "/versions/" + updated.currentVersion()))
                .eTag(CaseETags.of(updated.currentVersion()))
                .body(DocumentView.of(updated));
    }

    @GetMapping("/{documentId}/versions/{version}/preview")
    @Operation(summary = "Text of one version with line offsets; hashes are re-verified on every call")
    public ResponseEntity<PreviewView> preview(@PathVariable UUID caseId, @PathVariable UUID documentId,
            @PathVariable int version, @AuthenticationPrincipal CareBridgeUser user) {
        DocumentService.Preview preview = documents.preview(user, caseId, documentId, version);
        ExtractedNote note = preview.note();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new PreviewView(preview.document().id(), preview.version().version(), note.mediaType(),
                        note.contentSha256(), note.textSha256(), "code_point", note.charCount(), note.text(),
                        note.lines().stream().map(l -> new LineView(l.number(), l.start(), l.end())).toList()));
    }

    private static DocumentService.IncomingFile incoming(MultipartFile file) {
        if (file == null) {
            return null;
        }
        return new DocumentService.IncomingFile() {
            @Override
            public String originalName() {
                return file.getOriginalFilename();
            }

            @Override
            public String contentType() {
                return file.getContentType();
            }

            @Override
            public long size() {
                return file.getSize();
            }

            @Override
            public byte[] bytes() {
                try {
                    return file.getBytes();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        };
    }
}
