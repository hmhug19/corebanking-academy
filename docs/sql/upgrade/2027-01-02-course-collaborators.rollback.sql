-- Rollback của 2027-01-02-course-collaborators.sql. Chỉ chạy sau khi đã lùi backend.
-- MẤT danh sách người cùng soạn; phần họ đã viết vẫn còn trong khóa. Xem lại ai đã được mời ở nhật ký audit.
--   psql -h <host> -U dev_user -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2027-01-02-course-collaborators.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

DROP TABLE IF EXISTS learning_hub.course_collaborators;

COMMIT;
