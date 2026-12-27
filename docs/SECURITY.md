# Security and privacy notes

## Non-goals and prohibited behaviours

This project must never:

- collect, log, export, or transmit Google passwords, cookies, OAuth codes, tokens, or account IDs;
- inject a JavaScript bridge or `addJavascriptInterface` into Colab;
- bypass TLS errors, certificate pinning, or Google’s sign-in policy;
- extract cookies to feed another HTTP client or an external OAuth flow;
- spoof an authentication result, fake activity, play hidden audio, or keep a process alive through
  misclassified foreground services;
- run cells or perform account actions automatically;
- merge to `main` or create a release without explicit approval.

## Permissions

Declared:

- `android.permission.INTERNET`
- `android.permission.ACCESS_NETWORK_STATE`

Not declared: storage, camera, microphone, location, notifications, foreground service, boot,
contacts, or account permissions.

## Credential handling

Sign-in is performed by the user inside the web view. The app:

- never reads the DOM or form fields;
- never implements an OAuth client;
- never stores an account name or token;
- dismisses HTTP auth prompts;
- denies camera, microphone, geolocation, and content permissions.

## Diagnostics redaction

`DiagnosticsLog` records event types and origins, not content. `Redactor` applies:

1. newline collapse;
2. full URLs → origin (`https://host[:port]`);
3. email → `[email]`;
4. `Bearer <token>` → `Bearer [redacted]`;
5. `cookie|authorization|oauth_code|access_token|refresh_token|id_token|password|secret|api_key|
   SID|HSID|SSID|APISID|SAPISID|__Secure-* = value` → `key=[redacted]`;
6. 500-character cap.

The log is local, bounded (400 events / 256 KiB), and exported only by an explicit share action.

## Navigation and TLS

- Top-level navigation is HTTPS-only. `http:`, `file:`, `javascript:`, URLs with user info, and
  non-443 ports are rejected.
- External intents and shared text are restricted to `colab.research.google.com` and
  `drive.google.com`.
- TLS errors are surfaced and cancelled. There is no “proceed anyway” path.
- Cleartext traffic is disabled in the manifest (`usesCleartextTraffic="false"`).

## Downloads and file access

- No broad storage permission.
- Uploads use the Storage Access Framework.
- Downloads use `ACTION_CREATE_DOCUMENT`; the app writes only to the URI the user selected.
- File names are sanitized against traversal and control characters.
- Persistable write permission is taken for the selected destination only.

## Foreground-service analysis

Phase 1 uses **no foreground service**. Android’s FGS types do not lawfully describe continuous
browser-session monitoring:

| Type | Why it does not fit |
|---|---|
| `dataSync` | Intended for data transfer/sync; time-limited on Android 15+; a browser page is not a sync job |
| `mediaProcessing` | For media transcoding; time-limited; irrelevant |
| `specialUse` | Requires a defensible subtype and Play review; “keep a tab alive” is not a generic exemption |
| `shortService` | Approx. 3 minutes; cannot cover 30 min / 2 h |
| `connectedDevice`, `location`, etc. | Unrelated and would be false declarations |

The prototype instead relies on a visible foreground Activity, PiP, and best-effort recovery. It
explicitly does not promise uninterrupted execution. Screen-off behaviour is measured against an
independent notebook checkpoint, not against the app’s own timer.

## Background trial integrity

`BackgroundTrialStore` records only a start/end timeline. It is not a status source. The tester must
use a timestamped checkpoint written by the notebook (for example to Drive) and read it from another
device. A page that still renders is not evidence that a cell is running.

## Data at rest

- Gecko profile data (cookies, cache) lives in the app’s private storage and is cleared by
  “Clear browsing data”.
- Diagnostics live in app-private storage and can be cleared in the app.
- `allowBackup="false"` prevents cloud backup of this data.
- No analytics SDK, ad SDK, or remote crash reporter is included.

## Known residual risks

- Google may block embedded-browser sign-in at any step. The app records the page but cannot and
  must not circumvent it.
- GeckoView itself is a large native attack surface; updates must be tracked.
- Android/OEM battery optimisation can kill the process during long runs. The app reports what it
  observed and does not fake continuity.
- The WebView baseline is test-only and intentionally limited; it is not hardened for production.

## Workspace preview additions

The native Files & Drive section separately requests a user-consented
`drive.file` OAuth grant via Google Identity Services; it does **not** read
browser authentication. Tokens are kept in process memory only and never
exported or logged. The app stores private chat data in its private directory;
explicit backup encrypts snapshots with AES-GCM and a user-held recovery
passphrase. The optional model endpoint receives only submitted chat context;
HTTPS is required except an explicitly configured local server at 127.0.0.1.
The Colab browser's HTTPS-only policy, TLS validation, and no-JS-bridge rules
are unchanged. The earlier "never implements an OAuth client" rule applies
to the embedded browser, not the separate explicitly authorized Drive feature.
See WORKSPACE_PREVIEW.md for remaining limits.
