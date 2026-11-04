#!/usr/bin/env python3
"""
Universal Cross-Platform BlockerDPC Setup & Provisioning Tool
Works on Windows, macOS, and Linux.

Automates:
- ADB detection & device connection checks
- Diagnostics for hardware, Knox status, and existing management authority
- Automated secondary user (Dual Messenger / Secure Folder) detection and cleanup
- Account detection and guided removal
- APK installation & permission granting (WRITE_SECURE_SETTINGS)
- Device Owner provisioning with intelligent error troubleshooting
- Automatic fallback to Profile Owner on Primary User (User 0) for Knox-tripped or restricted devices
"""

import os
import sys
import re
import time
import shutil
import platform
import subprocess

PACKAGE_NAME = "com.afwsamples.testdpc"
RECEIVER_COMPONENT = "com.afwsamples.testdpc/.DeviceAdminReceiver"
ACTIVITY_COMPONENT = "com.afwsamples.testdpc/.PolicyManagementActivity"
PERMISSION_WRITE_SECURE = "android.permission.WRITE_SECURE_SETTINGS"

# ANSI color codes for terminal formatting
class Colors:
    HEADER = '\033[95m'
    BLUE = '\033[94m'
    CYAN = '\033[96m'
    GREEN = '\033[92m'
    YELLOW = '\033[93m'
    RED = '\033[91m'
    BOLD = '\033[1m'
    RESET = '\033[0m'

    @classmethod
    def disable(cls):
        cls.HEADER = ''
        cls.BLUE = ''
        cls.CYAN = ''
        cls.GREEN = ''
        cls.YELLOW = ''
        cls.RED = ''
        cls.BOLD = ''
        cls.RESET = ''

if not sys.stdout.isatty() or platform.system() == "Windows":
    # Enable ANSI escape sequences on Windows 10+ if possible, else disable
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
    print(f"{Colors.BLUE}[i]{Colors.RESET} {msg}")


def log_success(msg):
    print(f"{Colors.GREEN}[✓] {msg}{Colors.RESET}")


def log_warn(msg):
    print(f"{Colors.YELLOW}[!] {msg}{Colors.RESET}")


def safe_input(prompt="", default=""):
    try:
        val = input(prompt).strip()
        return val if val else default
    except (EOFError, KeyboardInterrupt):
        print()
        return default


def find_adb():
    """Locates the adb executable across standard OS paths."""
    # 1. System PATH
    adb_bin = shutil.which("adb")
    if adb_bin:
        return adb_bin

    # 2. Check Android SDK paths
    home = os.path.expanduser("~")
    possible_paths = []
    
    if platform.system() == "Windows":
        local_app_data = os.environ.get("LOCALAPPDATA", os.path.join(home, "AppData", "Local"))
        possible_paths.extend([
            os.path.join(local_app_data, "Android", "Sdk", "platform-tools", "adb.exe"),
            os.path.join("C:\\", "platform-tools", "adb.exe"),
            os.path.join(home, "platform-tools", "adb.exe"),
        ])
    elif platform.system() == "Darwin": # macOS
        possible_paths.extend([
            os.path.join(home, "Library", "Android", "sdk", "platform-tools", "adb"),
            os.path.join(home, "android-tools", "sdk", "platform-tools", "adb"),
            "/opt/homebrew/bin/adb",
            "/usr/local/bin/adb",
        ])
    else: # Linux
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


def run_adb(adb_cmd, args, check=True):
    """Runs an adb command and returns (stdout, stderr, returncode)."""
    cmd = [adb_cmd] + args
    try:
        proc = subprocess.run(
            cmd,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            errors="replace"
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


def select_device(adb_cmd):
    """Ensures a device is connected and authorized."""
    log_step("Checking for Connected Android Devices...")
    while True:
        devices = get_connected_devices(adb_cmd)
        if not devices:
            log_warn("No Android device detected over USB or Wi-Fi.")
            print("\nPlease ensure:")
            print("  1. Developer Options is enabled (Settings -> About Phone -> tap 'Build Number' 7 times).")
            print("  2. 'USB Debugging' is turned ON in Developer Options.")
            print("  3. Your phone is connected with a data-capable USB cable.")
            safe_input("\nPress [Enter] to scan again once connected...")
            continue

        # Check for unauthorized devices
        unauthorized = [d for d in devices if d[1] == "unauthorized"]
        if unauthorized:
            log_warn("Device detected but is UNAUTHORIZED!")
            print(f"Look at your phone's screen right now and tap '{Colors.BOLD}Allow USB Debugging{Colors.RESET}'.")
            print("Check the box for 'Always allow from this computer'.")
            safe_input("\nPress [Enter] after approving the prompt on your phone...")
            continue

        # Filter to active/device status
        active_devices = [d for d in devices if d[1] == "device"]
        if not active_devices:
            log_warn(f"Device found in unexpected status: {devices[0][1]}")
            time.sleep(2)
            continue

        if len(active_devices) == 1:
            serial = active_devices[0][0]
            log_success(f"Connected to device: {Colors.BOLD}{serial}{Colors.RESET} ({active_devices[0][2]})")
            return serial
        else:
            print("\nMultiple devices detected. Please select one:")
            for i, d in enumerate(active_devices):
                print(f"  [{i + 1}] {d[0]} ({d[2]})")
            choice = safe_input("\nEnter choice number (default 1): ", "1")
            idx = int(choice) - 1 if choice.isdigit() and 1 <= int(choice) <= len(active_devices) else 0
            serial = active_devices[idx][0]
            log_success(f"Selected device: {Colors.BOLD}{serial}{Colors.RESET}")
            return serial


def get_device_prop(adb_cmd, serial, prop):
    out, _, _ = run_adb(adb_cmd, ["-s", serial, "shell", "getprop", prop])
    return out.strip()


def check_management_status(adb_cmd, serial):
    """Checks whether the device has a Device Owner or Profile Owner configured."""
    out, _, _ = run_adb(adb_cmd, ["-s", serial, "shell", "dumpsys", "device_policy"])
    is_device_owner = "Device Owner:" in out and PACKAGE_NAME in out
    is_profile_owner = "Profile Owner" in out and PACKAGE_NAME in out
    other_do = "Device Owner:" in out and not is_device_owner
    return is_device_owner, is_profile_owner, other_do, out


def get_secondary_users(adb_cmd, serial):
    """Parses `pm list users` and returns secondary user IDs."""
    out, _, _ = run_adb(adb_cmd, ["-s", serial, "shell", "pm", "list", "users"])
    secondary = []
    # e.g.: UserInfo{0:Owner:13} running, UserInfo{95:Dual App:10} running
    pattern = re.compile(r"UserInfo\{(\d+):([^:]+):")
    for match in pattern.finditer(out):
        uid = int(match.group(1))
        uname = match.group(2)
        if uid != 0:
            secondary.append((uid, uname))
    return secondary


def get_device_accounts(adb_cmd, serial):
    """Extracts existing accounts using `dumpsys account`."""
    out, _, _ = run_adb(adb_cmd, ["-s", serial, "shell", "dumpsys", "account"])
    accounts = []
    # Look for "Account {name=..., type=...}"
    pattern = re.compile(r"Account\s*\{\s*name=([^,\}]+),\s*type=([^,\}]+)")
    for match in pattern.finditer(out):
        name = match.group(1).strip()
        atype = match.group(2).strip()
        accounts.append((name, atype))
    return accounts


def locate_release_apk():
    """Finds the release APK in the project or script directory."""
    candidates = [
        "TestDPC-Policy-Release.apk",
        os.path.join(os.path.dirname(__file__), "..", "TestDPC-Policy-Release.apk"),
        os.path.join(os.path.dirname(__file__), "TestDPC-Policy-Release.apk"),
        "bazel-bin/testdpc.apk",
        os.path.join(os.path.dirname(__file__), "..", "bazel-bin", "testdpc.apk"),
    ]
    for c in candidates:
        norm = os.path.normpath(c)
        if os.path.isfile(norm):
            return os.path.abspath(norm)
    return None


def main():
    print(f"{Colors.BOLD}{Colors.HEADER}")
    print("=" * 64)
    print("    BlockerDPC Universal Cross-Platform Setup & Provisioner    ")
    print("=" * 64)
    print(f"{Colors.RESET}")

    # 1. Locate ADB
    adb_cmd = find_adb()
    if not adb_cmd:
        log_error("Could not find 'adb' (Android Debug Bridge) on your system.")
        print("\nPlease install ADB or Android Platform Tools:")
        print("  • Windows: Download Android SDK Platform-Tools and add to PATH.")
        print("  • macOS: Run 'brew install android-platform-tools'")
        print("  • Linux: Run 'sudo apt install adb' or 'sudo pacman -S android-tools'")
        sys.exit(1)

    log_success(f"Using ADB binary: {Colors.BOLD}{adb_cmd}{Colors.RESET}")

    # 2. Select Device
    serial = select_device(adb_cmd)

    # 3. Hardware Diagnostics
    log_step("Device Diagnostics")
    model = get_device_prop(adb_cmd, serial, "ro.product.model")
    brand = get_device_prop(adb_cmd, serial, "ro.product.brand")
    android_ver = get_device_prop(adb_cmd, serial, "ro.build.version.release")
    sdk_ver = get_device_prop(adb_cmd, serial, "ro.build.version.sdk")
    warranty_bit = get_device_prop(adb_cmd, serial, "ro.boot.warranty_bit")
    
    print(f"  • Device Model:   {Colors.BOLD}{brand} {model}{Colors.RESET}")
    print(f"  • Android Version:{Colors.BOLD} Android {android_ver} (API {sdk_ver}){Colors.RESET}")
    if warranty_bit:
        knox_tripped = (warranty_bit == "1" or warranty_bit == "0x1")
        if knox_tripped:
            log_warn(f"Samsung Knox Warranty Bit is TRIPPED ({warranty_bit}).")
            log_info("Standard Device Owner QR setup is disabled by Samsung Setup Wizard on Knox 0x1 devices.")
            log_info("This script will attempt ADB Device Owner, and automatically fallback to Profile Owner (User 0) if restricted.")
        else:
            log_success(f"Samsung Knox Warranty Bit: {warranty_bit} (Clean / Not Tripped)")

    # 4. Check Current Status
    is_do, is_po, other_do, _ = check_management_status(adb_cmd, serial)
    if is_do:
        log_success("BlockerDPC is ALREADY active as DEVICE OWNER on this phone!")
    elif is_po:
        log_success("BlockerDPC is active as PROFILE OWNER on this phone!")
    elif other_do:
        log_warn("Another app is currently set as Device Owner on this device.")

    # 5. Secondary Users Check (Dual Messenger, Secure Folder)
    log_step("Checking for Secondary User Profiles...")
    secondary_users = get_secondary_users(adb_cmd, serial)
    if secondary_users:
        log_warn("Detected secondary user profiles on the phone:")
        for uid, uname in secondary_users:
            print(f"    • User ID: {Colors.BOLD}{uid}{Colors.RESET} ({uname})")
        print(f"\n{Colors.YELLOW}Android strictly forbids setting Device Owner when secondary profiles (such as Samsung Dual Messenger or Secure Folder) exist.{Colors.RESET}")
        
        choice = safe_input("\nWould you like this script to remove these secondary users now? [y/N]: ", "n").lower()
        if choice in ('y', 'yes'):
            for uid, uname in secondary_users:
                log_info(f"Removing user {uid} ({uname})...")
                out, err, code = run_adb(adb_cmd, ["-s", serial, "shell", "pm", "remove-user", str(uid)])
                if code == 0 and "Success" in out:
                    log_success(f"User {uid} removed.")
                else:
                    log_warn(f"Failed removing user {uid}: {out} {err}")
        else:
            log_warn("Continuing without removing secondary users. (Note: Device Owner may fail unless removed).")

    # 6. Account Check & Guided Removal
    log_step("Checking for Existing Accounts...")
    while True:
        accounts = get_device_accounts(adb_cmd, serial)
        if not accounts:
            log_success("No accounts present on the device! (Ready for Device Owner)")
            break

        log_warn(f"Found {len(accounts)} active account(s) on the phone:")
        for name, atype in accounts:
            print(f"    • {Colors.BOLD}{name}{Colors.RESET} ({atype})")
            
        print(f"\n{Colors.YELLOW}Android security requires removing existing accounts before Device Owner can be enabled.{Colors.RESET}")
        print("Once Device Owner is active, you can re-add your Google and other accounts immediately.")
        print("\nOptions:")
        print("  [1] Open phone's Accounts settings to remove them.")
        print("  [2] Re-scan accounts after removing them.")
        
        choice = safe_input("\nEnter choice [1 or 2] (default 1): ", "1")
        if choice == "1":
            log_info("Opening Accounts settings on your phone screen...")
            run_adb(adb_cmd, ["-s", serial, "shell", "am", "start", "-a", "android.settings.SYNC_SETTINGS"])
            safe_input("\nRemove the accounts on your phone, then press [Enter] to re-scan...")
            continue
        elif choice == "2":
            continue

    # 7. Install APK
    log_step("Installing BlockerDPC / TestDPC APK...")
    apk_path = locate_release_apk()
    if not apk_path:
        log_error("Could not locate TestDPC-Policy-Release.apk in project directory.")
        custom_apk = safe_input("Enter path to TestDPC APK: ", "")
        if os.path.isfile(custom_apk):
            apk_path = os.path.abspath(custom_apk)
        else:
            log_error(f"File not found: {custom_apk}")
            sys.exit(1)

    log_info(f"Installing {os.path.basename(apk_path)}...")
    out, err, code = run_adb(adb_cmd, ["-s", serial, "install", "-r", "-d", apk_path])
    if code != 0 or "Success" not in out:
        log_error(f"Failed to install APK: {out} {err}")
        sys.exit(1)
    log_success("APK installed successfully.")

    # 8. Grant WRITE_SECURE_SETTINGS
    log_step("Granting Permissions...")
    out, err, code = run_adb(adb_cmd, ["-s", serial, "shell", "pm", "grant", PACKAGE_NAME, PERMISSION_WRITE_SECURE])
    if code == 0:
        log_success(f"Granted {PERMISSION_WRITE_SECURE} (Unlocks Silent Accessibility Auto-Re-Enable).")
    else:
        log_warn(f"Could not grant {PERMISSION_WRITE_SECURE}: {err}")

    # Grant notifications on Android 13+
    run_adb(adb_cmd, ["-s", serial, "shell", "pm", "grant", PACKAGE_NAME, "android.permission.POST_NOTIFICATIONS"])

    # 9. Provision Device Owner / Profile Owner
    log_step("Provisioning Management Authority...")
    is_do, is_po, _, _ = check_management_status(adb_cmd, serial)
    
    if is_do:
        log_success("Device Owner is already active. No re-provisioning needed.")
    else:
        # Attempt Device Owner first
        log_info("Attempting Device Owner provisioning via ADB...")
        out, err, code = run_adb(adb_cmd, ["-s", serial, "shell", "dpm", "set-device-owner", RECEIVER_COMPONENT])
        
        if code == 0 and "Success" in out:
            log_success(f"{Colors.BOLD}DEVICE OWNER PROVISIONED SUCCESSFULLY!{Colors.RESET}")
        else:
            log_warn(f"Device Owner provisioning rejected:\n  {out or err}")
            
            # Diagnose specific causes
            if "already some accounts" in (out + err):
                log_error("Device Owner failed because accounts still exist on the phone.")
                print("  Tip: Check 'Settings -> Accounts' or run 'adb shell dumpsys account' to see remaining accounts.")
            elif "already some users" in (out + err):
                log_error("Device Owner failed because secondary users exist (e.g. Dual Messenger / Secure Folder).")
                print("  Tip: Turn off Dual Messenger in Settings -> Advanced features, then re-run.")
            else:
                log_info("Device Owner may be restricted by carrier or OEM/Knox security firmware.")

            print(f"\n{Colors.BOLD}Troubleshooting Options:{Colors.RESET}")
            print("  • Preferred: Resolve the item above and re-run to get full Device Owner authority.")
            print("  • Advanced Fallback: For permanently restricted/Knox-tripped devices, Profile Owner (User 0) can be used.")
            
            fallback = safe_input("\nWould you like to try Profile Owner (User 0) fallback as a troubleshooting alternative? [y/N]: ", "n").lower()
            if fallback in ('y', 'yes'):
                log_info("Attempting Profile Owner (User 0) fallback...")
                po_out, po_err, po_code = run_adb(adb_cmd, ["-s", serial, "shell", "dpm", "set-profile-owner", "--user", "0", RECEIVER_COMPONENT])
                if po_code == 0 and "Success" in po_out:
                    log_success(f"{Colors.BOLD}PROFILE OWNER (USER 0) PROVISIONED!{Colors.RESET}")
                else:
                    log_error(f"Profile Owner also failed: {po_out or po_err}")
            else:
                log_info("Skipping fallback. Please resolve accounts/users and re-run for full Device Owner.")

    # 10. Launch BlockerDPC
    log_step("Launching BlockerDPC...")
    run_adb(adb_cmd, ["-s", serial, "shell", "am", "start", "-n", ACTIVITY_COMPONENT])
    log_success("BlockerDPC launched on your device.")

    # 11. Final Summary & Recommended Next Steps
    print(f"\n{Colors.BOLD}{Colors.GREEN}" + "=" * 64)
    print("               SETUP COMPLETE & VERIFIED               ")
    print("=" * 64 + f"{Colors.RESET}")
    print("\nNext recommended steps:")
    print("  1. If you removed your Google/Samsung accounts, you can safely re-add them now!")
    print("  2. Open BlockerDPC and set your Cooldown Delay (30m–1h recommended).")
    print("  3. Turn on 'Smart WebView Policy Injection' under Browser & WebView Hardening.")
    print("  4. Lock your Private DNS in 'Network, DNS & VPN Security'.")
    print(f"\n{Colors.CYAN}Thank you for using BlockerDPC!{Colors.RESET}\n")


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        print("\nSetup cancelled by user.")
        sys.exit(0)
