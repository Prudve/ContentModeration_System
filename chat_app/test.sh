#!/usr/bin/env bash
set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

echo "======================================================================"
echo " Running ConMod Chat Platform Unit & Integration Tests"
echo "======================================================================"

rm -rf "$SCRIPT_DIR/test-bin"
mkdir -p "$SCRIPT_DIR/test-bin"

echo "[1/2] Compiling test suite and platform classes..."
javac -encoding UTF-8 -d "$SCRIPT_DIR/test-bin" $(find "$SCRIPT_DIR/src" "$SCRIPT_DIR/test" -name "*.java")

echo "[2/3] Running ChatPlatformTest..."
java -cp "$SCRIPT_DIR/test-bin" com.conmod.chat.messaging.ChatPlatformTest

echo ""
echo "[3/3] Running ModerationGatewayTest (OOP Gateway & Rule Chain)..."
java -cp "$SCRIPT_DIR/test-bin" com.conmod.chat.moderation.ModerationGatewayTest

