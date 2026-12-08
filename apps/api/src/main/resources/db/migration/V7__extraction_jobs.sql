-- Task extraction: a model reads one version of a synthetic note and proposes plan tasks.
--
--   extraction_jobs   one run of one prompt version and provider over one document version; holds
--                     ids, hashes, counts and reason codes only, never note text or model output
--   task_proposals    (V6) gains the job that proposed it and the model's own confidence label
--
-- Proposals only ever wait for a reviewer (status 'pending'). Nothing here touches care_plan_tasks:
-- a proposal reaches the plan only through a reviewer decision (session 5, review state machine).

INSERT INTO role_permissions (role, permission, scope) VALUES
    ('coordinator', 'proposal.request', 'unit');

CREATE TABLE extraction_jobs (
    id                  uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    case_id             uuid        NOT NULL,
    care_unit_id        uuid        NOT NULL,
    source_document_id  uuid        NOT NULL,
    source_version      integer     NOT NULL,
    -- The text the offsets of every proposal refer to (source_document_versions.text_sha256).
    source_text_sha256  text        NOT NULL,
    prompt_version      text        NOT NULL,
    prompt_sha256       text        NOT NULL,
    provider            text        NOT NULL,
    model               text        NOT NULL,
    status              text        NOT NULL DEFAULT 'queued',
    proposal_count      integer     NOT NULL DEFAULT 0,
    rejected_count      integer     NOT NULL DEFAULT 0,
    -- '<index>:<code>' for each item the source-span validator refused, e.g. '3:quote_mismatch'.
    rejection_codes     text[]      NOT NULL DEFAULT '{}',
    failure_code        text,
    requested_by        uuid        NOT NULL REFERENCES users (id),
    created_at          timestamptz NOT NULL DEFAULT now(),
    started_at          timestamptz,
    finished_at         timestamptz,
    CONSTRAINT extraction_jobs_case_unit_fkey
        FOREIGN KEY (case_id, care_unit_id) REFERENCES discharge_cases (id, care_unit_id),
    CONSTRAINT extraction_jobs_source_case_fkey
        FOREIGN KEY (source_document_id, case_id) REFERENCES source_documents (id, case_id),
    CONSTRAINT extraction_jobs_source_version_fkey
        FOREIGN KEY (source_document_id, source_version) REFERENCES source_document_versions (document_id, version),
    CONSTRAINT extraction_jobs_status_check CHECK (status IN ('queued', 'running', 'succeeded', 'failed')),
    CONSTRAINT extraction_jobs_sha_check
        CHECK (source_text_sha256 ~ '^[0-9a-f]{64}$' AND prompt_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT extraction_jobs_prompt_version_check CHECK (prompt_version ~ '^[a-z][a-z0-9-]*\.v[0-9]+$'),
    CONSTRAINT extraction_jobs_provider_check CHECK (provider ~ '^[a-z][a-z0-9-]{0,39}$'),
    CONSTRAINT extraction_jobs_model_check CHECK (length(model) BETWEEN 1 AND 100),
    CONSTRAINT extraction_jobs_counts_check CHECK (proposal_count >= 0 AND rejected_count >= 0
        AND rejected_count = cardinality(rejection_codes)),
    CONSTRAINT extraction_jobs_failure_check
        CHECK ((status = 'failed') = (failure_code IS NOT NULL)
               AND (failure_code IS NULL OR failure_code ~ '^[a-z_]{1,40}$')),
    CONSTRAINT extraction_jobs_started_check CHECK ((status = 'queued') = (started_at IS NULL)),
    CONSTRAINT extraction_jobs_finished_check
        CHECK ((status IN ('succeeded', 'failed')) = (finished_at IS NOT NULL)),
    CONSTRAINT extraction_jobs_results_check CHECK (status = 'succeeded' OR (proposal_count = 0 AND rejected_count = 0)),
    -- Target of the composite foreign key from task_proposals.
    CONSTRAINT extraction_jobs_id_case_key UNIQUE (id, case_id)
);

-- One live run per document version, prompt version and provider; a failed run can be started again.
CREATE UNIQUE INDEX extraction_jobs_live_key
    ON extraction_jobs (source_document_id, source_version, prompt_version, provider)
    WHERE status <> 'failed';

CREATE INDEX extraction_jobs_case_idx ON extraction_jobs (case_id, created_at DESC);

-- Jobs move queued → running → succeeded | failed and never back; what they ran on never changes.
CREATE FUNCTION extraction_jobs_guard() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'extraction_jobs rows cannot be deleted' USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.id <> OLD.id OR NEW.case_id <> OLD.case_id OR NEW.care_unit_id <> OLD.care_unit_id
            OR NEW.source_document_id <> OLD.source_document_id OR NEW.source_version <> OLD.source_version
            OR NEW.source_text_sha256 <> OLD.source_text_sha256 OR NEW.prompt_version <> OLD.prompt_version
            OR NEW.prompt_sha256 <> OLD.prompt_sha256 OR NEW.provider <> OLD.provider OR NEW.model <> OLD.model
            OR NEW.requested_by <> OLD.requested_by OR NEW.created_at <> OLD.created_at THEN
        RAISE EXCEPTION 'extraction_jobs identity columns are immutable' USING ERRCODE = 'restrict_violation';
    END IF;
    IF NOT ((OLD.status = 'queued' AND NEW.status IN ('running', 'failed'))
            OR (OLD.status = 'running' AND NEW.status IN ('succeeded', 'failed'))) THEN
        RAISE EXCEPTION 'extraction job cannot move from % to %', OLD.status, NEW.status
            USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER extraction_jobs_guard
    BEFORE UPDATE OR DELETE ON extraction_jobs
    FOR EACH ROW EXECUTE FUNCTION extraction_jobs_guard();

-- Nothing has written task_proposals yet, so the new columns can be required straight away.
ALTER TABLE task_proposals
    ADD COLUMN extraction_job_id uuid NOT NULL,
    ADD COLUMN confidence        text NOT NULL,
    ADD CONSTRAINT task_proposals_job_case_fkey
        FOREIGN KEY (extraction_job_id, case_id) REFERENCES extraction_jobs (id, case_id),
    ADD CONSTRAINT task_proposals_confidence_check CHECK (confidence IN ('low', 'medium', 'high')),
    -- Extraction never proposes the catch-all kind; 'other' tasks are written by people.
    ADD CONSTRAINT task_proposals_extractable_kind_check CHECK (kind <> 'other'),
    ADD CONSTRAINT task_proposals_title_shape_check CHECK (title = btrim(title) AND title !~ '[[:cntrl:]]');

CREATE INDEX task_proposals_job_idx ON task_proposals (extraction_job_id);
CREATE INDEX task_proposals_case_idx ON task_proposals (case_id, status, created_at);
