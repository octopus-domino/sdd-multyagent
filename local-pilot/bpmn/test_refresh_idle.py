"""Run the actual guard query over isolated work rows without contacting a pilot."""
import contextlib
import io
from pathlib import Path
import runpy
import sqlite3
import unittest

guard = runpy.run_path(str(Path(__file__).with_name("check-idle.py")))
RUN = "00000000-0000-0000-0000-000000000008"
OTHER = "00000000-0000-0000-0000-000000000007"


class RefreshIdleTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.executescript("""
            ATTACH DATABASE ':memory:' AS orchestration;
            CREATE TABLE orchestration.bpmn_instance(scope,team_id,id,state);
            CREATE TABLE orchestration.bpmn_work_order(scope,team_id,instance_id,state,executor_kind,
                failure_code,next_attempt_at,claim_token,lease_until,assembly);
            CREATE TABLE orchestration.bpmn_consultation(instance_id,state);
        """)
        for run in (RUN, OTHER):
            self.db.execute("INSERT INTO orchestration.bpmn_instance VALUES ('demo','team',?,'ACTIVE')", (run,))

    def work(self, run=RUN, state="PENDING", kind="AGENT", code="operation-token-limit",
             due="infinity", claim=None, lease=None):
        self.db.execute("INSERT INTO orchestration.bpmn_work_order VALUES ('demo','team',?,?,?,?,?,?,?,?)",
                        (run, state, kind, code, due, claim, lease, '{"filled":3}'))

    def check(self):
        rows = self.db.execute(guard["CHECK"]).fetchall()
        output = "\n".join("|".join("" if v is None else str(v) for v in row) for row in rows)
        with contextlib.redirect_stdout(io.StringIO()) as out:
            guard["report"](output)
        return out.getvalue()

    def test_budget_pause_survives_both_checks_until_operator_resumes(self):
        self.work()
        for _ in range(2):
            self.assertIn("retained: 1", self.check())
        self.assertEqual(('{"filled":3}', 'infinity'), self.db.execute(
            "SELECT assembly,next_attempt_at FROM orchestration.bpmn_work_order").fetchone())
        self.db.execute("UPDATE orchestration.bpmn_work_order SET next_attempt_at='now',failure_code=NULL")
        with self.assertRaisesRegex(SystemExit, "queued=1"):
            self.check()

    def test_only_exact_budget_pauses_pass(self):
        for code in ("operation-token-limit","stage-token-limit","story-token-limit","missing-token-usage"):
            self.work(code=code)
        self.assertIn("retained: 4", self.check())
        for options in (dict(code=None), dict(code="retry"), dict(kind="SERVICE"), dict(state="CLAIMED"),
                        dict(due="2099-01-01"), dict(due=None), dict(claim="held"), dict(lease="expired")):
            with self.subTest(options=options):
                self.work(run=OTHER, **options)
                with self.assertRaisesRegex(SystemExit, OTHER):
                    self.check()
                self.db.execute("DELETE FROM orchestration.bpmn_work_order WHERE instance_id=?", (OTHER,))

    def test_consultations_still_block(self):
        self.assertIn("PASS", self.check())
        self.work(kind="HUMAN")
        self.work(state="COMPLETE")
        self.assertIn("retained: 0", self.check())
        self.db.execute("INSERT INTO orchestration.bpmn_consultation VALUES (?, 'CLAIMED')", (OTHER,))
        with self.assertRaisesRegex(SystemExit, "consultation=1"):
            self.check()

    def test_progress_summary_is_exact_and_redacted(self):
        raw = "2|121|8|15|3|" + "a" * 64
        self.assertIn("filled=3", guard["progress"](raw))
        self.assertNotEqual(guard["progress"](raw), guard["progress"](raw[:-1] + "b"))
        for bad in (raw[:-1], raw + "|text", raw + "\n" + raw, ""):
            with self.assertRaises(SystemExit):
                guard["progress"](bad)

    def test_progress_covers_inputs_and_retains_legacy_projection(self):
        new, old = guard["PROGRESS"], guard["PROGRESS_V1"]
        for key in ("w.input_data","draft_versions","bpmn_memory_object","bpmn_model_usage",
                    "bpmn_project_snapshot","bpmn_context_policy","bpmn_publication"):
            self.assertIn(key,new)
            self.assertNotIn(key,old)
        self.assertEqual(1,new.count("WITH active AS"))
        self.assertIn("parked_assembly",new)

    def test_fail_closed(self):
        for output in ("", "t", "paused|bad|1\nchecked||0", "checked||0\nchecked||0"):
            with self.assertRaises(SystemExit):
                guard["report"](output)


if __name__ == "__main__":
    unittest.main()
