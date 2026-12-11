-- Immutable revision and evidence journal, written atomically with Flowable completion.
BEGIN;
ALTER TABLE orchestration.bpmn_work_order ADD COLUMN completion_no bigint;
GRANT UPDATE(completion_no) ON orchestration.bpmn_work_order TO :"app_role";
CREATE UNIQUE INDEX bpmn_work_completion_no ON orchestration.bpmn_work_order(scope,team_id,instance_id,completion_no)
 WHERE completion_no IS NOT NULL;
CREATE TABLE orchestration.bpmn_artifact_revision (
 scope text NOT NULL,team_id text NOT NULL,instance_id uuid NOT NULL,id uuid NOT NULL,
 artifact_type text NOT NULL,revision_no integer NOT NULL CHECK(revision_no>0),
 source_task_id text NOT NULL,content text NOT NULL,sha256 text NOT NULL,author text NOT NULL,
 metadata jsonb NOT NULL,created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(scope,team_id,instance_id,id),
 UNIQUE(scope,team_id,instance_id,artifact_type,revision_no),
 UNIQUE(scope,team_id,instance_id,source_task_id),
 FOREIGN KEY(scope,team_id,instance_id,source_task_id) REFERENCES orchestration.bpmn_work_order(scope,team_id,instance_id,task_id)
);
CREATE TABLE orchestration.bpmn_artifact_event (
 scope text NOT NULL,team_id text NOT NULL,instance_id uuid NOT NULL,task_id text NOT NULL,
 revision_id uuid NOT NULL,completion_no bigint NOT NULL,kind text NOT NULL,actor text NOT NULL,
 evidence jsonb NOT NULL,dependency_pins jsonb NOT NULL,created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(scope,team_id,instance_id,task_id),
 UNIQUE(scope,team_id,instance_id,completion_no),
 FOREIGN KEY(scope,team_id,instance_id,revision_id) REFERENCES orchestration.bpmn_artifact_revision(scope,team_id,instance_id,id),
 FOREIGN KEY(scope,team_id,instance_id,task_id) REFERENCES orchestration.bpmn_work_order(scope,team_id,instance_id,task_id)
);
DO $$
DECLARE t text;
BEGIN
 FOREACH t IN ARRAY ARRAY['bpmn_artifact_revision','bpmn_artifact_event'] LOOP
  EXECUTE format('ALTER TABLE orchestration.%I ENABLE ROW LEVEL SECURITY',t);
  EXECUTE format('ALTER TABLE orchestration.%I FORCE ROW LEVEL SECURITY',t);
  EXECUTE format('CREATE POLICY team_access ON orchestration.%I USING (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true)) WITH CHECK (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true))',t);
 END LOOP;
END $$;
GRANT SELECT,INSERT ON orchestration.bpmn_artifact_revision,orchestration.bpmn_artifact_event TO :"app_role";
COMMIT;
