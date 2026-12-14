-- Private to the claimed work order. Never returned as result_data or an artifact.
BEGIN;
ALTER TABLE orchestration.bpmn_work_order ADD COLUMN assembly jsonb
 CHECK (assembly IS NULL OR (jsonb_typeof(assembly)='object' AND octet_length(assembly::text)<=524288));
GRANT UPDATE(assembly) ON orchestration.bpmn_work_order TO :"app_role";
COMMIT;
