"""Offline, image-owned checks. No executable, argument or environment comes from a job."""
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import time

ROOT = Path("/opt/sdd/tools")
STAGES = frozenset(("requirements implementation-plan architecture architecture-model api test-plan "
                    "contract-tests code automated-tests quality-review developer-review architecture-review "
                    "pr-review deployment runbook release-review").split())


@dataclass(frozen=True)
class Tool:
    name: str
    sha256: str
    phase: str
    timeout: int
    needs: tuple
    stages: tuple


def plan(rows):
    if not isinstance(rows, list) or len(rows) > 24:
        raise ValueError("Invalid tool list")
    pending = {}
    for row in rows:
        if not isinstance(row, dict) or set(row) != {"name","sha256","phase","timeout","needs","stages"}:
            raise ValueError("Invalid tool contract")
        tool = Tool(**row)
        if (not isinstance(tool.name,str) or not isinstance(tool.sha256,str) or
                not re.fullmatch("[a-z][a-z0-9-]{0,39}", tool.name) or tool.name in pending or
                not re.fullmatch("[a-f0-9]{64}", tool.sha256) or tool.phase not in ("source","compiled","web") or
                type(tool.timeout) is not int or not 1 <= tool.timeout <= 45 or
                not isinstance(tool.needs,list) or not all(isinstance(n,str) for n in tool.needs) or len(set(tool.needs)) != len(tool.needs) or
                not isinstance(tool.stages,list) or not tool.stages or not all(isinstance(n,str) for n in tool.stages) or
                len(set(tool.stages)) != len(tool.stages) or not set(tool.stages) <= STAGES):
            raise ValueError("Invalid tool identity or constraints")
        pending[tool.name] = tool
    result = []
    done = set()
    for phase in ("source","compiled","web"):
        waiting = {k:v for k,v in pending.items() if v.phase == phase}
        while waiting:
            ready = sorted(k for k,v in waiting.items() if set(v.needs) <= done)
            if not ready:
                raise ValueError("Cyclic, unknown or later tool dependency")
            for name in ready:
                result.append(waiting.pop(name))
                done.add(name)
    return result


def load(root=ROOT):
    manifest = root / "registry.json"
    if not root.exists():
        return []
    if root.is_symlink() or os.access(root,os.W_OK) or os.access(manifest,os.W_OK):
        raise ValueError("Writable tool configuration")
    if manifest.is_symlink() or not manifest.is_file() or manifest.stat().st_size > 32768:
        raise ValueError("Missing or invalid image manifest")
    tools = plan(json.loads(manifest.read_bytes()))
    for tool in tools:
        file = root / tool.name
        if file.is_symlink() or not file.is_file() or not os.access(file, os.X_OK) or os.access(file, os.W_OK):
            raise ValueError("Unsafe tool")
        with file.open("rb") as stream:
            digest = hashlib.sha256()
            for chunk in iter(lambda: stream.read(65536), b""):
                digest.update(chunk)
        if digest.hexdigest() != tool.sha256:
            raise ValueError("Unpinned tool")
    return tools


def unchanged(work, files):
    for name, value in files.items():
        path = work / name
        if path.is_symlink() or not path.is_file() or not path.resolve().is_relative_to(work.resolve()):
            return False
        expected = value.encode("utf-8")
        if path.stat().st_size != len(expected) or path.read_bytes() != expected:
            return False
    return True


def execute(tools, phase, work, snapshot, files=None):
    for tool in tools:
        if tool.phase != phase:
            continue
        if files is not None and not unchanged(work, files):
            return 125
        start = time.monotonic()
        try:
            result = subprocess.run([str(ROOT / tool.name)], cwd=work, timeout=tool.timeout,
                                    stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                    env={"PATH":"/usr/bin:/bin","HOME":str(work),"LANG":"C.UTF-8","TMPDIR":"/tmp"},
                                    check=False)
            code = result.returncode
        except subprocess.TimeoutExpired:
            code = 124
        except OSError:
            code = 125
        if not code and files is not None and not unchanged(work, files):
            code = 125
        receipt = {"name":tool.name,"sha256":tool.sha256,"phase":phase,"code":code,
                   "ms":int(1000*(time.monotonic()-start)),"snapshot":snapshot,"stages":tool.stages}
        print("SDD-TOOL/1 "+json.dumps(receipt,sort_keys=True,separators=(",",":")),flush=True)
        if code:
            return code if 0 < code <= 125 else 125
    return 0
