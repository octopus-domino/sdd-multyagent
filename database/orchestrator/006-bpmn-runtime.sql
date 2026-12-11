-- Additive, read-only integration profile. No legacy run changes.
BEGIN;
CREATE TABLE orchestration.bpmn_publication (
 scope text NOT NULL,team_id text NOT NULL,id uuid NOT NULL,draft_id uuid NOT NULL,draft_version integer NOT NULL,
 source_sha256 text NOT NULL,definition_id text NOT NULL,compiled_sha256 text NOT NULL,contract jsonb NOT NULL,
 profile text NOT NULL,author text NOT NULL,created_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(scope,team_id,id),UNIQUE(scope,team_id,definition_id),
 FOREIGN KEY(scope,team_id,draft_id,draft_version) REFERENCES orchestration.bpmn_draft_revision(scope,team_id,id,version)
);
CREATE TABLE orchestration.bpmn_instance (
 scope text NOT NULL,team_id text NOT NULL,id uuid NOT NULL,publication_id uuid NOT NULL,engine_id text NOT NULL,
 story_id text NOT NULL,creator text NOT NULL,state text NOT NULL CHECK(state IN ('ACTIVE','ENDED','CANCELLED')),
 created_at timestamptz NOT NULL DEFAULT now(),updated_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(scope,team_id,id),UNIQUE(engine_id),FOREIGN KEY(scope,team_id,publication_id) REFERENCES orchestration.bpmn_publication(scope,team_id,id)
);
CREATE UNIQUE INDEX bpmn_one_active_story ON orchestration.bpmn_instance(scope,team_id,story_id) WHERE state='ACTIVE';
CREATE TABLE orchestration.bpmn_work_order (
 scope text NOT NULL,team_id text NOT NULL,instance_id uuid NOT NULL,task_id text NOT NULL,
 activity_id text NOT NULL,operation text NOT NULL,executor_kind text NOT NULL,assignee text NOT NULL,
 state text NOT NULL CHECK(state IN ('PENDING','CLAIMED','COMPLETE','UNKNOWN','CANCELLED')),
 input_data jsonb NOT NULL,input_sha256 text NOT NULL,result_data jsonb,actor text,
 created_at timestamptz NOT NULL DEFAULT now(),updated_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(scope,team_id,instance_id,task_id),FOREIGN KEY(scope,team_id,instance_id) REFERENCES orchestration.bpmn_instance(scope,team_id,id)
);
DO $$
DECLARE t text;
BEGIN
 FOREACH t IN ARRAY ARRAY['bpmn_publication','bpmn_instance','bpmn_work_order'] LOOP
  EXECUTE format('ALTER TABLE orchestration.%I ENABLE ROW LEVEL SECURITY',t);
  EXECUTE format('ALTER TABLE orchestration.%I FORCE ROW LEVEL SECURITY',t);
  EXECUTE format('CREATE POLICY team_access ON orchestration.%I USING (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true)) WITH CHECK (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true))',t);
 END LOOP;
END $$;
GRANT SELECT,INSERT ON orchestration.bpmn_publication,orchestration.bpmn_instance,orchestration.bpmn_work_order TO :"app_role";
GRANT UPDATE(state,updated_at) ON orchestration.bpmn_instance TO :"app_role";
GRANT UPDATE(state,result_data,actor,updated_at) ON orchestration.bpmn_work_order TO :"app_role";
COMMIT;
