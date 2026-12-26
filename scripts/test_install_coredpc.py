#!/usr/bin/env python3
"""Unit tests for scripts/install_coredpc.py migration and release helpers."""

import os
import sys
import unittest

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
if SCRIPT_DIR not in sys.path:
    sys.path.insert(0, SCRIPT_DIR)

import install_coredpc as ic  # noqa: E402


class InstallCoredpcTest(unittest.TestCase):
    def test_parse_management_status_output_new_legacy_other_and_none(self):
        new_do = """
Current Device Policy Manager state:
  Device Owner:
    admin=ComponentInfo{com.blockerlab.coredpc/com.afwsamples.testdpc.DeviceAdminReceiver}
    name=CoreDPC
"""
        self.assertEqual(
            ic.parse_management_status_output(new_do),
            (True, False, False, []),
        )

        legacy_do = """
Current Device Policy Manager state:
  Device Owner:
    admin=ComponentInfo{com.afwsamples.testdpc/com.afwsamples.testdpc.DeviceAdminReceiver}
    name=TestDPC
"""
        self.assertEqual(
            ic.parse_management_status_output(legacy_do),
            (False, False, True, []),
        )

        other_do = """
Current Device Policy Manager state:
  Device Owner:
    admin=ComponentInfo{com.example.otherdpc/.AdminReceiver}
"""
        self.assertEqual(
            ic.parse_management_status_output(other_do),
            (False, False, False, ["com.example.otherdpc"]),
        )

        empty_do = """
Current Device Policy Manager state:
  Device Owner: null
"""
        self.assertEqual(
            ic.parse_management_status_output(empty_do),
            (False, False, False, []),
        )

    def test_swap_accessibility_services_list_preserves_other_services_and_dedups(self):
        alarmy = "com.urbandroid.sleep/.SleepAccessibilityService"
        self.assertEqual(
            ic.swap_accessibility_services_list(
                f"{alarmy}:{ic.LEGACY_A11Y_FULL}"
            ),
            f"{alarmy}:{ic.A11Y_SERVICE_COMPONENT}",
        )
        self.assertEqual(
            ic.swap_accessibility_services_list(
                f"{ic.LEGACY_A11Y_SHORT}:{alarmy}:{ic.A11Y_SERVICE_COMPONENT}"
            ),
            f"{ic.A11Y_SERVICE_COMPONENT}:{alarmy}",
        )
        self.assertEqual(
            ic.swap_accessibility_services_list("null"),
            ic.A11Y_SERVICE_COMPONENT,
        )
        self.assertEqual(
            ic.swap_accessibility_services_list(""),
            ic.A11Y_SERVICE_COMPONENT,
        )

    def test_select_release_apk_and_parse_sha256sums(self):
        # Simulated v9.1.0 GitLab API response (links in id DESC order)
        releases = [
            {
                "tag_name": "v9.1.0",
                "upcoming_release": False,
                "assets": {
                    "links": [
                        {
                            "name": "SHA256SUMS.txt",
                            "direct_asset_url": "https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/SHA256SUMS.txt",
                        },
                        {
                            "name": "CoreDPC-v9.1.0-fdroid.apk",
                            "direct_asset_url": "https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/CoreDPC-v9.1.0-fdroid.apk",
                        },
                        {
                            "name": "CoreDPC-v9.1.0-direct.apk",
                            "direct_asset_url": "https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/CoreDPC-v9.1.0-direct.apk",
                        },
                        {
                            "name": "TestDPC-Policy-Release.apk.sha256",
                            "direct_asset_url": "https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/TestDPC-Policy-Release.apk.sha256",
                        },
                        {
                            "name": "TestDPC-Policy-Release.apk",
                            "direct_asset_url": "https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/TestDPC-Policy-Release.apk",
                        },
                    ]
                },
            }
        ]

        direct_sel = ic.select_release_apk_and_sha256(releases, flavor="direct")
        self.assertEqual(direct_sel[1], "CoreDPC-v9.1.0-direct.apk")
        self.assertTrue(direct_sel[2].endswith("/SHA256SUMS.txt"))
        self.assertIsNone(direct_sel[3])
        self.assertEqual(direct_sel[4], "v9.1.0")

        fdroid_sel = ic.select_release_apk_and_sha256(releases, flavor="fdroid")
        self.assertEqual(fdroid_sel[1], "CoreDPC-v9.1.0-fdroid.apk")
        self.assertTrue(fdroid_sel[2].endswith("/SHA256SUMS.txt"))

        bridge_sel = ic.select_release_apk_and_sha256(releases, flavor="legacy_bridge")
        self.assertEqual(bridge_sel[1], "TestDPC-Policy-Release.apk")
        self.assertTrue(bridge_sel[3].endswith("/TestDPC-Policy-Release.apk.sha256"))

        sums = ic.parse_sha256sums_text(
            "a" * 64 + "  CoreDPC-v9.1.0-direct.apk\n"
            + "B" * 64 + " *./CoreDPC-v9.1.0-fdroid.apk\n"
        )
        self.assertEqual(sums["coredpc-v9.1.0-direct.apk"], "a" * 64)
        self.assertEqual(sums["coredpc-v9.1.0-fdroid.apk"], "b" * 64)

        # Cleaned 2-APK GitLab release (no -fdroid.apk; bridge under other last)
        cleaned_releases = [
            {
                "tag_name": "v9.1.0",
                "upcoming_release": False,
                "assets": {
                    "links": [
                        {
                            "name": "SHA256SUMS.txt",
                            "direct_asset_url": "https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/SHA256SUMS.txt",
                        },
                        {
                            "name": "CoreDPC-v9.1.0-direct.apk",
                            "direct_asset_url": "https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/CoreDPC-v9.1.0-direct.apk",
                        },
                        {
                            "name": "TestDPC-Policy-Release.apk.sha256",
                            "direct_asset_url": "https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/TestDPC-Policy-Release.apk.sha256",
                        },
                        {
                            "name": "TestDPC-Policy-Release.apk",
                            "direct_asset_url": "https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.0/downloads/TestDPC-Policy-Release.apk",
                        },
                    ]
                },
            }
        ]
        cleaned_direct = ic.select_release_apk_and_sha256(cleaned_releases, flavor="direct")
        self.assertEqual(cleaned_direct[1], "CoreDPC-v9.1.0-direct.apk")
        cleaned_bridge = ic.select_release_apk_and_sha256(cleaned_releases, flavor="legacy_bridge")
        self.assertEqual(cleaned_bridge[1], "TestDPC-Policy-Release.apk")

        # Forward compatibility: plain CoreDPC-v9.1.1.apk alongside bridge picks CoreDPC-v9.1.1.apk
        plain_releases = [
            {
                "tag_name": "v9.1.1",
                "upcoming_release": False,
                "assets": {
                    "links": [
                        {
                            "name": "SHA256SUMS.txt",
                            "direct_asset_url": "https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.1/downloads/SHA256SUMS.txt",
                        },
                        {
                            "name": "CoreDPC-v9.1.1.apk",
                            "direct_asset_url": "https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.1/downloads/CoreDPC-v9.1.1.apk",
                        },
                        {
                            "name": "TestDPC-Policy-Release.apk",
                            "direct_asset_url": "https://gitlab.com/blockerlab/coredpc/-/releases/v9.1.1/downloads/TestDPC-Policy-Release.apk",
                        },
                    ]
                },
            }
        ]
        plain_direct = ic.select_release_apk_and_sha256(plain_releases, flavor="direct")
        self.assertEqual(plain_direct[1], "CoreDPC-v9.1.1.apk")

        # GitHub mirror releases/latest JSON format (assets list with browser_download_url)
        gh_release = {
            "tag_name": "v9.3.0",
            "draft": False,
            "prerelease": False,
            "assets": [
                {
                    "name": "SHA256SUMS.txt",
                    "browser_download_url": "https://github.com/blockerlab/coredpc/releases/download/v9.3.0/SHA256SUMS.txt",
                },
                {
                    "name": "CoreDPC-v9.3.0-direct.apk",
                    "browser_download_url": "https://github.com/blockerlab/coredpc/releases/download/v9.3.0/CoreDPC-v9.3.0-direct.apk",
                },
                {
                    "name": "TestDPC-Policy-Release.apk",
                    "browser_download_url": "https://github.com/blockerlab/coredpc/releases/download/v9.3.0/TestDPC-Policy-Release.apk",
                },
            ],
        }
        gh_direct = ic.select_release_apk_and_sha256(gh_release, flavor="direct")
        self.assertEqual(gh_direct[1], "CoreDPC-v9.3.0-direct.apk")
        self.assertIn("github.com/blockerlab/coredpc", gh_direct[0])
        self.assertIn("SHA256SUMS.txt", gh_direct[2])
        self.assertEqual(gh_direct[4], "v9.3.0")


if __name__ == "__main__":
    unittest.main()
