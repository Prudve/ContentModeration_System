@echo off
TITLE ConMod Online Server (Laptop Host)
cd /d "%~dp0"
powershell -ExecutionPolicy Bypass -File "%~dp0start-online.ps1"
pause
