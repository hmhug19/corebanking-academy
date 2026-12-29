-- PostgreSQL 14+. Trang theo dõi khóa học tìm lượt thi gần nhất của từng lần học; thiếu chỉ mục này mỗi học viên phải
-- quét cả bảng lượt thi (đo với 5.000 học viên và 60.000 lượt thi: 14 giây, có chỉ mục còn dưới 0,1 giây).
-- Chạy bằng role dev_user, chạy lại an toàn. Lệnh khóa ghi quiz_attempts trong lúc tạo: chạy ngoài giờ thi.
BEGIN;

CREATE INDEX IF NOT EXISTS ix_asm_quiz_attempts_enrollment ON learning_hub.quiz_attempts (enrollment_id);

COMMIT;
