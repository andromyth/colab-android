# Mobile execution and personal models

## User workflow

- Notebook footer: Editor, Run cell, Run all, page up/down. Run all asks for confirmation.
- Select a real code cell before tapping Run cell. Editor switches to the Notebook tab when Colab's accessible tab is present; if Gemini still covers the page, close Gemini with its X.
- Vertical gestures stay with GeckoView. The arrow actions scroll an actual visible scrollable notebook container when found, with a Page Up/Down keyboard fallback. More → show URL & status exposes navigation/reload; More → desktop layout is a separate compatibility option.
- AI Models → Run on Colab · T4 / CPU opens the project's interactive `notebooks/Personal_AI.ipynb`. Save a copy in Drive, select T4 or CPU in Runtime settings, run setup, then repeat the chat cell. Native endpoint chat remains separately available.
- The notebook defaults to Huihui Qwen3 8B Abliterated V2 (T4 4-bit) and DeepSeek R1 Distill Qwen 1.5B Abliterated (CPU), with UnfilteredAI and Dolphin presets and custom repository IDs, using the user's Google Drive for model downloads and plaintext conversation JSON. Models/repositories are selectable. Hardware is detected; GPU is not guaranteed. CPU is slower. The existing native encrypted chat backup is separate.
- Background mode is opt-in, notification-visible, stops after 2 hours or user Stop / task dismissal. It uses a bounded partial wake lock and Gecko priority hint. No fake interaction, automatic reconnect, hidden browsing, tunnel, or workaround of Colab limits. Android and Google can still disconnect the browser/runtime.
- Android 13+ requires notification permission; no full-storage permission. The special-use foreground service is for the sideload release; Google Play distribution would require policy review.

## Validation

Local: `node --test tests/notebook-controls.test.cjs` (mocked DOM, not live Colab), notebook Python cell syntax.
CI: `./gradlew --no-daemon lintDebug testDebugUnitTest assembleDebug`.
Device verification pending: portrait 360dp, Gemini open, focus a code cell, run selected and all, scroll both ways, rotate, switch apps and lock screen, notification Stop, two-hour expiry, reconnect, actual Drive mount, run CPU + T4 (if allocated), resume chat after runtime restart. Check actual cell output before asserting success.

### Portrait, rotation, and Drive recovery

- On narrow portrait notebook pages, the Colab-only extension fits the toolbar to the screen. Actions offers Fit, normal zoom, horizontal scrolling, runtime connection/menu, copy to Drive, File menu and other explicit controls. The native action bar becomes a single row in wide windows to leave more notebook space.
- Rotation preserves the activity/browser session; renderer crashes and kills are recoverable through user-confirmed Reload. No notebook cells are run by recovery. A failed page shows an error code or renderer status and an external-browser option.
- Native screens inherit the Material surface content color in light and dark mode.
- Files & Drive reports authorization status codes and verifies an API connection by listing its workspace. If direct connection cannot be authorized, Open Google Drive and Upload via Drive app remain available, subject to the device's installed apps and user's consent. This is independent of Colab's runtime mount.
- To configure direct API access, enable Drive API and configure Google OAuth consent in the owning Cloud project. Register an Android client for package `com.colabworkspace` with the exact installed release signing SHA-1 displayed under Files & Drive → OAuth setup / signing fingerprint. Add the account as a test user if the consent screen is in testing. Error 10 is a developer configuration error; a missing status is not proof of cancellation. Never change the signing key simply to fix OAuth.

Device acceptance (not exercised by host-only tests): portrait and landscape on Android 13, Connect and Run in an open notebook, rotation while notebook is connected, explicit Reload after a renderer failure, Google consent popup and return, direct Files & Drive authorization and upload with a registered release certificate, and picker/Drive-app fallback. A Colab VM mount still requires running the official mount cell and completing the notebook's Google consent.
