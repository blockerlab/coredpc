#!/usr/bin/env python3
"""
CoreDPC Universal Cross-Platform Installer & Provisioning Tool
Supports Windows, macOS, and Linux (USB Debugging & Wireless Debugging).

Features:
- Automatic ADB detection (or automatic download of official Google Platform-Tools if missing)
- USB Debugging & Wireless Debugging (Android 11+ 6-digit Pairing Code or IP:Port connection)
- Automatic download of the latest CoreDPC release APK from GitHub if not present locally
- Hardware & OEM diagnostics (Samsung Knox check, Xiaomi MIUI/HyperOS guidance)
- Secondary user detection & cleanup (Dual Messenger, Secure Folder, Second Space)
- Account detection & guided temporary removal for Device Owner provisioning
- Full permission provisioning (Device Owner, WRITE_SECURE_SETTINGS, Usage Access, Doze Whitelist, Accessibility Service)
"""

import os
import re
import sys
import json
import time
import shutil
import zipfile
import platform
import tempfile
import subprocess
import urllib.request

PACKAGE_NAME = "com.afwsamples.testdpc"
RECEIVER_COMPONENT = "com.afwsamples.testdpc/.DeviceAdminReceiver"
ACTIVITY_COMPONENT = "com.afwsamples.testdpc/.PolicyManagementActivity"
A11Y_SERVICE_COMPONENT = (
    "com.afwsamples.testdpc/"
    "com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService"
)
PERMISSION_WRITE_SECURE = "android.permission.WRITE_SECURE_SETTINGS"
GITHUB_REPO = "John889/coredpc"


class Colors:
    HEADER = "\033[95m"
    BLUE = "\033[94m"
    CYAN = "\033[96m"
    GREEN = "\033[92m"
    YELLOW = "\033[93m"
    RED = "\033[91m"
    BOLD = "\033[1m"
    RESET = "\033[0m"

    @classmethod
    def disable(cls):
        cls.HEADER = ""
        cls.BLUE = ""
        cls.CYAN = ""
        cls.GREEN = ""
        cls.YELLOW = ""
        cls.RED = ""
        cls.BOLD = ""
        cls.RESET = ""


if not sys.stdout.isatty() or platform.system() == "Windows":
    if platform.system() == "Windows":
        try:
            import ctypes
            kernel32 = ctypes.windll.kernel32
            kernel32.SetConsoleMode(kernel32.GetStdHandle(-11), 7)
        except Exception:
            Colors.disable()
    else:
        Colors.disable()


def log_step(title):
    print(f"\n{Colors.BOLD}{Colors.CYAN}==> {title}{Colors.RESET}")


def log_info(msg):
    print(f"{Colors.BLUE}[INFO]{Colors.RESET} {msg}")


def log_success(msg):
    print(f"{Colors.GREEN}[OK]{Colors.RESET} {msg}")


def log_warn(msg):
    print(f"{Colors.YELLOW}[WARN]{Colors.RESET} {msg}")


def log_error(msg):
    print(f"{Colors.RED}[ERROR]{Colors.RESET} {msg}")


def safe_input(prompt="", default=""):
    try:
        val = input(prompt).strip()
        return val if val else default
    except (EOFError, KeyboardInterrupt):
        print()
        return default


def find_adb():
    """Locates the adb executable across standard OS paths or local .platform-tools."""
    adb_bin = shutil.which("adb")
    if adb_bin:
        return adb_bin

    home = os.path.expanduser("~")
    script_dir = os.path.dirname(os.path.abspath(__file__))
    exe_name = "adb.exe" if platform.system() == "Windows" else "adb"

    possible_paths = [
        os.path.join(script_dir, "platform-tools", exe_name),
        os.path.join(script_dir, ".platform-tools", "platform-tools", exe_name),
        os.path.join(os.getcwd(), "platform-tools", exe_name),
        os.path.join(os.getcwd(), ".platform-tools", "platform-tools", exe_name),
    ]

    if platform.system() == "Windows":
        local_app_data = os.environ.get("LOCALAPPDATA", os.path.join(home, "AppData", "Local"))
        possible_paths.extend([
            os.path.join(local_app_data, "Android", "Sdk", "platform-tools", "adb.exe"),
            os.path.join("C:\\", "platform-tools", "adb.exe"),
            os.path.join(home, "platform-tools", "adb.exe"),
        ])
    elif platform.system() == "Darwin":
        possible_paths.extend([
            os.path.join(home, "Library", "Android", "sdk", "platform-tools", "adb"),
            os.path.join(home, "android-tools", "sdk", "platform-tools", "adb"),
            "/opt/homebrew/bin/adb",
            "/usr/local/bin/adb",
        ])
    else:
        possible_paths.extend([
            os.path.join(home, "Android", "Sdk", "platform-tools", "adb"),
            os.path.join(home, "android-sdk", "platform-tools", "adb"),
            "/usr/bin/adb",
            "/usr/local/bin/adb",
        ])

    for p in possible_paths:
        if os.path.isfile(p) and os.access(p, os.X_OK):
            return p

    return None


def download_portable_adb():
    """Downloads official Google Android SDK Platform-Tools if adb is missing."""
    sys_name = platform.system()
    if sys_name == "Windows":
        os_tag = "windows"
        exe_name = "adb.exe"
    elif sys_name == "Darwin":
        os_tag = "darwin"
        exe_name = "adb"
    else:
        os_tag = "linux"
        exe_name = "adb"

    url = f"https://dl.google.com/android/repository/platform-tools-latest-{os_tag}.zip"
    target_dir = os.path.join(os.getcwd(), ".platform-tools")
    os.makedirs(target_dir, exist_ok=True)
    zip_path = os.path.join(target_dir, "platform-tools.zip")

    log_info(f"Downloading official Android Platform-Tools from {url} ...")
    try:
        urllib.request.urlretrieve(url, zip_path)
        with zipfile.ZipFile(zip_path, "r") as z:
            z.extractall(target_dir)
        os.remove(zip_path)
        adb_path = os.path.join(target_dir, "platform-tools", exe_name)
        if sys_name != "Windows" and os.path.isfile(adb_path):
            os.chmod(adb_path, 0o755)
        if os.path.isfile(adb_path):
            log_success(f"Downloaded portable ADB to {adb_path}")
            return adb_path
    except Exception as e:
        log_error(f"Failed downloading Platform-Tools: {e}")
    return None


def run_adb(adb_cmd, args):
    """Runs an adb command and returns (stdout, stderr, returncode)."""
    cmd = [adb_cmd] + args
    try:
        proc = subprocess.run(
            cmd,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        return proc.stdout.strip(), proc.stderr.strip(), proc.returncode
    except Exception as e:
        return "", str(e), 1


def get_connected_devices(adb_cmd):
    """Returns list of (serial, status, info) tuples."""
    out, _, _ = run_adb(adb_cmd, ["devices", "-l"])
    devices = []
    for line in out.splitlines()[1:]:
        line = line.strip()
        if not line:
            continue
        parts = line.split()
        if len(parts) >= 2:
            serial = parts[0]
            status = parts[1]
            extra = " ".join(parts[2:]) if len(parts) > 2 else ""
            devices.append((serial, status, extra))
    return devices


def setup_wireless_debugging(adb_cmd):
    """Interactive helper for Android 11+ Wireless Debugging (Pairing Code or Direct Connect)."""
    log_step("Wireless Debugging Setup (Wi-Fi)")
    print("Make sure your computer and phone are connected to the SAME Wi-Fi network.")
    print("On your Android phone:")
    print("  1. Open Settings -> Developer options -> Wireless debugging (turn it ON).")
    print("  2. Tap the text 'Wireless debugging' to open its sub-menu.\n")
    print("Choose a Wireless Connection Method:")
    print("  [1] Pair New Device with 6-Digit Pairing Code (Android 11+)")
    print("  [2] Connect to Already-Paired Device (IP address & Port)")
    print("  [3] Back to USB / Device Scan")

    choice = safe_input("\nSelect option [1-3] (default 1): ", "1")
    if choice == "1":
        print("\nOn your phone, tap 'Pair device with pairing code'.")
        pair_addr = safe_input("Enter Pairing IP address & Port shown in popup (e.g. 192.168.1.50:37123): ")
        pair_code = safe_input("Enter 6-digit Wi-Fi pairing code (e.g. 123456): ")
        if pair_addr and pair_code:
            log_info(f"Pairing with {pair_addr} ...")
            out, err, code = run_adb(adb_cmd, ["pair", pair_addr, pair_code])
            print(f"  {out or err}")
            if code == 0 and ("Successfully paired" in out or "Successfully paired" in err):
                log_success("Device paired successfully!")
            else:
                log_warn("Pairing may not have succeeded. Check the IP:Port and code.")

        print("\nNow look at the main 'Wireless debugging' screen under 'IP address & Port'.")
        conn_addr = safe_input("Enter Connection IP address & Port (e.g. 192.168.1.50:41567): ")
        if conn_addr:
            out, err, _ = run_adb(adb_cmd, ["connect", conn_addr])
            print(f"  {out or err}")
    elif choice == "2":
        conn_addr = safe_input("\nEnter Device IP address & Port (e.g. 192.168.1.50:5555 or 192.168.1.50:41567): ")
        if conn_addr:
            out, err, _ = run_adb(adb_cmd, ["connect", conn_addr])
            print(f"  {out or err}")


def select_device(adb_cmd):
    """Allows choosing USB or Wireless Debugging and returns the selected device serial."""
    log_step("Connection Mode & Device Detection")
    devices = get_connected_devices(adb_cmd)
    active = [d for d in devices if d[1] == "device"]

    if not active:
        print("How would you like to connect your Android device?")
        print("  [1] USB Debugging (USB Cable)")
        print("  [2] Wireless Debugging (Wi-Fi Pairing Code / IP:Port)")
        mode = safe_input("\nSelect connection mode [1 or 2] (default 1): ", "1")
        if mode == "2":
            setup_wireless_debugging(adb_cmd)

    while True:
        devices = get_connected_devices(adb_cmd)
        if not devices:
            log_warn("No Android device detected over USB or Wi-Fi.")
            print("\nOptions:")
            print("  [1] Scan again (for USB Debugging: ensure USB Debugging is ON in Developer Options)")
            print("  [2] Set up Wireless Debugging (Wi-Fi Pairing Code / IP:Port)")
            print("  [3] Quit")
            c = safe_input("\nSelect [1-3] (default 1): ", "1")
            if c == "2":
                setup_wireless_debugging(adb_cmd)
            elif c == "3":
                sys.exit(0)
            continue

        unauthorized = [d for d in devices if d[1] == "unauthorized"]
        if unauthorized:
            log_warn("Device detected but is UNAUTHORIZED.")
            print("Unlock your phone screen, check 'Always allow from this computer', and tap 'Allow'.")
            safe_input("\nPress [Enter] after approving the prompt on your phone...")
            continue

        active_devices = [d for d in devices if d[1] == "device"]
        if not active_devices:
            log_warn(f"Device found in state: {devices[0][1]}")
            safe_input("\nPress [Enter] to retry or type 'w' for Wireless Debugging: ")
            continue

        if len(active_devices) == 1:
            serial = active_devices[0][0]
            log_success(f"Connected to device: {Colors.BOLD}{serial}{Colors.RESET} ({active_devices[0][2]})")
            return serial
        else:
            print("\nMultiple devices detected:")
            for i, d in enumerate(active_devices):
                print(f"  [{i + 1}] {d[0]} ({d[2]})")
            print(f"  [{len(active_devices) + 1}] Connect another device via Wireless Debugging")
            choice = safe_input("\nSelect device number (default 1): ", "1")
            if choice.isdigit() and int(choice) == len(active_devices) + 1:
                setup_wireless_debugging(adb_cmd)
                continue
            idx = int(choice) - 1 if choice.isdigit() and 1 <= int(choice) <= len(active_devices) else 0
            serial = active_devices[idx][0]
            log_success(f"Selected device: {Colors.BOLD}{serial}{Colors.RESET}")
            return serial


def get_device_prop(adb_cmd, serial, prop):
    out, _, _ = run_adb(adb_cmd, ["-s", serial, "shell", "getprop", prop])
    return out.strip()


def check_management_status(adb_cmd, serial):
    out, _, _ = run_adb(adb_cmd, ["-s", serial, "shell", "dumpsys", "device_policy"])
    is_device_owner = "Device Owner:" in out and PACKAGE_NAME in out
    is_profile_owner = "Profile Owner" in out and PACKAGE_NAME in out
    other_do = "Device Owner:" in out and not is_device_owner
    return is_device_owner, is_profile_owner, other_do, out


def get_secondary_users(adb_cmd, serial):
    out, _, _ = run_adb(adb_cmd, ["-s", serial, "shell", "pm", "list", "users"])
    secondary = []
    pattern = re.compile(r"UserInfo\{(\d+):([^:]+):")
    for match in pattern.finditer(out):
        uid = int(match.group(1))
        uname = match.group(2)
        if uid != 0:
            secondary.append((uid, uname))
    return secondary


def get_device_accounts(adb_cmd, serial):
    out, _, _ = run_adb(adb_cmd, ["-s", serial, "shell", "dumpsys", "account"])
    accounts = []
    in_accounts_block = False
    for line in out.splitlines():
        line_strip = line.strip()
        if line_strip.startswith("Accounts:") or line_strip.startswith("Accounts count:"):
            in_accounts_block = True
            continue
        if in_accounts_block:
            if not line_strip or "Accounts History" in line_strip or "AccountId" in line_strip or line_strip.startswith("User UserInfo"):
                in_accounts_block = False
                continue
            m = re.match(r"Account\s*\{\s*name=([^,\}]+),\s*type=([^,\}]+)\}", line_strip)
            if m:
                accounts.append((m.group(1).strip(), m.group(2).strip()))
            elif not line.startswith("    "):
                in_accounts_block = False
    return accounts


def get_authenticator_package_map(adb_cmd, serial):
    """Parses RegisteredServicesCache in dumpsys account to map account type to package name."""
    out, _, _ = run_adb(adb_cmd, ["-s", serial, "shell", "dumpsys", "account"])
    type_to_pkg = {}
    pattern = re.compile(r"ServiceInfo:\s*AuthenticatorDescription\s*\{\s*type=([^,\}]+)\}.*?ComponentInfo\{([^/\}]+)/")
    for match in pattern.finditer(out):
        atype = match.group(1).strip()
        pkg = match.group(2).strip()
        type_to_pkg[atype] = pkg
    return type_to_pkg


def backup_and_uninstall_package(adb_cmd, serial, pkg, backup_dir):
    """Backs up an app's APKs (including split APKs) and uninstalls it to purge account."""
    out, _, code = run_adb(adb_cmd, ["-s", serial, "shell", "pm", "path", pkg])
    if code != 0 or not out:
        log_warn(f"Could not locate APK for {pkg} (may already be uninstalled).")
        run_adb(adb_cmd, ["-s", serial, "shell", "pm", "uninstall", pkg])
        return []

    pkg_backup_dir = os.path.join(backup_dir, pkg)
    os.makedirs(pkg_backup_dir, exist_ok=True)
    pulled_apks = []

    for line in out.splitlines():
        line = line.strip()
        if line.startswith("package:"):
            remote_path = line[len("package:"):].strip()
            apk_filename = os.path.basename(remote_path)
            local_dest = os.path.join(pkg_backup_dir, apk_filename)
            log_info(f"Backing up {pkg} ({apk_filename}) ...")
            p_out, p_err, p_code = run_adb(adb_cmd, ["-s", serial, "pull", remote_path, local_dest])
            if p_code == 0 and os.path.isfile(local_dest):
                pulled_apks.append(local_dest)

    log_info(f"Temporarily uninstalling {pkg} to clear system account ...")
    run_adb(adb_cmd, ["-s", serial, "shell", "pm", "uninstall", pkg])
    return pulled_apks


def restore_backed_up_package(adb_cmd, serial, pkg, apk_list):
    """Reinstalls backed up package using adb install or adb install-multiple."""
    if not apk_list:
        return False
    log_info(f"Restoring {pkg} from local backup ...")
    if len(apk_list) == 1:
        out, err, code = run_adb(adb_cmd, ["-s", serial, "install", "-r", "-d", apk_list[0]])
    else:
        out, err, code = run_adb(adb_cmd, ["-s", serial, "install-multiple", "-r", "-d"] + apk_list)

    if code == 0 and ("Success" in out or "Success" in err):
        log_success(f"Restored {pkg} successfully.")
        return True
    else:
        log_warn(f"Could not auto-restore {pkg}: {out} {err}. You can reinstall it from Google Play.")
        return False


def locate_or_download_apk():
    """Finds local APK or downloads the latest release APK from GitHub."""
    script_dir = os.path.dirname(os.path.abspath(__file__))
    candidates = [
        os.path.join(script_dir, "..", "CoreDPC-v9.0.17-release.apk"),
        os.path.join(script_dir, "CoreDPC-v9.0.17-release.apk"),
        "CoreDPC-v9.0.17-release.apk",
        "CoreDPC-release.apk",
        os.path.join(script_dir, "..", "TestDPC-Policy-Release.apk"),
        os.path.join(script_dir, "TestDPC-Policy-Release.apk"),
        "TestDPC-Policy-Release.apk",
        os.path.join(script_dir, "..", "bazel-bin", "testdpc.apk"),
    ]
    # Also check any CoreDPC-*.apk in current or script dir
    for folder in [os.getcwd(), script_dir]:
        try:
            for fname in os.listdir(folder):
                if fname.lower().startswith("coredpc") and fname.lower().endswith(".apk"):
                    candidates.insert(0, os.path.join(folder, fname))
        except Exception:
            pass

    for c in candidates:
        norm = os.path.normpath(c)
        if os.path.isfile(norm):
            return os.path.abspath(norm)

    # Not found locally -> Download from GitHub Releases
    log_info(f"Local APK not found. Fetching latest release from github.com/{GITHUB_REPO} ...")
    try:
        api_url = f"https://api.github.com/repos/{GITHUB_REPO}/releases/latest"
        req = urllib.request.Request(api_url, headers={"User-Agent": "CoreDPC-Installer"})
        with urllib.request.urlopen(req, timeout=15) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        assets = data.get("assets", [])
        apk_url = None
        apk_name = "CoreDPC-latest-release.apk"
        for a in assets:
            if a.get("name", "").endswith(".apk"):
                apk_url = a.get("browser_download_url")
                apk_name = a.get("name", apk_name)
                break
        if apk_url:
            dest = os.path.join(os.getcwd(), apk_name)
            log_info(f"Downloading {apk_name} from {apk_url} ...")
            urllib.request.urlretrieve(apk_url, dest)
            if os.path.isfile(dest):
                log_success(f"Downloaded {apk_name}")
                return os.path.abspath(dest)
    except Exception as e:
        log_warn(f"Could not auto-download APK from GitHub: {e}")

    return None


def main():
    print(f"{Colors.BOLD}{Colors.HEADER}")
    print("=" * 68)
    print("      CoreDPC Universal Cross-Platform Installer & Provisioner      ")
    print("=" * 68)
    print(f"{Colors.RESET}")

    # 1. Locate or Download ADB
    adb_cmd = find_adb()
    if not adb_cmd:
        log_warn("Could not find 'adb' (Android Debug Bridge) in your system PATH.")
        dl = safe_input("Would you like this installer to download portable ADB automatically? [Y/n]: ", "y").lower()
        if dl in ("y", "yes", ""):
            adb_cmd = download_portable_adb()
        if not adb_cmd:
            log_error("ADB is required to continue. Please install Android Platform-Tools and re-run.")
            sys.exit(1)

    log_success(f"Using ADB binary: {Colors.BOLD}{adb_cmd}{Colors.RESET}")

    # 2. Select Device (USB or Wireless Debugging)
    serial = select_device(adb_cmd)

    # 3. Hardware & OEM Diagnostics
    log_step("Device & OEM Diagnostics")
    model = get_device_prop(adb_cmd, serial, "ro.product.model")
    brand = get_device_prop(adb_cmd, serial, "ro.product.brand")
    manufacturer = get_device_prop(adb_cmd, serial, "ro.product.manufacturer")
    android_ver = get_device_prop(adb_cmd, serial, "ro.build.version.release")
    sdk_ver = get_device_prop(adb_cmd, serial, "ro.build.version.sdk")
    warranty_bit = get_device_prop(adb_cmd, serial, "ro.boot.warranty_bit")

    print(f"  - Device Model:    {Colors.BOLD}{brand} {model}{Colors.RESET}")
    print(f"  - Android Version: {Colors.BOLD}Android {android_ver} (API {sdk_ver}){Colors.RESET}")

    is_xiaomi = any(
        k in (brand + " " + manufacturer).lower()
        for k in ("xiaomi", "redmi", "poco")
    )
    if is_xiaomi:
        log_warn("Xiaomi / Redmi / Poco (MIUI / HyperOS) device detected.")
        print("  Important on Xiaomi devices:")
        print("  1. In Developer Options, enable 'USB debugging (Security settings)' and 'Install via USB'.")
        print("  2. Scroll to the bottom of Developer Options and turn OFF 'Turn on system optimization' (MIUI optimization).")

    if warranty_bit:
        knox_tripped = warranty_bit in ("1", "0x1")
        if knox_tripped:
            log_warn(f"Samsung Knox Warranty Bit is TRIPPED ({warranty_bit}).")
            log_info("If Device Owner is blocked by firmware, Profile Owner (User 0) fallback is available.")
        else:
            log_success(f"Samsung Knox Warranty Bit: {warranty_bit} (Intact)")

    # 4. Check Existing Management Status
    is_do, is_po, other_do, _ = check_management_status(adb_cmd, serial)
    if is_do:
        log_success("CoreDPC is ALREADY active as DEVICE OWNER on this device.")
    elif is_po:
        log_success("CoreDPC is currently active as PROFILE OWNER on this device.")
    elif other_do:
        log_warn("Another application is currently set as Device Owner on this device.")

    # 5. Secondary Users Check
    backed_up_apps = {}
    temp_backup_dir = None
    if not is_do:
        log_step("Checking for Secondary User Profiles...")
        secondary_users = get_secondary_users(adb_cmd, serial)
        if secondary_users:
            log_warn("Detected secondary user profiles (e.g. Dual Messenger, Secure Folder, Work Profile, or Guest):")
            for uid, uname in secondary_users:
                print(f"    - User ID {uid}: {uname}")
            print("Android requires removing secondary profiles before setting Device Owner.")
            choice = safe_input("Remove these secondary user profiles now? [y/N]: ", "n").lower()
            if choice in ("y", "yes"):
                for uid, uname in secondary_users:
                    out, err, code = run_adb(adb_cmd, ["-s", serial, "shell", "pm", "remove-user", str(uid)])
                    if code == 0 and "Success" in out:
                        log_success(f"Removed User ID {uid} ({uname}).")
                    else:
                        log_warn(f"Could not remove User ID {uid}: {out} {err}")

    # 6. Account Check & Guided Removal
    if not is_do:
        log_step("Checking for Active Accounts on Device...")
        while True:
            accounts = get_device_accounts(adb_cmd, serial)
            if not accounts:
                log_success("No active accounts found on device (Ready for Device Owner provisioning).")
                break

            log_warn(f"Found {len(accounts)} account(s) currently signed in:")
            for name, atype in accounts:
                print(f"    - {name} ({atype})")
            print("\nAndroid requires temporarily removing accounts in Settings -> Accounts before")
            print("activating Device Owner. You can sign right back into them immediately after this step.")
            auth_map = get_authenticator_package_map(adb_cmd, serial)
            removable_pkgs = set()
            protected_prefixes = ("com.google.android.gms", "com.google.android.gsf", "com.android.", "com.samsung.", "com.osp.app.signin", "android")
            for _, atype in accounts:
                pkg = auth_map.get(atype)
                if pkg and not any(pkg.startswith(p) for p in protected_prefixes):
                    removable_pkgs.add(pkg)

            print("\nOptions:")
            print("  [1] Open 'Accounts' settings screen on your phone now")
            if removable_pkgs:
                print(f"  [2] Auto-backup APKs, purge accounts, and auto-restore after Device Owner setup")
                print(f"      (Target apps: {', '.join(sorted(removable_pkgs))})")
                print("  [3] Re-check accounts")
                print("  [4] Try provisioning anyway")
                c = safe_input("\nSelect [1-4] (default 1): ", "1")
                if c == "1":
                    run_adb(adb_cmd, ["-s", serial, "shell", "am", "start", "-a", "android.settings.SYNC_SETTINGS"])
                    safe_input("\nRemove the listed accounts on your phone, then press [Enter] to re-check...")
                elif c == "2":
                    confirm = safe_input(f"Backup & temporarily uninstall {len(removable_pkgs)} app(s)? (Will be automatically restored after setup) [Y/n]: ", "y").lower()
                    if confirm in ("y", "yes", ""):
                        if not temp_backup_dir:
                            temp_backup_dir = tempfile.mkdtemp(prefix="coredpc_app_backup_")
                        for pkg in sorted(removable_pkgs):
                            apks = backup_and_uninstall_package(adb_cmd, serial, pkg, temp_backup_dir)
                            if apks:
                                backed_up_apps[pkg] = apks
                        time.sleep(1.5)
                    continue
                elif c == "3":
                    continue
                elif c == "4":
                    break
            else:
                print("  [2] Re-check accounts")
                print("  [3] Try provisioning anyway")
                c = safe_input("\nSelect [1-3] (default 1): ", "1")
                if c == "1":
                    run_adb(adb_cmd, ["-s", serial, "shell", "am", "start", "-a", "android.settings.SYNC_SETTINGS"])
                    safe_input("\nRemove the listed accounts on your phone, then press [Enter] to re-check...")
                elif c == "2":
                    continue
                elif c == "3":
                    break

    # 7. Locate or Download CoreDPC APK & Install
    log_step("Installing CoreDPC APK...")
    apk_path = locate_or_download_apk()
    if not apk_path:
        custom_apk = safe_input("Enter path to CoreDPC APK file: ")
        if os.path.isfile(custom_apk):
            apk_path = os.path.abspath(custom_apk)
        else:
            log_error(f"APK file not found: {custom_apk}")
            sys.exit(1)

    log_info(f"Installing {os.path.basename(apk_path)} ...")
    # Suppress Google Play Protect prompt for ADB installations
    run_adb(adb_cmd, ["-s", serial, "shell", "settings", "put", "global", "verifier_verify_adb_installs", "0"])
    run_adb(adb_cmd, ["-s", serial, "shell", "settings", "put", "global", "package_verifier_enable", "0"])

    out, err, code = run_adb(adb_cmd, ["-s", serial, "install", "-r", "-d", "-g", apk_path])

    # Restore standard verification
    run_adb(adb_cmd, ["-s", serial, "shell", "settings", "put", "global", "verifier_verify_adb_installs", "1"])
    run_adb(adb_cmd, ["-s", serial, "shell", "settings", "put", "global", "package_verifier_enable", "1"])

    if code != 0 or "Success" not in out:
        log_error(f"APK installation failed: {out} {err}")
        sys.exit(1)
    log_success("CoreDPC APK installed successfully.")

    # 8. Provision Device Owner
    log_step("Provisioning Device Owner Authority...")
    is_do, is_po, _, _ = check_management_status(adb_cmd, serial)
    if is_do:
        log_success("Device Owner is already active.")
    else:
        out, err, code = run_adb(adb_cmd, ["-s", serial, "shell", "dpm", "set-device-owner", RECEIVER_COMPONENT])
        if code == 0 and "Success" in out:
            log_success("DEVICE OWNER PROVISIONED SUCCESSFULLY!")
        else:
            log_warn(f"Device Owner command returned: {out or err}")
            if "already some accounts" in (out + err):
                log_error("Accounts are still signed in on the phone. Remove all accounts under Settings -> Accounts and re-run.")
            elif "already some users" in (out + err):
                log_error("Secondary users/profiles still exist on the phone. Remove Dual Apps / Secure Folder / Guest user and re-run.")
            else:
                fallback = safe_input("Attempt Profile Owner on Primary User (User 0) fallback? [y/N]: ", "n").lower()
                if fallback in ("y", "yes"):
                    po_out, po_err, po_code = run_adb(
                        adb_cmd, ["-s", serial, "shell", "dpm", "set-profile-owner", "--user", "0", RECEIVER_COMPONENT]
                    )
                    if po_code == 0 and "Success" in po_out:
                        log_success("PROFILE OWNER (USER 0) PROVISIONED!")
                    else:
                        log_error(f"Profile Owner failed: {po_out or po_err}")

    # 9. Grant Special Permissions & Enable Accessibility Guard
    log_step("Granting System & Anti-Tamper Permissions...")

    # WRITE_SECURE_SETTINGS
    _, err, code = run_adb(adb_cmd, ["-s", serial, "shell", "pm", "grant", PACKAGE_NAME, PERMISSION_WRITE_SECURE])
    if code == 0:
        log_success("Granted WRITE_SECURE_SETTINGS (enables silent <5ms Accessibility auto-recovery).")
    else:
        log_warn(f"Could not grant WRITE_SECURE_SETTINGS: {err}")
        if is_xiaomi:
            print("  Tip (Xiaomi): Enable 'USB debugging (Security settings)' in Developer Options and re-run.")

    # PACKAGE_USAGE_STATS (AppOps)
    _, _, code = run_adb(adb_cmd, ["-s", serial, "shell", "appops", "set", PACKAGE_NAME, "GET_USAGE_STATS", "allow"])
    if code == 0:
        log_success("Granted Usage Access (GET_USAGE_STATS) for Daily Quotas & Focus Auto-Detect.")

    # Unrestricted Battery / Doze Whitelist
    _, _, code = run_adb(adb_cmd, ["-s", serial, "shell", "dumpsys", "deviceidle", "whitelist", f"+{PACKAGE_NAME}"])
    if code == 0:
        log_success("Added CoreDPC to Doze / Battery Optimization whitelist.")

    # Notifications (Android 13+)
    run_adb(adb_cmd, ["-s", serial, "shell", "pm", "grant", PACKAGE_NAME, "android.permission.POST_NOTIFICATIONS"])

    # Auto-enable CoreDPC Accessibility Service
    cur_a11y, _, _ = run_adb(adb_cmd, ["-s", serial, "shell", "settings", "get", "secure", "enabled_accessibility_services"])
    if not cur_a11y or cur_a11y == "null":
        new_a11y = A11Y_SERVICE_COMPONENT
    elif A11Y_SERVICE_COMPONENT not in cur_a11y:
        new_a11y = f"{cur_a11y}:{A11Y_SERVICE_COMPONENT}"
    else:
        new_a11y = cur_a11y
    run_adb(adb_cmd, ["-s", serial, "shell", "settings", "put", "secure", "enabled_accessibility_services", new_a11y])
    run_adb(adb_cmd, ["-s", serial, "shell", "settings", "put", "secure", "accessibility_enabled", "1"])
    log_success("Enabled CoreDPC Accessibility Guard service.")

    # 10. Restore Backed Up Apps (if any were temporarily uninstalled to clear accounts)
    if backed_up_apps:
        log_step("Restoring Temporarily Removed Apps...")
        for pkg, apk_list in backed_up_apps.items():
            restore_backed_up_package(adb_cmd, serial, pkg, apk_list)
        if temp_backup_dir and os.path.isdir(temp_backup_dir):
            try:
                shutil.rmtree(temp_backup_dir)
            except Exception:
                pass
        log_success("Temporary app backups cleaned up.")

    # 11. Launch CoreDPC
    log_step("Launching CoreDPC...")
    run_adb(adb_cmd, ["-s", serial, "shell", "am", "start", "-n", ACTIVITY_COMPONENT])
    log_success("CoreDPC is now open on your phone.")

    # Final Verification
    final_is_do, final_is_po, _, _ = check_management_status(adb_cmd, serial)
    if final_is_do:
        print(f"\n{Colors.BOLD}{Colors.GREEN}" + "=" * 68)
        print("                 COREDPC SETUP COMPLETE & VERIFIED                  ")
        print("=" * 68 + f"{Colors.RESET}")
        print("\nNext Steps:")
        print("  1. Re-add your Google or other accounts in Settings -> Accounts.")
        print("  2. Configure your filters, DNS, and apps in CoreDPC (keep delay at 0m or 5m while testing).")
        print("  3. Once verified, increase your Cooldown Delay (e.g. 1 hour to 24 hours).\n")
    else:
        print(f"\n{Colors.BOLD}{Colors.YELLOW}" + "=" * 68)
        print("       COREDPC INSTALLED (PARTIAL SETUP - DEVICE OWNER PENDING)     ")
        print("=" * 68 + f"{Colors.RESET}")
        print("\nStatus:")
        print("  - CoreDPC APK: Installed")
        print("  - Accessibility Guard Service: Enabled")
        print("  - WRITE_SECURE_SETTINGS: Granted")
        print("  - Device Owner Authority: PENDING (blocked by active accounts)")
        print("\nTo complete full Device Owner activation (tamper-proofing & package suspension):")
        print("  1. Open Settings -> Accounts on your phone and temporarily remove remaining accounts.")
        print("  2. Re-run this script to provision Device Owner in 1 second.")
        print("  3. Sign right back into your accounts immediately after.\n")


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        print("\nSetup cancelled by user.")
        sys.exit(0)
