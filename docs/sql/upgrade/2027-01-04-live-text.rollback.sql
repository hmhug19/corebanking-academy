-- Rollback của 2027-01-04-live-text.sql. Chỉ chạy sau khi đã tắt cờ gõ chung và lùi backend. Chữ gõ trong vài giây cuối
-- mà chưa vào lesson_blocks.body sẽ mất; câu dưới phải trả 0 trước khi chạy:
--   select count(*) from learning_hub.draft_texts where html_number < last_number;
--   psql -h <host> -U dev_user -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2027-01-04-live-text.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

DROP TABLE IF EXISTS learning_hub.draft_publish_stops;
DROP TABLE IF EXISTS learning_hub.draft_text_changes;
DROP TABLE IF EXISTS learning_hub.draft_texts;

COMMIT;
