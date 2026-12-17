"""Read-only pre-shutdown guard for the dedicated local pilot database."""
import os
import re
import runpy
from pathlib import Path

# Mirror RunDispatch's budget pause and RunPassport.paused. A finite retry,
# including one scheduled in the future, can become runnable during cutover.
CHECK = """
WITH activity AS (
    SELECT w.instance_id,
        CASE WHEN w.state='CLAIMED' THEN 'claimed'
             WHEN w.state='PENDING' AND w.executor_kind='AGENT'
              AND w.failure_code IN ('operation-token-limit','stage-token-limit',
                                     'story-token-limit','missing-token-usage')
              AND w.next_attempt_at='infinity'
              AND w.claim_token IS NULL AND w.lease_until IS NULL THEN 'paused'
             ELSE 'queued' END AS reason
    FROM orchestration.bpmn_work_order w
    JOIN orchestration.bpmn_instance i ON (i.scope,i.team_id,i.id)=(w.scope,w.team_id,w.instance_id)
    WHERE i.state='ACTIVE' AND (w.state='CLAIMED' OR
        (w.state='PENDING' AND w.executor_kind IN ('AGENT','SERVICE')))
    UNION ALL
    SELECT instance_id,'consultation' FROM orchestration.bpmn_consultation WHERE state='CLAIMED'
)
SELECT reason,instance_id,count(*) FROM activity GROUP BY reason,instance_id
UNION ALL SELECT 'checked',NULL,0;
"""


def report(output):
    rows = output.splitlines()
    if rows.count("checked||0") != 1:
        raise SystemExit("Cannot verify BPMN activity. Refresh blocked.")
    blockers = []
    paused = 0
    for line in rows:
        if line == "checked||0":
            continue
        match = re.fullmatch(r"(paused|claimed|queued|consultation)\|([0-9a-f-]{36})\|([1-9][0-9]*)", line)
        if not match:
            raise SystemExit("Unexpected BPMN activity result. Refresh blocked.")
        reason, run, count = match.groups()
        if reason == "paused":
            paused += int(count)
        else:
            blockers.append(f"run={run} {reason}={count}")
    if blockers:
        raise SystemExit("BPMN refresh blocked. Wait for automatic work or consultations to finish. "
                         + " ".join(blockers))
    print(f"PASS: BPMN idle. Budget-paused tasks retained: {paused}.")


def main():
    if os.environ.get("SDD_LOCAL_INFRA") != "podman":
        raise SystemExit("Expected the existing Podman pilot.")
    pg = runpy.run_path(str(Path(__file__).with_name("migrate-bpmn.py")))["pg"]
    pg.check_podman_target()
    pg.credentials(False)
    report(pg.sql(pg.DATABASE, CHECK))


if __name__ == "__main__":
    main()
