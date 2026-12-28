-- XP for finishing Nhập vai: a weight on every configuration version (0 = none, so nothing changes until an administrator
-- sets one) and the ledger source ROLEPLAY (source_ref = course id + ':' + Kịch bản key).
-- Needs 2026-11-07-xp-ledger.sql. Run as dev_user (the backend's role). Safe to run again. Run it BEFORE deploying the
-- backend.
--   psql -h <host> -U dev_user -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-28-roleplay-xp.sql
-- Rollback: docs/sql/upgrade/2026-12-28-roleplay-xp.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

ALTER TABLE learning_hub.gamification_config_versions ADD COLUMN IF NOT EXISTS roleplay_xp integer NOT NULL DEFAULT 0;
ALTER TABLE learning_hub.gamification_config_versions
    DROP CONSTRAINT IF EXISTS ck_gamification_config_versions_roleplay_xp,
    ADD CONSTRAINT ck_gamification_config_versions_roleplay_xp CHECK (roleplay_xp >= 0);
COMMENT ON COLUMN learning_hub.gamification_config_versions.roleplay_xp IS 'XP khi giải hết quyết định của một Kịch bản Nhập vai, một lần mỗi khóa và Kịch bản; 0 là không cộng.';

ALTER TABLE learning_hub.xp_ledger
    DROP CONSTRAINT ck_xp_ledger_kind,
    ADD CONSTRAINT ck_xp_ledger_kind CHECK (source_kind IN ('LESSON', 'QUIZ_PASS', 'QUIZ_FIRST_TRY_BONUS', 'COURSE',
        'COMMUNITY', 'ADJUSTMENT', 'ROLEPLAY'));
COMMENT ON COLUMN learning_hub.xp_ledger.source_kind IS 'LESSON | QUIZ_PASS | QUIZ_FIRST_TRY_BONUS | COURSE | COMMUNITY | ADJUSTMENT | ROLEPLAY.';
COMMENT ON COLUMN learning_hub.xp_ledger.source_ref IS 'Mã thực thể nguồn: bài học gốc, đề, khóa, đóng góp, mã điều chỉnh hoặc khóa:mã Kịch bản.';

-- Rows the rollback parked as adjustments become ROLEPLAY again, so nobody earns the same Kịch bản twice.
ALTER TABLE learning_hub.xp_ledger DISABLE TRIGGER trg_xp_ledger_append_only;
UPDATE learning_hub.xp_ledger
   SET source_kind = 'ROLEPLAY', source_ref = substr(source_ref, length('roleplay:') + 1), reason = NULL
 WHERE source_kind = 'ADJUSTMENT' AND source_ref LIKE 'roleplay:%';
ALTER TABLE learning_hub.xp_ledger ENABLE TRIGGER trg_xp_ledger_append_only;

COMMIT;
