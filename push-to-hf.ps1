# ==============================================================================
# Helper Script: Deploy ConMod ML Model to Hugging Face Spaces (100% Free)
# ==============================================================================
param (
    [Parameter(Mandatory=$true, HelpMessage="Your Hugging Face username (e.g. prudve)")]
    [string]$HfUsername,

    [Parameter(Mandatory=$false, HelpMessage="Your Hugging Face Space name (default: conmod-model)")]
    [string]$SpaceName = "conmod-model"
)

$ErrorActionPreference = "Stop"
$ProjectDir = $PSScriptRoot
Set-Location $ProjectDir

Write-Host "======================================================================" -ForegroundColor Cyan
Write-Host " Deploying ConMod Model to Hugging Face Spaces" -ForegroundColor Cyan
Write-Host "======================================================================" -ForegroundColor Cyan

# 1. Check Git LFS
Write-Host "[1/5] Verifying Git LFS..." -ForegroundColor Yellow
& git lfs install | Out-Null
Write-Host "[OK] Git LFS initialized." -ForegroundColor Green

# 2. Prepare temporary directory
$TempDir = "$env:TEMP\hf_space_$SpaceName"
if (Test-Path $TempDir) {
    Remove-Item -Recurse -Force $TempDir
}
New-Item -ItemType Directory -Path $TempDir | Out-Null

$RepoUrl = "https://huggingface.co/spaces/$HfUsername/$SpaceName"
Write-Host "[2/5] Cloning empty Hugging Face Space repository: $RepoUrl ..." -ForegroundColor Yellow
& git clone $RepoUrl $TempDir

# 3. Copy files to Space repository
Write-Host "[3/5] Bundling model weights, app.py, and dependencies..." -ForegroundColor Yellow
Copy-Item "$ProjectDir\app.py" "$TempDir\app.py"
Copy-Item "$ProjectDir\requirements-hf.txt" "$TempDir\requirements.txt"
Copy-Item -Recurse "$ProjectDir\model" "$TempDir\model"

# Configure Git LFS in the Space repo
Set-Location $TempDir
& git lfs track "*.safetensors"
& git lfs track "*.pt"
& git lfs track "*.bin"

# 4. Commit files
Write-Host "[4/5] Committing model and code to Git LFS..." -ForegroundColor Yellow
& git add .gitattributes
& git add app.py requirements.txt model/
& git commit -m "Deploy ConMod Neural Inference Model to Hugging Face Spaces (Gradio SDK)"

# 5. Push to Hugging Face
Write-Host "[5/5] Pushing to Hugging Face Spaces (this will upload model.safetensors via Git LFS)..." -ForegroundColor Yellow
Write-Host "NOTE: When prompted for password, enter your Hugging Face Access Token (hf_...)" -ForegroundColor Cyan
& git push origin main

Set-Location $ProjectDir
Remove-Item -Recurse -Force $TempDir

Write-Host ""
Write-Host "======================================================================" -ForegroundColor Green
Write-Host " SUCCESS! Deployment initiated on Hugging Face Spaces!" -ForegroundColor Green
Write-Host "======================================================================" -ForegroundColor Green
Write-Host " Space Dashboard : https://huggingface.co/spaces/$HfUsername/$SpaceName" -ForegroundColor Cyan
Write-Host " Live Model URL  : https://$($HfUsername.ToLower())-$SpaceName.hf.space" -ForegroundColor Cyan
Write-Host " FastAPI Docs    : https://$($HfUsername.ToLower())-$SpaceName.hf.space/docs" -ForegroundColor Cyan
Write-Host "======================================================================" -ForegroundColor Green

