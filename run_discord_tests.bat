@echo off
REM Runs Krishna's Discord-features unit tests (no JUnit / no external JARs needed).
setlocal
cd /d "%~dp0"
if exist "discord_platform\test-bin" rmdir /s /q "discord_platform\test-bin"
mkdir "discord_platform\test-bin"
REM Relative paths per package, so a repo folder with spaces in its path still works
javac -encoding UTF-8 -d discord_platform\test-bin discord_platform\src\com\conmod\discord\model\*.java discord_platform\src\com\conmod\discord\moderation\*.java discord_platform\src\com\conmod\discord\service\*.java discord_platform\src\com\conmod\discord\server\*.java discord_platform\src\com\conmod\discord\util\*.java discord_platform\src\com\conmod\discord\auth\*.java discord_platform\src\com\conmod\discord\messaging\*.java discord_platform\src\com\conmod\discord\Main.java discord_platform\test\com\conmod\discord\messaging\*.java
if %ERRORLEVEL% NEQ 0 (
    echo [ERROR] Compilation failed.
    pause
    exit /b %ERRORLEVEL%
)
java -cp discord_platform\test-bin com.conmod.discord.messaging.KrishnaDiscordTests
set RESULT=%ERRORLEVEL%
pause
exit /b %RESULT%
