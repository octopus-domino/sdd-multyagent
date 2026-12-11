"""Read-only pre-shutdown guard for the dedicated local pilot database."""
import os
import runpy
from pathlib import Path

if os.environ.get("SDD_LOCAL_INFRA") != "podman":
    raise SystemExit("Expected the existing Podman pilot.")
pg = runpy.run_path(str(Path(__file__).with_name("migrate-bpmn.py")))["pg"]
pg.check_podman_target()
pg.credentials(False)
idle = pg.sql(pg.DATABASE, """
SELECT NOT EXISTS (
    SELECT 1 FROM orchestration.bpmn_work_order w
    JOIN orchestration.bpmn_instance i ON (i.scope,i.team_id,i.id)=(w.scope,w.team_id,w.instance_id)
    WHERE i.state='ACTIVE' AND (w.state='CLAIMED' OR
        (w.state='PENDING' AND w.executor_kind IN ('AGENT','SERVICE')))
) AND NOT EXISTS (
    SELECT 1 FROM orchestration.bpmn_consultation WHERE state='CLAIMED'
);
""")
if idle != "t":
    raise SystemExit("Work or consultation in flight. Wait for a human checkpoint and retry.")
print("PASS: no running or queued automatic BPMN work.")
