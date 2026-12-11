-- Append-only project revisions and launch receipts. No credentials in either document.
BEGIN;
CREATE TABLE orchestration.bpmn_project_revision (
 scope text NOT NULL, team_id text NOT NULL, id uuid NOT NULL, version integer NOT NULL CHECK(version>0),
 publication_id uuid NOT NULL, document jsonb NOT NULL, author text NOT NULL,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(scope,team_id,id,version),
 FOREIGN KEY(scope,team_id,publication_id) REFERENCES orchestration.bpmn_publication(scope,team_id,id)
);
CREATE TABLE orchestration.bpmn_project_snapshot (
 scope text NOT NULL, team_id text NOT NULL, instance_id uuid NOT NULL,
 project_id uuid, version integer, document text NOT NULL,
 sha256 text NOT NULL CHECK(sha256 ~ '^[a-f0-9]{64}$'),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(scope,team_id,instance_id),
 CHECK ((project_id IS NULL) = (version IS NULL)),
 FOREIGN KEY(scope,team_id,instance_id) REFERENCES orchestration.bpmn_instance(scope,team_id,id),
 FOREIGN KEY(scope,team_id,project_id,version) REFERENCES orchestration.bpmn_project_revision(scope,team_id,id,version)
);
DO $$
DECLARE t text;
BEGIN
 FOREACH t IN ARRAY ARRAY['bpmn_project_revision','bpmn_project_snapshot'] LOOP
  EXECUTE format('ALTER TABLE orchestration.%I ENABLE ROW LEVEL SECURITY',t);
  EXECUTE format('ALTER TABLE orchestration.%I FORCE ROW LEVEL SECURITY',t);
  EXECUTE format('CREATE POLICY team_access ON orchestration.%I USING (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true)) WITH CHECK (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true))',t);
 END LOOP;
END $$;
GRANT SELECT,INSERT ON orchestration.bpmn_project_revision,orchestration.bpmn_project_snapshot TO :"app_role";
COMMIT;
