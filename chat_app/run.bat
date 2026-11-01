@echo off
setlocal enabledelayedexpansion

cd /d "%~dp0"
set PORT=%1
if "%PORT%"=="" set PORT=8080

if not exist "bin" mkdir "bin"
if not exist "uploads" mkdir "uploads"
if not exist "data" mkdir "data"

echo ======================================================================
echo  Starting ConMod Chat Platform (Java OOP Messaging Server)
echo ======================================================================
echo [1/2] Compiling Java classes...

dir /s /B src\*.java > sources_tmp.txt
javac -encoding UTF-8 -d "bin" @sources_tmp.txt
del sources_tmp.txt
if %errorlevel% neq 0 (
    echo [ERROR] Java compilation failed.
    pause
    exit /b 1
)

echo [2/2] Launching Java Chat Server on http://localhost:%PORT% ...
echo Sign-in portal: http://localhost:%PORT%/login.html

java -Dfile.encoding=UTF-8 -cp "bin" com.conmod.chat.Main %PORT%
