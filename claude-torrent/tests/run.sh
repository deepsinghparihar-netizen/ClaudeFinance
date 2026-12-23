#!/bin/bash
# Runs the tests with plain javac and java. No Android tools are needed.
#   ./run.sh         unit tests and the local integration tests
#   ./run.sh live    also the tests that need the internet (search sources, a real download)
set -e
cd "$(dirname "$0")/.."
OUT="${TMPDIR:-/tmp}/claude-torrent-tests"
rm -rf "$OUT" && mkdir -p "$OUT"
ENGINE=$(grep -L "^import android" src/org/claudetorrent/*.java || true)
javac -nowarn -d "$OUT" $ENGINE tests/*.java
java -cp "$OUT" UnitTests
java -cp "$OUT" IntegrationTest
java -cp "$OUT" NetTests
if [ "$1" = "live" ]; then java -cp "$OUT" LiveTest; java -cp "$OUT" PeerLiveTest; fi
