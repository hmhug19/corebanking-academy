-- Rollback of 2026-12-24-learning-paths.sql. Drops every learning path with its stages and course lists; enrolments and
-- course progress are untouched. Deploy a frontend and a backend without learning paths first.
--   psql -h <host> -U <user> -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-24-learning-paths.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

DROP TABLE IF EXISTS learning_hub.learning_path_courses;
DROP TABLE IF EXISTS learning_hub.learning_path_stages;
DROP TABLE IF EXISTS learning_hub.learning_paths;

COMMIT;
