#!/bin/sh
# Компилирует только независимые от инфраструктуры классы.
set -eu
here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
src="$here/../orchestrator/src/main/java/org/sdd/orchestrator"
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
javac --release 21 -encoding UTF-8 -d "$out" "$src/Workflow.java" "$src/ApprovalPolicy.java" "$src/ApprovalGraph.java" "$src/ApprovalState.java" "$src/ApprovalTiming.java" "$here/ApprovalChecks.java" "$here/ApprovalTimingChecks.java"
java -cp "$out" ApprovalChecks
java -cp "$out" ApprovalTimingChecks
