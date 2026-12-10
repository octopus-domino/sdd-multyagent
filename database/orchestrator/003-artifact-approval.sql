-- Доменный реестр согласований. Выполнять владельцем схемы, не ролью приложения.
BEGIN;
CREATE TABLE orchestration.approval_policy (
  scope text NOT NULL, id uuid NOT NULL, version integer NOT NULL CHECK(version>0),
  config jsonb NOT NULL, sha256 text NOT NULL CHECK(sha256 ~ '^[0-9a-f]{64}$'),
  author text NOT NULL, dmn_xml text NOT NULL, parallel_xml text NOT NULL, sequential_xml text NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY(scope,id), UNIQUE(scope,version)
);
CREATE TABLE orchestration.approval_active (
  scope text PRIMARY KEY, policy_id uuid,
  FOREIGN KEY(scope,policy_id) REFERENCES orchestration.approval_policy(scope,id)
);
CREATE TABLE orchestration.approval_state (
  scope text NOT NULL, run_id uuid NOT NULL, version integer NOT NULL CHECK(version>=0),
  synced_run_version integer NOT NULL, state jsonb NOT NULL,
  checked_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY(scope,run_id), FOREIGN KEY(scope,run_id) REFERENCES orchestration.run(scope,id)
);
CREATE INDEX approval_state_scan ON orchestration.approval_state(scope,checked_at,run_id);
CREATE TABLE orchestration.approval_event (
  scope text NOT NULL, id uuid NOT NULL, run_id uuid NOT NULL, round_id uuid,
  kind text NOT NULL, actor text NOT NULL, recipient text,
  details jsonb NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY(scope,id), FOREIGN KEY(scope,run_id) REFERENCES orchestration.run(scope,id)
);
CREATE INDEX approval_event_run ON orchestration.approval_event(scope,run_id,created_at,id);
CREATE INDEX approval_event_inbox ON orchestration.approval_event(scope,recipient,created_at,id);
DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['approval_policy','approval_active','approval_state','approval_event'] LOOP
    EXECUTE format('ALTER TABLE orchestration.%I ENABLE ROW LEVEL SECURITY',t);
    EXECUTE format('ALTER TABLE orchestration.%I FORCE ROW LEVEL SECURITY',t);
    EXECUTE format('CREATE POLICY scope_access ON orchestration.%I USING (scope=current_setting(''sdd.scope'',true)) WITH CHECK (scope=current_setting(''sdd.scope'',true))',t);
  END LOOP;
END $$;
GRANT SELECT, INSERT ON orchestration.approval_policy,orchestration.approval_active,orchestration.approval_state,orchestration.approval_event TO :"app_role";
GRANT UPDATE(policy_id) ON orchestration.approval_active TO :"app_role";
GRANT UPDATE(version,synced_run_version,state,checked_at) ON orchestration.approval_state TO :"app_role";
COMMIT;
