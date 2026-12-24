-- Learning path "Người mới: 30 ngày đầu" as a DRAFT: 3 stages, 4 required courses, 1 optional. Learners do not see it yet.
-- Run as dev_user after upgrade/2026-12-24-learning-paths.sql, on a database that was backed up and rehearsed on a copy.
-- Order: learning_path_newcomer_load.sql -> review the draft -> learning_path_newcomer_publish.sql.
-- Undo: learning_path_newcomer_rollback.sql. Single transaction: any error changes nothing.
--   psql -X -h <host> -U <user> -d <database> -v ON_ERROR_STOP=1 -f docs/sql/learning_path_newcomer_load.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

-- SETTINGS: check every value against the target database. The course codes below are those of the demo data.
CREATE TEMP TABLE path_settings ON COMMIT DROP AS
SELECT 'BIDV110B803'::text AS org_code, 'NGUOI-MOI'::text AS path_code, '000001'::text AS actor;

CREATE TEMP TABLE path_plan (stage_no int, course_no int, course_code text, required boolean) ON COMMIT DROP;
INSERT INTO path_plan VALUES
    (1, 1, 'FE-DEMO-C4', true),   -- Văn hóa và quy chế làm việc
    (1, 2, 'FE-DEMO-C6', true),   -- An toàn thông tin
    (2, 1, 'FE-DEMO-C1', true),   -- Tổng quan hệ thống Core Banking
    (3, 1, 'FE-DEMO-C2', true),   -- Quy trình quản lý thay đổi
    (3, 2, 'FE-DEMO-C3', false);  -- Vận hành cuối ngày EOD/COB
-- END OF SETTINGS

DO $load$
DECLARE
    v_set record;
    v_org bigint;
    v_path bigint;
    v_bad text;
BEGIN
    SELECT * INTO STRICT v_set FROM path_settings;
    SELECT org_id INTO v_org FROM learning_hub.orgs WHERE code = v_set.org_code AND status = 'active';
    IF v_org IS NULL THEN
        RAISE EXCEPTION 'Không có đơn vị đang hoạt động với mã %.', v_set.org_code;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM learning_hub.users WHERE user_id = v_set.actor AND status = 'active') THEN
        RAISE EXCEPTION 'Không có tài khoản đang hoạt động với mã cán bộ %.', v_set.actor;
    END IF;
    IF EXISTS (SELECT 1 FROM learning_hub.learning_paths WHERE owner_org_id = v_org AND code = v_set.path_code) THEN
        RAISE EXCEPTION 'Lộ trình % của đơn vị % đã tồn tại; không ghi đè.', v_set.path_code, v_set.org_code;
    END IF;
    SELECT string_agg(course_code, ', ') INTO v_bad
    FROM (SELECT course_code FROM path_plan GROUP BY course_code HAVING count(*) > 1) repeated;
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'Mã khóa bị lặp trong phần cấu hình: %.', v_bad;
    END IF;
    SELECT string_agg(p.course_code, ', ' ORDER BY p.stage_no, p.course_no) INTO v_bad
    FROM path_plan p
    WHERE (SELECT count(*) FROM learning_hub.courses c
           WHERE c.owner_org_id = v_org AND c.code = p.course_code) <> 1;
    IF v_bad IS NOT NULL THEN
        RAISE EXCEPTION 'Mỗi mã phải khớp đúng một khóa của đơn vị %; không khớp: %.', v_set.org_code, v_bad;
    END IF;

    INSERT INTO learning_hub.learning_paths
        (owner_org_id, code, name, description, audience, status, created_by, updated_by)
    VALUES (v_org, v_set.path_code, 'Người mới: 30 ngày đầu',
            'Những khóa cần học trong tháng đầu làm việc tại Ban.', 'Cán bộ mới vào Ban', 'draft',
            v_set.actor, v_set.actor)
    RETURNING path_id INTO v_path;

    INSERT INTO learning_hub.learning_path_stages
        (path_id, name, description, sort_no, due_days, created_by, updated_by)
    SELECT v_path, s.name, s.description, s.sort_no, s.due_days, v_set.actor, v_set.actor
    FROM (VALUES
        (1, 'Làm quen với Ban', 'Biết đầu mối, quy chế và nguyên tắc bảo mật.', 7),
        (2, 'Hiểu Core Banking', 'Mô tả được các phân hệ chính và luồng giao dịch.', 10),
        (3, 'Làm việc trên hệ thống', 'Biết một thay đổi đi qua những bước nào.', 13)
    ) AS s(sort_no, name, description, due_days);

    INSERT INTO learning_hub.learning_path_courses
        (path_id, stage_id, course_id, is_required, sort_no, created_by, updated_by)
    SELECT v_path, st.stage_id, c.course_id, p.required, p.course_no, v_set.actor, v_set.actor
    FROM path_plan p
    JOIN learning_hub.learning_path_stages st ON st.path_id = v_path AND st.sort_no = p.stage_no
    JOIN learning_hub.courses c ON c.owner_org_id = v_org AND c.code = p.course_code;

    IF (SELECT count(*) FROM learning_hub.learning_path_courses WHERE path_id = v_path)
        <> (SELECT count(*) FROM path_plan) THEN
        RAISE EXCEPTION 'Có khóa trong cấu hình không thuộc chặng nào.';
    END IF;
    RAISE NOTICE 'Đã nạp lộ trình % (path_id=%) ở trạng thái nháp.', v_set.path_code, v_path;
END
$load$;

COMMIT;
