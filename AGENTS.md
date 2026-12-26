# CoreDPC for Android — Agent Rules

## 1. Local-Only CI & Zero GitLab Compute
- Run all checks, tests, builds, signing, and release packaging locally:
  - Python & shell checks: `python3 -m unittest -v scripts/test_install_coredpc.py` and `bash -n scripts/*.sh`
  - Local Bazel tests & signed APK release build: `bash ./scripts/build_release_apk.sh` (or reproducible local OrbStack/Docker build on macOS 26 Tahoe with host-only signing: `bash ./scripts/build-release-docker-local.sh`)
  - Local GitLab release publishing (macOS Keychain token, zero CI): `bash ./scripts/publish-release-local.sh`
- Keep `.gitlab-ci.yml` guarded by `workflow: rules:` so branch pushes, tag pushes, and merge requests never trigger GitLab pipelines automatically. Only allow explicit manual Web UI runs with `COREDPC_ALLOW_GITLAB_CI="true"`.
- Never add automatic triggers, untagged jobs, or `saas-*` runner tags.
- Do **not** pass `-o ci.skip` when pushing to GitLab (it creates grey "skipped" pipeline entries). GitLab CI/CD Pipelines are disabled at the project level (`builds_access_level: disabled`) and `.gitlab-ci.yml` already blocks automatic runs cleanly; continuous integration runs for free on GitHub Actions (`.github/workflows/ci.yml`).
- Publish releases locally by building, signing, checksumming, and uploading assets via API/CLI directly.

## 2. CoreDPC UX & Information Architecture Anti-Bloat Law
1. **Single Home Rule:** Every screen, action, or setting has one primary entry point. Never duplicate top-level tab destinations as Dashboard tiles, nor duplicate the same setting across Settings and Shields hubs.
2. **Dashboard = Live Triage, Not a Launcher:** Home tab contains only (a) a compact live status/health header, (b) `Needs Attention` / active cards (migration, authority warning, pending cooldowns, active Focus/Kiosk session — hidden when empty/inactive), and (c) `Recent Activity` (live blocked events preview with 1-tap drill-down to the full Blocked Events Log) plus essential non-tab quick tools.
3. **Subtraction Before Addition:** When adding UI, explicitly state what existing UI it replaces or merges into, or fold power controls under a collapsed `Advanced` section (`setInitialExpandedChildrenCount`).
4. **Progressive Disclosure & Neutral Copy:** Keep default screens effortless (1–2 taps for the 90% case) while collapsing advanced/raw controls until opened. Keep all UI, strings, and docs calm, neutral, and free of stigmatizing recovery jargon.
