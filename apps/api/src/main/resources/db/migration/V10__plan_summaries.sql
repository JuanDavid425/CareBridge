-- Plain-language summaries of a published care plan, grounded in the plan and in reviewed
-- educational snippets.
--
--   plan_summaries           one generated summary of one publication (care_plan_approvals); its
--                            statements cite published task ids and snippet references, and it only
--                            reaches anyone outside the care team after a reviewer accepts it
--   plan_summary_resources   the reviewed snippets retrieved for a summary, by id, version and hash,
--                            exactly as they were given to the model (append-only)
--
-- A summary belongs to the publication it was written from. When the plan is published again the
-- summary is stale: it can no longer be accepted, and readers are told it describes an older plan.
-- Snippet texts live in the versioned library (resources/education/approved-snippets.v1.json); the
-- database keeps the reference and the hash so a summary can always be traced to the exact text.

INSERT INTO role_permissions (role, permission, scope) VALUES
    ('coordinator', 'summary.request', 'unit'),
    ('reviewer',    'summary.review',  'unit');

CREATE TABLE plan_summaries (
    id                   uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    case_id              uuid        NOT NULL,
    care_unit_id         uuid        NOT NULL,
    plan_id              uuid        NOT NULL,
    -- The publication the summary was written from, and its snapshot hash at that time.
    publication_version  integer     NOT NULL,
    publication_sha256   text        NOT NULL,
    -- 1 for the case's first summary, then +1.
    version              integer     NOT NULL,
    prompt_version       text        NOT NULL,
    prompt_sha256        text        NOT NULL,
    library_version      text        NOT NULL,
    provider             text        NOT NULL,
    model                text        NOT NULL,
    -- [{"text": ..., "taskIds": [...], "resourceIds": [...]}], validated before it is stored.
    statements           jsonb       NOT NULL,
    statement_count      integer     NOT NULL,
    content_sha256       text        NOT NULL,
    status               text        NOT NULL DEFAULT 'draft',
    requested_by         uuid        NOT NULL REFERENCES users (id),
    created_at           timestamptz NOT NULL DEFAULT now(),
    reviewer_id          uuid,
    -- Only reviewers decide; the composite key makes the database say so as well.
    reviewer_role        text        NOT NULL DEFAULT 'reviewer',
    decided_at           timestamptz,
    reject_reason        text,
    superseded_by        uuid,
    superseded_at        timestamptz,
    CONSTRAINT plan_summaries_case_unit_fkey
        FOREIGN KEY (case_id, care_unit_id) REFERENCES discharge_cases (id, care_unit_id),
    CONSTRAINT plan_summaries_plan_case_fkey
        FOREIGN KEY (plan_id, case_id) REFERENCES care_plans (id, case_id),
    CONSTRAINT plan_summaries_publication_fkey
        FOREIGN KEY (plan_id, publication_version) REFERENCES care_plan_approvals (plan_id, version),
    CONSTRAINT plan_summaries_reviewer_fkey
        FOREIGN KEY (reviewer_id, reviewer_role) REFERENCES users (id, role),
    CONSTRAINT plan_summaries_superseded_by_fkey FOREIGN KEY (superseded_by) REFERENCES plan_summaries (id),
    CONSTRAINT plan_summaries_case_version_key UNIQUE (case_id, version),
    -- Target of the composite foreign key from plan_summary_resources.
    CONSTRAINT plan_summaries_id_case_key UNIQUE (id, case_id),
    CONSTRAINT plan_summaries_version_check CHECK (version >= 1 AND publication_version >= 1),
    CONSTRAINT plan_summaries_sha_check CHECK (publication_sha256 ~ '^[0-9a-f]{64}$'
        AND prompt_sha256 ~ '^[0-9a-f]{64}$' AND content_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT plan_summaries_prompt_version_check CHECK (prompt_version ~ '^[a-z][a-z0-9-]*\.v[0-9]+$'),
    CONSTRAINT plan_summaries_library_version_check CHECK (library_version ~ '^[a-z][a-z0-9-]*\.v[0-9]+$'),
    CONSTRAINT plan_summaries_provider_check CHECK (provider ~ '^[a-z][a-z0-9-]{0,39}$'),
    CONSTRAINT plan_summaries_model_check CHECK (length(model) BETWEEN 1 AND 100),
    CONSTRAINT plan_summaries_statements_check CHECK (jsonb_typeof(statements) = 'array'
        AND statement_count = jsonb_array_length(statements) AND statement_count BETWEEN 1 AND 30),
    CONSTRAINT plan_summaries_status_check CHECK (status IN ('draft', 'accepted', 'rejected', 'superseded')),
    CONSTRAINT plan_summaries_reviewer_role_check CHECK (reviewer_role = 'reviewer'),
    -- Accepted and rejected summaries name their reviewer; drafts have none yet.
    CONSTRAINT plan_summaries_decision_check CHECK (
        (status = 'draft' AND reviewer_id IS NULL AND decided_at IS NULL)
        OR (status IN ('accepted', 'rejected') AND reviewer_id IS NOT NULL AND decided_at IS NOT NULL)
        OR status = 'superseded'),
    CONSTRAINT plan_summaries_reason_check CHECK ((status = 'rejected') = (reject_reason IS NOT NULL)),
    CONSTRAINT plan_summaries_reason_length_check
        CHECK (reject_reason IS NULL OR length(reject_reason) BETWEEN 1 AND 500),
    CONSTRAINT plan_summaries_superseded_check CHECK (
        (status = 'superseded') = (superseded_by IS NOT NULL AND superseded_at IS NOT NULL))
);

-- At most one accepted summary per case: accepting a newer one supersedes it in the same transaction.
CREATE UNIQUE INDEX plan_summaries_accepted_key ON plan_summaries (case_id) WHERE status = 'accepted';

-- One open draft per publication, prompt, library and provider; asking again returns it.
CREATE UNIQUE INDEX plan_summaries_live_draft_key
    ON plan_summaries (case_id, publication_version, prompt_version, library_version, provider)
    WHERE status = 'draft';

CREATE INDEX plan_summaries_case_idx ON plan_summaries (case_id, version DESC);

-- What a summary says and what it was written from never change. Its status moves
-- draft → accepted | rejected | superseded, accepted → superseded, and nothing else.
CREATE FUNCTION plan_summaries_guard() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'plan_summaries rows cannot be deleted' USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.id <> OLD.id OR NEW.case_id <> OLD.case_id OR NEW.care_unit_id <> OLD.care_unit_id
            OR NEW.plan_id <> OLD.plan_id OR NEW.publication_version <> OLD.publication_version
            OR NEW.publication_sha256 <> OLD.publication_sha256 OR NEW.version <> OLD.version
            OR NEW.prompt_version <> OLD.prompt_version OR NEW.prompt_sha256 <> OLD.prompt_sha256
            OR NEW.library_version <> OLD.library_version OR NEW.provider <> OLD.provider
            OR NEW.model <> OLD.model OR NEW.statements <> OLD.statements
            OR NEW.content_sha256 <> OLD.content_sha256 OR NEW.requested_by <> OLD.requested_by
            OR NEW.created_at <> OLD.created_at THEN
        RAISE EXCEPTION 'plan_summaries content is immutable' USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.status <> OLD.status AND NOT (
            (OLD.status = 'draft' AND NEW.status IN ('accepted', 'rejected', 'superseded'))
            OR (OLD.status = 'accepted' AND NEW.status = 'superseded')) THEN
        RAISE EXCEPTION 'plan summary cannot move from % to %', OLD.status, NEW.status
            USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.status = OLD.status AND (NEW.reviewer_id IS DISTINCT FROM OLD.reviewer_id
            OR NEW.decided_at IS DISTINCT FROM OLD.decided_at
            OR NEW.reject_reason IS DISTINCT FROM OLD.reject_reason
            OR NEW.superseded_by IS DISTINCT FROM OLD.superseded_by
            OR NEW.superseded_at IS DISTINCT FROM OLD.superseded_at) THEN
        RAISE EXCEPTION 'a plan summary decision is recorded once' USING ERRCODE = 'restrict_violation';
    END IF;
    IF OLD.status = 'accepted' AND (NEW.reviewer_id IS DISTINCT FROM OLD.reviewer_id
            OR NEW.decided_at IS DISTINCT FROM OLD.decided_at) THEN
        RAISE EXCEPTION 'the accepting reviewer is kept when a summary is superseded'
            USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER plan_summaries_guard
    BEFORE UPDATE OR DELETE ON plan_summaries
    FOR EACH ROW EXECUTE FUNCTION plan_summaries_guard();

CREATE TABLE plan_summary_resources (
    summary_id        uuid    NOT NULL,
    case_id           uuid    NOT NULL,
    -- Library order, 1-based, as given to the model.
    position          integer NOT NULL,
    resource_id       text    NOT NULL,
    resource_version  integer NOT NULL,
    body_sha256       text    NOT NULL,
    PRIMARY KEY (summary_id, resource_id),
    CONSTRAINT plan_summary_resources_position_key UNIQUE (summary_id, position),
    CONSTRAINT plan_summary_resources_summary_fkey
        FOREIGN KEY (summary_id, case_id) REFERENCES plan_summaries (id, case_id),
    CONSTRAINT plan_summary_resources_id_check CHECK (resource_id ~ '^EDU-[A-Z0-9-]{1,40}$'),
    CONSTRAINT plan_summary_resources_version_check CHECK (resource_version >= 1 AND position >= 1),
    CONSTRAINT plan_summary_resources_sha_check CHECK (body_sha256 ~ '^[0-9a-f]{64}$')
);

CREATE TRIGGER plan_summary_resources_append_only
    BEFORE UPDATE OR DELETE ON plan_summary_resources
    FOR EACH ROW EXECUTE FUNCTION care_plan_append_only();
