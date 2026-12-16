"""Install the pinned upstream distribution once. Offline deployments can prepopulate the cache."""
from pathlib import Path
import hashlib
import os
import shutil
import sys
import tempfile
import urllib.request

SHA = "cc6328e611ed6c5ccb9d8573ddbe07c5c3f0b4f6a37dde02eb01ff81e121ef98"
URL = "https://github.com/jgraph/drawio/releases/download/v32.8.8/draw.war"


def verified(path):
    if not path.is_file():
        return False
    with path.open("rb") as stream:
        digest = hashlib.sha256()
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
        return digest.hexdigest() == SHA


def install(target):
    if verified(target):
        return
    if os.environ.get("SDD_OFFLINE") == "1":
        raise RuntimeError("Provision draw.io offline at " + str(target))
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=target.parent) as tmp:
        staged = Path(tmp) / "draw.war"
        with urllib.request.urlopen(URL, timeout=30) as response, staged.open("wb") as out:
            shutil.copyfileobj(response, out)
        if not verified(staged):
            raise RuntimeError("Unexpected draw.io SHA-256")
        staged.replace(target)


if __name__ == "__main__":
    try:
        install(Path(sys.argv[1]))
    except (OSError, RuntimeError) as exc:
        print(f"draw.io preparation failed ({type(exc).__name__}). Check local cache and network access.")
        sys.exit(1)
