#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo_root"

cat <<'EOF'
UltraViolet deterministic regression suite
==========================================

This runner compiles the simulator and standalone regression harness into a
temporary build directory. Static tests avoid threaded replay; live consistency
tests use small fixtures and assert invariants, not scheduling order.

What is tested:
- config include/override parsing and seeded profile selection;
- seeded distribution generation with explicit Random instances;
- canonical snapshots of a fixed imported topology;
- pathfinding on a fixed graph for BFS, SHORTEST_HOP, MINI_DIJKSTRA, and LND;
- save/load structural round trips from a frozen imported topology;
- network report generation from frozen imported topology state;
- shared pause/resume, native sampling/accounting, retry/expiry resolution, late fulfillment and host-stall rejection;
- terminal and DSE execution, queued work, persistence and batch ownership;
- optional research adapter contracts.

What is intentionally not tested here:
- byte-for-byte bootstrap logs;
- threaded P2P/gossip scheduling order;
- byte-identical parallel invoice-routing outcomes.

EOF

build_dir="$(mktemp -d "${TMPDIR:-/tmp}/uv-determinism-build.XXXXXX")"
trap 'rm -rf "$build_dir"' EXIT
echo "Build directory: $build_dir"

# Catch optional experiment dependencies leaking into the normal application build.
find src -name '*.java' | sort > "$build_dir/core-sources.txt"
javac --release "${JAVA_RELEASE:-24}" -d "$build_dir/core" @"$build_dir/core-sources.txt"

sources_file="$build_dir/sources.txt"
find src tests tools/experiments/java -name '*.java' | sort > "$sources_file"
source_count="$(wc -l < "$sources_file" | tr -d ' ')"

echo "Compiling $source_count Java source files..."
javac --release "${JAVA_RELEASE:-24}" -d "$build_dir" @"$sources_file"

echo "Running tests.DeterminismRegressionTest..."
echo
java -cp "$build_dir" tests.DeterminismRegressionTest
