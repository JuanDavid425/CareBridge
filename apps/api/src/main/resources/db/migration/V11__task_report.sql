-- Coordinator task report: open tasks that are past their due date or have nobody assigned, across
-- the cases a coordinator or reviewer is on.
--
--   report.read   coordinators and reviewers, unit scope; the report repeats the case list's rule
--                 (a case of one of the user's units whose care team includes the user)
--
-- The report only reads open tasks (todo, in_progress) of cases that are not closed, ordered by due
-- date then task id, so a partial index on exactly those rows serves the keyset pages and the
-- counts without touching finished tasks.

INSERT INTO role_permissions (role, permission, scope) VALUES
    ('coordinator', 'report.read', 'unit'),
    ('reviewer',    'report.read', 'unit');

CREATE INDEX care_plan_tasks_open_due_idx
    ON care_plan_tasks (care_unit_id, due_date, id)
    WHERE status IN ('todo', 'in_progress');
