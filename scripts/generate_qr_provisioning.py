#!/usr/bin/env python3
"""
Android Enterprise Device Owner QR Code Provisioning Generator
Generates the official Android Enterprise QR payload for provisioning CoreDPC
directly on a factory-reset device (6-tap welcome screen).
"""

import argparse
import base64
import hashlib
import json
import os
import re
import socket
import subprocess
import sys
import urllib.parse

try:
    import qrcode
except ImportError:
    qrcode = None

PACKAGE_NAME = "com.blockerlab.coredpc"
RECEIVER_NAME = "com.afwsamples.testdpc.DeviceAdminReceiver"
COMPONENT_NAME = f"{PACKAGE_NAME}/{RECEIVER_NAME}"
DEFAULT_SIGNATURE_CHECKSUM = "1QzUl9NPvtSaygXhpmULonpyGlSnB8GvDiZabN41ErU"


def get_local_ip():
    """Find local network IP address."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        # doesn't need to be reachable
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
    except Exception:
        ip = "127.0.0.1"
    finally:
        s.close()
    return ip


def compute_apk_sha256(apk_path):
    """Compute standard Android Enterprise URL-safe base64 SHA-256 checksum."""
    h = hashlib.sha256()
    with open(apk_path, "rb") as f:
        while chunk := f.read(65536):
            h.update(chunk)
    # Android Enterprise expects URL-safe base64 without padding
    return base64.urlsafe_b64encode(h.digest()).decode("ascii").rstrip("=")


def compute_apk_signature_checksum(apk_path):
    """Extract signing certificate SHA-256 as unpadded URL-safe base64 when tools are available."""
    for cmd in (
        ["apksigner", "verify", "--print-certs", apk_path],
        ["keytool", "-printcert", "-jarfile", apk_path],
    ):
        try:
            proc = subprocess.run(cmd, capture_output=True, text=True, timeout=15)
            if proc.returncode == 0:
                m = re.search(r"SHA-?256(?:\s+digest)?:\s*([0-9a-fA-F:]{64,95})", proc.stdout)
                if m:
                    hex_clean = m.group(1).replace(":", "").strip()
                    if len(hex_clean) == 64:
                        return base64.urlsafe_b64encode(bytes.fromhex(hex_clean)).decode("ascii").rstrip("=")
        except Exception:
            continue
    return None


def build_provisioning_dict(
    download_url,
    package_checksum=None,
    signature_checksum=None,
    wifi_ssid=None,
    wifi_password=None,
    wifi_security="WPA",
):
    """Construct Android Enterprise standard provisioning bundle."""
    payload = {
        "android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME": COMPONENT_NAME,
        "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION": download_url,
        "android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED": True,
        "android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE": {},
    }

    if signature_checksum:
        payload["android.app.extra.PROVISIONING_DEVICE_ADMIN_SIGNATURE_CHECKSUM"] = (
            signature_checksum.rstrip("=")
        )
    if package_checksum:
        payload["android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM"] = (
            package_checksum.rstrip("=")
        )

    if wifi_ssid:
        payload["android.app.extra.PROVISIONING_WIFI_SSID"] = wifi_ssid
        if wifi_security:
            payload["android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE"] = wifi_security
        if wifi_password:
            payload["android.app.extra.PROVISIONING_WIFI_PASSWORD"] = wifi_password

    return payload


def serve_single_apk(apk_path, port, output_png):
    """Serve ONLY the single target APK file without exposing its parent directory."""
    import http.server
    import socketserver

    apk_abs_path = os.path.abspath(apk_path)
    apk_filename = os.path.basename(apk_abs_path)
    expected_path = f"/{apk_filename}"

    class SingleApkHandler(http.server.BaseHTTPRequestHandler):
        def _serve_apk(self, send_body):
            req_path = urllib.parse.urlsplit(self.path).path
            if req_path != expected_path:
                self.send_error(404, "Not Found")
                return
            try:
                file_size = os.path.getsize(apk_abs_path)
                self.send_response(200)
                self.send_header("Content-Type", "application/vnd.android.package-archive")
                self.send_header("Content-Length", str(file_size))
                self.send_header("Content-Disposition", f'attachment; filename="{apk_filename}"')
                self.end_headers()
                if send_body:
                    with open(apk_abs_path, "rb") as f:
                        while chunk := f.read(65536):
                            self.wfile.write(chunk)
            except OSError:
                self.send_error(404, "Not Found")

        def do_GET(self):
            self._serve_apk(send_body=True)

        def do_HEAD(self):
            self._serve_apk(send_body=False)

    class ReusableTCPServer(socketserver.TCPServer):
        allow_reuse_address = True

    with ReusableTCPServer(("", port), SingleApkHandler) as httpd:
        print("\n" + "=" * 60)
        print(f"LOCAL PROVISIONING SERVER ACTIVE AT: http://{get_local_ip()}:{port}{expected_path}")
        print("Keep this terminal open while provisioning.")
        print("1. Factory reset target Android device.")
        print("2. At 'Welcome / Hi there' screen, tap blank space 6 times.")
        print(f"3. Scan {output_png} from your screen.")
        print("=" * 60)
        try:
            httpd.serve_forever()
        except KeyboardInterrupt:
            print("\nServer stopped.")


def find_default_apk(flavor="direct"):
    script_dir = os.path.dirname(os.path.abspath(__file__))
    project_root = os.path.dirname(script_dir)
    suffix = f"-{flavor}.apk"
    for folder in (os.getcwd(), project_root, script_dir):
        try:
            matches = sorted(
                (f for f in os.listdir(folder) if f.startswith("CoreDPC-") and f.endswith(suffix)),
                reverse=True,
            )
            if matches:
                return os.path.join(folder, matches[0])
        except OSError:
            pass
    return f"CoreDPC-v9.4.0-{flavor}.apk"


def main():
    parser = argparse.ArgumentParser(description="Generate Android Enterprise QR code for CoreDPC provisioning.")
    parser.add_argument("--flavor", default="direct", choices=["direct", "fdroid"], help="APK flavor to reference when --apk is omitted")
    parser.add_argument("--apk", default=None, help="Path to signed APK (defaults to CoreDPC-v*-<flavor>.apk)")
    parser.add_argument("--url", default=None, help="Direct download URL for APK (e.g. GitLab Releases URL)")
    parser.add_argument("--signature-checksum", default=None, help="Override unpadded URL-safe base64 SHA-256 of signing certificate")
    parser.add_argument("--wifi-ssid", default=None, help="Wi-Fi SSID for device auto-connect")
    parser.add_argument("--wifi-pass", default=None, help="Wi-Fi Password for device auto-connect")
    parser.add_argument("--wifi-sec", default="WPA", choices=["WPA", "WEP", "NONE"], help="Wi-Fi Security type")
    parser.add_argument("--output-png", default="provisioning_qr.png", help="Path to save QR image")
    parser.add_argument("--output-json", default="provisioning_payload.json", help="Path to save JSON payload")
    parser.add_argument("--serve", action="store_true", help="Spin up local web server to host APK for local Wi-Fi provisioning")
    parser.add_argument("--port", type=int, default=8080, help="Port for local server")

    args = parser.parse_args()

    apk_path = args.apk or find_default_apk(args.flavor)
    apk_filename = os.path.basename(apk_path)

    if args.url:
        download_url = args.url
    elif args.serve:
        local_ip = get_local_ip()
        download_url = f"http://{local_ip}:{args.port}/{apk_filename}"
    else:
        # Use versionless permalink alias so QR codes remain valid across future releases.
        download_url = f"https://gitlab.com/blockerlab/coredpc/-/releases/permalink/latest/downloads/CoreDPC-{args.flavor}.apk"

    is_permalink_latest = "/permalink/latest/" in download_url
    apk_exists = os.path.exists(apk_path)

    if args.serve and not apk_exists:
        print(f"Error: APK not found at {apk_path}")
        sys.exit(1)
    if not is_permalink_latest and not apk_exists:
        print(f"Error: APK not found at {apk_path}")
        sys.exit(1)

    package_checksum = None
    signature_checksum = args.signature_checksum.rstrip("=") if args.signature_checksum else None

    if is_permalink_latest:
        # Omit PACKAGE_CHECKSUM for floating /permalink/latest/ URLs so QR remains valid across releases.
        if not signature_checksum and apk_exists:
            signature_checksum = compute_apk_signature_checksum(apk_path)
        if not signature_checksum:
            signature_checksum = DEFAULT_SIGNATURE_CHECKSUM
    else:
        package_checksum = compute_apk_sha256(apk_path)

    payload = build_provisioning_dict(
        download_url=download_url,
        package_checksum=package_checksum,
        signature_checksum=signature_checksum,
        wifi_ssid=args.wifi_ssid,
        wifi_password=args.wifi_pass,
        wifi_security=args.wifi_sec,
    )

    json_str = json.dumps(payload, indent=2)

    with open(args.output_json, "w") as f:
        f.write(json_str)

    compact_json = json.dumps(payload, separators=(',', ':'))

    print("=" * 60)
    print("ANDROID ENTERPRISE DEVICE OWNER PROVISIONING")
    print("=" * 60)
    print(f"APK Path:     {apk_path if apk_exists else '(not required for permalink)'}")
    if package_checksum:
        print(f"Package Hash: {package_checksum}")
    if signature_checksum:
        print(f"Signer Hash:  {signature_checksum}")
    print(f"Download URL: {download_url}")
    print(f"Component:    {COMPONENT_NAME}")
    print("-" * 60)
    print("PROVISIONING JSON PAYLOAD:")
    print(json_str)
    print("=" * 60)

    if qrcode:
        qr = qrcode.QRCode(
            version=None,
            error_correction=qrcode.constants.ERROR_CORRECT_M,
            box_size=10,
            border=4,
        )
        qr.add_data(compact_json)
        qr.make(fit=True)

        img = qr.make_image(fill_color="black", back_color="white")
        img.save(args.output_png)
        print(f"✓ QR Code saved as image to: {os.path.abspath(args.output_png)}")

        print("\nASCII QR Code (scan directly from terminal if wide enough):")
        qr.print_ascii(invert=True)
    else:
        print("Note: 'qrcode' Python library not found. Saved JSON payload only.")

    if args.serve:
        serve_single_apk(apk_path, args.port, args.output_png)


if __name__ == "__main__":
    main()
