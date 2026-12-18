"""Build a separate offline Java Sandbox candidate. Does not change the active image."""
import argparse
import hashlib
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile


def checked(source, digest, output, entry):
    if not re.fullmatch("[a-f0-9]{64}", digest) or source.stat().st_size > 32*1024*1024:
        raise ValueError("Invalid Jar size or SHA-256")
    data = source.read_bytes()
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError("SHA-256 mismatch for " + source.name)
    output.write_bytes(data)
    with zipfile.ZipFile(output) as jar:
        if entry not in jar.namelist():
            raise ValueError("Wrong JaCoCo distribution Jar")


def build(args):
    if not re.fullmatch(r"[a-z0-9./_:-]+@sha256:[a-f0-9]{64}", args.base):
        raise ValueError("Use an approved local base pinned by digest")
    with tempfile.TemporaryDirectory() as temp:
        folder = Path(temp)
        for name, entry in (("agent", "org/jacoco/agent/rt/RT.class"), ("cli", "org/jacoco/cli/internal/Main.class")):
            checked(getattr(args, name), getattr(args, name+"_sha256"), folder/(name+".jar"), entry)
        src = Path(__file__).resolve().parent
        for name in ("runner.py", "protocol.py", "browser.py", "tool_registry.py"):
            (folder/name).write_bytes((src/name).read_bytes())
        template = (src/"Containerfile").read_text(encoding="utf-8")
        if template.count("WORKDIR /work") != 1:
            raise ValueError("Unexpected sandbox template")
        (folder/"Containerfile").write_text(template.replace("WORKDIR /work",
            "COPY agent.jar cli.jar /opt/sdd/jacoco/\nWORKDIR /work"), encoding="utf-8")
        subprocess.run(["podman","build","--pull=never","--network=none","--build-arg",
                        "BASE_IMAGE="+args.base,"--iidfile",str(folder/"image.id"),str(folder)], check=True)
        return (folder/"image.id").read_text().strip()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", required=True)
    for artifact in ("agent", "cli"):
        parser.add_argument("--"+artifact, type=Path, required=True)
        parser.add_argument("--"+artifact+"-sha256", required=True)
    print(build(parser.parse_args()))
