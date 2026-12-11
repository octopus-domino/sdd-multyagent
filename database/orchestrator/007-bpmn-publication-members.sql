-- Immutable source membership and origin mapping for package publications.
BEGIN;
ALTER TABLE orchestration.bpmn_publication ADD COLUMN source_members jsonb NOT NULL DEFAULT '[]'::jsonb;
ALTER TABLE orchestration.bpmn_publication ADD COLUMN node_origins jsonb NOT NULL DEFAULT '{}'::jsonb;
COMMIT;
