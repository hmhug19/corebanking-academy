-- Removes only the path "Người mới" (draft or published) with its stages and course list. Courses, enrolments and progress stay.
-- Run as dev_user after upgrade/2026-12-24-learning-paths.sql, on a database that was backed up and rehearsed on a copy.
-- Order: learning_path_newcomer_load.sql -> review the draft -> learning_path_newcomer_publish.sql.
-- Undo: learning_path_newcomer_rollback.sql. Single transaction: any error changes nothing.
--   psql -X -h <host> -U <user> -d <database> -v ON_ERROR_STOP=1 -f docs/sql/learning_path_newcomer_rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

-- SETTINGS: the same values as in learning_path_newcomer_load.sql.
CREATE TEMP TABLE path_settings ON COMMIT DROP AS
SELECT 'BIDV110B803'::text AS org_code, 'NGUOI-MOI'::text AS path_code;
-- END OF SETTINGS

DO $rollback$
DECLARE
    v_path bigint;
BEGIN
    SELECT p.path_id INTO v_path FROM learning_hub.learning_paths p
    JOIN learning_hub.orgs o ON o.org_id = p.owner_org_id
    JOIN path_settings s ON s.org_code = o.code AND s.path_code = p.code
    FOR UPDATE OF p;
    IF v_path IS NULL THEN
        RAISE EXCEPTION 'Không có lộ trình cần xóa.';
    END IF;
    DELETE FROM learning_hub.learning_path_courses WHERE path_id = v_path;
    DELETE FROM learning_hub.learning_path_stages WHERE path_id = v_path;
    DELETE FROM learning_hub.learning_paths WHERE path_id = v_path;
END
$rollback$;

COMMIT;
