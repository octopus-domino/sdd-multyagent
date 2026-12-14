"""Durable Tool Gateway receipts. Each operation owns a short PostgreSQL transaction."""
import json
import os
from pathlib import Path
import re
import psycopg
from protocol import Rejected, canonical, digest, exact, sha, uuid_text

MAX_RECEIPTS = 10000
COLUMNS = "id,run_id,snapshot,profile,input_sha,bundle_sha,status,result,created_at"


def connect():
    """Only the local dedicated service account has the password file."""
    path = Path.home() / "receipts" / "postgres.key"
    for item in (path.parent, path):
        if item.is_symlink() or item.stat().st_uid != os.geteuid() or item.stat().st_mode & 0o077:
            raise RuntimeError("Private gateway credentials required")
    password = path.read_text(encoding="ascii")
    if not re.fullmatch("[0-9a-f]{64}", password):
        raise RuntimeError("Invalid gateway credential")
    return psycopg.connect(host="127.0.0.1", port=55432, dbname="sdd_tool_gateway",
                           user="sdd_tool_app", password=password, connect_timeout=5,
                           application_name="sdd-tool-gateway", options="-c synchronous_commit=on -c lock_timeout=5000")


class Receipts:
    """Commit RUNNING before dispatch. A crash never authorizes a second dispatch."""

    def __init__(self, factory=connect):
        self.open = factory
        with self.open() as db:
            if not db.execute("SELECT 1 FROM tool_gateway.cutover").fetchone():
                raise RuntimeError("Receipt migration required before startup")

    def get(self, receipt_id):
        with self.open() as db:
            row = db.execute("SELECT " + COLUMNS + " FROM tool_gateway.receipt WHERE id=%s",
                             (receipt_id,)).fetchone()
        if row is None:
            return None
        return dict(receiptId=row[0], runId=row[1], snapshotSha256=row[2], profile=row[3],
                    inputSha256=row[4], bundleSha256=row[5], status=row[6],
                    result=None if row[7] is None else json.loads(row[7]))

    def start(self, payload):
        key = payload["requestId"]
        hashed = digest(payload)
        with self.open() as db:
            # Serialize only the short reservation (including the global quota), never the sandbox.
            db.execute("SELECT pg_advisory_xact_lock(8089,1)")
            prior = db.execute("SELECT input_sha FROM tool_gateway.receipt WHERE id=%s", (key,)).fetchone()
            if prior:
                if prior[0] != hashed:
                    raise Rejected(409, "request-id-conflict")
                return False
            if db.execute("SELECT count(*) FROM tool_gateway.receipt").fetchone()[0] >= MAX_RECEIPTS:
                raise Rejected(503, "receipt-capacity")
            db.execute("""INSERT INTO tool_gateway.receipt
                (id,run_id,snapshot,profile,input_sha,bundle_sha,status)
                VALUES (%s,%s,%s,%s,%s,%s,'RUNNING')""",
                       (key, payload["runId"], payload["snapshotSha256"], payload["profile"],
                        hashed, digest(payload["files"])))
            return True

    def finish(self, key, result):
        with self.open() as db:
            changed = db.execute("""UPDATE tool_gateway.receipt SET status=%s,result=%s
                WHERE id=%s AND status='RUNNING'""",
                                 (result["status"], canonical(result).decode(), key)).rowcount
            if changed != 1:
                raise RuntimeError("Receipt transition rejected")

    def evidence(self, value):
        """Сверяет идентификатор, историю и снимок; не принимает пользовательский статус PASS."""
        exact(value, ("receiptId", "runId", "snapshotSha256"))
        for key in ("receiptId", "runId"):
            uuid_text(value[key])
        sha(value["snapshotSha256"])
        result = self.get(value["receiptId"])
        if result is None or result["runId"] != value["runId"] or result["snapshotSha256"] != value["snapshotSha256"]:
            raise Rejected(404, "receipt-not-found")
        return result

    def execute_once(self, payload, invoke):
        """Hold a session lock across the sandbox call without holding a transaction."""
        key = payload["requestId"]
        with self.open() as owner:
            owner.autocommit = True
            if not owner.execute("SELECT pg_try_advisory_lock(8093,hashtext(%s))", (key,)).fetchone()[0]:
                raise Rejected(409, "execution-in-progress")
            if self.start(payload):
                self.finish(key, invoke())
            return self.get(key)

    def expire_abandoned(self):
        """Only terminal ERROR is possible here. Never infer PASS or resubmit work."""
        with self.open() as db:
            rows = db.execute("""
                SELECT id FROM tool_gateway.receipt
                WHERE status='RUNNING' AND profile IN ('artifact-verify','maven-verify','java-verify')
                AND created_at ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}$'
                AND created_at < to_char(clock_timestamp() AT TIME ZONE 'UTC' - interval '10 minutes',
                                         'YYYY-MM-DD HH24:MI:SS')
                ORDER BY created_at LIMIT 100
            """).fetchall()
            count = 0
            for (key,) in rows:
                if db.execute("SELECT pg_try_advisory_xact_lock(8093,hashtext(%s))", (key,)).fetchone()[0]:
                    count += db.execute("""UPDATE tool_gateway.receipt SET status='ERROR',result=%s
                        WHERE id=%s AND status='RUNNING'""",
                        (canonical(dict(status="ERROR", reason="gateway-interrupted")).decode(), key)).rowcount
            return count
