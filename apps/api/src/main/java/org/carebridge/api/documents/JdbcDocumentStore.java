package org.carebridge.api.documents;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * PostgreSQL-backed {@link DocumentStore}. A new version first advances
 * {@code source_documents.current_version} with the expected value in the WHERE clause (which
 * also locks the row), then inserts the version; the V5 triggers refuse anything else.
 */
@Repository
@ConditionalOnProperty(name = "carebridge.documents.store", havingValue = "jdbc", matchIfMissing = true)
public class JdbcDocumentStore implements DocumentStore {

    private static final String VERSION_COLUMNS = """
            v.document_id, v.version, v.file_name, v.media_type, v.byte_size, v.content_sha256,
            v.text_sha256, v.char_count, v.line_count, v.uploaded_by, uu.display_name AS uploaded_by_name,
            v.uploaded_at
            """;

    private static final String DOCUMENT_SELECT = """
            SELECT d.id, d.case_id, d.care_unit_id, d.kind, d.title, d.current_version, d.created_by,
                   d.created_at, d.updated_at,
            """ + VERSION_COLUMNS + """
              FROM source_documents d
              JOIN source_document_versions v ON v.document_id = d.id AND v.version = d.current_version
              LEFT JOIN users uu ON uu.id = v.uploaded_by
            """;

    private final JdbcClient jdbc;

    public JdbcDocumentStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true)
    public List<SourceDocument> listForCase(UUID caseId) {
        return jdbc.sql(DOCUMENT_SELECT + " WHERE d.case_id = :case ORDER BY d.created_at, d.id")
                .param("case", caseId)
                .query(JdbcDocumentStore::document)
                .list();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<SourceDocument> find(UUID caseId, UUID documentId) {
        return jdbc.sql(DOCUMENT_SELECT + " WHERE d.id = :id AND d.case_id = :case")
                .param("id", documentId)
                .param("case", caseId)
                .query(JdbcDocumentStore::document)
                .optional();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DocumentVersion> versions(UUID documentId) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + """
                  FROM source_document_versions v
                  LEFT JOIN users uu ON uu.id = v.uploaded_by
                 WHERE v.document_id = :id
                 ORDER BY v.version DESC
                """)
                .param("id", documentId)
                .query((rs, n) -> version(rs))
                .list();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<DocumentVersion> version(UUID documentId, int version) {
        return jdbc.sql("SELECT " + VERSION_COLUMNS + """
                  FROM source_document_versions v
                  LEFT JOIN users uu ON uu.id = v.uploaded_by
                 WHERE v.document_id = :id AND v.version = :version
                """)
                .param("id", documentId)
                .param("version", version)
                .query((rs, n) -> version(rs))
                .optional();
    }

    @Override
    @Transactional
    public SourceDocument create(UUID caseId, UUID careUnitId, DocumentKind kind, String title, NewVersion first,
            UUID actorId) {
        UUID id = jdbc.sql("""
                INSERT INTO source_documents (case_id, care_unit_id, kind, title, created_by)
                VALUES (:case, :unit, :kind, :title, :actor)
                RETURNING id
                """)
                .param("case", caseId)
                .param("unit", careUnitId)
                .param("kind", kind.code())
                .param("title", title)
                .param("actor", actorId)
                .query(UUID.class)
                .single();
        insertVersion(id, 1, first, actorId);
        return find(caseId, id).orElseThrow();
    }

    @Override
    @Transactional
    public SourceDocument addVersion(UUID documentId, int expectedVersion, NewVersion next, UUID actorId) {
        Optional<UUID> caseId = jdbc.sql("""
                UPDATE source_documents
                   SET current_version = current_version + 1, updated_at = now()
                 WHERE id = :id AND current_version = :expected
                RETURNING case_id
                """)
                .param("id", documentId)
                .param("expected", expectedVersion)
                .query(UUID.class)
                .optional();
        if (caseId.isEmpty()) {
            int current = jdbc.sql("SELECT current_version FROM source_documents WHERE id = :id")
                    .param("id", documentId)
                    .query(Integer.class)
                    .optional()
                    .orElseThrow(DocumentNotFoundException::new);
            throw new StaleDocumentVersionException(current);
        }
        insertVersion(documentId, expectedVersion + 1, next, actorId);
        return find(caseId.get(), documentId).orElseThrow();
    }

    private void insertVersion(UUID documentId, int version, NewVersion next, UUID actorId) {
        ExtractedNote note = next.note();
        jdbc.sql("""
                INSERT INTO source_document_versions
                    (document_id, version, file_name, media_type, byte_size, content_sha256, text_sha256,
                     char_count, line_count, storage_key, uploaded_by)
                VALUES (:id, :version, :name, :type, :size, :content, :text, :chars, :lines, :content, :actor)
                """)
                .param("id", documentId)
                .param("version", version)
                .param("name", next.fileName())
                .param("type", note.mediaType())
                .param("size", note.byteSize())
                .param("content", note.contentSha256())
                .param("text", note.textSha256())
                .param("chars", note.charCount())
                .param("lines", note.lines().size())
                .param("actor", actorId)
                .update();
    }

    private static SourceDocument document(ResultSet rs, int rowNum) throws SQLException {
        return new SourceDocument(
                rs.getObject("id", UUID.class),
                rs.getObject("case_id", UUID.class),
                rs.getObject("care_unit_id", UUID.class),
                DocumentKind.parse(rs.getString("kind")).orElseThrow(),
                rs.getString("title"),
                rs.getInt("current_version"),
                rs.getObject("created_by", UUID.class),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                version(rs));
    }

    private static DocumentVersion version(ResultSet rs) throws SQLException {
        return new DocumentVersion(
                rs.getObject("document_id", UUID.class),
                rs.getInt("version"),
                rs.getString("file_name"),
                rs.getString("media_type"),
                rs.getInt("byte_size"),
                rs.getString("content_sha256"),
                rs.getString("text_sha256"),
                rs.getInt("char_count"),
                rs.getInt("line_count"),
                rs.getObject("uploaded_by", UUID.class),
                rs.getString("uploaded_by_name"),
                rs.getTimestamp("uploaded_at").toInstant());
    }
}
