@echo off
setlocal enabledelayedexpansion
TITLE ConMod Content Moderation Platform

cd /d "%~dp0"

echo ======================================================================
echo  ConMod Platform Windows Startup Initializer
echo ======================================================================

:: 1. Detect or Create Virtual Environment
set VENV_FOUND=0
if defined VIRTUAL_ENV (
    echo [OK] Active virtual environment detected: %VIRTUAL_ENV%
    set VENV_FOUND=1
) else if exist "venv\Scripts\activate.bat" (
    echo [OK] Found local virtual environment in .\venv
    call "venv\Scripts\activate.bat"
    set VENV_FOUND=1
) else if exist ".venv\Scripts\activate.bat" (
    echo [OK] Found local virtual environment in .\.venv
    call ".venv\Scripts\activate.bat"
    set VENV_FOUND=1
) else if exist "env\Scripts\activate.bat" (
    echo [OK] Found local virtual environment in .\env
    call "env\Scripts\activate.bat"
    set VENV_FOUND=1
)

if "%VENV_FOUND%"=="0" (
    echo [INFO] No local virtual environment found. Creating .\venv ...
    where python >nul 2>&1
    if %errorlevel% equ 0 (
        python -m venv venv
    ) else (
        where py >nul 2>&1
        if %errorlevel% equ 0 (
            py -m venv venv
        ) else (
            echo [ERROR] Python is not installed or not in PATH. Please install Python 3.10 or 3.11.
            pause
            exit /b 1
        )
    )
    call "venv\Scripts\activate.bat"
    echo [OK] Virtual environment created and activated.
)

:: 2. Check if dependencies are already installed (avoids re-downloading)
echo [1/3] Checking Python ML dependencies...
python -c "import fastapi, uvicorn, torch, transformers, pydantic, PIL" >nul 2>&1
if %errorlevel% equ 0 (
    echo [OK] All core dependencies are already installed. Skipping download.
) else (
    echo [NOTICE] Missing dependencies detected. Installing from requirements.txt...
    python -m pip install --upgrade pip
    python -m pip install -r requirements.txt
    if %errorlevel% neq 0 (
        echo [ERROR] Failed to install dependencies. Please check network connection.
        pause
        exit /b 1
    )
    echo [OK] Dependencies installed successfully.
)

:: 3. Check Java Development Kit (JDK)
echo [2/3] Checking Java runtime environment...
where javac >nul 2>&1
if %errorlevel% neq 0 (
    echo [ERROR] 'javac' (Java compiler) was not found in your PATH.
    echo Please install Java 17+ (JDK 21 or 24 recommended) and add the bin folder to PATH.
    pause
    exit /b 1
)
where java >nul 2>&1
if %errorlevel% neq 0 (
    echo [ERROR] 'java' runtime was not found in your PATH.
    pause
    exit /b 1
)
echo [OK] Java compiler and runtime verified.

:: 4. Prepare directories and compile Java platform
if not exist "chat_app\bin" mkdir "chat_app\bin"
if not exist "chat_app\uploads" mkdir "chat_app\uploads"
if not exist "chat_app\data" mkdir "chat_app\data"

echo Compiling Java platform classes...
dir /s /B chat_app\src\*.java > sources_tmp.txt
javac -encoding UTF-8 -d "chat_app\bin" @sources_tmp.txt
del sources_tmp.txt
if %errorlevel% neq 0 (
    echo [ERROR] Java compilation failed.
    pause
    exit /b 1
)

:: 5. Launch Python FastAPI Server in background
echo [3/3] Launching servers...
echo   -^> Starting Python ML Inference API on port 8000...
start "ConMod Python ML Server" /B python -m uvicorn app.main:app --app-dir model --host 127.0.0.1 --port 8000

:: Pause briefly for Python server to initialize
timeout /t 2 /nobreak >nul

:: 6. Display Service Access Links
echo.
echo ======================================================================
echo        ConMod Content Moderation Platform is Live!
echo ======================================================================
echo    Chat Application         : http://localhost:8080/
echo    Login / Account Portal   : http://localhost:8080/login.html
echo    Staff Moderation Portal  : http://localhost:8080/staff.html
echo    FastAPI Swagger Docs     : http://127.0.0.1:8000/docs
echo    FastAPI ReDoc Docs       : http://127.0.0.1:8000/redoc
echo ----------------------------------------------------------------------
echo    Pre-Seeded Demo Accounts:
echo      - Users       : alice  /  bob      (Password: UserPass123!)
echo      - Moderators  : mod_alex / mod_sam (Password: StaffPass123!)
echo      - Admin       : admin              (Password: AdminPass123!)
echo ======================================================================
echo.
echo Press Ctrl+C in this terminal window to stop the Java server.
echo.

:: 7. Launch Java Server in foreground
java -Dfile.encoding=UTF-8 -cp "chat_app\bin" com.conmod.chat.Main 8080
