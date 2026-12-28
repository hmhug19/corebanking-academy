-- Nhập vai: a flow block may carry a Kịch bản (role, decisions, answer key) as one JSON document beside flow_model.
-- NULL keeps the block watch-only, so saved and published blocks need no change. The backend validates the document
-- and never returns it to a learner; the DB has no constraint on it.
-- Needs 2026-11-30-flow-model.sql. Run as dev_user (the backend's role). Safe to run again. Run it BEFORE deploying
-- the backend.
--   psql -h <host> -U dev_user -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-28-flow-roleplay.sql
-- Rollback: docs/sql/upgrade/2026-12-28-flow-roleplay.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

ALTER TABLE learning_hub.lesson_blocks ADD COLUMN IF NOT EXISTS roleplay_model jsonb;
COMMENT ON COLUMN learning_hub.lesson_blocks.roleplay_model IS 'Kịch bản Nhập vai của khối flow, gồm cả đáp án: JSON {"version": 1, "key", "role", "context", "decisions": [{id, step, situation, prompt, options: [{id, label, target, right, consequence, why}]}]}, tối đa 30 quyết định; NULL khi khối chỉ để xem. Không bao giờ trả cho học viên. Service kiểm tra, không có ràng buộc DB.';

COMMIT;
