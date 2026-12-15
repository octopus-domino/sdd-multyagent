-- Immutable dispatches survive gateway failures and worker restarts. NULL dispatch on legacy receipts.
BEGIN;
CREATE TABLE orchestration.bpmn_model_dispatch (
 scope text NOT NULL, team_id text NOT NULL, instance_id uuid NOT NULL, dispatch_id uuid NOT NULL,
 task_id text, role_key text NOT NULL, stage text NOT NULL, operation text NOT NULL,
 epoch text NOT NULL, strategy text NOT NULL, request_bytes integer NOT NULL CHECK(request_bytes>=0),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(scope,team_id,instance_id,dispatch_id),
 FOREIGN KEY(scope,team_id,instance_id) REFERENCES orchestration.bpmn_instance(scope,team_id,id)
);
ALTER TABLE orchestration.bpmn_model_dispatch ENABLE ROW LEVEL SECURITY;
ALTER TABLE orchestration.bpmn_model_dispatch FORCE ROW LEVEL SECURITY;
CREATE POLICY team_access ON orchestration.bpmn_model_dispatch
 USING (scope=current_setting('sdd.scope',true) AND team_id=current_setting('sdd.team',true))
 WITH CHECK (scope=current_setting('sdd.scope',true) AND team_id=current_setting('sdd.team',true));
GRANT SELECT,INSERT ON orchestration.bpmn_model_dispatch TO :"app_role";
ALTER TABLE orchestration.bpmn_model_usage
 ADD COLUMN dispatch_id uuid, ADD COLUMN mcp_calls integer, ADD COLUMN mcp_bytes integer,
 ADD UNIQUE(scope,team_id,instance_id,dispatch_id),
 ADD FOREIGN KEY(scope,team_id,instance_id,dispatch_id)
 REFERENCES orchestration.bpmn_model_dispatch(scope,team_id,instance_id,dispatch_id);
COMMIT;
