@echo off
setlocal enabledelayedexpansion

cd /d "%~dp0"

echo ======================================================================
echo  Running ConMod Chat Platform Unit & Integration Tests (Windows)
echo ======================================================================

if exist "test-bin" rmdir /s /q "test-bin"
mkdir "test-bin"

echo [1/2] Compiling test suite and platform classes...
dir /s /B src\*.java test\*.java > test_sources_tmp.txt
javac -encoding UTF-8 -d "test-bin" @test_sources_tmp.txt
del test_sources_tmp.txt
if %errorlevel% neq 0 (
    echo [ERROR] Test compilation failed.
    exit /b 1
)

echo [2/3] Running ChatPlatformTest...
java -cp "test-bin" com.conmod.chat.messaging.ChatPlatformTest
if %errorlevel% neq 0 exit /b 1

echo.
echo [3/3] Running ModerationGatewayTest (OOP Gateway & Rule Chain)...
java -cp "test-bin" com.conmod.chat.moderation.ModerationGatewayTest
if %errorlevel% neq 0 exit /b 1

echo.
echo [ALL PASS] All 35 tests completed successfully.
