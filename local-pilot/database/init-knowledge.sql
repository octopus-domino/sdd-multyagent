\set ON_ERROR_STOP on
\getenv app_password SDD_KNOWLEDGE_DB_PASSWORD
-- Fresh synthetic database only. PostgreSQL entrypoint executes this as bootstrap administrator.
CREATE EXTENSION IF NOT EXISTS vector;
CREATE ROLE knowledge_owner NOLOGIN NOSUPERUSER NOBYPASSRLS;
CREATE ROLE knowledge_app LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE PASSWORD :'app_password';
REVOKE CONNECT ON DATABASE sdd_knowledge_test FROM PUBLIC;
GRANT CONNECT ON DATABASE sdd_knowledge_test TO knowledge_owner, knowledge_app;
GRANT CREATE ON DATABASE sdd_knowledge_test TO knowledge_owner;
SET ROLE knowledge_owner;
\set app_role knowledge_app
\i /sdd/knowledge-init.sql
RESET ROLE;
REVOKE CREATE ON DATABASE sdd_knowledge_test FROM knowledge_owner;
