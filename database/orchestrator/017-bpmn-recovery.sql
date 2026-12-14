BEGIN;
ALTER TABLE orchestration.bpmn_work_order
 ADD COLUMN attempt_log jsonb NOT NULL DEFAULT '[]'::jsonb,
 ADD COLUMN recovery_checkpoint jsonb;
GRANT UPDATE(recovery_checkpoint) ON orchestration.bpmn_work_order TO :"app_role";

-- The application cannot replace the audit array. Each event commits with the transition.
CREATE FUNCTION orchestration.record_work_attempt() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog AS $$
DECLARE at_time timestamptz:=clock_timestamp();
BEGIN
 IF OLD.state IS DISTINCT FROM NEW.state OR NEW.failure_code IS DISTINCT FROM OLD.failure_code THEN
   NEW.attempt_log := OLD.attempt_log || jsonb_build_array(jsonb_strip_nulls(jsonb_build_object(
     'at',at_time,'actor',NEW.actor,'from',OLD.state,'state',NEW.state,
     'attempt',CASE WHEN OLD.state='CLAIMED' THEN OLD.attempt_count ELSE NEW.attempt_count END,
     'code',coalesce(NEW.failure_code,OLD.failure_code),
     'elapsedMs',CASE WHEN OLD.state='CLAIMED' THEN
       greatest(0,floor(extract(epoch from (at_time-OLD.updated_at))*1000)) END,
     'checkpoint',NEW.recovery_checkpoint IS NOT NULL)));
 END IF;
 IF NEW.state='COMPLETE' OR NEW.state='CANCELLED' THEN NEW.recovery_checkpoint:=NULL; END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER work_attempt BEFORE UPDATE ON orchestration.bpmn_work_order
 FOR EACH ROW EXECUTE FUNCTION orchestration.record_work_attempt();
COMMIT;
