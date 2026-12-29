-- Đồng biên soạn: dấu "Đang sửa" của khối Mô phỏng luồng. Mỗi lúc một người sửa một luồng; người khác chỉ xem.
-- Dấu tự hết sau 3 phút không gia hạn. Mất dữ liệu ở đây không mất nội dung: version của bài mới là thứ bảo vệ dữ liệu.
-- Chạy bằng role dev_user. Chạy lại an toàn. Chạy TRƯỚC khi triển khai backend.
--   psql -h <host> -U dev_user -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-31-block-marks.sql
-- Rollback: docs/sql/upgrade/2026-12-31-block-marks.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

CREATE TABLE IF NOT EXISTS learning_hub.draft_block_marks (
    block_id bigint PRIMARY KEY,
    lesson_id bigint NOT NULL,
    revision_id bigint NOT NULL,
    user_id varchar(20) NOT NULL,
    taken_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_draft_block_marks_revision ON learning_hub.draft_block_marks (revision_id);
COMMENT ON TABLE learning_hub.draft_block_marks IS 'Ai đang sửa khối Mô phỏng luồng nào; chỉ để người khác khỏi sửa trùng, không chặn lưu.';
COMMENT ON COLUMN learning_hub.draft_block_marks.block_id IS 'Khối đang sửa (lesson_blocks.block_id, ID logic không FK).';
COMMENT ON COLUMN learning_hub.draft_block_marks.expires_at IS 'Hết hiệu lực nếu trang không gia hạn; lấy từ đồng hồ DB.';

COMMIT;
