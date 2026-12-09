-- Дополнительная миграция. Выполнять владельцем схемы, не ролью приложения.
BEGIN;
CREATE TABLE orchestration.workspace_note (
  scope text NOT NULL,
  run_id uuid NOT NULL,
  id uuid NOT NULL,
  step_id text NOT NULL,
  attempt integer NOT NULL CHECK(attempt > 0),
  draft_sha256 text NOT NULL CHECK(draft_sha256 ~ '^[0-9a-f]{64}$'),
  line_number integer CHECK(line_number > 0),
  author text NOT NULL,
  body text NOT NULL CHECK(char_length(body) BETWEEN 1 AND 1500),
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY(scope, run_id, id),
  FOREIGN KEY(scope, run_id) REFERENCES orchestration.run(scope,id)
);
CREATE INDEX workspace_note_order ON orchestration.workspace_note(scope,run_id,created_at,id);
ALTER TABLE orchestration.workspace_note ENABLE ROW LEVEL SECURITY;
ALTER TABLE orchestration.workspace_note FORCE ROW LEVEL SECURITY;
CREATE POLICY workspace_note_scope ON orchestration.workspace_note
  USING (scope=current_setting('sdd.scope',true)) WITH CHECK (scope=current_setting('sdd.scope',true));
GRANT SELECT, INSERT ON orchestration.workspace_note TO :"app_role";
COMMIT;
