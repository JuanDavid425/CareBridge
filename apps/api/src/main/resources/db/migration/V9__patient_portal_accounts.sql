-- Patient demo portal: which synthetic patient a patient account is, and which cases it may see.
--
-- A patient account stands for one synthetic patient (users.patient_id), and can only be linked
-- to that patient's cases. Caregiver accounts have no patient of their own; they are linked to
-- the cases they help with. The portal only ever shows the latest published plan of a linked case
-- (care_plan_approvals), never live tasks or proposals.

ALTER TABLE users ADD COLUMN patient_id uuid REFERENCES patients (id);

ALTER TABLE users ADD CONSTRAINT users_patient_id_only_for_patients
    CHECK (patient_id IS NULL OR role = 'patient');

-- One portal account per synthetic patient.
CREATE UNIQUE INDEX users_patient_id_key ON users (patient_id) WHERE patient_id IS NOT NULL;

-- Portal lists start from the account.
CREATE INDEX case_portal_links_user_idx ON case_portal_links (user_id, case_id);

-- A patient account's links must point at cases of its own patient.
CREATE FUNCTION case_portal_links_patient_match() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.role = 'patient' AND NOT EXISTS (
            SELECT 1
              FROM users u
              JOIN discharge_cases c ON c.patient_id = u.patient_id
             WHERE u.id = NEW.user_id AND c.id = NEW.case_id) THEN
        RAISE EXCEPTION 'a patient account can only be linked to its own patient''s cases'
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER case_portal_links_patient_match
    BEFORE INSERT OR UPDATE ON case_portal_links
    FOR EACH ROW EXECUTE FUNCTION case_portal_links_patient_match();

-- Remapping a patient account, or moving a case to another patient, would leave existing links
-- pointing at someone else's case: remove the links first.
CREATE FUNCTION users_patient_id_guard() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.patient_id IS DISTINCT FROM OLD.patient_id
            AND EXISTS (SELECT 1 FROM case_portal_links l WHERE l.user_id = NEW.id AND l.role = 'patient') THEN
        RAISE EXCEPTION 'unlink the patient account''s cases before changing its patient'
            USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER users_patient_id_guard
    BEFORE UPDATE OF patient_id ON users
    FOR EACH ROW EXECUTE FUNCTION users_patient_id_guard();

CREATE FUNCTION discharge_cases_patient_guard() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.patient_id <> OLD.patient_id
            AND EXISTS (SELECT 1 FROM case_portal_links l WHERE l.case_id = NEW.id AND l.role = 'patient') THEN
        RAISE EXCEPTION 'unlink the case''s patient account before changing its patient'
            USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER discharge_cases_patient_guard
    BEFORE UPDATE OF patient_id ON discharge_cases
    FOR EACH ROW EXECUTE FUNCTION discharge_cases_patient_guard();
