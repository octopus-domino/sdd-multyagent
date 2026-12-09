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
REVOKE ALL ON SCHEMA orchestration FROM PUBLIC;
GRANT USAGE ON SCHEMA orchestration TO :"app_role";
GRANT SELECT, INSERT ON orchestration.run TO :"app_role";
GRANT UPDATE (version,status,state,updated_at) ON orchestration.run TO :"app_role";
COMMIT;
