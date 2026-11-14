@echo off
REM CoreDPC Universal Setup Launcher for Windows
REM Delegates to scripts\install_coredpc.bat, which prefers the Python installer
REM (via the "py" launcher or a real python.exe) and falls back to a pure batch flow.
call "%~dp0scripts\install_coredpc.bat" %*
exit /b %ERRORLEVEL%
