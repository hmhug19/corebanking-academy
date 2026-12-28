-- Rollback of 2026-12-28-flow-roleplay.sql. Run only after rolling the backend back: it drops every Kịch bản authors
-- have written, and that cannot be undone. The Mô phỏng luồng blocks themselves stay and can still be watched.
--   psql -h <host> -U dev_user -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-28-flow-roleplay.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

ALTER TABLE learning_hub.lesson_blocks DROP COLUMN IF EXISTS roleplay_model;

COMMIT;
