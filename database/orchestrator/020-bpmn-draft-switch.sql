-- One private checkpoint for the inactive format. Same row, transaction and RLS as the active draft.
BEGIN;
ALTER TABLE orchestration.bpmn_work_order ADD COLUMN parked_assembly text;
GRANT SELECT(parked_assembly), UPDATE(parked_assembly) ON orchestration.bpmn_work_order TO :"app_role";
CREATE FUNCTION orchestration.clear_parked_draft() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog AS $$
BEGIN
 IF NEW.state IN ('COMPLETE','CANCELLED') THEN NEW.parked_assembly:=NULL; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER work_clear_parked BEFORE UPDATE OF state ON orchestration.bpmn_work_order
 FOR EACH ROW EXECUTE FUNCTION orchestration.clear_parked_draft();
COMMIT;
