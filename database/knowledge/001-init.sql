-- Выполняет отдельный владелец схемы в новой БД. Не запускать от имени приложения.
-- psql -v ON_ERROR_STOP=1 -v app_role=knowledge_app -f 001-init.sql
BEGIN;
CREATE EXTENSION IF NOT EXISTS vector;
CREATE SCHEMA knowledge;
CREATE TABLE knowledge.document (
  scope text NOT NULL, document_id text NOT NULL, active_revision text,
  approval_ref text, activation_version bigint NOT NULL DEFAULT 0, PRIMARY KEY(scope, document_id),
  CHECK ((active_revision IS NULL) = (approval_ref IS NULL))
);
CREATE TABLE knowledge.revision (
  scope text NOT NULL, document_id text NOT NULL, revision text NOT NULL,
  title text NOT NULL, source text NOT NULL, source_revision text NOT NULL, service text NOT NULL,
  content text NOT NULL, sha256 text NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
  embedding_digest text CHECK (embedding_digest ~ '^[0-9a-f]{64}$'),
  created_at timestamptz NOT NULL DEFAULT now(), created_by text NOT NULL,
  PRIMARY KEY(scope, document_id, revision),
  FOREIGN KEY(scope, document_id) REFERENCES knowledge.document
);
ALTER TABLE knowledge.document ADD CONSTRAINT active_revision_fk
  FOREIGN KEY(scope, document_id, active_revision) REFERENCES knowledge.revision;
CREATE TABLE knowledge.chunk (
  scope text NOT NULL, document_id text NOT NULL, revision text NOT NULL,
  chunk_index integer NOT NULL CHECK (chunk_index >= 0), content text NOT NULL,
  search_text tsvector GENERATED ALWAYS AS (to_tsvector('simple', content)) STORED,
  embedding vector,
  PRIMARY KEY(scope, document_id, revision, chunk_index),
  FOREIGN KEY(scope, document_id, revision) REFERENCES knowledge.revision
);
CREATE INDEX chunk_fts ON knowledge.chunk USING gin(search_text);
-- Для пилота используется точный векторный поиск. HNSW после измерений и фиксации размерности.
CREATE TABLE knowledge.activation (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  scope text NOT NULL, document_id text NOT NULL, previous_revision text,
  next_revision text, approval_ref text NOT NULL, changed_by text NOT NULL,
  changed_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY(scope, document_id) REFERENCES knowledge.document
);
CREATE TABLE knowledge.context_package (
  scope text NOT NULL, package_id uuid NOT NULL, story_id text NOT NULL,
  created_by text NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
  mode text NOT NULL, item_count integer NOT NULL CHECK (item_count >= 0),
  truncated boolean NOT NULL, PRIMARY KEY(scope, package_id)
);
CREATE TABLE knowledge.package_item (
  scope text NOT NULL, package_id uuid NOT NULL, position integer NOT NULL,
  document_id text NOT NULL, revision text NOT NULL, chunk_index integer NOT NULL,
  score double precision NOT NULL, activation_version bigint NOT NULL,
  PRIMARY KEY(scope, package_id, position),
  FOREIGN KEY(scope, package_id) REFERENCES knowledge.context_package,
  FOREIGN KEY(scope, document_id, revision, chunk_index) REFERENCES knowledge.chunk
);
-- Защита дополнительно к явному фильтру в запросах приложения.
DO $$
DECLARE table_name text;
BEGIN
  FOREACH table_name IN ARRAY ARRAY['document','revision','chunk','activation','context_package','package_item'] LOOP
    EXECUTE format('ALTER TABLE knowledge.%I ENABLE ROW LEVEL SECURITY', table_name);
    EXECUTE format('ALTER TABLE knowledge.%I FORCE ROW LEVEL SECURITY', table_name);
    EXECUTE format('CREATE POLICY scope_isolation ON knowledge.%I USING (scope = current_setting(''sdd.scope'', true)) WITH CHECK (scope = current_setting(''sdd.scope'', true))', table_name);
  END LOOP;
END $$;
REVOKE ALL ON SCHEMA knowledge FROM PUBLIC;
GRANT USAGE ON SCHEMA knowledge TO :"app_role";
GRANT SELECT, INSERT ON ALL TABLES IN SCHEMA knowledge TO :"app_role";
GRANT UPDATE (active_revision, approval_ref, activation_version) ON knowledge.document TO :"app_role";
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA knowledge TO :"app_role";
COMMIT;
