@echo off
setlocal
set "DIR=%~dp0"

REM === CAU HINH KET NOI VE HUB ===
if "%QLTK_HUB_URL%"=="" set "QLTK_HUB_URL=wss://qltk.yourdomain.com/ws/agent"
if "%QLTK_AGENT_KEY%"=="" set "QLTK_AGENT_KEY=qltk_secret_key_2026"
if "%QLTK_NODE_ID%"=="" set "QLTK_NODE_ID=o-nha"
if "%QLTK_NODE_LABEL%"=="" set "QLTK_NODE_LABEL=May O Nha (Windows)"
if "%QLTK_DIR%"=="" set "QLTK_DIR=%DIR%"

set "JAVA_BIN=java"
if exist "%QLTK_DIR%\jre\bin\java.exe" set "JAVA_BIN=%QLTK_DIR%\jre\bin\java.exe"

echo ===================================================
echo   QLTK CLOUD AGENT — %QLTK_NODE_LABEL%
echo   Hub: %QLTK_HUB_URL%
echo ===================================================
"%JAVA_BIN%" -Dfile.encoding=UTF-8 -jar "%DIR%qltk-agent.jar" --hub "%QLTK_HUB_URL%" --key "%QLTK_AGENT_KEY%" --node "%QLTK_NODE_ID%" --label "%QLTK_NODE_LABEL%" --dir "%QLTK_DIR%" %*
pause
