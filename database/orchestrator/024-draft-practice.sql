-- Per-task exceptions are immutable with their parent binding. Never copy or replace a draft.
BEGIN;
SET LOCAL lock_timeout='5s';
ALTER TABLE orchestration.bpmn_practice_binding
 ADD COLUMN IF NOT EXISTS draft_versions jsonb NOT NULL DEFAULT '{}'::jsonb
 CHECK (jsonb_typeof(draft_versions)='object');
COMMIT;
