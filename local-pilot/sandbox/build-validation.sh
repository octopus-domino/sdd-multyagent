#!/bin/bash
# Public synthetic preparation. Runtime validation never uses the network.
set -euo pipefail
cd "$(dirname "$0")/../.."
if [ "$(id -u)" -eq 0 ]; then echo "Use dedicated rootless user"; exit 1; fi
podman image exists localhost/sdd-java-base:pilot || { echo "Existing Java base required"; exit 1; }
base=$(podman image inspect --format '{{.Id}}' localhost/sdd-java-base:pilot)
base="sha256:${base#sha256:}"
echo "Reusing Java base: $base"
if [ "${1:-}" = "--reuse-base" ]; then
    podman image exists localhost/sdd-validation-base:pilot || { echo "Existing validation base required"; exit 1; }
else
    podman build --layers --pull=never --http-proxy=false -f local-pilot/sandbox/Containerfile.validation-base --build-arg "BASE_IMAGE=$base" -t localhost/sdd-validation-base:pilot .
fi
validation_base=$(podman image inspect --format '{{.Id}}' localhost/sdd-validation-base:pilot)
validation_base="sha256:${validation_base#sha256:}"
# Preserve the admitted v1 tag and image. This is a separate candidate.
tag=localhost/sdd-artifact-validation:v2-candidate
podman build --network=none --pull=never -f platform/artifact-validation/Containerfile --build-arg "BASE_IMAGE=$validation_base" -t "$tag" .
image=$(podman image inspect --format '{{.Id}}' "$tag")
image="sha256:${image#sha256:}"
echo "Candidate Artifact Validation image: $image"
python3 local-pilot/sandbox/smoke-validation.py "$image"
printf 'SDD_ARTIFACT_VALIDATION_IMAGE_ID=%s\n' "$image"
