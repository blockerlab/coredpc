#!/usr/bin/env python3
"""
CoreDPC Universal Cross-Platform Installer & Provisioning Tool
Supports Windows, macOS, and Linux (USB Debugging & Wireless Debugging).

Features:
- Automatic ADB detection (or automatic download of official Google Platform-Tools if missing)
- USB Debugging & Wireless Debugging (Android 11+ 6-digit Pairing Code or IP:Port connection)
- Automatic download of the latest CoreDPC release APK from GitLab if not present locally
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
import hashlib
import zipfile
import argparse
import platform
import subprocess
import urllib.parse
import urllib.request

PACKAGE_NAME = "com.blockerlab.coredpc"
LEGACY_PACKAGE_NAME = "com.afwsamples.testdpc"
RECEIVER_COMPONENT = "com.blockerlab.coredpc/com.afwsamples.testdpc.DeviceAdminReceiver"
ACTIVITY_COMPONENT = "com.blockerlab.coredpc/com.afwsamples.testdpc.PolicyManagementActivity"
A11Y_SERVICE_COMPONENT = (
    "com.blockerlab.coredpc/"
    "com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService"
)
LEGACY_ACTIVITY_COMPONENT = (
    "com.afwsamples.testdpc/com.afwsamples.testdpc.PolicyManagementActivity"
)
LEGACY_A11Y_FULL = (
    "com.afwsamples.testdpc/"
    "com.afwsamples.testdpc.policy.selfcontrol.SelfControlAccessibilityService"
)
LEGACY_A11Y_SHORT = "com.afwsamples.testdpc/.policy.selfcontrol.SelfControlAccessibilityService"
PERMISSION_WRITE_SECURE = "android.permission.WRITE_SECURE_SETTINGS"
GITLAB_REPO = "blockerlab/coredpc"
GITHUB_MIRROR_REPO = "blockerlab/coredpc"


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
    if platform.system() == "Windows" and sys.stdout.isatty():
        try:
            import ctypes
            kernel32 = ctypes.windll.kernel32
            handle = kernel32.GetStdHandle(-11)
            mode = ctypes.c_ulong()
            if not kernel32.GetConsoleMode(handle, ctypes.byref(mode)) or not kernel32.SetConsoleMode(handle, mode.value | 0x0004):
                Colors.disable()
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


def safe_input(prompt="", default="", auto_default=False):
    """Reads a line of input. EOF returns the default; Ctrl+C is propagated so it can
    never be mistaken for a default answer (e.g. a default 'yes' to a destructive prompt)."""
    if auto_default:
        print(f"{prompt}{default}")
        return default
    try:
        val = input(prompt).strip()
        return val if val else default
    except EOFError:
        print()
        return default


_AUTO_YES = False


def confirm(prompt, default_yes=False):
    suffix = " [Y/n]: " if default_yes else " [y/N]: "
    ans = safe_input(prompt + suffix, "y" if default_yes else "n", auto_default=_AUTO_YES).lower()
    return ans in ("y", "yes")


COREDPC_HOME = os.path.join(os.path.expanduser("~"), ".coredpc")


def find_adb():
    """Locates the adb executable across standard OS paths or local .platform-tools."""
    adb_bin = shutil.which("adb")
    if adb_bin:
        return adb_bin

    home = os.path.expanduser("~")
    script_dir = os.path.dirname(os.path.abspath(__file__))
    exe_name = "adb.exe" if platform.system() == "Windows" else "adb"

    possible_paths = []
    for env_key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        sdk_dir = os.environ.get(env_key, "").strip()
        if sdk_dir:
            possible_paths.append(os.path.join(sdk_dir, "platform-tools", exe_name))

    possible_paths.extend([
        os.path.join(COREDPC_HOME, "platform-tools", "platform-tools", exe_name),
        os.path.join(script_dir, "platform-tools", exe_name),
        os.path.join(script_dir, ".platform-tools", "platform-tools", exe_name),
        os.path.join(os.getcwd(), "platform-tools", exe_name),
        os.path.join(os.getcwd(), ".platform-tools", "platform-tools", exe_name),
    ])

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


def download_file_with_ua(url, dest_path, timeout=180, retries=3):
    """Downloads URL cleanly with explicit User-Agent and retry logic before atomic replace."""
    if not str(url).lower().startswith("https://"):
        raise ValueError(f"Only HTTPS URLs are permitted for downloads: {url}")
    os.makedirs(os.path.dirname(os.path.abspath(dest_path)), exist_ok=True)
    tmp_path = dest_path + ".part"
    last_err = None
    for attempt in range(1, max(1, retries) + 1):
        req = urllib.request.Request(url, headers={"User-Agent": "CoreDPC-Installer/1.0"})
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp, open(tmp_path, "wb") as out:
                shutil.copyfileobj(resp, out, 65536)
            os.replace(tmp_path, dest_path)
            return True
        except Exception as e:
            last_err = e
            if os.path.isfile(tmp_path):
                try:
                    os.remove(tmp_path)
                except Exception:
                    pass
            if attempt < retries:
                time.sleep(attempt)
    raise last_err


def is_valid_zip_or_apk(path, min_bytes=100_000, require_manifest=False):
    try:
        if not os.path.isfile(path) or os.path.getsize(path) < min_bytes:
            return False
        if not zipfile.is_zipfile(path):
            return False
        if require_manifest:
            with zipfile.ZipFile(path, "r") as zf:
                return "AndroidManifest.xml" in zf.namelist()
        return True
    except Exception:
        return False


def download_portable_adb():
    """Downloads official Google Android SDK Platform-Tools if adb is missing."""
    sys_name = platform.system()
    machine = platform.machine().lower()
    if sys_name == "Linux" and any(arch in machine for arch in ("aarch64", "arm64", "armv")):
        log_warn(f"ARM Linux ({machine}) detected: Google's portable Platform-Tools zip is x86_64 only.")
        log_info("Install native ARM adb with your package manager (e.g. `sudo apt install adb` or `sudo pacman -S android-tools`).")
        return None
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
    target_dir = os.path.join(COREDPC_HOME, "platform-tools")
    os.makedirs(target_dir, exist_ok=True)
    zip_path = os.path.join(target_dir, "platform-tools.zip")

    log_info(f"Downloading official Android Platform-Tools from {url} ...")
    try:
        download_file_with_ua(url, zip_path, timeout=180, retries=3)
        if not zipfile.is_zipfile(zip_path):
            raise ValueError("Downloaded file is not a valid ZIP archive.")
        with zipfile.ZipFile(zip_path, "r") as z:
            z.extractall(target_dir)
        os.remove(zip_path)
        adb_path = os.path.join(target_dir, "platform-tools", exe_name)
        if sys_name != "Windows" and os.path.isfile(adb_path):
            os.chmod(adb_path, 0o755)
        if os.path.isfile(adb_path):
            _, err, code = run_adb(adb_path, ["version"], timeout=10)
            if code != 0 and sys_name == "Darwin" and "arm64" in machine:
                log_warn(f"Downloaded macOS adb requires Rosetta 2 ({err}).")
                log_info("Run `softwareupdate --install-rosetta --agree-to-license` or `brew install android-platform-tools`.")
                return None
            log_success(f"Downloaded portable ADB to {adb_path}")
            return adb_path
    except Exception as e:
        log_error(f"Failed downloading Platform-Tools: {e}")
    return None


def run_adb(adb_cmd, args, timeout=30):
    """Runs an adb command with timeout protection and returns (stdout, stderr, returncode)."""
    cmd = [adb_cmd] + args
    try:
        proc = subprocess.run(
            cmd,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
        )
        return proc.stdout.strip(), proc.stderr.strip(), proc.returncode
    except subprocess.TimeoutExpired:
        return "", f"ADB command timed out after {timeout}s: {' '.join(args)}", 124
    except Exception as e:
        return "", str(e), 1


def get_connected_devices(adb_cmd):
    """Returns list of (serial, status, info) tuples."""
    out, _, _ = run_adb(adb_cmd, ["devices", "-l"])
    devices = []
    for line in out.splitlines():
        line = line.strip()
        if not line or line.startswith("*") or line.startswith("List of devices"):
            continue
        parts = line.split()
        if len(parts) >= 2:
            serial = parts[0]
            status = parts[1]
            extra = " ".join(parts[2:]) if len(parts) > 2 else ""
            devices.append((serial, status, extra))
    return devices


def discover_mdns_wireless_endpoint(adb_cmd, ip_hint=None):
    """Tries `adb mdns services` to find an active _adb-tls-connect endpoint after pairing."""
    for _ in range(3):
        out, _, code = run_adb(adb_cmd, ["mdns", "services"], timeout=5)
        if code == 0 and out:
            matches = []
            for line in out.splitlines():
                if "_adb-tls-connect" in line:
                    m = re.search(r"(\d+\.\d+\.\d+\.\d+:\d+)", line)
                    if m:
                        ep = m.group(1)
                        if ip_hint and ep.startswith(f"{ip_hint}:"):
                            return ep
                        matches.append(ep)
            if matches:
                return matches[0]
        time.sleep(1)
    return None


def normalize_wireless_address(raw_addr, ip_hint=None):
    """Normalizes user-entered wireless IP/Port, handling port-only (`41567` or `:41567`) cleanly."""
    addr = (raw_addr or "").strip().replace(" ", "")
    if not addr:
        return ""
    hint_host = ip_hint.rsplit(":", 1)[0] if ip_hint and ":" in ip_hint else ip_hint
    if addr.startswith(":"):
        return f"{hint_host or '127.0.0.1'}{addr}"
    if addr.isdigit():
        if hint_host:
            return f"{hint_host}:{addr}"
        return f"127.0.0.1:{addr}"
    if ":" not in addr:
        return f"{addr}:5555"
    return addr


def setup_wireless_debugging(adb_cmd):
    """Interactive helper for Android 11+ Wireless Debugging (Pairing Code or Direct Connect)."""
    if _AUTO_YES:
        log_warn("Cannot run interactive Wireless Debugging pairing in non-interactive (-y) mode.")
        return
    log_step("Wireless Debugging Setup (Wi-Fi)")
    print("Make sure your computer and phone are connected to the SAME Wi-Fi network.")
    print("On your Android phone:")
    print("  1. Open Settings -> Developer options -> Wireless debugging (turn it ON).")
    print("  2. Tap the text 'Wireless debugging' to open its sub-menu.\n")
    print("Choose a Wireless Connection Method:")
    print("  [1] Pair New Device with 6-Digit Pairing Code (Android 11+)")
    print("  [2] Connect to Already-Paired Device (IP address & Port)")
    print("  [3] Back to USB / Device Scan")

    choice = safe_input("\nSelect option [1-3] (default 1): ", "1", auto_default=_AUTO_YES)
    if choice == "1":
        print("\nOn your phone, tap 'Pair device with pairing code'.")
        pair_addr = safe_input("Enter Pairing IP:Port shown in popup (e.g. 192.168.1.50:37123): ").replace(" ", "")
        pair_code = safe_input("Enter 6-digit Wi-Fi pairing code (e.g. 123456): ").replace(" ", "")
        ip_hint = pair_addr.rsplit(":", 1)[0] if ":" in pair_addr else None
        if pair_addr and pair_code:
            log_info(f"Pairing with {pair_addr} ...")
            out, err, code = run_adb(adb_cmd, ["pair", pair_addr, pair_code], timeout=15)
            msg = out or err
            print(f"  {msg}")
            if code == 0 and "Successfully paired" in msg:
                log_success("Device paired successfully!")
            else:
                log_warn("Pairing did not confirm success. Check IP:Port & code, and stay on the pairing popup until done.")

        mdns_ep = discover_mdns_wireless_endpoint(adb_cmd, ip_hint=ip_hint)
        if mdns_ep:
            log_info(f"Auto-discovered Wireless Debugging endpoint via mDNS: {mdns_ep}")
            c_out, c_err, c_code = run_adb(adb_cmd, ["connect", mdns_ep], timeout=15)
            c_msg = c_out or c_err
            print(f"  {c_msg}")
            if c_code == 0 and "connected" in c_msg.lower():
                return

        display_ip = ip_hint or "192.168.1.50"
        print("\nLook at the main 'Wireless debugging' screen under 'IP address & Port'")
        print(f"(Note: the Connection port is DIFFERENT from the pairing port — you can enter {display_ip}:PORT or just PORT).")
        conn_addr = normalize_wireless_address(
            safe_input(f"Enter Connection IP:Port (e.g. {display_ip}:41567): "),
            ip_hint=ip_hint,
        )
        if conn_addr:
            out, err, _ = run_adb(adb_cmd, ["connect", conn_addr], timeout=15)
            print(f"  {out or err}")
    elif choice == "2":
        conn_addr = normalize_wireless_address(
            safe_input("\nEnter Device IP:Port (e.g. 192.168.1.50:41567): ")
        )
        if conn_addr:
            out, err, _ = run_adb(adb_cmd, ["connect", conn_addr], timeout=15)
            print(f"  {out or err}")


def parse_args():
    parser = argparse.ArgumentParser(
        description="CoreDPC Universal Cross-Platform Installer & Provisioner"
    )
    parser.add_argument("--apk", help="Path to local CoreDPC APK file")
    parser.add_argument("--serial", help="ADB device serial (or IP:Port) to target")
    parser.add_argument(
        "--wireless",
        nargs="?",
        const="",
        default=None,
        help="Connect via Wireless Debugging (optionally pass IP:Port, or omit for interactive prompt)",
    )
    parser.add_argument(
        "--fdroid",
        action="store_true",
        help="Install the F-Droid / IzzyOnDroid build flavor (self-updater disabled)",
    )
    parser.add_argument(
        "--no-download",
        action="store_true",
        help="Do not download APK from GitLab if not found locally",
    )
    parser.add_argument(
        "--profile-owner",
        action="store_true",
        help="Allow falling back to Profile Owner (User 0) without extra prompt if Device Owner is blocked",
    )
    parser.add_argument(
        "-y",
        "--yes",
        action="store_true",
        help="Non-interactive mode: accept safe defaults automatically",
    )
    return parser.parse_args()


def select_device(adb_cmd, preferred_serial=None, wireless_target=None, explicit_serial=False):
    """Allows choosing USB or Wireless Debugging and returns the selected device serial."""
    log_step("Connection Mode & Device Detection")

    if wireless_target is not None:
        if wireless_target:
            addr = normalize_wireless_address(wireless_target)
            log_info(f"Connecting via Wireless Debugging to {addr} ...")
            out, err, _ = run_adb(adb_cmd, ["connect", addr], timeout=15)
            if out or err:
                print(f"  {out or err}")
        else:
            setup_wireless_debugging(adb_cmd)

    if preferred_serial and ":" in preferred_serial:
        current_active = [d[0] for d in get_connected_devices(adb_cmd) if d[1] == "device"]
        if preferred_serial not in current_active:
            run_adb(adb_cmd, ["connect", preferred_serial], timeout=15)

    devices = get_connected_devices(adb_cmd)
    active = [d for d in devices if d[1] == "device"]

    if preferred_serial:
        for serial, state, model in devices:
            if serial == preferred_serial:
                if state == "device":
                    log_success(f"Connected to device: {Colors.BOLD}{serial}{Colors.RESET} ({model})")
                    return serial
                if state == "unauthorized":
                    log_warn(f"Target device {serial} is UNAUTHORIZED. Tap 'Allow' on your phone.")
        if explicit_serial:
            log_warn(f"Requested device '{preferred_serial}' is not currently ready over ADB.")

    if not active and wireless_target is None and not _AUTO_YES:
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
            if _AUTO_YES:
                log_error("No device found in non-interactive mode. Connect a device or pass --wireless / --serial.")
                sys.exit(1)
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

        active_devices = [d for d in devices if d[1] == "device"]
        unauthorized = [d for d in devices if d[1] == "unauthorized"]
        target_unauth = preferred_serial and any(d[0] == preferred_serial for d in unauthorized)
        if unauthorized and (not active_devices or target_unauth):
            log_warn("Device detected but is UNAUTHORIZED.")
            print("Unlock your phone screen, check 'Always allow from this computer', and tap 'Allow'.")
            if _AUTO_YES:
                log_error("Device is unauthorized in non-interactive mode.")
                sys.exit(1)
            safe_input("\nPress [Enter] after approving the prompt on your phone...")
            continue

        if not active_devices:
            log_warn(f"Device found in state: {devices[0][1]}")
            if _AUTO_YES:
                log_error(f"Device not ready in non-interactive mode (state: {devices[0][1]}).")
                sys.exit(1)
            ans = safe_input("\nPress [Enter] to retry or type 'w' for Wireless Debugging: ").lower()
            if ans == "w":
                setup_wireless_debugging(adb_cmd)
            continue

        if preferred_serial:
            for serial, state, model in active_devices:
                if serial == preferred_serial:
                    log_success(f"Connected to device: {Colors.BOLD}{serial}{Colors.RESET} ({model})")
                    return serial

        if len(active_devices) == 1:
            serial = active_devices[0][0]
            log_success(f"Connected to device: {Colors.BOLD}{serial}{Colors.RESET} ({active_devices[0][2]})")
            return serial
        else:
            print("\nMultiple devices detected:")
            for i, d in enumerate(active_devices):
                print(f"  [{i + 1}] {d[0]} ({d[2]})")
            print(f"  [{len(active_devices) + 1}] Connect another device via Wireless Debugging")
            choice = safe_input("\nSelect device number (default 1): ", "1", auto_default=_AUTO_YES)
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


def _owner_packages(dumpsys_out, header_regex):
    """Returns the package names listed strictly inside the indented owner block matching header_regex."""
    pkgs = []
    lines = dumpsys_out.splitlines()
    hdr_pat = re.compile(header_regex)
    for i, line in enumerate(lines):
        m = hdr_pat.search(line)
        if not m:
            continue
        base_indent = len(line) - len(line.lstrip())
        tail = line[m.end():].strip()
        if tail.lower() == "null":
            continue
        block_lines = [tail] if tail else []
        for sub in lines[i + 1:]:
            stripped = sub.strip()
            if not stripped:
                break
            sub_indent = len(sub) - len(sub.lstrip())
            if sub_indent <= base_indent:
                break
            if stripped.lower() == "null":
                block_lines = []
                break
            block_lines.append(stripped)
        block = "\n".join(block_lines)
        pm = re.search(r"admin=ComponentInfo\{([^/\}]+)/", block) or re.search(r"package=([\w.]+)", block)
        if pm:
            pkgs.append(pm.group(1).strip())
    return pkgs


def parse_management_status_output(dumpsys_out):
    """Parses dumpsys device_policy output and returns (is_do, is_po, is_legacy_do, other_do)."""
    do_pkgs = _owner_packages(dumpsys_out or "", r"Device Owner:")
    po_pkgs = _owner_packages(dumpsys_out or "", r"Profile Owner \(User \d+\):")
    is_device_owner = PACKAGE_NAME in do_pkgs
    is_profile_owner = PACKAGE_NAME in po_pkgs
    is_legacy_do = LEGACY_PACKAGE_NAME in do_pkgs
    other_do = [p for p in do_pkgs if p not in (PACKAGE_NAME, LEGACY_PACKAGE_NAME)]
    return is_device_owner, is_profile_owner, is_legacy_do, other_do


def check_management_status(adb_cmd, serial):
    """Parses dumpsys device_policy. Only matches the package that is actually listed under the
    owner block (a plain substring check gave false positives when CoreDPC was merely an active admin,
    which caused the installer to skip the user/account checks)."""
    out, _, _ = run_adb(adb_cmd, ["-s", serial, "shell", "dumpsys", "device_policy"])
    is_device_owner, is_profile_owner, is_legacy_do, other_do = parse_management_status_output(out)
    return is_device_owner, is_profile_owner, is_legacy_do, other_do, out


def swap_accessibility_services_list(
    cur_a11y, new_service=A11Y_SERVICE_COMPONENT, legacy_pkg=LEGACY_PACKAGE_NAME
):
    """Replaces legacy com.afwsamples.testdpc A11Y entries with new_service (preserving order & other services)."""
    entries = []
    if cur_a11y:
        entries = [s.strip() for s in str(cur_a11y).split(":") if s.strip() and s.strip() != "null"]
    legacy_prefix = f"{legacy_pkg}/" if legacy_pkg else ""
    new_pkg = new_service.split("/", 1)[0] if "/" in new_service else ""
    result = []
    seen = set()
    replaced = False
    for entry in entries:
        is_legacy = bool(legacy_prefix and entry.startswith(legacy_prefix))
        is_same_target = (entry == new_service) or (
            new_pkg and entry == f"{new_pkg}/.policy.selfcontrol.SelfControlAccessibilityService"
        )
        candidate = new_service if (is_legacy or is_same_target) else entry
        if is_legacy or is_same_target:
            replaced = True
        if candidate not in seen:
            seen.add(candidate)
            result.append(candidate)
    if not replaced and new_service not in seen:
        result.append(new_service)
    return ":".join(result)


def get_installed_version_code(adb_cmd, serial, pkg):
    """Returns integer versionCode for an installed package, or 0 if not installed."""
    out, _, code = run_adb(adb_cmd, ["-s", serial, "shell", "dumpsys", "package", pkg])
    if code != 0 or not out:
        return 0
    m = re.search(r"versionCode=(\d+)", out)
    return int(m.group(1)) if m else 0


def is_package_installed_adb(adb_cmd, serial, pkg):
    out, _, code = run_adb(adb_cmd, ["-s", serial, "shell", "pm", "path", pkg])
    return code == 0 and any(l.strip().startswith("package:") for l in out.splitlines())


def compute_file_sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest().lower()


def parse_sha256sums_text(text):
    """Parses standard sha256sum manifest lines into {basename_lower: sha256_hex}."""
    digests = {}
    if not text:
        return digests
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        m = re.match(r"^([0-9a-fA-F]{64})\s+\*?(.+)$", line)
        if m:
            fname = os.path.basename(m.group(2).strip()).lower()
            if fname:
                digests[fname] = m.group(1).lower()
    return digests


def select_release_apk_and_sha256(releases, flavor="direct"):
    """Selects (apk_url, apk_name, sha256sums_url, per_file_sha256_url, rel_tag) from GitLab releases JSON."""
    if isinstance(releases, dict):
        releases = [releases]
    if not isinstance(releases, list):
        return None, None, None, None, None

    target_suffix = f"-{flavor}.apk" if flavor in ("direct", "fdroid") else None
    for rel in releases:
        if not isinstance(rel, dict) or rel.get("upcoming_release") or rel.get("draft") or rel.get("prerelease"):
            continue
        rel_tag = (rel.get("tag_name") or "").strip()
        raw_assets = rel.get("assets")
        links = []
        if isinstance(raw_assets, dict):
            links = raw_assets.get("links", [])
        elif isinstance(raw_assets, list):
            for gh_asset in raw_assets:
                if isinstance(gh_asset, dict):
                    links.append(
                        {
                            "name": gh_asset.get("name", ""),
                            "direct_asset_url": gh_asset.get("browser_download_url", ""),
                        }
                    )
        apks = []
        sha_files = {}
        sha256sums_url = None
        for link in links:
            cand = (link.get("direct_asset_url") or link.get("url") or "").strip()
            raw_name = (link.get("name") or "").strip()
            if not cand.lower().startswith("https://"):
                continue
            inferred = os.path.basename(cand.split("?")[0].split("#")[0])
            name = raw_name or inferred
            low = name.lower()
            if low == "sha256sums.txt" or inferred.lower() == "sha256sums.txt":
                sha256sums_url = sha256sums_url or cand
            elif low.endswith(".sha256") or inferred.lower().endswith(".sha256"):
                sha_files[low] = cand
            elif low.endswith(".apk") or re.search(r"\.apk($|\?)", cand, re.IGNORECASE):
                apks.append((name, cand))

        chosen = None
        if flavor == "legacy_bridge":
            for n, u in apks:
                if n.lower() == "testdpc-policy-release.apk":
                    chosen = (n, u)
                    break
        elif target_suffix:
            for n, u in apks:
                if n.lower().endswith(target_suffix):
                    chosen = (n, u)
                    break
            if not chosen and flavor == "direct":
                for n, u in apks:
                    low = n.lower()
                    if low.startswith("coredpc") and not low.endswith("-fdroid.apk") and low.endswith(".apk"):
                        chosen = (n, u)
                        break
            if not chosen:
                has_coredpc_or_multi = any(
                    n.lower().endswith("-direct.apk")
                    or n.lower().endswith("-fdroid.apk")
                    or (n.lower().startswith("coredpc") and n.lower().endswith(".apk"))
                    for n, _ in apks
                )
                if not has_coredpc_or_multi:
                    for n, u in apks:
                        if n.lower().endswith(".apk"):
                            chosen = (n, u)
                            break

        if not chosen and flavor == "direct" and rel.get("description"):
            m = re.search(
                r'((?:https://[^\s)\]"<>]+|/uploads/[^\s)\]"<>]+)\.apk)',
                rel["description"],
                re.IGNORECASE,
            )
            if m:
                found = m.group(1)
                cand = f"https://gitlab.com/{GITLAB_REPO}{found}" if found.startswith("/") else found
                if cand.lower().startswith("https://"):
                    chosen = (os.path.basename(cand.split("?")[0]), cand)

        if chosen:
            apk_name, apk_url = chosen
            per_file_sha = sha_files.get((apk_name + ".sha256").lower())
            return apk_url, apk_name, sha256sums_url, per_file_sha, rel_tag

    return None, None, None, None, None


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
    seen = set()
    in_accounts_block = False
    for line in out.splitlines():
        line_strip = line.strip()
        if line_strip.startswith("Accounts:") or line_strip.startswith("Accounts count:"):
            in_accounts_block = True
            continue
        if in_accounts_block:
            if (
                not line_strip
                or "Accounts History" in line_strip
                or "AccountId" in line_strip
                or line_strip.startswith("User UserInfo")
                or (line and not line[0].isspace())
            ):
                in_accounts_block = False
                continue
            m = re.match(r"Account\s*\{\s*name=(.+?),\s*type=([^,\}]+)\}", line_strip)
            if m:
                item = (m.group(1).strip(), m.group(2).strip())
                if item not in seen:
                    seen.add(item)
                    accounts.append(item)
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


def get_third_party_packages(adb_cmd, serial):
    """Returns the set of user-installed (non-system) packages. System apps are never auto-uninstalled:
    `pm uninstall` would only strip their updates (the account survives) or fail outright."""
    out, _, _ = run_adb(adb_cmd, ["-s", serial, "shell", "pm", "list", "packages", "-3"])
    return {l[len("package:"):].strip() for l in out.splitlines() if l.startswith("package:")}


def get_installer_package(adb_cmd, serial, pkg):
    out, _, _ = run_adb(adb_cmd, ["-s", serial, "shell", "pm", "list", "packages", "-i", pkg])
    for line in out.splitlines():
        m = re.match(r"package:(\S+)\s+installer=(\S+)", line.strip())
        if m and m.group(1) == pkg and m.group(2) not in ("null", "com.android.shell"):
            return m.group(2)
    return None


class AdbInstallVerificationGuard:
    """Temporarily pauses ADB install verification on the user's own USB/wireless-debugging
    device during voluntary Device Owner provisioning and restores the user's ORIGINAL values
    immediately afterwards."""
    KEYS = ("verifier_verify_adb_installs", "package_verifier_enable")

    def __init__(self, adb_cmd, serial):
        self.adb_cmd = adb_cmd
        self.serial = serial
        self.original = {}

    def __enter__(self):
        for key in self.KEYS:
            val, _, code = run_adb(self.adb_cmd, ["-s", self.serial, "shell", "settings", "get", "global", key])
            if code == 0:
                self.original[key] = val.strip()
                run_adb(self.adb_cmd, ["-s", self.serial, "shell", "settings", "put", "global", key, "0"])
        return self

    def __exit__(self, *exc):
        for key, val in self.original.items():
            if not val or val == "null":
                run_adb(self.adb_cmd, ["-s", self.serial, "shell", "settings", "delete", "global", key])
            else:
                run_adb(self.adb_cmd, ["-s", self.serial, "shell", "settings", "put", "global", key, val])
        return False


BACKUP_ROOT = os.path.join(os.path.expanduser("~"), ".coredpc", "backups")


class AppBackupSession:
    """Persistent on-disk record of temporarily uninstalled apps.

    The manifest is written BEFORE each uninstall, so if the installer crashes, loses the device,
    or is cancelled, the next run can still restore the apps (previously backups lived in a temp
    dir that was only restored at the very end of a successful run, and deleted even when the
    restore failed)."""

    def __init__(self, serial, path=None, data=None):
        if path is None:
            safe_serial = re.sub(r"[^A-Za-z0-9_.-]", "_", serial)
            path = os.path.join(BACKUP_ROOT, f"{safe_serial}-{time.strftime('%Y%m%d-%H%M%S')}")
        self.dir = path
        self.manifest_path = os.path.join(path, "manifest.json")
        self.data = data or {"serial": serial, "created": time.strftime("%Y-%m-%d %H:%M:%S"), "packages": {}}

    @classmethod
    def load_pending(cls, serial):
        sessions = []
        if not os.path.isdir(BACKUP_ROOT):
            return sessions
        for name in sorted(os.listdir(BACKUP_ROOT)):
            mpath = os.path.join(BACKUP_ROOT, name, "manifest.json")
            try:
                with open(mpath, "r", encoding="utf-8") as f:
                    data = json.load(f)
            except Exception:
                continue
            if data.get("serial") != serial:
                continue
            s = cls(serial, os.path.join(BACKUP_ROOT, name), data)
            if s.pending():
                sessions.append(s)
        return sessions

    def save(self):
        os.makedirs(self.dir, exist_ok=True)
        tmp = self.manifest_path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(self.data, f, indent=2)
        os.replace(tmp, self.manifest_path)

    def pending(self):
        return [p for p, i in self.data["packages"].items() if i.get("uninstalled") and not i.get("restored")]


def backup_and_uninstall_package(adb_cmd, serial, pkg, session):
    """Backs up an app's APKs (including split APKs), then uninstalls it with `-k` so the app's
    data is KEPT on the device. Uninstalling the authenticator app still makes Android drop its
    account, and reinstalling the same APK picks the preserved data back up.

    Refuses to uninstall unless every APK split was pulled successfully."""
    out, _, code = run_adb(adb_cmd, ["-s", serial, "shell", "pm", "path", pkg])
    remote_paths = [l[len("package:"):].strip() for l in out.splitlines() if l.strip().startswith("package:")]
    if code != 0 or not remote_paths:
        log_warn(f"Could not locate APK for {pkg}; skipping it (NOT uninstalled).")
        return False

    pkg_backup_dir = os.path.join(session.dir, pkg)
    os.makedirs(pkg_backup_dir, exist_ok=True)
    pulled_apks = []
    for idx, remote_path in enumerate(remote_paths):
        # Prefix with index: different splits can share a basename (e.g. multiple base.apk dirs).
        local_dest = os.path.join(pkg_backup_dir, f"{idx:02d}_{os.path.basename(remote_path)}")
        log_info(f"Backing up {pkg} ({os.path.basename(remote_path)}) ...")
        _, p_err, p_code = run_adb(adb_cmd, ["-s", serial, "pull", remote_path, local_dest], timeout=120)
        if p_code != 0 or not os.path.isfile(local_dest) or os.path.getsize(local_dest) == 0:
            log_error(f"Backup of {remote_path} failed ({p_err}). {pkg} will NOT be uninstalled.")
            return False
        pulled_apks.append(local_dest)

    session.data["packages"][pkg] = {
        "apks": pulled_apks,
        "installer": get_installer_package(adb_cmd, serial, pkg),
        "uninstalled": False,
        "restored": False,
    }
    session.save()

    log_info(f"Temporarily uninstalling {pkg} (app data kept on device) ...")
    u_out, u_err, u_code = run_adb(adb_cmd, ["-s", serial, "shell", "pm", "uninstall", "-k", pkg])
    if u_code != 0 or "Success" not in u_out:
        log_warn(f"Uninstall of {pkg} failed: {u_out} {u_err}")
        return False
    session.data["packages"][pkg]["uninstalled"] = True
    session.save()
    return True


def restore_backed_up_package(adb_cmd, serial, pkg, info):
    """Reinstalls a backed-up package (install / install-multiple), preserving the original installer
    (e.g. Play Store) so the app keeps receiving updates."""
    apk_list = [a for a in info.get("apks", []) if os.path.isfile(a)]
    if not apk_list:
        log_warn(f"No backup APKs found on disk for {pkg}. Reinstall it from Google Play (its data was kept).")
        return False
    log_info(f"Restoring {pkg} from local backup ...")
    base = ["install"] if len(apk_list) == 1 else ["install-multiple"]
    base += ["-r", "-d"]
    installer = info.get("installer")
    attempts = []
    if installer:
        attempts.append(base + ["-i", installer])
    attempts.append(base)

    out = err = ""
    for args in attempts:
        out, err, code = run_adb(adb_cmd, ["-s", serial] + args + apk_list, timeout=180)
        if code == 0 and ("Success" in out or "Success" in err):
            log_success(f"Restored {pkg} successfully.")
            return True

    combined = (out + " " + err).lower()
    if any(k in combined for k in ("deprecated_sdk", "targetsdk", "sdk version")):
        low_sdk_attempts = []
        if installer:
            low_sdk_attempts.append(base + ["--bypass-low-target-sdk-block", "-i", installer])
        low_sdk_attempts.append(base + ["--bypass-low-target-sdk-block"])
        for args in low_sdk_attempts:
            out, err, code = run_adb(adb_cmd, ["-s", serial] + args + apk_list, timeout=180)
            if code == 0 and ("Success" in out or "Success" in err):
                log_success(f"Restored {pkg} successfully.")
                return True

    log_warn(f"Could not auto-restore {pkg}: {out} {err}. Reinstall it from Google Play (its data was kept).")
    return False


def restore_session(adb_cmd, serial, session):
    """Restores every pending package; only deletes the backup when everything was restored."""
    pending = session.pending()
    if not pending:
        return True
    log_step("Restoring Temporarily Removed Apps...")
    with AdbInstallVerificationGuard(adb_cmd, serial):
        for pkg in pending:
            if restore_backed_up_package(adb_cmd, serial, pkg, session.data["packages"][pkg]):
                session.data["packages"][pkg]["restored"] = True
                session.save()
    remaining = session.pending()
    if remaining:
        log_warn(f"Some apps were not restored: {', '.join(remaining)}")
        log_warn(f"Their APK backups are kept at: {session.dir}")
        log_info("Re-run this installer to retry the restore, or reinstall them from Google Play.")
        return False
    try:
        shutil.rmtree(session.dir)
    except Exception:
        pass
    log_success("All temporarily removed apps restored; backup cleaned up.")
    return True


def _fetch_text_with_ua(url, timeout=20):
    if not str(url).lower().startswith("https://"):
        raise ValueError(f"Only HTTPS URLs are permitted: {url}")
    req = urllib.request.Request(url, headers={"User-Agent": "CoreDPC-Installer/1.0"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read().decode("utf-8", errors="replace")


def locate_or_download_apk(custom_apk=None, no_download=False, flavor="direct"):
    """Finds a local APK for the requested flavor, or fetches & SHA-256-verifies it from GitLab."""
    if custom_apk:
        expanded = os.path.abspath(os.path.expanduser(custom_apk))
        if not os.path.isfile(expanded):
            log_error(f"Specified APK file not found: {custom_apk}")
            return None
        if not is_valid_zip_or_apk(expanded, min_bytes=500_000, require_manifest=True):
            log_error(f"Specified file is not a valid signed CoreDPC APK: {expanded}")
            return None
        return expanded

    script_dir = os.path.dirname(os.path.abspath(__file__))
    project_root = os.path.dirname(script_dir)
    downloads_dir = os.path.join(COREDPC_HOME, "downloads")

    local_candidates = []
    if flavor == "legacy_bridge":
        for folder in (os.getcwd(), script_dir, project_root):
            local_candidates.append(os.path.join(folder, "TestDPC-Policy-Release.apk"))
    else:
        suffix = f"-{flavor}.apk"
        for folder in (os.getcwd(), script_dir, project_root):
            try:
                for fname in sorted(os.listdir(folder), reverse=True):
                    low = fname.lower()
                    if low.startswith("coredpc") and low.endswith(suffix):
                        local_candidates.append(os.path.join(folder, fname))
            except Exception:
                pass

    seen_paths = set()
    for c in local_candidates:
        norm = os.path.abspath(os.path.normpath(c))
        if norm in seen_paths or "bazel-bin" in norm:
            continue
        seen_paths.add(norm)
        if is_valid_zip_or_apk(norm, min_bytes=500_000, require_manifest=True):
            return norm

    if not no_download:
        log_info(f"Checking latest '{flavor}' release on gitlab.com/{GITLAB_REPO} ...")
        apk_url = None
        rel_tag = None
        sha256sums_url = None
        per_file_sha_url = None
        default_name = (
            "TestDPC-Policy-Release.apk"
            if flavor == "legacy_bridge"
            else f"CoreDPC-v9.6.0-{flavor}.apk"
        )
        apk_name = default_name
        try:
            encoded_repo = urllib.parse.quote(GITLAB_REPO, safe="")
            api_url = f"https://gitlab.com/api/v4/projects/{encoded_repo}/releases?per_page=5"
            releases = json.loads(_fetch_text_with_ua(api_url, timeout=20))
            sel_url, sel_name, sums_url, per_sha_url, sel_tag = select_release_apk_and_sha256(
                releases, flavor=flavor
            )
            if sel_url:
                apk_url = sel_url
                apk_name = sel_name or apk_name
                sha256sums_url = sums_url
                per_file_sha_url = per_sha_url
                rel_tag = sel_tag
        except Exception as e:
            log_warn(f"Could not query GitLab releases API: {e}")

        if not apk_url:
            try:
                gh_api_url = f"https://api.github.com/repos/{GITHUB_MIRROR_REPO}/releases/latest"
                log_info(f"Falling back to GitHub mirror api.github.com/repos/{GITHUB_MIRROR_REPO} ...")
                gh_rel = json.loads(_fetch_text_with_ua(gh_api_url, timeout=20))
                sel_url, sel_name, sums_url, per_sha_url, sel_tag = select_release_apk_and_sha256(
                    gh_rel, flavor=flavor
                )
                if sel_url:
                    apk_url = sel_url
                    apk_name = sel_name or apk_name
                    sha256sums_url = sums_url
                    per_file_sha_url = per_sha_url
                    rel_tag = sel_tag
            except Exception as gh_err:
                log_warn(f"Could not query GitHub releases mirror API: {gh_err}")

        cache_name = (
            apk_name
            if rel_tag
            else (
                "TestDPC-Policy-Release.apk"
                if flavor == "legacy_bridge"
                else f"CoreDPC-{flavor}-latest.apk"
            )
        )
        if rel_tag and apk_name:
            cached_tagged = os.path.join(downloads_dir, apk_name)
            if is_valid_zip_or_apk(cached_tagged, min_bytes=500_000, require_manifest=True):
                log_success(f"Using cached release APK ({rel_tag}): {cached_tagged}")
                return os.path.abspath(cached_tagged)

        expected_sha = None
        if sha256sums_url and apk_name:
            try:
                sums_map = parse_sha256sums_text(_fetch_text_with_ua(sha256sums_url, timeout=15))
                expected_sha = sums_map.get(os.path.basename(apk_name).lower())
            except Exception as e:
                log_warn(f"Could not fetch SHA256SUMS.txt: {e}")
        if not expected_sha and per_file_sha_url:
            try:
                per_map = parse_sha256sums_text(_fetch_text_with_ua(per_file_sha_url, timeout=15))
                if apk_name and os.path.basename(apk_name).lower() in per_map:
                    expected_sha = per_map[os.path.basename(apk_name).lower()]
                elif len(per_map) == 1:
                    expected_sha = next(iter(per_map.values()))
            except Exception as e:
                log_warn(f"Could not fetch .sha256 digest: {e}")

        urls_to_try = []
        if apk_url:
            urls_to_try.append((apk_url, apk_name or cache_name))
        if flavor == "legacy_bridge":
            urls_to_try.append(
                (
                    f"https://gitlab.com/{GITLAB_REPO}/-/releases/permalink/latest/downloads/TestDPC-Policy-Release.apk",
                    "TestDPC-Policy-Release.apk",
                )
            )
            urls_to_try.append(
                (
                    f"https://github.com/{GITHUB_MIRROR_REPO}/releases/latest/download/TestDPC-Policy-Release.apk",
                    "TestDPC-Policy-Release.apk",
                )
            )
        else:
            permalink_name = apk_name if (apk_name and apk_name.endswith(f"-{flavor}.apk")) else f"CoreDPC-v9.6.0-{flavor}.apk"
            urls_to_try.append(
                (
                    f"https://gitlab.com/{GITLAB_REPO}/-/releases/permalink/latest/downloads/{permalink_name}",
                    permalink_name,
                )
            )
            urls_to_try.append(
                (
                    f"https://github.com/{GITHUB_MIRROR_REPO}/releases/latest/download/CoreDPC-{flavor}.apk",
                    f"CoreDPC-{flavor}.apk",
                )
            )

        for url, raw_name in urls_to_try:
            safe_name = os.path.basename(raw_name) or cache_name
            dest = os.path.join(downloads_dir, safe_name)
            try:
                log_info(f"Downloading {safe_name} from {url} ...")
                download_file_with_ua(url, dest, timeout=180, retries=3)
                if not is_valid_zip_or_apk(dest, min_bytes=500_000, require_manifest=True):
                    log_warn(f"Downloaded file from {url} is not a valid APK; discarding.")
                    try:
                        os.remove(dest)
                    except Exception:
                        pass
                    continue
                if expected_sha:
                    actual_sha = compute_file_sha256(dest)
                    if actual_sha != expected_sha.lower():
                        log_error(
                            f"SHA-256 mismatch for {safe_name}! expected={expected_sha} actual={actual_sha}"
                        )
                        try:
                            os.remove(dest)
                        except Exception:
                            pass
                        continue
                    log_success(f"Verified SHA-256 for {safe_name}: {actual_sha[:16]}...")
                log_success(f"Downloaded {safe_name} -> {dest}")
                return os.path.abspath(dest)
            except Exception as e:
                log_warn(f"Download attempt failed ({url}): {e}")

    # Offline fallback to cached APK matching the requested flavor
    if os.path.isdir(downloads_dir):
        cached_candidates = []
        try:
            for fname in sorted(os.listdir(downloads_dir), reverse=True):
                low = fname.lower()
                if flavor == "legacy_bridge":
                    if low == "testdpc-policy-release.apk":
                        cached_candidates.append(os.path.join(downloads_dir, fname))
                elif low.startswith("coredpc") and low.endswith(f"-{flavor}.apk"):
                    cached_candidates.append(os.path.join(downloads_dir, fname))
        except Exception:
            pass
        for c in cached_candidates:
            if is_valid_zip_or_apk(c, min_bytes=500_000, require_manifest=True):
                log_info(f"Using cached APK from downloads folder: {c}")
                return os.path.abspath(c)

    if no_download:
        log_warn("Local APK not found and --no-download specified.")
    else:
        log_warn(
            "No published release APK could be downloaded automatically. "
            f"Pass --apk /path/to/CoreDPC-v*-{flavor}.apk or build locally with ./scripts/build_release_apk.sh."
        )
    return None


def offer_secondary_user_removal(adb_cmd, serial):
    """Prompts to remove secondary users. Returns True if at least one user was removed."""
    secondary_users = get_secondary_users(adb_cmd, serial)
    if not secondary_users:
        return False
    log_warn("Detected secondary user profiles (e.g. Dual Messenger, Secure Folder, Work Profile, or Guest):")
    for uid, uname in secondary_users:
        print(f"    - User ID {uid}: {uname}")
    print("Android requires removing secondary profiles before setting Device Owner.")
    print(f"{Colors.RED}WARNING: removing a profile PERMANENTLY deletes all apps and data inside it{Colors.RESET}")
    print("(e.g. Secure Folder files, Dual Messenger chats). Back them up first.")
    if not confirm("Remove these secondary user profiles now?"):
        return False
    removed = False
    for uid, uname in secondary_users:
        out, err, code = run_adb(adb_cmd, ["-s", serial, "shell", "pm", "remove-user", str(uid)])
        if code == 0 and "Success" in out:
            log_success(f"Removed User ID {uid} ({uname}).")
            removed = True
        else:
            log_warn(f"Could not remove User ID {uid} ({uname}) via ADB: {out} {err}")
            if uid in (95, 96):
                print("  -> Samsung Dual Messenger: Open Settings -> Advanced features -> Dual Messenger -> Turn off / Uninstall.")
            elif uid in (150, 151, 160):
                print("  -> Samsung Secure Folder: Open Secure Folder -> Menu (⋮) -> Settings -> More settings -> Uninstall.")
    if removed:
        for _ in range(6):
            time.sleep(1)
            if not get_secondary_users(adb_cmd, serial):
                break
    else:
        print(
            "  Tip: Secondary profiles may come from Samsung Secure Folder / Dual Messenger,\n"
            "       Xiaomi Second Space, or Android 15 Private Space. Remove those in Settings and retry."
        )
    return removed


def attempt_device_owner(adb_cmd, serial):
    out, err, code = run_adb(adb_cmd, ["-s", serial, "shell", "dpm", "set-device-owner", RECEIVER_COMPONENT])
    return (code == 0 and "Success" in out), f"{out} {err}".strip()


def handle_blocking_accounts(adb_cmd, serial, session_holder):
    """Interactive account resolution after Android has REFUSED Device Owner because of accounts.
    Returns 'retry' or 'skip'."""
    accounts = get_device_accounts(adb_cmd, serial)
    auth_map = get_authenticator_package_map(adb_cmd, serial)
    third_party = get_third_party_packages(adb_cmd, serial)

    removable = {}   # pkg -> [account names]
    manual = []      # (name, type, pkg) that must be removed in Settings
    for name, atype in accounts:
        pkg = auth_map.get(atype)
        if pkg and pkg in third_party and pkg != PACKAGE_NAME:
            removable.setdefault(pkg, []).append(f"{name} ({atype})")
        else:
            manual.append((name, atype, pkg))

    log_warn(f"Android refused Device Owner: {len(accounts)} account(s) are signed in:")
    for name, atype in accounts:
        print(f"    - {name} ({atype})")
    if manual:
        print("\nThese belong to system apps (Google / Samsung / etc.) and must be removed in")
        print("Settings -> Accounts (you can sign back in right after setup):")
        for name, atype, _ in manual:
            print(f"    - {name} ({atype})")
    if removable:
        print("\nThese are owned by user-installed apps (often HIDDEN, i.e. not shown in Settings):")
        for pkg, accs in sorted(removable.items()):
            print(f"    - {pkg}: {', '.join(accs)}")

    if not accounts:
        log_warn("Android reported accounts blocking Device Owner, though none matched the standard list.")
        print("  Tip: Check Settings -> Passwords & accounts (and Samsung/Mi/Huawei vendor accounts).")
        if _AUTO_YES:
            return "skip"
        print("\nOptions:")
        print("  [1] Open 'Accounts' settings screen on your phone now")
        print("  [R] Retry Device Owner now")
        print("  [S] Skip Device Owner (continue with partial setup)")
        c = safe_input("\nSelect (default 1): ", "1").lower()
        if c == "1":
            run_adb(adb_cmd, ["-s", serial, "shell", "am", "start", "-a", "android.settings.SYNC_SETTINGS"])
            safe_input("Remove the remaining account(s) on your phone, then press [Enter] to retry...")
            return "retry"
        if c == "r":
            return "retry"
        return "skip"

    if _AUTO_YES:
        log_warn("Blocking accounts detected in non-interactive (-y) mode; skipping automatic app removal.")
        return "skip"

    print("\nOptions:")
    print("  [1] Open 'Accounts' settings screen on your phone now (recommended for Google/System/2FA/Messenger apps)")
    if removable:
        rec = " (recommended for simple apps)" if not manual else ""
        print(f"  [2] Temporarily uninstall the user apps above{rec} (APKs backed up, app files kept via `pm uninstall -k`),")
        print("      then retry Device Owner and automatically reinstall them afterwards")
    print("  [R] Retry Device Owner now")
    print("  [S] Skip Device Owner (continue with partial setup)")
    default_opt = "1"
    c = safe_input(f"\nSelect (default {default_opt}): ", default_opt).lower()

    if c == "1":
        run_adb(adb_cmd, ["-s", serial, "shell", "am", "start", "-a", "android.settings.SYNC_SETTINGS"])
        safe_input("\nRemove the listed accounts on your phone, then press [Enter] to retry...")
        return "retry"
    if c == "2" and removable:
        print(f"\nThis will temporarily uninstall: {', '.join(sorted(removable))}")
        print("  - APKs are backed up to your computer first (nothing is uninstalled if a backup fails).")
        print("  - Uses `pm uninstall -k` to keep `/data/user/0/<pkg>` files, BUT note that Android resets")
        print("    hardware Keystore encryption keys on uninstall (so apps like Signal, WhatsApp, or 2FA")
        print("    authenticators may require restoring from backup / re-signing in; removing accounts in")
        print("    Settings -> Accounts is safer for those apps, and Android 14+ may reject `-k` on some apps).")
        print(f"  - If anything goes wrong, re-run this installer to restore them (backups: {BACKUP_ROOT}).")
        if not confirm("Proceed?"):
            return "retry"
        if session_holder[0] is None:
            session_holder[0] = AppBackupSession(serial)
        any_removed = False
        for pkg in sorted(removable):
            if backup_and_uninstall_package(adb_cmd, serial, pkg, session_holder[0]):
                any_removed = True
        if any_removed:
            time.sleep(2)  # give AccountManager time to purge the accounts
        return "retry"
    if c == "s":
        return "skip"
    return "retry"


def provision_device_owner(adb_cmd, serial, session_holder, allow_profile_owner=False):
    """Tries Device Owner FIRST and only touches users/accounts when Android actually refuses.
    (Some accounts are allowed by Android and don't block provisioning, so nothing is removed
    unnecessarily.) Returns True if CoreDPC is Device Owner."""
    log_step("Provisioning Device Owner Authority...")
    for _ in range(10):
        ok, msg = attempt_device_owner(adb_cmd, serial)
        if ok:
            log_success("DEVICE OWNER PROVISIONED SUCCESSFULLY!")
            return True
        log_warn(f"Device Owner command returned: {msg}")
        low = msg.lower()
        if "already set" in low or "device owner is already" in low:
            log_error("A Device Owner is already set on this device. It must be removed before CoreDPC can take over.")
            return False
        if "profile owner" in low:
            log_warn("A Profile Owner is already set on this user, so Device Owner cannot be set via ADB.")
            return False
        if "accounts" in low:
            if handle_blocking_accounts(adb_cmd, serial, session_holder) == "skip":
                break
            continue
        if "users" in low:
            if offer_secondary_user_removal(adb_cmd, serial):
                continue
            log_error("Secondary users/profiles still exist. Remove Dual Apps / Secure Folder / Guest user and re-run.")
            break
        if any(k in low for k in ("securityexception", "neither user", "not allowed", "permission")):
            print("\nOEM security restriction detected while running `dpm set-device-owner`:")
            print("  - Xiaomi/Redmi/Poco: Enable Developer Options -> 'USB debugging (Security settings)'")
            print("                       and turn OFF 'Turn on system optimization' (MIUI optimization).")
            print("  - Oppo/OnePlus/Realme: Enable Developer Options -> 'Disable permission monitoring'.")
            print("  - Vivo/iQOO: Enable Developer Options -> 'USB debugging (security settings)'.")
            if not _AUTO_YES:
                print("\nOptions:")
                print("  [R] Retry Device Owner after toggling the setting")
                print("  [S] Skip (continue with partial setup)")
                c = safe_input("\nSelect (default R): ", "r").lower()
                if c == "r":
                    continue
                return False
            break

        break
    else:
        log_error("Giving up on Device Owner after repeated attempts.")

    # Rare fallback: only attempt Profile Owner when explicitly requested via --profile-owner
    # (e.g. secondary managed work profile or Headless System User Mode devices).
    if allow_profile_owner:
        cur_user, _, _ = run_adb(adb_cmd, ["-s", serial, "shell", "am", "get-current-user"])
        target_user = cur_user.strip() if cur_user.strip().isdigit() else "0"
        log_info(f"Attempting rare Profile Owner fallback on User {target_user} (--profile-owner)...")
        po_out, po_err, po_code = run_adb(
            adb_cmd, ["-s", serial, "shell", "dpm", "set-profile-owner", "--user", target_user, RECEIVER_COMPONENT]
        )
        if po_code == 0 and "Success" in po_out:
            log_success(f"PROFILE OWNER (USER {target_user}) PROVISIONED!")
        else:
            log_error(f"Profile Owner failed (note: standard Android phones disallow Profile Owner on User 0): {po_out or po_err}")
    return False


def install_apk_with_recovery(adb_cmd, serial, apk_path, sdk_int, is_do, is_po, other_do, is_xiaomi, is_oppo_group):
    """Installs CoreDPC APK, handling API 21-22 `-g` fallback, signature mismatches, and OEM install blocks."""
    for _attempt in range(3):
        install_args = ["-s", serial, "install", "-r", "-d"] + (["-g"] if sdk_int >= 23 else []) + [apk_path]
        with AdbInstallVerificationGuard(adb_cmd, serial):
            out, err, code = run_adb(adb_cmd, install_args, timeout=120)
            if (code != 0 or "Success" not in out) and sdk_int >= 23:
                low_check = (out + " " + err).lower()
                if "unknown option" in low_check or "illegalargument" in low_check:
                    out, err, code = run_adb(adb_cmd, ["-s", serial, "install", "-r", "-d", apk_path], timeout=120)

        if code == 0 and "Success" in out:
            return True

        msg = f"{out} {err}".strip()
        log_warn(f"APK installation attempt returned: {msg}")
        if ("INSTALL_FAILED_UPDATE_INCOMPATIBLE" in msg or "signatures do not match" in msg.lower()) and not (is_do or is_po or other_do):
            if confirm("Existing CoreDPC build uses a different signing key. Uninstall it cleanly and reinstall?", default_yes=True):
                run_adb(adb_cmd, ["-s", serial, "uninstall", PACKAGE_NAME], timeout=30)
                continue
        if "INSTALL_FAILED_USER_RESTRICTED" in msg or "INSTALL_FAILED_ABORTED" in msg:
            print("  Install was blocked on the phone:")
            if is_xiaomi:
                print("  - Xiaomi: Enable Developer Options -> 'Install via USB' and accept any phone popup.")
            elif is_oppo_group:
                print("  - Oppo/OnePlus/Realme: Enable Developer Options -> 'Disable permission monitoring'.")
            else:
                print("  - Check your phone screen for an install/Play Protect confirmation prompt.")
            if not _AUTO_YES and confirm("Retry APK installation now?", default_yes=True):
                continue
        break
    return False


def main():
    global _AUTO_YES
    args = parse_args()
    _AUTO_YES = args.yes

    print(f"{Colors.BOLD}{Colors.HEADER}")
    print("=" * 68)
    print("      CoreDPC Universal Cross-Platform Installer & Provisioner      ")
    print("=" * 68)
    print(f"{Colors.RESET}")

    # 1. Locate or Download ADB
    adb_cmd = find_adb()
    if not adb_cmd:
        log_warn("Could not find 'adb' (Android Debug Bridge) in your system PATH.")
        if confirm("Would you like this installer to download portable ADB automatically?", default_yes=True):
            adb_cmd = download_portable_adb()
        if not adb_cmd:
            log_error("ADB is required to continue. Please install Android Platform-Tools and re-run.")
            sys.exit(1)

    log_success(f"Using ADB binary: {Colors.BOLD}{adb_cmd}{Colors.RESET}")
    run_adb(adb_cmd, ["start-server"], timeout=15)

    # 2. Select Device (USB or Wireless Debugging)
    serial = select_device(
        adb_cmd,
        preferred_serial=args.serial or os.environ.get("ANDROID_SERIAL"),
        wireless_target=args.wireless,
        explicit_serial=bool(args.serial),
    )

    # 2b. Restore apps left uninstalled by a previous interrupted run
    for old in AppBackupSession.load_pending(serial):
        log_warn(f"A previous run left these apps uninstalled: {', '.join(old.pending())}")
        if confirm("Restore them now?", default_yes=True):
            restore_session(adb_cmd, serial, old)

    # 3. Hardware & OEM Diagnostics
    log_step("Device & OEM Diagnostics")
    model = get_device_prop(adb_cmd, serial, "ro.product.model")
    brand = get_device_prop(adb_cmd, serial, "ro.product.brand")
    manufacturer = get_device_prop(adb_cmd, serial, "ro.product.manufacturer")
    android_ver = get_device_prop(adb_cmd, serial, "ro.build.version.release")
    sdk_ver = get_device_prop(adb_cmd, serial, "ro.build.version.sdk")
    sdk_int = int(sdk_ver) if sdk_ver.isdigit() else 30
    warranty_bit = get_device_prop(adb_cmd, serial, "ro.boot.warranty_bit")

    print(f"  - Device Model:    {Colors.BOLD}{brand} {model}{Colors.RESET}")
    print(f"  - Android Version: {Colors.BOLD}Android {android_ver} (API {sdk_ver}){Colors.RESET}")

    vendor_blob = (brand + " " + manufacturer).lower()
    is_xiaomi = any(k in vendor_blob for k in ("xiaomi", "redmi", "poco"))
    is_oppo_group = any(k in vendor_blob for k in ("oppo", "oneplus", "realme"))
    is_vivo = any(k in vendor_blob for k in ("vivo", "iqoo"))

    if is_xiaomi:
        log_warn("Xiaomi / Redmi / Poco (MIUI / HyperOS) device detected.")
        print("  Important on Xiaomi devices:")
        print("  1. In Developer Options, enable 'USB debugging (Security settings)' and 'Install via USB'.")
        print("  2. Scroll to the bottom of Developer Options and turn OFF 'Turn on system optimization' (MIUI optimization).")
    elif is_oppo_group:
        log_warn("Oppo / OnePlus / Realme device detected.")
        print("  Important: In Developer Options, enable 'Disable permission monitoring' before setup.")
    elif is_vivo:
        log_warn("Vivo / iQOO device detected.")
        print("  Important: In Developer Options, enable 'USB debugging (security settings)' before setup.")

    if warranty_bit:
        knox_tripped = warranty_bit in ("1", "0x1")
        if knox_tripped:
            log_info(f"Samsung Knox Warranty Bit: {warranty_bit} (Tripped — standard Android Device Owner still works normally).")
        else:
            log_success(f"Samsung Knox Warranty Bit: {warranty_bit} (Intact)")

def grant_coredpc_adb_permissions(adb_cmd, serial, sdk_int, is_xiaomi=False, is_vivo=False, is_oppo_group=False):
    """Grants special ADB permissions and battery optimization whitelist to com.blockerlab.coredpc."""
    _, err, code = run_adb(adb_cmd, ["-s", serial, "shell", "pm", "grant", PACKAGE_NAME, PERMISSION_WRITE_SECURE])
    wss_ok = code == 0
    if wss_ok:
        log_success("Granted WRITE_SECURE_SETTINGS (enables silent <5ms Accessibility auto-recovery).")
    else:
        log_warn(f"Could not grant WRITE_SECURE_SETTINGS: {err}")
        if is_xiaomi or is_vivo:
            print("  Tip: Enable 'USB debugging (Security settings)' in Developer Options and re-run.")
        elif is_oppo_group:
            print("  Tip: Enable 'Disable permission monitoring' in Developer Options and re-run.")

    _, _, code = run_adb(adb_cmd, ["-s", serial, "shell", "appops", "set", PACKAGE_NAME, "GET_USAGE_STATS", "allow"])
    if code == 0:
        log_success("Granted Usage Access (GET_USAGE_STATS) for Daily Quotas & Focus Auto-Detect.")

    _, _, rcode = run_adb(adb_cmd, ["-s", serial, "shell", "appops", "set", PACKAGE_NAME, "ACCESS_RESTRICTED_SETTINGS", "allow"])
    if rcode == 0:
        log_success("Allowed Restricted Settings (ACCESS_RESTRICTED_SETTINGS) for Android 13+ guards.")
    run_adb(adb_cmd, ["-s", serial, "shell", "appops", "set", PACKAGE_NAME, "SYSTEM_ALERT_WINDOW", "allow"])

    _, _, code = run_adb(adb_cmd, ["-s", serial, "shell", "dumpsys", "deviceidle", "whitelist", f"+{PACKAGE_NAME}"])
    if code == 0:
        log_success("Added CoreDPC to Doze / Battery Optimization whitelist.")

    if sdk_int >= 33:
        run_adb(adb_cmd, ["-s", serial, "shell", "pm", "grant", PACKAGE_NAME, "android.permission.POST_NOTIFICATIONS"])
    return wss_ok


def ensure_accessibility_service_swapped(adb_cmd, serial):
    """Enables com.blockerlab.coredpc Accessibility Service and removes any stale com.afwsamples.testdpc entry."""
    cur_a11y, a11y_err, get_code = run_adb(
        adb_cmd, ["-s", serial, "shell", "settings", "get", "secure", "enabled_accessibility_services"]
    )
    if get_code != 0:
        log_warn(
            f"Could not read enabled_accessibility_services ({a11y_err or 'ADB error'}); "
            "skipping automatic update to avoid overwriting existing services."
        )
        return False
    new_a11y = swap_accessibility_services_list(cur_a11y)
    a11y_code = 0
    if new_a11y != (cur_a11y or "").strip():
        _, _, a11y_code = run_adb(
            adb_cmd, ["-s", serial, "shell", "settings", "put", "secure", "enabled_accessibility_services", new_a11y]
        )
    if a11y_code == 0:
        run_adb(adb_cmd, ["-s", serial, "shell", "settings", "put", "secure", "accessibility_enabled", "1"])
        log_success("Enabled CoreDPC Accessibility Guard service (and cleaned any legacy entry).")
        return True
    log_warn("Could not enable the Accessibility Guard automatically; enable it in Settings -> Accessibility.")
    return False


def offer_legacy_uninstall_if_present(adb_cmd, serial):
    """If com.afwsamples.testdpc is still installed after migration, offers to uninstall it cleanly."""
    if not is_package_installed_adb(adb_cmd, serial, LEGACY_PACKAGE_NAME):
        return
    print(f"\nLegacy CoreDPC ({LEGACY_PACKAGE_NAME}) is still installed on the device.")
    if confirm(f"Uninstall legacy {LEGACY_PACKAGE_NAME} cleanly now?", default_yes=True):
        out, err, code = run_adb(adb_cmd, ["-s", serial, "uninstall", LEGACY_PACKAGE_NAME], timeout=30)
        if code == 0 and "Success" in (out or "Success"):
            log_success(f"Uninstalled legacy {LEGACY_PACKAGE_NAME}.")
        else:
            log_warn(f"Could not uninstall {LEGACY_PACKAGE_NAME}: {out} {err}")


def handle_legacy_device_owner_migration(
    adb_cmd, serial, sdk_int, flavor, custom_apk, no_download, is_xiaomi, is_oppo_group, is_vivo
):
    """Scenario 1: com.afwsamples.testdpc is currently Device Owner -> seamless zero-wipe migration."""
    log_step(f"Legacy CoreDPC Device Owner Detected ({LEGACY_PACKAGE_NAME})")
    print("CoreDPC moved permanently to package ID 'com.blockerlab.coredpc' (for IzzyOnDroid / F-Droid support).")
    if sdk_int < 28:
        log_warn(f"Device runs Android API {sdk_int} (< 28 / Android 9), which does not support OS transferOwnership.")
        print("\nTo migrate on Android 7/8:")
        print("  1. Open legacy CoreDPC -> Export Policy Backup JSON.")
        print("  2. Remove Device Owner cleanly in Settings/DPC.")
        print("  3. Re-run this installer to provision 'com.blockerlab.coredpc'.")
        print("  4. Import your Policy Backup JSON into the new app.")
        return

    print("Good news: on Android 9+, all policies, blocklists, schedules & active locks transfer seamlessly")
    print("via Android's official Device Owner transferOwnership API with ZERO factory reset.\n")

    apk_path = locate_or_download_apk(custom_apk=custom_apk, no_download=no_download, flavor=flavor)
    while not apk_path:
        if _AUTO_YES:
            log_error("CoreDPC APK not found and cannot prompt in non-interactive mode.")
            sys.exit(1)
        user_apk = safe_input("Enter path to new CoreDPC APK file: ").strip().strip('"').strip("'")
        expanded = os.path.abspath(os.path.expanduser(user_apk)) if user_apk else ""
        if expanded and is_valid_zip_or_apk(expanded, min_bytes=500_000, require_manifest=True):
            apk_path = expanded
        else:
            log_error(f"Valid CoreDPC APK not found at: {user_apk or '(empty)'}")

    log_info(f"Installing new {PACKAGE_NAME} APK side-by-side ({os.path.basename(apk_path)}) ...")
    if not install_apk_with_recovery(adb_cmd, serial, apk_path, sdk_int, False, False, True, is_xiaomi, is_oppo_group):
        log_error("Failed installing new CoreDPC APK side-by-side.")
        sys.exit(1)

    grant_coredpc_adb_permissions(adb_cmd, serial, sdk_int, is_xiaomi, is_vivo, is_oppo_group)

    legacy_vc = get_installed_version_code(adb_cmd, serial, LEGACY_PACKAGE_NAME)
    if legacy_vc < 9100:
        log_info(f"Upgrading legacy {LEGACY_PACKAGE_NAME} (versionCode={legacy_vc}) to v9.1.0+ Migration Bridge...")
        bridge_apk = locate_or_download_apk(custom_apk=None, no_download=no_download, flavor="legacy_bridge")
        if bridge_apk:
            if not install_apk_with_recovery(adb_cmd, serial, bridge_apk, sdk_int, True, False, False, is_xiaomi, is_oppo_group):
                log_warn("Could not upgrade legacy app to Bridge APK over ADB; use the in-app updater on the phone.")
        else:
            log_warn("Bridge APK not found locally or online; update legacy CoreDPC in-app first if prompted.")

    log_step("Opening 1-Tap Migration Wizard on Phone...")
    run_adb(
        adb_cmd,
        [
            "-s",
            serial,
            "shell",
            "am",
            "start",
            "-n",
            LEGACY_ACTIVITY_COMPONENT,
            "--es",
            "coredpc_quick_action",
            "open_migration",
        ],
    )
    print("\nOn your phone screen, tap 'Migrate Automatically Now' -> confirm 1-tap Transfer Ownership.")
    log_info("Waiting up to 120s for Device Owner transfer to com.blockerlab.coredpc ...")

    migrated = False
    deadline = time.time() + 120
    while time.time() < deadline:
        cur_do, _, _, _, _ = check_management_status(adb_cmd, serial)
        if cur_do:
            migrated = True
            break
        time.sleep(2)

    if migrated:
        log_success(f"Device Owner successfully transferred to {PACKAGE_NAME}!")
        wss_ok = grant_coredpc_adb_permissions(adb_cmd, serial, sdk_int, is_xiaomi, is_vivo, is_oppo_group)
        a11y_ok = ensure_accessibility_service_swapped(adb_cmd, serial)
        run_adb(adb_cmd, ["-s", serial, "shell", "am", "start", "-n", ACTIVITY_COMPONENT])
        offer_legacy_uninstall_if_present(adb_cmd, serial)
        print(f"\n{Colors.BOLD}{Colors.GREEN}" + "=" * 68)
        print("           COREDPC MIGRATION COMPLETE & VERIFIED                  ")
        print("=" * 68 + f"{Colors.RESET}")
        print(f"  - Device Owner:          {PACKAGE_NAME}")
        print(f"  - Accessibility Guard:   {'Swapped & Enabled' if a11y_ok else 'Pending manual enable'}")
        print(f"  - WRITE_SECURE_SETTINGS: {'Granted' if wss_ok else 'Pending'}\n")
    else:
        log_warn("Timed out waiting for Transfer Ownership completion on the phone.")
        print("Complete the 1-tap transfer on your phone, then re-run this script to finish permissions & cleanup.")


def main():
    global _AUTO_YES
    args = parse_args()
    _AUTO_YES = args.yes
    flavor = "fdroid" if args.fdroid else "direct"

    print(f"{Colors.BOLD}{Colors.HEADER}")
    print("=" * 68)
    print("      CoreDPC Universal Cross-Platform Installer & Provisioner      ")
    print("=" * 68)
    print(f"{Colors.RESET}")

    # 1. Locate or Download ADB
    adb_cmd = find_adb()
    if not adb_cmd:
        log_warn("Could not find 'adb' (Android Debug Bridge) in your system PATH.")
        if confirm("Would you like this installer to download portable ADB automatically?", default_yes=True):
            adb_cmd = download_portable_adb()
        if not adb_cmd:
            log_error("ADB is required to continue. Please install Android Platform-Tools and re-run.")
            sys.exit(1)

    log_success(f"Using ADB binary: {Colors.BOLD}{adb_cmd}{Colors.RESET}")
    run_adb(adb_cmd, ["start-server"], timeout=15)

    # 2. Select Device (USB or Wireless Debugging)
    serial = select_device(
        adb_cmd,
        preferred_serial=args.serial or os.environ.get("ANDROID_SERIAL"),
        wireless_target=args.wireless,
        explicit_serial=bool(args.serial),
    )

    # 2b. Restore apps left uninstalled by a previous interrupted run
    for old in AppBackupSession.load_pending(serial):
        log_warn(f"A previous run left these apps uninstalled: {', '.join(old.pending())}")
        if confirm("Restore them now?", default_yes=True):
            restore_session(adb_cmd, serial, old)

    # 3. Hardware & OEM Diagnostics
    log_step("Device & OEM Diagnostics")
    model = get_device_prop(adb_cmd, serial, "ro.product.model")
    brand = get_device_prop(adb_cmd, serial, "ro.product.brand")
    manufacturer = get_device_prop(adb_cmd, serial, "ro.product.manufacturer")
    android_ver = get_device_prop(adb_cmd, serial, "ro.build.version.release")
    sdk_ver = get_device_prop(adb_cmd, serial, "ro.build.version.sdk")
    sdk_int = int(sdk_ver) if sdk_ver.isdigit() else 30
    warranty_bit = get_device_prop(adb_cmd, serial, "ro.boot.warranty_bit")

    print(f"  - Device Model:    {Colors.BOLD}{brand} {model}{Colors.RESET}")
    print(f"  - Android Version: {Colors.BOLD}Android {android_ver} (API {sdk_ver}){Colors.RESET}")

    vendor_blob = (brand + " " + manufacturer).lower()
    is_xiaomi = any(k in vendor_blob for k in ("xiaomi", "redmi", "poco"))
    is_oppo_group = any(k in vendor_blob for k in ("oppo", "oneplus", "realme"))
    is_vivo = any(k in vendor_blob for k in ("vivo", "iqoo"))

    if is_xiaomi:
        log_warn("Xiaomi / Redmi / Poco (MIUI / HyperOS) device detected.")
        print("  Important on Xiaomi devices:")
        print("  1. In Developer Options, enable 'USB debugging (Security settings)' and 'Install via USB'.")
        print("  2. Scroll to the bottom of Developer Options and turn OFF 'Turn on system optimization' (MIUI optimization).")
    elif is_oppo_group:
        log_warn("Oppo / OnePlus / Realme device detected.")
        print("  Important: In Developer Options, enable 'Disable permission monitoring' before setup.")
    elif is_vivo:
        log_warn("Vivo / iQOO device detected.")
        print("  Important: In Developer Options, enable 'USB debugging (security settings)' before setup.")

    if warranty_bit:
        knox_tripped = warranty_bit in ("1", "0x1")
        if knox_tripped:
            log_info(f"Samsung Knox Warranty Bit: {warranty_bit} (Tripped — standard Android Device Owner still works normally).")
        else:
            log_success(f"Samsung Knox Warranty Bit: {warranty_bit} (Intact)")

    # 4. Check Existing Management Status
    is_do, is_po, is_legacy_do, other_do, _ = check_management_status(adb_cmd, serial)
    if is_legacy_do and not is_do:
        handle_legacy_device_owner_migration(
            adb_cmd,
            serial,
            sdk_int,
            flavor,
            args.apk,
            args.no_download,
            is_xiaomi,
            is_oppo_group,
            is_vivo,
        )
        return
    if is_do:
        log_success(f"CoreDPC ({PACKAGE_NAME}) is ALREADY active as DEVICE OWNER on this device.")
    elif is_po:
        log_success(f"CoreDPC ({PACKAGE_NAME}) is currently active as PROFILE OWNER on this device.")
    elif other_do:
        log_warn(f"Another application ({', '.join(other_do)}) is currently set as Device Owner on this device.")
        log_warn("CoreDPC cannot become Device Owner until it is removed; no accounts/apps will be touched.")

    # 5. Locate & install the CoreDPC APK BEFORE anything destructive happens
    log_step("Installing CoreDPC APK...")
    apk_path = locate_or_download_apk(custom_apk=args.apk, no_download=args.no_download, flavor=flavor)
    while not apk_path:
        if _AUTO_YES:
            log_error("CoreDPC APK not found and cannot prompt in non-interactive mode.")
            sys.exit(1)
        custom_apk = safe_input("Enter path to CoreDPC APK file: ").strip().strip('"').strip("'")
        expanded = os.path.abspath(os.path.expanduser(custom_apk)) if custom_apk else ""
        if expanded and is_valid_zip_or_apk(expanded, min_bytes=500_000, require_manifest=True):
            apk_path = expanded
        else:
            log_error(f"Valid CoreDPC APK not found at: {custom_apk or '(empty)'}")

    log_info(f"Installing {os.path.basename(apk_path)} ...")
    if not install_apk_with_recovery(adb_cmd, serial, apk_path, sdk_int, is_do, is_po, other_do, is_xiaomi, is_oppo_group):
        log_error("APK installation failed.")
        sys.exit(1)
    log_success("CoreDPC APK installed successfully.")

    # 6. Provision Device Owner (apps temporarily removed are ALWAYS restored, even on error / Ctrl+C)
    session_holder = [None]
    if is_po:
        log_info("CoreDPC is already Profile Owner on User 0; skipping Device Owner step and updating permissions.")
    elif not is_do and not other_do:
        try:
            provision_device_owner(
                adb_cmd, serial, session_holder, allow_profile_owner=args.profile_owner
            )
        except KeyboardInterrupt:
            print("\nCancelled. Restoring any temporarily removed apps before exiting...")
            raise
        finally:
            if session_holder[0] is not None:
                restore_session(adb_cmd, serial, session_holder[0])

    # 7. Grant Special Permissions & Enable Accessibility Guard
    log_step("Granting System & Anti-Tamper Permissions...")
    wss_ok = grant_coredpc_adb_permissions(
        adb_cmd, serial, sdk_int, is_xiaomi=is_xiaomi, is_vivo=is_vivo, is_oppo_group=is_oppo_group
    )
    a11y_ok = ensure_accessibility_service_swapped(adb_cmd, serial)

    # 8. Launch CoreDPC
    log_step("Launching CoreDPC...")
    run_adb(adb_cmd, ["-s", serial, "shell", "am", "start", "-n", ACTIVITY_COMPONENT])
    log_success("CoreDPC is now open on your phone.")

    if is_do:
        offer_legacy_uninstall_if_present(adb_cmd, serial)

    # Final Verification
    final_is_do, final_is_po, _, _, _ = check_management_status(adb_cmd, serial)
    if final_is_do:
        print(f"\n{Colors.BOLD}{Colors.GREEN}" + "=" * 68)
        print("                 COREDPC SETUP COMPLETE & VERIFIED                  ")
        print("=" * 68 + f"{Colors.RESET}")
        print("\nNext Steps:")
        print("  1. Re-add your Google or other accounts in Settings -> Accounts (and sign back in to any reinstalled apps).")
        print("  2. Configure your filters, DNS, and apps in CoreDPC (keep delay at 0m or 5m while testing).")
        print("  3. Once verified, increase your Cooldown Delay (e.g. 1 hour to 24 hours).\n")
    elif final_is_po:
        print(f"\n{Colors.BOLD}{Colors.GREEN}" + "=" * 68)
        print("           COREDPC PROFILE OWNER SETUP COMPLETE & VERIFIED          ")
        print("=" * 68 + f"{Colors.RESET}")
        print("\nStatus:")
        print("  - Management Mode: Profile Owner (User 0)")
        print(f"  - Accessibility Guard Service: {'Enabled' if a11y_ok else 'NOT enabled'}")
        print(f"  - WRITE_SECURE_SETTINGS: {'Granted' if wss_ok else 'NOT granted'}")
        print("\nNote: Most CoreDPC shields, DNS/URL filters, and Accessibility Guards work in Profile Owner mode.\n")
    else:
        print(f"\n{Colors.BOLD}{Colors.YELLOW}" + "=" * 68)
        print("       COREDPC INSTALLED (PARTIAL SETUP - DEVICE OWNER PENDING)     ")
        print("=" * 68 + f"{Colors.RESET}")
        print("\nStatus:")
        print("  - CoreDPC APK: Installed")
        print(f"  - Accessibility Guard Service: {'Enabled' if a11y_ok else 'NOT enabled'}")
        print(f"  - WRITE_SECURE_SETTINGS: {'Granted' if wss_ok else 'NOT granted'}")
        if other_do:
            print("  - Device Owner Authority: PENDING (another app is already Device Owner)")
        else:
            print("  - Device Owner Authority: PENDING (blocked by accounts or secondary users)")
        print("\nTo complete full Device Owner activation (tamper-proofing & package suspension):")
        print("  1. Open Settings -> Accounts on your phone and temporarily remove remaining accounts.")
        print("  2. Re-run this script to provision Device Owner in 1 second.")
        print("  3. Sign right back into your accounts immediately after.\n")


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        print("\nSetup cancelled by user.")
        sys.exit(130)
