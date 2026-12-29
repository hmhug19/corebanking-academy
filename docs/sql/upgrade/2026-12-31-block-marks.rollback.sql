-- Rollback của 2026-12-31-block-marks.sql. Chỉ chạy sau khi đã lùi backend. Không mất nội dung khóa học.
--   psql -h <host> -U dev_user -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-31-block-marks.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

DROP TABLE IF EXISTS learning_hub.draft_block_marks;

COMMIT;
