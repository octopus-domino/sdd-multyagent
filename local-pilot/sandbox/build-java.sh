#!/bin/bash
# Public synthetic preparation only. Runtime jobs always use --network=none.
set -euo pipefail
cd "$(dirname "$0")/../.."
if [ "$(id -u)" -eq 0 ]; then echo "Use the dedicated rootless user"; exit 1; fi
python3 - <<'PY'
import json, subprocess
host = json.loads(subprocess.check_output(["podman","info","--format","json"]))["host"]
security = host["security"]
if not security.get("rootless") or not security.get("seccompEnabled") or host.get("cgroupVersion") != "v2" or not {"cpu","memory","pids"}.issubset(host.get("cgroupControllers", [])):
    raise SystemExit("Required rootless/seccomp/cgroup checks failed")
print("PASS: host prerequisites")
PY
case "${1:-}" in
  --reuse-base)
    # Reuse the previously built local base; never fetch or change dependencies in this mode.
    podman image exists localhost/sdd-java-base:pilot || { echo "Existing Java base required"; exit 1; }
    echo "Reusing existing local Java/Maven base; no downloads"
    ;;
  "")
    tag=docker.io/library/maven:3-eclipse-temurin-21-noble
    podman pull "$tag"
    base=$(podman image inspect --format '{{.Id}}' "$tag")
    base="sha256:${base#sha256:}"
    echo "Public base image: $base"
    podman build --pull=never --http-proxy=false -f local-pilot/sandbox/Containerfile.java-base --build-arg "BASE_IMAGE=$base" -t localhost/sdd-java-base:pilot .
    ;;
  *) echo "Unsupported build option"; exit 2 ;;
esac
java_base=$(podman image inspect --format '{{.Id}}' localhost/sdd-java-base:pilot)
java_base="sha256:${java_base#sha256:}"
podman build --network=none --pull=never -f platform/execution/Containerfile --build-arg "BASE_IMAGE=$java_base" -t localhost/sdd-sandbox-java:pilot platform/execution
image=$(podman image inspect --format '{{.Id}}' localhost/sdd-sandbox-java:pilot)
image="sha256:${image#sha256:}"
echo "Candidate Sandbox image: $image"
python3 local-pilot/sandbox/smoke-java.py "$image"
printf 'SDD_SANDBOX_IMAGE_ID=%s\n' "$image"
