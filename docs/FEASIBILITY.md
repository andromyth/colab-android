# Phase 1 feasibility report

Date: **2026-12-16**
Status: **IN PROGRESS — gate not passed**

This report records only what was directly observed. Anything not executed is marked `NOT RUN`.

## Gate criteria

The authoritative plan requires all of the following on a real device before any full
implementation:

1. Google sign-in works in the chosen native engine.
2. The desktop Colab editor opens and supports run cell / run all / interrupt.
3. Drive mounts.
4. Screen-off execution is measured for 30 minutes and 2 hours with an independent checkpoint.
5. Background behaviour, network switching, renderer crash, and process death are understood.
6. Any foreground service is correctly classified; misclassification is not acceptable.

## Environment

| Item | Value |
|---|---|
| Device | Generic Android test device, 1080×2400, 440 dpi, arm64-v8a |
| OS | Android **13** (API 33) |
| Connection | ADB over Wi-Fi |
| JDK | Temurin **21.0.13.1** |
| Gradle | **9.9.4** |
| AGP | **9.5.3** (built-in Kotlin) |
| Kotlin / Compose compiler | **2.3.10** |
| compileSdk | **37.2** (required by current AndroidX/Compose) |
| targetSdk | **36** |
| minSdk | **29** |
| App ID | `com.colabworkspace` |
| Version | `1.0.0-phase1` (versionCode 1) |
| Engine | GeckoView **162.0.20261214154921**, desktop UA + desktop viewport |

> Deviation from the plan’s reference device: the available physical device is a generic Android 13
> phone. Results are device-specific and must be repeated on the target reference device class
> before a production decision.

## Measured results

### Build and static checks

| Check | Command | Result |
|---|---|---|
| Debug build | `./gradlew --no-daemon assembleDebug` | **PASS** |
| Unit tests | `./gradlew --no-daemon testDebugUnitTest` | **PASS — 55 tests, 0 failures** |
| Lint | `./gradlew --no-daemon lintDebug` | **PASS — 0 errors, 21 warnings** |
| Full required command | `./gradlew --no-daemon lintDebug testDebugUnitTest assembleDebug` | **PASS** |

Lint warnings are non-blocking (hardcoded test-harness strings, locale formatting in diagnostics,
and similar). No lint error was suppressed to make the build pass.

### Device startup and rendering

| Check | Result | Evidence |
|---|---|---|
| APK installs | **PASS** | `adb install -r -t` reported `Success` |
| App launches, no crash | **PASS** | `topResumedActivity` = `.MainActivity`; no `FATAL EXCEPTION` |
| GeckoView initialises | **PASS** | `GeckoThread` reaches `RUNNING`; `security_change secure=true host=colab.research.google.com` |
| Desktop Colab landing page renders | **PASS** | Screenshot shows desktop header, notebook cards, “New notebook”, sign-in button |
| Multi-process initialisation bug | **FIXED** | Gecko child processes were re-running `Application.onCreate`; now gated by `Application.getProcessName()`; diagnostics show one `app_process_start` |
| Keyboard hides sign-in form | **FIXED, verified on device** | Chrome now collapses while the IME is visible; screenshot shows the full form above the keyboard |

### Google sign-in

| Check | Result | Evidence |
|---|---|---|
| Colab redirects to Google sign-in | **PASS** | `accounts.google.com/ServiceLogin?...continue=https://colab.research.google.com` |
| Sign-in identifier page renders | **PASS** | `accounts.google.com/v3/signin/identifier?...`; form shows “Sign in”, “Email or phone”, “Next” |
| No immediate “browser may not be secure” block | **PASS so far** | The identifier form rendered normally; no block shown at this step |
| Login completed | **NOT RUN / user action** | Credentials and 2FA must be entered by the device owner |
| Block after submitting identifier | **NOT RUN** | Must be watched on the next step |
| Signed-in Colab notebook list | **NOT RUN** | Depends on login |

The app correctly moved to `AUTH_REQUIRED` and displayed the sign-in banner while on the Google
account origin. Page load alone never advances the runtime or job state.

### Editor and execution

| Check | Result |
|---|---|
| Open a notebook signed in | **NOT RUN** |
| Edit a cell | **NOT RUN** |
| Run one cell | **NOT RUN** |
| Run all | **NOT RUN** |
| Interrupt execution | **NOT RUN** |
| Drive mount (`drive.mount`) | **NOT RUN** |
| File chooser upload | **NOT RUN** |
| Download/export a file | **NOT RUN** |

### Background and resilience

| Check | Result |
|---|---|
| 30 min screen-off with independent checkpoint | **NOT RUN** |
| 2 h screen-off with independent checkpoint | **NOT RUN** |
| Wi-Fi ↔ cellular switching | **NOT RUN** |
| Renderer crash recovery | **NOT RUN** |
| Process death and restore | **NOT RUN** |
| PiP behaviour | **NOT RUN** |
| Battery optimisation effect | **NOT RUN** |

## Foreground-service analysis

No foreground service is used in Phase 1. The plan prohibits misclassification, and no Android
foreground-service type cleanly describes continuous browser-session monitoring:

- `dataSync` is for data transfer/sync and is time-limited on Android 15+.
- `mediaProcessing` is for media transcoding and is time-limited.
- `specialUse` requires a defensible manifest subtype and Play review; “keep a browser tab alive”
  is not a generic exemption.
- `shortService` is measured in minutes, not hours.

The prototype therefore relies on a visible foreground Activity, Picture-in-Picture, and
best-effort recovery. Long-run behaviour is measured, not guaranteed. See
[`SECURITY.md`](SECURITY.md).

## Known limitations

- GeckoView may still be rejected by Google at a later sign-in step. That result is not yet known.
- Desktop layout on a 1080 px-wide portrait phone is dense; landscape is more usable.
- Release builds are split per ABI (`arm64-v8a`, `armeabi-v7a`, `x86_64`) and also produce a
  universal APK. Each per-ABI APK contains only its own GeckoView native libraries to keep its
  size manageable (~90–100 MiB); the universal APK covers devices whose ABI is unknown.
- The process-restore path restores only the last URL, never runtime or job state.
- No tab strip: popup targets load into the single session.
- The WebView baseline is a comparison harness, not a product surface.

## Gate decision

**NOT PASSED.** Build, startup, desktop Colab rendering, and the initial Google sign-in page are
verified. Login completion, editor/execution, Drive mount, and all background trials remain
unverified. Full implementation must wait until those checks are completed on a real device and
the engine choice is confirmed.

## Next steps

1. Complete Google sign-in on the device; record whether Google blocks the engine.
2. Open a notebook, run a cell, run all, interrupt; capture evidence.
3. Mount Drive and verify file access.
4. Run the 30-minute and 2-hour screen-off trials with timestamped notebook checkpoints.
5. Switch networks, force a renderer crash, kill the process, and record recovery.
6. Repeat the protocol on the target reference-class device.
7. Only then decide whether GeckoView is viable or a companion/remote architecture is required.
