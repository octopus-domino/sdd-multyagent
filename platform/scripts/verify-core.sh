#!/bin/sh
# Проверки, не требующие Maven, базы данных, GPU или интернета.
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
cd "$ROOT"
javac --release 21 -encoding UTF-8 -d "$TMP" \
  platform/common/src/main/java/org/sdd/common/LocalEndpoint.java \
  platform/knowledge-service/src/main/java/org/sdd/knowledge/Chunker.java \
  platform/knowledge-service/src/main/java/org/sdd/knowledge/RankFusion.java \
  platform/scripts/CoreChecks.java
java -cp "$TMP" CoreChecks
