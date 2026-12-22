@echo off
setlocal
set "DIR=%~dp0"
set "JAVA_BIN=java"
if exist "C:\Users\Admin\Desktop\TOOL_QLTK\jre\bin\java.exe" set "JAVA_BIN=C:\Users\Admin\Desktop\TOOL_QLTK\jre\bin\java.exe"

REM Doi mat khau web va khoa Agent truoc khi dua len domain!
if "%QLTK_HUB_PASS%"=="" set "QLTK_HUB_PASS=admin123"
if "%QLTK_AGENT_KEY%"=="" set "QLTK_AGENT_KEY=qltk_secret_key_2026"
if "%QLTK_HUB_PORT%"=="" set "QLTK_HUB_PORT=8080"

echo ===================================================
echo   QLTK CLOUD HUB — http://localhost:%QLTK_HUB_PORT%
echo ===================================================
"%JAVA_BIN%" -Xmx96m -Dfile.encoding=UTF-8 -jar "%DIR%qltk-hub.jar" --host 0.0.0.0 --port %QLTK_HUB_PORT% --web-pass "%QLTK_HUB_PASS%" --agent-key "%QLTK_AGENT_KEY%" %*
pause
