# ======================================================================
# ConMod Platform - 1-Click Online Startup (Laptop Server + Cloudflare Tunnel)
# 100% Free - Zero Credit Cards - Zero API Key Exposure
# ======================================================================
$ErrorActionPreference = "Stop"

$ProjectDir = $PSScriptRoot
Set-Location $ProjectDir

# Clean up any lingering tools/tunnel.log
if (Test-Path "$ProjectDir\tools\tunnel.log") {
    Remove-Item -Force "$ProjectDir\tools\tunnel.log" -ErrorAction SilentlyContinue
}

# 1. Load .env variables if present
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
Write-Host " ConMod 1-Click Online Hosting (Laptop Server + Public HTTPS Tunnel)" -ForegroundColor Cyan
Write-Host "======================================================================" -ForegroundColor Cyan

# 2. Virtual Environment Detection & Activation
$VenvActivated = $false
if ($env:VIRTUAL_ENV) {
    Write-Host "[OK] Active virtual environment: $env:VIRTUAL_ENV" -ForegroundColor Green
    $VenvActivated = $true
} elseif (Test-Path "$ProjectDir\venv\Scripts\Activate.ps1") {
    Write-Host "[OK] Activating .\venv virtual environment..." -ForegroundColor Green
    & "$ProjectDir\venv\Scripts\Activate.ps1"
    $VenvActivated = $true
} elseif (Test-Path "$ProjectDir\.venv\Scripts\Activate.ps1") {
    Write-Host "[OK] Activating .\.venv virtual environment..." -ForegroundColor Green
    & "$ProjectDir\.venv\Scripts\Activate.ps1"
    $VenvActivated = $true
}

if (-not $VenvActivated) {
    Write-Host "[INFO] Creating virtual environment .\venv..." -ForegroundColor Yellow
    $pyCmd = if (Get-Command python -ErrorAction SilentlyContinue) { "python" } elseif (Get-Command py -ErrorAction SilentlyContinue) { "py" } else { $null }
    if (-not $pyCmd) {
        Write-Error "Python is not installed or not in PATH."
    }
    & $pyCmd -m venv "$ProjectDir\venv"
    & "$ProjectDir\venv\Scripts\Activate.ps1"
}

# 3. Verify Python Dependencies
Write-Host "[1/4] Checking Python ML dependencies..." -ForegroundColor Yellow
$checkDep = python -c "import fastapi, uvicorn, torch, transformers, pydantic, PIL" 2>$null
if ($LASTEXITCODE -eq 0) {
    Write-Host "[OK] Python dependencies verified." -ForegroundColor Green
} else {
    Write-Host "[NOTICE] Installing dependencies from requirements.txt..." -ForegroundColor Yellow
    python -m pip install -r "$ProjectDir\requirements.txt"
}

# 4. Check Java JDK & Compile
Write-Host "[2/4] Verifying Java JDK runtime..." -ForegroundColor Yellow
if (-not (Get-Command javac -ErrorAction SilentlyContinue) -or -not (Get-Command java -ErrorAction SilentlyContinue)) {
    Write-Error "Java JDK (javac and java) is not found in PATH."
}
New-Item -ItemType Directory -Force -Path "$ProjectDir\chat_app\bin" | Out-Null
New-Item -ItemType Directory -Force -Path "$ProjectDir\chat_app\uploads" | Out-Null
New-Item -ItemType Directory -Force -Path "$ProjectDir\chat_app\data" | Out-Null
New-Item -ItemType Directory -Force -Path "$ProjectDir\tools" | Out-Null

Write-Host "Compiling Java platform classes..." -ForegroundColor Yellow
$javaSources = Get-ChildItem -Path "$ProjectDir\chat_app\src" -Filter *.java -Recurse | ForEach-Object { $_.FullName }
$sourceListFile = "$ProjectDir\sources_tmp.txt"
$javaSources | Out-File -FilePath $sourceListFile -Encoding ascii
javac -encoding UTF-8 -d "$ProjectDir\chat_app\bin" "@$sourceListFile"
Remove-Item -Force $sourceListFile
Write-Host "[OK] Java compilation complete." -ForegroundColor Green

# 5. Check Cloudflare Tunnel Executable
Write-Host "[3/4] Preparing Cloudflare Tunnel binary..." -ForegroundColor Yellow
$cfBinary = "$ProjectDir\tools\cloudflared.exe"
if (-not (Test-Path $cfBinary)) {
    if (Test-Path "$env:TEMP\cloudflared.exe") {
        Copy-Item "$env:TEMP\cloudflared.exe" $cfBinary -Force
    } else {
        Write-Host "Downloading cloudflared.exe (one-time setup)..." -ForegroundColor Yellow
        Invoke-WebRequest -Uri "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-windows-amd64.exe" -OutFile $cfBinary
    }
}
Write-Host "[OK] Cloudflare Tunnel binary ready." -ForegroundColor Green

# 6. Launch Services
Write-Host "[4/4] Starting services..." -ForegroundColor Yellow

# Kill any existing processes on 8000 or 8080
$occupied8000 = Get-NetTCPConnection -LocalPort 8000 -ErrorAction SilentlyContinue
if ($occupied8000) { Stop-Process -Id $occupied8000.OwningProcess -Force -ErrorAction SilentlyContinue }
$occupied8080 = Get-NetTCPConnection -LocalPort 8080 -ErrorAction SilentlyContinue
if ($occupied8080) { Stop-Process -Id $occupied8080.OwningProcess -Force -ErrorAction SilentlyContinue }

Write-Host "  -> Launching Python RoBERTa FastAPI on port 8000..." -ForegroundColor Cyan
$pyProc = Start-Process python -ArgumentList "-m uvicorn app.main:app --app-dir model --host 127.0.0.1 --port 8000" -PassThru -NoNewWindow

# Wait for Python FastAPI to be responsive
Write-Host "     Waiting for Python ML model to load..." -ForegroundColor Gray
$pyReady = $false
for ($i = 0; $i -lt 30; $i++) {
    Start-Sleep -Seconds 1
    try {
        $res = Invoke-RestMethod -Uri "http://127.0.0.1:8000/health" -TimeoutSec 2 -ErrorAction Stop
        if ($res.status -eq "ok") {
            $pyReady = $true
            break
        }
    } catch { }
}
if ($pyReady) {
    Write-Host "     [OK] Python ML Inference API is ready." -ForegroundColor Green
} else {
    Write-Host "     [INFO] Python server starting (will be fully warm shortly)." -ForegroundColor Yellow
}

Write-Host "  -> Launching Java Chat Platform on port 8080..." -ForegroundColor Cyan
$javaProc = Start-Process java -ArgumentList '"-Dfile.encoding=UTF-8"', "-cp", "`"$ProjectDir\chat_app\bin`"", "com.conmod.chat.Main", "8080" -PassThru -NoNewWindow

# Wait for Java server to be responsive
$javaReady = $false
for ($i = 0; $i -lt 15; $i++) {
    Start-Sleep -Seconds 1
    try {
        $jRes = Invoke-WebRequest -Uri "http://127.0.0.1:8080/login.html" -UseBasicParsing -TimeoutSec 2 -ErrorAction Stop
        if ($jRes.StatusCode -eq 200) {
            $javaReady = $true
            break
        }
    } catch { }
}
if ($javaReady) {
    Write-Host "     [OK] Java Chat Platform is ready." -ForegroundColor Green
}

Write-Host "  -> Launching Cloudflare Tunnel to expose port 8080 to the public..." -ForegroundColor Cyan
$tunnelLog = "$ProjectDir\tools\tunnel.log"
$cfProc = Start-Process -FilePath $cfBinary -ArgumentList "tunnel --protocol http2 --url http://127.0.0.1:8080" -RedirectStandardError $tunnelLog -PassThru

# Wait up to 30 seconds to parse the assigned public HTTPS URL
$publicUrl = $null
for ($i = 0; $i -lt 30; $i++) {
    Start-Sleep -Seconds 1
    if (Test-Path $tunnelLog) {
        $content = Get-Content $tunnelLog -Raw -ErrorAction SilentlyContinue
        if ($content -and ($content -match 'https://[a-zA-Z0-9-]+\.trycloudflare\.com')) {
            $publicUrl = $matches[0]
            break
        }
    }
}

Write-Host ""
Write-Host "======================================================================" -ForegroundColor Green
Write-Host "          CONMOD CONTENT MODERATION PLATFORM IS ONLINE!               " -ForegroundColor Green
Write-Host "======================================================================" -ForegroundColor Green

if ($publicUrl) {
    Write-Host "  >>> PUBLIC INTERNET ACCESS (Share this URL with anyone) <<<" -ForegroundColor Yellow
    Write-Host "  Public Chat Portal       : $publicUrl/login.html" -ForegroundColor Green
    Write-Host "  Public Staff Portal      : $publicUrl/staff.html" -ForegroundColor Green
    Write-Host "----------------------------------------------------------------------" -ForegroundColor DarkGray
} else {
    Write-Host "  [Notice] Tunnel URL is still initializing. Check tools\tunnel.log" -ForegroundColor Yellow
}

Write-Host "  Localhost URLs (On this laptop):" -ForegroundColor Cyan
Write-Host "  Local Chat Application   : http://localhost:8080/login.html" -ForegroundColor Cyan
Write-Host "  Local Staff Portal       : http://localhost:8080/staff.html" -ForegroundColor Cyan
Write-Host "  FastAPI Model Docs       : http://127.0.0.1:8000/docs" -ForegroundColor Cyan
Write-Host "----------------------------------------------------------------------" -ForegroundColor DarkGray
Write-Host "  Pre-Seeded Demo Accounts (Login via Email or Username):" -ForegroundColor White
Write-Host "    - Users        : alice@conmod.com / Alice#2026   (or bob@conmod.com / Bob#2026x)" -ForegroundColor Gray
Write-Host "    - Moderators   : mod_alex@conmod.com / Mod#2026x (or mod_sam@conmod.com / Mod#2026y)" -ForegroundColor Gray
Write-Host "    - Admin        : admin@conmod.com / Admin#2026" -ForegroundColor Gray
Write-Host "    - Registration : Click 'Create Account' on login page with your email!" -ForegroundColor Gray
Write-Host "======================================================================" -ForegroundColor Green
Write-Host "Server is running! Press Ctrl+C to stop all services.`n" -ForegroundColor Yellow

# Keep the script active and monitor running processes until user cancels
try {
    while ($true) {
        if ($pyProc.HasExited) {
            Write-Warning "Python ML process exited unexpectedly."
            break
        }
        if ($javaProc.HasExited) {
            Write-Warning "Java process exited unexpectedly."
            break
        }
        Start-Sleep -Seconds 2
    }
} finally {
    Write-Host "`nShutting down all services..." -ForegroundColor Yellow
    if ($cfProc -and -not $cfProc.HasExited) {
        Write-Host "Stopping Cloudflare Tunnel (PID $($cfProc.Id))..." -ForegroundColor Gray
        Stop-Process -Id $cfProc.Id -Force -ErrorAction SilentlyContinue
    }
    if ($javaProc -and -not $javaProc.HasExited) {
        Write-Host "Stopping Java Chat Platform (PID $($javaProc.Id))..." -ForegroundColor Gray
        Stop-Process -Id $javaProc.Id -Force -ErrorAction SilentlyContinue
    }
    if ($pyProc -and -not $pyProc.HasExited) {
        Write-Host "Stopping Python ML API (PID $($pyProc.Id))..." -ForegroundColor Gray
        Stop-Process -Id $pyProc.Id -Force -ErrorAction SilentlyContinue
    }
    Write-Host "All services stopped cleanly." -ForegroundColor Green
}
