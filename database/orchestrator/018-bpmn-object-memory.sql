BEGIN;
CREATE TABLE orchestration.bpmn_memory_object (
 scope text NOT NULL,team_id text NOT NULL,instance_id uuid NOT NULL,revision_id uuid NOT NULL,
 object_id text NOT NULL,kind text NOT NULL,body text NOT NULL,sha256 text NOT NULL,
 links jsonb NOT NULL CHECK(jsonb_typeof(links)='array'),
 PRIMARY KEY(scope,team_id,instance_id,revision_id,object_id),
 FOREIGN KEY(scope,team_id,instance_id,revision_id)
 REFERENCES orchestration.bpmn_artifact_revision(scope,team_id,instance_id,id),
 CHECK(sha256 ~ '^[0-9a-f]{64}$')
);
CREATE INDEX memory_object_history ON orchestration.bpmn_memory_object(scope,team_id,instance_id,object_id);
ALTER TABLE orchestration.bpmn_memory_object ENABLE ROW LEVEL SECURITY;
ALTER TABLE orchestration.bpmn_memory_object FORCE ROW LEVEL SECURITY;
CREATE POLICY team_access ON orchestration.bpmn_memory_object
 USING(scope=current_setting('sdd.scope',true) AND team_id=current_setting('sdd.team',true))
 WITH CHECK(scope=current_setting('sdd.scope',true) AND team_id=current_setting('sdd.team',true));
GRANT SELECT,INSERT ON orchestration.bpmn_memory_object TO :"app_role";
COMMIT;
