-- Additive authoring-only migration. Run as orchestration_owner, with app_role set.
BEGIN;
CREATE TABLE orchestration.bpmn_draft (
 scope text NOT NULL, team_id text NOT NULL, id uuid NOT NULL, group_id uuid NOT NULL,
 template_id text, template_revision integer, name text NOT NULL, version integer NOT NULL CHECK(version>=0),
 xml text NOT NULL CHECK(octet_length(xml)<=240000), sha256 text NOT NULL CHECK(sha256 ~ '^[0-9a-f]{64}$'),
 author text NOT NULL, updated_at timestamptz NOT NULL DEFAULT now(), archived boolean NOT NULL DEFAULT false,
 PRIMARY KEY(scope,team_id,id), UNIQUE(scope,team_id,group_id,template_id)
);
CREATE INDEX bpmn_draft_team ON orchestration.bpmn_draft(scope,team_id,archived,updated_at);
CREATE TABLE orchestration.bpmn_draft_revision (
 scope text NOT NULL,team_id text NOT NULL,id uuid NOT NULL,version integer NOT NULL,
 name text NOT NULL,xml text NOT NULL CHECK(octet_length(xml)<=240000),sha256 text NOT NULL CHECK(sha256 ~ '^[0-9a-f]{64}$'),
 author text NOT NULL,created_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(scope,team_id,id,version),FOREIGN KEY(scope,team_id,id) REFERENCES orchestration.bpmn_draft(scope,team_id,id)
);
DO $$
DECLARE t text;
BEGIN
 FOREACH t IN ARRAY ARRAY['bpmn_draft','bpmn_draft_revision'] LOOP
  EXECUTE format('ALTER TABLE orchestration.%I ENABLE ROW LEVEL SECURITY',t);
  EXECUTE format('ALTER TABLE orchestration.%I FORCE ROW LEVEL SECURITY',t);
  EXECUTE format('CREATE POLICY team_access ON orchestration.%I USING (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true)) WITH CHECK (scope=current_setting(''sdd.scope'',true) AND team_id=current_setting(''sdd.team'',true))',t);
 END LOOP;
END $$;
GRANT SELECT,INSERT ON orchestration.bpmn_draft,orchestration.bpmn_draft_revision TO :"app_role";
GRANT UPDATE(name,version,xml,sha256,author,updated_at,archived) ON orchestration.bpmn_draft TO :"app_role";
COMMIT;
