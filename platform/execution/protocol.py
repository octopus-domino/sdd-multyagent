"""Общий ограниченный протокол локального шлюза и изолированного исполнителя.
Никакие поля запроса не используются для выбора адреса, образа или команды хоста.
"""
import hashlib
import hmac
import json
import re
import uuid
from http.server import BaseHTTPRequestHandler, HTTPServer

MAX_BODY = 262144
# Resource envelopes apply to a single isolated execution, independently of HTTP frame size.
RESOURCES = {"small": 2 << 20, "standard": 8 << 20, "large": 32 << 20}
MAX_JOB = 80 << 20
MAX_FILES = 32
MAX_FILE_BYTES = 32768
MAX_TOTAL_BYTES = 160000
PROFILES = ("java-verify", "maven-verify", "artifact-verify")
HEX = re.compile(r"[0-9a-f]{64}")
SEGMENT = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,79}")
PRIVATE_KEY = re.compile(r"-----BEGIN [^-\r\n]*PRIVATE KEY-----")


class Rejected(Exception):
    """Безопасная ошибка протокола с устойчивым кодом."""

    def __init__(self, status, code):
        super().__init__(code)
        self.status = status
        self.code = code


def canonical(value):
    """Стабильное представление JSON для вычисления контрольной суммы."""
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False).encode("utf-8")


def digest(value):
    """Хеш канонического JSON."""
    return hashlib.sha256(canonical(value)).hexdigest()


def unique_object(pairs):
    """Не допускает неоднозначных повторных ключей JSON."""
    result = {}
    for key, value in pairs:
        if key in result:
            raise Rejected(400, "duplicate-key")
        result[key] = value
    return result


def decode(raw):
    """Разбирает только объект JSON, без нечисловых констант."""
    try:
        value = json.loads(raw.decode("utf-8"), object_pairs_hook=unique_object,
                           parse_constant=lambda _: (_ for _ in ()).throw(ValueError()))
    except (UnicodeError, ValueError, RecursionError):
        raise Rejected(400, "invalid-json") from None
    if not isinstance(value, dict):
        raise Rejected(400, "object-required")
    return value


def exact(value, fields):
    """Проверяет полный набор полей."""
    if not isinstance(value, dict) or set(value) != set(fields):
        raise Rejected(400, "invalid-fields")


def uuid_text(value):
    """Принимает только каноническое строковое представление UUID."""
    try:
        if not isinstance(value, str) or str(uuid.UUID(value)) != value:
            raise ValueError()
    except (ValueError, AttributeError):
        raise Rejected(400, "invalid-id") from None
    return value


def sha(value):
    """Проверяет формат SHA-256."""
    if not isinstance(value, str) or HEX.fullmatch(value) is None:
        raise Rejected(400, "invalid-sha256")
    return value


WEB_ROOT = "src/main/resources/static/"
WEB_SUITE = "src/test/browser/ui.json"


def browser_cases(content):
    """Bounded, declarative UI scenarios. No executable test scripts or caller-selected URLs."""
    suite = decode(content.encode())
    exact(suite, ("cases",))
    cases = suite["cases"]
    if not isinstance(cases, list) or not 1 <= len(cases) <= 16:
        raise Rejected(400, "browser-cases")
    seen = set()
    for case in cases:
        exact(case, ("id", "steps"))
        key, steps = case["id"], case["steps"]
        if (not isinstance(key, str) or not re.fullmatch("[A-Z][A-Z0-9_]{2,63}", key) or key in seen
                or not isinstance(steps, list) or not 2 <= len(steps) <= 40):
            raise Rejected(400, "browser-case")
        seen.add(key)
        for step in steps:
            if (not isinstance(step, list) or not 2 <= len(step) <= 3
                    or not all(isinstance(s, str) and len(s) <= 240 for s in step)
                    or not step[1].strip() or step[0] not in ("click", "fill", "select", "press", "text", "value", "visible")
                    or len(step) != (2 if step[0] in ("click", "visible") else 3)):
                raise Rejected(400, "browser-step")
        if steps[-1][0] not in ("text", "value", "visible") or not any(
                s[0] in ("click", "fill", "select", "press") for s in steps):
            raise Rejected(400, "browser-assertion")
    return cases


def validate_files(profile, files, resource=None):
    """Проверяет текстовые файлы без архивов, ссылок, скрытых путей и специальных имён."""
    if resource is not None and (not isinstance(resource,str) or resource not in RESOURCES):
        raise Rejected(400, "invalid-resource")
    capacity = RESOURCES.get(resource, MAX_TOTAL_BYTES)
    if not isinstance(profile, str) or profile not in PROFILES or not isinstance(files, dict) or not 1 <= len(files) <= (8192 if resource else MAX_FILES):
        raise Rejected(400, "invalid-profile-or-files")
    if profile == "artifact-verify" and set(files) != {"bundle.json"}:
        raise Rejected(400, "validation-bundle-required")
    total = 0
    folded = set()
    for path, content in files.items():
        if not isinstance(path, str) or len(path) > 240 or not all(SEGMENT.fullmatch(p) for p in path.split("/")):
            raise Rejected(400, "invalid-file-path")
        if path.casefold() in folded or not isinstance(content, str) or "\x00" in content:
            raise Rejected(400, "invalid-file")
        folded.add(path.casefold())
        try:
            size = len(content.encode("utf-8"))
        except UnicodeError:
            raise Rejected(400, "invalid-text") from None
        total += size
        if size > (capacity if resource or profile == "artifact-verify" else MAX_FILE_BYTES) or total > capacity or PRIVATE_KEY.search(content):
            raise Rejected(400, "file-limit-or-key-material")
        if profile == "artifact-verify":
            continue
        if profile == "java-verify":
            if "/" in path or not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*\.java", path):
                raise Rejected(400, "java-source-required")
        elif path.startswith(WEB_ROOT):
            if not path.endswith((".html", ".css", ".js")) or not content.strip() or len(path)>160:
                raise Rejected(400, "browser-asset")
        elif path.startswith("src/test/browser/"):
            if path != WEB_SUITE:
                raise Rejected(400, "browser-suite")
            browser_cases(content)
        elif path != "pom.xml" and not (path.startswith(("src/main/", "src/test/"))
                and path.endswith((".java", ".xml", ".properties", ".yaml", ".yml", ".json", ".txt", ".md"))):
            raise Rejected(400, "maven-source-required")
    if profile == "java-verify" and "PilotTest.java" not in files:
        raise Rejected(400, "test-source-required")
    if profile == "maven-verify" and ("pom.xml" not in files or not any(p.startswith("src/test/") and p.endswith(".java") for p in files)):
        raise Rejected(400, "pom-and-test-required")
    if any(p.startswith(WEB_ROOT) or p == WEB_SUITE for p in files):
        if WEB_ROOT+"index.html" not in files or WEB_SUITE not in files:
            raise Rejected(400, "browser-pair-required")
    return files


def execution(value):
    """Проверяет привязку запроса к истории и снимку, а также неизменяемому набору файлов."""
    fields = ("requestId", "runId", "snapshotSha256", "profile", "files")
    exact(value, fields + ("resource",) if isinstance(value,dict) and value.get("resource") is not None else fields)
    uuid_text(value["requestId"])
    uuid_text(value["runId"])
    sha(value["snapshotSha256"])
    validate_files(value["profile"], value["files"], value.get("resource"))
    return value


def validation_report(value, payload):
    """Проверяет границы отчёта и привязку к точным байтам пакета."""
    exact(value, ("schemaVersion", "policySha256", "bundleSha256", "status", "checks"))
    sha(value["policySha256"])
    sha(value["bundleSha256"])
    if value["schemaVersion"] != "1.0" or value["bundleSha256"] != hashlib.sha256(
            payload["files"]["bundle.json"].encode("utf-8")).hexdigest():
        raise Rejected(400, "report-binding-invalid")
    if not isinstance(value["checks"], list) or not 1 <= len(value["checks"]) <= 80:
        raise Rejected(400, "report-check-count")
    states = set()
    for check in value["checks"]:
        exact(check, ("ruleId", "validator", "status", "location", "message"))
        for key, limit in (("ruleId", 80), ("validator", 40), ("location", 200), ("message", 240)):
            if not isinstance(check[key], str) or not 1 <= len(check[key]) <= limit:
                raise Rejected(400, "report-field-invalid")
        if check["status"] not in ("PASS", "FAIL", "ERROR", "NOT_APPLICABLE", "NOT_RUN", "WARN"):
            raise Rejected(400, "report-status-invalid")
        states.add(check["status"])
    expected = "ERROR" if states & {"ERROR", "NOT_RUN"} else "FAIL" if "FAIL" in states else "PASS"
    if value["status"] != expected or expected == "PASS" and "PASS" not in states:
        raise Rejected(400, "report-status-mismatch")
    if expected == "PASS" and not any(c["ruleId"] == "TRC-SPHINX" and c["status"] == "PASS" for c in value["checks"]):
        raise Rejected(400, "missing-required-validation")
    return value


def secret(name):
    """Читает секрет только из окружения доверенного процесса."""
    import os
    value = os.environ.get(name, "")
    if not 32 <= len(value) <= 1024 or any(ord(c) < 33 or ord(c) > 126 for c in value):
        raise RuntimeError("Missing or invalid service credential: " + name)
    return value


class LocalServer(HTTPServer):
    """Один запрос за раз; ограниченное ожидание чтения и конечная очередь соединений."""
    request_queue_size = 8

    def get_request(self):
        connection, address = super().get_request()
        connection.settimeout(10)
        return connection, address


class Handler(BaseHTTPRequestHandler):
    """Базовый локальный HTTP-интерфейс с ограниченным телом и безопасными ошибками."""
    server_version = "SDD/0.1"
    sys_version = ""

    def log_message(self, fmt, *args):
        """Не журналирует тела, параметры URL и токены."""

    def authorize(self, token):
        """Проверяет заранее заданную учётную запись."""
        presented = self.headers.get("Authorization", "")
        if len(presented) > 1031 or not hmac.compare_digest(presented.encode(), ("Bearer " + token).encode()):
            raise Rejected(401, "unauthorized")

    def read_body(self):
        """Не поддерживает chunked; размер проверяется до чтения."""
        if self.headers.get("Transfer-Encoding") is not None:
            raise Rejected(400, "transfer-encoding-forbidden")
        if self.headers.get_content_type() != "application/json":
            raise Rejected(415, "json-required")
        lengths = self.headers.get_all("Content-Length", [])
        if len(lengths) != 1 or not re.fullmatch(r"[0-9]{1,6}", lengths[0]):
            raise Rejected(400, "invalid-length")
        length = int(lengths[0])
        if not 0 < length <= MAX_BODY:
            raise Rejected(413, "body-limit")
        raw = self.rfile.read(length)
        if len(raw) != length:
            raise Rejected(400, "incomplete-body")
        return decode(raw)

    def send_json(self, status, value):
        """Отправляет только структурированные метаданные."""
        data = canonical(value)
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        """Общий обработчик: не выдаёт ошибки зависимостей и необработанные данные."""
        try:
            self.send_json(*self.dispatch())
        except Rejected as error:
            self.send_json(error.status, {"code": error.code})
        except (OSError, TimeoutError):
            self.send_json(503, {"code": "io-unavailable"})
        except Exception:
            self.send_json(500, {"code": "internal-error"})

    def dispatch(self):
        """Реализуется конкретным сервисом."""
        raise Rejected(404, "not-found")
