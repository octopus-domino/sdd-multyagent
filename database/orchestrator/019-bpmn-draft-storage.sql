-- Keep progress small. PostgreSQL TOAST handles the private draft under the same row lock and RLS.
BEGIN;
ALTER TABLE orchestration.bpmn_work_order ADD COLUMN assembly_body text;
GRANT SELECT(assembly_body) ON orchestration.bpmn_work_order TO :"app_role";
CREATE FUNCTION orchestration.split_work_draft() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog AS $$
BEGIN
 IF NEW.assembly IS NULL OR NEW.state IN ('COMPLETE','CANCELLED') THEN
   NEW.assembly_body:=NULL;
   NEW.assembly:=NULL;
 ELSIF NEW.assembly IS DISTINCT FROM OLD.assembly THEN
   IF octet_length(NEW.assembly::text)>262144 THEN
     NEW.assembly_body:=NEW.assembly::text;
     NEW.assembly:=jsonb_build_object('protocol',NEW.assembly->'protocol',
       'filled',NEW.assembly->'filled','total',NEW.assembly->'total','pages',NEW.assembly->'pages',
       'savedChars',NEW.assembly->'savedChars','stored',true);
   ELSE
     NEW.assembly_body:=NULL;
   END IF;
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER work_draft_storage BEFORE UPDATE OF assembly,state ON orchestration.bpmn_work_order
 FOR EACH ROW EXECUTE FUNCTION orchestration.split_work_draft();
COMMIT;
