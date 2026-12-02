-- Source documents: synthetic discharge notes attached to a case, kept as immutable versions.
--
-- The bytes live in content-addressed storage (DocumentStorage), keyed by their SHA-256; the
-- database holds metadata only, never note text. Each version records two hashes:
--   content_sha256  the uploaded bytes, checked again every time the stored object is read
--   text_sha256     the extracted, normalized text that preview offsets refer to
-- Versions are append-only; a document only ever moves forward one version at a time.

CREATE TABLE source_documents (
    id                uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    case_id           uuid        NOT NULL,
    care_unit_id      uuid        NOT NULL,
    kind              text        NOT NULL,
    title             text        NOT NULL,
    current_version   integer     NOT NULL DEFAULT 1,
    synthetic_marker  boolean     NOT NULL DEFAULT true,
    created_by        uuid        REFERENCES users (id),
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    -- The document belongs to the case's own care unit; access checks rely on it.
    CONSTRAINT source_documents_case_unit_fkey
        FOREIGN KEY (case_id, care_unit_id) REFERENCES discharge_cases (id, care_unit_id),
    CONSTRAINT source_documents_kind_check
        CHECK (kind IN ('discharge_summary', 'nursing_note', 'medication_list', 'therapy_note', 'other')),
    CONSTRAINT source_documents_title_check
        CHECK (length(title) BETWEEN 1 AND 120 AND title = btrim(title) AND title !~ '[[:cntrl:]]'),
    CONSTRAINT source_documents_version_positive CHECK (current_version >= 1),
    CONSTRAINT source_documents_synthetic_only CHECK (synthetic_marker)
);

CREATE INDEX source_documents_case_idx ON source_documents (case_id, created_at);

CREATE TABLE source_document_versions (
    document_id     uuid        NOT NULL REFERENCES source_documents (id),
    version         integer     NOT NULL,
    -- Base name only, as sanitized by the API.
    file_name       text        NOT NULL,
    media_type      text        NOT NULL,
    byte_size       integer     NOT NULL,
    content_sha256  text        NOT NULL,
    text_sha256     text        NOT NULL,
    -- Unicode code points and lines of the normalized text.
    char_count      integer     NOT NULL,
    line_count      integer     NOT NULL,
    -- Content-addressed: the key is the content hash.
    storage_key     text        NOT NULL,
    uploaded_by     uuid        REFERENCES users (id),
    uploaded_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (document_id, version),
    CONSTRAINT source_document_versions_version_positive CHECK (version >= 1),
    CONSTRAINT source_document_versions_file_name_check
        CHECK (file_name ~ '^[A-Za-z0-9][A-Za-z0-9._ -]*\.(txt|md)$' AND length(file_name) <= 120),
    CONSTRAINT source_document_versions_media_type_check CHECK (media_type IN ('text/plain', 'text/markdown')),
    -- 256 KiB, the API's upload limit.
    CONSTRAINT source_document_versions_size_check CHECK (byte_size BETWEEN 1 AND 262144),
    CONSTRAINT source_document_versions_content_sha256_check CHECK (content_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT source_document_versions_text_sha256_check CHECK (text_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT source_document_versions_counts_check CHECK (char_count >= 1 AND line_count >= 1),
    CONSTRAINT source_document_versions_storage_key_check CHECK (storage_key = content_sha256)
);

-- Finds every version that still points at a stored object (clean-up of orphaned objects).
CREATE INDEX source_document_versions_storage_key_idx ON source_document_versions (storage_key);

-- Versions are append-only, and a new version must be the one its document now points at, so
-- versions are gap-free and the document row is advanced (and locked) first.
CREATE FUNCTION source_document_versions_guard() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP <> 'INSERT' THEN
        RAISE EXCEPTION 'source_document_versions is append-only' USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.version IS DISTINCT FROM
            (SELECT current_version FROM source_documents WHERE id = NEW.document_id) THEN
        RAISE EXCEPTION 'version must equal the document''s current_version' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER source_document_versions_guard
    BEFORE INSERT OR UPDATE OR DELETE ON source_document_versions
    FOR EACH ROW EXECUTE FUNCTION source_document_versions_guard();

-- A document row may only advance current_version by one (and touch updated_at); everything that
-- identifies it is fixed once created. Deleting is not allowed either: retention is handled later
-- as an explicit, audited operation.
CREATE FUNCTION source_documents_guard() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'source_documents rows cannot be deleted' USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.id <> OLD.id OR NEW.case_id <> OLD.case_id OR NEW.care_unit_id <> OLD.care_unit_id
            OR NEW.kind <> OLD.kind OR NEW.title <> OLD.title
            OR NEW.created_by IS DISTINCT FROM OLD.created_by OR NEW.created_at <> OLD.created_at THEN
        RAISE EXCEPTION 'source_documents identity columns are immutable' USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.current_version <> OLD.current_version + 1 THEN
        RAISE EXCEPTION 'current_version must advance by exactly one' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER source_documents_guard
    BEFORE UPDATE OR DELETE ON source_documents
    FOR EACH ROW EXECUTE FUNCTION source_documents_guard();

-- Coordinators and reviewers on the case's care team can read its source documents.
INSERT INTO role_permissions (role, permission, scope) VALUES
    ('coordinator', 'document.read', 'unit'),
    ('reviewer',    'document.read', 'unit');
