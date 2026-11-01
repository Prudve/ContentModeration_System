#!/usr/bin/env bash
set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

PORT="${1:-8080}"
AUTH_MODE="${2:-}"

AUTH_FLAG="-Dconmod.auth=on"
if [ "$AUTH_MODE" = "legacy" ]; then
    AUTH_FLAG="-Dconmod.auth=off"
fi

mkdir -p "$SCRIPT_DIR/bin" "$SCRIPT_DIR/uploads" "$SCRIPT_DIR/data"

echo "======================================================================"
echo " Starting ConMod Chat Platform (Java OOP Messaging Server)"
echo "======================================================================"
echo "[1/2] Compiling Java classes..."

javac -encoding UTF-8 -d "$SCRIPT_DIR/bin" $(find "$SCRIPT_DIR/src" -name "*.java")

echo "[2/2] Launching Java Chat Server on http://localhost:$PORT ..."
echo "Sign-in portal: http://localhost:$PORT/login.html"

exec java -Dfile.encoding=UTF-8 $AUTH_FLAG -cp "$SCRIPT_DIR/bin" com.conmod.chat.Main "$PORT"
