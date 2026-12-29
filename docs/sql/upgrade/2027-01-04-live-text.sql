-- Đồng biên soạn: gõ chung văn bản của một bài. Nội dung chính thức vẫn là lesson_blocks.body; các bảng này chỉ giữ
-- thay đổi đang gõ của bản nháp và bị xóa khi xuất bản.
-- Chạy bằng role dev_user. Chạy lại an toàn. Chạy TRƯỚC khi triển khai backend; tính năng tắt cho tới khi bật cờ.
--   psql -h <host> -U dev_user -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2027-01-04-live-text.sql
-- Rollback: docs/sql/upgrade/2027-01-04-live-text.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

CREATE TABLE IF NOT EXISTS learning_hub.draft_texts (
    block_id bigint PRIMARY KEY,
    lesson_id bigint NOT NULL,
    revision_id bigint NOT NULL,
    document_id uuid NOT NULL DEFAULT gen_random_uuid(),
    schema_version integer NOT NULL,
    state bytea NOT NULL,
    state_number bigint NOT NULL DEFAULT 0,
    last_number bigint NOT NULL DEFAULT 0,
    html_number bigint NOT NULL DEFAULT 0,
    html_problem varchar(10),
    size_bytes bigint NOT NULL,
    updated_by varchar(20) NOT NULL,
    create_time timestamptz NOT NULL DEFAULT now(),
    update_time timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_draft_texts_revision ON learning_hub.draft_texts (revision_id);
COMMENT ON TABLE learning_hub.draft_texts IS 'Văn bản đang gõ chung của một khối chữ trong bản nháp. Nội dung chính thức là lesson_blocks.body.';
COMMENT ON COLUMN learning_hub.draft_texts.block_id IS 'Khối chữ (lesson_blocks.block_id, ID logic không FK).';
COMMENT ON COLUMN learning_hub.draft_texts.document_id IS 'Đổi khi văn bản bị xóa rồi tạo lại; trang giữ bản cũ không được gửi vào bản mới vì chữ sẽ lặp.';
COMMENT ON COLUMN learning_hub.draft_texts.schema_version IS 'Phiên bản cấu trúc văn bản của trình soạn; trang cũ hơn không được ghi.';
COMMENT ON COLUMN learning_hub.draft_texts.state IS 'Trạng thái Yjs đã gộp mọi thay đổi tới state_number.';
COMMENT ON COLUMN learning_hub.draft_texts.last_number IS 'Số của thay đổi mới nhất; cấp khi đang giữ khóa dòng này.';
COMMENT ON COLUMN learning_hub.draft_texts.html_number IS 'lesson_blocks.body đã chứa mọi thay đổi tới số này.';
COMMENT ON COLUMN learning_hub.draft_texts.html_problem IS 'Vì sao chưa lưu được HTML: long (quá dài) hoặc images (quá nhiều ảnh); NULL khi không vướng.';

CREATE TABLE IF NOT EXISTS learning_hub.draft_text_changes (
    block_id bigint NOT NULL,
    change_number bigint NOT NULL,
    change bytea NOT NULL,
    user_id varchar(20) NOT NULL,
    create_time timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (block_id, change_number)
);
COMMENT ON TABLE learning_hub.draft_text_changes IS 'Thay đổi Yjs chưa gộp vào draft_texts.state.';

CREATE TABLE IF NOT EXISTS learning_hub.draft_publish_stops (
    revision_id bigint PRIMARY KEY,
    user_id varchar(20) NOT NULL,
    stops_until timestamptz NOT NULL
);
COMMENT ON TABLE learning_hub.draft_publish_stops IS 'Tạm ngừng nhận thay đổi văn bản trong lúc xuất bản; tự hết trong 30 giây.';

COMMIT;
