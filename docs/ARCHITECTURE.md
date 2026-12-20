# Architecture (Phase 1)

## Process model

```
ColabWorkspaceApp (main process only)
├── DiagnosticsLog             local, bounded, redacted
├── BackgroundTrialStore       local start/end timeline
└── BrowserSessionHolder
    ├── GeckoRuntime           one per app process
    ├── GeckoSession           one notebook session, desktop UA + viewport
    └── NetworkMonitor         validated-network callbacks

MainActivity
└── Compose UI + GeckoView surface (attach/detach only)
```

GeckoView spawns child processes (`:gpu`, `:crashhelper`, `:sandboxed_tab_*`). `Application.onCreate`
returns early outside the main process so child processes do not create a runtime, session, logger,
or network callback.

The Activity may be recreated, rotated, sent to PiP, or destroyed. It never creates a second
session; it calls `attach`/`detach` on the holder. The session therefore survives configuration
changes.

## Session state model

Three independent layers are exposed in `SessionSnapshot`:

| Layer | Meaning | Who can set it |
|---|---|---|
| `browser` | What GeckoView actually observed (page load, auth origin, offline, crash) | navigation, progress, network, renderer delegates |
| `runtime` | Hosted Colab VM | only a cooperative checkpoint or explicit user action |
| `job` | Cell execution | only a cooperative checkpoint or explicit user action |

Guarantees:

- A successful page load sets `browser = CONNECTED` only. It never sets runtime or job.
- A page load on `accounts.google.com` sets `browser = AUTH_REQUIRED`, not `CONNECTED`.
- The Google unsupported-browser help path (`support.google.com/.../7675428`) is recorded as a
  possible sign-in block.
- `UNKNOWN` is the default and remains until a trustworthy signal exists.
- `lastVerifiedAt` is fresh for 5 minutes; older values display as stale.
- Process restore restores the last URL and prior verification metadata, but resets the live
  status to `UNKNOWN`. Jobs are never “restored”.

## Navigation and URL policy

`UrlPolicy` / `Urls` are pure JVM code with unit tests.

- URL-bar input: bare hosts get `https://`; other schemes are rejected.
- Top-level navigation: HTTPS only (`about:blank` allowed). HTTP, `file:`, `javascript:`,
  credentials in the URL, and non-443 ports are rejected with a user-visible message.
- External intents (`VIEW`) and shared text (`SEND`) are restricted to
  `colab.research.google.com` and `drive.google.com`; a share cannot force an arbitrary page.
- Popups (`window.open` / `target="_blank"`, required for Drive mount and OAuth flows) open in a
  transient child `GeckoSession` (returned unopened from `onNewSession` so GeckoView preserves
  `window.opener` and `window.close()`). The parent notebook session stays open and intact, and
  `onCloseRequest` (or the popup Close / Back button) closes the popup and restores the notebook
  immediately. Empty/`about:blank` initial popup targets are allowed, while every actual navigation
  inside the popup still enforces the HTTPS-only check. Up to 4 nested popups are allowed.
- TLS errors are recorded and surfaced; no certificate bypass path exists.
- HTTP auth prompts are dismissed; no credentials are collected.

## File chooser and downloads

- `FilePrompt.Type.SINGLE` → `OpenDocument`
- `MULTIPLE` → `OpenMultipleDocuments`
- `FOLDER` → `OpenDocumentTree`
- Capture attributes are ignored because no camera/microphone permission is requested; a diagnostic
  records that capture was requested.
- Downloads arrive via `ContentDelegate.onExternalResponse`. The user chooses a destination with
  `ACTION_CREATE_DOCUMENT`; the body is copied with `contentResolver.openOutputStream`.
- No storage permission is declared. Access is scoped to the user-selected URI.
- File names are sanitized from `Content-Disposition` / URL path; traversal and control characters
  are removed.

## Permissions

Android permission, content permission, media permission, and HTTP auth requests are denied. The
app declares only `INTERNET` and `ACCESS_NETWORK_STATE`. A denial is recorded in diagnostics.

## Diagnostics

`DiagnosticsLog`:

- Local file `files/diagnostics/events.tsv`, bounded to 400 events / 256 KiB.
- Every detail passes through `Redactor`: full URLs become origins, emails become `[email]`,
  cookie/OAuth/token/password pairs become `[redacted]`, Bearer values are removed, and output is
  truncated.
- Export is an explicit `ACTION_SEND` text share. There is no upload path.
- Clearing deletes the file and records the action.

The app does not log credentials, cookies, account identifiers, notebook titles, cell contents, or
full notebook URLs.

## UI structure

- `WorkspaceRoute`: compact single-row top bar (tappable URL pill + status dot + `More`),
  browser surface, compact bottom toolbar (`Back`, `Fwd`, `Reload`/`Stop`). Expanding the top pill
  reveals the full URL bar and `StatusStrip` (`Browser`, `verified`, `Runtime/job`).
- Google sign-in / Drive mount consent (`accounts.google.com`) is redirected into a separate
  popup session via `onLoadRequest`, so the main Colab session is never navigated away. When the
  auth popup returns to `colab.research.google.com`, it closes automatically and the main notebook
  is silently reloaded to pick up the new cookies; Home/Back stay inside the notebook.
- While any popup session is active (e.g. Drive mount consent), a distinct popup header bar shows
  the popup origin/title and a **Close** button to return directly to the live notebook.
- **Hide toolbars** hides app chrome until the user taps **Controls**.
- Viewport mode defaults to responsive mobile layout (`VIEWPORT_MODE_MOBILE`) with desktop UA
  (`USER_AGENT_MODE_DESKTOP`) so Colab does not shrink to a desktop canvas with sidebars on phones;
  users can toggle desktop/mobile layout from **More**.
- When the IME is visible, the top chrome and banners are hidden and a compact one-line bar with
  **Done** (and **Close** if in a popup) remains.
- PiP/fullscreen renders only the browser surface (plus an exit control in fullscreen).
- Reload on the main notebook always requires confirmation because job state is unknown; popup
  reload reloads only the popup without affecting the notebook.
- Keyboard accessory bar, PiP button, Fullscreen button, diagnostics menu, WebView baseline and
  Open-in-Chrome comparison entries were removed from the UI to maximize notebook space.

## Baseline harnesses

- `BaselineWebViewActivity`: system WebView with desktop UA, JS, DOM storage, third-party cookies,
  file chooser, JS dialogs. No JS bridge, no file access, no mixed content, TLS errors cancelled,
  camera/mic/geolocation/auth denied. Test-only.
- “Open in Chrome”: explicit `com.android.chrome` package; used to distinguish an engine failure
  from an account failure.

## Deliberate non-goals in Phase 1

- No foreground service.
- No automatic execution of cells.
- No scraping of Colab internals or private APIs.
- No cookie extraction or external OAuth workaround.
- No tab strip or multi-session support.
- No background guarantee; the trial store is measurement only.
