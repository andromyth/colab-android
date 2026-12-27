# Workspace preview (1.1.0, version code 4)

The preview adds a native Personal AI screen and Files & Drive section in the
notebook's More menu. Existing package/signing and GeckoView remain in place.
This is an integration preview: build CI, real-device Google consent and a
real inference endpoint must pass before a release is promoted.

## What changed

- Mobile user-agent and mobile viewport are paired; Desktop compatibility
  switches both. Reload is still user-confirmed. Original Colab CSS belongs
  to Google, so use desktop/landscape or the external browser if upstream
  requires it.
- Same-tab OAuth redirects remain in the original browser context. Genuine
  popups preserve opener semantics and close on the site's close request or
  explicit user action. No automatic notebook reload on any Colab origin.
  The app does not infer a successful VM mount from a redirect.
- The file picker and download IDs survive Activity recreation; stale callbacks
  cannot resolve a new prompt in a different process. MIME extension and
  missing/unsupported accept types get a safe picker fallback. The user
  still verifies upload completion in Colab.
- Files & Drive: user-authorized Drive API v3 workspace, upload in resumable
  chunks while the process lives (with status probe after interruption),
  download and snapshot listing. Up to 1 GiB source staging in private cache;
  sufficient disk space required. Manual Android picker copy/export/import
  works without native Google authorization if provider is available.
- Personal AI: locally persisted, searchable chat threads, streaming text,
  stop, editable model endpoint/model/system prompt, copyable text, plain
  UTF-8 attachments (16 KB). History is saved in app private storage. Only the
  most recent messages under a character budget are transmitted to the model.
- AI backup: portable versioned AES-256-GCM snapshot with PBKDF2-HMAC-SHA256
  (600k iterations, fresh salt and nonce). Recovery passphrase is user-held;
  no account/browser/endpoint token in backup. Manual encrypted export and
  native Drive backup/merge restore. Opt-in auto backup checks every 30 seconds
  while the process is running, idle, and authorized. No guaranteed background
  sync, retention pruning, or multi-device live sync. Old Drive backups remain
  until the user manages them; manage quota.

## Authorize Google Drive

1. In a Google Cloud project the owner controls, enable Google Drive API.
2. Configure the Google Auth consent screen (test user if in testing mode).
3. Create an **Android OAuth client** for package `com.colabworkspace` with
   the SHA-1 certificate fingerprint of the actual installed APK. Debug and
   release signatures are different; run `./gradlew signingReport` for debug
   or inspect the signed release certificate. No client secret in the APK.
4. Open More → Files & Drive → Connect Google. Select and grant the Google
   account explicitly. The app requests `drive.file` only, not all-Drive
   access; it creates/discovers its own workspace folder. A different account
   can be used in Colab, so check which account you authorize.
5. Upload a test file and download it independently to verify the bytes.
   Native authorization expiry requires reconnecting. Disconnect clears the
   in-process token; Google account settings can revoke the grant.

If OAuth or Google Play services is unavailable, use the Android picker
fallback. It cannot guarantee Google Drive is offered by Android's provider.
An actual hosted VM mount remains the standard notebook command:

```python
from google.colab import drive
drive.mount('/content/drive')
```

Check the files in the active VM. The native Drive workspace is not a POSIX
mount into Colab. Embedded-browser sign-in may be blocked by Google; use the
external browser without transferring credentials/cookies.

## Connect a real model

The preview uses an **OpenAI-compatible chat completions protocol**, not OpenAI
as a required provider. It does not bundle weights or an Android JNI inference
runtime. Use a licensed model of your choice (including user-supplied GGUF) on
a private llama.cpp-compatible server. For a server running directly on the
phone, start a compatible inference runtime separately, binding only to
`127.0.0.1` (for example a locally built llama-server in Termux):

```sh
llama-server -m /path/to/your-model.gguf --host 127.0.0.1 --port 8080
```

Verify the command against your installed runtime version and device memory;
we have not built or run this separate runtime here. The UI's default example
API base is `http://127.0.0.1:8080/v1`. Enter the exact model ID offered by
your server. A private PC/server must have a TLS-valid HTTPS endpoint and
appropriate authentication; no unauthenticated public exposure. Redirects
are denied and cleartext is forbidden except the literal loopback address.
If the server needs authorization, the optional bearer token is session-only.
The app sends the chat history and explicitly attached text to the configured
server. Model behavior, speed and quality vary. Free hosted Colab is restricted
from operating primarily as a substitute external chat interface; this preview
does not create a tunnel or keepalive.

## Validation gate

```sh
./gradlew --no-daemon lintDebug testDebugUnitTest assembleDebug
./gradlew --no-daemon connectedDebugAndroidTest
```

Test actual mobile/desktop layout, IME, auth window close/denial, no auto-reload,
rotation during picker, process death, multiple file upload, small/large/empty
file, Drive consent/revocation, successful hash/size check, backup encryption
and merge restore on a second install, stop model generation and restart.
Snapshots are immutable. Manual backup failure must never count as complete.
No actual user credentials are needed for JVM unit tests.

Deferred: embedded native GGUF inference/model download manager, rich Markdown
and PDF/vision/RAG, durable background WorkManager sync and resumable sessions
across process death, explicit upload cancellation, advanced model benchmark,
project memory, live multi-device conflict resolution, automated end-to-end
device tests. No APK or signed release is promised until CI and device review.
