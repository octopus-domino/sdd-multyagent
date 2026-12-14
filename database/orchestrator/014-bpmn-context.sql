-- Append-only overrides, diagnostic receipts and lazy projections of immutable history.
BEGIN;
CREATE TABLE orchestration.bpmn_context_policy (
 scope text NOT NULL,team_id text NOT NULL,instance_id uuid NOT NULL,context_id uuid NOT NULL,
 publication_id uuid NOT NULL,actor text NOT NULL,policy jsonb NOT NULL,
 checkpoint text NOT NULL CHECK(checkpoint ~ '^[0-9a-f]{64}$'),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 version bigint GENERATED ALWAYS AS IDENTITY,
 PRIMARY KEY(scope,team_id,instance_id,checkpoint),
 FOREIGN KEY(scope,team_id,instance_id) REFERENCES orchestration.bpmn_instance(scope,team_id,id),
 FOREIGN KEY(scope,team_id,publication_id) REFERENCES orchestration.bpmn_publication(scope,team_id,id)
);
CREATE TABLE orchestration.bpmn_validation_retry (
 scope text NOT NULL,team_id text NOT NULL,instance_id uuid NOT NULL,task_id text NOT NULL,
 input_sha text NOT NULL,attempt integer NOT NULL CHECK(attempt BETWEEN 1 AND 3),
 actor text NOT NULL,receipt jsonb NOT NULL,created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(scope,team_id,instance_id,task_id,input_sha,attempt),
 FOREIGN KEY(scope,team_id,instance_id,task_id) REFERENCES orchestration.bpmn_work_order(scope,team_id,instance_id,task_id)
);
DO $$
DECLARE t text;
BEGIN
 FOREACH t IN ARRAY ARRAY['bpmn_context_policy','bpmn_validation_retry'] LOOP
  EXECUTE format('ALTER TABLE orchestration.%I ENABLE ROW LEVEL SECURITY',t);
  EXECUTE format('ALTER TABLE orchestration.%I FORCE ROW LEVEL SECURITY',t);
  EXECUTE format('CREATE POLICY team_access ON orchestration.%I USING (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true)) WITH CHECK (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true))',t);
 END LOOP;
END $$;
CREATE VIEW orchestration.bpmn_object_revision WITH (security_invoker=true) AS
 SELECT scope,team_id,instance_id,id AS revision_id,artifact_type,revision_no,
        obj->>'id' AS object_id,obj->>'kind' AS kind,obj,encode(sha256(convert_to(obj::text,'UTF8')),'hex') AS object_sha
 FROM orchestration.bpmn_artifact_revision CROSS JOIN LATERAL jsonb_array_elements(content::jsonb->'nodes') obj;
CREATE VIEW orchestration.bpmn_object_relation WITH (security_invoker=true) AS
 SELECT scope,team_id,instance_id,revision_id,object_id,link AS target_id
 FROM orchestration.bpmn_object_revision CROSS JOIN LATERAL jsonb_array_elements_text(obj->'links') link;
CREATE VIEW orchestration.bpmn_context_event WITH (security_invoker=true) AS
 SELECT scope,team_id,instance_id,task_id,completion_no,operation,actor,
 result_data->'_sdd'->>'artifactType' AS stage,result_data->'_sdd'->'inference'->'context' AS metrics,
 result_data->'_sdd'->>'reusedOpinionTaskId' AS reused_from,result_data->'_sdd'->'decisions' AS decisions,
 result_data->>'decision' AS decision,result_data->'_sdd'->'stageHandoffs' AS handoffs
 FROM orchestration.bpmn_work_order WHERE state='COMPLETE';
GRANT SELECT,INSERT ON orchestration.bpmn_context_policy,orchestration.bpmn_validation_retry TO :"app_role";
GRANT SELECT ON orchestration.bpmn_object_revision,orchestration.bpmn_object_relation,orchestration.bpmn_context_event TO :"app_role";
COMMIT;
