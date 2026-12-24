# CoreDPC for Android — Agent Rules

## Local-Only CI & Zero GitLab Compute
- Run all checks, tests, builds, signing, and release packaging locally:
  - Python & shell checks: `python3 -m unittest -v scripts/test_install_coredpc.py` and `bash -n scripts/*.sh`
  - Local Bazel tests & signed APK release build: `bash ./scripts/build_release_apk.sh` (or reproducible local OrbStack/Docker build on macOS 26 Tahoe with host-only signing: `bash ./scripts/build-release-docker-local.sh`)
  - Local GitLab release publishing (macOS Keychain token, zero CI): `bash ./scripts/publish-release-local.sh`
- Keep `.gitlab-ci.yml` guarded by `workflow: rules:` so branch pushes, tag pushes, and merge requests never trigger GitLab pipelines automatically. Only allow explicit manual Web UI runs with `COREDPC_ALLOW_GITLAB_CI="true"`.
- Never add automatic triggers, untagged jobs, or `saas-*` runner tags.
- Always pass `-o ci.skip` when pushing branches or tags to GitLab (`git push -o ci.skip ...`) unless explicitly asked to trigger CI.
- Publish releases locally by building, signing, checksumming, and uploading assets via API/CLI directly.
