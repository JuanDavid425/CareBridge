-- Care plans: the tasks a discharge case leads to, who carries them out, and who approved them.
--
--   care_plans           one per case; `revision` moves forward on every task change, so a
--                        publication can name exactly the state a reviewer looked at
--   task_proposals       proposed tasks waiting for a reviewer (filled by extraction later); an
--                        accepted or edited proposal becomes an independent plan task
--   care_plan_tasks      approved plan tasks with their assignee and their own optimistic lock
--   care_plan_approvals  append-only publication record: reviewer, plan revision, task snapshot
--   care_plan_events     append-only audit trail; field names and content hashes, never values
--
-- Task text is invented demo content like everything else in CareBridge.
--
-- Coordinators hold task.edit/task.assign and reviewers plan.publish already (V3).

-- Lets proposals require that their source document belongs to the same case.
ALTER TABLE source_documents ADD CONSTRAINT source_documents_id_case_key UNIQUE (id, case_id);

CREATE TABLE care_plans (
    id                 uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    case_id            uuid        NOT NULL,
    care_unit_id       uuid        NOT NULL,
    revision           integer     NOT NULL DEFAULT 0,
    -- Last publication (care_plan_approvals.version); null until the first one.
    published_version  integer,
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT care_plans_case_key UNIQUE (case_id),
    CONSTRAINT care_plans_case_unit_fkey
        FOREIGN KEY (case_id, care_unit_id) REFERENCES discharge_cases (id, care_unit_id),
    CONSTRAINT care_plans_revision_check CHECK (revision >= 0),
    CONSTRAINT care_plans_published_version_check CHECK (published_version IS NULL OR published_version >= 1),
    -- Targets of the composite foreign keys below.
    CONSTRAINT care_plans_id_case_key UNIQUE (id, case_id),
    CONSTRAINT care_plans_id_unit_key UNIQUE (id, care_unit_id)
);

-- The case a plan belongs to never changes, and its revision only moves forward.
CREATE FUNCTION care_plans_guard() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'care_plans rows cannot be deleted' USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.id <> OLD.id OR NEW.case_id <> OLD.case_id OR NEW.care_unit_id <> OLD.care_unit_id
            OR NEW.created_at <> OLD.created_at THEN
        RAISE EXCEPTION 'care_plans identity columns are immutable' USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.revision < OLD.revision
            OR NEW.published_version IS DISTINCT FROM OLD.published_version
               AND NEW.published_version IS DISTINCT FROM coalesce(OLD.published_version, 0) + 1 THEN
        RAISE EXCEPTION 'plan revision and published version only move forward' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER care_plans_guard
    BEFORE UPDATE OR DELETE ON care_plans
    FOR EACH ROW EXECUTE FUNCTION care_plans_guard();

CREATE TABLE task_proposals (
    id                 uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    plan_id            uuid        NOT NULL,
    case_id            uuid        NOT NULL,
    status             text        NOT NULL DEFAULT 'pending',
    kind               text        NOT NULL,
    title              text        NOT NULL,
    instructions       text        NOT NULL DEFAULT '',
    audience           text        NOT NULL,
    due_in_days        integer,
    -- Where in which document version the proposal came from (code-point offsets).
    source_document_id uuid        NOT NULL,
    source_version     integer     NOT NULL,
    source_text_sha256 text        NOT NULL,
    span_start         integer     NOT NULL,
    span_end           integer     NOT NULL,
    reviewed_by        uuid        REFERENCES users (id),
    reviewed_at        timestamptz,
    created_at         timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT task_proposals_plan_case_fkey FOREIGN KEY (plan_id, case_id) REFERENCES care_plans (id, case_id),
    CONSTRAINT task_proposals_source_case_fkey
        FOREIGN KEY (source_document_id, case_id) REFERENCES source_documents (id, case_id),
    CONSTRAINT task_proposals_source_version_fkey
        FOREIGN KEY (source_document_id, source_version) REFERENCES source_document_versions (document_id, version),
    CONSTRAINT task_proposals_status_check CHECK (status IN ('pending', 'accepted', 'edited', 'rejected')),
    CONSTRAINT task_proposals_kind_check CHECK (kind IN
        ('follow_up_appointment', 'medication_review', 'education', 'home_care', 'equipment', 'other')),
    CONSTRAINT task_proposals_audience_check CHECK (audience IN ('patient', 'caregiver', 'care_team')),
    CONSTRAINT task_proposals_title_check CHECK (length(title) BETWEEN 1 AND 120),
    CONSTRAINT task_proposals_instructions_check CHECK (length(instructions) <= 1000),
    CONSTRAINT task_proposals_due_check CHECK (due_in_days IS NULL OR due_in_days BETWEEN 0 AND 90),
    CONSTRAINT task_proposals_sha_check CHECK (source_text_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT task_proposals_span_check CHECK (span_start >= 0 AND span_end > span_start),
    CONSTRAINT task_proposals_review_check
        CHECK ((status = 'pending') = (reviewed_by IS NULL AND reviewed_at IS NULL))
);

CREATE INDEX task_proposals_plan_idx ON task_proposals (plan_id, status, created_at);

CREATE TABLE care_plan_tasks (
    id               uuid        PRIMARY KEY DEFAULT gen_random_uuid(),
    plan_id          uuid        NOT NULL,
    case_id          uuid        NOT NULL,
    care_unit_id     uuid        NOT NULL,
    origin           text        NOT NULL DEFAULT 'manual',
    proposal_id      uuid        REFERENCES task_proposals (id),
    kind             text        NOT NULL,
    title            text        NOT NULL,
    instructions     text        NOT NULL DEFAULT '',
    audience         text        NOT NULL,
    due_date         date        NOT NULL,
    status           text        NOT NULL DEFAULT 'todo',
    -- Why a task was cancelled; required for cancelled tasks only.
    status_reason    text,
    -- Assignment: a staff member of the case's unit. The API also requires the membership to be
    -- active when the assignment is made.
    assignee_id      uuid,
    assigned_by      uuid        REFERENCES users (id),
    assigned_at      timestamptz,
    version          integer     NOT NULL DEFAULT 1,
    created_by       uuid        REFERENCES users (id),
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    completed_at     timestamptz,
    CONSTRAINT care_plan_tasks_plan_case_fkey FOREIGN KEY (plan_id, case_id) REFERENCES care_plans (id, case_id),
    CONSTRAINT care_plan_tasks_plan_unit_fkey
        FOREIGN KEY (plan_id, care_unit_id) REFERENCES care_plans (id, care_unit_id),
    CONSTRAINT care_plan_tasks_assignee_membership_fkey
        FOREIGN KEY (assignee_id, care_unit_id) REFERENCES team_memberships (user_id, care_unit_id),
    CONSTRAINT care_plan_tasks_proposal_key UNIQUE (proposal_id),
    CONSTRAINT care_plan_tasks_origin_check CHECK (origin IN ('manual', 'proposal')),
    CONSTRAINT care_plan_tasks_origin_proposal_check CHECK ((origin = 'proposal') = (proposal_id IS NOT NULL)),
    CONSTRAINT care_plan_tasks_kind_check CHECK (kind IN
        ('follow_up_appointment', 'medication_review', 'education', 'home_care', 'equipment', 'other')),
    CONSTRAINT care_plan_tasks_audience_check CHECK (audience IN ('patient', 'caregiver', 'care_team')),
    CONSTRAINT care_plan_tasks_title_check
        CHECK (length(title) BETWEEN 1 AND 120 AND title = btrim(title) AND title !~ '[[:cntrl:]]'),
    CONSTRAINT care_plan_tasks_instructions_check CHECK (length(instructions) <= 1000),
    CONSTRAINT care_plan_tasks_status_check CHECK (status IN ('todo', 'in_progress', 'done', 'cancelled')),
    CONSTRAINT care_plan_tasks_reason_check CHECK (
        (status = 'cancelled') = (status_reason IS NOT NULL)
        AND (status_reason IS NULL OR length(status_reason) BETWEEN 1 AND 500)),
    CONSTRAINT care_plan_tasks_completed_check CHECK ((status = 'done') = (completed_at IS NOT NULL)),
    CONSTRAINT care_plan_tasks_assignment_check
        CHECK ((assignee_id IS NULL) = (assigned_by IS NULL AND assigned_at IS NULL)),
    CONSTRAINT care_plan_tasks_version_positive CHECK (version >= 1)
);

CREATE INDEX care_plan_tasks_plan_idx ON care_plan_tasks (plan_id, due_date, created_at);
CREATE INDEX care_plan_tasks_assignee_idx ON care_plan_tasks (assignee_id, status) WHERE assignee_id IS NOT NULL;

-- A finished task stays finished, and the identity of a task never changes.
CREATE FUNCTION care_plan_tasks_guard() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'care_plan_tasks rows cannot be deleted; cancel them' USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.id <> OLD.id OR NEW.plan_id <> OLD.plan_id OR NEW.case_id <> OLD.case_id
            OR NEW.care_unit_id <> OLD.care_unit_id OR NEW.origin <> OLD.origin
            OR NEW.proposal_id IS DISTINCT FROM OLD.proposal_id
            OR NEW.created_by IS DISTINCT FROM OLD.created_by OR NEW.created_at <> OLD.created_at THEN
        RAISE EXCEPTION 'care_plan_tasks identity columns are immutable' USING ERRCODE = 'restrict_violation';
    END IF;
    IF OLD.status IN ('done', 'cancelled') THEN
        RAISE EXCEPTION 'a % task cannot change', OLD.status USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.version <> OLD.version + 1 THEN
        RAISE EXCEPTION 'version must advance by exactly one' USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER care_plan_tasks_guard
    BEFORE UPDATE OR DELETE ON care_plan_tasks
    FOR EACH ROW EXECUTE FUNCTION care_plan_tasks_guard();

-- One row per publication. The snapshot holds the published tasks exactly as approved.
CREATE TABLE care_plan_approvals (
    plan_id          uuid        NOT NULL REFERENCES care_plans (id),
    version          integer     NOT NULL,
    plan_revision    integer     NOT NULL,
    reviewer_id      uuid        NOT NULL,
    -- Only reviewers approve plans; the composite key makes the database say so as well.
    reviewer_role    text        NOT NULL DEFAULT 'reviewer',
    snapshot         jsonb       NOT NULL,
    snapshot_sha256  text        NOT NULL,
    task_count       integer     NOT NULL,
    approved_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (plan_id, version),
    CONSTRAINT care_plan_approvals_version_positive CHECK (version >= 1),
    CONSTRAINT care_plan_approvals_revision_check CHECK (plan_revision >= 1),
    CONSTRAINT care_plan_approvals_sha_check CHECK (snapshot_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT care_plan_approvals_snapshot_check CHECK (jsonb_typeof(snapshot) = 'array'),
    CONSTRAINT care_plan_approvals_task_count_check CHECK (task_count = jsonb_array_length(snapshot)),
    CONSTRAINT care_plan_approvals_reviewer_role_check CHECK (reviewer_role = 'reviewer'),
    CONSTRAINT care_plan_approvals_reviewer_fkey
        FOREIGN KEY (reviewer_id, reviewer_role) REFERENCES users (id, role)
);

CREATE TABLE care_plan_events (
    id               bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    plan_id          uuid        NOT NULL REFERENCES care_plans (id),
    task_id          uuid        REFERENCES care_plan_tasks (id),
    -- Null for changes made by the demo seed.
    actor_id         uuid        REFERENCES users (id),
    type             text        NOT NULL,
    from_status      text,
    to_status        text,
    changed_fields   text[]      NOT NULL DEFAULT '{}',
    task_version     integer,
    plan_revision    integer     NOT NULL,
    -- SHA-256 of the task's canonical content before and after the change (TaskContent).
    before_sha256    text,
    after_sha256     text,
    occurred_at      timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT care_plan_events_type_check CHECK (type IN
        ('task_created', 'task_updated', 'task_assigned', 'task_status_changed', 'plan_published')),
    CONSTRAINT care_plan_events_task_check CHECK ((type = 'plan_published') = (task_id IS NULL)),
    CONSTRAINT care_plan_events_status_change_check
        CHECK ((type = 'task_status_changed') = (from_status IS NOT NULL AND to_status IS NOT NULL)),
    CONSTRAINT care_plan_events_created_check CHECK (type <> 'task_created' OR before_sha256 IS NULL),
    CONSTRAINT care_plan_events_task_hash_check CHECK (task_id IS NULL OR after_sha256 IS NOT NULL),
    CONSTRAINT care_plan_events_sha_check CHECK (
        (before_sha256 IS NULL OR before_sha256 ~ '^[0-9a-f]{64}$')
        AND (after_sha256 IS NULL OR after_sha256 ~ '^[0-9a-f]{64}$'))
);

CREATE INDEX care_plan_events_plan_idx ON care_plan_events (plan_id, id);

CREATE FUNCTION care_plan_append_only() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME USING ERRCODE = 'restrict_violation';
END;
$$;

CREATE TRIGGER care_plan_events_append_only
    BEFORE UPDATE OR DELETE ON care_plan_events
    FOR EACH ROW EXECUTE FUNCTION care_plan_append_only();

CREATE TRIGGER care_plan_approvals_append_only
    BEFORE UPDATE OR DELETE ON care_plan_approvals
    FOR EACH ROW EXECUTE FUNCTION care_plan_append_only();
