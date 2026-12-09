-- Отдельная тестовая БД, отдельный владелец, непривилегированная роль приложения.
BEGIN;
CREATE SCHEMA orchestration;
CREATE TABLE orchestration.run (
  scope text NOT NULL,
  id uuid NOT NULL,
  version integer NOT NULL CHECK (version >= 0),
  status text NOT NULL CHECK (status IN ('READY','RUNNING','WAITING_HUMAN','BLOCKED','COMPLETE')),
  state jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY(scope,id)
);
CREATE INDEX run_ready ON orchestration.run(scope,status,created_at,id);
ALTER TABLE orchestration.run ENABLE ROW LEVEL SECURITY;
ALTER TABLE orchestration.run FORCE ROW LEVEL SECURITY;
CREATE POLICY run_scope ON orchestration.run USING (scope=current_setting('sdd.scope',true))
  WITH CHECK (scope=current_setting('sdd.scope',true));
CREATE TABLE orchestration.transition (
  scope text NOT NULL, run_id uuid NOT NULL, version integer NOT NULL,
  status text NOT NULL, step integer NOT NULL, attempts integer NOT NULL,
  reason text, recorded_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY(scope,run_id,version),
  FOREIGN KEY(scope,run_id) REFERENCES orchestration.run(scope,id)
);
ALTER TABLE orchestration.transition ENABLE ROW LEVEL SECURITY;
ALTER TABLE orchestration.transition FORCE ROW LEVEL SECURITY;
CREATE POLICY transition_scope ON orchestration.transition USING (scope=current_setting('sdd.scope',true))
  WITH CHECK (scope=current_setting('sdd.scope',true));
GRANT SELECT, INSERT ON orchestration.transition TO :"app_role";
REVOKE ALL ON SCHEMA orchestration FROM PUBLIC;
GRANT USAGE ON SCHEMA orchestration TO :"app_role";
GRANT SELECT, INSERT ON orchestration.run TO :"app_role";
GRANT UPDATE (version,status,state,updated_at) ON orchestration.run TO :"app_role";
COMMIT;
