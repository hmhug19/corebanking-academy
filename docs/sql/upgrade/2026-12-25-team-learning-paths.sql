-- Learning paths of a Nhóm (team): the owner team of a path, at most one draft or published path per team, and the menu
-- function LEARNING_PATH_MANAGEMENT ("Lộ trình của nhóm", /admin/paths) for ADMIN, SUPER_ADMIN and INSTRUCTOR.
-- Paths already loaded keep owner_team_id NULL: they stay paths of the whole unit.
-- Run once, as dev_user, on a DB that already has 2026-12-24-learning-paths.sql (a new DB gets all of this from the
-- baseline files). Single transaction: running it twice fails at ADD COLUMN and changes nothing.
-- Run it BEFORE deploying the backend: ddl-auto=validate refuses to start without the column.
-- Only the menu entry is granted; who may manage which path is decided by scope checks in the backend.
--   psql -h <host> -U <user> -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-25-team-learning-paths.sql
-- Rollback: docs/sql/upgrade/2026-12-25-team-learning-paths.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

ALTER TABLE learning_hub.learning_paths ADD COLUMN owner_team_id bigint;
COMMENT ON COLUMN learning_hub.learning_paths.owner_team_id IS 'Nhóm sở hữu lộ trình (teams.team_id, ID logic không FK), thuộc đơn vị owner_org_id; NULL là lộ trình của cả đơn vị.';

-- Mỗi nhóm có tối đa một lộ trình nháp hoặc đang dùng; lộ trình ngừng dùng không giới hạn.
CREATE UNIQUE INDEX uq_learning_paths_live_team ON learning_hub.learning_paths (owner_team_id)
    WHERE status IN ('draft', 'published');

INSERT INTO learning_hub.functions(code, name, route_pattern, sort_no)
SELECT v.code, v.name, v.route_pattern, v.sort_no
FROM (VALUES ('LEARNING_PATH_MANAGEMENT', 'Lộ trình của nhóm', '/admin/paths', 57)) AS v(code, name, route_pattern, sort_no)
WHERE NOT EXISTS (SELECT 1 FROM learning_hub.functions f WHERE f.code = v.code);

INSERT INTO learning_hub.role_functions(role_id, function_id)
SELECT r.role_id, f.function_id
FROM learning_hub.roles r
CROSS JOIN learning_hub.functions f
WHERE f.code = 'LEARNING_PATH_MANAGEMENT'
  AND r.code IN ('ADMIN', 'SUPER_ADMIN', 'INSTRUCTOR')
  AND NOT EXISTS (
      SELECT 1 FROM learning_hub.role_functions rf WHERE rf.role_id = r.role_id AND rf.function_id = f.function_id);

COMMIT;
