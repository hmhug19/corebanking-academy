-- Publishes the draft path "Người mới": from here every learner of the unit sees it.
-- Run as dev_user after upgrade/2026-12-24-learning-paths.sql, on a database that was backed up and rehearsed on a copy.
-- Order: learning_path_newcomer_load.sql -> review the draft -> learning_path_newcomer_publish.sql.
-- Undo: learning_path_newcomer_rollback.sql. Single transaction: any error changes nothing.
--   psql -X -h <host> -U <user> -d <database> -v ON_ERROR_STOP=1 -f docs/sql/learning_path_newcomer_publish.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

-- SETTINGS: the same values as in learning_path_newcomer_load.sql.
CREATE TEMP TABLE path_settings ON COMMIT DROP AS
SELECT 'BIDV110B803'::text AS org_code, 'NGUOI-MOI'::text AS path_code, '000001'::text AS actor;
-- END OF SETTINGS

DO $publish$
DECLARE
    v_set record;
    v_path learning_hub.learning_paths%ROWTYPE;
    v_bad text;
BEGIN
    SELECT * INTO STRICT v_set FROM path_settings;
    SELECT p.* INTO v_path FROM learning_hub.learning_paths p
    JOIN learning_hub.orgs o ON o.org_id = p.owner_org_id
    WHERE o.code = v_set.org_code AND p.code = v_set.path_code
    FOR UPDATE OF p;
    IF v_path.path_id IS NULL OR v_path.status <> 'draft' THEN
        RAISE EXCEPTION 'Không có lộ trình nháp % của đơn vị %.', v_set.path_code, v_set.org_code;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM learning_hub.learning_path_stages WHERE path_id = v_path.path_id) THEN
        RAISE EXCEPTION 'Lộ trình chưa có chặng nào.';
    END IF;
    SELECT string_agg(s.name, ', ' ORDER BY s.sort_no) INTO v_bad
    FROM learning_hub.learning_path_stages s
    WHERE s.path_id = v_path.path_id AND NOT EXISTS (
        SELECT 1 FROM learning_hub.learning_path_courses pc WHERE pc.stage_id = s.stage_id AND pc.is_required);
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'Chặng chưa có khóa bắt buộc: %.', v_bad;
    END IF;
    -- Optional courses count too: a learner must be able to open everything the map shows.
    SELECT string_agg(coalesce(c.code, 'course_id=' || pc.course_id), ', ' ORDER BY pc.stage_id, pc.sort_no) INTO v_bad
    FROM learning_hub.learning_path_courses pc
    LEFT JOIN learning_hub.courses c ON c.course_id = pc.course_id
    LEFT JOIN learning_hub.course_revisions r ON r.revision_id = c.published_revision_id
    LEFT JOIN learning_hub.training_programs p ON p.program_id = r.program_id
    LEFT JOIN learning_hub.training_fields f ON f.field_id = p.field_id
    LEFT JOIN learning_hub.business_modules m ON m.module_id = r.module_id
    WHERE pc.path_id = v_path.path_id AND NOT (
        coalesce(c.lifecycle_status = 'active' AND r.state = 'published', false)
        AND coalesce(p.status = 'published' AND f.status = 'published', false)
        AND (r.module_id IS NULL OR coalesce(m.status = 'published', false)));
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'Khóa chưa xuất bản hoặc đang ngừng: %. Xuất bản các khóa này rồi chạy lại.', v_bad;
    END IF;

    UPDATE learning_hub.learning_paths
    SET status = 'published', updated_by = v_set.actor, update_time = now(), row_version = row_version + 1
    WHERE path_id = v_path.path_id;
    RAISE NOTICE 'Đã phát hành lộ trình % (path_id=%).', v_set.path_code, v_path.path_id;
END
$publish$;

COMMIT;
