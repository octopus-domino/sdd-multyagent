#!/usr/bin/env python3
"""Синтетический HTTP-исполнитель для проверки транспорта; не является языковой моделью."""
import hashlib
import json
from pathlib import Path
import re
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


def fixture_reply(body):
    """Только для синтетического теста: консультация и транспорт остаются прежними."""
    prompt = body.get("messages", [{}])[0].get("content", "")
    match = re.search(r'stepId:"([a-z-]+)"', prompt)
    if not match:
        return "fixture-only"
    path = Path(__file__).resolve().parents[2] / "examples/US-DEMO-001/typed/bundle.json"
    artifacts = json.loads(path.read_text(encoding="utf-8"))["artifacts"]
    # Fixture for the split artifact graph; no real inference.
    architecture = next(a for a in artifacts if a["stepId"] == "architecture")
    step = match.group(1)
    if step in ("architecture", "architecture-model", "api"):
        if step == "architecture":
            value = {**architecture, "nodes": [n for n in architecture["nodes"] if n["kind"] == "ADR"], "files": {}, "apiChange": "NONE"}
        elif step == "architecture-model":
            value = {**architecture, "stepId": step, "nodes": [n for n in architecture["nodes"] if n["kind"] == "ARCH_MODEL"], "files": {"architecture-model.json": architecture["files"]["architecture-model.json"]}, "apiChange": "NONE"}
        else:
            adr = next(n["id"] for n in architecture["nodes"] if n["kind"] == "ADR")
            model = next(n["id"] for n in architecture["nodes"] if n["kind"] == "ARCH_MODEL")
            value = {"schemaVersion":"1.0", "stepId":"api", "title":"API NONE", "summary":"Synthetic no change", "nodes":[{"id":"API_NONE_001","kind":"REVIEW","title":"No API change","statement":"Synthetic no change","links":[adr,model]}], "files":{}, "apiChange":"NONE"}
        return json.dumps(value, ensure_ascii=False)
    return json.dumps(next(a for a in artifacts if a["stepId"] == step), ensure_ascii=False)


def vector(text):
    """Фиксированный ненулевой четырёхмерный вектор для транспортного теста."""
    digest = hashlib.sha256(text.encode("utf-8")).digest()
    return [1.0 + digest[i] / 255.0 for i in range(4)]


class Runtime(BaseHTTPRequestHandler):
    """Разрешает только два тестовых метода; не пишет тела и секреты в журнал."""

    def log_message(self, fmt, *args):
        """Не выводить запросы и заголовки тестового транспорта."""
        return

    def reply(self, status, payload):
        """Отправить ограниченный JSON-ответ."""
        data = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        """Эмулирует только текстовый ответ и векторизацию синтетических данных."""
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 262144:
                self.reply(413, {"code": "invalid-length"})
                return
            body = json.loads(self.rfile.read(length))
            if self.path == "/v1/chat/completions":
                self.reply(200, {"choices": [{"message": {"content": fixture_reply(body)}, "finish_reason": "stop"}]})
            elif self.path == "/v1/embeddings":
                self.reply(200, {"data": [{"index": i, "embedding": vector(text)}
                                          for i, text in enumerate(body["input"])]})
            else:
                self.reply(404, {"code": "not-found"})
        except (ValueError, KeyError, TypeError):
            self.reply(400, {"code": "invalid-request"})


if __name__ == "__main__":
    # Только loopback; не размещать в промышленной среде.
    ThreadingHTTPServer(("127.0.0.1", 8090), Runtime).serve_forever()
