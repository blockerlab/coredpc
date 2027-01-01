@echo off
setlocal DisableDelayedExpansion
title CoreDPC Installer and Provisioner (Windows)

set "PACKAGE_NAME=com.blockerlab.coredpc"
set "LEGACY_PACKAGE_NAME=com.afwsamples.testdpc"
set "RECEIVER_COMPONENT=com.blockerlab.coredpc/com.afwsamples.testdpc.DeviceAdminReceiver"
set "ACTIVITY_COMPONENT=com.blockerlab.coredpc/com.afwsamples.testdpc.PolicyManagementActivity"
set "A11Y_SERVICE=com.blockerlab.coredpc/com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService"
set "LEGACY_ACTIVITY_COMPONENT=com.afwsamples.testdpc/com.afwsamples.testdpc.PolicyManagementActivity"
set "GITLAB_REPO=blockerlab/coredpc"
set "SCRIPT_DIR=%~dp0"
set "COREDPC_HOME=%USERPROFILE%\.coredpc"
set "NO_PAUSE=0"
set "ALLOW_PO=0"
set "EXIT_RC=0"

:arg_loop
if "%~1"=="" goto :args_done
if /I "%~1"=="--no-pause" set "NO_PAUSE=1"
if /I "%~1"=="-y" set "NO_PAUSE=1"
if /I "%~1"=="--yes" set "NO_PAUSE=1"
if /I "%~1"=="--profile-owner" set "ALLOW_PO=1"
shift
goto :arg_loop
:args_done

:: If Python 3.7+ is available (ignoring Microsoft Store WindowsApps stub), prefer the full Python installer.
set "USE_PY_LAUNCHER=0"
set "PY_EXE="
py -3 -c "import sys; sys.exit(0 if sys.version_info >= (3,7) else 1)" >nul 2>&1 && set "USE_PY_LAUNCHER=1"
if "%USE_PY_LAUNCHER%"=="0" (
    for /f "delims=" %%P in ('where python 2^>nul') do (
        if not defined PY_EXE (
            echo "%%~P" | findstr /I "\\Microsoft\\WindowsApps\\" >nul || (
                "%%~P" -c "import sys; sys.exit(0 if sys.version_info >= (3,7) else 1)" >nul 2>&1 && set "PY_EXE=%%~P"
            )
        )
    )
)
if "%USE_PY_LAUNCHER%"=="0" if not defined PY_EXE (
    for /f "delims=" %%P in ('where python3 2^>nul') do (
        if not defined PY_EXE (
            echo "%%~P" | findstr /I "\\Microsoft\\WindowsApps\\" >nul || (
                "%%~P" -c "import sys; sys.exit(0 if sys.version_info >= (3,7) else 1)" >nul 2>&1 && set "PY_EXE=%%~P"
            )
        )
    )
)

if "%USE_PY_LAUNCHER%"=="0" if not defined PY_EXE goto :skip_python

if exist "%SCRIPT_DIR%install_coredpc.py" (
    if "%USE_PY_LAUNCHER%"=="1" (
        py -3 "%SCRIPT_DIR%install_coredpc.py" %*
    ) else (
        "%PY_EXE%" "%SCRIPT_DIR%install_coredpc.py" %*
    )
    goto :capture_rc_and_exit
)

if not exist "%COREDPC_HOME%" mkdir "%COREDPC_HOME%" >nul 2>&1
set "CACHED_PY=%COREDPC_HOME%\install_coredpc.py"
set "PY_RAW_URL=https://gitlab.com/%GITLAB_REPO%/-/raw/main/scripts/install_coredpc.py"
set "PY_GH_RAW_URL=https://raw.githubusercontent.com/blockerlab/coredpc/main/scripts/install_coredpc.py"
powershell -NoProfile -Command "$ProgressPreference='SilentlyContinue'; [Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12; foreach($u in @($env:PY_RAW_URL,$env:PY_GH_RAW_URL)){ try { $c=Invoke-RestMethod -Uri $u -UseBasicParsing -TimeoutSec 20; if($c -is [string] -and $c.Contains('def provision_device_owner')){ [IO.File]::WriteAllText($env:CACHED_PY, $c); break } } catch {} }" >nul 2>&1

if exist "%CACHED_PY%" (
    if "%USE_PY_LAUNCHER%"=="1" (
        py -3 "%CACHED_PY%" %*
    ) else (
        "%PY_EXE%" "%CACHED_PY%" %*
    )
    goto :capture_rc_and_exit
)

:skip_python

echo ====================================================================
echo         CoreDPC Automated Installer and Provisioner (Windows)
echo ====================================================================
echo.

:: 1. Locate or download ADB
set "ADB_BIN="
where adb >nul 2>nul
if %ERRORLEVEL% EQU 0 set "ADB_BIN=adb"
if not defined ADB_BIN if defined ANDROID_HOME if exist "%ANDROID_HOME%\platform-tools\adb.exe" set "ADB_BIN=%ANDROID_HOME%\platform-tools\adb.exe"
if not defined ADB_BIN if defined ANDROID_SDK_ROOT if exist "%ANDROID_SDK_ROOT%\platform-tools\adb.exe" set "ADB_BIN=%ANDROID_SDK_ROOT%\platform-tools\adb.exe"
if not defined ADB_BIN if exist "%COREDPC_HOME%\platform-tools\platform-tools\adb.exe" set "ADB_BIN=%COREDPC_HOME%\platform-tools\platform-tools\adb.exe"
if not defined ADB_BIN if exist "%SCRIPT_DIR%.platform-tools\platform-tools\adb.exe" set "ADB_BIN=%SCRIPT_DIR%.platform-tools\platform-tools\adb.exe"
if not defined ADB_BIN if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" set "ADB_BIN=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if not defined ADB_BIN if exist "C:\platform-tools\adb.exe" set "ADB_BIN=C:\platform-tools\adb.exe"

if defined ADB_BIN goto :adb_ready

echo [WARN] ADB was not found on your computer.
echo [INFO] Downloading official Google Android Platform-Tools...
set "PT_BASE=%COREDPC_HOME%\platform-tools"
set "PT_ZIP=%PT_BASE%\pt.zip"
set "PT_URL=https://dl.google.com/android/repository/platform-tools-latest-windows.zip"
if not exist "%PT_BASE%" mkdir "%PT_BASE%"
powershell -NoProfile -Command "$ProgressPreference='SilentlyContinue'; [Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12; try { Invoke-WebRequest -Uri $env:PT_URL -OutFile $env:PT_ZIP -UseBasicParsing -TimeoutSec 180; Add-Type -AssemblyName System.IO.Compression.FileSystem; $z=[IO.Compression.ZipFile]::OpenRead($env:PT_ZIP); $z.Dispose(); Expand-Archive -Path $env:PT_ZIP -DestinationPath $env:PT_BASE -Force } finally { Remove-Item $env:PT_ZIP -Force -ErrorAction SilentlyContinue }"
if exist "%PT_BASE%\platform-tools\adb.exe" (
    set "ADB_BIN=%PT_BASE%\platform-tools\adb.exe"
    goto :adb_ready
)
echo [ERROR] Could not download ADB. Please install Android Platform-Tools.
set "EXIT_RC=1"
goto :done_exit

:adb_ready
echo [OK] Using ADB: %ADB_BIN%
"%ADB_BIN%" start-server >nul 2>nul

:: Quick pre-check: skip connection prompt if an authorized device is already connected
set "PRE_DEV=0"
for /f "skip=1 tokens=1,2" %%A in ('""%ADB_BIN%" devices"') do (
    if "%%B"=="device" set "PRE_DEV=1"
)
if "%PRE_DEV%"=="1" goto :check_devices

:connection_menu
echo.
echo Select Connection Method:
echo   [1] USB Debugging (USB Cable)
echo   [2] Wireless Debugging - Pair with 6-Digit Pairing Code (Android 11+)
echo   [3] Wireless Debugging - Connect to IP:Port
set "CONN_MODE="
set /p CONN_MODE="Choice [1-3] (default 1): "
if not defined CONN_MODE set "CONN_MODE=1"
if "%CONN_MODE%"=="2" goto :wireless_pair
if "%CONN_MODE%"=="3" goto :wireless_connect
goto :check_devices

:wireless_pair
echo.
echo On your phone: Settings -^> Developer options -^> Wireless debugging -^> Pair device with pairing code
set "PAIR_ADDR="
set "PAIR_CODE="
set "IP_HINT="
set /p PAIR_ADDR="Enter Pairing IP:Port (e.g. 192.168.1.50:37123): "
set /p PAIR_CODE="Enter 6-Digit Pairing Code: "
if defined PAIR_ADDR (
    set "PAIR_ADDR=%PAIR_ADDR: =%"
    for /f "tokens=1 delims=:" %%H in ("%PAIR_ADDR%") do set "IP_HINT=%%H"
)
if defined PAIR_CODE set "PAIR_CODE=%PAIR_CODE: =%"
if defined PAIR_ADDR if defined PAIR_CODE (
    "%ADB_BIN%" pair "%PAIR_ADDR%" "%PAIR_CODE%"
    timeout /t 2 /nobreak >nul 2>nul
)
set "MDNS_EP="
for /f "tokens=1,2,3" %%A in ('""%ADB_BIN%" mdns services 2^>nul"') do (
    if "%%B"=="_adb-tls-connect._tcp" set "MDNS_EP=%%C"
)
if defined MDNS_EP (
    echo [INFO] Auto-discovered Wireless Debugging endpoint via mDNS: %MDNS_EP%
    "%ADB_BIN%" connect "%MDNS_EP%"
    goto :check_devices
)
set "CONN_ADDR="
set /p CONN_ADDR="Now enter main Wireless Debugging Connection IP:Port (e.g. 192.168.1.50:41567 or :41567): "
goto :do_wireless_connect

:wireless_connect
set "IP_HINT="
set "CONN_ADDR="
set /p CONN_ADDR="Enter Device IP:Port (e.g. 192.168.1.50:41567 or :5555): "

:do_wireless_connect
if not defined CONN_ADDR goto :check_devices
set "CONN_ADDR=%CONN_ADDR: =%"
if "%CONN_ADDR%"=="" goto :check_devices
if "%CONN_ADDR:~0,1%"==":" goto :wireless_leading_colon
setlocal EnableDelayedExpansion
echo(!CONN_ADDR!| findstr /R "^[0-9][0-9]*$" >nul
endlocal & if not errorlevel 1 goto :wireless_port_only
if "%CONN_ADDR::=%"=="%CONN_ADDR%" set "CONN_ADDR=%CONN_ADDR%:5555"
goto :wireless_run_connect

:wireless_leading_colon
if defined IP_HINT (
    set "CONN_ADDR=%IP_HINT%%CONN_ADDR%"
) else (
    set "CONN_ADDR=127.0.0.1%CONN_ADDR%"
)
goto :wireless_run_connect

:wireless_port_only
if defined IP_HINT (
    set "CONN_ADDR=%IP_HINT%:%CONN_ADDR%"
) else (
    set "CONN_ADDR=127.0.0.1:%CONN_ADDR%"
)

:wireless_run_connect
"%ADB_BIN%" connect "%CONN_ADDR%"

:check_devices
echo.
echo ==^> Checking for authorized Android device...
set /a DEV_COUNT=0
set /a UNAUTH_COUNT=0
for /f "skip=1 tokens=1,2" %%A in ('""%ADB_BIN%" devices"') do (
    if "%%B"=="device" (
        set /a DEV_COUNT+=1
        call set "DEV_%%DEV_COUNT%%=%%A"
    ) else if "%%B"=="unauthorized" (
        set /a UNAUTH_COUNT+=1
    )
)

if %DEV_COUNT% GTR 0 goto :select_serial
if %UNAUTH_COUNT% GTR 0 (
    echo [WARN] Device is unauthorized. Unlock the phone, check 'Always allow', and tap 'Allow'.
) else (
    echo [WARN] No authorized Android device detected yet.
)
set "DEV_ACT="
set /p DEV_ACT="Press [Enter] to re-check, 'w' for Wireless Debugging, or 'q' to quit: "
if /I "%DEV_ACT%"=="w" goto :wireless_pair
if /I "%DEV_ACT%"=="q" (
    set "EXIT_RC=1"
    goto :done_exit
)
goto :check_devices

:select_serial
if %DEV_COUNT% EQU 1 (
    set "ANDROID_SERIAL=%DEV_1%"
    goto :device_ready
)
echo Multiple devices detected:
for /L %%I in (1,1,%DEV_COUNT%) do call echo   [%%I] %%DEV_%%I%%
set "DEV_IDX="
set /p DEV_IDX="Select device number (default 1): "
if not defined DEV_IDX set "DEV_IDX=1"
setlocal EnableDelayedExpansion
echo(!DEV_IDX!| findstr /R "^[0-9][0-9]*$" >nul
endlocal & if errorlevel 1 set "DEV_IDX=1"
set /a _DEV_NUM=DEV_IDX
if %_DEV_NUM% LSS 1 set "DEV_IDX=1"
if %_DEV_NUM% GTR %DEV_COUNT% set "DEV_IDX=1"
set "SELECTED_SERIAL="
call set "SELECTED_SERIAL=%%DEV_%DEV_IDX%%%"
if not defined SELECTED_SERIAL set "SELECTED_SERIAL=%DEV_1%"
set "ANDROID_SERIAL=%SELECTED_SERIAL%"

:device_ready
echo [OK] Device connected: %ANDROID_SERIAL%

:: 2. Locate local APK or download latest CoreDPC direct release from GitLab
if not exist "%COREDPC_HOME%\downloads" mkdir "%COREDPC_HOME%\downloads" >nul 2>&1
set "APK_PATH="
for %%F in ("%SCRIPT_DIR%CoreDPC-v*-direct.apk" "%SCRIPT_DIR%..\CoreDPC-v*-direct.apk") do (
    if not defined APK_PATH call :try_candidate "%%~fF"
)
if not defined APK_PATH call :try_candidate "%SCRIPT_DIR%CoreDPC-release.apk"

if defined APK_PATH goto :apk_ready

echo [INFO] Checking latest CoreDPC release APK on GitLab...
set "DL_APK=%COREDPC_HOME%\downloads\CoreDPC-direct-latest.apk"
powershell -NoProfile -Command "$ProgressPreference='SilentlyContinue'; [Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12; Add-Type -AssemblyName System.IO.Compression.FileSystem; $repo=$env:GITLAB_REPO; $enc=[uri]::EscapeDataString($repo); $url=$null; $tag=$null; $apkName=$null; try { $rels=Invoke-RestMethod -Uri ('https://gitlab.com/api/v4/projects/'+$enc+'/releases?per_page=5') -Headers @{'User-Agent'='CoreDPC-Installer/1.0'} -UseBasicParsing -TimeoutSec 20; foreach($r in $rels){ if($r.upcoming_release){continue}; $apks=@(); foreach($l in $r.assets.links){ $u=if($l.direct_asset_url){$l.direct_asset_url}else{$l.url}; $n=if($l.name){$l.name}elseif($u){($u.Split('?')[0].Split('/')[-1])}else{''}; if($u -and $u -match '^https://' -and ($n -match '\.apk$' -or $u -match '\.apk($|\?)')){ $apks += ,@($n,$u) } }; foreach($pair in $apks){ if($pair[0].ToLower().EndsWith('-direct.apk')){ $apkName=$pair[0]; $url=$pair[1]; $tag=$r.tag_name; break } }; if(-not $url){ $multi=($apks | Where-Object { $_[0].ToLower().EndsWith('-direct.apk') -or $_[0].ToLower().EndsWith('-fdroid.apk') }).Count -gt 0; if(-not $multi -and $apks.Count -gt 0){ $apkName=$apks[0][0]; $url=$apks[0][1]; $tag=$r.tag_name } }; if($url){break} } } catch {}; $dlDir=Split-Path $env:DL_APK -Parent; if($apkName){ $cached=Join-Path $dlDir $apkName; if(Test-Path $cached){ try { $z=[IO.Compression.ZipFile]::OpenRead($cached); $ok=($z.Entries | Where-Object { $_.FullName -eq 'AndroidManifest.xml' }) -ne $null; $z.Dispose(); if($ok){ Copy-Item $cached $env:DL_APK -Force; exit 0 } } catch {} } }; $urls=@(); if($url -and $url -match '^https://'){$urls+=$url}; $urls+=('https://gitlab.com/'+$repo+'/-/releases/permalink/latest/downloads/CoreDPC-v9.7.0-direct.apk'); $urls+='https://github.com/blockerlab/coredpc/releases/latest/download/CoreDPC-direct.apk'; foreach($tryUrl in $urls){ if($tryUrl -notmatch '^https://'){continue}; try { $part=$env:DL_APK+'.part'; Invoke-WebRequest -Uri $tryUrl -Headers @{'User-Agent'='CoreDPC-Installer/1.0'} -OutFile $part -UseBasicParsing -TimeoutSec 180; $fi=Get-Item $part; if($fi.Length -ge 500000){ $z=[IO.Compression.ZipFile]::OpenRead($part); $ok=($z.Entries | Where-Object { $_.FullName -eq 'AndroidManifest.xml' }) -ne $null; $z.Dispose(); if($ok){ Move-Item $part $env:DL_APK -Force; if($apkName){ Copy-Item $env:DL_APK (Join-Path $dlDir $apkName) -Force }; break } }; Remove-Item $part -Force -ErrorAction SilentlyContinue } catch { Remove-Item ($env:DL_APK+'.part') -Force -ErrorAction SilentlyContinue } }"
if exist "%DL_APK%" call :try_candidate "%DL_APK%"
if not defined APK_PATH if exist "%COREDPC_HOME%\downloads\CoreDPC-release.apk" call :try_candidate "%COREDPC_HOME%\downloads\CoreDPC-release.apk"

:ask_apk_loop
if defined APK_PATH goto :apk_ready
echo [WARN] Could not locate or download a valid CoreDPC APK automatically.
set "CUSTOM_APK="
set /p CUSTOM_APK="Enter full path to CoreDPC APK (or 'q' to quit): "
if not defined CUSTOM_APK goto :ask_apk_loop
set "CUSTOM_APK=%CUSTOM_APK:"=%"
if /I "%CUSTOM_APK%"=="q" (
    set "EXIT_RC=1"
    goto :done_exit
)
if exist "%CUSTOM_APK%" (
    call :validate_apk "%CUSTOM_APK%"
    if "%APK_VALID%"=="1" (
        set "APK_PATH=%CUSTOM_APK%"
        goto :apk_ready
    )
)
echo [ERROR] Valid CoreDPC APK not found at: %CUSTOM_APK%
goto :ask_apk_loop

:apk_ready
echo ==^> Installing %APK_PATH% ...
:: Suppress Google Play Protect popup for ADB installations (original values restored below)
set "VVAI_CAPTURED=0"
set "ORIG_VVAI="
for /f "delims=" %%A in ('""%ADB_BIN%" shell "settings get global verifier_verify_adb_installs && echo __OK__" 2^>nul"') do (
    if "%%A"=="__OK__" (set "VVAI_CAPTURED=1") else (set "ORIG_VVAI=%%A")
)
set "PVE_CAPTURED=0"
set "ORIG_PVE="
for /f "delims=" %%A in ('""%ADB_BIN%" shell "settings get global package_verifier_enable && echo __OK__" 2^>nul"') do (
    if "%%A"=="__OK__" (set "PVE_CAPTURED=1") else (set "ORIG_PVE=%%A")
)
"%ADB_BIN%" shell settings put global verifier_verify_adb_installs 0 >nul 2>nul
"%ADB_BIN%" shell settings put global package_verifier_enable 0 >nul 2>nul

set "SDK_INT=30"
for /f "tokens=1" %%S in ('""%ADB_BIN%" shell getprop ro.build.version.sdk"') do set "SDK_INT=%%S"
set /a SDK_NUM=SDK_INT >nul 2>&1
if %SDK_NUM% LEQ 0 set "SDK_NUM=30"
if %SDK_NUM% LSS 23 (
    "%ADB_BIN%" install -r -d "%APK_PATH%"
) else (
    "%ADB_BIN%" install -r -d -g "%APK_PATH%"
    if errorlevel 1 "%ADB_BIN%" install -r -d "%APK_PATH%"
)
set "INSTALL_RC=%ERRORLEVEL%"

if "%VVAI_CAPTURED%"=="1" (
    if not defined ORIG_VVAI set "ORIG_VVAI=null"
    if "%ORIG_VVAI%"=="null" ("%ADB_BIN%" shell settings delete global verifier_verify_adb_installs >nul 2>nul) else ("%ADB_BIN%" shell settings put global verifier_verify_adb_installs "%ORIG_VVAI%" >nul 2>nul)
)
if "%PVE_CAPTURED%"=="1" (
    if not defined ORIG_PVE set "ORIG_PVE=null"
    if "%ORIG_PVE%"=="null" ("%ADB_BIN%" shell settings delete global package_verifier_enable >nul 2>nul) else ("%ADB_BIN%" shell settings put global package_verifier_enable "%ORIG_PVE%" >nul 2>nul)
)

if not "%INSTALL_RC%"=="0" (
    echo [ERROR] APK installation failed.
    set "EXIT_RC=1"
    goto :done_exit
)

echo ==^> Checking existing Device Owner status...
set "DO_OK=0"
set "PO_OK=0"
set "LEGACY_DO=0"
"%ADB_BIN%" shell dumpsys device_policy 2>nul | findstr /C:"ComponentInfo{%PACKAGE_NAME%/" >nul && set "DO_OK=1"
if "%DO_OK%"=="1" (
    echo [OK] %PACKAGE_NAME% is already Device Owner on this device.
    goto :after_do
)
"%ADB_BIN%" shell dumpsys device_policy 2>nul | findstr /C:"ComponentInfo{%LEGACY_PACKAGE_NAME%/" >nul && set "LEGACY_DO=1"
if not "%LEGACY_DO%"=="1" goto :fresh_do_setup

echo.
echo [INFO] Legacy CoreDPC ^(%LEGACY_PACKAGE_NAME%^) is currently Device Owner.
if %SDK_NUM% LSS 28 (
    echo [WARN] Android API %SDK_NUM% does not support OS transferOwnership.
    echo        Export Backup JSON in legacy CoreDPC, clear Device Owner, then re-run this installer.
    goto :after_do
)
echo [INFO] Granting permissions to %PACKAGE_NAME% and opening 1-Tap Migration Wizard...
"%ADB_BIN%" shell pm grant %PACKAGE_NAME% android.permission.WRITE_SECURE_SETTINGS >nul 2>nul
"%ADB_BIN%" shell appops set %PACKAGE_NAME% GET_USAGE_STATS allow >nul 2>nul
"%ADB_BIN%" shell am start -n %LEGACY_ACTIVITY_COMPONENT% --es coredpc_quick_action open_migration >nul 2>nul
echo        On your phone, tap 'Migrate Automatically Now' ^(update legacy app if prompted^)
echo        and confirm 1-tap Transfer Ownership, then return here.
set /p _="Press [Enter] after Transfer Ownership finishes on the phone..."
"%ADB_BIN%" shell dumpsys device_policy 2>nul | findstr /C:"ComponentInfo{%PACKAGE_NAME%/" >nul && set "DO_OK=1"
goto :after_do

:fresh_do_setup
echo ==^> Setting CoreDPC as Device Owner...

:do_loop
set "DO_SUCCESS=0"
for /f "delims=" %%O in ('""%ADB_BIN%" shell dpm set-device-owner %RECEIVER_COMPONENT% 2^>^&1"') do (
    echo %%O
    echo "%%O" | findstr /I "Success" >nul && set "DO_SUCCESS=1"
)
if "%DO_SUCCESS%"=="1" (
    set "DO_OK=1"
    goto :after_do
)
echo.
echo [WARN] Device Owner returned an error. Ensure all accounts in Settings -^> Accounts
echo        and any secondary users ^(Dual Messenger / Secure Folder / Work Profile^) are temporarily removed.
echo   [1] Open Accounts settings on phone ^& Retry
echo   [2] Retry Device Owner now
echo   [S] Skip ^(continue with partial setup^)
set "DO_CHOICE="
set /p DO_CHOICE="Select [1/2/S] (default S): "
if "%DO_CHOICE%"=="1" (
    "%ADB_BIN%" shell am start -a android.settings.SYNC_SETTINGS >nul 2>nul
    set /p _="Remove accounts on your phone, then press [Enter] to retry..."
    goto :do_loop
)
if "%DO_CHOICE%"=="2" goto :do_loop
if "%ALLOW_PO%"=="1" goto :try_profile_owner
goto :after_do

:try_profile_owner
set "CUR_USR=0"
for /f "tokens=1" %%U in ('""%ADB_BIN%" shell am get-current-user 2^>nul"') do set "CUR_USR=%%U"
setlocal EnableDelayedExpansion
echo(!CUR_USR!| findstr /R "^[0-9][0-9]*$" >nul
endlocal & if errorlevel 1 set "CUR_USR=0"
for /f "delims=" %%O in ('""%ADB_BIN%" shell dpm set-profile-owner --user %CUR_USR% %RECEIVER_COMPONENT% 2^>^&1"') do (
    echo %%O
    echo "%%O" | findstr /I "Success" >nul && set "PO_OK=1"
)

:after_do
echo ==^> Granting system and anti-tamper permissions...
"%ADB_BIN%" shell pm grant %PACKAGE_NAME% android.permission.WRITE_SECURE_SETTINGS
"%ADB_BIN%" shell appops set %PACKAGE_NAME% GET_USAGE_STATS allow
"%ADB_BIN%" shell appops set %PACKAGE_NAME% ACCESS_RESTRICTED_SETTINGS allow
"%ADB_BIN%" shell appops set %PACKAGE_NAME% SYSTEM_ALERT_WINDOW allow
"%ADB_BIN%" shell dumpsys deviceidle whitelist +%PACKAGE_NAME%
"%ADB_BIN%" shell pm grant %PACKAGE_NAME% android.permission.POST_NOTIFICATIONS >nul 2>nul

:: Append our service instead of overwriting the user's other enabled accessibility services
set "A11Y_CAPTURED=0"
set "CUR_A11Y="
for /f "delims=" %%A in ('""%ADB_BIN%" shell "settings get secure enabled_accessibility_services && echo __OK__" 2^>nul"') do (
    if "%%A"=="__OK__" (set "A11Y_CAPTURED=1") else (set "CUR_A11Y=%%A")
)
if not "%A11Y_CAPTURED%"=="1" (
    echo [WARN] Could not read enabled_accessibility_services; skipping automatic update to avoid overwriting existing services.
    goto :after_a11y
)
set "NEW_A11Y=%A11Y_SERVICE%"
if not "%CUR_A11Y%"=="" if not "%CUR_A11Y%"=="null" (
    for /f "delims=" %%S in ('powershell -NoProfile -Command "$parts=($env:CUR_A11Y -split ':') | Where-Object { $_ -and $_ -ne 'null' -and -not $_.StartsWith($env:LEGACY_PACKAGE_NAME + '/') }; if($parts -notcontains $env:A11Y_SERVICE){ $parts += $env:A11Y_SERVICE }; ($parts | Select-Object -Unique) -join ':'"') do set "NEW_A11Y=%%S"
)
"%ADB_BIN%" shell settings put secure enabled_accessibility_services "%NEW_A11Y%"
"%ADB_BIN%" shell settings put secure accessibility_enabled 1

:after_a11y
echo ==^> Launching CoreDPC...
"%ADB_BIN%" shell am start -n %ACTIVITY_COMPONENT% >nul 2>nul

if "%DO_OK%"=="1" (
    "%ADB_BIN%" shell pm path %LEGACY_PACKAGE_NAME% >nul 2>nul && (
        "%ADB_BIN%" uninstall %LEGACY_PACKAGE_NAME% >nul 2>nul && echo [OK] Uninstalled legacy %LEGACY_PACKAGE_NAME%.
    )
)

echo.
echo ====================================================================
if "%DO_OK%"=="1" (
    echo                  COREDPC SETUP COMPLETE AND VERIFIED
) else if "%PO_OK%"=="1" (
    echo            COREDPC PROFILE OWNER SETUP COMPLETE AND VERIFIED
) else (
    echo       COREDPC INSTALLED ^(PARTIAL SETUP - DEVICE OWNER PENDING^)
)
echo ====================================================================
set "EXIT_RC=0"
goto :done_exit

:try_candidate
if exist "%~1" (
    call :validate_apk "%~1"
    if "%APK_VALID%"=="1" set "APK_PATH=%~1"
)
goto :eof

:validate_apk
set "APK_VALID=0"
set "CHK_FILE=%~1"
powershell -NoProfile -Command "try { Add-Type -AssemblyName System.IO.Compression.FileSystem; $fi=Get-Item -LiteralPath $env:CHK_FILE; if($fi.Length -lt 500000){ exit 1 }; $z=[IO.Compression.ZipFile]::OpenRead($fi.FullName); $ok=($z.Entries | Where-Object { $_.FullName -eq 'AndroidManifest.xml' }) -ne $null; $z.Dispose(); if($ok){ exit 0 } else { exit 1 } } catch { exit 1 }" >nul 2>&1
if %ERRORLEVEL% EQU 0 set "APK_VALID=1"
goto :eof

:capture_rc_and_exit
set "EXIT_RC=%ERRORLEVEL%"

:done_exit
if "%NO_PAUSE%"=="0" pause
exit /b %EXIT_RC%
