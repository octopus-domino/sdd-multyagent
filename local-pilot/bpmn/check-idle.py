"""Read-only pre-shutdown guard for the dedicated local pilot database."""
import os
import sys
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


# One MVCC snapshot. Hash inside PostgreSQL so private drafts never reach Python or stdout.
# Include parked slots, exact large text payloads, attempt history and approvals.
PROGRESS_V1 = """
WITH active AS (
    SELECT scope,team_id,id AS instance_id,publication_id
      FROM orchestration.bpmn_instance WHERE state='ACTIVE'
), records AS (
    SELECT 'run' AS kind,to_jsonb(a) AS body,0 AS filled FROM active a
    UNION ALL
    SELECT 'work',jsonb_build_array(w.scope,w.team_id,w.instance_id,w.task_id,w.activity_id,w.state,
        w.input_sha256,w.result_data,w.actor,w.completion_no,w.failure_code,w.attempt_count,w.attempt_log,
        w.assembly,w.assembly_body,w.parked_assembly,w.recovery_checkpoint),
        coalesce((w.assembly->>'filled')::int,0)
      FROM orchestration.bpmn_work_order w JOIN active USING(scope,team_id,instance_id)
    UNION ALL
    SELECT 'revision',to_jsonb(r),0 FROM orchestration.bpmn_artifact_revision r
      JOIN active USING(scope,team_id,instance_id)
    UNION ALL
    SELECT 'event',to_jsonb(e),0 FROM orchestration.bpmn_artifact_event e
      JOIN active USING(scope,team_id,instance_id)
), fingerprints AS (
    SELECT kind,filled,encode(sha256(convert_to(kind||body::text,'UTF8')),'hex') AS digest FROM records
)
SELECT count(*) FILTER(WHERE kind='run'),count(*) FILTER(WHERE kind='work'),
       count(*) FILTER(WHERE kind='revision'),count(*) FILTER(WHERE kind='event'),coalesce(sum(filled),0),
       encode(sha256(convert_to(coalesce(string_agg(digest,'' ORDER BY digest COLLATE "C"),''),'UTF8')),'hex')
  FROM fingerprints;
"""


# Stable projections across additive migrations 021–024. The original query remains
# available to validate historical archives with their original checksum semantics.
_RELATED = ("project_snapshot", "run_memory", "context_policy", "validation_retry",
            "memory_object", "consultation", "instance_migration")
_EXTRA = """
    UNION ALL
    SELECT 'identity',to_jsonb(i),0 FROM orchestration.bpmn_instance i
      JOIN active a ON (i.scope,i.team_id,i.id)=(a.scope,a.team_id,a.instance_id)
    UNION ALL
    SELECT 'definition',to_jsonb(p),0 FROM orchestration.bpmn_publication p
      JOIN active a ON (p.scope,p.team_id,p.id)=(a.scope,a.team_id,a.publication_id)
    UNION ALL
    SELECT 'input',jsonb_build_array(w.scope,w.team_id,w.instance_id,w.task_id,w.input_data,
           w.operation,w.assignee,w.executor_kind,w.next_attempt_at,w.claim_token,w.lease_until),0
      FROM orchestration.bpmn_work_order w JOIN active USING(scope,team_id,instance_id)
    UNION ALL
    SELECT 'practice',to_jsonb(b) || jsonb_build_object('draft_versions',
      coalesce(to_jsonb(b)->'draft_versions','{}'::jsonb)),0
      FROM orchestration.bpmn_practice_binding b JOIN active USING(scope,team_id,instance_id)
    UNION ALL
    SELECT 'usage',jsonb_strip_nulls(to_jsonb(u)),0
      FROM orchestration.bpmn_model_usage u JOIN active USING(scope,team_id,instance_id)
""" + "".join(f"""
    UNION ALL
    SELECT '{table}',to_jsonb(t),0 FROM orchestration.bpmn_{table} t
      JOIN active USING(scope,team_id,instance_id)
""" for table in _RELATED)
PROGRESS = "SET TIME ZONE 'UTC';\n" + PROGRESS_V1.replace("), fingerprints AS (", _EXTRA + "), fingerprints AS (")


def progress(output):
    if not re.fullmatch(r"(?:[0-9]+[|]){5}[0-9a-f]{64}", output):
        raise SystemExit("Cannot verify BPMN progress. Refresh blocked.")
    runs, tasks, revisions, events, filled, digest = output.split("|")
    return f"runs={runs} tasks={tasks} revisions={revisions} events={events} filled={filled} sha256={digest}"


def main():
    if os.environ.get("SDD_LOCAL_INFRA") != "podman":
        raise SystemExit("Expected the existing Podman pilot.")
    pg = runpy.run_path(str(Path(__file__).with_name("migrate-bpmn.py")))["pg"]
    pg.check_podman_target()
    pg.credentials(False)
    if sys.argv[1:] == ["--progress"]:
        print(progress(pg.sql(pg.DATABASE, PROGRESS)))
    elif not sys.argv[1:]:
        report(pg.sql(pg.DATABASE, CHECK))
    else:
        raise SystemExit("Unexpected refresh arguments.")


if __name__ == "__main__":
    main()
