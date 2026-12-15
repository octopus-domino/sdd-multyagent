"""SDD local Git bridge. No checkout, push, hooks, fetched code or network required."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time

HEX = re.compile(r"[0-9a-f]{64}")
COMMIT = re.compile(r"[0-9a-f]{40}|[0-9a-f]{64}")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def unique(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "duplicate JSON key")
        result[key] = value
    return result


def parse(text):
    return json.loads(text, object_pairs_hook=unique, parse_constant=lambda _: require(False, "nonfinite"))


def read(path):
    return parse(Path(path).read_text(encoding="utf-8-sig"))


def digest(value):
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def git(repo, *args):
    return subprocess.check_output(["git", "--no-replace-objects", "-C", str(repo), *args],
                                   timeout=60)


def branch(repo, name):
    require(re.fullmatch(r"refs/(heads|remotes)/[A-Za-z0-9_./-]+", name), "use a fully qualified ref")
    git(repo, "check-ref-format", name)
    return git(repo, "rev-parse", "--verify", name + "^{commit}").decode().strip()


def changed(repo, base, head):
    require(COMMIT.fullmatch(base) and COMMIT.fullmatch(head) and base != head, "bad revisions")
    git(repo, "merge-base", "--is-ancestor", base, head)
    paths = git(repo, "diff", "--no-ext-diff", "--no-renames", "--name-only", "-z", base, head)
    return sorted(p.decode() for p in paths.split(b"\0") if p)


def file_path(path):
    require(isinstance(path, str) and re.fullmatch(r"[a-zA-Z0-9_./@+-]+", path)
            and all(part and not part.endswith(".") and part.casefold() not in
                    (".git", ".gitattributes", ".gitmodules", ".github", ".gitlab-ci.yml")
                    and not re.fullmatch(r"(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9]|git~[0-9]+)([.].*)?",part)
                    for part in path.split("/")), "bad file")


def blob(repo, head, path):
    file_path(path)
    require(COMMIT.fullmatch(head), "bad commit")
    item = git(repo, "ls-tree", "-z", head, "--", path)
    require(item.startswith((b"100644 blob ", b"100755 blob ")), "regular files only")
    ref = head + ":" + path
    require(int(git(repo, "cat-file", "-s", ref)) <= 32 << 20, "file too large")
    return git(repo, "cat-file", "blob", ref).decode()


def impact(paths, graph):
    """Dependency edges point from a consumer to its prerequisites."""
    owners, deps = graph["owners"], graph["depends"]
    require(all(isinstance(v, list) and all(k in deps for k in v)
                for v in [*owners.values(), *deps.values()]), "dangling graph edge")
    affected = {k for p in paths for k in owners.get(p, [])}
    unknown = [p for p in paths if not owners.get(p)]
    if unknown:
        affected.update(deps)
    while True:
        extra = {k for k, v in deps.items() if affected.intersection(v)} - affected
        if not extra:
            return dict(changed=paths, affected=sorted(affected), unmapped=unknown,
                        fullReview=bool(unknown))
        affected.update(extra)


def ticket(path):
    t = read(path)
    require(HEX.fullmatch(t["challenge"]) and HEX.fullmatch(t["inputSha256"]), "bad ticket")
    require(parse(t["artifact"])["stepId"] == t["stage"], "wrong original stage")
    return t


def prepare(t, repo, target):
    base = branch(repo, target)
    require(branch(repo, target) == base, "target changed")
    return dict(base=base, target=target, challenge=t["challenge"], inputSha256=t["inputSha256"],
                original=digest(t["artifact"]), stage=t["stage"])


def candidate(t, pin, repo, work, document):
    require(pin == prepare(t, repo, pin["target"]), "target moved or different ticket")
    head = branch(repo, work)
    return inspect_commit(t, pin, repo, head, document, work)


def inspect_commit(t, pin, repo, head, document, work=None):
    require(pin == prepare(t, repo, pin["target"]), "target moved or different ticket")
    paths = changed(repo, pin["base"], head)
    raw = blob(repo, head, document)
    doc = parse(raw)
    require(doc["stepId"] == t["stage"], "different stage")
    # Include actual tracked source files when this stage contains code.
    files = doc.get("files", {})
    original = parse(t["artifact"]).get("files", {})
    require(isinstance(files, dict) and isinstance(original, dict) and len(files)<=4096
            and files.keys() == original.keys(), "file scope changed")
    allowed = [document, *files]
    require(len({p.casefold() for p in allowed}) == len(allowed), "path collision")
    require(set(paths) <= set(allowed), "unrelated changes")
    raw_delta = git(repo, "diff", "--no-ext-diff", "--no-renames", "--raw", "-z", pin["base"], head)
    for header in raw_delta.split(b"\0")[:-1:2]:
        previous, current = header.split()[:2]
        require(current in (b"100644",b"100755") and
                (previous[1:] == current or (previous == b":000000" and current == b"100644")),
                "unsupported file mode change")
    total = 0
    modified = False
    for path in files:
        content = blob(repo, head, path)
        modified |= content != files[path]
        total += len(content.encode("utf-16-le"))
        require(total <= 32 << 20, "oversize files")
        files[path] = content
    if modified:
        raw = json.dumps(doc, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
    require(len(raw.encode("utf-16-le")) <= 2 * (16 << 20), "oversize artifact")
    require((not work or branch(repo, work) == head) and branch(repo, pin["target"]) == pin["base"], "refs changed")
    return dict(challenge=t["challenge"], inputSha256=t["inputSha256"], base=pin["base"],
                head=head, artifact=raw, artifactSha256=digest(raw), paths=paths)


def attest(data, evidence, key):
    # Evidence and signing key must originate outside the developer workspace.
    expected = {k: data[k] for k in ("challenge", "base", "head", "artifactSha256")}
    require(evidence == dict(expected, status="PASS"), "CI evidence mismatch")
    issued = int(time.time())
    message = "\n".join(["sdd-ci-v1", data["challenge"], data["base"], data["head"],
                         data["artifactSha256"], str(issued), "PASS"]).encode()
    import base64
    import tempfile
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp, "input")
        path.write_bytes(message)
        signature = subprocess.check_output(["openssl", "pkeyutl", "-sign", "-rawin",
                                              "-inkey", str(key), "-in", str(path)], timeout=15)
    require(len(signature) == 64, "Ed25519 required")
    return dict(data, issued=issued, signature=base64.b64encode(signature).decode())


def compare(left, right):
    for k in ("base", "case", "model", "checksSha256"):
        require(left[k] and left[k] == right[k], "unmatched " + k)
    require(COMMIT.fullmatch(left["base"]) and HEX.fullmatch(left["checksSha256"]), "missing pin")
    def totals(row):
        stages = row["stages"]
        require(stages and len({s["stage"] for s in stages}) == len(stages), "duplicate or empty stages")
        require(all(type(s[k]) is int and s[k] >= 0 for s in stages
                    for k in ("tokens", "calls", "unknown")), "bad cost")
        require(all(not s["unknown"] for s in stages), "incomplete usage")
        require(row["accepted"] is True, "unaccepted outcome")
        return {k: sum(s[k] for s in stages) for k in ("calls", "tokens")}
    require({s["stage"] for s in left["stages"]} == {s["stage"] for s in right["stages"]}, "stages differ")
    a, b = totals(left), totals(right)
    return dict(reference=a, candidate=b, deltaTokens=b["tokens"]-a["tokens"])


def main():
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest="command", required=True)
    for name, fields in {"pin":"ticket repo target", "inspect":"ticket pin repo work document",
                         "sign":"ticket pin repo work document evidence key",
                         "impact":"repo base head graph", "compare":"reference candidate"}.items():
        cmd = sub.add_parser(name)
        cmd.add_argument("--out",help="new UTF-8 output file")
        if name=="sign":
            cmd.add_argument("--approval",help="external decision receipt")
        for field in fields.split():
            cmd.add_argument(field)
    a = parser.parse_args()
    if a.command == "compare":
        result = compare(read(a.reference), read(a.candidate))
    elif a.command == "impact":
        result = impact(changed(a.repo, a.base, a.head), read(a.graph))
    elif a.command == "pin":
        result = prepare(ticket(a.ticket), a.repo, a.target)
    else:
        result = candidate(ticket(a.ticket), read(a.pin), a.repo, a.work, a.document)
        if a.command == "sign":
            if a.approval:
                from external import attach
                result=attach(result,read(a.approval))
            elif ticket(a.ticket).get("externalApproval"):
                raise ValueError("external decision required")
            result = attest(result, read(a.evidence), a.key)
    import sys
    raw=json.dumps(result, ensure_ascii=False).encode("utf-8")
    if a.out:
        with open(a.out,"xb") as file:
            file.write(raw)
    else:
        sys.stdout.buffer.write(raw)


if __name__ == "__main__":
    main()
