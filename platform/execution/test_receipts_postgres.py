"""Integration suite. Uses a new disposable PostgreSQL cluster, never the pilot DB."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
import json
import os
from pathlib import Path
import runpy
import secrets
import socket
import sqlite3
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from protocol import Rejected, digest
from test_execution import payload

ROOT = Path(__file__).resolve().parents[2]


@unittest.skipUnless(os.getenv("SDD_TEST_POSTGRES") == "1", "run with SDD_TEST_POSTGRES=1")
class ReceiptTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        global psycopg, Receipts, migrate
        import psycopg
        from receipt_store import Receipts
        from migrate_receipts import migrate
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        base = Path(tmp.name)
        cls.data = base / "data"
        password = secrets.token_hex(24)
        key = base / "key"
        key.write_text(password)
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        subprocess.run(["initdb", "-D", cls.data, "-U", "postgres", "-A", "scram-sha-256",
                        "--pwfile", key, "--locale=C", "-E", "UTF8"], check=True, stdout=subprocess.DEVNULL)
        cls.ctl = ["pg_ctl", "-D", cls.data, "-l", base / "log", "-w"]
        subprocess.run(cls.ctl + ["-o", f"-c unix_socket_directories='' -p {port} -h 127.0.0.1", "start"], check=True)
        cls.addClassCleanup(subprocess.run, cls.ctl + ["stop", "-m", "fast"], check=True)
        cls.params = dict(host="127.0.0.1", port=port, dbname="postgres", password=password)
        def sql(database, statement):
            options = dict(cls.params, dbname=database, user="postgres", autocommit=True)
            with psycopg.connect(**options) as db:
                cursor = db.execute(statement)
                if cursor.description:
                    value = cursor.fetchone()[0]
                    return ("t" if value else "f") if isinstance(value, bool) else str(value)
                return ""
        helpers = runpy.run_path(str(ROOT / "local-pilot/execution/prepare-postgres.py"))
        provision = helpers["provision"]
        cls.seal = staticmethod(lambda: helpers["seal"](sql))
        credentials = []
        provision(sql, credentials.append)
        provision(sql, credentials.append)
        cls.app_password, = credentials
        cls.params["dbname"] = "sdd_tool_gateway"
        with cls.app() as db:
            print("PostgreSQL", db.info.server_version)

    @classmethod
    def admin(cls):
        return psycopg.connect(**cls.params, user="postgres")

    @classmethod
    def app(cls):
        return psycopg.connect(**dict(cls.params, password=cls.app_password), user="sdd_tool_app")

    def setUp(self):
        with self.admin() as db:
            db.execute("GRANT INSERT ON tool_gateway.receipt,tool_gateway.cutover TO sdd_tool_app")
            db.execute("TRUNCATE tool_gateway.receipt, tool_gateway.cutover")
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name) / "receipts.db"
        self.src = sqlite3.connect(self.path)
        self.addCleanup(self.src.close)
        self.src.execute("PRAGMA journal_mode=WAL")
        self.src.execute("""CREATE TABLE receipt (id TEXT PRIMARY KEY, run_id TEXT, snapshot TEXT,
            profile TEXT, input_sha TEXT, bundle_sha TEXT, status TEXT, result TEXT, created_at TEXT)""")

    def add(self, status):
        p = payload()
        result = None if status == "RUNNING" else json.dumps(
            dict(status=status, reason="проверка\n\\", nested=[None, 42]), ensure_ascii=False, indent=2)
        row = (p["requestId"], p["runId"], p["snapshotSha256"], p["profile"], digest(p),
               digest(p["files"]), status, result, "2026-01-02 03:04:05")
        self.src.execute("INSERT INTO receipt VALUES (?,?,?,?,?,?,?,?,?)", row)
        self.src.commit()
        return p

    def test_abandoned_execution_is_fenced_across_database_restart(self):
        p = self.add("RUNNING")
        migrate(self.path, self.app)
        store = Receipts(self.app)
        key = p["requestId"]
        with self.app() as live:
            live.execute("SELECT pg_advisory_lock(8093,hashtext(%s))", (key,))
            self.assertEqual(0, store.expire_abandoned())
            self.assertEqual("RUNNING",store.get(key)["status"])
        subprocess.run(self.ctl+["restart","-m","fast"],check=True)
        recovered = Receipts(self.app)
        self.assertEqual(1, recovered.expire_abandoned())
        self.assertEqual(0, recovered.expire_abandoned())
        self.assertEqual("ERROR",recovered.get(key)["status"])
        with self.assertRaises(RuntimeError):
            store.finish(key,dict(status="PASS"))
        same = recovered.execute_once(p, lambda: self.fail("duplicate"))
        self.assertEqual("ERROR",same["status"])
        other=payload()
        self.assertTrue(recovered.start(other))
        self.assertEqual(0,recovered.expire_abandoned())

    def test_wal_backup_all_states_exact_repeat_and_restart(self):
        items = [self.add(state) for state in ("RUNNING", "PASS", "FAIL", "ERROR")]
        before = self.src.execute("SELECT * FROM receipt ORDER BY id").fetchall()
        with self.assertRaises(RuntimeError):
            Receipts(self.app)
        sha, n = migrate(self.path, self.app)
        self.assertEqual(n, 4)
        with closing(sqlite3.connect(self.path.with_name("receipts-" + sha + ".sqlite3"))) as copy:
            self.assertEqual(before, copy.execute("SELECT * FROM receipt ORDER BY id").fetchall())
        self.seal()
        subprocess.run(self.ctl + ["restart", "-m", "fast"], check=True)
        with self.app() as db:
            self.assertEqual(before, db.execute("SELECT * FROM tool_gateway.receipt ORDER BY id").fetchall())
        store = Receipts(self.app)
        for p in items:
            self.assertFalse(store.start(p))
        store.start(payload())
        self.assertEqual((sha, n), migrate(self.path, self.app))
        self.add("FAIL")
        with self.assertRaises(RuntimeError):
            migrate(self.path, self.app)
        with self.app() as db:
            self.assertEqual(5, db.execute("SELECT count(*) FROM tool_gateway.receipt").fetchone()[0])

    def test_preflight_leaves_no_rows_and_detects_corrupt_backup(self):
        self.add("PASS")
        sha, n = migrate(self.path, self.app, check=True)
        self.assertEqual(1, n)
        with self.app() as db:
            self.assertEqual([], db.execute("SELECT * FROM tool_gateway.receipt").fetchall())
            self.assertEqual([], db.execute("SELECT * FROM tool_gateway.cutover").fetchall())
        target = self.path.with_name("receipts-" + sha + ".sqlite3")
        with closing(sqlite3.connect(target)) as backup:
            backup.execute("UPDATE receipt SET profile='changed'")
            backup.commit()
        with self.assertRaises(RuntimeError):
            migrate(self.path, self.app)
        with self.assertRaises(RuntimeError):
            Receipts(self.app)

    def test_rollback_on_invalid_row(self):
        self.add("PASS")
        self.add("UNKNOWN")
        with self.assertRaises(psycopg.errors.CheckViolation):
            migrate(self.path, self.app)
        with self.app() as db:
            for table in ("receipt", "cutover"):
                self.assertEqual([], db.execute("SELECT * FROM tool_gateway." + table).fetchall())
        self.assertEqual(2, self.src.execute("SELECT count(*) FROM receipt").fetchone()[0])

    def test_no_accidental_empty_or_merge(self):
        missing = self.path.with_name("missing")
        with self.assertRaises(RuntimeError):
            migrate(missing, self.app)
        with self.assertRaises(RuntimeError):
            migrate(self.path, self.app, initialize=True)
        with self.admin() as db:
            db.execute("INSERT INTO tool_gateway.receipt VALUES ('old','r','s','p','i','b','RUNNING')")
        with self.assertRaises(RuntimeError):
            migrate(self.path, self.app)

    def test_immutable_and_evidence(self):
        migrate(self.path, self.app)
        store = Receipts(self.app)
        p = payload()
        key = p["requestId"]
        self.assertTrue(store.start(p))
        query = dict(receiptId=key, runId=p["runId"], snapshotSha256=p["snapshotSha256"])
        self.assertEqual("RUNNING", store.evidence(query)["status"])
        with self.assertRaises(Rejected) as conflict:
            store.start(dict(p, files={}))
        self.assertEqual(409, conflict.exception.status)
        store.finish(key, {"status": "FAIL", "reason": "synthetic"})
        with self.assertRaises(RuntimeError):
            store.finish(key, {"status": "PASS"})
        self.assertEqual("FAIL", Receipts(self.app).evidence(query)["status"])
        with self.assertRaises(Rejected):
            store.evidence(dict(query, snapshotSha256="b"*64))
        for sql in ("DELETE FROM tool_gateway.receipt", "TRUNCATE tool_gateway.receipt",
                    "UPDATE tool_gateway.receipt SET id='other'", "DELETE FROM tool_gateway.cutover",
                    "UPDATE tool_gateway.receipt SET status='PASS',result='{\"status\":\"PASS\"}'"):
            with self.assertRaises(psycopg.Error), self.app() as db:
                db.execute(sql)

    def test_concurrent_claim_and_quota(self):
        migrate(self.path.with_name("new"), self.app, initialize=True)
        store = Receipts(self.app)
        p = payload()
        with ThreadPoolExecutor(6) as pool:
            self.assertEqual(1, sum(pool.map(store.start, [p]*12)))
            with patch("receipt_store.MAX_RECEIPTS", 2):
                attempts = [pool.submit(store.start, payload()) for _ in range(5)]
                self.assertEqual(1, sum(f.exception() is None for f in attempts))
                self.assertTrue(all(f.exception().status == 503 for f in attempts if f.exception()))
                self.assertFalse(store.start(p))

    def test_gateway_http_replay_and_unavailable_store(self):
        import http.client
        import threading
        import tool_gateway
        from protocol import LocalServer
        original = self.add("PASS")
        migrate(self.path, self.app)
        self.seal()
        store = Receipts(self.app)
        servers = []
        tokens = {name: secrets.token_hex(32) for name in
                  ("SDD_TOOL_EXEC_TOKEN", "SDD_TOOL_EVIDENCE_TOKEN", "SDD_SANDBOX_TOKEN",
                   "SDD_ARTIFACT_VALIDATE_TOKEN", "SDD_VALIDATION_POLICY_SHA256")}

        def bind(address, handler):
            server = LocalServer(("127.0.0.1", 0), handler)
            servers.append(server)
            return server

        def post(method, body, token="SDD_TOOL_EXEC_TOKEN"):
            conn = http.client.HTTPConnection(*servers[0].server_address, timeout=5)
            try:
                conn.request("POST", "/v1/tools/" + method, json.dumps(body),
                             {"Authorization": "Bearer " + tokens[token], "Content-Type": "application/json"})
                response = conn.getresponse()
                return response.status, json.loads(response.read())
            finally:
                conn.close()

        # Keep the actual HTTP handler and SQL. Only the sandbox and the fixed bind address are replaced.
        with patch.dict(os.environ, tokens), patch.object(tool_gateway, "Receipts", return_value=store), \
                patch.object(tool_gateway, "LocalServer", side_effect=bind), \
                patch.object(tool_gateway, "sandbox_call", return_value={"status": "PASS"}) as sandbox:
            old_mask = os.umask(0o077)
            thread = threading.Thread(target=tool_gateway.main, daemon=True)
            thread.start()
            try:
                import time
                for _ in range(100):
                    if servers:
                        break
                    time.sleep(.01)
                self.assertEqual("PASS", post("execute", original)[1]["status"])
                sandbox.assert_not_called()
                p = payload()
                first = post("execute", p)
                self.assertEqual(200, first[0])
                self.assertEqual(first, post("execute", p))
                query = dict(receiptId=p["requestId"], runId=p["runId"], snapshotSha256=p["snapshotSha256"])
                self.assertEqual(first, post("evidence", query, "SDD_TOOL_EVIDENCE_TOKEN"))
                with patch.object(store, "open", side_effect=psycopg.OperationalError()):
                    self.assertEqual(503, post("execute", payload())[0])
                sandbox.assert_called_once()
            finally:
                if servers:
                    servers[0].shutdown()
                    servers[0].server_close()
                thread.join(2)
                os.umask(old_mask)

    def test_bpmn_team_isolation_and_receipt_role_boundary(self):
        # Use the same disposable cluster, a different database and actual BPMN migration SQL.
        import uuid
        params = dict(self.params, dbname="postgres", user="postgres", autocommit=True)
        with psycopg.connect(**params) as admin:
            admin.execute("CREATE ROLE orchestration_app NOLOGIN")
            admin.execute("CREATE SCHEMA orchestration")
            admin.execute("GRANT USAGE ON SCHEMA orchestration TO orchestration_app")
            for filename in ("005-bpmn-authoring.sql", "006-bpmn-runtime.sql", "008-bpmn-work-dispatch.sql", "009-bpmn-artifact-journal.sql",
                             "013-bpmn-run-memory.sql", "014-bpmn-context.sql", "015-bpmn-assembly.sql", "016-bpmn-team-practice.sql"):
                script = (ROOT / "database/orchestrator" / filename).read_text()
                admin.execute(script.replace(':"app_role"', "orchestration_app"))
            admin.execute("SET ROLE orchestration_app")
            admin.execute("SET sdd.scope='demo'; SET sdd.team='alpha'")
            run = uuid.uuid4()
            with admin.transaction():
                admin.execute("""INSERT INTO orchestration.bpmn_draft
                    (scope,team_id,id,group_id,name,version,xml,sha256,author)
                    VALUES ('demo','alpha',%s,%s,'test',1,'xml',repeat('a',64),'owner')""", (run, run))
                admin.execute("""INSERT INTO orchestration.bpmn_draft_revision
                    VALUES ('demo','alpha',%s,1,'test','xml',repeat('a',64),'owner')""", (run,))
                admin.execute("""INSERT INTO orchestration.bpmn_publication
                    VALUES ('demo','alpha',%s,%s,1,'a','engine','b','{}','pilot','owner')""", (run, run))
                admin.execute("""INSERT INTO orchestration.bpmn_instance
                    VALUES ('demo','alpha',%s,%s,'engine','story','owner','ACTIVE')""", (run, run))
                admin.execute("""INSERT INTO orchestration.bpmn_run_memory
                    VALUES ('demo','alpha',%s,%s,%s,'owner','{"contextMode":"COMPACT"}',repeat('a',64))""",
                              (run, run, run))
                admin.execute("""INSERT INTO orchestration.bpmn_context_policy
                    (scope,team_id,instance_id,context_id,publication_id,actor,policy,checkpoint)
                    VALUES ('demo','alpha',%s,%s,%s,'owner','{"contextMode":"COMPACT","strategy":"GRAPH"}',repeat('b',64))""",(run,run,run))
                admin.execute("""INSERT INTO orchestration.bpmn_work_order
                    (scope,team_id,instance_id,task_id,activity_id,operation,executor_kind,assignee,state,input_data,input_sha256,result_data,completion_no)
                    VALUES ('demo','alpha',%s,'task','api','agent.execute','AGENT','role','COMPLETE','{}','h','{}',1)""",(run,))
                admin.execute("""INSERT INTO orchestration.bpmn_artifact_revision
                    (scope,team_id,instance_id,id,artifact_type,revision_no,source_task_id,content,sha256,author,metadata)
                    VALUES ('demo','alpha',%s,%s,'api',1,'task','{"nodes":[{"id":"I","links":["R"]}]}',repeat('a',64),'owner','{}')""",(run,run))
                admin.execute("""INSERT INTO orchestration.bpmn_validation_retry
                    VALUES ('demo','alpha',%s,'task','h',1,'owner','{"status":"PASS"}')""",(run,))
            with admin.transaction():
                admin.execute("""INSERT INTO orchestration.bpmn_work_order
                    (scope,team_id,instance_id,task_id,activity_id,operation,executor_kind,assignee,state,input_data,input_sha256,attempt_count,claim_token)
                    VALUES ('demo','alpha',%s,'budget','api','collective.review','AGENT','role','CLAIMED','{}','hash',1,%s)""",(run,run))
                save="""UPDATE orchestration.bpmn_work_order SET assembly='{"filled":2,"total":3}'::jsonb
                    WHERE task_id='budget' AND state='CLAIMED' AND claim_token=%s"""
                self.assertEqual(0,admin.execute(save,(uuid.uuid4(),)).rowcount)
                self.assertEqual(1,admin.execute(save,(run,)).rowcount)
                admin.execute("""UPDATE orchestration.bpmn_work_order SET state='PENDING',claim_token=NULL,lease_until=NULL,
                    attempt_count=attempt_count-1,failure_code='stage-token-limit',next_attempt_at='infinity'
                    WHERE task_id='budget' AND state='CLAIMED' AND claim_token=%s""",(run,))
                ready="SELECT task_id,attempt_count FROM orchestration.bpmn_work_order WHERE state='PENDING' AND next_attempt_at<=now()"
                self.assertEqual([],admin.execute(ready).fetchall())
                admin.execute("""UPDATE orchestration.bpmn_work_order SET next_attempt_at=now(),failure_code=NULL
                    WHERE state='PENDING' AND task_id='budget' AND failure_code='stage-token-limit'""")
                self.assertEqual([("budget",0)],admin.execute(ready).fetchall())
            admin.execute("""INSERT INTO orchestration.bpmn_team_practice(scope,team_id,version,actor,document)
                VALUES ('demo','alpha',1,'operator','{}')""")
            admin.execute("""INSERT INTO orchestration.bpmn_practice_binding(scope,team_id,instance_id,version,actor)
                VALUES ('demo','alpha',%s,1,'operator')""",(run,))
            with self.assertRaises(psycopg.errors.InsufficientPrivilege):
                admin.execute("UPDATE orchestration.bpmn_team_practice SET document='{}'")
            progress="SELECT assembly->>'filled',result_data FROM orchestration.bpmn_work_order WHERE task_id='budget'"
            self.assertEqual([("2",None)],admin.execute(progress).fetchall())
            self.assertEqual([("I","R")],admin.execute("SELECT object_id,target_id FROM orchestration.bpmn_object_relation").fetchall())
            views=["bpmn_context_policy","bpmn_object_revision","bpmn_object_relation","bpmn_context_event","bpmn_validation_retry","bpmn_practice_binding"]
            for name in views:
                self.assertEqual([(run,)],admin.execute("SELECT instance_id FROM orchestration."+name).fetchall())
            query = "SELECT instance_id FROM orchestration.bpmn_run_memory"
            self.assertEqual([(run,)], admin.execute(query).fetchall())
            admin.execute("SET sdd.team='beta'")
            self.assertEqual([],admin.execute(progress).fetchall())
            self.assertEqual([],admin.execute("SELECT version FROM orchestration.bpmn_team_practice").fetchall())
            self.assertEqual([], admin.execute(query).fetchall())
            for name in views:
                self.assertEqual([],admin.execute("SELECT instance_id FROM orchestration."+name).fetchall())
            with self.assertRaises(psycopg.errors.InsufficientPrivilege):
                admin.execute("""INSERT INTO orchestration.bpmn_model_usage
                    (scope,team_id,instance_id,request_id,role_key,stage,operation)
                    VALUES ('demo','alpha',%s,%s,'qa','requirements','review')""", (run, run))
            admin.execute("RESET ROLE; SET ROLE sdd_tool_app")
            with self.assertRaises(psycopg.errors.InsufficientPrivilege):
                admin.execute(query)
