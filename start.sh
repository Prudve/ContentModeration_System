#!/usr/bin/env bash
set -e

# Project root
PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$PROJECT_DIR"

# 1. Activate Virtual Environment
if [ -f "$PROJECT_DIR/venv/bin/activate" ]; then
    source "$PROJECT_DIR/venv/bin/activate"
elif [ -f "$HOME/venv/bin/activate" ]; then
    source "$HOME/venv/bin/activate"
fi

echo "======================================================================"
echo " Starting ConMod System Services"
echo "   - Model API & Dashboard : http://127.0.0.1:8000"
echo "   - Java Chat Platform    : http://localhost:8080"
echo "======================================================================"

# Ensure child processes terminate on Ctrl+C or script exit
cleanup() {
    echo ""
    echo "Shutting down servers..."
    kill 0 2>/dev/null || true
}
trap cleanup SIGINT SIGTERM EXIT

# 2. Launch FastAPI Model Pipeline Server in background (Port 8000)
echo "[1/2] Starting Python Moderation API (port 8000)..."
uvicorn app.main:app --app-dir model --host 127.0.0.1 --port 8000 --reload &
MODEL_PID=$!

# Wait briefly for uvicorn to bind
sleep 2

# 3. Launch Java Chat Platform in foreground (Port 8080)
echo "[2/2] Starting Java Chat Platform (port 8080)..."
./chat_app/run.sh 8080
