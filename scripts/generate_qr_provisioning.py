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
import socket
import sys

try:
    import qrcode
except ImportError:
    qrcode = None

PACKAGE_NAME = "com.afwsamples.testdpc"
RECEIVER_NAME = "com.afwsamples.testdpc.DeviceAdminReceiver"
COMPONENT_NAME = f"{PACKAGE_NAME}/{RECEIVER_NAME}"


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


def build_provisioning_dict(download_url, checksum, wifi_ssid=None, wifi_password=None, wifi_security="WPA"):
    """Construct Android Enterprise standard provisioning bundle."""
    payload = {
        "android.app.extra.PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME": COMPONENT_NAME,
        "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION": download_url,
        "android.app.extra.PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM": checksum,
        "android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED": True,
        "android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE": {}
    }

    if wifi_ssid:
        payload["android.app.extra.PROVISIONING_WIFI_SSID"] = wifi_ssid
        if wifi_security:
            payload["android.app.extra.PROVISIONING_WIFI_SECURITY_TYPE"] = wifi_security
        if wifi_password:
            payload["android.app.extra.PROVISIONING_WIFI_PASSWORD"] = wifi_password

    return payload


def main():
    parser = argparse.ArgumentParser(description="Generate Android Enterprise QR code for BlockerDPC provisioning.")
    parser.add_argument("--apk", default="TestDPC-Policy-Release.apk", help="Path to signed APK")
    parser.add_argument("--url", default=None, help="Direct download URL for APK (e.g. GitLab Releases URL)")
    parser.add_argument("--wifi-ssid", default=None, help="Wi-Fi SSID for device auto-connect")
    parser.add_argument("--wifi-pass", default=None, help="Wi-Fi Password for device auto-connect")
    parser.add_argument("--wifi-sec", default="WPA", choices=["WPA", "WEP", "NONE"], help="Wi-Fi Security type")
    parser.add_argument("--output-png", default="provisioning_qr.png", help="Path to save QR image")
    parser.add_argument("--output-json", default="provisioning_payload.json", help="Path to save JSON payload")
    parser.add_argument("--serve", action="store_true", help="Spin up local web server to host APK for local Wi-Fi provisioning")
    parser.add_argument("--port", type=int, default=8080, help="Port for local server")

    args = parser.parse_args()

    if not os.path.exists(args.apk):
        print(f"Error: APK not found at {args.apk}")
        sys.exit(1)

    checksum = compute_apk_sha256(args.apk)
    apk_filename = os.path.basename(args.apk)

    if args.url:
        download_url = args.url
    elif args.serve:
        local_ip = get_local_ip()
        download_url = f"http://{local_ip}:{args.port}/{apk_filename}"
    else:
        # Default placeholder pointing to standard GitLab release permalink pattern
        download_url = f"https://gitlab.com/blockerguy/coredpc/-/releases/permalink/latest/downloads/{apk_filename}"

    payload = build_provisioning_dict(
        download_url=download_url,
        checksum=checksum,
        wifi_ssid=args.wifi_ssid,
        wifi_password=args.wifi_pass,
        wifi_security=args.wifi_sec
    )

    json_str = json.dumps(payload, indent=2)

    with open(args.output_json, "w") as f:
        f.write(json_str)

    compact_json = json.dumps(payload, separators=(',', ':'))

    print("=" * 60)
    print("ANDROID ENTERPRISE DEVICE OWNER PROVISIONING")
    print("=" * 60)
    print(f"APK Path:     {args.apk}")
    print(f"SHA-256 Hash: {checksum}")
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
        import http.server
        import socketserver

        apk_dir = os.path.dirname(os.path.abspath(args.apk))
        os.chdir(apk_dir)

        Handler = http.server.SimpleHTTPRequestHandler
        with socketserver.TCPServer(("", args.port), Handler) as httpd:
            print("\n" + "=" * 60)
            print(f"LOCAL PROVISIONING SERVER ACTIVE AT: http://{get_local_ip()}:{args.port}/")
            print("Keep this terminal open while provisioning.")
            print("1. Factory reset target Android device.")
            print("2. At 'Welcome / Hi there' screen, tap blank space 6 times.")
            print(f"3. Scan {args.output_png} from your screen.")
            print("=" * 60)
            try:
                httpd.serve_forever()
            except KeyboardInterrupt:
                print("\nServer stopped.")


if __name__ == "__main__":
    main()
