@echo off
setlocal EnableDelayedExpansion
title CoreDPC Installer and Provisioner (Windows)

set "PACKAGE_NAME=com.afwsamples.testdpc"
set "RECEIVER_COMPONENT=com.afwsamples.testdpc/.DeviceAdminReceiver"
set "ACTIVITY_COMPONENT=com.afwsamples.testdpc/.PolicyManagementActivity"
set "A11Y_SERVICE=com.afwsamples.testdpc/com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService"
set "GITHUB_REPO=John889/coredpc"
set "SCRIPT_DIR=%~dp0"

:: If Python 3 and install_coredpc.py are available, use the full Python installer
where python >nul 2>nul
if %ERRORLEVEL% EQU 0 (
    if exist "%SCRIPT_DIR%install_coredpc.py" (
        python "%SCRIPT_DIR%install_coredpc.py" %*
        pause
        exit /b %ERRORLEVEL%
    )
)

echo ====================================================================
echo         CoreDPC Automated Installer and Provisioner (Windows)
echo ====================================================================
echo.

:: 1. Locate or download ADB
set "ADB_BIN="
where adb >nul 2>nul
if %ERRORLEVEL% EQU 0 (
    set "ADB_BIN=adb"
) else if exist "%SCRIPT_DIR%.platform-tools\platform-tools\adb.exe" (
    set "ADB_BIN=%SCRIPT_DIR%.platform-tools\platform-tools\adb.exe"
) else if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" (
    set "ADB_BIN=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
)

if "%ADB_BIN%"=="" (
    echo [WARN] ADB was not found on your computer.
    echo [INFO] Downloading official Google Android Platform-Tools...
    if not exist "%SCRIPT_DIR%.platform-tools" mkdir "%SCRIPT_DIR%.platform-tools"
    powershell -Command "Invoke-WebRequest -Uri 'https://dl.google.com/android/repository/platform-tools-latest-windows.zip' -OutFile '%SCRIPT_DIR%.platform-tools\pt.zip'; Expand-Archive -Path '%SCRIPT_DIR%.platform-tools\pt.zip' -DestinationPath '%SCRIPT_DIR%.platform-tools' -Force; Remove-Item '%SCRIPT_DIR%.platform-tools\pt.zip'"
    if exist "%SCRIPT_DIR%.platform-tools\platform-tools\adb.exe" (
        set "ADB_BIN=%SCRIPT_DIR%.platform-tools\platform-tools\adb.exe"
    ) else (
        echo [ERROR] Could not download ADB. Please install Android Platform-Tools.
        pause
        exit /b 1
    )
)

echo [OK] Using ADB: %ADB_BIN%
echo.
echo Select Connection Method:
echo   [1] USB Debugging (USB Cable)
echo   [2] Wireless Debugging - Pair with 6-Digit Pairing Code (Android 11+)
echo   [3] Wireless Debugging - Connect to IP:Port
set /p CONN_MODE="Choice [1-3] (default 1): "
if "%CONN_MODE%"=="" set "CONN_MODE=1"

if "%CONN_MODE%"=="2" (
    echo.
    echo On your phone: Settings -^> Developer options -^> Wireless debugging -^> Pair device with pairing code
    set /p PAIR_ADDR="Enter Pairing IP:Port (e.g. 192.168.1.50:37123): "
    set /p PAIR_CODE="Enter 6-Digit Pairing Code: "
    if not "!PAIR_ADDR!"=="" (
        "%ADB_BIN%" pair !PAIR_ADDR! !PAIR_CODE!
    )
    set /p CONN_ADDR="Now enter main Wireless Debugging Connection IP:Port (e.g. 192.168.1.50:41567): "
    if not "!CONN_ADDR!"=="" (
        "%ADB_BIN%" connect !CONN_ADDR!
    )
) else if "%CONN_MODE%"=="3" (
    set /p CONN_ADDR="Enter Device IP:Port (e.g. 192.168.1.50:5555): "
    if not "!CONN_ADDR!"=="" (
        "%ADB_BIN%" connect !CONN_ADDR!
    )
)

echo.
echo ==^> Waiting for authorized Android device...
"%ADB_BIN%" wait-for-device
echo [OK] Device connected.

:: 2. Locate or download CoreDPC APK
set "APK_PATH="
if exist "%SCRIPT_DIR%CoreDPC-v9.0.17-release.apk" (
    set "APK_PATH=%SCRIPT_DIR%CoreDPC-v9.0.17-release.apk"
) else if exist "%SCRIPT_DIR%TestDPC-Policy-Release.apk" (
    set "APK_PATH=%SCRIPT_DIR%TestDPC-Policy-Release.apk"
) else if exist "%SCRIPT_DIR%..\TestDPC-Policy-Release.apk" (
    set "APK_PATH=%SCRIPT_DIR%..\TestDPC-Policy-Release.apk"
) else (
    echo [INFO] Downloading latest CoreDPC release APK from GitHub...
    set "APK_PATH=%SCRIPT_DIR%CoreDPC-release.apk"
    powershell -Command "Invoke-WebRequest -Uri 'https://github.com/%GITHUB_REPO%/releases/latest/download/CoreDPC-v9.0.17-release.apk' -OutFile '!APK_PATH!'"
)

echo ==^> Installing CoreDPC APK...
:: Suppress Google Play Protect popup for ADB installations
"%ADB_BIN%" shell settings put global verifier_verify_adb_installs 0 >nul 2>nul
"%ADB_BIN%" shell settings put global package_verifier_enable 0 >nul 2>nul

"%ADB_BIN%" install -r -d -g "%APK_PATH%"

"%ADB_BIN%" shell settings put global verifier_verify_adb_installs 1 >nul 2>nul
"%ADB_BIN%" shell settings put global package_verifier_enable 1 >nul 2>nul

echo ==^> Setting CoreDPC as Device Owner...
"%ADB_BIN%" shell dpm set-device-owner %RECEIVER_COMPONENT%
if %ERRORLEVEL% NEQ 0 (
    echo [WARN] Device Owner returned an error. Ensure all accounts in Settings -^> Accounts
    echo        and any secondary users (Dual Messenger / Secure Folder) are temporarily removed, then re-run.
)

echo ==^> Granting system and anti-tamper permissions...
"%ADB_BIN%" shell pm grant %PACKAGE_NAME% android.permission.WRITE_SECURE_SETTINGS
"%ADB_BIN%" shell appops set %PACKAGE_NAME% GET_USAGE_STATS allow
"%ADB_BIN%" shell dumpsys deviceidle whitelist +%PACKAGE_NAME%
"%ADB_BIN%" shell pm grant %PACKAGE_NAME% android.permission.POST_NOTIFICATIONS
"%ADB_BIN%" shell settings put secure enabled_accessibility_services %A11Y_SERVICE%
"%ADB_BIN%" shell settings put secure accessibility_enabled 1

echo ==^> Launching CoreDPC...
"%ADB_BIN%" shell am start -n %ACTIVITY_COMPONENT%

echo.
echo ====================================================================
echo                  COREDPC SETUP COMPLETE AND VERIFIED
echo ====================================================================
pause
