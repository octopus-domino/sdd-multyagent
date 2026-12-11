-- Preserve all migration receipts. Permit one migration per distinct target publication.
BEGIN;
ALTER TABLE orchestration.bpmn_instance_migration DROP CONSTRAINT bpmn_instance_migration_scope_team_id_instance_id_key;
ALTER TABLE orchestration.bpmn_instance_migration ADD CONSTRAINT bpmn_migration_target_unique UNIQUE(scope,team_id,instance_id,target_publication_id);
CREATE TABLE orchestration.bpmn_consultation (
 scope text NOT NULL,team_id text NOT NULL,instance_id uuid NOT NULL,task_id text NOT NULL,id uuid NOT NULL,
 actor text NOT NULL,role text NOT NULL,input_sha256 text NOT NULL,artifact_sha256 text NOT NULL,
 question text NOT NULL,state text NOT NULL CHECK(state IN ('CLAIMED','COMPLETE','UNKNOWN')),
 answer text NOT NULL DEFAULT '',evidence jsonb NOT NULL DEFAULT '{}'::jsonb,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(scope,team_id,instance_id,id),
 FOREIGN KEY(scope,team_id,instance_id,task_id) REFERENCES orchestration.bpmn_work_order(scope,team_id,instance_id,task_id)
);
ALTER TABLE orchestration.bpmn_consultation ENABLE ROW LEVEL SECURITY;
ALTER TABLE orchestration.bpmn_consultation FORCE ROW LEVEL SECURITY;
CREATE POLICY team_access ON orchestration.bpmn_consultation
 USING(scope=current_setting('sdd.scope',true) AND team_id=current_setting('sdd.team',true))
 WITH CHECK(scope=current_setting('sdd.scope',true) AND team_id=current_setting('sdd.team',true));
GRANT SELECT,INSERT ON orchestration.bpmn_consultation TO :"app_role";
GRANT UPDATE(state,answer,evidence,updated_at) ON orchestration.bpmn_consultation TO :"app_role";
COMMIT;
