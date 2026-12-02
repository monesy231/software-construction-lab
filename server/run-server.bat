@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo Starting AircraftWar Lab 5 Server (HTTP :8080 + Battle Socket :8888)...
call gradlew.bat :MyServer:run --console=plain %*
