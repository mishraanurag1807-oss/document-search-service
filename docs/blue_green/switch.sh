#!/usr/bin/env bash
# Cuts live traffic over to the given color by swapping nginx's upstream
# config and reloading (`nginx -s reload` drains existing connections and
# spins up new workers with the new config — no dropped connections, no
# process restart). The color NOT selected keeps running untouched, so
# rollback is just running this script again with the other color.
set -euo pipefail

TARGET="${1:?usage: switch.sh <blue|green>}"
if [[ "$TARGET" != "blue" && "$TARGET" != "green" ]]; then
    echo "error: target must be 'blue' or 'green', got '$TARGET'" >&2
    exit 1
fi

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BASE_URL="${BASE_URL:-http://localhost:8090}"

echo "=== Health-gating $TARGET before cutover ==="
# Both containers expose 8080 internally; hit them via their published host
# ports (see docker-compose.bluegreen.yml) rather than guessing internal DNS.
HOST_PORT="8080"
[[ "$TARGET" == "green" ]] && HOST_PORT="8082"

if ! curl -sf "http://localhost:${HOST_PORT}/health" | grep -q '"status":"UP"'; then
    echo "refusing to cut over: $TARGET is not healthy" >&2
    exit 1
fi

echo "=== Cutting traffic over to $TARGET ==="
# Write-then-rename instead of a direct cp: active.conf is bind-mounted into
# the nginx container, and rename() is atomic at the filesystem level while
# an in-place copy is not — nginx reloading mid-write (observed once in
# testing, over the macOS/colima virtualized bind mount specifically) can
# read a torn file and fail with "pread() returned only N bytes instead of
# M". Renaming a fully-written temp file into place means nginx only ever
# sees the complete old file or the complete new one, never a partial write.
cp "$DIR/upstream-$TARGET.conf" "$DIR/active.conf.tmp"
mv "$DIR/active.conf.tmp" "$DIR/active.conf"
docker exec bluegreen-nginx nginx -s reload

sleep 1
echo "=== Now serving from: $(curl -s "$BASE_URL/version" | python3 -c 'import json,sys; print(json.load(sys.stdin)["version"])') ==="
