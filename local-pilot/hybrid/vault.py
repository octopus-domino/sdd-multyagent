"""Portable Markdown vault. No network, credentials, ref updates or automatic approvals."""
import argparse
import json
from pathlib import Path
import re
import sys
import time
from bridge import branch, changed, digest, parse, read, require

MARK = "\n<!-- product-links -->\n"
ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,79}")
RISK = re.compile(r"-----BEGIN [^\n]*PRIVATE KEY|github_pat_|gh[pousr]_[A-Za-z0-9]{20,}|Bearer [a-zA-Z0-9_.-]{24,}", re.I)


def encode(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True)


def write(target, text):
    with target.open("x", encoding="utf-8", newline="\n") as f:
        f.write(text)


def filename(key):
    return "obj-" + digest(key)[:32] + ".md"


def render(node, graph):
    meta = dict(id=node["id"], key=node["key"], title=node["title"], kind=node["kind"],
                file=node["file"], share=node["share"], links=node["links"],
                version=node["version"], source=node["source"], sha=node["sha"],
                stale=graph["stale"].get(node["key"], []))
    text = "---\n" + "".join(k + ": " + encode(v) + "\n" for k, v in meta.items()) + "---\n"
    body = node["body"].replace("\r\n","\n")
    if not node["key"].startswith("note:"):
        try:
            if node["kind"] != "FILE":
                body = json.dumps(parse(body), ensure_ascii=False, indent=2)
        except ValueError:
            pass
        fence = "`" * max([3] + [len(s)+1 for s in re.findall(r"`+",body)])
        body = fence + "\n" + body + "\n" + fence
    return text + body + MARK + "".join("- [" + e["type"] + "](" + filename(e["target"]) + ")\n"
                                        for e in node["links"] if not e["target"].startswith("?"))


def export(graph, folder):
    require(not RISK.search(encode(graph["nodes"])), "possible credentials in graph")
    folder.mkdir(mode=0o700, parents=True, exist_ok=False)
    index = dict(project=graph["project"], base=graph["head"], files={})
    toc = ["# Версия " + str(graph["version"]), ""]
    for node in graph["nodes"]:
        name = filename(node["key"])
        text = render(node,graph)
        write(folder/name,text)
        index["files"][name] = dict(key=node["key"], sha=digest(text))
        title = re.sub(r"[^\w .-]", " ", node["title"])[:120]
        toc.append("- [" + title + "](" + name + ")")
    write(folder/"Index.md","\n".join(toc)+"\n")
    write(folder/"product-index.json",encode(index))
    write(folder/"Product.base",'filters:\n  and:\n    - \'file.hasProperty("kind")\'\nviews:\n  - type: table\n    name: Product\n    order:\n      - file.name\n      - title\n      - kind\n      - version\n      - share\n')


def note(text, previous):
    require(text.startswith("---\n") and "\n---\n" in text, "missing front matter")
    head, body = text[4:].split("\n---\n",1)
    meta = {}
    for line in head.splitlines():
        k, sep, v = line.partition(":")
        require(sep and k not in meta, "invalid header")
        meta[k] = parse(v.strip())
    title = meta["title"]
    require(ID.fullmatch(meta["id"]) and isinstance(title,str), "bad note")
    key = "note:"+meta["id"]
    edges = meta.get("links",[])
    if previous and not previous.startswith("note:"):
        key_id = "review-"+digest(previous)[:24]
        edges = [dict(type="documents",target=previous)]
        title = "Предложение · " + title[:180]
    else:
        require(not previous or previous==key, "note ID changed")
        key_id = meta["id"]
    content = body.rsplit(MARK,1)[0] if MARK in body else body
    model = {}
    if previous and previous.startswith("note:") and meta.get("source") == "Model":
        model = dict(kind=meta["kind"], expected=meta["sha"])
    return dict(id=key_id,title=title,links=edges,body=content,file=meta.get("file",""), **model,
                share=False if previous and not previous.startswith("note:") else meta.get("share",False))


def collect(folder):
    index_path = folder/"product-index.json"
    require(not index_path.is_symlink(), "invalid index")
    index = read(index_path)
    require(not any(p.parent!=folder and ".obsidian" not in p.parts for p in folder.rglob("*.md")),
            "move nested Markdown files to the vault root before import")
    notes = []
    actual = {}
    for f in sorted(folder.glob("*.md")):
        if f.name=="Index.md":
            continue
        require(f.is_file() and not f.is_symlink() and f.stat().st_size<=32<<20, "unsafe Markdown path")
        text = f.read_text(encoding="utf-8-sig")
        actual[f.name]=True
        old=index["files"].get(f.name)
        if old and old["sha"]==digest(text):
            continue
        if not old and not text.startswith("---\n"):
            # A plain .md file becomes a private proposal with a reproducible ID.
            key_id=f.stem if ID.fullmatch(f.stem) else "md-"+digest(f.stem)[:24]
            links=[]
            for item in re.findall(r"\[\[([^\]|#]+)(?:[|#][^\]]*)?\]\]",text):
                stem=item.removesuffix(".md")
                known=index["files"].get(stem+".md")
                target=known["key"] if known else "note:"+(stem if ID.fullmatch(stem) else "md-"+digest(stem)[:24])
                edge=dict(type="depends",target=target)
                if edge not in links:
                    links.append(edge)
            notes.append(dict(id=key_id,title=f.stem,file="",share=False,body=text,links=links))
        else:
            notes.append(note(text,old and old["key"]))
    for name, old in index["files"].items():
        if name not in actual:
            require(old["key"].startswith("note:"), "missing generated document, export again")
            notes.append(dict(id=old["key"][5:],delete=True))
    require(not any("note:"+n["id"] in {v["key"] for v in index["files"].values()}
                    for n in notes if not n.get("delete") and not (folder/filename("note:"+n["id"])).exists()),
            "renamed note conflicts with a deleted ID")
    return dict(base=index["base"],project=index["project"],notes=notes,paths=[],ref="markdown")


def git_patch(graph,repo,base,ref):
    head=branch(repo,ref)
    paths=[] if head==base else changed(repo,base,head)
    return dict(project=graph["project"],base=graph["head"],ref=base+".."+head,paths=paths,notes=[])


def save(packet, target):
    text=encode(packet)
    require(packet["notes"] or packet["paths"], "no changes")
    require(len(text.encode())<=512000 and not RISK.search(text), "too large or possible credentials")
    write(target,text)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    subs=parser.add_subparsers(dest="action",required=True)
    for action in ("export","import","git"):
        cmd=subs.add_parser(action)
        cmd.add_argument("source",type=Path)
        cmd.add_argument("output",type=Path)
        if action=="git":
            cmd.add_argument("--repo",type=Path,required=True)
            cmd.add_argument("--base",required=True)
            cmd.add_argument("--ref",default="refs/heads/main")
            cmd.add_argument("--watch",type=int,default=0,help="poll interval, stop after first change")
    a=parser.parse_args()
    if a.action=="export":
        export(read(a.source),a.output)
    elif a.action=="import":
        save(collect(a.source),a.output)
    else:
        while True:
            patch=git_patch(read(a.source),a.repo,a.base,a.ref)
            if patch["paths"] or not a.watch:
                save(patch,a.output)
                break
            time.sleep(max(5,a.watch))


if __name__=="__main__":
    try:
        main()
    except (ValueError, KeyError, TypeError, OSError) as exc:
        sys.exit("Vault: "+str(exc))
