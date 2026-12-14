-- Per-instance opt-in. The launch snapshot, work ledger and Flowable state remain immutable here.
BEGIN;
CREATE TABLE orchestration.bpmn_run_memory (
 scope text NOT NULL, team_id text NOT NULL, instance_id uuid NOT NULL,
 context_id uuid NOT NULL, publication_id uuid NOT NULL, actor text NOT NULL,
 policy jsonb NOT NULL CHECK(policy->>'contextMode' IN ('COMPACT','FULL') AND policy ? 'contextMode'),
 checkpoint text NOT NULL CHECK(checkpoint ~ '^[a-f0-9]{64}$'),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(scope,team_id,instance_id),
 FOREIGN KEY(scope,team_id,instance_id) REFERENCES orchestration.bpmn_instance(scope,team_id,id),
 FOREIGN KEY(scope,team_id,publication_id) REFERENCES orchestration.bpmn_publication(scope,team_id,id)
);
CREATE TABLE orchestration.bpmn_model_usage (
 scope text NOT NULL, team_id text NOT NULL, instance_id uuid NOT NULL, request_id uuid NOT NULL,
 role_key text NOT NULL, stage text NOT NULL, operation text NOT NULL,
 input_tokens bigint CHECK(input_tokens>=0), output_tokens bigint CHECK(output_tokens>=0),
 cached_tokens bigint CHECK(cached_tokens>=0 AND cached_tokens<=input_tokens),
 model_name text, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(scope,team_id,instance_id,request_id),
 FOREIGN KEY(scope,team_id,instance_id) REFERENCES orchestration.bpmn_instance(scope,team_id,id)
);
DO $$
DECLARE t text;
BEGIN
 FOREACH t IN ARRAY ARRAY['bpmn_run_memory','bpmn_model_usage'] LOOP
  EXECUTE format('ALTER TABLE orchestration.%I ENABLE ROW LEVEL SECURITY',t);
  EXECUTE format('ALTER TABLE orchestration.%I FORCE ROW LEVEL SECURITY',t);
  EXECUTE format('CREATE POLICY team_access ON orchestration.%I USING (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true)) WITH CHECK (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true))',t);
 END LOOP;
END $$;
GRANT SELECT,INSERT ON orchestration.bpmn_run_memory,orchestration.bpmn_model_usage TO :"app_role";
COMMIT;
