-- Additive queue metadata. No existing product or legacy history is removed.
BEGIN;
ALTER TABLE orchestration.bpmn_work_order
  ADD COLUMN attempt_count integer NOT NULL DEFAULT 0 CHECK(attempt_count>=0),
  ADD COLUMN next_attempt_at timestamptz NOT NULL DEFAULT now(),
  ADD COLUMN claim_token uuid,
  ADD COLUMN lease_until timestamptz,
  ADD COLUMN failure_code text;
CREATE INDEX bpmn_dispatch_ready ON orchestration.bpmn_work_order(scope,team_id,next_attempt_at,created_at)
  WHERE state='PENDING' AND executor_kind IN ('AGENT','SERVICE');
CREATE INDEX bpmn_dispatch_expired ON orchestration.bpmn_work_order(scope,team_id,lease_until)
  WHERE state='CLAIMED';
GRANT UPDATE(attempt_count,next_attempt_at,claim_token,lease_until,failure_code)
  ON orchestration.bpmn_work_order TO :"app_role";
COMMIT;
