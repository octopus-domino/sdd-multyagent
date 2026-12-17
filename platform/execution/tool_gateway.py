"""Tool Gateway: разрешённые операции и неизменяемые квитанции выполнения.
Квитанции сохраняются в отдельной базе PostgreSQL.
"""
import hashlib
import os
import urllib.request
from urllib.error import HTTPError, URLError
import psycopg
from snapshots import Snapshots
from receipt_store import Receipts
from protocol import (Handler, LocalServer, Rejected, canonical, decode, digest, exact,
                      execution, secret, sha, validation_report)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    """Внутренний адрес фиксирован; перенаправления запрещены."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())


def sandbox_call(payload, token, policy_sha=None, wire=None):
    """Вызывает только фиксированный адрес; ответ ограничен и проверен."""
    request = urllib.request.Request("http://127.0.0.1:8093/internal/v1/execute",
                                     data=canonical(wire or payload), headers={"Content-Type": "application/json",
                                     "Authorization": "Bearer " + token})
    try:
        with OPENER.open(request, timeout=225 if payload["profile"] == "artifact-verify" else 105) as response:
            raw = response.read(131073)
            if len(raw) > 131072:
                raise ValueError()
        result = decode(raw)
        keys = ("status", "exitCode", "reason", "outputSha256", "outputBytes", "imageId", "inputSha256", "durationMs")
        validation = payload["profile"] == "artifact-verify"
        if "coverage" in result and payload["profile"] == "maven-verify" and result.get("status") == "PASS":
            keys += ("coverage",)
            counts = result["coverage"]
            expected = {k+"_"+s for k in ("LINE", "BRANCH", "INSTRUCTION", "METHOD") for s in ("COVERED", "MISSED")}
            if not isinstance(counts, dict) or set(counts) != expected or not all(
                    type(v) is int and 0 <= v < 1000000000 for v in counts.values()):
                raise ValueError()
        if "testMethods" in result and payload["profile"] == "maven-verify":
            keys += ("testMethods",)
            methods = result["testMethods"]
            if not isinstance(methods, dict) or len(methods) > 512:
                raise ValueError()
            for key, status in methods.items():
                sha(key)
                if status not in ("PASS", "FAIL", "SKIP", "UNKNOWN"):
                    raise ValueError()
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
    receipts = Receipts()
    snapshots = Snapshots()

    def reap():
        import time
        while True:
            try:
                receipts.expire_abandoned()
            except psycopg.Error:
                print("Receipt recovery deferred: PostgreSQL unavailable", flush=True)
            time.sleep(30)

    class Api(Handler):
        """Запуск и проверка квитанций разделены полномочиями."""

        def dispatch(self):
            try:
                return self.handle_tool()
            except psycopg.Error:
                raise Rejected(503, "receipt-store-unavailable") from None

        def handle_tool(self):
            if self.path in ("/v1/tools/stage", "/v1/tools/stage-validation"):
                validation = self.path.endswith("-validation")
                self.authorize(validation_token if validation else execute_token)
                item = self.read_body()
                if item.get("profile") != ("artifact-verify" if validation else "maven-verify"):
                    raise Rejected(403, "snapshot-profile")
                local = snapshots.stage(item)
                req = urllib.request.Request("http://127.0.0.1:8093/internal/v1/stage", data=canonical(item),
                    headers={"Content-Type": "application/json", "Authorization": "Bearer " + sandbox_token})
                try:
                    with OPENER.open(req, timeout=15) as response:
                        remote = decode(response.read(1024))
                except (OSError, HTTPError, URLError):
                    raise Rejected(503, "snapshot-stage-unavailable") from None
                local["present"] = local["present"] and remote == local
                return 200, local
            if self.path == "/v1/tools/execute":
                self.authorize(execute_token)
                wire = self.read_body()
                payload = snapshots.resolve(wire)
                if payload["profile"] == "artifact-verify":
                    raise Rejected(403, "validation-profile-forbidden")
                def execute_files():
                    result = sandbox_call(payload, sandbox_token, wire=wire)
                    # Хеш каждого реально переданного файла вычисляется доверенным шлюзом, не кодом в Sandbox.
                    result["fileSha256"] = {name: hashlib.sha256(text.encode("utf-8")).hexdigest()
                                            for name, text in payload["files"].items()}
                    return result
                return 200, receipts.execute_once(payload, execute_files)
            if self.path == "/v1/tools/validate":
                self.authorize(validation_token)
                wire = self.read_body()
                payload = snapshots.resolve(wire)
                if payload["profile"] != "artifact-verify":
                    raise Rejected(403, "execution-profile-forbidden")
                return 200, receipts.execute_once(payload, lambda: sandbox_call(payload, sandbox_token, policy_sha, wire))
            if self.path == "/v1/tools/evidence":
                self.authorize(evidence_token)
                return 200, receipts.evidence(self.read_body())
            raise Rejected(404, "not-found")

    import threading
    server = LocalServer(("127.0.0.1", 8089), Api)
    threading.Thread(target=reap, daemon=True).start()
    server.serve_forever()


if __name__ == "__main__":
    main()
