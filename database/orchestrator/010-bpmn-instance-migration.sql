-- Additive, single-transaction migration journal. Never alter completed work or artifact history.
BEGIN;
CREATE TABLE orchestration.bpmn_instance_migration (
 scope text NOT NULL,team_id text NOT NULL,instance_id uuid NOT NULL,id uuid NOT NULL,
 source_publication_id uuid NOT NULL,target_publication_id uuid NOT NULL,
 old_task_id text NOT NULL,new_task_id text NOT NULL,legacy_review_task_id text NOT NULL,
 validation_task_id text NOT NULL,artifact_sha256 text NOT NULL,
 old_work jsonb NOT NULL,preview jsonb NOT NULL,actor text NOT NULL,reason text NOT NULL,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(scope,team_id,instance_id,id),
 UNIQUE(scope,team_id,instance_id),
 FOREIGN KEY(scope,team_id,instance_id) REFERENCES orchestration.bpmn_instance(scope,team_id,id),
 FOREIGN KEY(scope,team_id,source_publication_id) REFERENCES orchestration.bpmn_publication(scope,team_id,id),
 FOREIGN KEY(scope,team_id,target_publication_id) REFERENCES orchestration.bpmn_publication(scope,team_id,id),
 FOREIGN KEY(scope,team_id,instance_id,legacy_review_task_id) REFERENCES orchestration.bpmn_work_order(scope,team_id,instance_id,task_id),
 FOREIGN KEY(scope,team_id,instance_id,validation_task_id) REFERENCES orchestration.bpmn_work_order(scope,team_id,instance_id,task_id),
 CHECK(source_publication_id<>target_publication_id)
);
ALTER TABLE orchestration.bpmn_instance_migration ENABLE ROW LEVEL SECURITY;
ALTER TABLE orchestration.bpmn_instance_migration FORCE ROW LEVEL SECURITY;
CREATE POLICY team_access ON orchestration.bpmn_instance_migration
 USING(scope=current_setting('sdd.scope',true) AND team_id=current_setting('sdd.team',true))
 WITH CHECK(scope=current_setting('sdd.scope',true) AND team_id=current_setting('sdd.team',true));
GRANT SELECT,INSERT ON orchestration.bpmn_instance_migration TO :"app_role";
GRANT UPDATE(publication_id) ON orchestration.bpmn_instance TO :"app_role";
-- Flowable may retain a task ID for a mapped user-task wait state. Only the still-pending
-- row may be rebound; its original snapshot is kept in the append-only migration journal.
GRANT UPDATE(activity_id,operation,executor_kind,assignee,input_data,input_sha256) ON orchestration.bpmn_work_order TO :"app_role";
COMMIT;
