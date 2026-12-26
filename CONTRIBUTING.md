# Contributing to CoreDPC for Android

Thank you for contributing to CoreDPC! All contributions are licensed under the **Apache License 2.0**.

## Local Verification (Required Before Opening a PR)

```console
bazel test \
  //:PendingChangeTest \
  //:AppQuotaManagerTest \
  //:PanicLockManagerTest \
  //:NfcTagLockManagerTest \
  //:AccountabilityAlertManagerTest \
  //:BooleanParserTest \
  //:StringParserTest \
  --test_output=errors
bazel build //:testdpc_lib
python3 -m unittest -v scripts/test_install_coredpc.py
bash -n scripts/*.sh
```

## Engineering Principles

1. **Zero Telemetry:** Never add analytics, ad SDKs, crash uploaders, or cloud tracking.
2. **Pure-JDK Helpers:** Keep testable helpers (`BrowserExtensionHelper`, `PortableWebRulesHelper`, `AppInboxHelper`) free of Android framework calls so Bazel `java_test` runs cleanly.
3. **Anti-Bloat UX Law:** Single primary home per setting, live triage Dashboard (cards hidden when empty), collapsed Advanced sections, and calm neutral copy.
4. **Local-Only Release Security:** Free GitHub Actions CI runs tests and builds on every push/PR. Release APKs are built, signed, and checksummed locally.
5. **Cross-Platform Parity:** Keep `coreveto-web-rules` JSON v1 compatible across Android, macOS, and Windows.

## Submitting Changes

Open a pull request against `main` on [GitHub](https://github.com/blockerlab/coredpc) or merge request on [GitLab](https://gitlab.com/blockerlab/coredpc).
