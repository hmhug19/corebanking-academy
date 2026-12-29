-- Đồng biên soạn: kênh trực tiếp của trình soạn. Vé mở kênh và người đang mở bản nháp nằm trong DB để mọi instance
-- backend cùng thấy. Cả hai chỉ sống vài giây đến vài phút; mất dữ liệu ở đây không mất nội dung khóa học.
-- Chạy bằng role dev_user. Chạy lại an toàn. Chạy TRƯỚC khi triển khai backend.
--   psql -h <host> -U dev_user -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-30-editing-channel.sql
-- Rollback: docs/sql/upgrade/2026-12-30-editing-channel.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

CREATE TABLE IF NOT EXISTS learning_hub.draft_editing_tickets (
    ticket_hash varchar(64) PRIMARY KEY,
    course_id bigint NOT NULL,
    revision_id bigint NOT NULL,
    user_id varchar(20) NOT NULL,
    authorization_version bigint NOT NULL,
    session_id varchar(36),
    token_expires_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_draft_editing_tickets_expiry ON learning_hub.draft_editing_tickets (expires_at);
COMMENT ON TABLE learning_hub.draft_editing_tickets IS 'Vé dùng một lần để mở kênh trực tiếp của một bản nháp; xóa khi dùng hoặc hết hạn.';
COMMENT ON COLUMN learning_hub.draft_editing_tickets.ticket_hash IS 'SHA-256 của vé; vé gốc chỉ có ở trình duyệt.';
COMMENT ON COLUMN learning_hub.draft_editing_tickets.user_id IS 'Người xin vé (users.user_id, ID logic không FK).';
COMMENT ON COLUMN learning_hub.draft_editing_tickets.session_id IS 'Claim sid của phiên đăng nhập; NULL với token phát trước khi có mã phiên.';
COMMENT ON COLUMN learning_hub.draft_editing_tickets.token_expires_at IS 'Lúc phiên đăng nhập hết hạn; kênh đóng muộn nhất vào lúc này.';

CREATE TABLE IF NOT EXISTS learning_hub.draft_editing_presence (
    connection_id varchar(36) PRIMARY KEY,
    revision_id bigint NOT NULL,
    user_id varchar(20) NOT NULL,
    lesson_id bigint,
    connected_at timestamptz NOT NULL DEFAULT now(),
    seen_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_draft_editing_presence_revision ON learning_hub.draft_editing_presence (revision_id);
COMMENT ON TABLE learning_hub.draft_editing_presence IS 'Mỗi dòng là một trang đang mở bản nháp; dòng quá hạn seen_at là trang hoặc instance đã chết.';
COMMENT ON COLUMN learning_hub.draft_editing_presence.lesson_id IS 'Bài đang mở (course_lessons.lesson_id, ID logic không FK); NULL khi ở ngoài bài học.';
COMMENT ON COLUMN learning_hub.draft_editing_presence.seen_at IS 'Lần gần nhất instance giữ kết nối xác nhận trang còn mở.';

COMMIT;
