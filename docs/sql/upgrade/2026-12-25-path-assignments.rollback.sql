-- Rollback of 2026-12-25-path-assignments.sql. Assignments made by a learning path stay and become ordinary ones, with
-- their recipients and due dates; only the link to the path is lost. Deploy a backend without path assignments first.
--   psql -h <host> -U <user> -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-25-path-assignments.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

DROP INDEX IF EXISTS learning_hub.uq_course_assignments_path;
ALTER TABLE learning_hub.course_assignments DROP COLUMN IF EXISTS path_id;

COMMIT;
