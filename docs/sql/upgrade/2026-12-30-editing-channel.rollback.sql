-- Rollback của 2026-12-30-editing-channel.sql. Chỉ chạy sau khi đã lùi backend: backend mới cần hai bảng này.
-- Không mất nội dung khóa học; người đang mở trình soạn chỉ mất kết nối trực tiếp.
--   psql -h <host> -U dev_user -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-30-editing-channel.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

DROP TABLE IF EXISTS learning_hub.draft_editing_presence;
DROP TABLE IF EXISTS learning_hub.draft_editing_tickets;

COMMIT;
