"""Create a private, disposable Git checkout from an independently pinned ticket."""
import argparse
import json
from pathlib import Path
import tempfile

from bridge import branch, inspect_commit, file_path, git, parse, prepare, read, require, ticket

DOCUMENT = "artifact.json"


def git_local(repo, *args):
    return git(repo, "-c", "core.hooksPath=" + str(Path(repo).resolve() / ".git" / "disabled-hooks"),
               "-c", "core.autocrlf=false", *args)


def create(task, pin, source, destination):
    source, destination = Path(source).resolve(strict=True), Path(destination).absolute()
    require(not destination.exists() and not destination.is_symlink(), "destination must be new")
    require(source not in destination.resolve().parents, "workspace must be outside source")
    require(prepare(task, source, pin["target"]) == pin, "ticket or base changed")
    files = parse(task["artifact"]).get("files", {})
    require(isinstance(files, dict) and len(files) <= 4096, "invalid file map")
    paths = [DOCUMENT, *files]
    require(len({p.casefold() for p in paths}) == len(paths), "path collision")
    for path in paths:
        file_path(path)
    name = "handoff/" + task["challenge"]
    with tempfile.TemporaryDirectory(dir=destination.parent) as temp:
        repo = Path(temp, "workspace")
        repo.mkdir()
        git_local(repo, "init", "-q", "-b", "initial", "--object-format=" + ("sha256" if len(pin["base"]) == 64 else "sha1"))
        git_local(repo, "fetch", "--no-tags", "--no-recurse-submodules", "--", str(source), pin["target"])
        require(git(repo,"rev-parse","FETCH_HEAD").decode().strip() == pin["base"], "base moved")
        # Reject links and submodules at every destination, including parent directories.
        entries = git(repo, "ls-tree", "-r", "-z", pin["base"]).split(b"\0")
        unsafe = {row.split(b"\t",1)[1].decode().casefold() for row in entries if row and
                  not row.startswith((b"100644 blob ",b"100755 blob "))}
        for path in paths:
            require(not any(p.as_posix().casefold() in unsafe for p in [Path(path), *Path(path).parents]),
                    "link or submodule in destination")
        git_local(repo, "switch", "-q", "-c", name, pin["base"])
        for path, content in [(DOCUMENT, task["artifact"]), *files.items()]:
            dest = repo / path
            require(isinstance(content, str) and dest.resolve().is_relative_to(repo.resolve())
                    and not dest.is_symlink(), "expected text under workspace")
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(content.encode("utf-8"))
        git_local(repo, "add", "-f", "--", *paths)
        require(prepare(task, source, pin["target"]) == pin, "target moved during export")
        require(not destination.exists(), "destination appeared")
        repo.rename(destination)
    return dict(directory=str(destination), base=pin["base"], branch=name, document=DOCUMENT)


def submit(task, pin, source, workspace):
    workspace = Path(workspace).resolve(strict=True)
    require((workspace / ".git").is_dir(), "expected independent checkout")
    ref = "refs/heads/handoff/" + task["challenge"]
    require(git(workspace,"symbolic-ref","HEAD").decode().strip() == ref, "wrong branch")
    require(not git_local(workspace,"status","--porcelain","--untracked-files=all"), "commit all edits first")
    head = branch(workspace,ref)
    require(head != pin["base"] and pin == prepare(task,source,pin["target"]), "unchanged or stale")
    # Import by SHA into a new local review ref. Never push to a network remote or replace a ref.
    review = "refs/heads/review/" + head
    git_local(source,"fetch","--no-tags","--no-recurse-submodules","--no-write-fetch-head",
              "--",str(workspace),ref)
    require(branch(workspace,ref) == head, "work branch moved")
    result = inspect_commit(task,pin,source,head,DOCUMENT)
    if git(source, "for-each-ref","--format=%(refname)",review).strip():
        require(branch(source,review) == head,"review ref collision")
    else:
        git_local(source,"update-ref",review,head,"0"*len(head))
    require(branch(source,review) == head,"review ref changed")
    return dict(review=review, head=head, paths=result["paths"], artifactSha256=result["artifactSha256"])


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument("command",choices=["create","submit"])
    for key in ("ticket","pin","source","workspace"):
        cli.add_argument(key)
    a = cli.parse_args()
    action = create if a.command == "create" else submit
    print(json.dumps(action(ticket(a.ticket), read(a.pin), a.source, a.workspace)))
