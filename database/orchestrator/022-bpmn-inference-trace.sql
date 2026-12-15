-- No prompts, object bodies, identifiers of read objects or authentication material.
BEGIN;
CREATE TABLE orchestration.bpmn_inference_trace (
 scope text NOT NULL, team_id text NOT NULL, instance_id uuid NOT NULL, dispatch_id uuid NOT NULL,
 calls integer NOT NULL, payload_bytes integer NOT NULL, batches integer NOT NULL,
 reads integer NOT NULL, repeats integer NOT NULL, omitted_bytes integer NOT NULL, writes integer NOT NULL,
 page_hashes text NOT NULL CHECK(length(page_hashes)<=16640),
 CHECK (calls>=0 AND payload_bytes>=0 AND batches BETWEEN 0 AND calls AND reads>=0
        AND repeats BETWEEN 0 AND reads AND omitted_bytes>=0 AND writes BETWEEN 0 AND calls),
 PRIMARY KEY(scope,team_id,instance_id,dispatch_id),
 FOREIGN KEY(scope,team_id,instance_id,dispatch_id)
 REFERENCES orchestration.bpmn_model_dispatch(scope,team_id,instance_id,dispatch_id)
);
ALTER TABLE orchestration.bpmn_inference_trace ENABLE ROW LEVEL SECURITY;
ALTER TABLE orchestration.bpmn_inference_trace FORCE ROW LEVEL SECURITY;
CREATE POLICY team_access ON orchestration.bpmn_inference_trace
 USING (scope=current_setting('sdd.scope',true) AND team_id=current_setting('sdd.team',true))
 WITH CHECK (scope=current_setting('sdd.scope',true) AND team_id=current_setting('sdd.team',true));
GRANT SELECT,INSERT ON orchestration.bpmn_inference_trace TO :"app_role";
COMMIT;
