"""Tool Gateway: разрешённые операции и неизменяемые квитанции выполнения.
Один локальный экземпляр; SQLite хранит метаданные, а не файлы и вывод команд.
"""
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import urllib.request
from urllib.error import HTTPError, URLError
from protocol import Handler, LocalServer, Rejected, PROFILES, canonical, decode, digest, exact, execution, secret, sha, uuid_text, validation_report

MAX_RECEIPTS = 10000


class NoRedirect(urllib.request.HTTPRedirectHandler):
    """Внутренний адрес фиксирован; перенаправления запрещены."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())


def sandbox_call(payload, token, policy_sha=None):
    """Вызывает только фиксированный адрес; ответ ограничен и проверен."""
    request = urllib.request.Request("http://127.0.0.1:8093/internal/v1/execute",
                                     data=canonical(payload), headers={"Content-Type": "application/json",
                                     "Authorization": "Bearer " + token})
    try:
        with OPENER.open(request, timeout=225 if payload["profile"] == "artifact-verify" else 105) as response:
            raw = response.read(131073)
            if len(raw) > 131072:
                raise ValueError()
        result = decode(raw)
        keys = ("status", "exitCode", "reason", "outputSha256", "outputBytes", "imageId", "inputSha256", "durationMs")
        validation = payload["profile"] == "artifact-verify"
        exact(result, keys + ("validationReport",) if validation else keys)
        sha(result["outputSha256"])
        if result["inputSha256"] != digest(payload) or result["status"] not in ("PASS", "FAIL", "ERROR"):
            raise ValueError()
        if result["status"] == "PASS" and (type(result["exitCode"]) is not int or result["exitCode"] != 0 or result["reason"] is not None):
            raise ValueError()
        if validation:
            report = result["validationReport"]
            if report is None:
                if result["status"] != "ERROR":
                    raise ValueError()
            else:
                validation_report(report, payload)
                if report["policySha256"] != policy_sha or report["status"] != result["status"]:
                    raise ValueError()
                if result["exitCode"] != {"PASS": 0, "FAIL": 1, "ERROR": 2}[report["status"]]:
                    raise ValueError()
        return result
    except (OSError, HTTPError, URLError, ValueError, Rejected, TypeError, KeyError):
        return {"status": "ERROR", "reason": "sandbox-result-unconfirmed"}


class Receipts:
    """Фиксирует попытку до вызова инструмента и не повторяет неопределённое исполнение."""

    def __init__(self, path):
        # Оператор создаёт закрытый каталог. База и журнал не размещаются в Git.
        parent = Path(path).parent
        if not parent.is_dir() or parent.stat().st_mode & 0o077:
            raise RuntimeError("Private receipt directory required")
        self.db = sqlite3.connect(path)
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("PRAGMA synchronous=FULL")
        self.db.execute("""CREATE TABLE IF NOT EXISTS receipt (
            id TEXT PRIMARY KEY, run_id TEXT NOT NULL, snapshot TEXT NOT NULL,
            profile TEXT NOT NULL, input_sha TEXT NOT NULL, bundle_sha TEXT NOT NULL,
            status TEXT NOT NULL, result TEXT, created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
        )""")
        self.db.commit()

    def get(self, receipt_id):
        """Получает квитанцию по устойчивому ID."""
        row = self.db.execute("SELECT id,run_id,snapshot,profile,input_sha,bundle_sha,status,result FROM receipt WHERE id=?",
                              (receipt_id,)).fetchone()
        if row is None:
            return None
        return dict(receiptId=row[0], runId=row[1], snapshotSha256=row[2], profile=row[3],
                    inputSha256=row[4], bundleSha256=row[5], status=row[6],
                    result=None if row[7] is None else json.loads(row[7]))

    def start(self, payload):
        """Идемпотентность: повтор того же запроса возвращает прежнюю запись, не запускает инструмент."""
        key = payload["requestId"]
        hashed = digest(payload)
        with self.db:
            self.db.execute("BEGIN IMMEDIATE")
            prior = self.get(key)
            if prior is not None:
                if prior["inputSha256"] != hashed:
                    raise Rejected(409, "request-id-conflict")
                return False
            if self.db.execute("SELECT count(*) FROM receipt").fetchone()[0] >= MAX_RECEIPTS:
                raise Rejected(503, "receipt-capacity")
            self.db.execute("INSERT INTO receipt(id,run_id,snapshot,profile,input_sha,bundle_sha,status) VALUES (?,?,?,?,?,?,?)",
                            (key, payload["runId"], payload["snapshotSha256"], payload["profile"],
                             hashed, digest(payload["files"]), "RUNNING"))
            return True

    def finish(self, key, result):
        """Сохраняет итог только для захваченной попытки; повторное завершение запрещено."""
        with self.db:
            changed = self.db.execute("UPDATE receipt SET status=?,result=? WHERE id=? AND status='RUNNING'",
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


def main():
    """Шлюз отделяет исполнителя от клиентов и удостоверяет тип операции по токену."""
    os.umask(0o077)
    execute_token = secret("SDD_TOOL_EXEC_TOKEN")
    evidence_token = secret("SDD_TOOL_EVIDENCE_TOKEN")
    sandbox_token = secret("SDD_SANDBOX_TOKEN")
    validation_token = secret("SDD_ARTIFACT_VALIDATE_TOKEN")
    policy_sha = sha(os.environ["SDD_VALIDATION_POLICY_SHA256"])
    if len({execute_token, evidence_token, sandbox_token, validation_token}) != 4:
        raise RuntimeError("Distinct service credentials required")
    receipts = Receipts(os.environ["SDD_TOOL_RECEIPTS_DB"])

    class Api(Handler):
        """Запуск и проверка квитанций разделены полномочиями."""

        def dispatch(self):
            if self.path == "/v1/tools/execute":
                self.authorize(execute_token)
                payload = execution(self.read_body())
                if payload["profile"] == "artifact-verify":
                    raise Rejected(403, "validation-profile-forbidden")
                if receipts.start(payload):
                    result = sandbox_call(payload, sandbox_token)
                    # Хеш каждого реально переданного файла вычисляется доверенным шлюзом, не кодом в Sandbox.
                    result["fileSha256"] = {name: hashlib.sha256(text.encode("utf-8")).hexdigest()
                                            for name, text in payload["files"].items()}
                    receipts.finish(payload["requestId"], result)
                return 200, receipts.get(payload["requestId"])
            if self.path == "/v1/tools/validate":
                self.authorize(validation_token)
                payload = execution(self.read_body())
                if payload["profile"] != "artifact-verify":
                    raise Rejected(403, "execution-profile-forbidden")
                if receipts.start(payload):
                    receipts.finish(payload["requestId"], sandbox_call(payload, sandbox_token, policy_sha))
                return 200, receipts.get(payload["requestId"])
            if self.path == "/v1/tools/evidence":
                self.authorize(evidence_token)
                return 200, receipts.evidence(self.read_body())
            raise Rejected(404, "not-found")

    LocalServer(("127.0.0.1", 8089), Api).serve_forever()


if __name__ == "__main__":
    main()
