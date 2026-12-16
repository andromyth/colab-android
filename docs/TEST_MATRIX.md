# Test matrix

Status values: **PASS** (observed), **FAIL** (observed), **FIXED** (bug found and corrected),
**NOT RUN** (not executed), **BLOCKED** (cannot run here).

Device under test: Android 13 (API 33) test device, 1080×2400, ADB over Wi-Fi.

## A. Build and static checks

| ID | Test | Status | Command / evidence |
|---|---|---|---|
| A1 | Debug build | **PASS** | `./gradlew --no-daemon assembleDebug` |
| A2 | Unit tests | **PASS** | `./gradlew --no-daemon testDebugUnitTest` — 55 tests |
| A3 | Lint | **PASS** | `./gradlew --no-daemon lintDebug` — 0 errors, 21 warnings |
| A4 | Full CI command | **PASS** | `./gradlew --no-daemon lintDebug testDebugUnitTest assembleDebug` |
| A5 | Instrumentation tests | **NOT RUN** | `./gradlew connectedDebugAndroidTest` — no instrumentation suite yet |

## B. Install and startup

| ID | Test | Status | Steps |
|---|---|---|---|
| B1 | Fresh install | **PASS** | `adb install -r -t app/build/outputs/apk/debug/app-debug.apk` |
| B2 | Launch without crash | **PASS** | `adb shell am start -n com.colabworkspace/.MainActivity`; check `adb logcat` for `FATAL EXCEPTION` |
| B3 | Desktop Colab landing page | **PASS** | Observe desktop header, notebook cards, sign-in button |
| B4 | Only main process initialises app state | **PASS** | `adb shell run-as com.colabworkspace cat files/diagnostics/events.tsv` shows one `app_process_start` |
| B5 | Rotation does not create a second session | **NOT RUN** | Rotate device; confirm `session_opened` count stays 1 |
| B6 | Background/foreground | **NOT RUN** | Home, return; confirm page preserved and diagnostics record lifecycle |
| B7 | PiP | **NOT RUN** | Tap PiP; confirm page remains visible and session continues |

## C. Google authentication

| ID | Test | Status | Steps / evidence |
|---|---|---|---|
| C1 | Colab redirects to Google sign-in | **PASS** | Tap “Sign in”; URL becomes `accounts.google.com/ServiceLogin?...` |
| C2 | Identifier form renders | **PASS** | `accounts.google.com/v3/signin/identifier` shows email field and Next |
| C3 | No immediate unsupported-browser block | **PASS so far** | No “browser may not be secure” message at the identifier step |
| C4 | Submit account identifier | **NOT RUN** | User enters email and taps Next |
| C5 | Enter password + 2FA | **NOT RUN** | User completes on device; app must never log credentials |
| C6 | Reach signed-in Colab | **NOT RUN** | Expect `colab.research.google.com` with account avatar |
| C7 | Unsupported-browser block | **NOT RUN** | Record exact message and screenshot if it appears |
| C8 | WebView baseline comparison | **NOT RUN** | Menu → WebView baseline; repeat C4–C6 |
| C9 | Chrome comparison | **NOT RUN** | Menu → Open in Chrome; repeat C4–C6 |

If C7 occurs, stop the gate and record it. Do not attempt cookie extraction, a JavaScript bridge,
or external OAuth workarounds.

## D. Editor and execution

| ID | Test | Status | Steps |
|---|---|---|---|
| D1 | Open a notebook | **NOT RUN** | From Drive or “New notebook” |
| D2 | Create/edit a code cell | **NOT RUN** | Type `print("hello")`, confirm text entry |
| D3 | Run one cell | **NOT RUN** | Shift+Enter or Run; confirm output appears |
| D4 | Run all | **NOT RUN** | Runtime → Run all; confirm cells execute in order |
| D5 | Interrupt execution | **NOT RUN** | Run a long cell, then Runtime → Interrupt |
| D6 | Restart runtime | **NOT RUN** | Runtime → Restart session; confirm reconnect |
| D7 | Keyboard shortcuts | **NOT RUN** | Test Esc, Tab, Ctrl/Alt/Shift toggles, arrows, brackets |
| D8 | Desktop viewport usability | **NOT RUN** | Landscape, zoom, cell toolbar reachable |
| D9 | File chooser upload | **NOT RUN** | `files.upload()` → pick a file via SAF |
| D10 | Download/export | **NOT RUN** | Export `.ipynb` or download a file via SAF destination |
| D11 | JS dialogs | **NOT RUN** | `alert`, `confirm`, `prompt` render and return correctly |

## E. Drive

| ID | Test | Status | Steps |
|---|---|---|---|
| E1 | Mount Drive | **NOT RUN** | `from google.colab import drive; drive.mount('/content/drive')` |
| E2 | OAuth consent inside engine | **NOT RUN** | Complete consent flow; confirm no block |
| E3 | List Drive files | **NOT RUN** | `!ls /content/drive/MyDrive` |
| E4 | Read/write a Drive file | **NOT RUN** | Write and read a small file |
| E5 | Revoke/deny consent | **NOT RUN** | Confirm app fails safely without claiming success |

## F. Background execution protocol

The app’s trial timer is only a local timeline. **It cannot prove execution.** Use an independent
checkpoint written by the notebook itself and read it from another device.

### Preparation

1. Open a notebook.
2. Add a first cell that writes a timestamped heartbeat every 60 seconds and flushes:
   ```python
   import time, datetime
   from pathlib import Path
   p = Path("/content/drive/MyDrive/colab_workspace_trial.txt")
   for i in range(130):
       with p.open("a") as f:
           f.write(f"{datetime.datetime.utcnow().isoformat()}Z heartbeat {i}\n")
       time.sleep(60)
   ```
3. Add a second cell with a visible final marker.
4. Mount Drive and run the heartbeat cell.
5. Confirm the file is updating from another device.
6. In the app: Diagnostics → Start 30 min.

### Run

| ID | Test | Status | Steps |
|---|---|---|---|
| F1 | 30 min screen-off | **NOT RUN** | Turn screen off; after 30 min check heartbeat timestamps and app diagnostics |
| F2 | 2 h screen-off | **NOT RUN** | Repeat with Start 2 h |
| F3 | Android doze / battery optimisation | **NOT RUN** | Record whether the app is restricted; test with and without unrestricted battery setting |
| F4 | App process killed by system | **NOT RUN** | `adb shell am kill com.colabworkspace`; reopen and check recovery |
| F5 | Runtime disconnect | **NOT RUN** | Let Colab idle/disconnect; record UI and runtime state |
| F6 | No false RUNNING claim | **NOT RUN** | Confirm runtime/job remain `UNKNOWN` without a supported signal |

Record: screen-off start/end, last heartbeat, gap length, whether the app process survived, and any
OEM battery restriction. A page reload does not prove execution.

## G. Network and resilience

| ID | Test | Status | Steps |
|---|---|---|---|
| G1 | Wi-Fi → cellular | **NOT RUN** | Disable Wi-Fi; confirm `OFFLINE`/`RECONNECTING` and no automatic reload |
| G2 | Cellular → Wi-Fi | **NOT RUN** | Re-enable Wi-Fi; confirm page reconnects or user reloads |
| G3 | Airplane mode | **NOT RUN** | Confirm session preserved and clear message |
| G4 | Renderer crash | **NOT RUN** | `adb shell am crash com.colabworkspace` or `killall` the sandboxed tab process; confirm error + user reload |
| G5 | Process death | **NOT RUN** | `adb shell am kill ...`; reopen; confirm `UNKNOWN` + last URL restored |
| G6 | TLS error handling | **NOT RUN** | Visit a known bad-cert host; confirm cancellation, no bypass |
| G7 | HTTP navigation blocked | **NOT RUN** | Enter `http://example.com`; confirm rejection |
| G8 | Non-HTTPS deep link blocked | **NOT RUN** | Share/launch a non-HTTPS or untrusted link; confirm rejection |

## H. Recovery and restore

| ID | Test | Status | Steps |
|---|---|---|---|
| H1 | Restore last URL after process death | **NOT RUN** | Kill process, reopen; confirm URL restored as `UNKNOWN` |
| H2 | Restore does not restore job state | **NOT RUN** | Confirm runtime/job show `UNKNOWN` after restore |
| H3 | Clear browsing data | **NOT RUN** | Menu → Clear browsing data; confirm sign-out and no Drive damage |
| H4 | Diagnostics export | **NOT RUN** | Share diagnostics; confirm URLs are origins and secrets absent |
| H5 | Diagnostics bound/rotation | **NOT RUN** | Generate >400 events; confirm bounded log |

## I. Device coverage

| Device | OS | Status |
|---|---|---|
| Android 13 test device | Android 13 (API 33) | Partial — see above |
| Reference target device | Android 14/15/16 | **NOT RUN** |
| Android 10 (minSdk 29) | API 29 | **NOT RUN** |
| Android 16 (targetSdk 36) | API 36 | **NOT RUN** |

## Evidence collection

- In-app: **More → Diagnostics & background trial → Share diagnostics**.
- On device: `adb shell run-as com.colabworkspace cat files/diagnostics/events.tsv`
- Logcat: `adb logcat -d | grep -E "colabworkspace|GeckoSession|FATAL"`
- Screenshots: `adb shell screencap -p /sdcard/shot.png && adb pull /sdcard/shot.png`
- Never include passwords, cookies, tokens, or full notebook URLs in reports.
