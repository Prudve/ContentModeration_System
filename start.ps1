# ConMod Platform Windows PowerShell Startup Initializer
$ErrorActionPreference = "Stop"

$ProjectDir = $PSScriptRoot
Set-Location $ProjectDir

# Load .env variables if present
if (Test-Path "$ProjectDir\.env") {
    Get-Content "$ProjectDir\.env" | ForEach-Object {
        $line = $_.Trim()
        if ($line -and -not $line.StartsWith("#") -and $line.Contains("=")) {
            $parts = $line.Split("=", 2)
            [Environment]::SetEnvironmentVariable($parts[0].Trim(), $parts[1].Trim(), "Process")
        }
    }
}

Write-Host "======================================================================" -ForegroundColor Cyan
Write-Host " ConMod Platform Windows PowerShell Startup" -ForegroundColor Cyan
Write-Host "======================================================================" -ForegroundColor Cyan

# 1. Detect or Create Virtual Environment
$VenvActivated = $false
if ($env:VIRTUAL_ENV) {
    Write-Host "[OK] Active virtual environment detected: $env:VIRTUAL_ENV" -ForegroundColor Green
    $VenvActivated = $true
} elseif (Test-Path "$ProjectDir\venv\Scripts\Activate.ps1") {
    Write-Host "[OK] Activating local virtual environment in .\venv" -ForegroundColor Green
    & "$ProjectDir\venv\Scripts\Activate.ps1"
    $VenvActivated = $true
} elseif (Test-Path "$ProjectDir\.venv\Scripts\Activate.ps1") {
    Write-Host "[OK] Activating local virtual environment in .\.venv" -ForegroundColor Green
    & "$ProjectDir\.venv\Scripts\Activate.ps1"
    $VenvActivated = $true
} elseif (Test-Path "$ProjectDir\env\Scripts\Activate.ps1") {
    Write-Host "[OK] Activating local virtual environment in .\env" -ForegroundColor Green
    & "$ProjectDir\env\Scripts\Activate.ps1"
    $VenvActivated = $true
}

if (-not $VenvActivated) {
    Write-Host "[INFO] No existing virtual environment found. Creating .\venv ..." -ForegroundColor Yellow
    $pyCmd = if (Get-Command python -ErrorAction SilentlyContinue) { "python" } elseif (Get-Command py -ErrorAction SilentlyContinue) { "py" } else { $null }
    if (-not $pyCmd) {
        Write-Error "Python is not installed or not in PATH. Please install Python 3.10 or 3.11."
    }
    & $pyCmd -m venv "$ProjectDir\venv"
    & "$ProjectDir\venv\Scripts\Activate.ps1"
    Write-Host "[OK] Virtual environment created and activated." -ForegroundColor Green
}

# 2. Check if Python ML dependencies are installed
Write-Host "[1/3] Checking Python ML dependencies..." -ForegroundColor Yellow
$checkDep = python -c "import fastapi, uvicorn, torch, transformers, pydantic, PIL" 2>$null
if ($LASTEXITCODE -eq 0) {
    Write-Host "[OK] All core dependencies are already installed. Skipping download." -ForegroundColor Green
} else {
    Write-Host "[NOTICE] Missing dependencies detected. Installing from requirements.txt..." -ForegroundColor Yellow
    python -m pip install --upgrade pip
    python -m pip install -r "$ProjectDir\requirements.txt"
    Write-Host "[OK] Dependencies installed successfully." -ForegroundColor Green
}

# 3. Check Java Development Kit (JDK)
Write-Host "[2/3] Checking Java runtime environment..." -ForegroundColor Yellow
if (-not (Get-Command javac -ErrorAction SilentlyContinue) -or -not (Get-Command java -ErrorAction SilentlyContinue)) {
    Write-Error "Java JDK is not found in PATH. Please install Java 17+ (JDK 21/24 recommended)."
}
Write-Host "[OK] Java compiler and runtime verified." -ForegroundColor Green

# 4. Prepare directories and compile Java platform
New-Item -ItemType Directory -Force -Path "$ProjectDir\chat_app\bin" | Out-Null
New-Item -ItemType Directory -Force -Path "$ProjectDir\chat_app\uploads" | Out-Null
New-Item -ItemType Directory -Force -Path "$ProjectDir\chat_app\data" | Out-Null

Write-Host "Compiling Java platform classes..." -ForegroundColor Yellow
$javaSources = Get-ChildItem -Path "$ProjectDir\chat_app\src" -Filter *.java -Recurse | ForEach-Object { $_.FullName }
$sourceListFile = "$ProjectDir\sources_tmp.txt"
$javaSources | Out-File -FilePath $sourceListFile -Encoding ascii
javac -encoding UTF-8 -d "$ProjectDir\chat_app\bin" "@$sourceListFile"
Remove-Item -Force $sourceListFile

# 5. Launch Python FastAPI Server in background
Write-Host "[3/3] Launching servers..." -ForegroundColor Yellow
Write-Host "  -> Starting Python ML Inference API on port 8000..." -ForegroundColor Cyan

$pyProc = Start-Process python -ArgumentList "-m uvicorn app.main:app --app-dir model --host 127.0.0.1 --port 8000" -PassThru -NoNewWindow
Start-Sleep -Seconds 2

# 6. Display Service Access Links
Write-Host ""
Write-Host "======================================================================" -ForegroundColor Green
Write-Host "       ConMod Content Moderation Platform is Live!                   " -ForegroundColor Green
Write-Host "======================================================================" -ForegroundColor Green
Write-Host "   Chat Application         : http://localhost:8080/" -ForegroundColor Cyan
Write-Host "   Login / Account Portal   : http://localhost:8080/login.html" -ForegroundColor Cyan
Write-Host "   Staff Moderation Portal  : http://localhost:8080/staff.html" -ForegroundColor Cyan
Write-Host "   FastAPI Swagger Docs     : http://127.0.0.1:8000/docs" -ForegroundColor Cyan
Write-Host "   FastAPI ReDoc Docs       : http://127.0.0.1:8000/redoc" -ForegroundColor Cyan
Write-Host "----------------------------------------------------------------------" -ForegroundColor DarkGray
Write-Host "   Pre-Seeded Demo Accounts (Login via Email or Username):" -ForegroundColor White
Write-Host "     - Users       : alice@conmod.com (or alice) / bob@conmod.com (or bob) (Pw: Alice#2026 / Bob#2026x)" -ForegroundColor Gray
Write-Host "     - Moderators  : mod_alex@conmod.com / mod_sam@conmod.com              (Pw: Mod#2026x / Mod#2026y)" -ForegroundColor Gray
Write-Host "     - Admin       : admin@conmod.com (or admin)                           (Pw: Admin#2026)" -ForegroundColor Gray
Write-Host "     - New Users   : Click 'Create Account' on login page with any email!" -ForegroundColor Gray
Write-Host "======================================================================" -ForegroundColor Green
Write-Host "Press Ctrl+C to stop both servers.`n" -ForegroundColor Yellow

try {
    # 7. Launch Java Server in foreground
    & java "-Dfile.encoding=UTF-8" -cp "$ProjectDir\chat_app\bin" com.conmod.chat.Main 8080
} finally {
    Write-Host "`nStopping background Python ML service (PID $($pyProc.Id))..." -ForegroundColor Yellow
    Stop-Process -Id $pyProc.Id -ErrorAction SilentlyContinue
}
