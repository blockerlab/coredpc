# Security Policy

## Project Scope & Transparency

**CoreDPC for Android** (`com.blockerlab.coredpc`) is an **Apache License 2.0**, 100% local, voluntary self-control and parental-control Device Policy Controller (Device Owner) published by **Blocker Lab** (https://blockerlab.com).

- **Zero telemetry, zero analytics, zero cloud accounts:** DNS checks, Accessibility keyword scanning, usage quotas, and Device Owner policies run locally on the user's device.
- **Explicit user consent & provisioning:** Device Owner mode can only be activated voluntarily on the user's own device via USB/Wireless Debugging (`adb`), factory-reset QR provisioning, or in-tree installer scripts.
- **Verified APK releases:** Verify every release APK against `SHA256SUMS.txt` and the official release signing certificate SHA-256:
  `d50cd497d34fbed49aca05e1a6650ba27a721a54a707c1af0e265a6cde3512b5`

## Official Distribution Mirrors

- **Primary Source & Releases (GitLab):** https://gitlab.com/blockerlab/coredpc
- **Official Mirror (GitHub):** https://github.com/blockerlab/coredpc

Releases are built, signed, and checksummed locally and mirrored identically to both repositories.

## Reporting a Vulnerability

Please report security vulnerabilities or tamper-bypass bugs privately to **support@blockerlab.com** (or open a confidential issue on GitLab: https://gitlab.com/blockerlab/coredpc/-/issues).
