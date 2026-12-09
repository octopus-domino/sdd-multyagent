#!/bin/sh
# Проверка чистого автомата без внешних зависимостей.
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
cd "$ROOT"
javac --release 21 -encoding UTF-8 -d "$TMP" \
 platform/orchestrator/src/main/java/org/sdd/orchestrator/Workflow.java \
 platform/scripts/WorkflowChecks.java
java -cp "$TMP" WorkflowChecks
