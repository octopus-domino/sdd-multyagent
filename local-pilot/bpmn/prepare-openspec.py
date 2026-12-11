"""Explicit local install and positive/negative official CLI smoke; no inherited service credentials."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile

VERSION = "2.3.0"
def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--node", required=True, type=Path)
    parser.add_argument("--npm", required=True, type=Path)
    parser.add_argument("--directory", required=True, type=Path)
    parser.add_argument("--verify-only", action="store_true")
    args = parser.parse_args()
    node = args.node.resolve(strict=True)
    directory = args.directory.resolve()
    package = directory / "node_modules/@fission-ai/openspec"
    cli = package / "bin/openspec.js"
    lock = directory / "package-lock.json"
    with tempfile.TemporaryDirectory(prefix="sdd-openspec-setup-") as temp:
        home = Path(temp)
        env = {k:v for k,v in os.environ.items() if k.upper() in {"SYSTEMROOT","WINDIR","COMSPEC","PATHEXT"}}
        env.update({"PATH":str(node.parent), "HOME":temp,"USERPROFILE":temp,
                    "APPDATA":temp,"LOCALAPPDATA":temp,"TEMP":temp,"TMP":temp,
                    "XDG_CONFIG_HOME":temp,"XDG_DATA_HOME":temp,"XDG_CACHE_HOME":temp,
                    "CI":"1","OPENSPEC_TELEMETRY":"0","DO_NOT_TRACK":"1","OPEN_SPEC_INTERACTIVE":"0"})
        def run(command, cwd, timeout=60):
            return subprocess.run([str(node),*map(str,command)], cwd=cwd, env=env,
                                  stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                  stderr=subprocess.STDOUT, timeout=timeout, shell=False)
        version = run(["--version"], home)
        if version.returncode or tuple(map(int,version.stdout.decode("ascii").strip().lstrip("v").split("."))) < (22,20,0):
            raise RuntimeError("Node.js >=22.20.0 required")
        if not package.exists() and not args.verify_only:
            npm = args.npm.resolve(strict=True)
            candidates = [npm.parent/"node_modules/npm/bin/npm-cli.js",node.parent/"node_modules/npm/bin/npm-cli.js"]
            npm_cli = next((p for p in candidates if p.is_file()), None)
            if npm_cli is None:
                raise RuntimeError("Native npm-cli.js not found; install official Node/npm distribution")
            directory.mkdir(parents=True, exist_ok=True)
            user_config = home/"user.npmrc"
            global_config = home/"global.npmrc"
            user_config.write_text("", encoding="utf-8")
            global_config.write_text("", encoding="utf-8")
            env.update({"NPM_CONFIG_USERCONFIG":str(user_config),"NPM_CONFIG_GLOBALCONFIG":str(global_config),
                        "NPM_CONFIG_REGISTRY":"https://registry.npmjs.org/","NPM_CONFIG_CACHE":str(home/"npm-cache")})
            result = run([npm_cli,"install","--prefix",directory,"--ignore-scripts","--no-audit",
                          "--no-fund","--save-exact","@fission-ai/openspec@"+VERSION], home, 240)
            if result.returncode:
                raise RuntimeError("OpenSpec npm install failed (exit "+str(result.returncode)+")")
        if not cli.is_file() or not lock.is_file():
            raise RuntimeError("OpenSpec CLI not installed; run prepare-openspec.ps1")
        meta = json.loads((package/"package.json").read_text(encoding="utf-8"))
        if meta.get("name") != "@fission-ai/openspec" or meta.get("version") != VERSION:
            raise RuntimeError("OpenSpec package version mismatch")
        result = run([cli,"--version"], home)
        if result.returncode or result.stdout.decode("utf-8").strip()!=VERSION:
            raise RuntimeError("OpenSpec CLI version readback failed")
        if not args.verify_only:
            project = home/"project"
            (project/"openspec/specs").mkdir(parents=True)
            (project/"openspec/config.yaml").write_text("schema: spec-driven\n", encoding="utf-8")
            change=project/"openspec/changes/probe-calculator"
            target=change/"specs/calculator/spec.md"
            target.parent.mkdir(parents=True)
            (change/"proposal.md").write_text("# Probe\n\n## Why\n\nStructural validation smoke.\n", encoding="utf-8")
            target.write_text("## Purpose\n\nValidate the structure of the synthetic calculator capability.\n\n## ADDED Requirements\n\n### Requirement: REQ_SUM\n\nThe calculator SHALL add integers.\n\n#### Scenario: AC_SUM\n\n- **WHEN** adding 2 and 3\n- **THEN** the result is 5\n", encoding="utf-8")
            if run([cli,"validate","probe-calculator","--no-interactive"],project).returncode:
                raise RuntimeError("OpenSpec positive CLI smoke failed")
            target.write_text("## ADDED Requirements\n\n### Requirement: REQ_SUM\n\nThe calculator SHALL add integers.\n", encoding="utf-8")
            if run([cli,"validate","probe-calculator","--no-interactive"],project).returncode == 0:
                raise RuntimeError("OpenSpec negative CLI smoke did not reject missing scenario")
        lock_sha = hashlib.sha256(lock.read_bytes()).hexdigest()
        admission_path = directory/"admission.json"
        admission = {"version":VERSION,"lockSha256":lock_sha,"positiveAndNegativeSmoke":"PASS"}
        if args.verify_only:
            if not admission_path.is_file() or json.loads(admission_path.read_text(encoding="utf-8")) != admission:
                raise RuntimeError("OpenSpec lock differs from local smoke admission; rerun explicit preparation")
        else:
            admission_path.write_text(json.dumps(admission,indent=2)+"\n",encoding="utf-8")
        print(json.dumps({"node":str(node),"cli":str(cli.resolve()),"lockSha256":lock_sha,"version":VERSION,
                          "smoke":"PREVIOUSLY_ADMITTED" if args.verify_only else "PASS"}))
if __name__=="__main__":
    try: main()
    except RuntimeError as error:
        print(str(error), file=__import__("sys").stderr)
        raise SystemExit(1) from None
    except Exception as error:
        print("OpenSpec preparation failed: "+type(error).__name__,file=__import__("sys").stderr)
        raise SystemExit(1) from None
