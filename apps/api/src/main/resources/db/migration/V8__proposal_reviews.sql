-- Reviewer decisions on task proposals.
--
--   pending → accepted    the proposal became a plan task as the model wrote it
--   pending → edited      the proposal became a plan task after the reviewer changed some fields
--   pending → rejected    no task; the reviewer said why
--   pending → superseded  the note got a newer version, so the span no longer points at the
--                         current text; nobody can decide on it any more
--
-- A decided proposal never changes, and the proposal row always keeps what the model proposed. The
-- approved_* columns hold what the reviewer approved, so the edit diff can be shown at any time
-- even after the task itself moves on. Accepting writes the task, the plan revision and a
-- 'task_from_proposal' audit event in the same transaction (care_plan_tasks.proposal_id is unique).

ALTER TABLE task_proposals
    DROP CONSTRAINT task_proposals_status_check,
    ADD CONSTRAINT task_proposals_status_check
        CHECK (status IN ('pending', 'accepted', 'edited', 'rejected', 'superseded')),
    -- Only reviewers decide on proposals; the composite key makes the database say so as well.
    ADD COLUMN reviewer_role          text NOT NULL DEFAULT 'reviewer',
    ADD COLUMN decision_reason        text,
    ADD COLUMN edited_fields          text[] NOT NULL DEFAULT '{}',
    ADD COLUMN superseded_by_version  integer,
    ADD COLUMN proposed_due_date      date,
    ADD COLUMN approved_kind          text,
    ADD COLUMN approved_title         text,
    ADD COLUMN approved_instructions  text,
    ADD COLUMN approved_audience      text,
    ADD COLUMN approved_due_date      date,
    ADD CONSTRAINT task_proposals_reviewer_role_check CHECK (reviewer_role = 'reviewer'),
    ADD CONSTRAINT task_proposals_reviewer_fkey
        FOREIGN KEY (reviewed_by, reviewer_role) REFERENCES users (id, role),
    ADD CONSTRAINT task_proposals_reason_check CHECK (
        (status = 'rejected') = (decision_reason IS NOT NULL)
        AND (decision_reason IS NULL OR (length(decision_reason) BETWEEN 1 AND 500
                                         AND decision_reason !~ '[[:cntrl:]]'))),
    ADD CONSTRAINT task_proposals_superseded_check CHECK (
        (status = 'superseded') = (superseded_by_version IS NOT NULL)
        AND (superseded_by_version IS NULL OR superseded_by_version > source_version)),
    ADD CONSTRAINT task_proposals_approved_check CHECK (
        (status IN ('accepted', 'edited')) = (approved_kind IS NOT NULL)
        AND (approved_kind IS NULL) = (approved_title IS NULL)
        AND (approved_kind IS NULL) = (approved_instructions IS NULL)
        AND (approved_kind IS NULL) = (approved_audience IS NULL)
        AND (approved_kind IS NULL) = (approved_due_date IS NULL)
        AND (proposed_due_date IS NULL OR approved_kind IS NOT NULL)),
    ADD CONSTRAINT task_proposals_approved_values_check CHECK (
        (approved_kind IS NULL OR approved_kind IN
            ('follow_up_appointment', 'medication_review', 'education', 'home_care', 'equipment', 'other'))
        AND (approved_audience IS NULL OR approved_audience IN ('patient', 'caregiver', 'care_team'))
        AND (approved_title IS NULL OR (length(approved_title) BETWEEN 1 AND 120
                                        AND approved_title = btrim(approved_title)
                                        AND approved_title !~ '[[:cntrl:]]'))
        AND (approved_instructions IS NULL OR length(approved_instructions) <= 1000)),
    ADD CONSTRAINT task_proposals_edited_fields_check CHECK (
        edited_fields <@ ARRAY['kind', 'title', 'instructions', 'audience', 'dueDate']::text[]
        AND (status = 'edited') = (cardinality(edited_fields) > 0));

-- What the model proposed never changes; a pending proposal is decided once and then stays as it is.
CREATE FUNCTION task_proposals_guard() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'task_proposals rows cannot be deleted' USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.id <> OLD.id OR NEW.plan_id <> OLD.plan_id OR NEW.case_id <> OLD.case_id
            OR NEW.extraction_job_id <> OLD.extraction_job_id OR NEW.kind <> OLD.kind OR NEW.title <> OLD.title
            OR NEW.instructions <> OLD.instructions OR NEW.audience <> OLD.audience
            OR NEW.due_in_days IS DISTINCT FROM OLD.due_in_days OR NEW.confidence <> OLD.confidence
            OR NEW.source_document_id <> OLD.source_document_id OR NEW.source_version <> OLD.source_version
            OR NEW.source_text_sha256 <> OLD.source_text_sha256 OR NEW.span_start <> OLD.span_start
            OR NEW.span_end <> OLD.span_end OR NEW.created_at <> OLD.created_at THEN
        RAISE EXCEPTION 'what a proposal proposed cannot change' USING ERRCODE = 'restrict_violation';
    END IF;
    IF OLD.status <> 'pending' OR NEW.status = 'pending' THEN
        RAISE EXCEPTION 'a proposal is decided once: % to %', OLD.status, NEW.status
            USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER task_proposals_guard
    BEFORE UPDATE OR DELETE ON task_proposals
    FOR EACH ROW EXECUTE FUNCTION task_proposals_guard();

-- Pending proposals per document, for invalidation after a new note version.
CREATE INDEX task_proposals_pending_source_idx
    ON task_proposals (source_document_id, source_version) WHERE status = 'pending';

-- A task created from a proposal: changed_fields lists what the reviewer edited, after_sha256 the
-- task as created. There is no before hash: the proposal row itself is the "before".
ALTER TABLE care_plan_events
    DROP CONSTRAINT care_plan_events_type_check,
    ADD CONSTRAINT care_plan_events_type_check CHECK (type IN
        ('task_created', 'task_from_proposal', 'task_updated', 'task_assigned', 'task_status_changed',
         'plan_published')),
    DROP CONSTRAINT care_plan_events_created_check,
    ADD CONSTRAINT care_plan_events_created_check
        CHECK (type NOT IN ('task_created', 'task_from_proposal') OR before_sha256 IS NULL);
