-- An assignment can belong to a learning path: course_assignments.path_id, empty for every assignment made by hand, and at
-- most one assignment per path, course and revision. Nothing is backfilled. Run once, as dev_user, on a DB that already has
-- learning_hub_learning.sql (a new DB gets the column from that file).
-- Single transaction: running it twice fails at ADD COLUMN and changes nothing. Run it BEFORE deploying the backend: the
-- column is mapped, so the backend does not start without it. The previous backend keeps working with the column there.
--   psql -h <host> -U <user> -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-25-path-assignments.sql
-- Rollback: docs/sql/upgrade/2026-12-25-path-assignments.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

ALTER TABLE learning_hub.course_assignments ADD COLUMN path_id bigint;
COMMENT ON COLUMN learning_hub.course_assignments.path_id IS 'Lộ trình tạo đợt giao (learning_paths.path_id, ID logic không FK); NULL là giao bằng tay. Đợt có path_id chỉ xem ở Giao học, hạn nằm ở từng người nhận.';
CREATE UNIQUE INDEX uq_course_assignments_path ON learning_hub.course_assignments (path_id, course_id, revision_id)
    WHERE path_id IS NOT NULL;

COMMIT;
