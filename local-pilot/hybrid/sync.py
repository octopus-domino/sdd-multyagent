"""Fetch only into a fresh private mirror. Never modify a live checkout or remote refs."""
import argparse
import json
from pathlib import Path
import re
import sys
import tempfile
from bridge import blob, branch, changed, git, impact, read, require


def collect(config, sources=None):
    paths, heads = [], {}
    repos = config["repositories"]
    require(isinstance(repos, dict) and 0 < len(repos) <= 32, "invalid repository count")
    for alias, item in repos.items():
        require(re.fullmatch(r"[a-zA-Z0-9_-]+", alias), "invalid alias")
        target = item["branch"]
        require(target.startswith("refs/heads/"), "use a full branch name")
        origin = item["url"]
        require(origin.startswith(("https://","ssh://")) or Path(origin).is_absolute(), "unsupported SCM")
        with tempfile.TemporaryDirectory() as tmp:
            git(tmp,"init","--bare","-q")
            git(tmp,"check-ref-format",target)
            git(tmp,"-c","fetch.fsckObjects=true","fetch","--no-tags","--no-recurse-submodules",
                "--",origin,target+":refs/heads/incoming")
            head = branch(tmp,"refs/heads/incoming")
            base = item["base"]
            if head != base:
                paths.extend(alias+"/"+p for p in changed(tmp,base,head))
            if sources is not None:
                for key in sources:
                    if key.startswith(alias + "/"):
                        sources[key] = blob(tmp,head,key[len(alias)+1:])
            heads[alias] = head
    return dict(impact(sorted(paths), config["graph"]), heads=heads,
                status="REVIEW_REQUIRED" if paths else "UNCHANGED")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("config",help="trusted local SCM configuration")
    args = parser.parse_args()
    result = collect(read(args.config))
    sys.stdout.buffer.write(json.dumps(result,ensure_ascii=False).encode())
    if result["status"] != "UNCHANGED":
        sys.exit(3)
