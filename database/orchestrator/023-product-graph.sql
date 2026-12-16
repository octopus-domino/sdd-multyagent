BEGIN;
CREATE TABLE orchestration.bpmn_graph_event (
 scope text NOT NULL,team_id text NOT NULL,project_id uuid NOT NULL,project_version integer NOT NULL,
 proposal uuid NOT NULL,kind text NOT NULL CHECK(kind IN ('PROPOSE','APPROVE','REJECT')),
 actor text NOT NULL,base text NOT NULL,body text NOT NULL,created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(scope,team_id,project_id,proposal,kind),
 FOREIGN KEY(scope,team_id,project_id,project_version)
 REFERENCES orchestration.bpmn_project_revision(scope,team_id,id,version)
);
CREATE UNIQUE INDEX graph_verdict ON orchestration.bpmn_graph_event(scope,team_id,project_id,proposal) WHERE kind<>'PROPOSE';
CREATE TABLE orchestration.bpmn_graph_pin (
 scope text NOT NULL,team_id text NOT NULL,instance_id uuid NOT NULL,body text NOT NULL,sha256 text NOT NULL,
 PRIMARY KEY(scope,team_id,instance_id),
 FOREIGN KEY(scope,team_id,instance_id) REFERENCES orchestration.bpmn_project_snapshot(scope,team_id,instance_id)
);
DO $$
DECLARE t text;
BEGIN
 FOREACH t IN ARRAY ARRAY['bpmn_graph_event','bpmn_graph_pin'] LOOP
  EXECUTE format('ALTER TABLE orchestration.%I ENABLE ROW LEVEL SECURITY',t);
  EXECUTE format('ALTER TABLE orchestration.%I FORCE ROW LEVEL SECURITY',t);
  EXECUTE format('CREATE POLICY team_access ON orchestration.%I USING (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true)) WITH CHECK (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true))',t);
 END LOOP;
END $$;
GRANT SELECT,INSERT ON orchestration.bpmn_graph_event,orchestration.bpmn_graph_pin TO :"app_role";
COMMIT;
