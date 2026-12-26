# Security Policy

## Supported Versions

| Version | Supported |
| :--- | :---: |
| Latest `CoreDPC` release (`com.blockerlab.coredpc`) | Yes |
| Legacy `com.afwsamples.testdpc` (`v9.0.x`) | Migration bridge only |

## Zero-Telemetry & Source Transparency

CoreDPC is open source under the **Apache License 2.0** and contains **zero** analytics, advertising, or crash-reporting SDKs. All Device Owner policies, DNS rules, Accessibility checks, and quotas run locally on-device.

## Official Distribution Channels & APK Verification

Only download CoreDPC from official Blocker Lab repositories:
- **Primary (GitLab):** https://gitlab.com/blockerlab/coredpc/-/releases
- **Mirror (GitHub):** https://github.com/blockerlab/coredpc/releases

Verify every APK against `SHA256SUMS.txt` and the official release signing certificate SHA-256:

```console
sha256sum -c SHA256SUMS.txt
apksigner verify --verbose --print-certs CoreDPC-v<version>-direct.apk
```

Expected certificate SHA-256:
```text
d50cd497d34fbed49aca05e1a6650ba27a721a54a707c1af0e265a6cde3512b5
```

## Threat Model & Non-Goals

- **In scope:** Preventing impulsive uninstalls, browser/DNS/Settings bypasses, new-browser installs, embedded WebView/Custom Tab escapes, and unauthorized resets during active cooldowns.
- **Out of scope:** Physical hardware flashing (recovery/fastboot wipe) or compromised device firmware.

## Reporting a Vulnerability

Please report security issues privately before public disclosure:
- Email: `support@blockerlab.com`
- Or open a **confidential issue** on [GitLab](https://gitlab.com/blockerlab/coredpc/-/issues)
