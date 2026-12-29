-- Rollback của 2026-12-29-structure-version.sql. Chỉ chạy sau khi đã lùi backend: backend mới cần cột này.
-- Không mất nội dung khóa học, chỉ mất số version của cấu trúc.
--   psql -h <host> -U dev_user -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-29-structure-version.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

ALTER TABLE learning_hub.course_revisions DROP COLUMN IF EXISTS structure_version;

COMMIT;
