# Mobile execution and personal models

## User workflow

- Notebook footer: Editor, Run cell, Run all, page up/down. Run all asks for confirmation.
- Select a real code cell before tapping Run cell. Editor switches to the Notebook tab when Colab's accessible tab is present; if Gemini still covers the page, close Gemini with its X.
- Vertical gestures stay with GeckoView. The arrow actions scroll an actual visible scrollable notebook container when found, with a Page Up/Down keyboard fallback. More → show URL & status exposes navigation/reload; More → desktop layout is a separate compatibility option.
- AI Models → Run on Colab · T4 / CPU opens the project's interactive `notebooks/Personal_AI.ipynb`. Save a copy in Drive, select T4 or CPU in Runtime settings, run setup, then repeat the chat cell. Native endpoint chat remains separately available.
- The notebook defaults to Dolphin 3.0 Qwen2.5 3B (T4 4-bit) and Dolphin 2.9.3 Qwen2 1.5B (CPU), using the user's Google Drive for model downloads and plaintext conversation JSON. Models/repositories are selectable. Hardware is detected; GPU is not guaranteed. CPU is slower. The existing native encrypted chat backup is separate.
- Background mode is opt-in, notification-visible, stops after 2 hours or user Stop / task dismissal. It uses a bounded partial wake lock and Gecko priority hint. No fake interaction, automatic reconnect, hidden browsing, tunnel, or workaround of Colab limits. Android and Google can still disconnect the browser/runtime.
- Android 13+ requires notification permission; no full-storage permission. The special-use foreground service is for the sideload release; Google Play distribution would require policy review.

## Validation

Local: `node --test tests/notebook-controls.test.cjs` (mocked DOM, not live Colab), notebook Python cell syntax.
CI: `./gradlew --no-daemon lintDebug testDebugUnitTest assembleDebug`.
Device verification pending: portrait 360dp, Gemini open, focus a code cell, run selected and all, scroll both ways, rotate, switch apps and lock screen, notification Stop, two-hour expiry, reconnect, actual Drive mount, run CPU + T4 (if allocated), resume chat after runtime restart. Check actual cell output before asserting success.
