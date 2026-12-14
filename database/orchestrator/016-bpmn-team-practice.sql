-- Operator-maintained professional guidance. Neither table stores access credentials.
BEGIN;
CREATE TABLE orchestration.bpmn_team_practice (
 scope text NOT NULL, team_id text NOT NULL, version integer NOT NULL CHECK (version>0),
 actor text NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 document jsonb NOT NULL CHECK (jsonb_typeof(document)='object' AND octet_length(document::text)<=200000),
 PRIMARY KEY(scope,team_id,version)
);
CREATE TABLE orchestration.bpmn_practice_binding (
 scope text NOT NULL, team_id text NOT NULL, instance_id uuid NOT NULL, version integer NOT NULL,
 actor text NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 sequence bigint GENERATED ALWAYS AS IDENTITY, PRIMARY KEY(scope,team_id,instance_id,sequence),
 FOREIGN KEY(scope,team_id,instance_id) REFERENCES orchestration.bpmn_instance(scope,team_id,id),
 FOREIGN KEY(scope,team_id,version) REFERENCES orchestration.bpmn_team_practice(scope,team_id,version)
);
DO $$
DECLARE t text;
BEGIN
 FOREACH t IN ARRAY ARRAY['bpmn_team_practice','bpmn_practice_binding'] LOOP
  EXECUTE format('ALTER TABLE orchestration.%I ENABLE ROW LEVEL SECURITY',t);
  EXECUTE format('ALTER TABLE orchestration.%I FORCE ROW LEVEL SECURITY',t);
  EXECUTE format('CREATE POLICY team_access ON orchestration.%I USING (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true)) WITH CHECK (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true))',t);
 END LOOP;
END $$;
GRANT SELECT,INSERT ON orchestration.bpmn_team_practice,orchestration.bpmn_practice_binding TO :"app_role";
COMMIT;
