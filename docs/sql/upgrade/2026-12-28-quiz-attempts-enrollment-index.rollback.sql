-- Không mất dữ liệu. Chạy sau khi đã gỡ backend có trang theo dõi khóa học, nếu không trang đó rất chậm.
BEGIN;

DROP INDEX IF EXISTS learning_hub.ix_asm_quiz_attempts_enrollment;

COMMIT;
