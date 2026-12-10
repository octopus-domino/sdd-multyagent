"""Normalize the selected trusted Bash entry point after a Windows Git archive transfer."""
from pathlib import Path
import subprocess


def main():
    """Reject malformed text and check Bash syntax before any image downloads."""
    path = Path(__file__).resolve().with_name("build-java.sh")
    raw = path.read_bytes()
    normalized = raw.replace(b"\r\n", b"\n")
    if b"\r" in normalized or not normalized.startswith(b"#!/bin/bash\n"):
        raise RuntimeError("Unexpected shell script encoding")
    if normalized != raw:
        path.write_bytes(normalized)
        print("Normalized Windows CRLF in build-java.sh")
    subprocess.run(["/bin/bash", "-n", str(path)], check=True)
    print("PASS: Bash source LF and syntax")


if __name__ == "__main__":
    main()
