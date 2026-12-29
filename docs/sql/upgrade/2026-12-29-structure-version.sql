-- Đồng biên soạn: version riêng cho cấu trúc của bản nháp (thông tin khóa, chương, thứ tự bài, điều kiện hoàn thành),
-- để người sắp xếp khóa và người viết bài không từ chối nhau. Bản đã có nhận 0, không cần sửa dữ liệu.
-- Chạy bằng role dev_user. Chạy lại an toàn. Chạy TRƯỚC khi triển khai backend.
--   psql -h <host> -U dev_user -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-29-structure-version.sql
-- Rollback: docs/sql/upgrade/2026-12-29-structure-version.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

ALTER TABLE learning_hub.course_revisions ADD COLUMN IF NOT EXISTS structure_version bigint NOT NULL DEFAULT 0;
COMMENT ON COLUMN learning_hub.course_revisions.structure_version IS 'Version của riêng cấu trúc bản nháp; tăng mỗi lần lưu thông tin khóa, chương, thứ tự bài hoặc điều kiện hoàn thành.';

COMMIT;
