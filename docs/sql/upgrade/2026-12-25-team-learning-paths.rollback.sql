-- Rollback of 2026-12-25-team-learning-paths.sql. Deletes every path of a Nhóm with its stages, course lists, members and their opened stages, then
-- the owner column and the menu function. Paths of the whole unit, enrolments and course progress are untouched.
-- Deploy a backend and a frontend without team paths first. If 2026-12-25-path-assignments.sql has run, roll it back
-- before this one, so no assignment keeps pointing to a deleted path.
--   psql -h <host> -U <user> -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-25-team-learning-paths.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

DELETE FROM learning_hub.learning_path_courses
WHERE path_id IN (SELECT path_id FROM learning_hub.learning_paths WHERE owner_team_id IS NOT NULL);
DELETE FROM learning_hub.learning_path_stages
WHERE path_id IN (SELECT path_id FROM learning_hub.learning_paths WHERE owner_team_id IS NOT NULL);
DELETE FROM learning_hub.learning_paths WHERE owner_team_id IS NOT NULL;

DROP TABLE IF EXISTS learning_hub.learning_path_stage_progress;
DROP TABLE IF EXISTS learning_hub.learning_path_members;
DROP INDEX IF EXISTS learning_hub.uq_learning_paths_live_team;
ALTER TABLE learning_hub.learning_paths DROP COLUMN IF EXISTS owner_team_id;

DELETE FROM learning_hub.role_functions
WHERE function_id IN (SELECT function_id FROM learning_hub.functions WHERE code = 'LEARNING_PATH_MANAGEMENT');
DELETE FROM learning_hub.functions WHERE code = 'LEARNING_PATH_MANAGEMENT';

COMMIT;
