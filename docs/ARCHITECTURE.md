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
- Popups are allowed only if the target passes the HTTPS check, and load into the existing session
  (no hidden second session).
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

- `WorkspaceRoute`: top bar, URL bar, status strip, banners, browser surface, toolbar, key bar.
- When the IME is visible, the URL bar, status strip, banners, toolbar, and key bar are hidden and a
  compact one-line bar with **Done** remains. This gives the web form the screen; it was added after
  observing that the Android keyboard otherwise covered Google’s sign-in form.
- PiP/fullscreen renders only the browser surface (plus an exit control in fullscreen).
- Toolbar actions: Back, Forward, Reload (confirmation), Stop, Home, PiP.
- Reload always requires confirmation because job state is unknown.
- Keyboard accessory bar sends keys only to the focused GeckoView; it warns when the page is not
  focused.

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
