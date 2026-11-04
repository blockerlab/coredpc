@echo off
REM BlockerDPC Universal Setup Launcher for Windows
python "%~dp0scripts\install_blockerdpc.py" %*
if %ERRORLEVEL% NEQ 0 (
    echo.
    echo If Python is not installed or not in PATH, please install Python from python.org
    pause
)
