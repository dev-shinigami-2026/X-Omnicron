@echo off
rem Double-click to put X Omnicron on GitHub (or upload your latest changes).
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0tools\publish-to-github.ps1" %*
echo.
pause
