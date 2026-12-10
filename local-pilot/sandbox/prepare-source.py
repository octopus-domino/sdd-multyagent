"""Normalize the selected trusted Bash entry point after a Windows Git archive transfer."""
from pathlib import Path
import subprocess
import sys


def main():
    """Reject malformed text and check Bash syntax before any image downloads."""
    name = sys.argv[1] if len(sys.argv) == 2 else "build-java.sh"
    if name not in ("build-java.sh", "build-validation.sh"):
        raise ValueError("Unknown trusted entry point")
    path = Path(__file__).resolve().with_name(name)
    raw = path.read_bytes()
    normalized = raw.replace(b"\r\n", b"\n")
    if b"\r" in normalized or not normalized.startswith(b"#!/bin/bash\n"):
        raise RuntimeError("Unexpected shell script encoding")
    if normalized != raw:
        path.write_bytes(normalized)
        print("Normalized Windows CRLF in " + name)
    subprocess.run(["/bin/bash", "-n", str(path)], check=True)
    print("PASS: Bash source LF and syntax")


if __name__ == "__main__":
    main()
