#!/usr/bin/env python3
"""Экспортирует текущие текстовые проекты и манифест в новый локальный каталог.
Не выполняет Git push, команды из материалов или утверждение артефактов.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import uuid
from urllib.request import Request, build_opener, ProxyHandler, HTTPRedirectHandler


class NoRedirect(HTTPRedirectHandler):
    """Запрещает переходы по непроверенным адресам."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        """Не создавать запрос по перенаправлению."""
        return None


OPENER = build_opener(ProxyHandler({}), NoRedirect())


def get(path):
    """Читает данные только с локального оркестратора."""
    req = Request("http://127.0.0.1:8086" + path,
                  headers={"Authorization": "Bearer " + os.environ["SDD_ORCHESTRATOR_SUBMIT_TOKEN"]})
    with OPENER.open(req, timeout=180) as response:
        return json.load(response)


def main():
    """Проверяет версии, имена и хеши до записи; новый каталог не перезаписывается."""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run_id", type=uuid.UUID)
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()
    base = "/v1/runs/" + str(args.run_id)
    before = get(base)
    drafts = get(base + "/drafts")
    after = get(base)
    if before["version"] != after["version"] or before["snapshotSha256"] != after["snapshotSha256"]:
        raise RuntimeError("Run changed; export again")
    entries = []
    source_files = {}
    for draft in drafts:
        name = draft["stepId"]
        if not re.fullmatch(r"[a-z][a-z-]{0,80}", name):
            raise ValueError("Invalid artifact name")
        content = draft["content"].encode("utf-8")
        if hashlib.sha256(content).hexdigest() != draft["sha256"]:
            raise ValueError("Content digest mismatch")
        report = draft.get("validation")
        if not report or report.get("status") != "PASS":
            raise ValueError("Artifact validation required")
        document = json.loads(draft["content"])
        if document.get("stepId") != name or document.get("schemaVersion") != "1.0":
            raise ValueError("Invalid typed artifact")
        for path, text in document["files"].items():
            if len(path)>160 or not all(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,79}", part) for part in path.split("/")):
                raise ValueError("Invalid source path")
            if path.casefold() in {p.casefold() for p in source_files} or not isinstance(text,str):
                raise ValueError("Duplicate or invalid source")
            source_files[path] = text.encode("utf-8")
        entries.append((name + ".json", content, {k: v for k, v in draft.items() if k != "content"}))
    if len({name for name, _, _ in entries}) != len(entries):
        raise ValueError("Duplicate artifact")
    target = args.destination / f"{args.run_id}-v{after['version']}"
    target.mkdir(mode=0o700, parents=False, exist_ok=False)
    for name, content, _ in entries:
        with (target / name).open("xb") as file:
            file.write(content)
    for path, content in sorted(source_files.items()):
        destination = target / "files" / path
        destination.parent.mkdir(parents=True, exist_ok=True)
        with destination.open("xb") as file:
            file.write(content)
    manifest = dict(status="DRAFT_EXPORT", run=after,
                    artifacts=[dict(path=name, **meta) for name, _, meta in entries],
                    files=[dict(path="files/"+path,sha256=hashlib.sha256(content).hexdigest())
                           for path,content in sorted(source_files.items())])
    with (target / "manifest.json").open("x", encoding="utf-8") as file:
        json.dump(manifest, file, ensure_ascii=False, indent=2)
    print("Export complete; human review required.")


if __name__ == "__main__":
    main()
