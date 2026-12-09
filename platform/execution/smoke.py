"""Сквозные испытания реального Sandbox. Запускать только на синтетическом стенде."""
import copy
import json
import os
import uuid
from urllib.request import Request, build_opener, ProxyHandler, HTTPRedirectHandler
from urllib.error import HTTPError

BASE = "http://127.0.0.1:8089"
EXEC = os.environ["SDD_TOOL_EXEC_TOKEN"]
EVIDENCE = os.environ["SDD_TOOL_EVIDENCE_TOKEN"]


class NoRedirect(HTTPRedirectHandler):
    """Не переходит по адресам, возвращённым сервером."""
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


OPENER = build_opener(ProxyHandler({}), NoRedirect())


def call(path, token, body, expected=200):
    """Проверяет HTTP-статус без записи секретов."""
    req = Request(BASE + path, data=json.dumps(body).encode(),
                  headers={"Content-Type": "application/json", "Authorization": "Bearer " + token})
    try:
        with OPENER.open(req, timeout=120) as response:
            status, value = response.status, json.load(response)
    except HTTPError as error:
        status, value = error.code, json.load(error)
    assert status == expected, (path, status, expected)
    return value


def job(code):
    """Формирует новый независимый набор файлов."""
    return dict(requestId=str(uuid.uuid4()), runId=str(uuid.uuid4()), snapshotSha256="a"*64,
                profile="java-verify", files={"PilotTest.java": code})


def main():
    """Проверяет реальный успех, отказ теста, отсутствие внешнего доступа и квитанции."""
    positive = job("public class PilotTest { public static void main(String[] args) { if (2+2 != 4) throw new AssertionError(); } }")
    denied = copy.deepcopy(positive)
    denied["command"] = "forbidden"
    call("/v1/tools/execute", EXEC, denied, 400)
    call("/v1/tools/execute", EVIDENCE, positive, 401)
    receipt = call("/v1/tools/execute", EXEC, positive)
    assert receipt["status"] == "PASS", receipt["status"]
    assert call("/v1/tools/execute", EXEC, positive) == receipt
    changed = copy.deepcopy(positive)
    changed["snapshotSha256"] = "b"*64
    call("/v1/tools/execute", EXEC, changed, 409)
    query = dict(receiptId=positive["requestId"], runId=positive["runId"], snapshotSha256=positive["snapshotSha256"])
    assert call("/v1/tools/evidence", EVIDENCE, query) == receipt
    call("/v1/tools/evidence", EXEC, query, 401)
    call("/v1/tools/evidence", EVIDENCE, dict(query, snapshotSha256="b"*64), 404)
    negative = job("public class PilotTest { public static void main(String[] args) { throw new AssertionError(); } }")
    assert call("/v1/tools/execute", EXEC, negative)["status"] == "FAIL"
    # Проверяется отсутствие интерфейсов, кроме loopback, и запрет записи в корневую ФС.
    probe = job("""import java.net.*;
import java.nio.file.*;
public class PilotTest {
 public static void main(String[] args) throws Exception {
  for (var nic : java.util.Collections.list(NetworkInterface.getNetworkInterfaces()))
   if (!nic.isLoopback()) throw new AssertionError("network interface");
  try { Files.writeString(Path.of("/sdd-forbidden"),"x"); }
  catch (java.io.IOException expected) { return; }
  throw new AssertionError("root filesystem writable");
 }
}""")
    assert call("/v1/tools/execute", EXEC, probe)["status"] == "PASS"
    print("PASS: synthetic sandbox smoke; not a complete isolation assessment")


if __name__ == "__main__":
    main()
