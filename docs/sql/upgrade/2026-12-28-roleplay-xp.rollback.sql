-- Rollback of 2026-12-28-roleplay-xp.sql. Run only after rolling the backend back.
-- Learners keep the XP they earned: every ROLEPLAY row becomes an ADJUSTMENT row with the same amount and time, because
-- the older backend does not know the source. source_ref 'roleplay:<course>:<key>' lets the upgrade script turn them back.
-- The weight an administrator set is lost on every configuration version.
--   psql -h <host> -U dev_user -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-28-roleplay-xp.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

ALTER TABLE learning_hub.xp_ledger DISABLE TRIGGER trg_xp_ledger_append_only;
UPDATE learning_hub.xp_ledger
   SET source_kind = 'ADJUSTMENT', source_ref = 'roleplay:' || source_ref, reason = 'XP nhập vai đã nhận'
 WHERE source_kind = 'ROLEPLAY';
ALTER TABLE learning_hub.xp_ledger ENABLE TRIGGER trg_xp_ledger_append_only;

ALTER TABLE learning_hub.xp_ledger
    DROP CONSTRAINT ck_xp_ledger_kind,
    ADD CONSTRAINT ck_xp_ledger_kind CHECK (source_kind IN ('LESSON', 'QUIZ_PASS', 'QUIZ_FIRST_TRY_BONUS', 'COURSE',
        'COMMUNITY', 'ADJUSTMENT'));
COMMENT ON COLUMN learning_hub.xp_ledger.source_kind IS 'LESSON | QUIZ_PASS | QUIZ_FIRST_TRY_BONUS | COURSE | COMMUNITY | ADJUSTMENT.';
COMMENT ON COLUMN learning_hub.xp_ledger.source_ref IS 'Mã thực thể nguồn: bài học gốc, đề, khóa, đóng góp hoặc mã điều chỉnh.';

ALTER TABLE learning_hub.gamification_config_versions DROP COLUMN IF EXISTS roleplay_xp;

COMMIT;
