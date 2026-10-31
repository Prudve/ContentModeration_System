@echo off
setlocal
chcp 65001 >nul
echo ======================================================================
echo  Starting ConMod Discord Platform (Java OOP Messaging Server)
echo ======================================================================

cd /d "%~dp0"

echo [1/2] Compiling Java classes with UTF-8 encoding...
if not exist "discord_platform\bin" mkdir "discord_platform\bin"
if not exist "discord_platform\uploads" mkdir "discord_platform\uploads"
if not exist "discord_platform\data" mkdir "discord_platform\data"

REM [Krishna] util, auth and messaging packages added to the compile list
javac -encoding UTF-8 -d discord_platform\bin discord_platform\src\com\conmod\discord\model\*.java discord_platform\src\com\conmod\discord\moderation\*.java discord_platform\src\com\conmod\discord\service\*.java discord_platform\src\com\conmod\discord\server\*.java discord_platform\src\com\conmod\discord\util\*.java discord_platform\src\com\conmod\discord\auth\*.java discord_platform\src\com\conmod\discord\messaging\*.java discord_platform\src\com\conmod\discord\Main.java

if %ERRORLEVEL% NEQ 0 (
    echo [ERROR] Compilation failed. Please ensure Java 17+ or Java 24 is installed.
    pause
    exit /b %ERRORLEVEL%
)

echo [2/2] Launching Java Discord Messaging Platform on http://localhost:8080 ...
REM [Krishna] "run_discord.bat legacy" starts without sign-in (for the old test_features.ps1)
set AUTHFLAG=
if /I "%~1"=="legacy" set AUTHFLAG=-Dconmod.auth=off
echo Sign-in page: http://localhost:8080/login.html
java -Dfile.encoding=UTF-8 %AUTHFLAG% -cp discord_platform\bin com.conmod.discord.Main 8080

pause
