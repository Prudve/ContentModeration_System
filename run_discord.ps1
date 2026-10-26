# ConMod Discord Platform Launcher (PowerShell)
Write-Host "======================================================================" -ForegroundColor Cyan
Write-Host " Starting ConMod Discord Platform (Java OOP Messaging Server) " -ForegroundColor Cyan
Write-Host "======================================================================" -ForegroundColor Cyan

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $scriptDir

# Ensure directories exist
if (-not (Test-Path "discord_platform\bin")) { New-Item -ItemType Directory -Path "discord_platform\bin" | Out-Null }
if (-not (Test-Path "discord_platform\uploads")) { New-Item -ItemType Directory -Path "discord_platform\uploads" | Out-Null }

Write-Host "[1/2] Compiling Java classes with UTF-8 encoding..." -ForegroundColor Yellow
$javaFiles = Get-ChildItem -Recurse -Path "discord_platform\src\*.java" | ForEach-Object { $_.FullName }
javac -encoding UTF-8 -d "discord_platform\bin" $javaFiles

if ($LASTEXITCODE -ne 0) {
    Write-Host "[ERROR] Compilation failed. Please check javac installation." -ForegroundColor Red
    exit $LASTEXITCODE
}

Write-Host "[2/2] Launching Java Discord Messaging Platform on http://localhost:8080 ..." -ForegroundColor Green
java -Dfile.encoding=UTF-8 -cp "discord_platform\bin" com.conmod.discord.Main 8080
