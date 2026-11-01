#!/usr/bin/env bash
set -e

# Project root directory
PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$PROJECT_DIR"

echo "======================================================================"
echo " ConMod Platform Startup Initializer"
echo "======================================================================"

# 1. Detect or Create Python Virtual Environment
VENV_ACTIVATED=0
if [ -n "$VIRTUAL_ENV" ]; then
    echo "✔ Active virtual environment detected: $VIRTUAL_ENV"
    VENV_ACTIVATED=1
elif [ -f "$PROJECT_DIR/venv/bin/activate" ]; then
    echo "✔ Found local virtual environment in ./venv"
    source "$PROJECT_DIR/venv/bin/activate"
    VENV_ACTIVATED=1
elif [ -f "$PROJECT_DIR/.venv/bin/activate" ]; then
    echo "✔ Found local virtual environment in ./.venv"
    source "$PROJECT_DIR/.venv/bin/activate"
    VENV_ACTIVATED=1
elif [ -f "$PROJECT_DIR/env/bin/activate" ]; then
    echo "✔ Found local virtual environment in ./env"
    source "$PROJECT_DIR/env/bin/activate"
    VENV_ACTIVATED=1
elif [ -n "$HOME" ] && [ -f "$HOME/venv/bin/activate" ]; then
    echo "✔ Found user virtual environment in $HOME/venv"
    source "$HOME/venv/bin/activate"
    VENV_ACTIVATED=1
fi

if [ "$VENV_ACTIVATED" -eq 0 ]; then
    echo "ℹ No existing virtual environment found. Creating ./venv ..."
    if command -v python3 >/dev/null 2>&1; then
        python3 -m venv "$PROJECT_DIR/venv"
    elif command -v python >/dev/null 2>&1; then
        python -m venv "$PROJECT_DIR/venv"
    else
        echo "❌ Python is not installed or not in PATH. Please install Python 3.10 or 3.11."
        exit 1
    fi
    source "$PROJECT_DIR/venv/bin/activate"
    echo "✔ Virtual environment created and activated."
fi

# Determine python command
PYTHON_CMD="python"
if ! command -v python >/dev/null 2>&1 && command -v python3 >/dev/null 2>&1; then
    PYTHON_CMD="python3"
fi

# 2. Check if Python ML dependencies are installed (Avoids re-downloading)
echo "[1/3] Checking Python ML dependencies..."
if $PYTHON_CMD -c "import fastapi, uvicorn, torch, transformers, pydantic, PIL" >/dev/null 2>&1; then
    echo "✔ All core dependencies are already installed. Skipping download."
else
    echo "⚠ Missing dependencies detected. Installing requirements from requirements.txt..."
    $PYTHON_CMD -m pip install --upgrade pip
    $PYTHON_CMD -m pip install -r "$PROJECT_DIR/requirements.txt"
    echo "✔ Dependencies installed successfully."
fi

# 3. Check Java Development Kit
echo "[2/3] Checking Java runtime environment..."
if ! command -v java >/dev/null 2>&1 || ! command -v javac >/dev/null 2>&1; then
    echo "❌ Java JDK is not installed or not in PATH. Please install Java 17+ (JDK 21/24 recommended)."
    exit 1
fi
echo "✔ Java compiler and runtime verified."

# 4. Clean exit handler to terminate both servers on Ctrl+C or script exit
cleanup() {
    echo ""
    echo "Shutting down ConMod system services..."
    kill 0 2>/dev/null || true
}
trap cleanup SIGINT SIGTERM EXIT

# 5. Launch Python ML Inference Server in background (Port 8000)
echo "[3/3] Launching servers..."
echo "  -> Starting Python ML Inference API on port 8000..."
uvicorn app.main:app --app-dir "$PROJECT_DIR/model" --host 127.0.0.1 --port 8000 &

# Brief pause to allow uvicorn to bind port
sleep 2

# Print clean, friendly access banner
echo ""
echo "======================================================================"
echo "       ConMod Content Moderation Platform is Live!                   "
echo "======================================================================"
echo "   Chat Application         : http://localhost:8080/"
echo "   Login / Account Portal   : http://localhost:8080/login.html"
echo "   Staff Moderation Portal  : http://localhost:8080/staff.html"
echo "   FastAPI Swagger Docs     : http://127.0.0.1:8000/docs"
echo "   FastAPI ReDoc Docs       : http://127.0.0.1:8000/redoc"
echo "----------------------------------------------------------------------"
echo "   Pre-Seeded Demo Accounts:"
echo "     - Users       : alice  /  bob      (Password: UserPass123!)"
echo "     - Moderators  : mod_alex / mod_sam (Password: StaffPass123!)"
echo "     - Admin       : admin              (Password: AdminPass123!)"
echo "======================================================================"
echo ""

# 6. Launch Java Chat Platform in foreground (Port 8080)
exec "$PROJECT_DIR/chat_app/run.sh" 8080
