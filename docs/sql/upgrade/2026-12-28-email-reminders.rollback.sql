-- Rollback of 2026-12-28-email-reminders.sql. The email history and the choices to turn reminder emails off are lost;
-- in-app reminders, assignments and progress stay. Deploy the previous backend first.
--   psql -h <host> -U <user> -d <database> -v ON_ERROR_STOP=1 -f docs/sql/upgrade/2026-12-28-email-reminders.rollback.sql
BEGIN;
SET LOCAL lock_timeout = '5s';

ALTER TABLE learning_hub.learner_preferences DROP COLUMN IF EXISTS reminder_email_off;
DROP TABLE IF EXISTS learning_hub.email_delivery_items;
DROP TABLE IF EXISTS learning_hub.email_deliveries;
DROP TABLE IF EXISTS learning_hub.email_reminder_state;

COMMIT;
