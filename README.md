# Colab Workspace (Android) — Phase 1 feasibility prototype

Unofficial Android client for Google Colab. **Not affiliated with or endorsed by Google.**

This repository currently contains **only the Phase 1 feasibility prototype** described in
`COLAB_ANDROID_BUILD_PLAN.md`. It exists to answer three questions on a real device before any
full product work:

1. Can a native Android browser engine sign in to Google and open desktop Colab?
2. Can the Colab editor load a notebook, run cells, interrupt, and mount Drive?
3. Can a notebook keep making progress while the screen is off, and for how long?

The prototype deliberately does **not** claim uninterrupted execution, does not use a foreground
service, and never handles credentials, cookies, or TLS bypasses.

## Current gate status

| Check | Result |
|---|---|
| Debug build | **PASS** (`assembleDebug`) |
| Unit tests | **PASS** (55 tests) |
| Android Lint | **PASS** (0 errors, 21 warnings) |
| Installs and launches on device | **PASS** — Android 13 (API 33) test device |
| Desktop Colab landing page renders in GeckoView | **PASS** |
| Google sign-in page renders (no immediate unsupported-browser block) | **PASS** |
| Actual Google login completed | **IN PROGRESS / user action required** |
| Colab editor, run cell, run all, interrupt | **NOT RUN** |
| Drive mount | **NOT RUN** |
| Screen-off 30 min / 2 h with independent checkpoint | **NOT RUN** |
| Network switching, renderer crash, process death | **NOT RUN** |

**Phase 1 gate: not yet passed.** See [`docs/FEASIBILITY.md`](docs/FEASIBILITY.md) and
[`docs/TEST_MATRIX.md`](docs/TEST_MATRIX.md). No device result is claimed unless it was actually
observed.

## Engine choice

The prototype uses **GeckoView 162.0.20261214154921** with desktop user-agent and desktop viewport
modes. A test-only WebView activity and an “Open in Chrome” path exist purely for comparison, so a
sign-in failure can be attributed to the engine rather than to the account.

## Build

Requirements:

- JDK 21
- Android SDK platform **37.2** and build-tools **37.0.0** (the current AndroidX/Compose releases
  require compileSdk ≥ 37.1). `targetSdk` remains **36** as specified.
- `local.properties` with `sdk.dir=...`
- The packaged GeckoView native libraries support `arm64-v8a` (phones), `armeabi-v7a` (32-bit ARM),
  and `x86_64` (emulators). Release builds produce one small APK per ABI plus a universal APK.

```bash
./gradlew --no-daemon lintDebug testDebugUnitTest assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`

Install on a connected device:

```bash
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.colabworkspace/.MainActivity
```

## Release signing

Release builds are signed with the project's permanent signing key. Credentials are never
committed: copy `keystore.properties.example` to `keystore.properties` (git-ignored) and fill it
in, or set `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and
`ANDROID_KEY_PASSWORD` in the environment. Then build:

```bash
./gradlew --no-daemon assembleRelease
```

Release APKs under `app/build/outputs/apk/release/`:

- `app-arm64-v8a-release.apk` — 64-bit ARM phones (smallest, recommended)
- `app-armeabi-v7a-release.apk` — 32-bit ARM devices
- `app-x86_64-release.apk` — x86_64 emulators
- `app-universal-release.apk` — all ABIs, for devices with an unknown architecture

Each APK contains only its own ABI's GeckoView native libraries (except the universal APK), so
the per-ABI downloads stay around 90–100 MiB.

## Security and privacy posture

- Only `INTERNET` and `ACCESS_NETWORK_STATE` permissions are declared.
- No analytics, no ads, no remote logging, no JavaScript bridge.
- No credential, cookie, token, or account identifier is read, logged, exported, or stored.
- Top-level navigation is HTTPS-only in the workspace. TLS errors are never bypassed.
- Diagnostics are local, bounded, redacted to origins, and exported only by an explicit user share.
- Camera, microphone, geolocation, content permissions, and HTTP auth are denied by default.
- No foreground service is used. `dataSync` is transfer-oriented and time-limited; `specialUse` is
  not a generic exemption. See [`docs/SECURITY.md`](docs/SECURITY.md).

## Documentation

- [`docs/FEASIBILITY.md`](docs/FEASIBILITY.md) — gate criteria, measured results, blockers.
- [`docs/TEST_MATRIX.md`](docs/TEST_MATRIX.md) — every device test, status, and exact steps.
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — components, process model, state model.
- [`docs/SECURITY.md`](docs/SECURITY.md) — permissions, redaction, FGS analysis, non-goals.

## License

No license has been chosen yet. Treat this as all rights reserved until a license is added.

## Workspace preview

See [Workspace preview setup and validation](docs/WORKSPACE_PREVIEW.md) for
the newer mobile layout, Google Drive integration, Personal AI section, backup
format, setup and limitations. The earlier Phase 1 device gate results above
are historical and do not certify the preview.

## Mobile runtime update

See [Mobile execution and personal models](docs/MOBILE_RUNTIME_UPDATE.md) for
the current notebook controls, background-mode limits and T4/CPU model notebook.
The older Phase 1 permission and background descriptions above are historical.
